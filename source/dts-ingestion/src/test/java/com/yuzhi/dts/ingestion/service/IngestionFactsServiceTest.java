package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.domain.IngestionTaskRevision;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor;
import com.yuzhi.dts.ingestion.security.SecurityUtils;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class IngestionFactsServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final IngestionTaskRepository tasks = mock(IngestionTaskRepository.class);
    private final IngestionExecutionRepository executions = mock(IngestionExecutionRepository.class);
    private final IngestionTaskRevisionRepository revisions = mock(IngestionTaskRevisionRepository.class);
    private final ApiIngestionExecutor apiExecutions = mock(ApiIngestionExecutor.class);
    private final IngestionFactsService service = new IngestionFactsService(tasks, executions, revisions, apiExecutions);

    @Test
    void resolvesDestinationDataSourceAliasAndSplitsQualifiedFileLandingTarget() throws Exception {
        UUID dsId = UUID.randomUUID();
        var snapshot = mapper.readTree("""
            {
              "destinationConfig": {"destinationDataSourceId": "%s"},
              "sourceConfig": {"_fileLanding": {"targetTable": "ods.project_payments"}}
            }
            """.formatted(dsId));
        var facts = queryFacts(11L, snapshot, null);
        assertThat(facts.lastCommittedBatch().target().ownership()).isEqualTo("SOURCE_MANAGED");
        assertThat(facts.lastCommittedBatch().target().dataSourceId()).isEqualTo(dsId.toString());
        assertThat(facts.lastCommittedBatch().target().schemaName()).isEqualTo("ods");
        assertThat(facts.lastCommittedBatch().target().tableName()).isEqualTo("project_payments");
    }

    @Test
    void resolvesSingleTableMappingAndDefaultsMissingSchemaToPublic() throws Exception {
        UUID dsId = UUID.randomUUID();
        var snapshot = mapper.readTree("""
            {
              "destinationConfig": {"targetDataSourceId": "%s"},
              "sourceConfig": {},
              "tableMapping": [{"source": "erp.orders", "target": "ods_erp_orders"}]
            }
            """.formatted(dsId));
        var facts = queryFacts(12L, snapshot, null);
        assertThat(facts.lastCommittedBatch().target().dataSourceId()).isEqualTo(dsId.toString());
        assertThat(facts.lastCommittedBatch().target().schemaName()).isEqualTo("public");
        assertThat(facts.lastCommittedBatch().target().tableName()).isEqualTo("ods_erp_orders");
    }

    @Test
    void resolvesSingleApiResourceTargetAndCommittedTargetTablesFallback() throws Exception {
        UUID dsId = UUID.randomUUID();
        var snapshot = mapper.readTree("""
            {
              "destinationConfig": {"dataSourceId": "%s"},
              "sourceConfig": {"resources": [{"resourceId": "orders", "targetTable": "ods.ods_api_orders"}]}
            }
            """.formatted(dsId));
        var facts = queryFacts(13L, snapshot, mapper.readTree("[\"ods.ods_api_orders\"]"));
        assertThat(facts.lastCommittedBatch().target().schemaName()).isEqualTo("ods");
        assertThat(facts.lastCommittedBatch().target().tableName()).isEqualTo("ods_api_orders");
    }

    @Test
    void keepsAmbiguousMultiTableTargetNameNullWhileExposingTargetTablesList() throws Exception {
        UUID dsId = UUID.randomUUID();
        var snapshot = mapper.readTree("""
            {
              "destinationConfig": {"targetDataSourceId": "%s", "schema": "ods"},
              "sourceConfig": {},
              "tableMapping": [
                {"source": "erp.orders", "target": "ods.orders"},
                {"source": "erp.items", "target": "ods.items"}
              ]
            }
            """.formatted(dsId));
        var facts = queryFacts(14L, snapshot, mapper.readTree("[\"ods.orders\", \"ods.items\"]"));
        assertThat(facts.lastCommittedBatch().target().dataSourceId()).isEqualTo(dsId.toString());
        assertThat(facts.lastCommittedBatch().target().schemaName()).isEqualTo("ods");
        assertThat(facts.lastCommittedBatch().target().tableName()).isNull();
        assertThat(facts.lastCommittedBatch().targetTables()).hasSize(2);
    }

    @Test void explicitScalarTargetCannotHideMultiTableExecutionOrMapping() throws Exception {
        var snapshot = mapper.readTree("""
            {"destinationConfig":{"table":"ods.orders", "targetDataSourceId":"10000000-0000-0000-0000-000000000001"},
             "sourceConfig":{"_fileLanding":{"targetTable":"ods.orders"}},
             "tableMapping":[{"target":"ods.orders"},{"target":"ods.items"}]}
            """);
        assertThat(queryFacts(15L, snapshot, null).lastCommittedBatch().target().tableName()).isNull();
        ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot).remove("tableMapping");
        assertThat(queryFacts(16L, snapshot, mapper.readTree("[\"ods.orders\",\"ods.items\"]"))
            .lastCommittedBatch().target().tableName()).isNull();
    }

    @Test void repeatedReferencesToOneTargetAreNotASecondPhysicalTable() throws Exception {
        var snapshot = mapper.readTree("""
            {"destinationConfig":{"schema":"ods"},"tableMapping":[{"target":"orders"},{"target":"ods.orders"}]}
            """);
        assertThat(queryFacts(17L, snapshot, mapper.readTree("[\"orders\",\"ods.orders\"]"))
            .lastCommittedBatch().target().tableName()).isEqualTo("orders");
    }

    @Test void missingHistoricalDataSourceIsKeptUnknownInTheReceipt() throws Exception {
        var snapshot = mapper.readTree("""
            {"destinationConfig":{"table":"ods.orders"},"sourceConfig":{}}
            """);
        assertThat(queryFacts(18L, snapshot, null).lastCommittedBatch().target().dataSourceId()).isNull();
    }

    @Test void listsOnlyVisibleVerifiedSuccessesNewestFirstAcrossTasks() throws Exception {
        authenticate("ROLE_DEPT_DATA_OWNER", "finance");
        UUID targetDb = UUID.randomUUID();
        var shown = task(21L, "finance");
        var other = task(22L, "finance");
        var restricted = task(23L, "sales");
        var valid = revision(shown, 101L, targetDb);
        var otherRevision = revision(other, 102L, targetDb);
        var restrictedRevision = revision(restricted, 103L, targetDb);
        var older = execution(shown, valid, 503L);
        var latest = execution(other, otherRevision, 505L);
        var unauthorized = execution(restricted, restrictedRevision, 506L);
        var aliasedOtherTable = execution(shown, valid, 507L);
        aliasedOtherTable.setTargetTables(mapper.createArrayNode().add("public.contracts").add("public.unrelated"));
        when(executions.findCommittedBatchCandidates(
            eq(targetDb.toString()), eq("dev"), any(String[].class), any(String[].class), eq("finance"), eq(60)
        )).thenReturn(List.of(507L, 506L, 505L, 503L));
        when(executions.findAllById(any())).thenReturn(List.of(older, latest, aliasedOtherTable, unauthorized));
        when(revisions.findAllById(any())).thenReturn(List.of(valid, otherRevision, restrictedRevision));
        when(tasks.findAllById(any())).thenReturn(List.of(shown, other, restricted));

        var search = new IngestionFactsService.BatchSearch(
            targetDb, "dev", List.of(new IngestionFactsService.BatchTarget("public", "contracts"))
        );
        var found = service.searchCommittedBatches(search);

        assertThat(found).extracting(option -> option.committedBatch().execution().id()).containsExactly(505L, 503L);
        assertThat(found).extracting(IngestionFactsService.BatchOption::taskId).containsExactly(22L, 21L);
        assertThat(found).extracting(IngestionFactsService.BatchOption::taskName).containsExactly("task-22", "task-21");
    }

    @Test void rereadsOnlyTheExactSuccessfulExecutionAndFrozenTargetAfterTaskEdit() throws Exception {
        authenticate("ROLE_OP_ADMIN", null);
        UUID targetDb = UUID.randomUUID();
        var current = task(21L, "finance");
        current.setDestinationConfig(mapper.createObjectNode().put("table", "public.current_destination"));
        var historical = revision(current, 101L, targetDb);
        var selected = execution(current, historical, 503L);
        when(executions.findById(503L)).thenReturn(Optional.of(selected));
        when(revisions.findById(101L)).thenReturn(Optional.of(historical));

        var facts = service.getCommittedBatch(21L, 503L, "dev");
        assertThat(facts.lastCommittedBatch().execution().id()).isEqualTo(503L);
        assertThat(facts.lastCommittedBatch().target().tableName()).isEqualTo("contracts");
        assertThat(facts.lastCommittedBatch().target().dataSourceId()).isEqualTo(targetDb.toString());
        assertThatThrownBy(() -> service.getCommittedBatch(22L, 503L, "dev")).hasMessageContaining("404");

        selected.setStatus("failed");
        assertThatThrownBy(() -> service.getCommittedBatch(21L, 503L, "dev")).hasMessageContaining("404");
    }

    @AfterEach void clearActor() {
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String role, String department) {
        var actor = new UsernamePasswordAuthenticationToken("alice", null, List.of(new SimpleGrantedAuthority(role)));
        actor.setDetails(new SecurityUtils.ForwardedUserContextDetails(null, department));
        SecurityContextHolder.getContext().setAuthentication(actor);
    }

    private IngestionTask task(long id, String department) {
        var task = new IngestionTask();
        task.setId(id);
        task.setName("task-" + id);
        task.setStatus("active");
        task.setOwnerDept(department);
        return task;
    }

    private IngestionTaskRevision revision(IngestionTask task, long id, UUID targetDb) throws Exception {
        var revision = new IngestionTaskRevision();
        revision.setId(id);
        revision.setTask(task);
        revision.setTaskSnapshot(mapper.readTree("""
            {"destinationConfig":{"targetDataSourceId":"%s"},"sourceConfig":{"_fileLanding":{"targetTable":"public.contracts"}}}
            """.formatted(targetDb)));
        return revision;
    }

    private IngestionExecution execution(IngestionTask task, IngestionTaskRevision revision, long id) {
        var result = new IngestionExecution();
        result.setId(id);
        result.setStatus("success");
        result.setRowsWritten(12L);
        result.setBatchId("batch-" + id);
        result.setEndTime(Instant.parse("2026-11-23T09:00:00Z").plusSeconds(id));
        result.setTask(task);
        result.setTaskRevisionId(revision.getId());
        return result;
    }

    private IngestionFactsService.Facts queryFacts(long taskId, com.fasterxml.jackson.databind.JsonNode snapshot,
                                                   com.fasterxml.jackson.databind.JsonNode targetTables) {
        var task = new IngestionTask();
        task.setId(taskId);
        task.setStatus("active");
        task.setDestinationConfig(snapshot.get("destinationConfig"));
        task.setSourceConfig(snapshot.get("sourceConfig"));
        task.setTableMapping(snapshot.get("tableMapping"));

        var revision = new IngestionTaskRevision();
        revision.setId(500L + taskId);
        revision.setTask(task);
        revision.setTaskSnapshot(snapshot);

        var execution = new IngestionExecution();
        execution.setId(900L + taskId);
        execution.setTask(task);
        execution.setTaskRevisionId(revision.getId());
        execution.setBatchId("batch-" + taskId);
        execution.setStatus("success");
        execution.setRowsWritten(42L);
        execution.setEndTime(Instant.parse("2026-11-17T01:00:00Z"));
        execution.setTargetTables(targetTables);

        when(tasks.findById(taskId)).thenReturn(Optional.of(task));
        when(executions.findLatestFactAttempt(eq(taskId), any(), any())).thenReturn(List.of(execution));
        when(executions.findLatestCommittedFact(eq(taskId), any(), any())).thenReturn(List.of(execution));
        when(revisions.findById(revision.getId())).thenReturn(Optional.of(revision));
        return service.get(taskId, null);
    }
}
