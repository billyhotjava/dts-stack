package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository.BindingHealthRecord;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.AirflowClient.AirflowApiException;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Server-owned projection for desired schedule, actual Airflow state and platform evidence.
 */
@Service
public class PlanExecutionHealthService {

    private final PlanExecutionHealthRepository repository;
    private final AirflowClient airflow;
    private final ModelSpecPlanWriteAccessPort planAccess;
    private final ReleaseDutyResolver duties;

    public PlanExecutionHealthService(
        PlanExecutionHealthRepository repository,
        AirflowClient airflow,
        ModelSpecPlanWriteAccessPort planAccess,
        ReleaseDutyResolver duties
    ) {
        this.repository = Objects.requireNonNull(
            repository,
            "repository is required"
        );
        this.airflow = Objects.requireNonNull(
            airflow,
            "airflow is required"
        );
        this.planAccess = Objects.requireNonNull(
            planAccess,
            "planAccess is required"
        );
        this.duties = Objects.requireNonNull(duties, "duties is required");
    }

    public void requireReadAccess(String tenantId, String actorId, UUID planId) {
        authorize(tenantId, actorId, planId);
    }

    public WorkspaceView workspace(
        String tenantId,
        String actorId,
        UUID planId
    ) {
        Access access = authorize(tenantId, actorId, planId);
        List<BindingView> bindings = repository
            .findByPlan(access.tenantId(), access.planId())
            .stream()
            .map(binding -> project(binding, access))
            .toList();
        return new WorkspaceView(
            access.planId(),
            bindings.isEmpty() ? "NOT_DEPLOYED" : "READY",
            bindings
        );
    }

    private BindingView project(
        BindingHealthRecord binding,
        Access access
    ) {
        AirflowActual actual = airflowActual(binding);
        boolean deploymentChecksumMatches =
            binding.desiredDeploymentChecksum() != null &&
            binding
                .desiredDeploymentChecksum()
                .equals(binding.deployedChecksum());
        boolean scheduleMatches = scheduleMatches(binding, actual);
        boolean activeRun = Set.of("PENDING","CLAIMED","QUEUED","SUBMITTED","RUNNING","UNKNOWN","CANCEL_REQUESTED")
            .contains(Objects.toString(binding.latestRunStatus(), ""));
        boolean dependencyBundleFixed = binding.dependencyBundleChecksum() != null
            && binding.dependencyBundleChecksum().matches("^[0-9a-f]{64}$");
        boolean executionAvailable =
            dependencyBundleFixed && operationalDagMatches(binding) &&
            "ACTIVE".equals(binding.deploymentStatus()) &&
            deploymentChecksumMatches &&
            "OBSERVED".equals(actual.state()) &&
            !Boolean.TRUE.equals(actual.paused()) &&
            !Boolean.TRUE.equals(binding.persistedAirflowPaused()) &&
            scheduleMatches;
        boolean awaitingActivation = dependencyBundleFixed && operationalDagMatches(binding) && "ACTIVE".equals(binding.deploymentStatus())
            && deploymentChecksumMatches && "OBSERVED".equals(actual.state()) && scheduleMatches
            && (Boolean.TRUE.equals(actual.paused()) || Boolean.TRUE.equals(binding.persistedAirflowPaused()));
        List<String> allowedActions = new ArrayList<>();
        if (access.operatorWithPlanAccess() && activeRun) allowedActions.add("STOP_RUN");
        if (access.operatorWithPlanAccess() && "UNKNOWN".equals(binding.latestRunStatus())) allowedActions.add("RECOVER_RUN");
        if (access.operatorWithPlanAccess() && executionAvailable && !activeRun) {
            allowedActions.add("RUN_NOW");
        }
        if (access.operatorWithPlanAccess() && awaitingActivation && !activeRun && !binding.outputActivationBlocked()) allowedActions.add("ENABLE");
        if (access.operatorWithPlanAccess() && "OBSERVED".equals(actual.state())
            && Boolean.FALSE.equals(actual.paused())) allowedActions.add("PAUSE");
        BlockerView blocker = blocker(
            binding,
            actual,
            deploymentChecksumMatches,
            scheduleMatches
        );
        if (awaitingActivation && binding.outputActivationBlocked()) {
            blocker=new BlockerView("MODEL_TASK_OUTPUT_VERSION_ACTIVE",
                "相同产出已有启用或运行中的任务，请先暂停并等待该任务结束，再启用本版本","RELEASE_OPERATOR");
        }
        if (!dependencyBundleFixed) {
            blocker = new BlockerView("MODEL_DEPLOYMENT_BUNDLE_REQUIRED",
                "该历史任务尚未固定依赖包，请重新部署已发布版本", "RELEASE_OPERATOR");
        } else if (executionAvailable && binding.scheduledPolicyNeedsConfirmation()
            && !"MODEL_PLAN_VIEW_DEPENDENCY_STALE".equals(binding.deploymentErrorCode())
            && !"MODEL_PLAN_AUTO_FOLLOW_FAILED".equals(binding.deploymentErrorCode())) {
            blocker = new BlockerView("MODEL_RUN_POLICY_STALE",
                "当前任务版本需要重新确认定时运行配置，请在「配置并运行」中保存增量配置", "RELEASE_OPERATOR");
        }
        if (
            access.operatorWithPlanAccess() &&
            dependencyBundleFixed && !activeRun &&
            !executionAvailable && !awaitingActivation &&
            Set.of("ACTIVE", "STALE", "FAILED", "UNKNOWN")
                .contains(Objects.toString(binding.deploymentStatus(), "")) &&
            blocker != null
        ) {
            allowedActions.add("REPAIR_DEPLOYMENT");
        }
        return new BindingView(
            binding.id(),
            binding.version(),
            binding.environment(),
            executionAvailable && blocker == null
                ? "ONLINE"
                : state(binding, actual),
            binding.scheduleMode(),
            binding.cronExpression(),
            binding.timezone(),
            binding.effectiveSchedule(),
            binding.effectiveTimezone(),
            binding.deploymentStatus(),
            binding.desiredDeploymentChecksum(),
            binding.deployedChecksum(),
            binding.airflowDagId(),
            actual.state(),
            actual.schedule(),
            actual.timezone(),
            actual.paused(),
            actual.nextRunAt(),
            actual.latestDagRun(),
            actual.runHistoryUnavailable(),
            new OperationalRunView(
                binding.latestRunGroupId(),
                binding.latestAirflowRunId(),
                binding.latestTriggerType(),
                binding.latestRunStatus(),
                binding.latestRunErrorCode(),
                binding.latestRunCreatedAt(),
                binding.latestRunStartedAt(),
                binding.latestRunFinishedAt()
            ),
            new RelationEvidenceView(
                binding.latestRelationVerified(),
                binding.latestRelationExists(),
                binding.latestRelationErrorCode(),
                binding.latestPhysicalRelation(),
                binding.latestRelationObservedAt()
            ),
            blocker,
            List.copyOf(allowedActions),
            binding.jobRevision(),
            binding.entryCount(),
            binding.createdAt(),
            binding.lastDeploymentAt(),
            binding.defaultBinding()
        );
    }

