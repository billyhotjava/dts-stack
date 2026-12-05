package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.PhysicalIdentity;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.PlanResolution;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.ResolvedModel;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.GeneratedInput;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CreateCandidateCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.RecreateSelection;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.ReuseSelection;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildCommand;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.TargetAction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.ExpectedVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ModelStructureBuildServiceTest {

    private static final String TENANT = "default";
    private static final String ACTOR = "maintainer";
    private static final UUID PLAN = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID ODS = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID DWD = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID DWS = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID DIM = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID DATA_SOURCE = UUID.fromString("10000000-0000-0000-0000-000000000001");

    private final ModelReleaseCandidateApplicationService access = mock(ModelReleaseCandidateApplicationService.class);
    private final ModelReleaseCandidateRepository repository = mock(ModelReleaseCandidateRepository.class);
    private final ModelReleaseCandidateService commands = mock(ModelReleaseCandidateService.class);
    private final ModelMaterializationStartService starts = mock(ModelMaterializationStartService.class);
    private final ModelImplementationDependencyService dependencies = mock(ModelImplementationDependencyService.class);
    private final OdsPreparationService ods = mock(OdsPreparationService.class);
    private final OdsTargetSchemaInspector schemas = mock(OdsTargetSchemaInspector.class);
    private final ModelPhysicalWriterService writers = mock(ModelPhysicalWriterService.class);
    private ModelStructureBuildService service;

    @BeforeEach
    void setUp() {
        service = new ModelStructureBuildService(access, repository, commands, starts, dependencies, ods, schemas, writers);
        when(repository.findByIdempotencyKey(eq(TENANT), anyString())).thenReturn(Optional.empty());
    }

    private static List<ExpectedVersion> pins(UUID... ids) {
        return java.util.Arrays.stream(ids).map(id -> new ExpectedVersion(id,1,1)).toList();
    }

    private static StructureBuildCommand reviewed(UUID... ids) {
        return new StructureBuildCommand("dev",List.of(ids),null,null,null,List.of(),List.of(),pins(ids),List.of());
    }

    @Test
    void anotherEditDuringPhysicalInspectionRequiresReviewBeforeRegistration() {
        resolve(model(DWD, "orders", "orders", List.of("id")));
        var missing = table("orders", false);
        when(schemas.inspect(anyList())).thenReturn(Map.of("orders", missing));
        when(repository.structureVersions(TENANT,PLAN,List.of(DWD),true)).thenReturn(Map.of(DWD,new ExpectedVersion(DWD,2,1)));
        assertThatThrownBy(() -> service.start(TENANT,ACTOR,PLAN,"drift",reviewed(DWD)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_BUILD_PREVIEW_VERSION_CHANGED"));
        var order = org.mockito.Mockito.inOrder(schemas,repository);
        order.verify(schemas).inspect(anyList());
        order.verify(repository).lockPlanForCandidate(TENANT,PLAN);
        verifyNoInteractions(commands, starts);
    }

    @Test
    void skippingAllTargetsCreatesNoCandidate() {
        resolve(model(DWD,"old","old",List.of("id")));
        var result = service.start(TENANT,ACTOR,PLAN,"skip",
            new StructureBuildCommand("dev",List.of(DWD),null,null,null,List.of(),List.of(),pins(DWD),List.of(DWD)));
        assertThat(result.build()).isNull();
        assertThat(result.targets()).extracting(ModelStructureBuildService.TargetView::action).containsExactly(TargetAction.SKIPPED);
        verifyNoInteractions(commands,starts);
    }

    @Test
    void skippingAnUpstreamLeavesItsDependentsAloneAndBuildsTheIndependentModel() {
        var dependent = model(DWD, "detail", "detail", List.of("id"));
        var input = mock(ModelImplementationDependencySnapshotResolver.ModelInput.class);
        when(input.modelSpecId()).thenReturn(ODS);
        var snapshot = mock(ModelImplementationDependencySnapshotResolver.Snapshot.class);
        when(snapshot.modelInputs()).thenReturn(List.of(input));
        resolve(model(ODS, "source", "source", List.of("id")),
            new ResolvedModel(dependent.model(), dependent.implementation(), snapshot),
            model(DIM, "independent", "independent", List.of("id")));
        var missing = table("independent", false);
        when(schemas.inspect(List.of("independent"))).thenReturn(Map.of("independent", missing));
        var draft = candidate(DeliveryStatus.DRAFT);
        var drafted = new CommandResult(draft, false, List.of(), List.of());
        when(commands.createStructureBuild(eq(TENANT), eq(ACTOR), any())).thenReturn(drafted);
        var started = started(candidate(DeliveryStatus.BUILDING));
        var draftId = draft.id();
        when(starts.startWithBuild(eq(TENANT), eq(ACTOR), eq(draftId), eq(1), anyString(), anyString())).thenReturn(started);

        var result = service.start(TENANT, ACTOR, PLAN, "skip-source", new StructureBuildCommand(
            "dev", List.of(ODS, DWD, DIM), null, null, null, List.of(), List.of(), pins(ODS, DWD, DIM), List.of(ODS)));

        assertThat(result.targets()).extracting(ModelStructureBuildService.TargetView::modelSpecId,
            ModelStructureBuildService.TargetView::action).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(ODS, TargetAction.SKIPPED),
                org.assertj.core.groups.Tuple.tuple(DWD, TargetAction.SKIPPED),
                org.assertj.core.groups.Tuple.tuple(DIM, TargetAction.CREATE));
        var created = ArgumentCaptor.forClass(CreateCandidateCommand.class);
        verify(commands).createStructureBuild(eq(TENANT), eq(ACTOR), created.capture());
        assertThat(created.getValue().entries()).extracting(ModelReleaseCandidateContract.ScopeEntryCommand::modelSpecId)
            .containsExactly(DIM);
    }

    @Test
    void keepsTablesThatAlreadyHaveTheModelColumnsAndStartsNothing() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id", "name")));
        when(ods.preview(eq(TENANT), eq("dev"), anyList())).thenReturn(List.of());
        recorded(Map.of(DWD, "dwd_patent"));
        var existing = table("dwd_patent", true, "ID", "name");
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent", existing));

        var result = service.start(TENANT, ACTOR, PLAN, "intent-1", reviewed(DWD));

        assertThat(result.build()).isNull();
        assertThat(result.targets()).singleElement().extracting(ModelStructureBuildService.TargetView::action)
            .isEqualTo(TargetAction.KEEP);
        verify(access).requireMaintainer(TENANT, ACTOR, PLAN);
        verifyNoInteractions(commands, starts);
        assertThat(result.waiting()).isZero();
    }

    @Test
    void buildsOdsMissingAndChangedTablesInOneStructureCandidate() {
        resolve(
            model(ODS, "ods_patent", "ods_patent", List.of("id")),
            model(DWD, "dwd_patent", "dwd_patent", List.of("id", "name")),
            model(DWS, "dws_patent", "dws_patent", List.of("month", "total")),
            model(DIM, "dim_type", "dim_type", List.of("code"))
        );
        OdsPreparationService.Preparation odsPreparation = mock(OdsPreparationService.Preparation.class);
        when(odsPreparation.modelSpecId()).thenReturn(ODS);
        when(odsPreparation.tableName()).thenReturn("ods_patent");
        when(odsPreparation.blockers()).thenReturn(List.of());
        when(ods.preview(eq(TENANT), eq("dev"), anyList())).thenReturn(List.of(odsPreparation));
        Map<String, OdsTargetSchemaInspector.Observation> observed = Map.of(
            "dwd_patent", table("dwd_patent", false),
            "dws_patent", table("dws_patent", false),
            "dim_type", table("dim_type", true, "code")
        );
        recorded(Map.of(DIM, "dim_type"));
        when(schemas.inspect(anyList())).thenReturn(observed);
        CandidateView draft = candidate(DeliveryStatus.DRAFT);
        CommandResult drafted = new CommandResult(draft, false, List.of(), List.of());
        when(commands.createStructureBuild(eq(TENANT), eq(ACTOR), any())).thenReturn(drafted);
        CandidateView building = candidate(DeliveryStatus.BUILDING);
        UUID draftId = draft.id();
        ModelMaterializationStartService.StartResult started = started(building);
        when(starts.startWithBuild(eq(TENANT), eq(ACTOR), eq(draftId), eq(1), anyString(), anyString()))
            .thenReturn(started);

        var result = service.start(TENANT, ACTOR, PLAN, "intent-2",
            reviewed(DIM, DWS, DWD, ODS));

        ArgumentCaptor<CreateCandidateCommand> created = ArgumentCaptor.forClass(CreateCandidateCommand.class);
        verify(commands).createStructureBuild(eq(TENANT), eq(ACTOR), created.capture());
        assertThat(created.getValue().entries()).extracting(ModelReleaseCandidateContract.ScopeEntryCommand::modelSpecId)
            .containsExactly(ODS, DWD, DWS);
        assertThat(created.getValue().environment()).isEqualTo("dev");
        verify(ods).approve(TENANT, draft.id(), List.of(odsPreparation), ACTOR);
        assertThat(result.build()).isSameAs(building);
        assertThat(result.targets()).extracting(ModelStructureBuildService.TargetView::modelSpecId, ModelStructureBuildService.TargetView::action)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(ODS, TargetAction.PREPARE_ODS),
                org.assertj.core.groups.Tuple.tuple(DWD, TargetAction.CREATE),
                org.assertj.core.groups.Tuple.tuple(DWS, TargetAction.CREATE),
                org.assertj.core.groups.Tuple.tuple(DIM, TargetAction.KEEP)
            );
        // A structure deployment never reserves a later data calculation.
        assertThat(result.waiting()).isZero();
    }

    @Test
    void rejectsAutomaticTrialRequestsDuringStructureDeployment() {
        // Legacy combined structure/trial requests must fail before any deployment side effect.
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "legacy-trial-request",
            new StructureBuildCommand("dev", List.of(DWD), null, null, List.of(DWS))))
            .isInstanceOf(ModelReleaseCandidateException.class).hasMessageContaining("单独规划");
        verifyNoInteractions(access, repository, commands, starts, dependencies, ods, schemas, writers);
    }

    @Test
    void aMatchingTableIsKeptOnlyWhenABuildOfThisPlatformRecordedIt() {
        var records = mock(com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.class);
        var properties = new com.yuzhi.dts.platform.config.ModelMaterializationProperties();
        properties.setExecutionTargetKey("pg-main");
        service.useBuildRecords(records, properties);
        var recorded = model(DIM, "dim_type", "dim_type", List.of("id"));
        var leftOver = model(DWD, "dim_status", "dim_status", List.of("id"));
        var renamed = model(DWS, "dim_level", "dim_level", List.of("id"));
        var tables = Map.of(
            "dim_type", table("dim_type", true, "id"),
            "dim_status", table("dim_status", true, "id"),
            "dim_level", table("dim_level", true, "id"));
        when(schemas.inspect(List.of("dim_type", "dim_status", "dim_level"))).thenReturn(tables);
        when(records.latestIdentities(eq(TENANT), eq("dev"), eq("pg-main"), any()))
            .thenReturn(identities(Map.of(DIM, "dim_type", DWS, "dim_level_old")));

        var targets = service.inspectTargets(TENANT, "dev", List.of(recorded, leftOver, renamed), Map.of(), List.of(evidence(DIM)));

        assertThat(targets).extracting(ModelStructureBuildService.TargetView::modelName,
                ModelStructureBuildService.TargetView::action, ModelStructureBuildService.TargetView::reason)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("dim_level", TargetAction.REBUILD, "NOT_RECORDED"),
                org.assertj.core.groups.Tuple.tuple("dim_status", TargetAction.REBUILD, "NOT_RECORDED"),
                org.assertj.core.groups.Tuple.tuple("dim_type", TargetAction.KEEP, null));
    }

    @Test
    void refusesToRebuildAnExistingTableWhoseColumnsChanged() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id", "name")));
        recorded(Map.of(DWD, "dwd_patent"));
        var existing = table("dwd_patent", true, "id");
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent", existing));

        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "changed-table",
            reviewed(DWD)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_STRUCTURE_REBUILD_REQUIRES_REVIEW");
                assertThat(failure.getMessage()).contains("dwd_patent", "保留", "数据", "结构");
            });
        verifyNoInteractions(commands, starts);
        verify(ods, never()).approve(anyString(), any(), anyList(), anyString());
    }

    @Test
    void refusesToOverwriteAnExistingTableWithoutABuildRecord() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id")));
        recorded(Map.of());
        var existing = table("dwd_patent", true, "id");
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent", existing));

        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "unrecorded-table",
            reviewed(DWD)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_STRUCTURE_REBUILD_REQUIRES_REVIEW");
                assertThat(failure.getMessage()).contains("dwd_patent", "保留", "数据", "归属");
            });
        verifyNoInteractions(commands, starts);
    }

    @Test
    void missingBuildRecordDependenciesCannotMakeAnExistingTableKeepable() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id")));
        var existing = table("dwd_patent", true, "id");
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent", existing));

        var targets = service.inspectTargets(TENANT, "dev",
            List.of(model(DWD, "dwd_patent", "dwd_patent", List.of("id"))), Map.of(), List.of());

        assertThat(targets).singleElement().satisfies(target -> {
            assertThat(target.action()).isEqualTo(TargetAction.REBUILD);
            assertThat(target.reason()).isEqualTo(ModelStructureBuildService.TargetView.NOT_RECORDED);
        });
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "missing-record-dependencies",
            reviewed(DWD)))
            .isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(commands, starts);
    }

    @Test
    void refusesAnAutomaticallyIncludedUpstreamThatWouldBeRebuilt() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id")),
            model(DIM, "dim_type", "dim_type", List.of("code", "name")));
        recorded(Map.of(DIM, "dim_type"));
        var missing = table("dwd_patent", false);
        var existingUpstream = table("dim_type", true, "code");
        when(schemas.inspect(anyList())).thenReturn(Map.of(
            "dwd_patent", missing, "dim_type", existingUpstream));

        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "changed-upstream",
            new StructureBuildCommand("dev", List.of(DWD), null, ModelMaterializationPlanContract.Strategy.WITH_MISSING_UPSTREAMS, null, List.of(), List.of(), pins(DWD,DIM), List.of())))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_STRUCTURE_REBUILD_REQUIRES_REVIEW");
                assertThat(failure.getMessage()).contains("dim_type", "保留", "数据");
            });
        verifyNoInteractions(commands, starts);
    }

    @Test
    void replaysTheSameIntentWithoutResolvingAgain() {
        CandidateView existing = candidate(DeliveryStatus.BUILDING);
        when(repository.findByIdempotencyKey(TENANT, ModelStructureBuildService.key("intent-3", "create")))
            .thenReturn(Optional.of(existing));

        var result = service.start(TENANT, ACTOR, PLAN, "intent-3", reviewed(DWD));

        assertThat(result.replayed()).isTrue();
        assertThat(result.build()).isSameAs(existing);
        verifyNoInteractions(dependencies, commands, starts);
    }

    @Test
    void stopsWhenAnOdsTargetNeedsAttentionFirst() {
        resolve(model(ODS, "ods_patent", "ods_patent", List.of("id")));
        OdsPreparationService.Preparation blocked = mock(OdsPreparationService.Preparation.class);
        when(blocked.modelSpecId()).thenReturn(ODS);
        when(blocked.tableName()).thenReturn("ods_patent");
        when(blocked.blockers()).thenReturn(List.of("ODS_TARGET_NOT_MANAGED"));
        when(ods.preview(eq(TENANT), eq("dev"), anyList())).thenReturn(List.of(blocked));

        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "intent-4", reviewed(ODS)))
            .isInstanceOf(ModelReleaseCandidateException.class)
            .extracting(failure -> ((ModelReleaseCandidateException) failure).code())
            .isEqualTo("ODS_PREPARATION_BLOCKED");
        verify(commands, never()).createStructureBuild(anyString(), anyString(), any());
    }

    @Test
    void rejectsRequestsWithoutModelsOrKey() {
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "intent", new StructureBuildCommand("dev", List.of(), null)))
            .isInstanceOf(ModelReleaseCandidateException.class);
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, " ", reviewed(DWD)))
            .isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(access);
    }

    @Test
    void targetTablePrefersTheVisualNameThenSettingsThenTheDbtName() {
        ImplementationView visual = implementation(DWD, "model.p.dwd_patent", Map.of("targetPhysicalName", "configured"),
            List.of(new GeneratedInput("VISUAL", Map.of("visualImplementation", Map.of("settings", Map.of("targetPhysicalName", "visual_name"))))));
        ImplementationView configured = implementation(DWD, "model.p.dwd_patent", Map.of("targetPhysicalName", "configured"), List.of());
        ImplementationView dbt = implementation(DWD, "model.p.dwd_patent", Map.of(), List.of());

        assertThat(ModelStructureBuildService.targetTable(visual)).isEqualTo("visual_name");
        assertThat(ModelStructureBuildService.targetTable(configured)).isEqualTo("configured");
        assertThat(ModelStructureBuildService.targetTable(dbt)).isEqualTo("dwd_patent");
    }

    @Test
    void structureOutcomesAreTerminalAndReleaseTheModel() {
        assertThat(DeliveryStatus.canTransition(DeliveryStatus.BUILDING, DeliveryStatus.STRUCTURE_READY)).isTrue();
        assertThat(DeliveryStatus.canTransition(DeliveryStatus.BUILDING, DeliveryStatus.STRUCTURE_FAILED)).isTrue();
        for (DeliveryStatus next : DeliveryStatus.values()) {
            assertThat(DeliveryStatus.canTransition(DeliveryStatus.STRUCTURE_READY, next)).isFalse();
            assertThat(DeliveryStatus.canTransition(DeliveryStatus.STRUCTURE_FAILED, next)).isFalse();
        }
        assertThat(DeliveryStatus.STRUCTURE_READY.allowedActions()).isEmpty();
        assertThat(ModelCandidateScopePolicy.isActive(candidate(DeliveryStatus.STRUCTURE_READY))).isFalse();
        assertThat(ModelCandidateScopePolicy.isActive(candidate(DeliveryStatus.STRUCTURE_FAILED))).isFalse();
        assertThat(ModelCandidateScopePolicy.isActive(candidate(DeliveryStatus.BUILDING))).isTrue();
    }

    private static ModelMaterializationStartService.StartResult started(CandidateView building) {
        CommandResult command = new CommandResult(building, false, List.of(), List.of());
        ModelMaterializationStartService.StartResult started = mock(ModelMaterializationStartService.StartResult.class);
        when(started.command()).thenReturn(command);
        return started;
    }

    @Test
    void matchingUnrecordedDownstreamTableRequiresItsReviewedBaselineAndEntersTheBuild() {
        var model = model(DWD,"dwd_patent","dwd_patent",List.of("id"));
        when(model.model().layer()).thenReturn(ModelSpecContract.Layer.DWD);
        resolve(model);
        recorded(Map.of());
        var actual = table("dwd_patent",true,"id");
        var observed = new OdsTargetSchemaInspector.Observation("db","public","dwd_patent","fingerprint",Instant.EPOCH,
                actual.structure(),DATA_SOURCE,"fingerprint",1L,8192L,"signature");
        when(schemas.inspect(anyList())).thenReturn(Map.of("dwd_patent",observed));
        var store=mock(ReviewedDownstreamTableRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"downstreamTables",store);
        var review=service.inspectTargets(TENANT,"dev",List.of(model),Map.of(), List.of()).getFirst().reuseTarget();
        assertThat(review.objectId()).isEqualTo(42L);
        assertThatThrownBy(() -> service.start(TENANT,ACTOR,PLAN,"unconfirmed",reviewed(DWD)))
                .hasMessageContaining("核对");
        var stale=new ModelStructureBuildService.ReuseSelection(DWD,"previous");
        assertThatThrownBy(() -> service.start(TENANT,ACTOR,PLAN,"changed",
                new StructureBuildCommand("dev",List.of(DWD),null,null,null,List.of(),List.of(stale),pins(DWD),List.of()))).hasMessageContaining("已变化");
        verifyNoInteractions(store);
        var draft=candidate(DeliveryStatus.DRAFT);
        var drafted = new CommandResult(draft,false,List.of(),List.of());
        when(commands.createStructureBuild(eq(TENANT),eq(ACTOR),any())).thenReturn(drafted);
        var queued = started(candidate(DeliveryStatus.BUILDING));
        UUID candidateId = draft.id();
        when(starts.startWithBuild(eq(TENANT),eq(ACTOR),eq(candidateId),eq(1),anyString(),anyString())).thenReturn(queued);
        var accepted=new ModelStructureBuildService.ReuseSelection(DWD,review.baseline());
        var result=service.start(TENANT,ACTOR,PLAN,"confirmed",new StructureBuildCommand("dev",List.of(DWD),null,null,null,List.of(),List.of(accepted),pins(DWD),List.of()));
        assertThat(result.targets().getFirst().action()).isEqualTo(TargetAction.VERIFY_EXISTING);
        verify(store).confirm(TENANT,draft.id(),DWD,review);
    }

    @Test
    void matchingLegacyTableRequiresTheUserToConfirmReuseOfTheObservedObject() {
        var model = model(DWD, "detail", "detail", List.of("id"));
        when(model.model().layer()).thenReturn(ModelSpecContract.Layer.DWD);
        when(model.model().checksum()).thenReturn("model-checksum");
        when(model.implementation().implementationChecksum()).thenReturn("implementation-checksum");
        resolve(model);
        var records = mock(PhysicalRelationObservationRepository.class);
        var properties = new ModelMaterializationProperties();
        properties.setExecutionTargetKey("pg-main");
        service.useBuildRecords(records, properties);
        when(records.latestIdentities(TENANT, "dev", "pg-main", Set.of(DWD))).thenReturn(Map.of(DWD,
            new PhysicalIdentity(null, "db", "public", "detail", null, true, true, DWD, null)));
        var actual = table("detail", true, "id");
        var observed = new OdsTargetSchemaInspector.Observation("db", "public", "detail", "fingerprint", Instant.EPOCH,
            actual.structure(), DATA_SOURCE, "fingerprint", 24L, 8192L, "column-signature");
        when(schemas.inspect(List.of("detail"))).thenReturn(Map.of("detail", observed));
        var store = mock(ReviewedDownstreamTableRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "downstreamTables", store);

        var target = service.inspectTargets(TENANT, "dev", List.of(model), Map.of(), List.of(evidence(DWD))).getFirst();
        assertThat(target.action()).isEqualTo(TargetAction.REBUILD);
        var review = new ReviewedDownstreamTable(DATA_SOURCE, "db", "public", "detail", 42L, "column-signature",
            "fingerprint.model-checksum.implementation-checksum");
        assertThat(target.reuseTarget()).isEqualTo(review);
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "unconfirmed-legacy", reviewed(DWD)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_STRUCTURE_REBUILD_REQUIRES_REVIEW"));
        verifyNoInteractions(commands, starts, store);

        var selection = new ModelStructureBuildService.ReuseSelection(DWD, review.baseline());
        var command = new StructureBuildCommand("dev", List.of(DWD), null, null, null, List.of(), List.of(selection), pins(DWD), List.of());
        var changed = new OdsTargetSchemaInspector.Observation("db", "public", "detail", "changed", Instant.EPOCH,
            actual.structure(), DATA_SOURCE, "changed", 24L, 8192L, "other-signature");
        when(schemas.inspect(List.of("detail"))).thenReturn(Map.of("detail", changed));
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "stale-legacy", command))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_TABLE_REUSE_STALE"));
        verifyNoInteractions(commands, starts, store);

        when(schemas.inspect(List.of("detail"))).thenReturn(Map.of("detail", observed));
        var draft = candidate(DeliveryStatus.DRAFT);
        var draftId = draft.id();
        var created = new CommandResult(draft, false, List.of(), List.of());
        var queued = started(candidate(DeliveryStatus.BUILDING));
        when(commands.createStructureBuild(eq(TENANT), eq(ACTOR), any())).thenReturn(created);
        when(starts.startWithBuild(eq(TENANT), eq(ACTOR), eq(draftId), eq(1), anyString(), anyString())).thenReturn(queued);

        var result = service.start(TENANT, ACTOR, PLAN, "confirmed-legacy", command);

        assertThat(result.targets().getFirst().action()).isEqualTo(TargetAction.VERIFY_EXISTING);
        verify(store).confirm(TENANT, draftId, DWD, review);
    }

    @Test
    void recreatesOnlyIndividuallyConfirmedTablesWithRecreationBaselines() {
        var reused = model(DWD, "detail_a", "detail_a", List.of("id"));
        var firstRebuilt = model(DWS, "detail_b", "detail_b", List.of("id", "new_column"));
        var secondRebuilt = model(DIM, "detail_c", "detail_c", List.of("id", "new_column"));
        when(reused.model().layer()).thenReturn(ModelSpecContract.Layer.DWD);
        when(firstRebuilt.model().layer()).thenReturn(ModelSpecContract.Layer.DWS);
        when(secondRebuilt.model().layer()).thenReturn(ModelSpecContract.Layer.ADS);
        resolve(reused, firstRebuilt, secondRebuilt);
        recorded(Map.of());
        var observed = new java.util.LinkedHashMap<String, OdsTargetSchemaInspector.Observation>();
        for (String name : List.of("detail_a", "detail_b", "detail_c")) {
            var existing = table(name, true, "id");
            observed.put(name, new OdsTargetSchemaInspector.Observation("db", "public", name, "fingerprint-" + name,
                Instant.EPOCH, existing.structure(), DATA_SOURCE, "ingestion-fingerprint", 1L, 8192L, "column-signature"));
        }
        when(schemas.inspect(anyList())).thenReturn(observed);
        var store = mock(ReviewedDownstreamTableRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "downstreamTables", store);

        var targets = service.inspectTargets(TENANT, "dev", List.of(reused, firstRebuilt, secondRebuilt), Map.of(), List.of());
        var reuseReview = targets.get(0).reuseTarget();
        var alternateRecreateReview = targets.get(0).recreateTarget();
        var firstRecreateReview = targets.get(1).recreateTarget();
        var secondRecreateReview = targets.get(2).recreateTarget();
        assertThat(alternateRecreateReview.baseline()).isNotEqualTo(reuseReview.baseline());

        var unconfirmed = new RecreateSelection(DWD, alternateRecreateReview.baseline(), false);
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "unconfirmed-recreate", new StructureBuildCommand(
            "dev", List.of(DWD), null, null, null, List.of(), List.of(), pins(DWD), List.of(), List.of(unconfirmed))))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_TABLE_RECREATE_CONFIRMATION_REQUIRED");
                assertThat(failure.kind()).isEqualTo(ModelReleaseCandidateException.Kind.CONFLICT);
            });
        var swappedBaseline = new RecreateSelection(DWD, reuseReview.baseline(), true);
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "wrong-recreate-review", new StructureBuildCommand(
            "dev", List.of(DWD), null, null, null, List.of(), List.of(), pins(DWD), List.of(), List.of(swappedBaseline))))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_TABLE_REUSE_STALE"));
        verifyNoInteractions(commands, starts, store);
        verify(repository, never()).lockPlanForCandidate(TENANT, PLAN);

        var draft = candidate(DeliveryStatus.DRAFT);
        var draftId = draft.id();
        var created = new CommandResult(draft, false, List.of(), List.of());
        var queued = started(candidate(DeliveryStatus.BUILDING));
        when(commands.createStructureBuild(eq(TENANT), eq(ACTOR), any())).thenReturn(created);
        when(starts.startWithBuild(eq(TENANT), eq(ACTOR), eq(draftId), eq(1), anyString(), anyString())).thenReturn(queued);

        var result = service.start(TENANT, ACTOR, PLAN, "explicit-recreate", new StructureBuildCommand(
            "dev", List.of(DWD, DWS, DIM), null, null, null, List.of(), List.of(new ReuseSelection(DWD, reuseReview.baseline())),
            pins(DWD, DWS, DIM), List.of(), List.of(new RecreateSelection(DWS, firstRecreateReview.baseline(), true),
                new RecreateSelection(DIM, secondRecreateReview.baseline(), true))));

        assertThat(result.targets()).extracting(ModelStructureBuildService.TargetView::action)
            .containsExactly(TargetAction.VERIFY_EXISTING, TargetAction.RECREATE, TargetAction.RECREATE);
        verify(store).confirm(TENANT, draftId, DWD, reuseReview);
        verify(store).confirm(TENANT, draftId, DWS, firstRecreateReview);
        verify(store).confirm(TENANT, draftId, DIM, secondRecreateReview);
    }

    @Test
    void legacyTableReuseRequiresBothMissingIdsVerifiedMatchingCoordinatesAndMatchingColumns() {
        var model = model(DWD, "detail", "detail", List.of("id"));
        when(model.model().layer()).thenReturn(ModelSpecContract.Layer.DWD);
        var records = mock(PhysicalRelationObservationRepository.class);
        var properties = new ModelMaterializationProperties();
        properties.setExecutionTargetKey("pg-main");
        service.useBuildRecords(records, properties);
        var actual = table("detail", true, "id");
        var observed = new OdsTargetSchemaInspector.Observation("db", "public", "detail", "fingerprint", Instant.EPOCH,
            actual.structure(), DATA_SOURCE, "fingerprint", 24L, 8192L, "column-signature");
        when(schemas.inspect(List.of("detail"))).thenReturn(Map.of("detail", observed));

        var invalidForReuse = List.of(
            new PhysicalIdentity(null, "other_db", "public", "detail", null, true, true, DWD, null),
            new PhysicalIdentity(null, "db", "other_schema", "detail", null, true, true, DWD, null),
            new PhysicalIdentity(null, "db", "public", "other_table", null, true, true, DWD, null),
            new PhysicalIdentity(null, "db", "public", "detail", null, false, true, DWD, null),
            new PhysicalIdentity(null, "db", "public", "detail", null, true, false, DWD, null),
            new PhysicalIdentity(DATA_SOURCE, "db", "public", "detail", null, true, true, DWD, null),
            new PhysicalIdentity(DATA_SOURCE, "db", "public", "detail", 99L, true, true, DWD, null)
        );
        for (var invalid : invalidForReuse) {
            when(records.latestIdentities(TENANT, "dev", "pg-main", Set.of(DWD))).thenReturn(Map.of(DWD, invalid));
            var target = service.inspectTargets(TENANT, "dev", List.of(model), Map.of(), List.of()).getFirst();
            assertThat(target.action()).isEqualTo(TargetAction.REBUILD);
            assertThat(target.reuseTarget()).isNull();
        }

        when(records.latestIdentities(TENANT, "dev", "pg-main", Set.of(DWD))).thenReturn(Map.of(DWD,
            new PhysicalIdentity(null, "db", "public", "detail", null, true, true, DWD, null)));
        var changedModel = model(DWD, "detail", "detail", List.of("id", "new_column"));
        when(changedModel.model().layer()).thenReturn(ModelSpecContract.Layer.DWD);

        var target = service.inspectTargets(TENANT, "dev", List.of(changedModel), Map.of(), List.of()).getFirst();

        assertThat(target.action()).isEqualTo(TargetAction.REBUILD);
        assertThat(target.reason()).isEqualTo(ModelStructureBuildService.TargetView.COLUMNS_CHANGED);
        assertThat(target.reuseTarget()).isNull();
    }

    private void recorded(Map<UUID, String> targets) {
        var records = mock(com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.class);
        var properties = new com.yuzhi.dts.platform.config.ModelMaterializationProperties();
        properties.setExecutionTargetKey("pg-main");
        service.useBuildRecords(records, properties);
        when(records.latestIdentities(eq(TENANT), eq("dev"), eq("pg-main"), any())).thenReturn(identities(targets));
    }

    private static Map<UUID,com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.PhysicalIdentity> identities(Map<UUID,String> targets) {
        return targets.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,entry->
            new com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.PhysicalIdentity(DATA_SOURCE,"db","public",entry.getValue(),42L,true,true,entry.getKey(),null)));
    }

    private static ModelMaterializationPlanContract.OrderedEntry evidence(UUID id) {
        var entry = mock(ModelMaterializationPlanContract.OrderedEntry.class);
        when(entry.modelSpecId()).thenReturn(id);
        when(entry.relationEvidenceId()).thenReturn(id);
        return entry;
    }

    private ModelMaterializationPlanContract.Preview resolve(ResolvedModel... models) {
        Map<UUID, ResolvedModel> byId = new java.util.LinkedHashMap<>();
        for (ResolvedModel model : models) byId.put(model.model().id(), model);
        PlanResolution resolution = mock(PlanResolution.class);
        when(resolution.models()).thenReturn(byId);
        when(repository.structureVersions(eq(TENANT),eq(PLAN),anyList(),anyBoolean())).thenAnswer(call -> {
            List<UUID> ids = call.getArgument(2);
            return ids.stream().filter(byId::containsKey).collect(java.util.stream.Collectors.toMap(id -> id, id -> new ExpectedVersion(id,1,1)));
        });
        when(dependencies.resolvePlan(eq(TENANT), eq(PLAN), anyList())).thenReturn(resolution);
        var preview = mock(ModelMaterializationPlanContract.Preview.class);
        var entries = java.util.Arrays.stream(models).map(node -> {
            var entry = mock(ModelMaterializationPlanContract.OrderedEntry.class);
            UUID modelId = node.model().id();
            when(entry.modelSpecId()).thenReturn(modelId);
            when(entry.relationEvidenceId()).thenReturn(modelId);
            when(entry.action()).thenReturn(ModelMaterializationPlanContract.Action.BUILD);
            return entry;
        }).toList();
        when(preview.orderedEntries()).thenReturn(entries);
        when(preview.blockers()).thenReturn(List.of());
        when(access.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview);
        return preview;
    }

    private static ResolvedModel model(UUID id, String name, String table, List<String> fields) {
        ModelSpecView spec = mock(ModelSpecView.class);
        when(spec.id()).thenReturn(id);
        when(spec.revision()).thenReturn(1);
        when(spec.name()).thenReturn(name);
        when(spec.planId()).thenReturn(PLAN);
        List<ModelField> modelFields = fields.stream().map(field -> {
            ModelField modelField = mock(ModelField.class);
            when(modelField.name()).thenReturn(field);
            when(modelField.dataType()).thenReturn("text");
            return modelField;
        }).toList();
        when(spec.fields()).thenReturn(modelFields);
        return new ResolvedModel(spec, implementation(id, "model.p." + table, Map.of(), List.of()), null);
    }

    private static ImplementationView implementation(UUID id, String dbtUniqueId, Map<String, Object> settings,
        List<ModelLifecycleContract.ImplementationInput> inputs) {
        ImplementationView implementation = mock(ImplementationView.class);
        when(implementation.modelSpecId()).thenReturn(id);
        when(implementation.implementationRevision()).thenReturn(1);
        when(implementation.dbtUniqueId()).thenReturn(dbtUniqueId);
        when(implementation.settings()).thenReturn(settings);
        when(implementation.inputs()).thenReturn(inputs);
        return implementation;
    }

    private static OdsTargetSchemaInspector.Observation table(String name, boolean exists, String... columns) {
        List<OdsSchemaDiff.Column> observed = java.util.Arrays.stream(columns).map(column -> {
            OdsSchemaDiff.Column value = mock(OdsSchemaDiff.Column.class);
            when(value.name()).thenReturn(column);
            when(value.dataType()).thenReturn("text");
            return value;
        }).toList();
        OdsSchemaDiff.Table structure = mock(OdsSchemaDiff.Table.class);
        when(structure.exists()).thenReturn(exists);
        when(structure.kind()).thenReturn("TABLE");
        when(structure.objectId()).thenReturn(exists?42L:null);
        when(structure.columns()).thenReturn(observed);
        return new OdsTargetSchemaInspector.Observation("db", "public", name, "f", Instant.EPOCH, structure,DATA_SOURCE);
    }

    @Test
    void theSameTableNameAndColumnsCannotAuthorizeKeepingAReplacedPhysicalObject() {
        recorded(Map.of(DWD,"dwd_patent"));
        var actual=table("dwd_patent",true,"id");when(actual.structure().objectId()).thenReturn(99L);
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent",actual));
        var result=service.inspectTargets(TENANT,"dev",List.of(model(DWD,"dwd_patent","dwd_patent",List.of("id"))),Map.of(), List.of());
        assertThat(result).singleElement().satisfies(target->{
            assertThat(target.action()).isEqualTo(TargetAction.REBUILD);assertThat(target.reason()).isEqualTo("NOT_RECORDED");
        });
        verifyNoInteractions(commands,starts);
    }

    @Test
    void aTableBuiltFromSqlKeepsThePrecisionItsSqlCastsTo() {
        recorded(Map.of(DWD, "dwd_budget"));
        var model = model(DWD, "dwd_budget", "dwd_budget", List.of("book_cost"));
        when(model.model().fields().getFirst().dataType()).thenReturn("decimal");
        var existing = table("dwd_budget", true, "book_cost");
        when(existing.structure().columns().getFirst().dataType()).thenReturn("numeric(22,6)");
        when(schemas.inspect(List.of("dwd_budget"))).thenReturn(Map.of("dwd_budget", existing));

        var targets = service.inspectTargets(TENANT, "dev", List.of(model), Map.of(), List.of(evidence(DWD)));

        assertThat(targets).singleElement().extracting(ModelStructureBuildService.TargetView::action)
            .isEqualTo(TargetAction.KEEP);
    }

    @Test
    void anUnrecordedViewWithTheModelColumnsIsReplaced() {
        recorded(Map.of());
        var model = model(DWS, "ads_progress", "ads_progress", List.of("id"));
        when(model.implementation().materialization()).thenReturn("view");
        var existing = table("ads_progress", true, "id");
        when(existing.structure().kind()).thenReturn("v");
        when(schemas.inspect(List.of("ads_progress"))).thenReturn(Map.of("ads_progress", existing));

        var targets = service.inspectTargets(TENANT, "dev", List.of(model), Map.of(), List.of());

        assertThat(targets).singleElement().satisfies(target -> {
            assertThat(target.action()).isEqualTo(TargetAction.CREATE);
            assertThat(target.reason()).isNull();
        });
    }

    @Test
    void aRecordedViewWithThePreviousStructureFilterIsRepairedAndThenKept() {
        String name = "ads_progress";
        recorded(Map.of(DWS, name));
        var view = model(DWS, name, name, List.of("id"));
        when(view.implementation().materialization()).thenReturn("view");
        var live = table(name, true, "id");
        when(live.structure().kind()).thenReturn("v");
        var filtered = new OdsTargetSchemaInspector.Observation(
            live.database(), live.schema(), name, live.fingerprint(), live.inspectedAt(), live.structure(),
            live.dataSourceId(), live.ingestionFingerprint(), 0L, 0L, null, true);
        when(schemas.inspect(List.of(name))).thenReturn(Map.of(name, filtered), Map.of(name, live));
        var evidence = List.of(evidence(DWS));

        assertThat(service.inspectTargets(TENANT, "dev", List.of(view), Map.of(), evidence))
            .singleElement().extracting(ModelStructureBuildService.TargetView::action).isEqualTo(TargetAction.CREATE);
        assertThat(service.inspectTargets(TENANT, "dev", List.of(view), Map.of(), evidence))
            .singleElement().extracting(ModelStructureBuildService.TargetView::action).isEqualTo(TargetAction.KEEP);
    }

    @Test
    void ordinaryTableAtViewTargetRequiresArchiveApprovalAndAnAvailableWriter() {
        var model = model(DWS, "示例", "custom_output", List.of("id"));
        when(model.implementation().materialization()).thenReturn("view");
        when(model.model().layer()).thenReturn(ModelSpecContract.Layer.ADS);
        var existing = table("custom_output", true, "id");
        var observed = new OdsTargetSchemaInspector.Observation("db", "sales", "custom_output", "fingerprint",
            Instant.EPOCH, existing.structure(), DATA_SOURCE, "fingerprint", 0L, 0L, "signature");
        when(schemas.inspect(List.of("custom_output"))).thenReturn(Map.of("custom_output", observed));
        var target = service.inspectTargets(TENANT, "dev", List.of(model), Map.of(), List.of()).getFirst();
        assertThat(target.reuseTarget()).isNull();
        assertThat(target.recreateTarget().mode()).isEqualTo(ReviewedDownstreamTable.MODE_ARCHIVE_FOR_VIEW);
        assertThat(target.recreateTarget().objectId()).isEqualTo(42L);
        when(existing.structure().dependencies()).thenReturn(List.of("VIEW:sales.existing_reader"));
        var blocked = service.inspectTargets(TENANT, "dev", List.of(model), Map.of(), List.of()).getFirst();
        assertThat(blocked.recreateTarget()).isNull();
        assertThat(blocked.reason()).contains("existing_reader");
        when(existing.structure().dependencies()).thenReturn(List.of());
        when(writers.preview(List.of("custom_output"))).thenReturn(Map.of("custom_output",
            new ModelPhysicalWriterService.Owners(java.util.Set.of(UUID.randomUUID()), false)));
        assertThat(service.inspectTargets(TENANT, "dev", List.of(model), Map.of(), List.of()).getFirst().recreateTarget()).isNull();
    }

    @Test
    void anExistingViewWhoseColumnsChangedIsReplacedDirectly() {
        recorded(Map.of());
        var model = model(DWS, "ads_progress", "ads_progress", List.of("id", "new_col"));
        when(model.implementation().materialization()).thenReturn("view");
        var existing = table("ads_progress", true, "id");
        when(existing.structure().kind()).thenReturn("v");
        when(schemas.inspect(List.of("ads_progress"))).thenReturn(Map.of("ads_progress", existing));

        var targets = service.inspectTargets(TENANT, "dev", List.of(model), Map.of(), List.of());

        assertThat(targets).singleElement().satisfies(target -> {
            assertThat(target.action()).isEqualTo(TargetAction.CREATE);
            assertThat(target.reason()).isNull();
        });
    }

    @Test
    void aDerivedTableWhoseColumnsChangedExposesRecreateTargetForExplicitConfirmation() {
        recorded(Map.of());
        var dwdModel = model(DWD, "biz_dwd_budget", "biz_dwd_budget", List.of("id", "amount"));
        when(dwdModel.model().layer()).thenReturn(ModelSpecContract.Layer.DWD);
        when(dwdModel.model().checksum()).thenReturn("m".repeat(64));
        when(dwdModel.implementation().implementationChecksum()).thenReturn("i".repeat(64));
        var raw = table("biz_dwd_budget", true, "id");
        var existing = new OdsTargetSchemaInspector.Observation(
            "db", "public", "biz_dwd_budget", "f", Instant.EPOCH, raw.structure(), DATA_SOURCE, "f", 0L, 0L, "c".repeat(64));
        when(schemas.inspect(List.of("biz_dwd_budget"))).thenReturn(Map.of("biz_dwd_budget", existing));

        var targets = service.inspectTargets(TENANT, "dev", List.of(dwdModel), Map.of(), List.of());

        assertThat(targets).singleElement().satisfies(target -> {
            assertThat(target.action()).isEqualTo(TargetAction.REBUILD);
            assertThat(target.reason()).isEqualTo(ModelStructureBuildService.TargetView.COLUMNS_CHANGED);
            assertThat(target.reuseTarget()).isNull();
            assertThat(target.recreateTarget()).isNotNull();
            assertThat(target.recreateTarget().recreate()).isTrue();
        });
    }

    @Test
    void blockedBatchReturnsADisplayableNamedCauseAndAllBlockers() {
        var plan = resolve(model(DWD, "预算明细", "budget", List.of("id")));
        var blockers = java.util.stream.IntStream.range(0, 12)
            .mapToObj(i -> new ModelMaterializationPlanContract.Blocker("MODEL_TEST_BLOCKER", DWD,
                "请核对旧表" + "的字段".repeat(200), Map.of("index", i))).toList();
        when(plan.blockers()).thenReturn(blockers);
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "blocked-batch", reviewed(DWD)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, e -> {
                assertThat(e.getMessage()).startsWith("预算明细：").contains("另有 11 项").hasSizeLessThan(500);
                assertThat(((Map<?, ?>) e.details()).get("blockers")).isEqualTo(blockers);
            });
        verifyNoInteractions(commands, starts);
    }

    @Test
    void oldTableCanOnlyBeRebuiltWithItsSelectedPlainViews() {
        var model = model(DWD, "budget", "budget", List.of("new_field"));
        when(model.model().layer()).thenReturn(ModelSpecContract.Layer.DWD);
        var view = model(DWS, "report", "report", List.of("id"));
        when(view.implementation().materialization()).thenReturn("view");
        var raw = table("budget", true, "id");
        when(raw.structure().dependencies()).thenReturn(List.of("VIEW:public.report"));
        var existing = new OdsTargetSchemaInspector.Observation("db", "public", "budget", "f", Instant.EPOCH,
            raw.structure(), DATA_SOURCE, "f", 0L, 0L, "c".repeat(64));
        var report = table("report", true, "id");
        when(report.structure().kind()).thenReturn("v");
        when(schemas.inspect(anyList())).thenReturn(Map.of("budget", existing, "report", report));
        var blocked = service.inspectTargets(TENANT, "dev", List.of(model), Map.of(), List.of()).getFirst();
        assertThat(blocked.recreateTarget()).isNull();
        assertThat(blocked.reason()).contains("public.report", "一并勾选").doesNotContain("VIEW:");
        var allowed = service.inspectTargets(TENANT, "dev", List.of(model, view), Map.of(), List.of()).getFirst();
        assertThat(allowed.recreateTarget().dependentViews()).containsExactly("public.report");
        when(raw.structure().dependencies()).thenReturn(List.of("VIEW_IN_USE:public.report"));
        when(report.structure().dependencies()).thenReturn(List.of("VIEW:public.external_reader"));
        var external = service.inspectTargets(TENANT, "dev", List.of(model, view), Map.of(), List.of()).getFirst();
        assertThat(external.recreateTarget()).isNull();
        assertThat(external.reason()).contains("public.external_reader").doesNotContain("VIEW:");
    }

    @Test
    void verifiesExistingOwnedTableAndReplacesOwnedViewWhenImplementationChecksumChanged() {
        var records = mock(com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.class);
        var properties = new com.yuzhi.dts.platform.config.ModelMaterializationProperties();
        properties.setExecutionTargetKey("pg-main");
        service.useBuildRecords(records, properties);
        when(records.latestIdentities(eq(TENANT), eq("dev"), eq("pg-main"), any())).thenReturn(Map.of(
            DWD, new com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.PhysicalIdentity(
                DATA_SOURCE, "db", "public", "dwd_patent", 42L, true, true, UUID.randomUUID(), null),
            DWS, new com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.PhysicalIdentity(
                DATA_SOURCE, "db", "public", "dws_patent_view", 43L, true, true, UUID.randomUUID(), null)
        ));

        ResolvedModel dwdModel = model(DWD, "dwd_patent", "dwd_patent", List.of("id"));
        when(dwdModel.implementation().implementationChecksum()).thenReturn("impl-r2");

        ResolvedModel viewModel = model(DWS, "dws_patent_view", "dws_patent_view", List.of("id"));
        when(viewModel.implementation().materialization()).thenReturn("view");
        when(viewModel.implementation().implementationChecksum()).thenReturn("impl-r2");

        var rawTable = table("dwd_patent", true, "id");
        var existingTable = new OdsTargetSchemaInspector.Observation(
            "db", "public", "dwd_patent", "f", Instant.EPOCH, rawTable.structure(), DATA_SOURCE, "f", 0L, 0L, "c".repeat(64));
        var existingView = table("dws_patent_view", true, "id");
        when(existingView.structure().kind()).thenReturn("v");
        when(existingView.structure().objectId()).thenReturn(43L);
        when(schemas.inspect(anyList())).thenReturn(Map.of("dwd_patent", existingTable, "dws_patent_view", existingView));

        var inspected = service.inspectTargets(TENANT, "dev", List.of(dwdModel, viewModel), Map.of(), List.of());
        assertThat(inspected).extracting(ModelStructureBuildService.TargetView::modelSpecId,
            ModelStructureBuildService.TargetView::action).containsExactly(
                org.assertj.core.groups.Tuple.tuple(DWD, TargetAction.VERIFY_EXISTING),
                org.assertj.core.groups.Tuple.tuple(DWS, TargetAction.CREATE)
            );
    }

    private static CandidateView candidate(DeliveryStatus status) {
        CandidateView candidate = mock(CandidateView.class);
        when(candidate.id()).thenReturn(UUID.fromString("00000000-0000-0000-0000-0000000000c1"));
        when(candidate.planId()).thenReturn(PLAN);
        when(candidate.version()).thenReturn(1);
        when(candidate.status()).thenReturn(status);
        when(candidate.origin()).thenReturn(CandidateOrigin.STRUCTURE_BUILD);
        return candidate;
    }
}
