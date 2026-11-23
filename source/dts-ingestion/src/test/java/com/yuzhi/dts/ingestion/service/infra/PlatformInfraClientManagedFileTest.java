package com.yuzhi.dts.ingestion.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionSchemaSnapshotRepository;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class PlatformInfraClientManagedFileTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void successfulLegacyFileExecutionCarriesOnlyWhitelistedLandingConfiguration() throws Exception {
        PlatformInfraClient client = client();
        MockRestServiceServer server = server(client);
        server.expect(requestTo("http://platform.test/api/catalog/lineage/ingestion-executions"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-DTS-Service", "dts-ingestion"))
            .andExpect(content().string(allOf(
                containsString("\"_fileLanding\""), containsString("\"targetTable\":\"public.ods_budget\""),
                containsString("\"sourceName\":\"original_name\""), containsString("\"_fileId\":\"managed-file-id\""),
                not(containsString("hidden-password")), not(containsString("secret-host-path")), not(containsString("_fileColumns")))))
            .andRespond(withSuccess("{\"status\":200,\"data\":{\"synced\":true}}", MediaType.APPLICATION_JSON));
        // Older successful file executions have no targetTables; physical confirmation is done server-side.
        assertThat(client.syncIngestionExecutionLineage(task(), execution())).isTrue();
        server.verify();
    }

    @Test
    void unacknowledgedPublicationIsFailureAndSameExecutionMayBeRetried() throws Exception {
        PlatformInfraClient client = client();
        MockRestServiceServer server = server(client);
        server.expect(requestTo("http://platform.test/api/catalog/lineage/ingestion-executions"))
            .andRespond(withSuccess("{\"status\":200,\"data\":{\"synced\":false}}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://platform.test/api/catalog/lineage/ingestion-executions"))
            .andRespond(withSuccess("{\"status\":200,\"data\":{\"synced\":true}}", MediaType.APPLICATION_JSON));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.syncIngestionExecutionLineage(task(), execution()))
            .isInstanceOf(IllegalStateException.class);
        assertThat(client.syncIngestionExecutionLineage(task(), execution())).isTrue();
        server.verify();
    }

    @Test
    void failedServerPublicationCannotBeReportedAsSuccessful() throws Exception {
        PlatformInfraClient client = client();
        MockRestServiceServer server = server(client);
        server.expect(requestTo("http://platform.test/api/catalog/lineage/ingestion-executions"))
            .andRespond(withServerError());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.syncIngestionExecutionLineage(task(), execution()))
            .isInstanceOf(org.springframework.web.client.HttpServerErrorException.class);
        server.verify();
    }

    @Test
    void targetStructurePolicyFailsClosedOn4xxAndReturnsUnreachableOnlyOn5xx() {
        PlatformInfraClient client = client();
        MockRestServiceServer server = server(client);
        var queries = java.util.List.of(new PlatformInfraClient.TargetPolicyQuery("biadmin", "public", "dwd_orders"));

        server.expect(requestTo("http://platform.test/api/internal/modeling/ingestion-targets/structure-policy"))
            .andRespond(withBadRequest().body("{\"code\":\"ODS_TARGET_IDENTITY_REQUIRED\"}").contentType(MediaType.APPLICATION_JSON));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.inspectTargetStructurePolicy(null, queries, 1L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TARGET_POLICY_REJECTED");
        server.verify();

        MockRestServiceServer server5xx = server(client);
        server5xx.expect(requestTo("http://platform.test/api/internal/modeling/ingestion-targets/structure-policy"))
            .andRespond(withServerError());
        assertThat(client.inspectTargetStructurePolicy(null, queries, 1L).platformReachable()).isFalse();
        server5xx.verify();
    }

    @Test
    void managedStgRequiresAnExplicitBooleanOnAnIndividualPolicyItem() {
        PlatformInfraClient client = client();
        MockRestServiceServer server = server(client);
        var views = List.of(
            new PlatformInfraClient.TargetPolicyQuery("biadmin", "public", "stg_orders"),
            new PlatformInfraClient.TargetPolicyQuery("biadmin", "public", "stg_text_flag"),
            new PlatformInfraClient.TargetPolicyQuery("biadmin", "public", "stg_legacy"),
            new PlatformInfraClient.TargetPolicyQuery("biadmin", "public", "ods_orders")
        );
        String endpoint = "http://platform.test/api/internal/modeling/ingestion-targets/structure-policy";
        server.expect(requestTo(endpoint))
            .andRespond(withSuccess("""
                {"data":{"items":[
                    {"database":"biadmin","schema":"public","table":"stg_orders","category":"MODEL_DERIVED","managedStg":true,"modelOwnedOds":false},
                    {"database":"biadmin","schema":"public","table":"stg_text_flag","category":"MODEL_DERIVED","managedStg":"true","modelOwnedOds":"false"},
                    {"database":"biadmin","schema":"public","table":"stg_legacy","category":"MODEL_DERIVED"},
                    {"database":"biadmin","schema":"public","table":"ods_orders","category":"INGESTION_ALLOWED","modelOwnedOds":true}
                ]}}
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(endpoint))
            .andRespond(withSuccess("""
                {"data":{"category":"MODEL_DERIVED","managedStg":true,"modelOwnedOds":false}}
                """, MediaType.APPLICATION_JSON));

        var result = client.inspectTargetStructurePolicy(null, views, 1L);
        assertThat(result.find("public", "stg_orders").managedStg()).isTrue();
        assertThat(result.find("public", "stg_orders").isModelDerived()).isTrue();
        assertThat(result.find("public", "stg_orders").modelOwnedOds()).isFalse();
        assertThat(result.find("public", "stg_text_flag").managedStg()).isFalse();
        assertThat(result.find("public", "stg_text_flag").modelOwnedOds()).isNull();
        assertThat(result.find("public", "stg_legacy").managedStg()).isFalse();
        assertThat(result.find("public", "stg_legacy").modelOwnedOds()).isNull();
        assertThat(result.find("public", "ods_orders").modelOwnedOds()).isTrue();
        assertThat(result.find("public", "ods_orders").ingestionAllowed()).isTrue();
        var aggregate = client.inspectTargetStructurePolicy(null, List.of(views.getFirst()), 1L);
        assertThat(aggregate.find("public", "stg_orders").managedStg()).isFalse();
        assertThat(aggregate.find("public", "stg_orders").modelOwnedOds()).isNull();
        assertThat(aggregate.findExact("biadmin", "public", "stg_orders")).isNull();
        server.verify();
    }

    @Test
    void rebuildPolicyUsesExactPhysicalNamesAndSendsTheInspectedTableOid() {
        PlatformInfraClient client = client();
        MockRestServiceServer server = server(client);
        var queries = List.of(
            new PlatformInfraClient.TargetPolicyQuery("Warehouse", "Sales", "Orders", 108052L),
            new PlatformInfraClient.TargetPolicyQuery("warehouse", "Sales", "Orders"),
            new PlatformInfraClient.TargetPolicyQuery("Warehouse", "Sales", "orders"),
            new PlatformInfraClient.TargetPolicyQuery("Warehouse", "public", "ods_legacy")
        );
        server.expect(requestTo("http://platform.test/api/internal/modeling/ingestion-targets/structure-policy"))
            .andExpect(jsonPath("$.targets[0].database").value("Warehouse"))
            .andExpect(jsonPath("$.targets[0].objectId").value(108052))
            .andExpect(jsonPath("$.targets[1].objectId").doesNotExist())
            .andRespond(withSuccess("""
                {"items":[
                    {"database":"Warehouse","schema":"Sales","table":"Orders","objectId":108052,"modelOwnedOds":true},
                    {"database":"warehouse","schema":"Sales","table":"Orders","objectId":null,"modelOwnedOds":true},
                    {"database":"Warehouse","schema":"Sales","table":"orders","objectId":null,"modelOwnedOds":false},
                    {"database":"Warehouse","table":"ods_legacy","modelOwnedOds":false}
                ]}
                """, MediaType.APPLICATION_JSON));

        var result = client.inspectTargetStructurePolicy(null, queries, 1L);
        assertThat(result.findExact("Warehouse", "Sales", "Orders").modelOwnedOds()).isTrue();
        assertThat(result.findExact("warehouse", "Sales", "Orders").modelOwnedOds()).isTrue();
        assertThat(result.findExact("Warehouse", "Sales", "orders").modelOwnedOds()).isFalse();
        assertThat(result.findExact("Warehouse", "sales", "orders")).isNull();
        assertThat(result.findExact("Warehouse", "public", "ods_legacy").modelOwnedOds()).isNull();
        server.verify();
    }

    @Test
    void rebuildRejectsOwnershipFlagsWithoutTheMatchingObjectIdAcknowledgement() {
        PlatformInfraClient client = client();
        MockRestServiceServer server = server(client);
        var queries = List.of(
            new PlatformInfraClient.TargetPolicyQuery("warehouse", "public", "ods_orders", 108052L),
            new PlatformInfraClient.TargetPolicyQuery("warehouse", "public", "ods_other", 108053L),
            new PlatformInfraClient.TargetPolicyQuery("warehouse", "public", "stg_orders"),
            new PlatformInfraClient.TargetPolicyQuery("warehouse", "public", "stg_other")
        );
        server.expect(requestTo("http://platform.test/api/internal/modeling/ingestion-targets/structure-policy"))
            .andRespond(withSuccess("""
                {"items":[
                    {"database":"warehouse","schema":"public","table":"ods_orders","modelOwnedOds":false},
                    {"database":"warehouse","schema":"public","table":"ods_other","objectId":108052,"modelOwnedOds":false},
                    {"database":"warehouse","schema":"public","table":"stg_orders","category":"MODEL_DERIVED","managedStg":true},
                    {"database":"warehouse","schema":"public","table":"stg_other","objectId":null,"category":"MODEL_DERIVED","managedStg":true}
                ]}
                """, MediaType.APPLICATION_JSON));

        var result = client.inspectTargetStructurePolicy(null, queries, 1L);
        assertThat(result.findExact("warehouse", "public", "ods_orders").modelOwnedOds()).isNull();
        assertThat(result.findExact("warehouse", "public", "ods_other").modelOwnedOds()).isNull();
        assertThat(result.findExact("warehouse", "public", "stg_orders").managedStg()).isFalse();
        assertThat(result.findExact("warehouse", "public", "stg_other").managedStg()).isTrue();
        server.verify();
    }

    private PlatformInfraClient client() {
        var properties = new IngestionOutboundPlatformProperties();
        properties.setBaseUrl("http://platform.test");
        properties.setApiPath("/api");
        properties.setServiceName("dts-ingestion");
        properties.setServiceToken("test-service-token");
        var settings = mock(IngestionSettingsService.class);
        when(settings.getSettings(IngestionSettingsService.SERVICE_PLATFORM))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of()));
        return new PlatformInfraClient(new RestTemplateBuilder(), settings, mapper, properties, mock(IngestionSchemaSnapshotRepository.class));
    }

    private MockRestServiceServer server(PlatformInfraClient client) {
        return MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(client, "restTemplate")).build();
    }

    private IngestionTask task() throws Exception {
        var task = new IngestionTask();
        task.setId(12L);
        task.setSourceType("txtfilereader");
        task.setSourceConfig(mapper.readTree("""
            {"_fileId":"managed-file-id","_originalName":"budget.xlsx","password":"hidden-password",
             "_filePath":"secret-host-path","_fileColumns":[{"name":"raw"}],
             "_fileLanding":{"targetTable":"public.ods_budget","password":"hidden-password",
               "columns":[{"name":"renamed","sourceName":"original_name","label":"original_name","password":"hidden-password"}]}}
            """));
        return task;
    }

    private IngestionExecution execution() {
        var execution = new IngestionExecution();
        execution.setId(100L);
        execution.setExecutionId("file-execution-100");
        execution.setStatus("success");
        return execution;
    }
}