    private AirflowActual airflowActual(BindingHealthRecord binding) {
        if (!operationalDagMatches(binding)) return AirflowActual.notRegistered();
        Map<String, Object> value;
        try {
            var dag = airflow.getDag(binding.airflowDagId());
            if (dag.isEmpty()) {
                return AirflowActual.notRegistered();
            }
            value = dag.orElseThrow();
        } catch (AirflowApiException unavailable) {
            return AirflowActual.unknown();
        }

        DagRunActual latest = null;
        boolean runHistoryUnavailable = false;
        try {
            latest = latestDagRun(airflow.readDagRuns(binding.airflowDagId(), 1));
        } catch (AirflowApiException unavailable) {
            runHistoryUnavailable = true;
        }
        return new AirflowActual(
            "OBSERVED",
            schedule(value.get("schedule_interval")),
            text(value.get("timezone")),
            bool(value.get("is_paused")),
            instant(value.get("next_dagrun")),
            latest,
            runHistoryUnavailable
        );
    }

    private static boolean operationalDagMatches(BindingHealthRecord binding) {
        return ("dts_plan_" + binding.id().toString().replace("-", ""))
            .equals(binding.airflowDagId());
    }

    private static DagRunActual latestDagRun(JsonNode response) {
        JsonNode run = response.path("dag_runs").path(0);
        if (run.isMissingNode()) return null;
        String runId = run.path("dag_run_id").asText(null);
        String state = run.path("state").asText(null);
        if (runId == null || state == null) {
            throw new AirflowApiException("Unexpected Airflow run response", null);
        }
        return new DagRunActual(
            runId,
            state,
            instant(run.path("logical_date").asText(null)),
            instant(run.path("start_date").asText(null)),
            instant(run.path("end_date").asText(null))
        );
    }

    private static String schedule(Object raw) {
        if (raw instanceof Map<?, ?> value) {
            return text(value.get("value"));
        }
        return text(raw);
    }

