package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Status;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Wait;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository.StructureBuild;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Action;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.OrderedEntry;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Preview;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.BlockerView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkbenchView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkspaceAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.CandidateProgress;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.DataState;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.ModelProgress;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.PrimaryAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.StructureState;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildCommand;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

class ModelReleaseProgressServiceTest {

    private static final String TENANT = "tenant-1";
    private static final String ACTOR = "user-1";
    private static final UUID PLAN = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID DWD = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID DWS = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID RELEASE = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID STRUCTURE = UUID.fromString("00000000-0000-0000-0000-0000000000b1");

    private final ModelReleaseCandidateApplicationService candidates = mock(ModelReleaseCandidateApplicationService.class);
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final ModelReleaseProgressRepository lookups = mock(ModelReleaseProgressRepository.class);
    private final ModelBuildWaitRepository waits = mock(ModelBuildWaitRepository.class);
    private final ModelStructureBuildService structures = mock(ModelStructureBuildService.class);
    private final ModelCurrentProgressQueryService currentProgress = mock(ModelCurrentProgressQueryService.class);
    private ModelReleaseProgressService service;

    @BeforeEach
    void setUp() {
        service = new ModelReleaseProgressService(candidates, models, lookups, waits, structures, currentProgress);
        model(DWD, "dwd_order", 3);
        model(DWS, "dws_order_day", 2);
        model(OTHER, "dwd_other", 1);
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of());
        when(lookups.latestStructureBuilds(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of());
        when(waits.latest(TENANT, PLAN, "dev")).thenReturn(List.of());
    }

    @Test
    void progressIncludesTheSameCurrentStatusWithoutChangingCommandStates() {
        var failure = new ModelCurrentProgress(ModelCurrentProgress.State.NEEDS_ATTENTION, "ODS_ROWS_REJECTED",
            "上游 ods_order：字段超长，拒绝 1 行", 48L, 71L, List.of(), null);
        when(currentProgress.current(eq(TENANT),eq("dev"),any())).thenReturn(Map.of(DWD,failure));
        var view = service.progress(TENANT,ACTOR,PLAN,"dev",List.of(DWD));
        assertThat(view.models().getFirst().progress()).isEqualTo(failure);
        assertThat(view.models().getFirst().data()).isEqualTo(DataState.NONE);
        assertThat(view.primary().action()).isEqualTo(PrimaryAction.BUILD);
    }

