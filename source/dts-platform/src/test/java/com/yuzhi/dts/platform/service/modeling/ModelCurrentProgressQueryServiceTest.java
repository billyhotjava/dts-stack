package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.Deployment;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.OdsTargetStatus;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.Root;
import com.yuzhi.dts.platform.service.modeling.ModelCurrentProgressQueryService.Request;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class ModelCurrentProgressQueryServiceTest {
    private final ModelProgressObservationRepository facts = mock(ModelProgressObservationRepository.class);
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository moduleFacts =
        mock(com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.class);
    private final com.yuzhi.dts.platform.config.ModelMaterializationProperties properties =
        new com.yuzhi.dts.platform.config.ModelMaterializationProperties();
    private final ModelCurrentProgressQueryService service =
        new ModelCurrentProgressQueryService(facts, models, moduleFacts, properties);

    private final UUID plan = UUID.randomUUID();
    private final UUID ods = UUID.randomUUID();
    private final UUID dwd = UUID.randomUUID();
    private static final String TENANT = "tenant";
    private static final String HASH = "hash-r1";

    @Test
    void pureBuildQueriesOnlyLocalLedgersWithZeroIngestionOrOperationalRunCalls() {
        List<Request> requests = new ArrayList<>();
        Map<UUID, Root> roots = new LinkedHashMap<>();
        for (int n = 0; n < 50; n++) {
            UUID id = UUID.randomUUID();
            requests.add(new Request(id, 1, HASH, "dev", "READY", "NONE", List.of()));
            roots.put(id, new Root(id, plan, "ods_" + n, "SOURCE", "ODS", 1, HASH, "fp-1", "impl-1"));
        }
        when(facts.roots(eq(TENANT), anyList())).thenReturn(roots);
        when(facts.odsTargetStatuses(eq(TENANT), eq(properties.getExecutionTargetKey()), anyList())).thenReturn(Map.of());
        when(facts.deployments(eq(TENANT), eq("dev"), eq(properties.getExecutionTargetKey()), anyList())).thenReturn(Map.of());

        var result = service.current(TENANT, "dev", requests);

        assertThat(result).hasSize(50);
        assertThat(result.values()).allSatisfy(item -> {
            assertThat(item.state()).isEqualTo(ModelCurrentProgress.State.READY);
            assertThat(item.reasonCode()).isEqualTo("MODEL_STRUCTURE_READY");
            assertThat(item.message()).isEqualTo("构建完成");
        });
        verify(facts, never()).observations(anyString(), anyString(), anyList());
        verifyNoInteractions(models, moduleFacts);
    }

    @Test
    void descriptionOnlyDraftKeepsBuildCompletedWhileStructureOrSqlChangeBecomesDraft() {
        UUID descOnly = UUID.randomUUID();
        UUID structChanged = UUID.randomUUID();
        UUID sqlChanged = UUID.randomUUID();
        UUID neverBuilt = UUID.randomUUID();

        when(facts.roots(eq(TENANT), anyList())).thenReturn(Map.of(
            descOnly, new Root(descOnly, plan, "m_desc", "FACT", "DWD", 2, "hash-r2", "fp-same", "impl-1"),
            structChanged, new Root(structChanged, plan, "m_struct", "FACT", "DWD", 2, "hash-r2s", "fp-new", "impl-1"),
            sqlChanged, new Root(sqlChanged, plan, "m_sql", "FACT", "DWD", 1, "hash-r1", "fp-same", "impl-2"),
            neverBuilt, new Root(neverBuilt, plan, "m_new", "FACT", "DWD", 1, "hash-new", "fp-init", "impl-1")
        ));
        Deployment r1 = new Deployment(1, "hash-r1", 1, "impl-1", "fp-same");
        when(facts.deployments(eq(TENANT), eq("dev"), eq(properties.getExecutionTargetKey()), anyList()))
            .thenReturn(Map.of(descOnly, r1, structChanged, r1, sqlChanged, r1));

        var result = service.current(TENANT, "dev", List.of(
            new Request(descOnly, 2, "hash-r2", "dev", "NONE", "NONE", List.of()),
            new Request(structChanged, 2, "hash-r2s", "dev", "NONE", "NONE", List.of()),
            new Request(sqlChanged, 1, "hash-r1", "dev", "NONE", "NONE", List.of()),
            new Request(neverBuilt, 1, "hash-new", "dev", "NONE", "NONE", List.of())
        ));

        assertThat(result.get(descOnly).state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(result.get(descOnly).message()).isEqualTo("构建完成");
        assertThat(result.get(descOnly).deployedRevision()).isEqualTo(1);

        assertThat(result.get(structChanged).state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
        assertThat(result.get(structChanged).reasonCode()).isEqualTo("MODEL_STRUCTURE_DRAFT_PENDING");
        assertThat(result.get(structChanged).message()).isEqualTo("r2 待构建（线上表 r1 生效中）");
        assertThat(result.get(structChanged).deployedRevision()).isEqualTo(1);

        assertThat(result.get(sqlChanged).state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
        assertThat(result.get(sqlChanged).reasonCode()).isEqualTo("MODEL_IMPLEMENTATION_CHANGED");
        assertThat(result.get(sqlChanged).message()).isEqualTo("加工 SQL 已修改，待构建");

        assertThat(result.get(neverBuilt).state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
        assertThat(result.get(neverBuilt).reasonCode()).isEqualTo("MODEL_STRUCTURE_REQUIRED");
        assertThat(result.get(neverBuilt).message()).isEqualTo("待构建");
    }

    @Test
    void buildingAndFailedStatesPreserveOnlineRevisionHint() {
        Deployment r1 = new Deployment(1, "hash-r1", 1, "impl-1", "fp-1");
        when(facts.roots(TENANT, List.of(dwd))).thenReturn(
            Map.of(dwd, new Root(dwd, plan, "detail", "FACT", "DWD", 2, "hash-r2", "fp-2", "impl-2")));
        when(facts.deployments(TENANT, "dev", properties.getExecutionTargetKey(), List.of(dwd)))
            .thenReturn(Map.of(dwd, r1));

        var building = service.current(TENANT, "dev",
            List.of(new Request(dwd, 2, "hash-r2", "dev", "BUILDING", "NONE", List.of()))).get(dwd);
        assertThat(building.state()).isEqualTo(ModelCurrentProgress.State.PROCESSING);
        assertThat(building.message()).isEqualTo("正在构建表结构");

        var failed = service.current(TENANT, "dev",
            List.of(new Request(dwd, 2, "hash-r2", "dev", "FAILED", "NONE", List.of()))).get(dwd);
        assertThat(failed.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(failed.reasonCode()).isEqualTo("MODEL_STRUCTURE_FAILED");
        assertThat(failed.message()).isEqualTo("请查看原因（线上表 r1 仍可用）");
    }

    @Test
    void suspendedOdsTargetReportsBuildFailureWhileReusedUnverifiedTableStaysReady() {
        UUID reusedOds = UUID.randomUUID();
        when(facts.roots(eq(TENANT), anyList())).thenReturn(Map.of(
            ods, new Root(ods, plan, "ods_suspended", "SOURCE", "ODS", 1, HASH, "fp-1", "impl-1"),
            reusedOds, new Root(reusedOds, plan, "ods_reused", "SOURCE", "ODS", 1, HASH, "fp-2", "impl-1")
        ));
        when(facts.odsTargetStatuses(eq(TENANT), eq(properties.getExecutionTargetKey()), anyList())).thenReturn(Map.of(
            ods, new OdsTargetStatus(true, "READY_INGESTED"),
            reusedOds, new OdsTargetStatus(false, "EXISTING_UNVERIFIED")
        ));
        when(facts.deployments(eq(TENANT), eq("dev"), eq(properties.getExecutionTargetKey()), anyList())).thenReturn(Map.of());

        var result = service.current(TENANT, "dev", List.of(
            new Request(ods, 1, HASH, "dev", "READY", "NONE", List.of()),
            new Request(reusedOds, 1, HASH, "dev", "READY", "NONE", List.of())
        ));

        assertThat(result.get(ods).state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(result.get(ods).reasonCode()).isEqualTo("ODS_TARGET_SUSPENDED");
        assertThat(result.get(reusedOds).state()).isEqualTo(ModelCurrentProgress.State.READY);
        assertThat(result.get(reusedOds).message()).isEqualTo("构建完成");
    }

    @Test
    void databaseFailureIsExplicitAtTheQueryBoundary() {
        when(facts.roots(eq(TENANT), anyList())).thenThrow(new DataAccessResourceFailureException("test"));
        var result = service.current(TENANT, "dev", List.of(new Request(ods, 1, HASH, "dev", "READY", "NONE", List.of()))).get(ods);
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(result.reasonCode()).isEqualTo("MODEL_PROGRESS_READ_FAILED");
    }

    @Test
    void unexpectedFailurePropagatesRatherThanBecomingEmpty() {
        when(facts.roots(eq(TENANT), anyList())).thenThrow(new IllegalStateException("contract"));
        assertThatThrownBy(() -> service.current(TENANT, "dev", List.of(new Request(ods, 1, HASH, "dev", "READY", "NONE", List.of()))))
            .hasMessage("contract");
    }

    @Test
    void changedRootRevisionCannotBorrowTheOldSuccess() {
        when(facts.roots(eq(TENANT), anyList())).thenReturn(Map.of(ods, new Root(ods, plan, "ods", "SOURCE", "ODS", 2, HASH)));
        assertThat(service.current(TENANT, "dev", List.of(new Request(ods, 1, HASH, "dev", "READY", "NONE", List.of()))).get(ods).reasonCode())
            .isEqualTo("MODEL_PROGRESS_VERSION_CHANGED");
    }

    @Test
    void readWindowIsBoundedBeforeSql() {
        assertThatThrownBy(() -> service.current(TENANT, "dev",
            Collections.nCopies(101, new Request(ods, 1, HASH, "dev", "READY", "NONE", List.of()))))
            .isInstanceOf(ModelSpecException.class);
        verifyNoInteractions(facts, models);
    }

    @Test
    void aSucceededSchemaBuildIsNotACompletedDataBuild() {
        var build = mock(ModelDeliveryStatusQueryService.ModelingResultView.class);
        when(build.state()).thenReturn("SUCCEEDED");
        when(build.buildMode()).thenReturn("SCHEMA_ONLY");
        var row = new ModelDeliveryStatusQueryService.WorkbenchSummaryView(dwd, 1, HASH, "OK", null, build, "OK", null, List.of());
        var request = ModelCurrentProgressQueryService.workbenchRequest(row);
        assertThat(request.structure()).isEqualTo("READY");
        assertThat(request.data()).isEqualTo("NONE");
    }

    @Test
    void aFailedLatestAttemptDoesNotBorrowAnOlderCommittedSuccess() {
        var latest = mock(ModelModuleFactsContract.Run.class);
        when(latest.status()).thenReturn("FAILED");
        var committed = mock(ModelModuleFactsContract.Run.class);
        when(committed.status()).thenReturn("SUCCEEDED");
        assertThat(ModelCurrentProgressQueryService.runState(
            new com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns(latest, committed)))
            .isEqualTo("FAILED");
    }

    @Test
    void aTrialSuccessAndAnUnverifiedSuccessNeverBecomeAProductionCommit() {
        var latest = mock(ModelModuleFactsContract.Run.class);
        when(latest.status()).thenReturn("SUCCEEDED");
        when(latest.mode()).thenReturn("TRIAL");
        var factsRun = new com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns(latest, null);
        assertThat(ModelCurrentProgressQueryService.runState(factsRun)).isEqualTo("TRIAL_SUCCEEDED");
        when(latest.mode()).thenReturn("INITIALIZE");
        assertThat(ModelCurrentProgressQueryService.runState(factsRun)).isEqualTo("UNVERIFIED");
    }

    @Test
    void theActualTrialAndCommitStagingStatusesRemainDistinct() {
        var latest = mock(ModelModuleFactsContract.Run.class);
        var factsRun = new com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns(latest, null);
        when(latest.status()).thenReturn("TRIAL_FAILED");
        assertThat(ModelCurrentProgressQueryService.runState(factsRun)).isEqualTo("FAILED");
        when(latest.status()).thenReturn("BUILT");
        assertThat(ModelCurrentProgressQueryService.runState(factsRun)).isEqualTo("RUNNING");
        when(latest.status()).thenReturn("CANCEL_REQUESTED");
        assertThat(ModelCurrentProgressQueryService.runState(factsRun)).isEqualTo("RUNNING");
    }
}