    private static boolean scheduleMatches(
        BindingHealthRecord binding,
        AirflowActual actual
    ) {
        if (!"OBSERVED".equals(actual.state())) return false;
        String desired = "CRON_ENABLED".equals(binding.scheduleMode())
            ? binding.cronExpression()
            : null;
        boolean actualMatches =
            Objects.equals(normalize(desired), normalize(actual.schedule()));
        return (
            actualMatches &&
            Objects.equals(
                normalize(desired),
                normalize(binding.effectiveSchedule())
            ) &&
            (
                desired == null ||
                Objects.equals(
                    normalize(binding.timezone()),
                    normalize(binding.effectiveTimezone())
                )
            )
        );
    }

    private static BlockerView blocker(
        BindingHealthRecord binding,
        AirflowActual actual,
        boolean checksumMatches,
        boolean scheduleMatches
    ) {
        if (!operationalDagMatches(binding)) {
            return new BlockerView(
                "MODEL_PLAN_BINDING_OPERATIONAL_DAG_REQUIRED",
                "运行配置需要修复",
                "RELEASE_OPERATOR"
            );
        }
        if (!"ACTIVE".equals(binding.deploymentStatus())) {
            return new BlockerView(
                binding.deploymentErrorCode() == null
                    ? "MODEL_PLAN_DAG_DEPLOYMENT_INCOMPLETE"
                    : binding.deploymentErrorCode(),
                "计划 DAG 尚未完成部署或已发生漂移",
                "RELEASE_OPERATOR"
            );
        }
        if (!"OBSERVED".equals(actual.state())) {
            return new BlockerView(
                "MODEL_PLAN_AIRFLOW_UNAVAILABLE",
                "当前无法读取 Airflow 实际状态",
                "PLATFORM_OPERATOR"
            );
        }
        if (!checksumMatches || !scheduleMatches) {
            return new BlockerView(
                "MODEL_PLAN_DAG_REGISTRATION_DRIFT",
                "Airflow 实际 DAG 与当前上线版本不一致",
                "RELEASE_OPERATOR"
            );
        }
        if (Boolean.TRUE.equals(actual.paused()) || Boolean.TRUE.equals(binding.persistedAirflowPaused())) {
            return new BlockerView(
                "MODEL_PLAN_DAG_PAUSED",
                "运行计划已部署，等待启用",
                "RELEASE_OPERATOR"
            );
        }
        if ("MODEL_PLAN_VIEW_DEPENDENCY_STALE".equals(binding.deploymentErrorCode())) {
            return new BlockerView(
                "MODEL_PLAN_VIEW_DEPENDENCY_STALE",
                "任务依赖的视图版本已变化，请核对下游引用并重新同步或部署加工任务",
                "RELEASE_OPERATOR"
            );
        }
        if ("MODEL_PLAN_AUTO_FOLLOW_FAILED".equals(binding.deploymentErrorCode())) {
            // The workspace authorizes the plan. Only show known reasons here: raw diagnostics can name hidden models.
            String reason = switch (Objects.toString(binding.deploymentErrorMessage(), "")) {
                case "MODEL_DEPLOYMENT_ARTIFACTS_INCOMPLETE" -> "新版本缺少已核验的加工产物";
                case "MODEL_DEPLOYMENT_BUNDLE_UNAVAILABLE" -> "新版本的加工文件不可用";
                case "MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE" -> "新版本依赖的上游数据尚未就绪";
                case "MODEL_DEPLOYMENT_OUTPUT_CONFLICT" -> "新版本的产出名称与任务中的其他产出重复";
                default -> "新版本的加工配置或依赖未通过核验";
            };
            return new BlockerView("MODEL_PLAN_AUTO_FOLLOW_FAILED",
                reason + "，任务仍使用上次部署的版本。请核对后重新同步或部署加工任务", "RELEASE_OPERATOR");
        }
        if (
            binding.latestRunStatus() != null &&
            Set.of("FAILED", "UNKNOWN", "BLOCKED").contains(
                binding.latestRunStatus()
            )
        ) {
            return new BlockerView(
                binding.latestRunErrorCode() == null
                    ? "MODEL_OPERATIONAL_RUN_FAILED"
                    : binding.latestRunErrorCode(),
                "最近一次生产计算未成功",
                "RELEASE_OPERATOR"
            );
        }
        if (Boolean.FALSE.equals(binding.latestRelationVerified())) {
            return new BlockerView(
                binding.latestRelationErrorCode() == null
                    ? "MODEL_OPERATIONAL_RELATION_UNVERIFIED"
                    : binding.latestRelationErrorCode(),
                "最近一次生产计算未通过真实关系核验",
                "MODEL_MAINTAINER"
            );
        }
        return null;
    }

