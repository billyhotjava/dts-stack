package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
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
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildCommand;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.TargetAction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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

    private final ModelReleaseCandidateApplicationService access = mock(ModelReleaseCandidateApplicationService.class);
    private final ModelReleaseCandidateRepository repository = mock(ModelReleaseCandidateRepository.class);
    private final ModelReleaseCandidateService commands = mock(ModelReleaseCandidateService.class);
    private final ModelMaterializationStartService starts = mock(ModelMaterializationStartService.class);
    private final ModelImplementationDependencyService dependencies = mock(ModelImplementationDependencyService.class);
    private final OdsPreparationService ods = mock(OdsPreparationService.class);
    private final OdsTargetSchemaInspector schemas = mock(OdsTargetSchemaInspector.class);
    private final com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository waits =
        mock(com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.class);
    private ModelStructureBuildService service;

    @BeforeEach
    void setUp() {
        service = new ModelStructureBuildService(access, repository, commands, starts, dependencies, ods, schemas, waits);
        when(repository.findByIdempotencyKey(eq(TENANT), anyString())).thenReturn(Optional.empty());
    }

    @Test
    void keepsTablesThatAlreadyHaveTheModelColumnsAndStartsNothing() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id", "name")));
        when(ods.preview(eq(TENANT), anyList())).thenReturn(List.of());
        recorded(Map.of(DWD, "dwd_patent"));
        var existing = table("dwd_patent", true, "ID", "name");
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent", existing));

        var result = service.start(TENANT, ACTOR, PLAN, "intent-1", new StructureBuildCommand("dev", List.of(DWD), null));

        assertThat(result.build()).isNull();
        assertThat(result.targets()).singleElement().extracting(ModelStructureBuildService.TargetView::action)
            .isEqualTo(TargetAction.KEEP);
        verify(access).requireMaintainer(TENANT, ACTOR, PLAN);
        verifyNoInteractions(commands, starts);
        assertThat(result.waiting()).isEqualTo(1);
        verify(waits).register(eq(TENANT), eq(PLAN), eq("dev"), eq("WITH_MISSING_UPSTREAMS"), eq(ACTOR), eq(null), anyList());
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
        when(ods.preview(eq(TENANT), anyList())).thenReturn(List.of(odsPreparation));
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
            new StructureBuildCommand("dev", List.of(DIM, DWS, DWD, ODS), null));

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
        // Every selected model, kept tables included, waits for its trial build after this structure build.
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.NewWait>> registered =
            ArgumentCaptor.forClass(List.class);
        verify(waits).register(eq(TENANT), eq(PLAN), eq("dev"), eq("WITH_MISSING_UPSTREAMS"), eq(ACTOR), eq(draftId),
            registered.capture());
        assertThat(registered.getValue()).extracting(com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.NewWait::modelSpecId)
            .containsExactlyInAnyOrder(ODS, DWD, DWS, DIM);
        assertThat(result.waiting()).isEqualTo(4);
    }

    @Test
    void onlyTheNamedModelsWaitForATrialBuild() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id", "name")));
        when(ods.preview(eq(TENANT), anyList())).thenReturn(List.of());
        recorded(Map.of(DWD, "dwd_patent"));
        var existing = table("dwd_patent", true, "ID", "name");
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent", existing));

        var result = service.start(TENANT, ACTOR, PLAN, "intent-5",
            new StructureBuildCommand("dev", List.of(DWD), null, null, List.of(DWS)));

        assertThat(result.waiting()).isZero();
        verifyNoInteractions(waits);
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
        when(records.builtRelations(eq(TENANT), eq("dev"), eq("pg-main"), any()))
            .thenReturn(Map.of(DIM, "dim_type", DWS, "dim_level_old"));

        var targets = service.inspectTargets(TENANT, "dev", List.of(recorded, leftOver, renamed), Map.of());

        assertThat(targets).extracting(ModelStructureBuildService.TargetView::modelName,
                ModelStructureBuildService.TargetView::action, ModelStructureBuildService.TargetView::reason)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("dim_level", TargetAction.REBUILD, "NOT_RECORDED"),
                org.assertj.core.groups.Tuple.tuple("dim_status", TargetAction.REBUILD, "NOT_RECORDED"),
                org.assertj.core.groups.Tuple.tuple("dim_type", TargetAction.KEEP, null));
    }

    @Test
    void aTimezoneColumnMatchesTheBuiltTableOnceTheImportKeepsTheZone() {
        // dbt builds `now() AS etl_time` as timestamp with time zone. The importer used to record such columns as
        // timestamp, so every such table was reported as changed; re-importing with the fixed importer matches again.
        var records = mock(com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.class);
        var properties = new com.yuzhi.dts.platform.config.ModelMaterializationProperties();
        properties.setExecutionTargetKey("pg-main");
        service.useBuildRecords(records, properties);
        when(records.builtRelations(eq(TENANT), eq("dev"), eq("pg-main"), any()))
            .thenReturn(Map.of(DWD, "dwd_budget", DWS, "dws_budget"));
        Map<String, String> built = Map.of("budget_id", "bigint", "etl_time", "timestamp with time zone");
        var tables = Map.of("dwd_budget", typedTable("dwd_budget", built), "dws_budget", typedTable("dws_budget", built));
        when(schemas.inspect(List.of("dwd_budget", "dws_budget"))).thenReturn(tables);
        String reimported = importedType("timestamp with time zone");
        var current = typedModel(DWD, "dwd_budget", Map.of("budget_id", "bigint", "etl_time", reimported));
        var importedBeforeTheFix = typedModel(DWS, "dws_budget", Map.of("budget_id", "bigint", "etl_time", "timestamp"));

        var targets = service.inspectTargets(TENANT, "dev", List.of(current, importedBeforeTheFix), Map.of());

        assertThat(reimported).isEqualTo("timestamptz");
        assertThat(targets).extracting(ModelStructureBuildService.TargetView::modelName,
                ModelStructureBuildService.TargetView::action, ModelStructureBuildService.TargetView::reason)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("dwd_budget", TargetAction.KEEP, null),
                org.assertj.core.groups.Tuple.tuple("dws_budget", TargetAction.REBUILD, "COLUMNS_CHANGED"));
    }

    @Test
    void refusesToRebuildAnExistingTableWhoseColumnsChanged() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id", "name")));
        recorded(Map.of(DWD, "dwd_patent"));
        var existing = table("dwd_patent", true, "id");
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent", existing));

        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "changed-table",
            new StructureBuildCommand("dev", List.of(DWD), null)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_STRUCTURE_REBUILD_REQUIRES_REVIEW");
                assertThat(failure.getMessage()).contains("dwd_patent", "保留", "数据", "结构");
            });
        verifyNoInteractions(commands, starts, waits);
        verify(ods, never()).approve(anyString(), any(), anyList(), anyString());
    }

    @Test
    void refusesToOverwriteAnExistingTableWithoutABuildRecord() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id")));
        recorded(Map.of());
        var existing = table("dwd_patent", true, "id");
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent", existing));

        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "unrecorded-table",
            new StructureBuildCommand("dev", List.of(DWD), null)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_STRUCTURE_REBUILD_REQUIRES_REVIEW");
                assertThat(failure.getMessage()).contains("dwd_patent", "保留", "数据", "归属");
            });
        verifyNoInteractions(commands, starts, waits);
    }

    @Test
    void missingBuildRecordDependenciesCannotMakeAnExistingTableKeepable() {
        resolve(model(DWD, "dwd_patent", "dwd_patent", List.of("id")));
        var existing = table("dwd_patent", true, "id");
        when(schemas.inspect(List.of("dwd_patent"))).thenReturn(Map.of("dwd_patent", existing));

        var targets = service.inspectTargets(TENANT, "dev",
            List.of(model(DWD, "dwd_patent", "dwd_patent", List.of("id"))), Map.of());

        assertThat(targets).singleElement().satisfies(target -> {
            assertThat(target.action()).isEqualTo(TargetAction.REBUILD);
            assertThat(target.reason()).isEqualTo(ModelStructureBuildService.TargetView.NOT_RECORDED);
        });
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "missing-record-dependencies",
            new StructureBuildCommand("dev", List.of(DWD), null)))
            .isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(commands, starts, waits);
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
            new StructureBuildCommand("dev", List.of(DWD), null)))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class, failure -> {
                assertThat(failure.code()).isEqualTo("MODEL_STRUCTURE_REBUILD_REQUIRES_REVIEW");
                assertThat(failure.getMessage()).contains("dim_type", "保留", "数据");
            });
        verifyNoInteractions(commands, starts, waits);
    }

    @Test
    void replaysTheSameIntentWithoutResolvingAgain() {
        CandidateView existing = candidate(DeliveryStatus.BUILDING);
        when(repository.findByIdempotencyKey(TENANT, ModelStructureBuildService.key("intent-3", "create")))
            .thenReturn(Optional.of(existing));

        var result = service.start(TENANT, ACTOR, PLAN, "intent-3", new StructureBuildCommand("dev", List.of(DWD), null));

        assertThat(result.replayed()).isTrue();
        assertThat(result.build()).isSameAs(existing);
        verifyNoInteractions(dependencies, commands, starts, waits);
    }

    @Test
    void stopsWhenAnOdsTargetNeedsAttentionFirst() {
        resolve(model(ODS, "ods_patent", "ods_patent", List.of("id")));
        OdsPreparationService.Preparation blocked = mock(OdsPreparationService.Preparation.class);
        when(blocked.modelSpecId()).thenReturn(ODS);
        when(blocked.tableName()).thenReturn("ods_patent");
        when(blocked.blockers()).thenReturn(List.of("ODS_TARGET_NOT_MANAGED"));
        when(ods.preview(eq(TENANT), anyList())).thenReturn(List.of(blocked));

        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "intent-4", new StructureBuildCommand("dev", List.of(ODS), null)))
            .isInstanceOf(ModelReleaseCandidateException.class)
            .extracting(failure -> ((ModelReleaseCandidateException) failure).code())
            .isEqualTo("ODS_PREPARATION_BLOCKED");
        verify(commands, never()).createStructureBuild(anyString(), anyString(), any());
    }

    @Test
    void rejectsRequestsWithoutModelsOrKey() {
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, "intent", new StructureBuildCommand("dev", List.of(), null)))
            .isInstanceOf(ModelReleaseCandidateException.class);
        assertThatThrownBy(() -> service.start(TENANT, ACTOR, PLAN, " ", new StructureBuildCommand("dev", List.of(DWD), null)))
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

    private void recorded(Map<UUID, String> targets) {
        var records = mock(com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.class);
        var properties = new com.yuzhi.dts.platform.config.ModelMaterializationProperties();
        properties.setExecutionTargetKey("pg-main");
        service.useBuildRecords(records, properties);
        when(records.builtRelations(eq(TENANT), eq("dev"), eq("pg-main"), any())).thenReturn(targets);
    }

    private void resolve(ResolvedModel... models) {
        Map<UUID, ResolvedModel> byId = new java.util.LinkedHashMap<>();
        for (ResolvedModel model : models) byId.put(model.model().id(), model);
        PlanResolution resolution = mock(PlanResolution.class);
        when(resolution.models()).thenReturn(byId);
        when(dependencies.resolvePlan(eq(TENANT), eq(PLAN), anyList())).thenReturn(resolution);
        var preview = mock(ModelMaterializationPlanContract.Preview.class);
        var entries = java.util.Arrays.stream(models).map(node -> {
            var entry = mock(ModelMaterializationPlanContract.OrderedEntry.class);
            UUID modelId = node.model().id();
            when(entry.modelSpecId()).thenReturn(modelId);
            when(entry.action()).thenReturn(ModelMaterializationPlanContract.Action.BUILD);
            return entry;
        }).toList();
        when(preview.orderedEntries()).thenReturn(entries);
        when(preview.blockers()).thenReturn(List.of());
        when(access.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(preview);
    }

    private static ResolvedModel model(UUID id, String name, String table, List<String> fields) {
        ModelSpecView spec = mock(ModelSpecView.class);
        when(spec.id()).thenReturn(id);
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

    /** The model field type the package importer records for a catalog column type. */
    private static String importedType(String catalogType) {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var projector = new ModelPackageCanonicalProjector(json, new ModelSpecSnapshotCodec(json), new ModelImplementationChecksumCodec(json));
        var base = com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures.validPackage().models().getFirst();
        var model = new com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel(
            base.dbtUniqueId(), base.name(), base.description(), base.resourcePath(), base.sql(),
            base.materialization(), base.config(), base.tags(),
            List.of(new com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column(
                "etl_time", "加工时间", catalogType, null, List.of())),
            base.tests(), base.dependencies(), base.semantics(), base.conversion());
        var projection = projector.project(new ModelPackageCanonicalProjector.ProjectRequest(
            UUID.fromString("10000000-0000-0000-0000-000000000071"), UUID.fromString("20000000-0000-0000-0000-000000000071"),
            "finance", model, true,
            List.of(new ModelPackageCanonicalProjector.SourceTarget(UUID.fromString("30000000-0000-0000-0000-000000000071"),
                "TABLE", "source.finance.budget", "ODS", "source-v1")), List.of(), null));
        return projection.modelSpecCommand().fields().getFirst().dataType();
    }

    private static ResolvedModel typedModel(UUID id, String table, Map<String, String> fields) {
        ModelSpecView spec = mock(ModelSpecView.class);
        when(spec.id()).thenReturn(id);
        when(spec.name()).thenReturn(table);
        when(spec.planId()).thenReturn(PLAN);
        List<ModelField> modelFields = fields.entrySet().stream().map(field -> {
            ModelField modelField = mock(ModelField.class);
            when(modelField.name()).thenReturn(field.getKey());
            when(modelField.dataType()).thenReturn(field.getValue());
            return modelField;
        }).toList();
        when(spec.fields()).thenReturn(modelFields);
        return new ResolvedModel(spec, implementation(id, "model.p." + table, Map.of(), List.of()), null);
    }

    private static OdsTargetSchemaInspector.Observation typedTable(String name, Map<String, String> columns) {
        List<OdsSchemaDiff.Column> observed = columns.entrySet().stream().map(column -> {
            OdsSchemaDiff.Column value = mock(OdsSchemaDiff.Column.class);
            when(value.name()).thenReturn(column.getKey());
            when(value.dataType()).thenReturn(column.getValue());
            return value;
        }).toList();
        OdsSchemaDiff.Table structure = mock(OdsSchemaDiff.Table.class);
        when(structure.exists()).thenReturn(true);
        when(structure.kind()).thenReturn("TABLE");
        when(structure.columns()).thenReturn(observed);
        return new OdsTargetSchemaInspector.Observation("db", "public", name, "f", Instant.EPOCH, structure);
    }

    private static ImplementationView implementation(UUID id, String dbtUniqueId, Map<String, Object> settings,
        List<ModelLifecycleContract.ImplementationInput> inputs) {
        ImplementationView implementation = mock(ImplementationView.class);
        when(implementation.modelSpecId()).thenReturn(id);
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
        when(structure.columns()).thenReturn(observed);
        return new OdsTargetSchemaInspector.Observation("db", "public", name, "f", Instant.EPOCH, structure);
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
