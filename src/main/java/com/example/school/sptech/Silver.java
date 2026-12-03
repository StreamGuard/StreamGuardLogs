package com.example.school.sptech;

import com.example.school.sptech.Modelo.Medicao;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Set;

public final class Silver {
    private static final ObjectMapper JSON = new ObjectMapper()
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final DateTimeFormatter DATA =
          DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT);
    public record Snapshot(String versao, List<Medicao> medicoes, long rejeitados) {}
    public record Particao(long empresa, Snapshot snapshot) {}
    @FunctionalInterface
    public interface Fonte { List<Particao> obter(Set<Long> empresas) throws IOException; }

    private final S3Client s3;
    private final String bucket;
    private final long maxBytes;
    private final Map<String, Snapshot> cache = new LinkedHashMap<>();
    private final Clock relogio;
    private final String chaveLegada;

    public Silver(S3Client s3, String bucket, long maxBytes, Clock relogio, String chaveLegada) {
        this.s3 = s3;
        this.bucket = bucket;
        this.maxBytes = maxBytes;
        this.relogio = relogio;
        this.chaveLegada = chaveLegada;
    }

    public List<Particao> obter(Set<Long> empresas) throws IOException {
        var partes = new ArrayList<Particao>();
        var procuradas = new java.util.HashSet<String>();
        if (chaveLegada != null && !chaveLegada.isBlank()) {
            procuradas.add(chaveLegada);
            obter(chaveLegada).ifPresent(s -> partes.add(new Particao(0, s)));
        } else {
            for (long empresa : empresas) {
                for (int atraso = 1; atraso >= 0; atraso--) {
                    String chave = "silver/" + empresa + "/" + LocalDate.now(relogio).minusDays(atraso) + "/metricas.json";
                    procuradas.add(chave);
                    obter(chave).ifPresent(s -> partes.add(new Particao(empresa, s)));
                }
            }
        }
        cache.keySet().retainAll(procuradas);
        return partes;
    }

    private Optional<Snapshot> obter(String chave) throws IOException {
        try {
            var cabecalho = s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(chave).build());
            String versao = cabecalho.eTag();
            if (versao == null || cabecalho.contentLength() == null || cabecalho.contentLength() > maxBytes) {
                throw new IOException("Silver sem versão/tamanho válido ou acima de SILVER_MAX_BYTES.");
            }
            if (cache.containsKey(chave) && cache.get(chave).versao().equals(versao)) return Optional.of(cache.get(chave));
            var pedido = GetObjectRequest.builder().bucket(bucket).key(chave).ifMatch(versao).build();
            try (var entrada = s3.getObject(pedido)) {
                if (!versao.equals(entrada.response().eTag())) throw new IOException("Silver mudou durante a leitura.");
                var snapshot = ler(new InputStreamReader(entrada, StandardCharsets.UTF_8), versao);
                cache.put(chave, snapshot);
                return Optional.of(snapshot);
            }
        } catch (S3Exception erro) {
            if (erro.statusCode() == 404) {
                cache.remove(chave);
                return Optional.empty();
            }
            throw new IOException("Falha de leitura Silver, HTTP " + erro.statusCode() + ".", erro);
        } catch (software.amazon.awssdk.core.exception.SdkException erro) {
            throw new IOException("Falha temporária de comunicação com a Silver.", erro);
        }
    }

    public static Snapshot ler(Reader entrada, String versao) throws IOException {
        JsonNode raiz;
        try {
            raiz = JSON.readTree(entrada);
        } catch (IOException erro) {
            throw new IOException("JSON Silver malformado; checkpoint não avançado.", erro);
        }
        if (raiz == null || !raiz.isArray()) {
            throw new IOException("JSON Silver deve conter uma lista de medições.");
        }
        var unicas = new LinkedHashMap<String, Medicao>();
        long rejeitados = 0;
        var esperadas = Set.of("servidor_id", "timestamp", "tipo", "valor", "unidade");
        for (var linha : raiz) {
            if (!linha.isObject() || linha.size() != esperadas.size() || !linha.fieldNames().hasNext()) {
                rejeitados++;
                continue;
            }
            var campos = new java.util.HashSet<String>();
            linha.fieldNames().forEachRemaining(campos::add);
            if (!campos.equals(esperadas)) {
                rejeitados++;
                continue;
            }
            try {
                    long servidor = inteiro(linha.get("servidor_id"));
                    var instante = LocalDateTime.parse(texto(linha.get("timestamp")), DATA);
                    String tipo = texto(linha.get("tipo")), unidade = texto(linha.get("unidade"));
                    if (servidor <= 0 || servidor > Integer.MAX_VALUE || !Modelo.UNIDADES.containsKey(tipo)) {
                        throw new IllegalArgumentException();
                    }
                    BigDecimal valor = decimal(linha.get("valor"));
                    var medicao = new Medicao(servidor, instante, tipo, valor, unidade);
                    if (!medicao.valida()) rejeitados++;
                    String identidade = medicao.chave() + "|" + instante;
                    var anterior = unicas.putIfAbsent(identidade, medicao);
                    if (anterior != null && (anterior.valor() == null || medicao.valor() == null ||
                          anterior.valor().compareTo(medicao.valor()) != 0 || !anterior.unidade().equals(unidade))) {
                        unicas.put(identidade, new Medicao(servidor, instante, tipo, null, unidade));
                        rejeitados++;
                    }
            } catch (IllegalArgumentException | java.time.DateTimeException erro) {
                    rejeitados++;
            }
        }
        var medicoes = new ArrayList<>(unicas.values());
        medicoes.sort(Comparator.comparing(Medicao::instante).thenComparingLong(Medicao::servidor).thenComparing(Medicao::tipo));
        return new Snapshot(versao, medicoes, rejeitados);
    }

    private static String texto(JsonNode no) {
        if (no == null || !no.isTextual()) throw new IllegalArgumentException();
        return no.textValue();
    }

    private static long inteiro(JsonNode no) {
        if (no == null || no.isNull()) throw new IllegalArgumentException();
        if (no.isIntegralNumber() && no.canConvertToLong()) return no.longValue();
        if (no.isTextual()) return Long.parseLong(no.textValue());
        throw new IllegalArgumentException();
    }

    private static BigDecimal decimal(JsonNode no) {
        if (no == null || no.isNull()) return null;
        if (no.isNumber()) return no.decimalValue();
        if (no.isTextual()) {
            try { return new BigDecimal(no.textValue()); }
            catch (NumberFormatException erro) { return null; }
        }
        return null;
    }
}
