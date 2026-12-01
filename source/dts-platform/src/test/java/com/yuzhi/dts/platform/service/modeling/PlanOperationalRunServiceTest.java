package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.OpenedRun;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.OperationalScope;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class PlanOperationalRunServiceTest {

    private static final Instant NOW =
        Instant.parse("2026-07-28T09:00:00Z");
    private static final UUID PLAN_ID =
        UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID BINDING_ID =
        UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final UUID GROUP_ID =
        UUID.fromString("30000000-0000-0000-0000-000000000003");
    private static final String DEPLOYMENT_CHECKSUM =
        "d".repeat(64);

    @Test
    void persistsRunBeforeTriggeringAirflow() {
        Fixture fixture = fixture();
        OpenedRun opened = opened("PENDING", false);
        when(
            fixture.runs.open(
                eq("tenant-a"),
                eq(PLAN_ID),
                eq(BINDING_ID),
                any(),
                eq("MANUAL"),
                eq(null),
                eq("prod"),
                eq(null),
                eq(NOW)
            )
        ).thenReturn(opened);
        when(fixture.runs.loadScope(GROUP_ID)).thenReturn(scope());
        when(fixture.runs.findPrepared(GROUP_ID)).thenReturn(Optional.empty());
        when(fixture.scoped.prepareCandidate(List.of(), ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH, "e".repeat(64))).thenReturn(
            new DbtScopedProjectService.ScopedCandidateProject(
                "/server-owned/project",
                "dim_finance",
                "b".repeat(64),
                List.of()
            )
        );
        when(fixture.tokens.issue(GROUP_ID, NOW)).thenReturn(
            new ModelRuntimeSpecTokenCodec.IssuedToken(
                "runtime-token",
                "sha256:" + "c".repeat(64),
                NOW.plusSeconds(900)
            )
        );
        when(
            fixture.runs.attachPreparedRuntime(
                GROUP_ID,
                "b".repeat(64),
                "sha256:" + "c".repeat(64),
                NOW.plusSeconds(900),
                false,
                NOW
            )
        ).thenReturn(true);
        when(fixture.airflow.getDagRun("dts_plan_binding", "run-1"))
            .thenReturn(Optional.empty());
        when(fixture.airflow.triggerDag(eq("dts_plan_binding"), any()))
            .thenReturn(Optional.of(Map.of("dag_run_id", "run-1")));

        var result = fixture.service.openPlanned(
            "tenant-a",
            "operator-a",
            PLAN_ID,
            BINDING_ID,
            "request-1", fixture.plan.id(), fixture.plan.checksum()
        );

        assertThat(result.status()).isEqualTo("SUBMITTED");
        InOrder order = inOrder(fixture.runs, fixture.airflow);
        order.verify(fixture.airflow)
            .getDagRun("dts_plan_binding", "run-1");
        order.verify(fixture.airflow)
            .triggerDag(
                eq("dts_plan_binding"),
                argThat(request ->
                    "run-1".equals(request.get("dag_run_id")) &&
                    Map.of(
                        "pipelineRunGroupId", GROUP_ID.toString(),
                        "bindingId", BINDING_ID.toString(),
                        "bindingVersion", 4,
                        "runPurpose", "OPERATIONAL_RUN",
                        "triggerType", "MANUAL",
                        "runtimeSpecToken", "runtime-token",
                        "bundleChecksum", "b".repeat(64)
                    ).equals(request.get("conf"))
                )
            );
        order.verify(fixture.runs).markSubmitted(GROUP_ID, NOW);
    }

    @Test
    void terminalIdempotencyReplayDoesNotPrepareOrTriggerAgain() {
        Fixture fixture = fixture();
        when(fixture.admission.consume("tenant-a",fixture.plan,"prod",NOW)).thenReturn(opened("COMPLETED",true));

        var result = fixture.service.openPlanned(
            "tenant-a",
            "operator-a",
            PLAN_ID,
            BINDING_ID,
            "request-1", fixture.plan.id(), fixture.plan.checksum()
        );

        assertThat(result.status()).isEqualTo("COMPLETED");
        assertThat(result.replayed()).isTrue();
        verify(fixture.runs, never()).loadScope(any());
        verify(fixture.scoped, never()).prepareCandidate(any(), any(), any());
        verify(fixture.airflow, never()).getDagRun(any(), any());
        verify(fixture.airflow, never()).triggerDag(any(), any());
    }

    @Test
    void deletedBindingIsRejectedBeforeLoadingTheTargetOrPreparingAnyWork() {
        Fixture fixture=fixture();
        var config=(DbtConfigService) org.springframework.test.util.ReflectionTestUtils.getField(fixture.service,"dbtConfig");
        org.mockito.Mockito.reset(config);
        when(fixture.runs.tenantForBinding(BINDING_ID)).thenThrow(new PlanExecutionException(
            "MODEL_PLAN_BINDING_NOT_FOUND","Plan task was deleted",PlanExecutionException.Kind.NOT_FOUND));
        org.assertj.core.api.Assertions.assertThatThrownBy(()->fixture.service.openScheduled(
            BINDING_ID,"scheduled__deleted",NOW,DEPLOYMENT_CHECKSUM))
            .isInstanceOfSatisfying(PlanExecutionException.class,failure->{
                assertThat(failure.code()).isEqualTo("MODEL_PLAN_BINDING_NOT_FOUND");
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.NOT_FOUND);
            });
        org.mockito.Mockito.verifyNoInteractions(config,fixture.scoped,fixture.tokens,fixture.airflow);
    }

    @Test
    void scheduledOpenPreparesDurableRunWithoutTriggeringAirflow() {
        Fixture fixture = fixture();
        Instant logicalDate =
            Instant.parse("2026-07-28T08:00:00Z");
        when(fixture.runs.tenantForBinding(BINDING_ID))
            .thenReturn("tenant-a");
        when(
            fixture.runs.open(
                "tenant-a",
                null,
                BINDING_ID,
                "scheduled__2026-07-28T08:00:00+00:00",
                "CRON",
                logicalDate,
                "prod",
                DEPLOYMENT_CHECKSUM,
                NOW
            )
        ).thenReturn(opened("PENDING", false));
        when(fixture.runs.loadScope(GROUP_ID)).thenReturn(scope());
        when(fixture.runs.findPrepared(GROUP_ID)).thenReturn(Optional.empty());
        when(fixture.scoped.prepareCandidate(List.of(), ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH, "e".repeat(64))).thenReturn(
            new DbtScopedProjectService.ScopedCandidateProject(
                "/server-owned/project",
                "dim_finance",
                "b".repeat(64),
                List.of()
            )
        );
        when(fixture.tokens.issue(GROUP_ID, NOW)).thenReturn(
            new ModelRuntimeSpecTokenCodec.IssuedToken(
                "runtime-token",
                "sha256:" + "c".repeat(64),
                NOW.plusSeconds(900)
            )
        );
        when(
            fixture.runs.attachPreparedRuntime(
                GROUP_ID,
                "b".repeat(64),
                "sha256:" + "c".repeat(64),
                NOW.plusSeconds(900),
                true,
                NOW
            )
        ).thenReturn(true);

        var result = fixture.service.openScheduled(
            BINDING_ID,
            "scheduled__2026-07-28T08:00:00+00:00",
            logicalDate,
            DEPLOYMENT_CHECKSUM
        );

        assertThat(result.triggerType()).isEqualTo("CRON");
        assertThat(result.runtimeSpecToken()).isEqualTo("runtime-token");
        verify(fixture.airflow, never()).triggerDag(any(), any());
    }

    @Test
    void recoveryReconcilesExactExistingDagRunBeforeAnyRetrigger() {
        Fixture fixture = fixture();
        OpenedRun unknown = opened("UNKNOWN", true);
        when(fixture.runs.claimRecoverableManual(NOW))
            .thenReturn(Optional.of(unknown), Optional.empty());
        when(fixture.airflow.getDagRun("dts_plan_binding", "run-1"))
            .thenReturn(Optional.of(Map.of("dag_run_id", "run-1")));

        assertThat(fixture.service.reconcilePendingManualRuns())
            .isEqualTo(1);

        verify(fixture.runs).markSubmitted(GROUP_ID, NOW);
        verify(fixture.airflow, never()).triggerDag(any(), any());
        verify(fixture.scoped, never()).prepareCandidate(any(), any(), any());
    }

    @Test
    void rejectsRecoveredGroupThatDoesNotMatchTheApprovedSubsetBeforePreparingSql() {
        Fixture fixture = fixture();
        UUID missingModel = UUID.randomUUID();
        var approved = mock(ModelRunPlanContract.View.class);
        when(approved.request()).thenReturn(fixture.plan.request().freezeModelSelection(List.of(missingModel)));
        when(approved.estimates()).thenReturn(List.of(new ModelRunPlanContract.Estimate("MODEL", missingModel, java.math.BigDecimal.ONE, 1)));
        var documents = mock(com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.class);
        when(documents.findByGroup(GROUP_ID)).thenReturn(Optional.of(approved));
        org.springframework.test.util.ReflectionTestUtils.setField(fixture.service, "planDocuments", documents);
        when(fixture.runs.claimRecoverableManual(NOW)).thenReturn(Optional.of(opened("PENDING", true)), Optional.empty());
        when(fixture.runs.loadScope(GROUP_ID)).thenReturn(scope());

        assertThat(fixture.service.reconcilePendingManualRuns()).isEqualTo(1);

        verify(fixture.runs).finalizeFailed(GROUP_ID, "MODEL_OPERATIONAL_RUN_SCOPE_CHANGED", NOW);
        org.mockito.Mockito.verifyNoInteractions(fixture.scoped, fixture.airflow);
    }

    @Test
    void recoveryPreservesScopedProjectFailureCode() {
        Fixture fixture = fixture();
        when(fixture.runs.claimRecoverableManual(NOW)).thenReturn(Optional.of(opened("UNKNOWN", true)), Optional.empty());
        when(fixture.airflow.getDagRun("dts_plan_binding", "run-1")).thenReturn(Optional.empty());
        when(fixture.runs.loadScope(GROUP_ID)).thenReturn(scope());
        when(fixture.runs.findPrepared(GROUP_ID)).thenReturn(Optional.empty());
        when(fixture.scoped.prepareCandidate(List.of(), ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH, "e".repeat(64))).thenThrow(new DbtScopedProjectService.ScopedProjectException("MATERIALIZATION_ARTIFACT_INVALID", "invalid"));

        assertThat(fixture.service.reconcilePendingManualRuns()).isEqualTo(1);

        verify(fixture.runs).markUnknown(GROUP_ID, "MATERIALIZATION_ARTIFACT_INVALID", NOW);
        verify(fixture.airflow, never()).triggerDag(any(), any());
    }

    @Test
    void recoveryPreservesSubmissionUnknownInsteadOfMaskingIt() {
        Fixture fixture = fixture();
        when(fixture.runs.claimRecoverableManual(NOW)).thenReturn(Optional.of(opened("UNKNOWN", true)), Optional.empty());
        when(fixture.airflow.getDagRun("dts_plan_binding", "run-1")).thenReturn(Optional.empty(), Optional.empty(), Optional.empty());
        when(fixture.runs.loadScope(GROUP_ID)).thenReturn(scope());
        when(fixture.runs.findPrepared(GROUP_ID)).thenReturn(Optional.of(new PlanOperationalRunRepository.PreparedDispatch(GROUP_ID, "b".repeat(64), "sha256:" + "c".repeat(64), NOW.plusSeconds(900), "UNKNOWN")));
        when(fixture.tokens.restore(GROUP_ID, NOW.plusSeconds(900))).thenReturn(new ModelRuntimeSpecTokenCodec.IssuedToken("runtime-token", "sha256:" + "c".repeat(64), NOW.plusSeconds(900)));
        when(fixture.airflow.triggerDag(eq("dts_plan_binding"), any())).thenThrow(new IllegalStateException("airflow unavailable"));

        assertThat(fixture.service.reconcilePendingManualRuns()).isEqualTo(1);

        verify(fixture.runs).markUnknown(GROUP_ID, "MODEL_OPERATIONAL_AIRFLOW_SUBMISSION_UNKNOWN", NOW);
    }

    @Test
    void recoveryAddsVersionBoundSourcesBeforePreparingTheOperationalProject() {
        Fixture fixture = fixture();
        var entry = new DbtScopedProjectService.CandidateArtifactEntry(
            UUID.randomUUID(), 2, "a".repeat(64), 1, "b".repeat(64), "model.dts.sales", List.of(
                new DbtScopedProjectService.CandidateArtifact("models/sales.sql", "a".repeat(64), "select 1 as id", "MODEL", "table"),
                new DbtScopedProjectService.CandidateArtifact("models/sales.yml", "b".repeat(64),
                    "version: 2\nmodels:\n  - name: sales\n    columns:\n      - name: id\n        data_type: integer\n", "SCHEMA", null))
        );
        when(fixture.runs.claimRecoverableManual(NOW)).thenReturn(Optional.of(opened("UNKNOWN", true)), Optional.empty());
        when(fixture.airflow.getDagRun("dts_plan_binding", "run-1")).thenReturn(Optional.empty());
        when(fixture.runs.loadScope(GROUP_ID)).thenReturn(new OperationalScope(
            GROUP_ID, "tenant-a", BINDING_ID, 4, "postgres-primary", "prod", "dts_plan_binding", "run-1",
            "a".repeat(64), DEPLOYMENT_CHECKSUM, null, List.of(entry)
        ));
        when(fixture.runs.findPrepared(GROUP_ID)).thenReturn(Optional.empty());
        UUID sourceId = UUID.randomUUID();
        when(fixture.sources.pinnedOperationalInputs(eq(GROUP_ID), eq(List.of()), eq(List.of()), any(), eq(Map.of()))).thenReturn(new ModelMaterializationSourceAvailabilityGuard.OperationalInputs(List.of(
            new ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition(sourceId, "pinned-v1", "public", "public", "sales")
        ), List.of()));
        when(fixture.scoped.prepareCandidate(any(), any(), any())).thenThrow(
            new DbtScopedProjectService.ScopedProjectException("MATERIALIZATION_BUNDLE_WRITE_FAILED", "fixture stop after capture")
        );

        fixture.service.reconcilePendingManualRuns();

        verify(fixture.scoped).prepareCandidate(argThat(entries -> entries.size() == 1
            && entries.getFirst().artifacts().size() == 3
            && entries.getFirst().artifacts().stream().anyMatch(file -> file.path().equals("models/_dts_pinned_sources.yml")
                && file.content().contains("schema: public") && file.content().contains("- name: sales"))
        ), eq(ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH), eq("e".repeat(64)));
        assertThat(entry.artifacts()).hasSize(2);
        verify(fixture.airflow, never()).triggerDag(any(), any());
    }

    @Test
    void sourceFenceFailureKeepsItsReasonAndDoesNotSubmitAirflow() {
        Fixture fixture = fixture();
        when(fixture.runs.claimRecoverableManual(NOW)).thenReturn(Optional.of(opened("UNKNOWN", true)), Optional.empty());
        when(fixture.airflow.getDagRun("dts_plan_binding", "run-1")).thenReturn(Optional.empty());
        when(fixture.runs.loadScope(GROUP_ID)).thenReturn(scope());
        when(fixture.runs.findPrepared(GROUP_ID)).thenReturn(Optional.empty());
        when(fixture.sources.pinnedOperationalInputs(eq(GROUP_ID), eq(List.of()), eq(List.of()), any(), eq(Map.of()))).thenThrow(new ModelReleaseCandidateException(
            ModelMaterializationSourceAvailabilityGuard.SOURCE_UNAVAILABLE, "pinned source unavailable",
            ModelReleaseCandidateException.Kind.UNPROCESSABLE, Map.of()
        ));

        fixture.service.reconcilePendingManualRuns();

        verify(fixture.runs).markUnknown(GROUP_ID, ModelMaterializationSourceAvailabilityGuard.SOURCE_UNAVAILABLE, NOW);
        verify(fixture.scoped, never()).prepareCandidate(any(), any(), any());
        verify(fixture.airflow, never()).triggerDag(any(), any());
    }

    @Test
    void missingImmutableSourceEvidenceTerminatesInsteadOfRetryingForever() {
        Fixture fixture = fixture();
        when(fixture.runs.claimRecoverableManual(NOW)).thenReturn(Optional.of(opened("UNKNOWN", true)), Optional.empty());
        when(fixture.airflow.getDagRun("dts_plan_binding", "run-1")).thenReturn(Optional.empty());
        when(fixture.runs.loadScope(GROUP_ID)).thenReturn(scope());
        when(fixture.runs.findPrepared(GROUP_ID)).thenReturn(Optional.empty());
        when(fixture.sources.pinnedOperationalInputs(eq(GROUP_ID), eq(List.of()), eq(List.of()), any(), eq(Map.of()))).thenThrow(new PlanExecutionException(
            "MODEL_OPERATIONAL_SOURCE_SNAPSHOT_MISSING", "Missing published input snapshot", PlanExecutionException.Kind.CONFLICT
        ));

        fixture.service.reconcilePendingManualRuns();

        verify(fixture.runs).finalizeFailed(GROUP_ID, "MODEL_OPERATIONAL_SOURCE_SNAPSHOT_MISSING", NOW);
        verify(fixture.runs, never()).markUnknown(any(), any(), any());
        verify(fixture.airflow, never()).triggerDag(any(), any());
    }

    @Test
    void wholeRunRechecksItsSignedExternalUpstreamBeforeAssemblingTheProject() {
        Fixture fixture = fixture();
        var pin = new OperationalModelDependencies.Pin(UUID.randomUUID(), 1, "a".repeat(64), 1, "b".repeat(64), "model.dts.budget");
        var upstream = new ModelRunPlanContract.UpstreamInput(pin, UUID.randomUUID(), "c".repeat(64), "warehouse", "dwd", "budget", 10, NOW);
        var approved = mock(ModelRunPlanContract.View.class);
        when(approved.request()).thenReturn(fixture.plan.request());
        when(approved.upstreams()).thenReturn(List.of(upstream));
        when(approved.bundleChecksum()).thenReturn(fixture.plan.bundleChecksum());
        var documents = mock(com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.class);
        when(documents.findByGroup(GROUP_ID)).thenReturn(Optional.of(approved));
        org.springframework.test.util.ReflectionTestUtils.setField(fixture.service, "planDocuments", documents);
        when(fixture.runs.loadScope(GROUP_ID)).thenReturn(scope());
        when(fixture.sources.pinnedOperationalInputs(eq(GROUP_ID), eq(List.of(pin)), eq(List.of()), any(), eq(Map.of()))).thenThrow(new PlanExecutionException(
            "MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE", "上游数据回执已失效", PlanExecutionException.Kind.CONFLICT));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> fixture.service.openPlanned("tenant-a", "operator-a", PLAN_ID, BINDING_ID,
                "request-1", fixture.plan.id(), fixture.plan.checksum()))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> assertThat(failure.code()).isEqualTo("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE"));
        verify(fixture.sources).pinnedOperationalInputs(eq(GROUP_ID), eq(List.of(pin)), eq(List.of()), any(), eq(Map.of()));
        org.mockito.Mockito.verifyNoInteractions(fixture.scoped, fixture.airflow);
    }

    private static Fixture fixture() {
        PlanOperationalRunRepository runs =
            mock(PlanOperationalRunRepository.class);
        DbtScopedProjectService scoped =
            mock(DbtScopedProjectService.class);
        ModelMaterializationSourceAvailabilityGuard sources = mock(ModelMaterializationSourceAvailabilityGuard.class);
        when(sources.pinnedOperationalInputs(eq(GROUP_ID), eq(List.of()), eq(List.of()), any(), eq(Map.of()))).thenReturn(
            new ModelMaterializationSourceAvailabilityGuard.OperationalInputs(List.of(), List.of()));
        when(runs.deploymentBundleChecksum(GROUP_ID)).thenReturn("e".repeat(64));
        when(scoped.sourceDefinitions("e".repeat(64))).thenReturn(Set.of());
        ModelRuntimeSpecTokenCodec tokens =
            mock(ModelRuntimeSpecTokenCodec.class);
        AirflowClient airflow = mock(AirflowClient.class);
        ModelMaterializationProperties properties =
            new ModelMaterializationProperties();
        properties.setExecutionTargetKey("postgres-primary");
        DbtConfigService dbtConfig = mock(DbtConfigService.class);
        when(dbtConfig.loadRuntimeConfig()).thenReturn(
            new DbtConfigService.DbtWorkspaceConfig(
                true,
                "/project",
                "/profiles",
                "dts",
                "prod",
                UUID.randomUUID(),
                "warehouse",
                "finance",
                Map.of()
            )
        );
        ModelSpecPlanWriteAccessPort access =
            mock(ModelSpecPlanWriteAccessPort.class);
        when(access.canMaintain("tenant-a", PLAN_ID, "operator-a"))
            .thenReturn(true);
        ReleaseDutyResolver duties = mock(ReleaseDutyResolver.class);
        when(duties.currentDuties()).thenReturn(
            Set.of(DeliveryActorRole.RELEASE_OPERATOR)
        );
        var service = new PlanOperationalRunService(
                runs,
                scoped,
                sources,
                tokens,
                airflow,
                properties,
                dbtConfig,
                access,
                duties,
                Clock.fixed(NOW, ZoneOffset.UTC)
            );
        org.springframework.test.util.ReflectionTestUtils.setField(service, "executionAuthorization", mock(ModelingExecutionAuthorization.class));
        var plan=RunPlanTestDocuments.approved(NOW,PLAN_ID,BINDING_ID,GROUP_ID);
        var documents=mock(com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.class);
        when(documents.findByGroup(GROUP_ID)).thenReturn(Optional.of(plan));
        var planner=mock(ModelRunPlanService.class);
        when(planner.resolveInputViews(eq("tenant-a"), eq(PLAN_ID), any(), any())).thenAnswer(call ->
            new ModelRunPlanService.RunViewInputs(call.getArgument(2), List.of()));
        when(planner.get("tenant-a","operator-a",PLAN_ID,plan.id())).thenReturn(plan);
        when(planner.createScheduled(any())).thenReturn(plan);
        when(planner.aliases("tenant-a", PLAN_ID, plan))
            .thenReturn(new ModelRunPlanService.InputAliases(Map.of(), Map.of()));
        var admission=mock(ModelRunPlanAdmission.class);
        when(admission.consume("tenant-a",plan,"prod",NOW)).thenReturn(opened("PENDING",false));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"planDocuments",documents);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"runPlans",planner);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"planAdmission",admission);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"planJson",new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules());
        when(scoped.preparePlannedRun(any(),any())).thenAnswer(call->call.getArgument(0));
        return new Fixture(
            runs,
            scoped,
            sources,
            tokens,
            airflow,
            service, admission, plan
        );
    }

    private static OpenedRun opened(String status, boolean replayed) {
        return new OpenedRun(
            GROUP_ID,
            "tenant-a",
            PLAN_ID,
            BINDING_ID,
            4,
            "MANUAL",
            "dts_plan_binding",
            "run-1",
            "a".repeat(64),
            null,
            status,
            replayed
        );
    }

    private static OperationalScope scope() {
        return new OperationalScope(
            GROUP_ID,
            "tenant-a",
            BINDING_ID,
            4,
            "postgres-primary",
            "prod",
            "dts_plan_binding",
            "run-1",
            "a".repeat(64),
            DEPLOYMENT_CHECKSUM,
            null,
            List.of()
        );
    }

    private record Fixture(
        PlanOperationalRunRepository runs,
        DbtScopedProjectService scoped,
        ModelMaterializationSourceAvailabilityGuard sources,
        ModelRuntimeSpecTokenCodec tokens,
        AirflowClient airflow,
        PlanOperationalRunService service, ModelRunPlanAdmission admission, ModelRunPlanContract.View plan
    ) {}
}
