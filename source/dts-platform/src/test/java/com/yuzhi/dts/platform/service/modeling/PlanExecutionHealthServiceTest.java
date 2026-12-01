package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository.BindingHealthRecord;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.AirflowClient.AirflowApiException;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PlanExecutionHealthServiceTest {

    private static final UUID PLAN_ID =
        UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID BINDING_ID =
        UUID.fromString("20000000-0000-0000-0000-000000000002");

    @Test
    void reportsAirflowUnavailableWithoutInventingActualSchedule() {
        Fixture fixture = fixture(binding("MANUAL_ONLY", null, null));
        when(fixture.airflow.getDag("dts_plan_20000000000000000000000000000002"))
            .thenThrow(new AirflowApiException("offline", null));

        var binding = fixture.service
            .workspace("tenant-a", "operator-a", PLAN_ID)
            .bindings()
            .getFirst();

        assertThat(binding.state()).isEqualTo("UNKNOWN");
        assertThat(binding.airflowState()).isEqualTo("UNKNOWN");
        assertThat(binding.actualSchedule()).isNull();
        assertThat(binding.nextRunAt()).isNull();
        assertThat(binding.primaryBlocker().code())
            .isEqualTo("MODEL_PLAN_AIRFLOW_UNAVAILABLE");
        assertThat(binding.allowedActions()).containsExactly(
            "REPAIR_DEPLOYMENT"
        );
    }

    @Test
    void allowsRunNowOnlyWhenActiveDagIsActuallyObserved() {
        Fixture fixture = fixture(binding("MANUAL_ONLY", null, null));
        Map<String, Object> actual = new HashMap<>();
        actual.put("dag_id", "dts_plan_20000000000000000000000000000002");
        actual.put("schedule_interval", null);
        actual.put("timezone", "UTC");
        actual.put("is_paused", false);
        actual.put("next_dagrun", null);
        when(fixture.airflow.getDag("dts_plan_20000000000000000000000000000002"))
            .thenReturn(Optional.of(actual));

        var binding = fixture.service
            .workspace("tenant-a", "operator-a", PLAN_ID)
            .bindings()
            .getFirst();

        assertThat(binding.state()).isEqualTo("ONLINE");
        assertThat(binding.primaryBlocker()).isNull();
        assertThat(binding.allowedActions()).containsExactly("RUN_NOW", "PAUSE");
        assertThat(binding.createdAt()).isEqualTo(Instant.parse("2026-07-28T07:00:00Z"));
        assertThat(binding.lastDeploymentAt()).isEqualTo(Instant.parse("2026-07-28T07:05:00Z"));
        assertThat(binding.defaultBinding()).isTrue();
        assertThat(binding.latestOperationalRun().createdAt()).isNull();
        assertThat(binding.runHistoryUnavailable()).isFalse();
    }

    @Test
    void distinguishesMissingHistoryFromAnAirflowReadFailure() {
        String dagId = "dts_plan_20000000000000000000000000000002";
        Fixture fixture = fixture(binding("MANUAL_ONLY", null, null));
        when(fixture.airflow.getDag(dagId)).thenReturn(Optional.of(Map.of("is_paused", false, "timezone", "UTC")));
        when(fixture.airflow.readDagRuns(dagId, 1)).thenThrow(new AirflowApiException("temporarily unavailable", null));

        var binding = fixture.service.workspace("tenant-a", "operator-a", PLAN_ID).bindings().getFirst();

        assertThat(binding.airflowState()).isEqualTo("OBSERVED");
        assertThat(binding.latestDagRun()).isNull();
        assertThat(binding.runHistoryUnavailable()).isTrue();
        assertThat(binding.allowedActions()).containsExactly("RUN_NOW", "PAUSE");
    }

    @Test
    void staleScheduledPolicyOffersManualConfigurationInsteadOfDeploymentRepair() {
        String dagId = "dts_plan_20000000000000000000000000000002";
        String schedule = "0 2 * * *";
        Fixture fixture = fixture(binding("CRON_ENABLED", schedule, "Asia/Shanghai", dagId, null, true));
        when(fixture.airflow.getDag(dagId)).thenReturn(Optional.of(Map.of(
            "dag_id", dagId,
            "schedule_interval", Map.of("__type", "CronExpression", "value", schedule),
            "timezone", "Asia/Shanghai",
            "is_paused", false
        )));

        var binding = fixture.service.workspace("tenant-a", "operator-a", PLAN_ID).bindings().getFirst();

        assertThat(binding.state()).isEqualTo("DEGRADED");
        assertThat(binding.primaryBlocker().code()).isEqualTo("MODEL_RUN_POLICY_STALE");
        assertThat(binding.allowedActions()).containsExactly("RUN_NOW", "PAUSE");
    }

    @Test
    void surfacesStaleViewDependencyOnActiveBindingWithoutDroppingRunNow() {
        String dagId = "dts_plan_20000000000000000000000000000002";
        String schedule = "0 2 * * *";
        Fixture fixture = fixture(binding("CRON_ENABLED", schedule, "Asia/Shanghai", dagId, null, true,
            "MODEL_PLAN_VIEW_DEPENDENCY_STALE", "下游 hidden_consumer 引用视图 hidden_view"));
        when(fixture.airflow.getDag(dagId)).thenReturn(Optional.of(Map.of(
            "dag_id", dagId,
            "schedule_interval", Map.of("__type", "CronExpression", "value", schedule),
            "timezone", "Asia/Shanghai",
            "is_paused", false
        )));

        var binding = fixture.service.workspace("tenant-a", "operator-a", PLAN_ID).bindings().getFirst();

        assertThat(binding.state()).isEqualTo("DEGRADED");
        assertThat(binding.primaryBlocker().code()).isEqualTo("MODEL_PLAN_VIEW_DEPENDENCY_STALE");
        assertThat(binding.primaryBlocker().message()).contains("视图版本已变化").doesNotContain("hidden_consumer", "hidden_view");
        assertThat(binding.primaryBlocker().owner()).isEqualTo("RELEASE_OPERATOR");
        assertThat(binding.allowedActions()).containsExactly("RUN_NOW", "PAUSE");
        var observer = fixture.service.workspace("tenant-a", "observer", PLAN_ID).bindings().getFirst();
        assertThat(observer.allowedActions()).isEmpty();
        assertThat(observer.primaryBlocker().message()).isEqualTo(binding.primaryBlocker().message());

        Fixture fallbackFixture = fixture(binding("MANUAL_ONLY", null, null, dagId, null, false,
            "MODEL_PLAN_VIEW_DEPENDENCY_STALE", "   "));
        when(fallbackFixture.airflow.getDag(dagId)).thenReturn(Optional.of(Map.of("is_paused", false, "timezone", "UTC")));
        var fallback = fallbackFixture.service.workspace("tenant-a", "operator-a", PLAN_ID).bindings().getFirst();
        assertThat(fallback.state()).isEqualTo("DEGRADED");
        assertThat(fallback.primaryBlocker().code()).isEqualTo("MODEL_PLAN_VIEW_DEPENDENCY_STALE");
        assertThat(fallback.primaryBlocker().message()).contains("视图版本已变化");
    }

    @Test
    void exposesTheFailedFollowReasonWhileTheDeployedVersionRemainsAvailable() {
        String dagId = "dts_plan_20000000000000000000000000000002";
        Fixture fixture = fixture(binding("MANUAL_ONLY", null, null, dagId, null, true,
            "MODEL_PLAN_AUTO_FOLLOW_FAILED", "MODEL_DEPLOYMENT_BUNDLE_UNAVAILABLE"));
        when(fixture.airflow.getDag(dagId)).thenReturn(Optional.of(Map.of("is_paused", false, "timezone", "UTC")));
        var binding = fixture.service.workspace("tenant-a", "operator-a", PLAN_ID).bindings().getFirst();
        assertThat(binding.state()).isEqualTo("DEGRADED");
        assertThat(binding.primaryBlocker().code()).isEqualTo("MODEL_PLAN_AUTO_FOLLOW_FAILED");
        assertThat(binding.primaryBlocker().message()).contains("加工文件不可用", "上次部署的版本");
        assertThat(binding.allowedActions()).contains("RUN_NOW");
    }

    @Test
    void exposesCronDriftAsOneOperatorOwnedRepair() {
        Fixture fixture = fixture(
            binding("CRON_ENABLED", "0 2 * * *", "Asia/Shanghai")
        );
        when(fixture.airflow.getDag("dts_plan_20000000000000000000000000000002"))
            .thenReturn(
                Optional.of(
                    Map.of(
                        "dag_id",
                        "dts_plan_20000000000000000000000000000002",
                        "schedule_interval",
                        Map.of(
                            "__type",
                            "CronExpression",
                            "value",
                            "0 3 * * *"
                        ),
                        "timezone",
                        "Asia/Shanghai",
                        "is_paused",
                        false
                    )
                )
            );

        var binding = fixture.service
            .workspace("tenant-a", "operator-a", PLAN_ID)
            .bindings()
            .getFirst();

        assertThat(binding.state()).isEqualTo("DEGRADED");
        assertThat(binding.primaryBlocker().code())
            .isEqualTo("MODEL_PLAN_DAG_REGISTRATION_DRIFT");
        assertThat(binding.primaryBlocker().owner())
            .isEqualTo("RELEASE_OPERATOR");
        assertThat(binding.allowedActions()).containsExactly(
            "PAUSE", "REPAIR_DEPLOYMENT"
        );
    }

    @Test
    void legacyReleaseDagOffersOnlyRepairWithoutReadingAnotherRun() {
        Fixture fixture = fixture(binding("MANUAL_ONLY", null, null,
            "dts_release_build_postgres_primary", null));

        var binding = fixture.service.workspace("tenant-a", "operator-a", PLAN_ID)
            .bindings().getFirst();

        assertThat(binding.allowedActions()).containsExactly("REPAIR_DEPLOYMENT");
        assertThat(binding.primaryBlocker().code())
            .isEqualTo("MODEL_PLAN_BINDING_OPERATIONAL_DAG_REQUIRED");
        assertThat(binding.latestDagRun()).isNull();
        verifyNoInteractions(fixture.airflow);
    }

    @Test
    void activeRunPreventsRepairOfLegacyBinding() {
        Fixture fixture = fixture(binding("MANUAL_ONLY", null, null,
            "dts_release_build_postgres_primary", "SUBMITTED"));

        var binding = fixture.service.workspace("tenant-a", "operator-a", PLAN_ID)
            .bindings().getFirst();

        assertThat(binding.allowedActions()).containsExactly("STOP_RUN");
        verifyNoInteractions(fixture.airflow);
    }

    private static Fixture fixture(BindingHealthRecord binding) {
        PlanExecutionHealthRepository repository =
            mock(PlanExecutionHealthRepository.class);
        when(repository.findByPlan("tenant-a", PLAN_ID))
            .thenReturn(List.of(binding));
        AirflowClient airflow = mock(AirflowClient.class);
        var emptyHistory = JsonNodeFactory.instance.objectNode();
        emptyHistory.putArray("dag_runs");
        when(airflow.readDagRuns("dts_plan_20000000000000000000000000000002", 1)).thenReturn(emptyHistory);
        ModelSpecPlanWriteAccessPort access =
            mock(ModelSpecPlanWriteAccessPort.class);
        when(access.canMaintain("tenant-a", PLAN_ID, "operator-a"))
            .thenReturn(true);
        ReleaseDutyResolver duties = mock(ReleaseDutyResolver.class);
        when(duties.currentDuties()).thenReturn(
            Set.of(DeliveryActorRole.RELEASE_OPERATOR)
        );
        return new Fixture(
            airflow,
            new PlanExecutionHealthService(
                repository,
                airflow,
                access,
                duties
            )
        );
    }

    private static BindingHealthRecord binding(
        String scheduleMode,
        String schedule,
        String timezone
    ) {
        return binding(scheduleMode, schedule, timezone,
            "dts_plan_20000000000000000000000000000002", null);
    }

    private static BindingHealthRecord binding(
        String scheduleMode, String schedule, String timezone,
        String dagId, String latestRunStatus
    ) {
        return binding(scheduleMode, schedule, timezone, dagId, latestRunStatus, false);
    }

    private static BindingHealthRecord binding(
        String scheduleMode, String schedule, String timezone,
        String dagId, String latestRunStatus, boolean scheduledPolicyNeedsConfirmation
    ) {
        return binding(scheduleMode, schedule, timezone, dagId, latestRunStatus, scheduledPolicyNeedsConfirmation, null, null);
    }

    private static BindingHealthRecord binding(
        String scheduleMode, String schedule, String timezone,
        String dagId, String latestRunStatus, boolean scheduledPolicyNeedsConfirmation,
        String deploymentErrorCode, String deploymentErrorMessage
    ) {
        return new BindingHealthRecord(
            BINDING_ID,
            3,
            "PROD",
            scheduleMode,
            schedule,
            timezone,
            schedule,
            schedule == null ? "UTC" : timezone,
            "ACTIVE",
            "a".repeat(64),
            "b".repeat(64),
            "b".repeat(64),
            dagId,
            false,
            Instant.parse("2026-07-28T08:00:00Z"),
            null,
            deploymentErrorCode,
            deploymentErrorMessage,
            2,
            null,
            null,
            null,
            latestRunStatus,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            1,
            "c".repeat(64),
            false,
            scheduledPolicyNeedsConfirmation,
            Instant.parse("2026-07-28T07:00:00Z"),
            Instant.parse("2026-07-28T07:05:00Z"),
            true
        );
    }

    private record Fixture(
        AirflowClient airflow,
        PlanExecutionHealthService service
    ) {}
}
