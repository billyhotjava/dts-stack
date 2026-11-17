package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRunInputFactsClientTest {
    private final ObjectMapper json=new ObjectMapper();
    private final ModelRunPlanContract.SourceBatch selected=new ModelRunPlanContract.SourceBatch(UUID.randomUUID(),"v1",7,"committed-11",11,null);
    private ObjectNode facts() throws Exception {
        return (ObjectNode)json.readTree("""
            {"schemaVersion":1,"taskId":7,"latestAttempt":{"id":12,"status":"failed"},
             "lastCommittedBatch":{"referenceStatus":"KNOWN","coverageStatus":"UNSPECIFIED", "qualityWorkflowStatus":"FAILED",
              "execution":{"id":11,"status":"success","batchId":"committed-11","rowsWritten":5,"endTime":"2026-11-16T10:00:00Z"},
              "target":{"dataSourceId":"10000000-0000-0000-0000-000000000001","schemaName":"ods","tableName":"payments","environment":"prod"}}}
            """);
    }
    @Test void committedInputRemainsReadableWhenTheLatestAttemptOrQualityCheckFails() throws Exception {
        var value=ModelRunInputFactsClient.requireCommitted(facts(),selected,"prod");
        assertThat(value.executionId()).isEqualTo(11);
        assertThat(value.committedRows()).isEqualTo(5);
        assertThat(value.coverageStatus()).isEqualTo(ModelRunPlanContract.InputCoverage.UNSPECIFIED);
    }
    @Test void anUncommittedOrSupersededBatchIsNeverReplacedByLatestAttempt() throws Exception {
        var document=facts();((ObjectNode)document.path("lastCommittedBatch").path("execution")).put("batchId","new-13");
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document,selected,"prod"))
            .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_BATCH_CHANGED");
    }
    @Test void unknownRowCountOrDifferentEnvironmentIsNotAnEmptySuccessfulInput() throws Exception {
        var document=facts();((ObjectNode)document.path("lastCommittedBatch").path("execution")).remove("rowsWritten");
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document,selected,"prod")).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(facts(),selected,"test")).isInstanceOf(ModelSpecException.class);
    }
    @Test void anExplicitlyCommittedEmptyBatchIsAllowed() throws Exception {
        var document=facts();((ObjectNode)document.path("lastCommittedBatch").path("execution")).put("rowsWritten",0);
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").committedRows()).isZero();
    }
    @Test void physicalObjectIdentityIsPinnedWhenKnownAndNeverInventedWhenMissing() throws Exception {
        var document=facts();
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").objectId()).isNull();
        var target=(ObjectNode)document.path("lastCommittedBatch").path("target");
        target.put("objectId",42);
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").objectId()).isEqualTo(42);
        target.put("objectId",0);
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document,selected,"prod"))
            .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_FACTS_UNAVAILABLE");
    }
    @Test void coverageDeclarationsDoNotBecomeContinuousHistoryOrDefaultToComplete() throws Exception {
        var document=facts();
        var committed=(ObjectNode)document.path("lastCommittedBatch");
        committed.put("coverageStatus","AS_OF");
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").coverageStatus())
            .isEqualTo(ModelRunPlanContract.InputCoverage.AS_OF);
        committed.put("coverageStatus","RANGE");
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").coverageStatus())
            .isEqualTo(ModelRunPlanContract.InputCoverage.RANGE);
        committed.remove("coverageStatus");
        assertThat(ModelRunInputFactsClient.requireCommitted(document,selected,"prod").coverageStatus())
            .isEqualTo(ModelRunPlanContract.InputCoverage.UNKNOWN);
    }

    @Test void forwardsAuthenticatedUserHeadersAndMapsForbiddenWithoutPromotingToOpAdmin() {
        var props = new com.yuzhi.dts.platform.config.DtsIngestionProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://ingestion.internal");
        props.setServiceName("dts-platform");
        props.setServiceToken("pair-secret");
        var client = new ModelRunInputFactsClient(new org.springframework.boot.web.client.RestTemplateBuilder(), props);
        var restTemplate = (org.springframework.web.client.RestTemplate) org.springframework.test.util.ReflectionTestUtils.getField(client, "http");
        var server = org.springframework.test.web.client.MockRestServiceServer.createServer(restTemplate);

        var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
            "alice", "n/a", java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER")));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            server.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo("http://ingestion.internal/api/ingestion/tasks/7/facts"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-DTS-Service", "dts-platform"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-DTS-User", "alice"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-DTS-Roles", "ROLE_USER"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withStatus(org.springframework.http.HttpStatus.FORBIDDEN));

            assertThatThrownBy(() -> client.read(selected, "prod"))
                .isInstanceOf(ModelSpecException.class)
                .satisfies(ex -> {
                    var mse = (ModelSpecException) ex;
                    assertThat(mse.code()).isEqualTo("MODEL_RUN_INPUT_FACTS_FORBIDDEN");
                    assertThat(mse.kind()).isEqualTo(ModelSpecException.Kind.FORBIDDEN);
                });
            server.verify();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test void rejectsAmbiguousMultiTableTaskWithExplicitReasonAndSupportsDefaultLakeFallback() throws Exception {
        var multiTable = facts();
        var target = (ObjectNode) multiTable.path("lastCommittedBatch").path("target");
        target.remove("tableName");
        var tables = ((ObjectNode) multiTable.path("lastCommittedBatch")).putArray("targetTables");
        tables.addObject().put("qualifiedName", "ods.orders");
        tables.addObject().put("qualifiedName", "ods.order_items");
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(multiTable, selected, "prod"))
            .isInstanceOf(ModelSpecException.class)
            .satisfies(ex -> {
                assertThat(((ModelSpecException) ex).code()).isEqualTo("MODEL_RUN_INPUT_MULTI_TABLE_UNSUPPORTED");
                assertThat(ex.getMessage()).contains("多张目标表");
            });

        var defaultLakeDoc = facts();
        var defaultTarget = (ObjectNode) defaultLakeDoc.path("lastCommittedBatch").path("target");
        defaultTarget.remove("dataSourceId");
        defaultTarget.remove("schemaName");
        defaultTarget.put("tableName", "ods.payments");
        UUID fallbackLake = UUID.fromString("20000000-0000-0000-0000-000000000099");
        var resolved = ModelRunInputFactsClient.requireCommitted(defaultLakeDoc, selected, "prod", fallbackLake);
        assertThat(resolved.dataSourceId()).isEqualTo(fallbackLake.toString());
        assertThat(resolved.schemaName()).isEqualTo("ods");
        assertThat(resolved.tableName()).isEqualTo("payments");
    }
}
