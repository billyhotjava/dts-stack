package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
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
    void aMissingUpstreamIsIncludedInTheStructureBuildButOnlyTheRootWaitsForATrial() {
        var access = mock(ModelReleaseCandidateApplicationService.class);
        var repository = mock(ModelReleaseCandidateRepository.class);
        var commands = mock(ModelReleaseCandidateService.class);
        var starts = mock(ModelMaterializationStartService.class);
        var deps = mock(ModelImplementationDependencyService.class);
        var ods = mock(OdsPreparationService.class);
        var schemas = mock(OdsTargetSchemaInspector.class);
        var waits = mock(ModelBuildWaitRepository.class);
        var service = new ModelStructureBuildService(access, repository, commands, starts, deps, ods, schemas, waits);
        var root = node(GOOD, "dwd_review", "text", "table");
        var upstream = node(BAD, "dim_review", "text", "table");
        when(repository.findByIdempotencyKey(anyString(), anyString())).thenReturn(Optional.empty());
        when(deps.resolvePlan(TENANT, PLAN, List.of(GOOD))).thenReturn(new PlanResolution(List.of(GOOD), Map.of(GOOD, root, BAD, upstream), Map.of()));
        when(ods.preview(eq(TENANT), anyList())).thenReturn(List.of());
        var plan = mock(Preview.class);
        var upstreamEntry = mock(OrderedEntry.class);
        when(upstreamEntry.modelSpecId()).thenReturn(BAD);
        when(upstreamEntry.action()).thenReturn(Action.BUILD);
        when(plan.orderedEntries()).thenReturn(List.of(upstreamEntry));
        when(plan.blockers()).thenReturn(List.of());
        when(access.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenReturn(plan);
        when(schemas.inspect(anyList())).thenReturn(Map.of());
        var draft = candidate(UUID.randomUUID(), DeliveryStatus.DRAFT);
        var drafted = result(draft);
        when(commands.createStructureBuild(eq(TENANT), eq(ACTOR), any())).thenReturn(drafted);
        var started = mock(ModelMaterializationStartService.StartResult.class);
        var startedResult = result(candidate(draft.id(), DeliveryStatus.BUILDING));
        when(started.command()).thenReturn(startedResult);
        when(starts.startWithBuild(eq(TENANT), eq(ACTOR), any(), anyInt(), anyString(), anyString())).thenReturn(started);

        var result = service.start(TENANT, ACTOR, PLAN, "include-upstreams", new StructureBuildCommand("dev", List.of(GOOD), null));

        var command = ArgumentCaptor.forClass(CreateCandidateCommand.class);
        verify(commands).createStructureBuild(eq(TENANT), eq(ACTOR), command.capture());
        assertThat(command.getValue().entries()).extracting(ScopeEntryCommand::modelSpecId).containsExactlyInAnyOrder(GOOD, BAD);
        assertThat(result.waiting()).isEqualTo(1);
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

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void anInvalidModelDoesNotDropAnIndependentHealthyTrial(boolean rejectedByPreview) {
        var waits = mock(ModelBuildWaitRepository.class);
        var deps = mock(ModelImplementationDependencyService.class);
        var candidates = mock(ModelReleaseCandidateApplicationService.class);
        var repository = mock(ModelReleaseCandidateRepository.class);
        var builds = mock(ModelReleaseCandidateBuildService.class);
        var auth = mock(ModelingExecutionAuthorization.class);
        var transactionManager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenAnswer(call -> new org.springframework.transaction.support.SimpleTransactionStatus());
        var service = new ModelBuildWaitService(waits, deps, candidates, repository, builds, auth, transactionManager);
        var group = new ModelBuildWaitRepository.Group(TENANT, PLAN, "dev");
        var goodWait = wait(GOOD);
        var badWait = wait(BAD);
        when(waits.waiting(group)).thenReturn(List.of(goodWait, badWait));
        when(waits.lockWaiting(eq(group), any())).thenAnswer(call -> List.of(goodWait, badWait).stream()
            .filter(row -> row.id().equals(call.getArgument(1))).findFirst());
        when(waits.matchesBuild(any(), any())).thenReturn(true);
        when(waits.markStarted(anyList(), any())).thenReturn(1);
        when(repository.listActiveForPlan(TENANT, PLAN)).thenReturn(List.of());
        var goodNode = node(GOOD, "dim_good", "text", "table");
        var badNode = node(BAD, "dim_bad", "text", "table");
        when(deps.resolvePlan(eq(TENANT), eq(PLAN), anyList())).thenReturn(new PlanResolution(List.of(GOOD, BAD),
            Map.of(GOOD, goodNode, BAD, badNode), Map.of()));
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(PLAN), any())).thenAnswer(call -> {
            PreviewCommand command = call.getArgument(3);
            var preview = mock(Preview.class);
            when(preview.blockers()).thenReturn(rejectedByPreview && command.requestedModelSpecIds().contains(BAD)
                ? List.of(new Blocker("MODEL_SQL_READ_SET_VIOLATION", BAD, "invalid SQL on bad model", Map.of())) : List.of());
            return preview;
        });
        UUID candidateId = UUID.randomUUID();
        when(builds.build(eq(TENANT), eq(ACTOR), eq(PLAN), anyString(), any())).thenAnswer(call -> {
            ModelReleaseCandidateBuildService.BuildCommand command = call.getArgument(4);
            if (command.entries().stream().anyMatch(entry -> entry.modelSpecId().equals(BAD))) {
                throw new ModelReleaseCandidateException("MODEL_MATERIALIZATION_PLAN_BLOCKED", "invalid SQL on bad model",
                    ModelReleaseCandidateException.Kind.UNPROCESSABLE, Map.of("blockerCodes", List.of("MODEL_SQL_READ_SET_VIOLATION")));
            }
            return result(candidate(candidateId, DeliveryStatus.BUILDING));
        });

        var result = service.advance(group);

        assertThat(result.startedCandidates()).containsExactly(candidateId);
        verify(waits).markStarted(List.of(goodWait.id()), candidateId);
        verify(waits, never()).markDropped(argThat(ids -> ids.contains(goodWait.id())), anyString(), anyString());
    }

    private static TargetAction inspect(String expected, String actual, String materialization, String kind) {
        var schemas = mock(OdsTargetSchemaInspector.class);
        var service = new ModelStructureBuildService(null, null, null, null, null, null, schemas, null);
        var table = new OdsSchemaDiff.Table(true, kind, 1L,
            List.of(OdsSchemaDiff.Column.observed("value", actual, true, false, "NONE", null)), List.of());
        when(schemas.inspect(anyList())).thenReturn(Map.of("target_review",
            new OdsTargetSchemaInspector.Observation("db", "public", "target_review", "checksum", Instant.EPOCH, table)));
        return service.inspectTargets(List.of(node(GOOD, "target_review", expected, materialization)), Map.of()).getFirst().action();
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

    private static ModelBuildWaitRepository.Wait wait(UUID model) {
        return new ModelBuildWaitRepository.Wait(UUID.randomUUID(), TENANT, PLAN, "dev", model, 1, 1,
            "WITH_MISSING_UPSTREAMS", ACTOR, null, ModelBuildWaitRepository.Status.WAITING, null, null, null, null, 0, Instant.now(), Instant.now());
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
