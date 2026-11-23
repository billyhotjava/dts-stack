package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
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

    @Test void rejectsMultiTableReceiptsEvenWhenAnExplicitTableNameExists() throws Exception {
        var document = facts();
        var tables = ((ObjectNode) document.path("lastCommittedBatch")).putArray("targetTables");
        tables.addObject().put("qualifiedName", "ods.payments");
        tables.addObject().put("qualifiedName", "ods.items");
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document, selected, "prod"))
            .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_MULTI_TABLE_UNSUPPORTED");
        ((ObjectNode) document.path("lastCommittedBatch").path("target")).remove("tableName");
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document, selected, "prod"))
            .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_MULTI_TABLE_UNSUPPORTED");
    }

    @Test void acceptsDuplicateReferencesToOnePhysicalTableAndRejectsContradictoryReceipts() throws Exception {
        var document = facts();
        var tables = ((ObjectNode) document.path("lastCommittedBatch")).putArray("targetTables");
        tables.addObject().put("qualifiedName", "ods.payments");
        tables.addObject().put("name", "payments");
        assertThat(ModelRunInputFactsClient.requireCommitted(document, selected, "prod").tableName()).isEqualTo("payments");
        tables.removeAll().addObject().put("qualifiedName", "ods.items");
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document, selected, "prod"))
            .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_FACTS_UNAVAILABLE");
        ((ObjectNode) document.path("lastCommittedBatch").path("target")).remove("tableName");
        assertThat(ModelRunInputFactsClient.requireCommitted(document, selected, "prod").tableName()).isEqualTo("items");
    }

    @Test void missingHistoricalDataSourceIsUnavailableRatherThanResolvedFromCurrentDefaults() throws Exception {
        var document = facts();
        ((ObjectNode) document.path("lastCommittedBatch").path("target")).remove("dataSourceId");
        assertThatThrownBy(() -> ModelRunInputFactsClient.requireCommitted(document, selected, "prod"))
            .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_FACTS_UNAVAILABLE");
    }

    @Test void discoversPinnedTargetsInOneCallAndReadsTheExplicitOlderExecution() throws Exception {
        var props = new com.yuzhi.dts.platform.config.DtsIngestionProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://ingestion.internal");
        props.setServiceName("dts-platform");
        props.setServiceToken("pair-secret");
        var client = new ModelRunInputFactsClient(new org.springframework.boot.web.client.RestTemplateBuilder(), props);
        var http = (RestTemplate) ReflectionTestUtils.getField(client, "http");
        var server = MockRestServiceServer.createServer(http);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "alice", "n/a", List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        try {
            var earlier = facts();
            var later = facts();
            ((ObjectNode) later.path("lastCommittedBatch").path("execution"))
                .put("id", 12).put("batchId", "committed-12").put("endTime", "2026-11-17T10:00:00Z");
            var document = json.createArrayNode();
            for (var receipt : List.of(earlier, later)) {
                document.addObject().put("taskId", 7).set("committedBatch", receipt.path("lastCommittedBatch"));
            }

            server.expect(requestTo("http://ingestion.internal/api/ingestion/committed-batches/search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-DTS-User", "alice"))
                .andExpect(content().json("""
                    {"dataSourceId":"10000000-0000-0000-0000-000000000001","environment":"prod",
                     "tables":[{"schema":"ods","table":"payments"},{"schema":"ods","table":"items"}]}
                    """))
                .andRespond(withSuccess(document.toString(), MediaType.APPLICATION_JSON));
            server.expect(requestTo("http://ingestion.internal/api/ingestion/tasks/7/facts/committed-batches/11?environment=prod"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-DTS-User", "alice"))
                .andRespond(withSuccess(earlier.toString(), MediaType.APPLICATION_JSON));
            server.expect(requestTo("http://ingestion.internal/api/ingestion/tasks/7/facts/committed-batches/11?environment=prod"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

            var missingSource = UUID.randomUUID();
            var batches = client.committedBatches(UUID.fromString("10000000-0000-0000-0000-000000000001"), "prod", List.of(
                new ModelRunInputFactsClient.BatchSource(selected.sourceBindingId(), selected.resolvedVersion(), "ods.payments"),
                new ModelRunInputFactsClient.BatchSource(missingSource, "v1", "ods.items")));
            assertThat(batches).containsOnlyKeys(selected.sourceBindingId());
            assertThat(batches.get(selected.sourceBindingId())).extracting(ModelRunPlanContract.InputFact::executionId)
                .containsExactly(12L, 11L);
            assertThat(client.readForRunPlan(selected, "prod")).isEqualTo(batches.get(selected.sourceBindingId()).getLast());
            assertThatThrownBy(() -> client.readForRunPlan(selected, "prod")).isInstanceOf(ModelSpecException.class)
                .extracting("code").isEqualTo("MODEL_RUN_INPUT_TASK_NOT_FOUND");
            server.verify();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test void scheduledFactsUseOnlyTheApprovedInputTaskScopeWithoutForwardingAnAdminIdentity() throws Exception {
        var props = new com.yuzhi.dts.platform.config.DtsIngestionProperties();
        props.setEnabled(true); props.setBaseUrl("http://ingestion.internal");
        props.setServiceName("dts-platform"); props.setServiceToken("pair-secret");
        var client = new ModelRunInputFactsClient(new org.springframework.boot.web.client.RestTemplateBuilder(), props);
        var http = (org.springframework.web.client.RestTemplate) org.springframework.test.util.ReflectionTestUtils.getField(client, "http");
        var server = org.springframework.test.web.client.MockRestServiceServer.createServer(http);
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        context.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
            "service:dts-airflow", "n/a", java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_SERVICE_INTERNAL"))));
        UUID plan = UUID.randomUUID();
        try {
            assertThatThrownBy(() -> client.read(selected, "prod"))
                .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_FACTS_FORBIDDEN");
            try (var system = ModelingSystemExecution.open("t", plan)) {
                assertThatThrownBy(() -> client.read(selected, "prod"))
                    .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_FACTS_FORBIDDEN");
                assertThatThrownBy(() -> ModelingSystemExecution.inputs("other-tenant", plan, java.util.Set.of(7L)))
                    .isInstanceOf(ModelSpecException.class);
                try (var inputs = ModelingSystemExecution.inputs("t", plan, java.util.Set.of(7L))) {
                    server.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo("http://ingestion.internal/internal/modeling/input-facts/7"))
                        .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-DTS-Service", "dts-platform"))
                        .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-DTS-Service-Token", "pair-secret"))
                        .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist("X-DTS-User"))
                        .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist("X-DTS-Roles"))
                        .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess(facts().toString(), org.springframework.http.MediaType.APPLICATION_JSON));
                    assertThat(client.read(selected, "prod").committedRows()).isEqualTo(5);
                    assertThatThrownBy(() -> client.latest(UUID.randomUUID(), "v1", 8, "prod"))
                        .isInstanceOf(ModelSpecException.class).extracting("code").isEqualTo("MODEL_RUN_INPUT_FACTS_FORBIDDEN");
                    server.verify();
                }
                assertThat(ModelingSystemExecution.permitsInput(7)).isFalse();
            }
            assertThat(ModelingSystemExecution.active()).isFalse();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }
}
