package com.yuzhi.dts.ingestion.web.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.service.etl.FileUploadService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;

class IngestionJsonResponseSanitizerAdviceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final IngestionJsonResponseSanitizerAdvice advice = new IngestionJsonResponseSanitizerAdvice(objectMapper);

    @Test
    void responseContractShouldRetainTokenControlsAndRemoveExactCredentials() {
        Object body = Map.of(
            "sourceConfig",
            Map.ofEntries(
                Map.entry("tokenUrl", "https://id.example/oauth/token"),
                Map.entry("tokenPath", "$.access_token"),
                Map.entry("tokenPlacement", "HEADER"),
                Map.entry("tokenHeaderName", "X-Access-Token"),
                Map.entry("nextTokenPath", "$.paging.next"),
                Map.entry("checkpointToken", "cursor-42"),
                Map.entry("secrets", Map.of("headerName", "X-API-Key", "value", "raw-container-key")),
                Map.entry("password", "raw-password"),
                Map.entry("accessToken", "raw-token")
            )
        );

        Object response = advice.beforeBodyWrite(
            body,
            null,
            MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class,
            null,
            null
        );

        JsonNode config = ((JsonNode) response).path("sourceConfig");
        assertThat(config.path("tokenUrl").asText()).isEqualTo("https://id.example/oauth/token");
        assertThat(config.path("tokenPath").asText()).isEqualTo("$.access_token");
        assertThat(config.path("tokenPlacement").asText()).isEqualTo("HEADER");
        assertThat(config.path("tokenHeaderName").asText()).isEqualTo("X-Access-Token");
        assertThat(config.path("nextTokenPath").asText()).isEqualTo("$.paging.next");
        assertThat(config.path("checkpointToken").asText()).isEqualTo("cursor-42");
        assertThat(config.has("secrets")).isFalse();
        assertThat(config.has("password")).isFalse();
        assertThat(config.has("accessToken")).isFalse();
    }

    @Test
    void typedFileUploadShouldKeepAuthorizationDateColumnAndNullLabel() {
        var body = new FileUploadService.FileUploadResult(
            "/host/file-218", "/container/file-218", "xlsx",
            List.of(
                new FileUploadService.FileColumn("authorization_date", "string", "授权日期"),
                new FileUploadService.FileColumn("patent_name", "string", null)
            ),
            "patent.xlsx", "file-218", "batch-218", "Sheet1", 0,
            List.of(new FileUploadService.SheetMetadata(0, "Sheet1", 100)),
            "test-v1", true, "file-hash-218", 123L, 100, 0,
            List.of(List.of("2026-11-03", "专利")), null, "ods_patent_register"
        );

        JsonNode result = (JsonNode) advice.beforeBodyWrite(body, null, MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, null, null);

        assertThat(result.path("columns").size()).isEqualTo(2);
        assertThat(result.path("columns").get(0).path("name").asText()).isEqualTo("authorization_date");
        assertThat(result.path("columns").get(0).path("label").asText()).isEqualTo("授权日期");
        assertThat(result.path("columns").get(1).path("label").isNull()).isTrue();
        assertThat(result.path("fileId").asText()).isEqualTo("file-218");
    }

    @Test
    void typedFileUploadShouldStillRedactCredentialTextWithinColumnLabels() {
        var body = new FileUploadService.FileUploadResult(
            "/host/file-218", "/container/file-218", "xlsx",
            List.of(new FileUploadService.FileColumn("authorization_date", "string", "password=opaque-password")),
            "patent.xlsx", "file-218", "batch-218", "Sheet1", 0, List.of(),
            "test-v1", true, "file-hash-218", 123L, 100, 0, List.of(), null, "ods_patent_register"
        );

        JsonNode result = (JsonNode) advice.beforeBodyWrite(body, null, MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, null, null);

        assertThat(result.path("columns").size()).isEqualTo(1);
        assertThat(result.path("columns").get(0).path("name").asText()).isEqualTo("authorization_date");
        assertThat(result.path("columns").get(0).path("label").asText()).isEqualTo("password=[redacted]");
        assertThat(result.toString()).doesNotContain("opaque-password");
    }

    @Test
    void typedOdsReadinessEvidenceShouldKeepEveryModelColumnOfTheBoundTarget() throws Exception {
        JsonNode target = objectMapper.readTree(
            """
            {"schemaVersion":1,"modelSpecId":"615777c9-1ff3-329d-a26a-2b4f1fa501b6","tableName":"ods_patent_register",
             "columns":[
               {"name":"patent_name","dataType":"text","nullable":true,"primaryKey":false},
               {"name":"authorization_date","dataType":"text","nullable":true,"primaryKey":false},
               {"name":"secret_level","dataType":"text","nullable":true,"primaryKey":false}
             ]}
            """
        );
        var body = new OdsReadinessEvidenceResource.Evidence(
            true, 38L, 48L, "b".repeat(64), null, 100L, target
        );

        JsonNode result = (JsonNode) advice.beforeBodyWrite(body, null, MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, null, null);

        assertThat(result.path("target")).isEqualTo(target);
        assertThat(result.path("rowsWritten").asLong()).isEqualTo(100L);
    }

    @Test
    void typedOdsReadinessEvidenceShouldStillDropCredentialsDisguisedAsColumns() throws Exception {
        JsonNode target = objectMapper.readTree(
            """
            {"columns":[
               {"name":"authorization_date","dataType":"text","nullable":true,"primaryKey":false},
               {"name":"Authorization","value":"Bearer opaque-token"},
               {"name":"authorization_date","dataType":"text","nullable":true,"primaryKey":false,"value":"opaque-password"}
             ],
             "headers":[{"name":"Authorization","value":"Bearer opaque-token"}]}
            """
        );
        var body = new OdsReadinessEvidenceResource.Evidence(
            true, 38L, 48L, "b".repeat(64), null, 100L, target
        );

        JsonNode result = (JsonNode) advice.beforeBodyWrite(body, null, MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, null, null);

        assertThat(result.path("target").path("columns").size()).isEqualTo(1);
        assertThat(result.path("target").path("columns").get(0).path("name").asText()).isEqualTo("authorization_date");
        assertThat(result.path("target").path("headers").isEmpty()).isTrue();
        assertThat(result.toString()).doesNotContain("opaque-token").doesNotContain("opaque-password");
    }

    @Test
    void untypedTargetColumnsShouldNotReceiveTheReadinessException() throws Exception {
        JsonNode body = objectMapper.readTree(
            """
            {"target":{"columns":[{"name":"authorization_date","dataType":"text","nullable":true,"primaryKey":false}]}}
            """
        );

        JsonNode result = (JsonNode) advice.beforeBodyWrite(body, null, MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, null, null);

        assertThat(result.path("target").path("columns").isEmpty()).isTrue();
    }

    @Test
    void untypedColumnsAndFakeUploadWrappersShouldNotReceiveSchemaExceptions() {
        Object body = Map.of(
            "columns", List.of(Map.of("name", "authorization_date", "type", "string", "label", "授权日期")),
            "extra", Map.of("columns", List.of(Map.of("name", "Authorization", "value", "opaque-password"))),
            "fileUpload", Map.of("columns", List.of(Map.of("name", "authorization_date", "type", "string")))
        );

        JsonNode result = (JsonNode) advice.beforeBodyWrite(body, null, MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, null, null);

        assertThat(result.path("columns").isEmpty()).isTrue();
        assertThat(result.path("extra").path("columns").isEmpty()).isTrue();
        assertThat(result.path("fileUpload").path("columns").isEmpty()).isTrue();
        assertThat(result.toString()).doesNotContain("opaque-password");
    }
}
