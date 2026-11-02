package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Group;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Status;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Wait;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityException;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.PlanResolution;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.ResolvedModel;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Blocker;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Preview;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateBuildService.BuildAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateBuildService.BuildCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ModelBuildWaitServiceTest {

    private static final String TENANT = "tenant-1";
    private static final String ACTOR = "user-1";
    private static final UUID PLAN = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID STRUCTURE = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID DIM = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID DWD = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final Group GROUP = new Group(TENANT, PLAN, "dev");

    private final ModelBuildWaitRepository waits = mock(ModelBuildWaitRepository.class);
    private final ModelImplementationDependencyService dependencies = mock(ModelImplementationDependencyService.class);
    private final ModelReleaseCandidateApplicationService candidates = mock(ModelReleaseCandidateApplicationService.class);
    private final ModelReleaseCandidateRepository repository = mock(ModelReleaseCandidateRepository.class);
    private final ModelReleaseCandidateBuildService builds = mock(ModelReleaseCandidateBuildService.class);
    private final ModelingExecutionAuthorization authorization = mock(ModelingExecutionAuthorization.class);
    private ModelBuildWaitService service;
    private final Wait dimWait = wait(DIM, 3, 2, STRUCTURE);
    private final Wait dwdWait = wait(DWD, 5, 4, STRUCTURE);

    @BeforeEach
    void setUp() {
        var transactionManager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenAnswer(call -> new org.springframework.transaction.support.SimpleTransactionStatus());
        service = new ModelBuildWaitService(waits, dependencies, candidates, repository, builds, authorization, transactionManager);
        when(waits.lockWaiting(eq(GROUP), any())).thenAnswer(call -> waits.waiting(GROUP).stream()
            .filter(row -> row.id().equals(call.getArgument(1))).findFirst());
        when(waits.matchesBuild(any(), any())).thenReturn(true);
        when(waits.hasVerifiedStructure(any())).thenReturn(true);
        when(waits.markStarted(anyList(), any())).thenReturn(1);
        when(repository.listActiveForPlan(TENANT, PLAN)).thenReturn(List.of());
    }

    @Test
    void aPlanThatJustAskedToBuildIsLookedAtFirst() {
        when(waits.waiting(GROUP)).thenReturn(List.of());

        service.prioritize(TENANT, PLAN, "dev");
        service.prioritize(TENANT, PLAN, "dev");
        service.reconcile();

        verify(waits).waiting(GROUP);
        verify(waits, never()).nextGroup(any());
    }

    @Test
    void waitsWhileTheStructureBuildIsStillRunning() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dimWait, dwdWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("BUILDING");

        var result = service.advance(GROUP);

        assertThat(result.outcome()).isEqualTo(ModelBuildWaitService.Outcome.STRUCTURE_RUNNING);
        verify(builds, never()).build(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void dropsTheWaitsOfAFailedStructureBuild() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dimWait));
        when(waits.hasVerifiedStructure(any())).thenReturn(false);
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_FAILED");

        var result = service.advance(GROUP);

        assertThat(result.outcome()).isEqualTo(ModelBuildWaitService.Outcome.DROPPED);
        verify(waits).markDropped(eq(List.of(dimWait.id())), eq("MODEL_STRUCTURE_BUILD_FAILED"), anyString());
        verify(builds, never()).build(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void theVerifiedNodeOfAFailedStructureBatchMayStartItsOwnDataTrial() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dimWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_FAILED");
        resolve(node(DIM, 3, 2));
        Preview ready = preview();
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(ready);
        CommandResult started = commandResult(UUID.randomUUID());
        when(builds.build(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), any())).thenReturn(started);

        assertThat(service.advance(GROUP).outcome()).isEqualTo(ModelBuildWaitService.Outcome.STARTED);

        verify(waits).hasVerifiedStructure(dimWait);
        verify(waits).markStarted(List.of(dimWait.id()), started.candidate().id());
        verify(waits, never()).markDropped(any(), anyString(), anyString());
    }

    @Test
    void aSameDefinitionWithNewProcessingMayUseItsKeptTableAndStartTheCurrentDataTrial() {
        Wait changedProcessing = wait(DIM, 3, 5, STRUCTURE);
        when(waits.waiting(GROUP)).thenReturn(List.of(changedProcessing));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_FAILED");
        resolve(node(DIM, 3, 5));
        Preview ready = preview();
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(ready);
        CommandResult started = commandResult(UUID.randomUUID());
        when(builds.build(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), any())).thenReturn(started);

        assertThat(service.advance(GROUP).outcome()).isEqualTo(ModelBuildWaitService.Outcome.STARTED);

        verify(waits).hasVerifiedStructure(changedProcessing);
        verify(waits).markStarted(List.of(changedProcessing.id()), started.candidate().id());
    }

    @Test
    void evenAReadyBatchCannotStartAnUnverifiedNode() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dimWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_READY");
        when(waits.hasVerifiedStructure(dimWait)).thenReturn(false);

        assertThat(service.advance(GROUP).outcome()).isEqualTo(ModelBuildWaitService.Outcome.DROPPED);

        verify(builds, never()).build(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void aVerifiedStructureStillWaitsForOdsDataInsteadOfBecomingATrialSuccess() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dwdWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_FAILED");
        resolve(node(DWD, 5, 4));
        Preview pending = preview(new Blocker(
            "ODS_UPSTREAM_DATA_NOT_READY", DWD, "等待接入", Map.of("waitingFor", List.of("ods_patent"))));
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(pending);

        assertThat(service.advance(GROUP).outcome()).isEqualTo(ModelBuildWaitService.Outcome.STILL_WAITING);

        verify(waits).noteWaiting(List.of(dwdWait.id()), "ods_patent");
        verify(builds, never()).build(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void startsTheModelsWithDataAndKeepsTheOthersWaitingForTheirOdsTable() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dimWait, dwdWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_READY");
        resolve(node(DIM, 3, 2), node(DWD, 5, 4));
        Preview preview = preview(new Blocker("ODS_UPSTREAM_DATA_NOT_READY", DWD, "等待 ODS 表接入数据：ods_patent",
            Map.of("waitingFor", List.of("ods_patent"))));
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenAnswer(call -> {
            ModelMaterializationPlanContract.PreviewCommand command = call.getArgument(3);
            return command.requestedModelSpecIds().contains(DWD) ? preview : preview();
        });
        CommandResult started = commandResult(UUID.randomUUID());
        when(builds.build(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), any())).thenReturn(started);

        var result = service.advance(GROUP);

        assertThat(result.outcome()).isEqualTo(ModelBuildWaitService.Outcome.STARTED);
        ArgumentCaptor<BuildCommand> command = ArgumentCaptor.forClass(BuildCommand.class);
        verify(builds).build(eq(TENANT), eq(ACTOR), eq(PLAN), eq(ModelBuildWaitService.intent(List.of(dimWait))), command.capture());
        assertThat(command.getValue().action()).isEqualTo(BuildAction.CREATE_CANDIDATE);
        assertThat(command.getValue().environment()).isEqualTo("dev");
        assertThat(command.getValue().strategy()).isEqualTo(Strategy.WITH_MISSING_UPSTREAMS);
        assertThat(command.getValue().entries()).extracting(ModelReleaseCandidateContract.ScopeEntryCommand::modelSpecId)
            .containsExactly(DIM);
        verify(waits).markStarted(List.of(dimWait.id()), started.candidate().id());
        verify(waits).noteWaiting(List.of(dwdWait.id()), "ods_patent");
        verify(authorization).actor(TENANT, ACTOR, List.of(DIM));
        verify(authorization).actor(TENANT, ACTOR, List.of(DWD));
    }

    @Test
    void keepsWaitingWhenNoModelHasDataYet() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dwdWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_READY");
        resolve(node(DWD, 5, 4));
        Preview preview = preview(new Blocker("ODS_UPSTREAM_DATA_NOT_READY", DWD, "等待",
            Map.of("waitingFor", List.of("ods_a", "ods_b"))));
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview);

        var result = service.advance(GROUP);

        assertThat(result.outcome()).isEqualTo(ModelBuildWaitService.Outcome.STILL_WAITING);
        verify(waits).noteWaiting(List.of(dwdWait.id()), "ods_a,ods_b");
        verify(builds, never()).build(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void dropsAModelChangedWhileWaitingInsteadOfBuildingTheNewRevision() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dimWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_READY");
        resolve(node(DIM, 4, 2));

        var result = service.advance(GROUP);

        assertThat(result.outcome()).isEqualTo(ModelBuildWaitService.Outcome.DROPPED);
        verify(waits).markDropped(eq(List.of(dimWait.id())), eq("MODEL_CHANGED_WHILE_WAITING"), anyString());
        verify(builds, never()).build(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void leavesAModelThatAnotherReleaseAlreadyBuilds() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dimWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_READY");
        resolve(node(DIM, 3, 2));
        CandidateView release = active(CandidateOrigin.BATCH_WORKBENCH, DIM);
        when(repository.listActiveForPlan(TENANT, PLAN)).thenReturn(List.of(release));

        var result = service.advance(GROUP);

        assertThat(result.outcome()).isEqualTo(ModelBuildWaitService.Outcome.DROPPED);
        verify(waits).markDropped(eq(List.of(dimWait.id())), eq("MODEL_ALREADY_IN_RELEASE"), anyString());
    }

    @Test
    void retriesATemporaryPlanBlockAndDropsAModelProblem() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dimWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_READY");
        resolve(node(DIM, 3, 2));
        Preview preview = preview();
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview);
        when(builds.build(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), any()))
            .thenThrow(new ModelReleaseCandidateException("MODEL_MATERIALIZATION_PLAN_BLOCKED", "无法检查 ODS 实际结构",
                Kind.UNPROCESSABLE, Map.of("blockerCodes", List.of("ODS_SCHEMA_INSPECTION_UNAVAILABLE"))))
            .thenThrow(new ModelReleaseCandidateException("MODEL_MATERIALIZATION_PLAN_BLOCKED", "SQL 读取了未声明的表",
                Kind.UNPROCESSABLE, Map.of("blockerCodes", List.of("MODEL_SQL_READ_SET_VIOLATION"))));

        assertThat(service.advance(GROUP).outcome()).isEqualTo(ModelBuildWaitService.Outcome.STILL_WAITING);
        verify(waits).noteAttempt(List.of(dimWait.id()), "MODEL_MATERIALIZATION_PLAN_BLOCKED", "无法检查 ODS 实际结构");

        assertThat(service.advance(GROUP).outcome()).isEqualTo(ModelBuildWaitService.Outcome.DROPPED);
        verify(waits).markDropped(List.of(dimWait.id()), "MODEL_MATERIALIZATION_PLAN_BLOCKED", "SQL 读取了未声明的表");
    }

    @Test
    void stopsWaitingWhenTheRequesterLostAccess() {
        when(waits.waiting(GROUP)).thenReturn(List.of(dimWait));
        when(waits.structureStatus(TENANT, STRUCTURE)).thenReturn("STRUCTURE_READY");
        when(authorization.actor(TENANT, ACTOR, List.of(DIM)))
            .thenThrow(new ModelingIdentityException(403, "MODEL_EXECUTION_AUTHORIZATION_REVOKED", "revoked"));

        var result = service.advance(GROUP);

        assertThat(result.outcome()).isEqualTo(ModelBuildWaitService.Outcome.DROPPED);
        verify(waits).markDropped(eq(List.of(dimWait.id())), eq("MODEL_EXECUTION_AUTHORIZATION_REVOKED"), anyString());
    }

    @Test
    void givesUpAfterRepeatedTemporaryFailures() {
        Wait tired = new Wait(UUID.randomUUID(), TENANT, PLAN, "dev", DIM, 3, 2, "WITH_MISSING_UPSTREAMS", ACTOR, null,
            Status.WAITING, null, null, null, null, ModelBuildWaitService.MAX_ATTEMPTS - 1, Instant.now(), Instant.now());
        when(waits.waiting(GROUP)).thenReturn(List.of(tired));
        when(authorization.actor(TENANT, ACTOR, List.of(DIM)))
            .thenThrow(new ModelingIdentityException(503, "MODELING_IDENTITY_UNAVAILABLE", "directory down"));

        var result = service.advance(GROUP);

        assertThat(result.outcome()).isEqualTo(ModelBuildWaitService.Outcome.DROPPED);
        verify(waits).markDropped(eq(List.of(tired.id())), eq("MODELING_IDENTITY_UNAVAILABLE"), anyString());
        verify(waits, never()).noteAttempt(anyList(), anyString(), anyString());
    }

    @Test
    void listsTheTablesASelectedModelStillWaitsFor() {
        Wait row = new Wait(dimWait.id(), TENANT, PLAN, "dev", DIM, 3, 2, "WITH_MISSING_UPSTREAMS", ACTOR, STRUCTURE,
            Status.WAITING, null, "ods_a, ods_b", null, null, 0, Instant.now(), Instant.now());
        when(waits.latest(TENANT, PLAN, "dev")).thenReturn(List.of(row));

        var view = service.list(TENANT, ACTOR, PLAN, " dev ");

        verify(candidates).requireMaintainer(TENANT, ACTOR, PLAN);
        assertThat(view).singleElement().satisfies(wait -> {
            assertThat(wait.modelSpecId()).isEqualTo(DIM);
            assertThat(wait.waitingFor()).containsExactly("ods_a", "ods_b");
        });
    }

    @Test
    void cancellingDeduplicatesModelsAndRequiresPlanMaintenance() {
        when(waits.cancel(TENANT, PLAN, "dev", List.of(DIM), ACTOR)).thenReturn(1);

        assertThat(service.cancel(TENANT, ACTOR, PLAN, " dev ", List.of(DIM, DIM))).isEqualTo(1);

        verify(candidates).requireMaintainer(TENANT, ACTOR, PLAN);
        verify(waits).cancel(TENANT, PLAN, "dev", List.of(DIM), ACTOR);
        verify(builds, never()).build(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void repeatedTemporaryPreviewFailuresEventuallyDropOnlyThatWait() {
        Wait tired = new Wait(UUID.randomUUID(), TENANT, PLAN, "dev", DIM, 3, 2, "WITH_MISSING_UPSTREAMS", ACTOR, null,
            Status.WAITING, null, null, null, null, ModelBuildWaitService.MAX_ATTEMPTS - 1, Instant.now(), Instant.now());
        when(waits.waiting(GROUP)).thenReturn(List.of(tired));
        resolve(node(DIM, 3, 2));
        Preview preview = preview(new Blocker("ODS_SCHEMA_INSPECTION_UNAVAILABLE", DIM, "warehouse unavailable", Map.of()));
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview);

        assertThat(service.advance(GROUP).outcome()).isEqualTo(ModelBuildWaitService.Outcome.DROPPED);
        verify(waits).markDropped(eq(List.of(tired.id())), eq("ODS_SCHEMA_INSPECTION_UNAVAILABLE"), anyString());
        verify(builds, never()).build(anyString(), anyString(), any(), anyString(), any());
    }

    private static Wait wait(UUID model, int revision, int implementationRevision, UUID structure) {
        return new Wait(UUID.randomUUID(), TENANT, PLAN, "dev", model, revision, implementationRevision,
            "WITH_MISSING_UPSTREAMS", ACTOR, structure, Status.WAITING, null, null, null, null, 0, Instant.now(), Instant.now());
    }

    private static ResolvedModel node(UUID id, int revision, int implementationRevision) {
        ModelSpecView model = mock(ModelSpecView.class);
        when(model.id()).thenReturn(id);
        when(model.revision()).thenReturn(revision);
        ImplementationView implementation = mock(ImplementationView.class);
        when(implementation.implementationRevision()).thenReturn(implementationRevision);
        return new ResolvedModel(model, implementation, null);
    }

    private void resolve(ResolvedModel... nodes) {
        Map<UUID, ResolvedModel> models = new HashMap<>();
        for (ResolvedModel node : nodes) models.put(node.model().id(), node);
        PlanResolution resolution = new PlanResolution(List.copyOf(models.keySet()), models, Map.of());
        when(dependencies.resolvePlan(eq(TENANT), eq(PLAN), anyList())).thenReturn(resolution);
    }

    private static Preview preview(Blocker... blockers) {
        Preview preview = mock(Preview.class);
        when(preview.blockers()).thenReturn(List.of(blockers));
        return preview;
    }

    private static CommandResult commandResult(UUID candidateId) {
        CandidateView candidate = mock(CandidateView.class);
        when(candidate.id()).thenReturn(candidateId);
        when(candidate.status()).thenReturn(ModelLifecycleContract.DeliveryStatus.BUILDING);
        return new CommandResult(candidate, false, List.of(), List.of());
    }

    private static CandidateView active(CandidateOrigin origin, UUID model) {
        EntryView entry = mock(EntryView.class);
        when(entry.modelSpecId()).thenReturn(model);
        CandidateView candidate = mock(CandidateView.class);
        when(candidate.environment()).thenReturn("dev");
        when(candidate.origin()).thenReturn(origin);
        when(candidate.id()).thenReturn(UUID.randomUUID());
        List<EntryView> entries = List.of(entry);
        when(candidate.entries()).thenReturn(entries);
        return candidate;
    }
}
