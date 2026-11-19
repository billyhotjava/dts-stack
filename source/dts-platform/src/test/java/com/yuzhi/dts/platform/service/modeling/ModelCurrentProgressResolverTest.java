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

    @Test
    void pureBuildCoversAllFourStatesAndVersionEvolutionMessages() {
        var deployedR1 = new com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.Deployment(
            1, "c1", 1, "impl-1", "fp-1");

        var initialDraft = ModelCurrentProgressResolver.pureBuild(1, "fp-1", "impl-1", "NONE", null, false);
        assertThat(initialDraft.state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
        assertThat(initialDraft.message()).isEqualTo("待构建");

        var builtR1 = ModelCurrentProgressResolver.pureBuild(1, "fp-1", "impl-1", "READY", deployedR1, false);
        assertThat(builtR1.state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(builtR1.message()).isEqualTo("构建完成");

        var descOnlyR2 = ModelCurrentProgressResolver.pureBuild(2, "fp-1", "impl-1", "NONE", deployedR1, false);
        assertThat(descOnlyR2.state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(descOnlyR2.message()).isEqualTo("构建完成");

        var structChangedR2 = ModelCurrentProgressResolver.pureBuild(2, "fp-2", "impl-1", "NONE", deployedR1, false);
        assertThat(structChangedR2.state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
        assertThat(structChangedR2.message()).isEqualTo("r2 待构建（线上表 r1 生效中）");

        var sqlChanged = ModelCurrentProgressResolver.pureBuild(1, "fp-1", "impl-2", "NONE", deployedR1, false);
        assertThat(sqlChanged.state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
        assertThat(sqlChanged.message()).isEqualTo("加工 SQL 已修改，待构建");

        var buildingR2 = ModelCurrentProgressResolver.pureBuild(2, "fp-2", "impl-2", "BUILDING", deployedR1, false);
        assertThat(buildingR2.state()).isEqualTo(ModelCurrentProgress.State.PROCESSING);
        assertThat(buildingR2.message()).isEqualTo("正在构建表结构");

        var failedR2 = ModelCurrentProgressResolver.pureBuild(2, "fp-2", "impl-2", "FAILED", deployedR1, false);
        assertThat(failedR2.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(failedR2.message()).isEqualTo("请查看原因（线上表 r1 仍可用）");

        var failedWithoutPrior = ModelCurrentProgressResolver.pureBuild(1, "fp-1", "impl-1", "FAILED", null, false);
        assertThat(failedWithoutPrior.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(failedWithoutPrior.message()).isEqualTo("请查看原因");
    }

    private ModelOdsIngestionObservation fact(Long task, Long execution, String status, Long read, Long written, Long failed, String state) {
        return new ModelOdsIngestionObservation(MODEL, "ods_quality_issue_v2", state, true, false,
            task, true, execution, true, true, "full_refresh", status, read, written, failed, true, Instant.now());
    }
}
