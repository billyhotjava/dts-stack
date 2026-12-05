package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.*;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class ModelingBuildReviewRegressionTest {
    private static final String TENANT = "review";
    private static final String ACTOR = "maintainer";
    private static final UUID PLAN = UUID.randomUUID();
    private static final UUID GOOD = UUID.randomUUID();
    private static final UUID BAD = UUID.randomUUID();

    @Test
    void springCanCreateTheCheckServiceUsingItsProductionConstructor() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().registerSingleton("ModelReleaseCandidateApplicationService", mock(ModelReleaseCandidateApplicationService.class));
            context.getBeanFactory().registerSingleton("ModelImplementationDependencyService", mock(ModelImplementationDependencyService.class));
            context.getBeanFactory().registerSingleton("ModelLifecycleService", mock(ModelLifecycleService.class));
            context.getBeanFactory().registerSingleton("ModelStructureBuildService", mock(ModelStructureBuildService.class));
            context.register(ModelCheckService.class);
            context.refresh();
            assertThat(context.getBean(ModelCheckService.class)).isNotNull();
        }
    }

    @Test
    void includesMissingUpstreamsWithoutSchedulingDataRuns() {
        var access = mock(ModelReleaseCandidateApplicationService.class);
        var repository = mock(ModelReleaseCandidateRepository.class);
        var commands = mock(ModelReleaseCandidateService.class);
        var starts = mock(ModelMaterializationStartService.class);
        var deps = mock(ModelImplementationDependencyService.class);
        var ods = mock(OdsPreparationService.class);
        var schemas = mock(OdsTargetSchemaInspector.class);
        var service = new ModelStructureBuildService(access, repository, commands, starts, deps, ods, schemas, mock(ModelPhysicalWriterService.class));
        var root = node(GOOD, "dwd_review", "text", "table");
        var upstream = node(BAD, "dim_review", "text", "table");
        when(repository.findByIdempotencyKey(anyString(), anyString())).thenReturn(Optional.empty());
        when(deps.resolvePlan(TENANT, PLAN, List.of(GOOD))).thenReturn(new PlanResolution(List.of(GOOD), Map.of(GOOD, root, BAD, upstream), Map.of()));
        when(ods.preview(eq(TENANT), eq("dev"), anyList())).thenReturn(List.of());
        var plan = mock(Preview.class);
        var upstreamEntry = mock(OrderedEntry.class);
        when(upstreamEntry.modelSpecId()).thenReturn(BAD);
        when(upstreamEntry.action()).thenReturn(Action.BUILD);
        when(plan.orderedEntries()).thenReturn(List.of(upstreamEntry));
        when(plan.blockers()).thenReturn(List.of());
        when(access.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(plan);
        when(schemas.inspect(anyList())).thenReturn(Map.of(
            "dwd_review", new OdsTargetSchemaInspector.Observation("db", "public", "dwd_review", "root-empty", Instant.EPOCH,
                new OdsSchemaDiff.Table(false, null, null, List.of(), List.of())),
            "dim_review", new OdsTargetSchemaInspector.Observation("db", "public", "dim_review", "upstream-empty", Instant.EPOCH,
                new OdsSchemaDiff.Table(false, null, null, List.of(), List.of()))));
        var draft = candidate(UUID.randomUUID(), DeliveryStatus.DRAFT);
        var drafted = result(draft);
        when(commands.createStructureBuild(eq(TENANT), eq(ACTOR), any())).thenReturn(drafted);
        var started = mock(ModelMaterializationStartService.StartResult.class);
        var startedResult = result(candidate(draft.id(), DeliveryStatus.BUILDING));
        when(started.command()).thenReturn(startedResult);
        when(starts.startWithBuild(eq(TENANT), eq(ACTOR), any(), anyInt(), anyString(), anyString())).thenReturn(started);

        var pins = List.of(new ModelStructureBuildService.ExpectedVersion(GOOD,1,1),new ModelStructureBuildService.ExpectedVersion(BAD,1,1));
        when(repository.structureVersions(eq(TENANT),eq(PLAN),anyList(),anyBoolean())).thenReturn(Map.of(GOOD,pins.get(0),BAD,pins.get(1)));
        var result = service.start(TENANT, ACTOR, PLAN, "include-upstreams", new StructureBuildCommand("dev", List.of(GOOD), null, ModelMaterializationPlanContract.Strategy.WITH_MISSING_UPSTREAMS,null,List.of(),List.of(),pins,List.of()));

        var command = ArgumentCaptor.forClass(CreateCandidateCommand.class);
        verify(commands).createStructureBuild(eq(TENANT), eq(ACTOR), command.capture());
        assertThat(command.getValue().entries()).extracting(ScopeEntryCommand::modelSpecId).containsExactlyInAnyOrder(GOOD, BAD);
        assertThat(result.waiting()).isZero();
    }

    @Test
    void equalColumnNamesWithDifferentTypesNeedARebuild() {
        assertThat(inspect("text", "integer", "table", "TABLE")).isEqualTo(TargetAction.REBUILD);
    }

    @Test
    void equivalentPostgresTypeNamesPreserveTheExistingTable() {
        assertThat(inspect("int", "integer", "table", "TABLE")).isEqualTo(TargetAction.KEEP);
    }

    @Test
    void changingTheMaterializationFromTableToViewNeedsARebuild() {
        assertThat(inspect("text", "text", "view", "TABLE")).isEqualTo(TargetAction.REBUILD);
    }

    private static TargetAction inspect(String expected, String actual, String materialization, String kind) {
        var schemas = mock(OdsTargetSchemaInspector.class);
        var service = new ModelStructureBuildService(null, null, null, null, null, null, schemas, mock(ModelPhysicalWriterService.class));
        UUID source=UUID.randomUUID();
        var table = new OdsSchemaDiff.Table(true, kind, 1L,
            List.of(OdsSchemaDiff.Column.observed("value", actual, true, false, "NONE", null)), List.of());
        when(schemas.inspect(anyList())).thenReturn(Map.of("target_review",
            new OdsTargetSchemaInspector.Observation("db", "public", "target_review", "checksum", Instant.EPOCH, table,source)));
        var records = mock(com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.class);
        var properties = new com.yuzhi.dts.platform.config.ModelMaterializationProperties();
        properties.setExecutionTargetKey("pg-review");
        service.useBuildRecords(records, properties);
        when(records.latestIdentities(eq(TENANT), eq("dev"), eq("pg-review"), any())).thenReturn(Map.of(GOOD,
            new com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.PhysicalIdentity(source,"db","public","target_review",1L,true,true,GOOD,null)));
        var entry = mock(ModelMaterializationPlanContract.OrderedEntry.class);
        when(entry.modelSpecId()).thenReturn(GOOD);
        when(entry.relationEvidenceId()).thenReturn(GOOD);
        return service.inspectTargets(TENANT, "dev", List.of(node(GOOD, "target_review", expected, materialization)), Map.of(), List.of(entry)).getFirst().action();
    }

    private static ResolvedModel node(UUID id, String name, String type, String materialization) {
        var model = mock(ModelSpecView.class);
        when(model.id()).thenReturn(id); when(model.name()).thenReturn(name); when(model.planId()).thenReturn(PLAN);
        when(model.revision()).thenReturn(1);
        var field = mock(ModelField.class); when(field.name()).thenReturn("value"); when(field.dataType()).thenReturn(type);
        when(model.fields()).thenReturn(List.of(field));
        var implementation = mock(ImplementationView.class);
        when(implementation.modelSpecId()).thenReturn(id); when(implementation.implementationRevision()).thenReturn(1);
        when(implementation.dbtUniqueId()).thenReturn("model.review." + name);
        when(implementation.settings()).thenReturn(Map.of()); when(implementation.inputs()).thenReturn(List.of());
        when(implementation.materialization()).thenReturn(materialization);
        return new ResolvedModel(model, implementation, null);
    }

    private static CandidateView candidate(UUID id, DeliveryStatus status) {
        var candidate = mock(CandidateView.class);
        when(candidate.id()).thenReturn(id); when(candidate.version()).thenReturn(1); when(candidate.status()).thenReturn(status);
        return candidate;
    }

    private static CommandResult result(CandidateView candidate) {
        return new CommandResult(candidate, false, List.of(), List.of());
    }
}
