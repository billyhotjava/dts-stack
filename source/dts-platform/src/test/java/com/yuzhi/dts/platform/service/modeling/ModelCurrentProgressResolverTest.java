package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelCurrentProgressResolverTest {
    private static final UUID MODEL = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void missingCurrentTaskIsNotReadyEvenWhenTheStructureWasPublished() {
        var result = ModelCurrentProgressResolver.ods(fact(null, null, null, null, null, null, "WAITING_INGESTION"));
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
        assertThat(result.message()).contains("尚未接入");
    }

    @Test
    void rejectedRowsRequireAttentionEvenWhenTheWriterCalledTheRunSuccessful() {
        var result = ModelCurrentProgressResolver.ods(fact(48L, 71L, "success", 10L, 9L, 1L, "WAITING_INGESTION"));
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(result.message()).contains("字段超长", "拒绝 1 行");
    }

    @Test
    void completeIngestionWithItsCurrentReceiptIsReady() {
        var result = ModelCurrentProgressResolver.ods(fact(50L, 69L, "success", 10L, 10L, 0L, "READY_INGESTED"));
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(result.message()).isEqualTo("接入成功");
    }

    @Test
    void successfulEmptyIngestionIsDifferentFromAnUnrunTask() {
        var empty = ModelCurrentProgressResolver.ods(fact(50L, 69L, "success", 0L, 0L, 0L, "READY_EMPTY"));
        var unrun = ModelCurrentProgressResolver.ods(fact(50L, null, null, null, null, null, "WAITING_INGESTION"));
        assertThat(empty.state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(empty.message()).contains("数据为空");
        assertThat(unrun.state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
    }

    @Test
    void aSuccessfulExecutionStillWaitsForTheAuthoritativeReceipt() {
        var result = ModelCurrentProgressResolver.ods(fact(50L, 69L, "success", 10L, 10L, 0L, "WAITING_INGESTION"));
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.PROCESSING);
        assertThat(result.message()).contains("确认");
    }

    @Test
    void historicalReadyStateDoesNotHideTheLatestFailedReplacement() {
        var result = ModelCurrentProgressResolver.ods(fact(48L, 71L, "failed", 10L, 9L, 1L, "READY_INGESTED"));
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
    }

    @Test
    void anInFlightRetryIsProcessing() {
        var result = ModelCurrentProgressResolver.ods(fact(48L, 77L, "running", null, null, null, "WAITING_INGESTION"));
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.PROCESSING);
    }

    @Test
    void aStaleBindingNeverReusesHistoricalSuccess() {
        var old = fact(33L, 47L, "success", 25L, 25L, 0L, "READY_INGESTED");
        var stale = new ModelOdsIngestionObservation(MODEL, old.tableName(), old.dataState(), true, false,
            old.taskId(), false, old.executionId(), false, true, "full_refresh", old.executionStatus(),
            old.rowsRead(), old.rowsWritten(), old.rowsFailed(), false, old.completedAt());
        var result = ModelCurrentProgressResolver.ods(stale);
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(result.reasonCode()).isEqualTo("ODS_BINDING_STALE");
    }

    @Test
    void aReboundTaskMustRunAgainInsteadOfBorrowingAnOldExecution() {
        var result = ModelCurrentProgressResolver.ods(new ModelOdsIngestionObservation(
            MODEL, "ods_quality_issue_v2", "WAITING_INGESTION", true, false, 48L, true, 71L,
            false, true, "full_refresh", "success", 10L, 10L, 0L, false, Instant.now()));
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
        assertThat(result.message()).contains("重新执行");
    }

    @Test
    void upstreamFailuresNameTheActualSourceAndKeepTheConsumerUnexecuted() {
        var source = fact(48L, 71L, "failed", 10L, 9L, 1L, "WAITING_INGESTION");
        var result = ModelCurrentProgressResolver.model("READY", "WAITING_DATA", false, List.of(source), false);
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(result.message()).contains("ods_quality_issue_v2", "字段超长");
        assertThat(result.upstreams()).hasSize(1);
    }

    @Test
    void aCompletedConsumerKeepsItsOwnResultWhenANewerSourceLoadFails() {
        var source = fact(48L, 71L, "failed", 10L, 9L, 1L, "WAITING_INGESTION");
        var result = ModelCurrentProgressResolver.model("READY", "SUCCEEDED", false, List.of(source), false);
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.READY);
    }

    @Test
    void missingUpstreamReadAccessIsAnExplicitReadFailure() {
        var result = ModelCurrentProgressResolver.model("READY", "WAITING_DATA", false, List.of(), true);
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(result.reasonCode()).isEqualTo("MODEL_PROGRESS_READ_FAILED");
    }

    private ModelOdsIngestionObservation fact(Long task, Long execution, String status, Long read, Long written, Long failed, String state) {
        return new ModelOdsIngestionObservation(MODEL, "ods_quality_issue_v2", state, true, false,
            task, true, execution, true, true, "full_refresh", status, read, written, failed, true, Instant.now());
    }
}
