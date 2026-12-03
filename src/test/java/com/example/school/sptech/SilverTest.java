package com.example.school.sptech;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.core.ResponseInputStream;
import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SilverTest {
    private static String medicao(String servidor, String valor) {
        return "{\"servidor_id\":" + servidor + ",\"timestamp\":\"2026-11-19 12:00:00\","
              + "\"tipo\":\"USO_CPU\",\"valor\":" + valor + ",\"unidade\":\"%\"}";
    }

    @Test void aceitaContratoDaEtlComIdentificadorTextualOuNumerico() throws Exception {
        var snapshot = Silver.ler(new StringReader("[" + medicao("\"1\"", "99") + ","
              + medicao("2", "91") + "]"), "versao-json");
        assertEquals("versao-json", snapshot.versao());
        assertEquals(0, snapshot.rejeitados());
        assertEquals(List.of(1L, 2L), snapshot.medicoes().stream().map(Modelo.Medicao::servidor).toList());
        assertTrue(snapshot.medicoes().stream().allMatch(Modelo.Medicao::valida));
        assertTrue(Silver.ler(new StringReader("[]"), "v").medicoes().isEmpty());
    }

    @Test void preservaPrecisaoParaCompararLimiteSemArredondamento() throws Exception {
        var snapshot = Silver.ler(new StringReader("[" + medicao("1", "90.0000000000000001") + "]"), "v");
        var valor = snapshot.medicoes().getFirst().valor();
        assertEquals(0, new java.math.BigDecimal("90.0000000000000001").compareTo(valor));
        var config = new Modelo.Configuracao("USO_CPU", "%", true, 60, null,
              new java.math.BigDecimal("90"), 1, "servidor", "CPU");
        assertEquals("CRITICO", config.severidade(valor));
    }

    @Test void rejeitaIdentificadorQuePoderiaTransbordarParaOutroServidor() throws Exception {
        var snapshot = Silver.ler(new StringReader("[" + medicao("18446744073709551617", "99")
              + "," + medicao("\"18446744073709551617\"", "99") + "]"), "v");
        assertEquals(2, snapshot.rejeitados());
        assertTrue(snapshot.medicoes().isEmpty());
    }

    @Test void rejeitaDocumentoTruncadoDuplicadoOuComConteudoDepoisDaLista() {
        for (String json : List.of("[", "{}", "[] []", "[] lixo",
              "[" + medicao("1", "99").replace("\"valor\":99", "\"valor\":70,\"valor\":99") + "]")) {
            assertThrows(IOException.class, () -> Silver.ler(new StringReader(json), "v"), json);
        }
    }

    @Test void preservaIdentidadeDeMedicaoInvalidaERejeitaCamposIncompativeis() throws Exception {
        String extra = medicao("2", "99").replace("\"unidade\":\"%\"", "\"unidade\":\"%\",\"extra\":true");
        String ausente = medicao("3", "99").replace(",\"unidade\":\"%\"", "");
        var snapshot = Silver.ler(new StringReader("[" + medicao("1", "null") + "," + extra + "," + ausente + "]"), "v");
        assertEquals(3, snapshot.rejeitados());
        assertEquals(1, snapshot.medicoes().size());
        assertEquals(1, snapshot.medicoes().getFirst().servidor());
        assertFalse(snapshot.medicoes().getFirst().valida());
    }

    @Test void consultaParticoesDaEmpresaUsaIfMatchEReaproveitaETag() throws Exception {
        var clock = new AlertasTest.Relogio();
        var chaves = new ArrayList<String>();
        int[] downloads = {0};
        String json = "[{\"servidor_id\":\"1\",\"timestamp\":\"2026-11-19 12:00:00\",\"tipo\":\"USO_CPU\",\"valor\":99,\"unidade\":\"%\"}]";
        var s3 = (S3Client) Proxy.newProxyInstance(S3Client.class.getClassLoader(), new Class[]{S3Client.class}, (proxy, metodo, args) -> {
            if (metodo.getName().equals("headObject")) {
                var pedido = (HeadObjectRequest) args[0];
                chaves.add(pedido.key());
                if (pedido.key().contains("2026-11-18")) throw S3Exception.builder().statusCode(404).build();
                return HeadObjectResponse.builder().eTag("etag").contentLength((long) json.length()).build();
            }
            if (metodo.getName().equals("getObject")) {
                var pedido = (GetObjectRequest) args[0];
                assertEquals("etag", pedido.ifMatch());
                downloads[0]++;
                return new ResponseInputStream<>(GetObjectResponse.builder().eTag("etag").build(),
                      new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
            }
            if (metodo.getName().equals("close")) return null;
            throw new UnsupportedOperationException(metodo.getName());
        });
        var fonte = new Silver(s3, "bucket-teste", 1024, clock, null);
        var partes = fonte.obter(Set.of(1L, 2L));
        assertEquals(2, partes.size());
        assertEquals(Set.of(1L, 2L), partes.stream().map(Silver.Particao::empresa).collect(java.util.stream.Collectors.toSet()));
        assertTrue(chaves.contains("silver/1/2026-11-19/metricas.json"));
        assertTrue(chaves.contains("silver/2/2026-11-18/metricas.json"));
        assertEquals(2, downloads[0]);
        fonte.obter(Set.of(1L, 2L));
        assertEquals(2, downloads[0]);
        assertEquals(8, chaves.size());
    }

    @Test void rejeitaCsvPorqueSilverEJson() {
        assertThrows(IOException.class, () -> Silver.ler(
              new StringReader("servidor_id,timestamp,tipo,valor,unidade\\n1,2026-11-19 12:00:00,USO_CPU,99,%\\n"), "etag"));
    }
}