    @Test
    void mapsEachModelAndOffersTheQualityCheckOfTheBuiltRelease() {
        release(DeliveryStatus.BUILT, List.of(WorkspaceAction.RUN_QUALITY, WorkspaceAction.CANCEL_CANDIDATE), null, entry(DWS, 2));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWS, RELEASE));
        when(lookups.latestStructureBuilds(eq(TENANT), eq(PLAN), eq("dev"), any()))
            .thenReturn(Map.of(
                DWD, new StructureBuild(STRUCTURE, "STRUCTURE_READY", null),
                DWS, new StructureBuild(RELEASE, "STRUCTURE_READY", null)));
        when(waits.latest(TENANT, PLAN, "dev")).thenReturn(List.of(wait(DWD, 3, Status.WAITING, "ods_order, ods_customer")));

        var view = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD, DWS));

        assertThat(view.models()).extracting(ModelProgress::data).containsExactly(DataState.NONE, DataState.TRIAL_BUILT);
        assertThat(view.models()).extracting(ModelProgress::structure).containsExactly(StructureState.READY, StructureState.READY);
        assertThat(view.models().getFirst().waitingFor()).isEmpty();
        assertThat(view.models().getFirst().note()).contains("单独规划");
        assertThat(view.primary().action()).isEqualTo(PrimaryAction.RUN_QUALITY);
        assertThat(view.primary().candidateId()).isEqualTo(RELEASE);
        assertThat(view.summary()).contains("已试算待质量检查 1 个");
        assertThat(view.candidates()).singleElement().satisfies(release -> assertThat(release.modelSpecIds()).containsExactly(DWS));
    }

    @Test
    void aDependencySkipStaysUnbuiltAndExplainsWhyItDidNotRun() {
        when(lookups.latestStructureBuilds(eq(TENANT), eq(PLAN), eq("dev"), any()))
            .thenReturn(Map.of(
                DWD, new StructureBuild(STRUCTURE, "STRUCTURE_READY", null),
                DWS, new StructureBuild(STRUCTURE, "SKIPPED_DEPENDENCY_FAILED", null)));
        when(waits.latest(TENANT, PLAN, "dev")).thenReturn(List.of(wait(DWS, 2, Status.DROPPED, null)));

        var view = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD, DWS));

        assertThat(view.models().get(0).structure()).isEqualTo(StructureState.READY);
        assertThat(view.models().get(0).data()).isEqualTo(DataState.NONE);
        assertThat(view.models().get(1).structure()).isEqualTo(StructureState.NONE);
        assertThat(view.models().get(1).note()).isEqualTo("上游失败，本模型未执行");
        assertThat(view.models()).allSatisfy(model -> assertThat(model.data()).isNotIn(DataState.TRIAL_BUILT, DataState.TRIAL_PASSED));
    }

    @Test
    void aRunningDataTrialDoesNotProveThatItsTableStructureIsAlreadyReady() {
        release(DeliveryStatus.BUILDING, List.of(), null, entry(DWD, 3));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWD, RELEASE));

        var row = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD)).models().getFirst();

        assertThat(row.data()).isEqualTo(DataState.TRIAL_RUNNING);
        assertThat(row.structure()).isEqualTo(StructureState.NONE);
    }

    @Test
    void anOlderBuiltDataCandidateCannotHideTheLatestStructureFailure() {
        release(DeliveryStatus.BUILT, List.of(WorkspaceAction.RUN_QUALITY), null, entry(DWD, 3));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWD, RELEASE));
        when(lookups.latestStructureBuilds(eq(TENANT), eq(PLAN), eq("dev"), any()))
            .thenReturn(Map.of(DWD, new StructureBuild(STRUCTURE, "STRUCTURE_FAILED", "当前物理表不存在")));

        var row = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD)).models().getFirst();

        assertThat(row.structure()).isEqualTo(StructureState.FAILED);
        assertThat(row.note()).isEqualTo("当前物理表不存在");
    }

    @Test
    void aBuiltDataCandidateWithoutVerifiedRelationEvidenceDoesNotProveReady() {
        release(DeliveryStatus.BUILT, List.of(WorkspaceAction.RUN_QUALITY), null, entry(DWD, 3));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWD, RELEASE));

        assertThat(service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD)).models().getFirst().structure())
            .isEqualTo(StructureState.NONE);
    }

    @Test
    void theDirectStructureFailureKeepsItsSpecificDiagnostic() {
        when(lookups.latestStructureBuilds(eq(TENANT), eq(PLAN), eq("dev"), any()))
            .thenReturn(Map.of(DWD, new StructureBuild(STRUCTURE, "STRUCTURE_FAILED", "syntax error at or near t")));
        when(waits.latest(TENANT, PLAN, "dev")).thenReturn(List.of(wait(DWD, 3, Status.DROPPED, null)));

        var row = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD)).models().getFirst();

        assertThat(row.structure()).isEqualTo(StructureState.FAILED);
        assertThat(row.note()).isEqualTo("syntax error at or near t");
    }

    @Test
    void aModelChangedAfterItsBuildIsBuiltAgain() {
        release(DeliveryStatus.QUALITY_PASSED, List.of(WorkspaceAction.PUBLISH, WorkspaceAction.REFRESH_CANDIDATE), null, entry(DWD, 2));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWD, RELEASE));

        var view = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD));

        assertThat(view.models().getFirst().data()).isEqualTo(DataState.OUTDATED);
        assertThat(view.primary().action()).isEqualTo(PrimaryAction.BUILD);
        assertThat(view.primary().label()).isEqualTo("重新构建");
    }

    @Test
    void changedProcessingShowsOutdatedEvenWhenTheModelRevisionDidNotChange() {
        release(DeliveryStatus.QUALITY_PASSED, List.of(WorkspaceAction.REFRESH_CANDIDATE),
            new BlockerView(ModelReleaseCandidateContract.STALE_ERROR_CODE, "Processing changed after the build"), entry(DWD, 3));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWD, RELEASE));

        var view = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD));

        assertThat(view.models().getFirst().data()).isEqualTo(DataState.OUTDATED);
        assertThat(view.primary().action()).isEqualTo(PrimaryAction.BUILD);
    }

    @Test
    void legacyWaitsDoNotClaimThatADataRunIsQueued() {
        when(waits.latest(TENANT, PLAN, "dev")).thenReturn(List.of(wait(DWD, 3, Status.WAITING, null)));

        var view = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD));

        assertThat(view.models().getFirst().data()).isEqualTo(DataState.NONE);
        assertThat(view.models().getFirst().note()).contains("单独规划");
        assertThat(view.primary().action()).isEqualTo(PrimaryAction.BUILD);
    }

    @Test
    void deployedStructuresNeedASeparateDataActionAndDoNotRepeatDeployment() {
        when(lookups.latestStructureBuilds(eq(TENANT), eq(PLAN), eq("dev"), any()))
            .thenReturn(Map.of(DWD, new StructureBuild(STRUCTURE, "STRUCTURE_READY", null)));
        var view = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD));
        assertThat(view.models().getFirst().data()).isEqualTo(DataState.NONE);
        assertThat(view.primary().action()).isEqualTo(PrimaryAction.NONE);
        assertThat(view.primary().hint()).contains("单独规划");
        var result = service.build(TENANT, ACTOR, PLAN, "already-deployed",
            new ModelReleaseProgressService.BuildCommand("dev", List.of(DWD), null));
        assertThat(result.started()).isFalse();
        verify(structures, never()).start(any(), any(), any(), any(), any());
    }

    @Test
    void anEnvironmentFailureIsRetriedByTheRelease() {
        var release = candidate(DeliveryStatus.BUILD_FAILED, List.of(WorkspaceAction.RETRY_BUILD, WorkspaceAction.CANCEL_CANDIDATE),
            new BlockerView("DBT_RUNTIME_UNAVAILABLE", "dbt 暂不可用"));
        var primary = ModelReleaseProgressService.primary(List.of(row(DWD, DataState.TRIAL_FAILED, RELEASE)), List.of(release));

        assertThat(primary.action()).isEqualTo(PrimaryAction.RETRY_BUILD);
        assertThat(primary.candidateId()).isEqualTo(RELEASE);
    }

    @Test
    void aFailedReleaseOfOneModelDoesNotHoldBackTheBuildOfTheOthers() {
        var release = candidate(DeliveryStatus.BUILD_FAILED, List.of(WorkspaceAction.RETRY_BUILD, WorkspaceAction.CANCEL_CANDIDATE),
            new BlockerView("MATERIALIZATION_DISPATCH_FAILED", "派发失败"));

        var primary = ModelReleaseProgressService.primary(
            List.of(row(DWD, DataState.TRIAL_FAILED, RELEASE), new ModelProgress(DWS, "dws_order_day", 3, StructureState.NONE, DataState.NONE, List.of(), null, null)), List.of(release));

        assertThat(primary.action()).isEqualTo(PrimaryAction.BUILD);
    }

    @Test
    void buildClosesAFailedReleaseOfTheSelectionAndBuildsItsModelsAgain() {
        // Field case: an ODS model was built alone, its dispatch failed, and the release kept its table reserved.
        release(DeliveryStatus.BUILD_FAILED, List.of(WorkspaceAction.RETRY_BUILD, WorkspaceAction.CANCEL_CANDIDATE),
            new BlockerView("MATERIALIZATION_DISPATCH_FAILED", "派发失败"), entry(DWD, 3));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWD, RELEASE));
        when(structures.start(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), any()))
            .thenReturn(new StructureBuildResult(null, List.of(), false, 2));

        var result = service.build(TENANT, ACTOR, PLAN, "intent-4",
            new ModelReleaseProgressService.BuildCommand("dev", List.of(DWD, DWS), null));

        assertThat(result.started()).isTrue();
        var order = inOrder(candidates, structures);
        order.verify(candidates).cancel(eq(TENANT), eq(ACTOR), eq(PLAN), eq(RELEASE), eq(4), anyString(), anyString());
        ArgumentCaptor<StructureBuildCommand> command = ArgumentCaptor.forClass(StructureBuildCommand.class);
        order.verify(structures).start(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), command.capture());
        assertThat(command.getValue().modelSpecIds()).containsExactly(DWD, DWS);
    }

    @Test
    void anUpstreamReleaseOutsideTheSelectionIsExplained() {
        when(structures.start(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), any())).thenThrow(new ModelReleaseCandidateException(
            "MODEL_RELEASE_CANDIDATE_ACTIVE_EXISTS", "An active candidate already reserves the requested scope",
            ModelReleaseCandidateException.Kind.CONFLICT, Map.of("candidateId", RELEASE)));

        assertThatThrownBy(() -> service.build(TENANT, ACTOR, PLAN, "intent-5",
            new ModelReleaseProgressService.BuildCommand("dev", List.of(DWS), null)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_RELEASE_CANDIDATE_ACTIVE_EXISTS");
                assertThat(failure.getMessage()).contains("上游模型");
                assertThat(failure.details()).isEqualTo(Map.of("candidateId", RELEASE));
            });
    }

    @Test
    void aRejectedModelDoesNotHoldBackTheOthers() {
        var release = candidate(DeliveryStatus.BUILD_FAILED, List.of(WorkspaceAction.CANCEL_CANDIDATE),
            new BlockerView(ModelingSqlReadSetGuard.CODE, "SQL 读取了未声明的表"));
        var rejected = row(DWD, DataState.TRIAL_FAILED, RELEASE);

        var both = ModelReleaseProgressService.primary(List.of(rejected, new ModelProgress(DWS, "dws_order_day", 3, StructureState.NONE, DataState.NONE, List.of(), null, null)), List.of(release));
        var alone = ModelReleaseProgressService.primary(List.of(rejected), List.of(release));

        assertThat(both.action()).isEqualTo(PrimaryAction.BUILD);
        assertThat(alone.action()).isEqualTo(PrimaryAction.NONE);
        assertThat(alone.hint()).contains("dwd_order 需要修改后重新构建");
        assertThat(ModelReleaseProgressService.needsBuild(rejected, Map.of(RELEASE, release))).isFalse();
    }

    @Test
    void aTrialThatStoppedForMissingDataIsBuiltAgain() {
        var release = candidate(DeliveryStatus.BUILD_FAILED, List.of(WorkspaceAction.CANCEL_CANDIDATE),
            new BlockerView("ODS_UPSTREAM_DATA_NOT_READY", "等待 ODS 表接入数据"));

        var primary = ModelReleaseProgressService.primary(List.of(row(DWD, DataState.TRIAL_FAILED, RELEASE)), List.of(release));

        assertThat(primary.action()).isEqualTo(PrimaryAction.BUILD);
    }

    @Test
    void everythingPublishedLeavesNothingToDo() {
        var primary = ModelReleaseProgressService.primary(List.of(row(DWD, DataState.PUBLISHED, RELEASE)),
            List.of(candidate(DeliveryStatus.PUBLISHED, List.of(WorkspaceAction.ROLLBACK), null)));

        assertThat(primary.action()).isEqualTo(PrimaryAction.NONE);
        assertThat(primary.label()).isEqualTo("已发布");
    }

    @Test
    void buildClosesTheDriftedReleaseAndWaitsOnlyForTheSelectedModels() {
        release(DeliveryStatus.BUILT, List.of(WorkspaceAction.REFRESH_CANDIDATE, WorkspaceAction.CANCEL_CANDIDATE), null,
            entry(DWD, 2), entry(DWS, 2));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWD, RELEASE, DWS, RELEASE));
        StructureBuildResult started = new StructureBuildResult(null, List.of(), false, 1);
        when(structures.start(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), any())).thenReturn(started);

        var result = service.build(TENANT, ACTOR, PLAN, "intent-1",
            new ModelReleaseProgressService.BuildCommand("dev", List.of(DWD, DWS), null));

        assertThat(result.started()).isTrue();
        verify(candidates).refreshDrift(eq(TENANT), eq(ACTOR), eq(PLAN), eq(RELEASE), anyInt(), anyString(), anyString());
        verify(candidates, never()).cancel(any(), any(), any(), any(), anyInt(), any(), any());
        ArgumentCaptor<StructureBuildCommand> command = ArgumentCaptor.forClass(StructureBuildCommand.class);
        verify(structures).start(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), command.capture());
        // dwd_order changed after its build; dws_order_day did not, but closing their release drops its trial too.
        // Upstream tables are added by the structure build itself.
        assertThat(command.getValue().modelSpecIds()).containsExactly(DWD, DWS);
        assertThat(command.getValue().waitFor()).isNull();
    }

    @Test
    void buildDoesNotCloseAReleaseThatHoldsUnselectedModels() {
        release(DeliveryStatus.BUILT, List.of(WorkspaceAction.REFRESH_CANDIDATE), null, entry(DWD, 2), entry(OTHER, 1));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWD, RELEASE));

        assertThatThrownBy(() -> service.build(TENANT, ACTOR, PLAN, "intent-2",
            new ModelReleaseProgressService.BuildCommand("dev", List.of(DWD), null)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_RELEASE_SCOPE_OUTSIDE_SELECTION");
                assertThat(failure.getMessage()).contains("dwd_other");
            });
        verify(candidates, never()).refreshDrift(any(), any(), any(), any(), anyInt(), any(), any());
        verify(structures, never()).start(any(), any(), any(), any(), any());
    }

    @Test
    void buildDoesNothingOnceTheBuildIsUnderWay() {
        when(lookups.latestStructureBuilds(eq(TENANT), eq(PLAN), eq("dev"), any()))
            .thenReturn(Map.of(DWD, new StructureBuild(STRUCTURE, "BUILDING", null)));

        var result = service.build(TENANT, ACTOR, PLAN, "intent-3",
            new ModelReleaseProgressService.BuildCommand("dev", List.of(DWD), null));

        assertThat(result.started()).isFalse();
        assertThat(result.progress().models().getFirst().data()).isEqualTo(DataState.NONE);
        assertThat(result.progress().models().getFirst().structure()).isEqualTo(StructureState.BUILDING);
        verify(structures, never()).start(any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @MethodSource("candidateCommands")
    void aCandidateCommandDoesNotIncludeModelsOutsideTheSelection(
        DeliveryStatus status, WorkspaceAction allowed, DataState data, PrimaryAction expected
    ) {
        var release = new CandidateProgress(RELEASE, 4, CandidateOrigin.BATCH_WORKBENCH, status, List.of(DWD, DWS),
            List.of(allowed), new BlockerView("DBT_RUNTIME_UNAVAILABLE", "dbt 暂不可用"));

        var primary = ModelReleaseProgressService.primary(List.of(row(DWD, data, RELEASE)), List.of(release));

        assertThat(primary.action()).isEqualTo(PrimaryAction.NONE);
        assertThat(primary.hint()).contains("未选中", "1", "一起选中");
        assertThat(primary.candidateId()).isEqualTo(RELEASE);
        assertThat(primary.candidateVersion()).isEqualTo(4);
    }

    @ParameterizedTest
    @MethodSource("candidateCommands")
    void aCandidateCommandRemainsAvailableWhenItsFullScopeIsSelected(
        DeliveryStatus status, WorkspaceAction allowed, DataState data, PrimaryAction expected
    ) {
        var release = new CandidateProgress(RELEASE, 4, CandidateOrigin.BATCH_WORKBENCH, status, List.of(DWD, DWS),
            List.of(allowed), new BlockerView("DBT_RUNTIME_UNAVAILABLE", "dbt 暂不可用"));

        var primary = ModelReleaseProgressService.primary(
            List.of(row(DWD, data, RELEASE), row(DWS, data, RELEASE)), List.of(release));

        assertThat(primary.action()).isEqualTo(expected);
        assertThat(primary.candidateId()).isEqualTo(RELEASE);
        assertThat(primary.candidateVersion()).isEqualTo(4);
    }

    private static Stream<Arguments> candidateCommands() {
        return Stream.of(
            Arguments.of(DeliveryStatus.BUILD_FAILED, WorkspaceAction.RETRY_BUILD, DataState.TRIAL_FAILED, PrimaryAction.RETRY_BUILD),
            Arguments.of(DeliveryStatus.QUALITY_FAILED, WorkspaceAction.RUN_QUALITY, DataState.TRIAL_FAILED, PrimaryAction.RUN_QUALITY),
            Arguments.of(DeliveryStatus.BUILT, WorkspaceAction.RUN_QUALITY, DataState.TRIAL_BUILT, PrimaryAction.RUN_QUALITY),
            Arguments.of(DeliveryStatus.QUALITY_PASSED, WorkspaceAction.SUBMIT_REVIEW, DataState.TRIAL_PASSED, PrimaryAction.SUBMIT_REVIEW),
            Arguments.of(DeliveryStatus.REVIEW_PENDING, WorkspaceAction.APPROVE, DataState.REVIEWING, PrimaryAction.APPROVE),
            Arguments.of(DeliveryStatus.QUALITY_PASSED, WorkspaceAction.PUBLISH, DataState.TRIAL_PASSED, PrimaryAction.PUBLISH),
            Arguments.of(DeliveryStatus.APPROVED, WorkspaceAction.PUBLISH, DataState.TRIAL_PASSED, PrimaryAction.PUBLISH),
            Arguments.of(DeliveryStatus.PARTIAL, WorkspaceAction.RETRY_PUBLICATION, DataState.PUBLISHING, PrimaryAction.RETRY_PUBLICATION)
        );
    }

    @Test
    void anUnstartedDraftCanBeClosedAndBuiltInsteadOfWaitingForever() {
        release(DeliveryStatus.DRAFT, List.of(WorkspaceAction.START_BUILD, WorkspaceAction.CANCEL_CANDIDATE),
            null, entry(DWD, 3));
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(DWD, RELEASE));
        when(structures.start(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), any()))
            .thenReturn(new StructureBuildResult(null, List.of(), false, 1));

        var view = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD));
        assertThat(view.models().getFirst().data()).isEqualTo(DataState.NONE);
        assertThat(view.primary().action()).isEqualTo(PrimaryAction.BUILD);

        var result = service.build(TENANT, ACTOR, PLAN, "draft-rebuild",
            new ModelReleaseProgressService.BuildCommand("dev", List.of(DWD), null));

        assertThat(result.started()).isTrue();
        var order = inOrder(candidates, structures);
        order.verify(candidates).cancel(eq(TENANT), eq(ACTOR), eq(PLAN), eq(RELEASE), eq(4), anyString(), anyString());
        ArgumentCaptor<StructureBuildCommand> command = ArgumentCaptor.forClass(StructureBuildCommand.class);
        order.verify(structures).start(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), command.capture());
        assertThat(command.getValue().modelSpecIds()).containsExactly(DWD);
        assertThat(command.getValue().waitFor()).isNull();
    }

    @Test
    void mapsEveryCandidateStatus() {
        for (DeliveryStatus status : DeliveryStatus.values()) assertThat(ModelReleaseProgressService.data(status)).isNotNull();
        assertThat(ModelReleaseProgressService.data(DeliveryStatus.STALE)).isEqualTo(DataState.OUTDATED);
        assertThat(ModelReleaseProgressService.data(DeliveryStatus.REVIEW_PENDING)).isEqualTo(DataState.REVIEWING);
    }

    private void model(UUID id, String name, int revision) {
        ModelSpecView model = mock(ModelSpecView.class);
        when(model.id()).thenReturn(id);
        when(model.name()).thenReturn(name);
        when(model.revision()).thenReturn(revision);
        when(models.get(TENANT, id)).thenReturn(model);
    }

    private void release(DeliveryStatus status, List<WorkspaceAction> actions, BlockerView blocker, EntryView... entries) {
        CandidateView candidate = mock(CandidateView.class);
        when(candidate.id()).thenReturn(RELEASE);
        when(candidate.version()).thenReturn(4);
        when(candidate.status()).thenReturn(status);
        when(candidate.entries()).thenReturn(List.of(entries));
        WorkbenchView workspace = mock(WorkbenchView.class);
        when(workspace.candidate()).thenReturn(candidate);
        when(workspace.allowedActions()).thenReturn(actions);
        when(workspace.primaryBlocker()).thenReturn(blocker);
        when(candidates.workspaceForCandidate(TENANT, ACTOR, PLAN, RELEASE)).thenReturn(workspace);
    }

    private static EntryView entry(UUID model, int revision) {
        EntryView entry = mock(EntryView.class);
        when(entry.modelSpecId()).thenReturn(model);
        when(entry.revision()).thenReturn(revision);
        return entry;
    }

    private static OrderedEntry planEntry(UUID model, Action action) {
        OrderedEntry entry = mock(OrderedEntry.class);
        when(entry.modelSpecId()).thenReturn(model);
        when(entry.action()).thenReturn(action);
        return entry;
    }

    private static CandidateProgress candidate(DeliveryStatus status, List<WorkspaceAction> actions, BlockerView blocker) {
        return new CandidateProgress(RELEASE, 4, CandidateOrigin.BATCH_WORKBENCH, status, List.of(DWD), actions, blocker);
    }

    private static ModelProgress row(UUID model, DataState data, UUID candidate) {
        String name = model.equals(DWD) ? "dwd_order" : "dws_order_day";
        return new ModelProgress(model, name, 3, StructureState.READY, data, List.of(), candidate, null);
    }

    private static Wait wait(UUID model, int revision, Status status, String waitingFor) {
        Instant now = Instant.parse("2026-11-02T08:00:00Z");
        return new Wait(UUID.randomUUID(), TENANT, PLAN, "dev", model, revision, 1, "WITH_MISSING_UPSTREAMS", ACTOR, STRUCTURE,
            status, null, waitingFor, null, null, 0, now, now);
    }
}
