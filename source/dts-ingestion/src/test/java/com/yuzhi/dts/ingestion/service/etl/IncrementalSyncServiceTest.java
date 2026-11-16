package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.*;
import com.yuzhi.dts.ingestion.repository.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class IncrementalSyncServiceTest {
    final ObjectMapper mapper = new ObjectMapper();
    final IngestionIncrementalStateRepository states = mock(IngestionIncrementalStateRepository.class);
    final IngestionIncrementalAuditRepository audits = mock(IngestionIncrementalAuditRepository.class);
    final IngestionSourceResolver sources = mock(IngestionSourceResolver.class);
    final JdbcMetadataService metadata = mock(JdbcMetadataService.class);
    final IncrementalSyncService service = new IncrementalSyncService(states, audits, sources, metadata, mapper);
    final IngestionTask task = new IngestionTask();
    final IngestionExecution execution = new IngestionExecution();
    final IngestionIncrementalState state = new IngestionIncrementalState();

    @BeforeEach
    void prepare() throws Exception {
        task.setId(7L); task.setSyncMode("incremental"); task.setSourceType("postgresql");
        task.setSourceDataSourceId(UUID.randomUUID());
        task.setSourceConfig(mapper.createObjectNode().put("table", "orders"));
        task.setSyncConfig(mapper.createObjectNode().put("incrementalColumn", "seq").put("incrementalType", "number"));
        execution.setId(71L); execution.setTask(task); execution.setExecutionId("run-71"); execution.setStatus("success");
        state.setId(1L); state.setTaskId(7L); state.setSourceTable("orders"); state.setLastSuccessWatermark("10");
        when(states.findByTaskIdAndSourceTableIgnoreCase(7L, "orders")).thenReturn(Optional.of(state));
        when(states.findForCheckpointUpdate(7L, "orders")).thenReturn(Optional.of(state));
        when(sources.resolveJdbcInfo(any())).thenReturn(new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://test/source", "test", "test", "org.postgresql.Driver", "42.3.9", Map.of()));
        var connection = mock(Connection.class); var query = mock(Statement.class); var result = mock(ResultSet.class);
        when(metadata.openConnection(any())).thenReturn(connection);
        when(connection.createStatement()).thenReturn(query);
        when(query.executeQuery(anyString())).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getString(1)).thenReturn("20");
        when(result.getBigDecimal(1)).thenAnswer(inv -> result.getString(1) == null ? null : new java.math.BigDecimal(result.getString(1)));
    }

    @Test
    void aSuccessfulLegacyExecutionWithoutFrozenRangeCannotAdvanceFromTheCurrentSourceMax() {
        service.updateCheckpointOnSuccess(task, execution);
        assertThat(state.getLastSuccessWatermark()).isEqualTo("10");
        verifyNoInteractions(metadata);
        verify(states, never()).save(any());
        verifyNoInteractions(audits);
    }

    @Test
    void readerMustUseAFrozenUpperBoundAsWellAsThePreviousWatermark() throws Exception {
        capture();
        var overrides = service.buildReaderRuntimeOverrides(task, null, execution);
        assertThat(overrides.get("_perTableWhere")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("orders", "(seq > 10) AND (seq <= 20)");
    }
    private void capture() throws Exception {
        service.prepareReadSnapshot(task, null, execution);
    }

    @Test
    void settlementNeverReadsANewerSourceMax() throws Exception {
        capture();
        clearInvocations(metadata, sources);
        task.setSyncConfig(mapper.createObjectNode().put("incrementalColumn", "new_column"));
        service.updateCheckpointOnSuccess(task, execution);
        assertThat(state.getLastSuccessWatermark()).isEqualTo("20");
        verifyNoInteractions(metadata, sources);
        var audit = org.mockito.ArgumentCaptor.forClass(IngestionIncrementalAudit.class);
        verify(audits).save(audit.capture());
        assertThat(audit.getValue().getIncrementalColumn()).isEqualTo("seq");
        assertThat(audit.getValue().getBeforeWatermark()).isEqualTo("10");
        assertThat(audit.getValue().getAfterWatermark()).isEqualTo("20");
    }

    @Test
    void aRestoredExecutionReusesThePersistedRangeWithoutQueryingTheSource() throws Exception {
        capture();
        execution.setIncrementalReadSnapshot(mapper.readTree(execution.getIncrementalReadSnapshot().toString()));
        clearInvocations(metadata, sources);
        capture();
        assertThat(service.buildReaderRuntimeOverrides(task, null, execution).get("_perTableWhere"))
            .isEqualTo(Map.of("orders", "(seq > 10) AND (seq <= 20)"));
        verifyNoInteractions(metadata, sources);
    }

    @Test
    void anEmptyRangeStaysEmptyWhenRowsArriveBeforeTheReaderStarts() throws Exception {
        var connection = metadata.openConnection(null);
        var result = connection.createStatement().executeQuery("unused");
        when(result.getString(1)).thenReturn(null);
        capture();
        when(result.getString(1)).thenReturn("100");
        assertThat(service.buildReaderRuntimeOverrides(task, null, execution).get("_perTableWhere"))
            .isEqualTo(Map.of("orders", "1=0"));
        service.updateCheckpointOnSuccess(task, execution);
        assertThat(state.getLastSuccessWatermark()).isEqualTo("10");
        verify(states, never()).save(any());
    }

    @Test
    void initialWatermarkIsUsedOnlyAsTheReadLowerBound() throws Exception {
        when(states.findByTaskIdAndSourceTableIgnoreCase(7L, "orders")).thenReturn(Optional.empty());
        when(states.findForCheckpointUpdate(7L, "orders")).thenReturn(Optional.empty());
        task.setSyncConfig(mapper.createObjectNode().put("incrementalColumn", "seq")
            .put("incrementalType", "number").put("initialWatermark", "5"));
        capture();
        assertThat(service.buildReaderRuntimeOverrides(task, null, execution).get("_perTableWhere"))
            .isEqualTo(Map.of("orders", "(seq > 5) AND (seq <= 20)"));
        service.updateCheckpointOnSuccess(task, execution);
        var saved = org.mockito.ArgumentCaptor.forClass(IngestionIncrementalState.class);
        verify(states).save(saved.capture());
        assertThat(saved.getValue().getLastSuccessWatermark()).isEqualTo("20");
    }

    @Test
    void mappedRetryScopeCannotAdvanceUnselectedSourceTables() throws Exception {
        task.setTableMapping(mapper.readTree("[{\"source\":\"selected_orders\",\"target\":\"ods_selected\"}]"));
        capture();
        var snapshot = mapper.treeToValue(execution.getIncrementalReadSnapshot(), IncrementalSyncService.ReadSnapshot.class);
        assertThat(snapshot.tables()).extracting(IncrementalSyncService.ReadRange::sourceTable)
            .containsExactly("selected_orders");
        service.updateCheckpointOnSuccess(task, execution);
        verify(states, never()).findForCheckpointUpdate(7L, "orders");
    }

    @Test
    void sourceFailureLeavesNoPartialMultiTableSnapshot() throws Exception {
        task.setSourceConfig(mapper.readTree("{\"tables\":[\"orders\",\"other_orders\"]}"));
        var connection = metadata.openConnection(null);
        var query = connection.createStatement();
        when(query.executeQuery(contains("other_orders"))).thenThrow(new SQLException("source unavailable"));
        assertThatThrownBy(this::capture).isInstanceOf(SQLException.class).hasMessage("source unavailable");
        assertThat(execution.getIncrementalReadSnapshot()).isNull();
        verify(states, never()).save(any());
        verifyNoInteractions(audits);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"failed", "cancelled", "cancel_requested", "running", "preparing"})
    void unsuccessfulExecutionsNeverAdvanceWatermarks(String status) throws Exception {
        capture();
        execution.setStatus(status);
        service.updateCheckpointOnSuccess(task, execution);
        verify(states, never()).findForCheckpointUpdate(any(), anyString());
        verifyNoInteractions(audits);
    }

    @Test
    void backfillSuccessKeepsTheNormalCheckpoint() throws Exception {
        capture();
        execution.setTriggerMode("BACKFILL_RANGE");
        service.updateCheckpointOnSuccess(task, execution);
        verify(states, never()).save(any());
        verifyNoInteractions(audits);
    }

    @Test
    void anOlderCompletionCannotMoveANewerCheckpointBackwards() throws Exception {
        capture();
        state.setLastSuccessWatermark("30");
        service.updateCheckpointOnSuccess(task, execution);
        assertThat(state.getLastSuccessWatermark()).isEqualTo("30");
        verify(states, never()).save(any());
        var audit = org.mockito.ArgumentCaptor.forClass(IngestionIncrementalAudit.class);
        verify(audits).save(audit.capture());
        assertThat(audit.getValue().getAfterWatermark()).isEqualTo("30");
        assertThat(audit.getValue().getAdvanced()).isFalse();
    }

    @Test
    void replayingTheSameSuccessfulExecutionDoesNotDuplicateItsCheckpointOrAudit() throws Exception {
        capture();
        service.updateCheckpointOnSuccess(task, execution);
        service.updateCheckpointOnSuccess(task, execution);
        verify(states, times(1)).save(any());
        verify(audits, times(1)).save(any());
    }

    @Test
    void persistenceFailurePropagatesForTransactionRecovery() throws Exception {
        capture();
        var failure = new org.springframework.dao.DataAccessResourceFailureException("metadata unavailable");
        when(audits.save(any())).thenThrow(failure);
        assertThatThrownBy(() -> service.updateCheckpointOnSuccess(task, execution)).isSameAs(failure);
    }

    @Test
    void aSnapshotFromAnotherRevisionCannotBeUsedForReadingOrSettlement() throws Exception {
        capture();
        execution.setTaskRevisionId(88L);
        assertThatThrownBy(() -> service.buildReaderRuntimeOverrides(task, null, execution))
            .hasMessageContaining("INCREMENTAL_READ_SNAPSHOT_INVALID");
        assertThatThrownBy(() -> service.updateCheckpointOnSuccess(task, execution))
            .hasMessageContaining("INCREMENTAL_READ_SNAPSHOT_INVALID");
    }

    @Test
    void changingTheTableScopeCannotSilentlyFallBackToAnUnboundedRead() throws Exception {
        capture();
        task.setSourceConfig(mapper.createObjectNode().put("table", "other_orders"));
        assertThatThrownBy(() -> service.buildReaderRuntimeOverrides(task, null, execution))
            .hasMessageContaining("INCREMENTAL_READ_SCOPE_CHANGED");
    }

    @Test
    void fullRefreshDoesNotCaptureOrRequireAnIncrementalSnapshot() throws Exception {
        task.setSyncMode("full_refresh");
        capture();
        assertThat(execution.getIncrementalReadSnapshot()).isNull();
        assertThat(service.buildReaderRuntimeOverrides(task, null, execution)).isEmpty();
        verifyNoInteractions(audits);
    }

    @Test
    void differentSchemasCannotOverwriteAnAmbiguousUnqualifiedTableAlias() {
        task.setSourceConfig(mapper.valueToTree(Map.of("tables", List.of("a.orders", "b.orders"))));
        execution.setIncrementalReadSnapshot(mapper.valueToTree(new IncrementalSyncService.ReadSnapshot(1, task.getId(),
            task.getSourceDataSourceId(), null, null, "seq", "number", "2026-11-15T00:00:00Z", List.of(
                new IncrementalSyncService.ReadRange("a.orders", "10", "10", "20", "seq > 10 AND seq <= 20"),
                new IncrementalSyncService.ReadRange("b.orders", "100", "100", "200", "seq > 100 AND seq <= 200")))));
        var where = (Map<?, ?>) service.buildReaderRuntimeOverrides(task, null, execution).get("_perTableWhere");
        assertThat(where.get("a.orders")).isEqualTo("seq > 10 AND seq <= 20");
        assertThat(where.get("b.orders")).isEqualTo("seq > 100 AND seq <= 200");
        assertThat(where.get("orders")).isNull();
    }

}
