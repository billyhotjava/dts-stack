package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.assertThat;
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
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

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
