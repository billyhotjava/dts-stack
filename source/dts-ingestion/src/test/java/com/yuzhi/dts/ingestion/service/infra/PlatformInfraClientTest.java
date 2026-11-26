package com.yuzhi.dts.ingestion.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionSchemaSnapshot;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties;
import com.yuzhi.dts.ingestion.repository.IngestionSchemaSnapshotRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class PlatformInfraClientTest {

    private static final UUID DATA_SOURCE_ID = UUID.fromString("2b0fce68-0c78-41f4-9c63-0f6d1e9292e1");

    private final IngestionSettingsService settingsService = org.mockito.Mockito.mock(IngestionSettingsService.class);
    private final IngestionSchemaSnapshotRepository schemaSnapshotRepository = org.mockito.Mockito.mock(
        IngestionSchemaSnapshotRepository.class
    );

    private static final String SUCCESS_BODY =
        """
        {
          "status": 200,
          "data": {
            "id": "2b0fce68-0c78-41f4-9c63-0f6d1e9292e1",
            "name": "ERP PostgreSQL",
            "type": "POSTGRESQL",
            "jdbcUrl": "jdbc:postgresql://pg.test:5432/erp",
            "username": "erp_reader",
            "props": {"schema": "public"},
            "secrets": {"password": "plain-secret"},
            "status": "ACTIVE"
          }
        }
        """;

    private PlatformInfraClient buildClient(IngestionOutboundPlatformProperties props) {
        return new PlatformInfraClient(new RestTemplateBuilder(), settingsService, new ObjectMapper(), props, schemaSnapshotRepository);
    }

    private MockRestServiceServer bindServer(PlatformInfraClient client) {
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        return MockRestServiceServer.bindTo(restTemplate).build();
    }

    private IngestionOutboundPlatformProperties props(String token) {
        IngestionOutboundPlatformProperties p = new IngestionOutboundPlatformProperties();
        p.setBaseUrl("http://platform.test");
        p.setApiPath("/api");
        p.setServiceToken(token);
        p.setServiceName("dts-ingestion");
        return p;
    }

    @BeforeEach
    void setUp() {
        // 默认 settings 含历史运行参数；部署配置中的 pairwise token 仍须保持最高优先级。
        when(settingsService.getSettings(IngestionSettingsService.SERVICE_PLATFORM))
            .thenReturn(
                new IngestionSettingsService.SettingsSnapshot(
                    Map.of("baseUrl", "http://platform.test", "apiPath", "/api", "serviceToken", "db-runtime-secret")
                )
            );
    }

    @Test
    void fetchOdsTemplateUsesRequestedRevision() {
        PlatformInfraClient client = buildClient(props("env-runtime-secret"));
        MockRestServiceServer server = bindServer(client);
        String templateId = "5ac56f36-b41f-456d-a970-cb2ebd80afb5";
        server
            .expect(requestTo("http://platform.test/api/internal/modeling/ods-templates/" + templateId + "?revision=2"))
            .andExpect(method(GET))
            .andExpect(header("X-DTS-Service-Token", "env-runtime-secret"))
            .andRespond(withSuccess("""
                {"status":200,"data":{"revision":2,"columns":[{"name":"id","identity":true}]}}
                """, MediaType.APPLICATION_JSON));

        var template = client.fetchOdsTemplate(templateId, 2);

        assertThat(template.path("revision").asInt()).isEqualTo(2);
        assertThat(template.path("columns").get(0).path("identity").asBoolean()).isTrue();
        server.verify();
    }

    @Test
    void fetchDataSourceDetailUsesRuntimeEndpointWithConfiguredToken() {
        // 部署配置中的 pairwise token 必须优先，避免历史 settings 密钥覆盖轮换后的凭据。
        PlatformInfraClient client = buildClient(props("env-runtime-secret"));
        MockRestServiceServer server = bindServer(client);
        server
            .expect(requestTo("http://platform.test/api/infra/data-sources/" + DATA_SOURCE_ID + "/runtime-detail"))
            .andExpect(method(GET))
            .andExpect(header("X-DTS-Service", "dts-ingestion"))
            .andExpect(header("X-DTS-Service-Token", "env-runtime-secret"))
            .andRespond(withSuccess(SUCCESS_BODY, MediaType.APPLICATION_JSON));

        PlatformInfraClient.DataSourceDetail detail = client.fetchDataSourceDetail(DATA_SOURCE_ID);

        assertThat(detail.name()).isEqualTo("ERP PostgreSQL");
        server.verify();
    }

    @Test
    void fetchDataSourceDetailDoesNotReadLegacyDatabaseTokenWhenDeploymentTokenBlank() {
        PlatformInfraClient client = buildClient(props(null));
        MockRestServiceServer server = bindServer(client);
        server
            .expect(requestTo("http://platform.test/api/infra/data-sources/" + DATA_SOURCE_ID + "/runtime-detail"))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess(SUCCESS_BODY, MediaType.APPLICATION_JSON));

        client.fetchDataSourceDetail(DATA_SOURCE_ID);
        server.verify();
    }

    @Test
    void fetchDataSourceDetailOmitsTokenHeaderWhenAllSourcesEmpty() {
        // 既没 settings.serviceToken,也没 properties.serviceToken
        when(settingsService.getSettings(IngestionSettingsService.SERVICE_PLATFORM))
            .thenReturn(
                new IngestionSettingsService.SettingsSnapshot(
                    Map.of("baseUrl", "http://platform.test", "apiPath", "/api")
                )
            );
        PlatformInfraClient client = buildClient(props(null));
        MockRestServiceServer server = bindServer(client);
        server
            .expect(requestTo("http://platform.test/api/infra/data-sources/" + DATA_SOURCE_ID + "/runtime-detail"))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess(SUCCESS_BODY, MediaType.APPLICATION_JSON));

        client.fetchDataSourceDetail(DATA_SOURCE_ID);
        server.verify();
    }

    @Test
    void fetchDataSourceDetailUsesPropertiesBaseUrlWhenSettingsLackIt() {
        // settings 不含 baseUrl → 走 properties.baseUrl；鉴权仍以部署配置为准。
        when(settingsService.getSettings(IngestionSettingsService.SERVICE_PLATFORM))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of("serviceToken", "tok")));
        IngestionOutboundPlatformProperties p = props("env-runtime-secret");
        p.setBaseUrl("http://from-properties.test");
        PlatformInfraClient client = buildClient(p);
        MockRestServiceServer server = bindServer(client);
        server
            .expect(requestTo("http://from-properties.test/api/infra/data-sources/" + DATA_SOURCE_ID + "/runtime-detail"))
            .andExpect(header("X-DTS-Service-Token", "env-runtime-secret"))
            .andRespond(withSuccess(SUCCESS_BODY, MediaType.APPLICATION_JSON));

        client.fetchDataSourceDetail(DATA_SOURCE_ID);
        server.verify();
    }

    @Test
    void qualityTriggerPreservesHttpFailureForRetryClassification() {
        PlatformInfraClient client = buildClient(props("env-runtime-secret"));
        MockRestServiceServer server = bindServer(client);
        server.expect(requestTo("http://platform.test/api/governance/quality/runs"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            client.triggerQualityWorkflowByPolicyRef("dataset:" + DATA_SOURCE_ID, "INGESTION", "203"))
            .isInstanceOf(org.springframework.web.client.HttpServerErrorException.class);
        server.verify();
    }

    @Test
    void lineageNotificationReplaysTheOriginalAttemptCreationTime() {
        PlatformInfraClient client = buildClient(props("env-runtime-secret"));
        MockRestServiceServer server = bindServer(client);
        IngestionTask task = new IngestionTask();
        task.setId(31L);
        task.setName("orders");
        task.setSourceType("postgresql");
        task.setSourceDataSourceId(DATA_SOURCE_ID);
        IngestionExecution execution = new IngestionExecution();
        execution.setId(1000L);
        execution.setExecutionId("original-run");
        execution.setBatchId("original-batch");
        execution.setStatus("success");
        execution.setCreatedAt(Instant.parse("2026-11-15T03:04:05.123456Z"));
        server.expect(org.springframework.test.web.client.ExpectedCount.twice(),
                requestTo("http://platform.test/api/catalog/lineage/ingestion-executions"))
            .andExpect(method(POST))
            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                .jsonPath("$.execution.createdAt").value("2026-11-15T03:04:05.123456Z"))
            .andRespond(withSuccess("{\"status\":200,\"data\":{\"synced\":true}}", MediaType.APPLICATION_JSON));
        assertThat(client.syncIngestionExecutionLineage(task, execution)).isTrue();
        assertThat(client.syncIngestionExecutionLineage(task, execution)).isTrue();
        server.verify();
    }

    @Test
    void triggerQualityWorkflowReturnsAggregateAndRuleRunIdentities() {
        PlatformInfraClient client = buildClient(props("env-runtime-secret"));
        MockRestServiceServer server = bindServer(client);
        String datasetId = "00000000-0000-0000-0000-000000000021";
        server
            .expect(requestTo("http://platform.test/api/governance/quality/runs"))
            .andExpect(method(POST))
            .andExpect(header("Idempotency-Key", "ingestion-quality:" + datasetId + ":203"))
            .andExpect(header("X-Quality-Trigger-Ref", "ingestion:203"))
            .andRespond(
                withSuccess(
                    "{\"status\":200,\"data\":[{\"id\":\"quality-run-21\",\"jobId\":\"quality-workflow-21\"}]}",
                    MediaType.APPLICATION_JSON
                ).header("X-Quality-Workflow-Id", "quality-workflow-21")
            );

        PlatformInfraClient.QualityWorkflowReceipt receipt = client.triggerQualityWorkflowByPolicyRef(
            "dataset:" + datasetId,
            "INGESTION",
            "203"
        );

        assertThat(receipt.workflowId()).isEqualTo("quality-workflow-21");
        assertThat(receipt.qualityRunId()).isEqualTo("quality-run-21");
        server.verify();
    }

    @Test
    void syncIngestionExecutionLineageIncludesRowCountFacets() {
        IngestionSchemaSnapshot snapshot = new IngestionSchemaSnapshot();
        snapshot.setSourceSchema("erp");
        snapshot.setSourceTable("orders");
        snapshot.setOdsSchema("ods");
        snapshot.setOdsTable("ods_orders");
        snapshot.setSchemaFingerprint("schema-fingerprint-100");
        when(schemaSnapshotRepository.findByExecution_IdOrderByCreatedDateDesc(100L)).thenReturn(List.of(snapshot));
        PlatformInfraClient client = buildClient(props("env-runtime-secret"));
        MockRestServiceServer server = bindServer(client);
        server
            .expect(requestTo("http://platform.test/api/catalog/lineage/ingestion-executions"))
            .andExpect(method(POST))
            .andExpect(content().string(allOf(
                containsString("\"rowsRead\":10"),
                containsString("\"rowsWritten\":9"),
                containsString("\"taskRevision\":\"2026-07-24T07:00:00Z\""),
                containsString("\"executionSequence\":100"),
                containsString("\"sourceTables\""),
                containsString("\"targetTables\""),
                containsString("\"schemaSnapshots\""),
                containsString("\"schemaFingerprint\":\"schema-fingerprint-100\"")
            )))
            .andRespond(withSuccess("{\"status\":200,\"data\":{\"synced\":true}}", MediaType.APPLICATION_JSON));

        boolean synced = client.syncIngestionExecutionLineage(apiTask(), apiExecution());

        assertThat(synced).isTrue();
        server.verify();
    }

    @Test
    void syncIngestionExecutionLineageCarriesLandingProvenance() {
        when(schemaSnapshotRepository.findByExecution_IdOrderByCreatedDateDesc(100L)).thenReturn(List.of());
        PlatformInfraClient client = buildClient(props("env-runtime-secret"));
        MockRestServiceServer server = bindServer(client);
        server
            .expect(requestTo("http://platform.test/api/catalog/lineage/ingestion-executions"))
            .andExpect(method(POST))
            .andExpect(content().string(allOf(
                containsString("\"createdBy\":\"xiezm\""),
                containsString("\"classificationSeal\":{\"subjectType\":\"ASSET\""),
                containsString("\"fieldClassifications\":{\"plan_code\":\"DATA_INTERNAL\"}")
            )))
            .andRespond(withSuccess("{\"status\":200,\"data\":{\"synced\":true}}", MediaType.APPLICATION_JSON));
        IngestionTask task = new IngestionTask();
        task.setId(11L);
        task.setName("node-plan-file");
        task.setSourceType("csv");
        task.setDestinationType("postgreswriter");
        task.setCreatedBy("xiezm");
        task.setClassificationSeal(
            JsonNodeFactory.instance.objectNode().put("subjectType", "ASSET").put("subjectKey", "ingestion-file:abc")
        );
        task.setFieldClassifications(JsonNodeFactory.instance.objectNode().put("plan_code", "DATA_INTERNAL"));

        assertThat(client.syncIngestionExecutionLineage(task, apiExecution())).isTrue();
        server.verify();
    }

    @Test
    void failedLandingDoesNotCallCatalogOrEmitOpenLineageEvidence() {
        PlatformInfraClient client = buildClient(props("env-runtime-secret"));
        MockRestServiceServer server = bindServer(client);
        IngestionExecution failedExecution = apiExecution();
        failedExecution.setStatus("failed");

        assertThat(client.syncIngestionExecutionLineage(apiTask(), failedExecution)).isFalse();
        assertThat(client.emitIngestionOpenLineageEvent(apiTask(), failedExecution)).isFalse();
        server.verify();
    }

    @Test
    void emitIngestionOpenLineageEventPostsRowCountFacets() {
        PlatformInfraClient client = buildClient(props("env-runtime-secret"));
        MockRestServiceServer server = bindServer(client);
        server
            .expect(requestTo("http://platform.test/api/internal/lineage/openlineage"))
            .andExpect(method(POST))
            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                .jsonPath("$.job.name").value("ingestion-task-10"))
            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                .jsonPath("$.facets.dtsIngestion.taskName").value("orders-api"))
            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                .jsonPath("$.facets.dtsIngestion.sourceType").value("httpreader"))
            .andExpect(content().string(allOf(
                containsString("\"eventType\":\"COMPLETE\""),
                containsString("\"namespace\":\"dts-ingestion\""),
                containsString("\"rowCount\""),
                containsString("\"rowsRead\":10"),
                containsString("\"rowsWritten\":9"),
                containsString("\"inputs\""),
                containsString("\"outputs\"")
            )))
            .andRespond(withSuccess("{\"jobId\":\"native-job-10\",\"runId\":\"api-100\",\"deliveryStatus\":\"REGISTERED\"}", MediaType.APPLICATION_JSON));

        boolean emitted = client.emitIngestionOpenLineageEvent(apiTask(), apiExecution());

        assertThat(emitted).isTrue();
        server.verify();
    }

    @Test
    void nativeTransientHttpFailurePreservesItsTypeForBoundedDeliveryRetry() {
        var client = buildClient(props("env-runtime-secret"));
        var server = bindServer(client);
        server.expect(requestTo("http://platform.test/api/internal/lineage/openlineage"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.emitIngestionOpenLineageEvent(apiTask(), apiExecution()))
            .isInstanceOf(org.springframework.web.client.HttpServerErrorException.class);
        server.verify();
    }

    @Test
    void successfulHttpStatusWithoutTheOriginalEventAckCannotBecomeDelivered() {
        var client = buildClient(props("env-runtime-secret"));
        var server = bindServer(client);
        server.expect(requestTo("http://platform.test/api/internal/lineage/openlineage"))
            .andRespond(withSuccess("{\"status\":200}", MediaType.APPLICATION_JSON));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.emitIngestionOpenLineageEvent(apiTask(), apiExecution()))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("未确认原执行");
        server.verify();
    }

    @Test
    void acceptedSupersededEventKeepsTheOriginalRunIdentity() {
        var client = buildClient(props("env-runtime-secret"));
        var server = bindServer(client);
        server.expect(requestTo("http://platform.test/api/internal/lineage/openlineage"))
            .andRespond(withSuccess("{\"runId\":\"api-100\",\"deliveryStatus\":\"SUPERSEDED\"}", MediaType.APPLICATION_JSON));
        assertThat(client.emitIngestionOpenLineageEvent(apiTask(), apiExecution())).isTrue();
        server.verify();
    }

    @Test
    void missingOriginalCompletionTimeDoesNotInventANewEventTime() {
        var client = buildClient(props("env-runtime-secret"));
        var server = bindServer(client);
        var execution = apiExecution();
        execution.setEndTime(null);
        assertThat(client.emitIngestionOpenLineageEvent(apiTask(), execution)).isFalse();
        server.verify();
    }

    @Test
    void anUnpersistedExecutionCannotInventANativeRunIdentity() {
        var client = buildClient(props("env-runtime-secret"));
        var server = bindServer(client);
        var execution = apiExecution();
        execution.setId(null);
        execution.setExecutionId(null);
        assertThat(client.emitIngestionOpenLineageEvent(apiTask(), execution)).isFalse();
        server.verify();
    }

    @Test
    void catalogHttpFailureRetainsItsStatusForBoundedDeliveryRetry() {
        var client = buildClient(props("env-runtime-secret"));
        var server = bindServer(client);
        server.expect(requestTo("http://platform.test/api/catalog/lineage/ingestion-executions"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.syncIngestionExecutionLineage(apiTask(), apiExecution()))
            .isInstanceOf(org.springframework.web.client.HttpServerErrorException.class);
        server.verify();
    }

    @Test
    void catalogHttpSuccessWithoutAConfirmedMappingIsNotDeliverySuccess() {
        var client = buildClient(props("env-runtime-secret"));
        var server = bindServer(client);
        server.expect(requestTo("http://platform.test/api/catalog/lineage/ingestion-executions"))
            .andRespond(withSuccess("{\"status\":200}", MediaType.APPLICATION_JSON));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.syncIngestionExecutionLineage(apiTask(), apiExecution()))
            .isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void failedSchemaEvidenceReadCannotBecomeAnEmptySuccessfulNotification() {
        var failure = new org.springframework.dao.DataAccessResourceFailureException("snapshot unavailable");
        when(schemaSnapshotRepository.findByExecution_IdOrderByCreatedDateDesc(100L)).thenThrow(failure);
        var client = buildClient(props("env-runtime-secret"));
        var server = bindServer(client);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.syncIngestionExecutionLineage(apiTask(), apiExecution()))
            .isSameAs(failure);
        server.verify();
    }

    private IngestionTask apiTask() {
        IngestionTask task = new IngestionTask();
        task.setId(10L);
        task.setName("orders-api");
        task.setSourceType("httpreader");
        task.setSourceDataSourceId(DATA_SOURCE_ID);
        task.setDestinationType("postgreswriter");
        task.setLastModifiedDate(Instant.parse("2026-07-24T07:00:00Z"));
        return task;
    }

    private IngestionExecution apiExecution() {
        IngestionExecution execution = new IngestionExecution();
        execution.setId(100L);
        execution.setExecutionId("api-100");
        execution.setStatus("success");
        execution.setRowsRead(10L);
        execution.setRowsWritten(9L);
        execution.setSourceTables(JsonNodeFactory.instance.arrayNode().add(JsonNodeFactory.instance.objectNode().put("name", "orders")));
        execution.setEndTime(Instant.parse("2026-07-24T08:00:00Z"));
        execution.setTargetTables(JsonNodeFactory.instance.arrayNode().add(
            JsonNodeFactory.instance.objectNode()
                .put("name", "ods_orders")
                .put("qualifiedName", "ods.ods_orders")
                .put("resourceId", "orders")
                .put("executionId", "api-100")
                .put("landingStatus", "SUCCESS")
                .put("rowsWritten", 9L)
                .put("configChecksum", "sha256:" + "a".repeat(64))
                .put("fieldSnapshotChecksum", "sha256:" + "b".repeat(64))
        ));
        return execution;
    }
}