    private static String state(
        BindingHealthRecord binding,
        AirflowActual actual
    ) {
        if ("DEPLOYING".equals(binding.deploymentStatus())) {
            return "DEPLOYING";
        }
        if ("DISABLED".equals(binding.deploymentStatus())) {
            return "DISABLED";
        }
        if (!"OBSERVED".equals(actual.state())) return "UNKNOWN";
        if (Boolean.TRUE.equals(actual.paused()) || Boolean.TRUE.equals(binding.persistedAirflowPaused())) return "DISABLED";
        return "DEGRADED";
    }

    private Access authorize(
        String tenantId,
        String actorId,
        UUID planId
    ) {
        String tenant = required(tenantId, "tenantId");
        String actor = required(actorId, "actorId");
        Set<DeliveryActorRole> current = duties.currentDuties();
        if (planId == null || current == null || current.isEmpty()) {
            throw forbidden();
        }
        boolean planWritable = planAccess.canMaintain(
            tenant,
            planId,
            actor
        );
        if (
            current.equals(Set.of(DeliveryActorRole.MODEL_MAINTAINER)) &&
            !planWritable
        ) {
            throw forbidden();
        }
        return new Access(
            tenant,
            actor,
            planId,
            current.contains(DeliveryActorRole.RELEASE_OPERATOR) &&
            planWritable
        );
    }

    private static PlanExecutionException forbidden() {
        return new PlanExecutionException(
            "MODEL_PLAN_EXECUTION_FORBIDDEN",
            "Warehouse plan is not available for this release duty",
            Kind.FORBIDDEN
        );
    }

    private static String required(String value, String name) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) {
            throw new PlanExecutionException(
                "MODEL_PLAN_EXECUTION_REQUEST_INVALID",
                name + " is required",
                Kind.INVALID
            );
        }
        return text;
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }

    private static String text(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() || "null".equalsIgnoreCase(text)
            ? null
            : text;
    }

    private static Boolean bool(Object value) {
        if (value instanceof Boolean result) return result;
        String text = text(value);
        return text == null ? null : Boolean.valueOf(text);
    }

    private static Instant instant(Object value) {
        String text = text(value);
        if (text == null) return null;
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (RuntimeException invalid) {
            try {
                return Instant.parse(text);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
    }

    private record Access(
        String tenantId,
        String actorId,
        UUID planId,
        boolean operatorWithPlanAccess
    ) {}

    private record AirflowActual(
        String state,
        String schedule,
        String timezone,
        Boolean paused,
        Instant nextRunAt,
        DagRunActual latestDagRun,
        boolean runHistoryUnavailable
    ) {
        static AirflowActual unknown() {
            return new AirflowActual(
                "UNKNOWN",
                null,
                null,
                null,
                null,
                null,
                true
            );
        }

        static AirflowActual notRegistered() {
            return new AirflowActual(
                "NOT_REGISTERED",
                null,
                null,
                null,
                null,
                null,
                false
            );
        }
    }

    public record WorkspaceView(
        UUID planId,
        String state,
        List<BindingView> bindings
    ) {}

    public record BindingView(
        UUID id,
        int version,
        String environment,
        String state,
        String scheduleMode,
        String desiredSchedule,
        String desiredTimezone,
        String effectiveSchedule,
        String effectiveTimezone,
        String deploymentStatus,
        String desiredDeploymentChecksum,
        String deployedChecksum,
        String airflowDagId,
        String airflowState,
        String actualSchedule,
        String actualTimezone,
        Boolean airflowPaused,
        Instant nextRunAt,
        DagRunActual latestDagRun,
        boolean runHistoryUnavailable,
        OperationalRunView latestOperationalRun,
        RelationEvidenceView latestRelation,
        BlockerView primaryBlocker,
        List<String> allowedActions,
        int jobRevision,
        int modelCount,
        Instant createdAt,
        Instant lastDeploymentAt,
        boolean defaultBinding
    ) {}

    public record DagRunActual(
        String dagRunId,
        String state,
        Instant logicalDate,
        Instant startedAt,
        Instant finishedAt
    ) {}

    public record OperationalRunView(
        UUID pipelineRunGroupId,
        String airflowRunId,
        String triggerType,
        String status,
        String errorCode,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt
    ) {}

    public record RelationEvidenceView(
        Boolean verified,
        Boolean exists,
        String errorCode,
        String physicalRelation,
        Instant observedAt
    ) {}

    public record BlockerView(
        String code,
        String message,
        String owner
    ) {}
}
