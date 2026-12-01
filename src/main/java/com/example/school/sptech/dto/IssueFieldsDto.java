package com.example.school.sptech.dto;
public class IssueFieldsDto {

    private ProjectDto project;
    private String summary;
    private IssueTypeDto issuetype;
    private java.util.Map<String, Object> priority;
    private java.util.List<String> labels;
    private java.util.Map<String, Object> description;

    // Construtor vazio (necessário se o Jackson for desserializar)
    public IssueFieldsDto() {
    }

    public IssueFieldsDto(ProjectDto project, String summary, IssueTypeDto issuetype) {
        this.project = project;
        this.summary = summary;
        this.issuetype = issuetype;
    }

    public ProjectDto getProject() {
        return project;
    }

    public void setProject(ProjectDto project) {
        this.project = project;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public IssueTypeDto getIssuetype() {
        return issuetype;
    }

    public void setIssuetype(IssueTypeDto issuetype) {
        this.issuetype = issuetype;
    }
    public java.util.Map<String, Object> getPriority() {
        return priority;
    }
    public void setPriority(java.util.Map<String, Object> priority) {
        this.priority = priority;
    }
    public java.util.List<String> getLabels() {
        return labels;
    }

    public void setLabels(java.util.List<String> labels) {
        this.labels = labels;
    }

    public java.util.Map<String, Object> getDescription() {
        return description;
    }

    public void setDescription(java.util.Map<String, Object> description) {
        this.description = description;
    }
}
