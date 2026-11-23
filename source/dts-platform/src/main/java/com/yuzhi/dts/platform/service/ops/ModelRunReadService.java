package com.yuzhi.dts.platform.service.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.config.AirflowProperties;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionHealthRepository.RunScope;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.AirflowClient.AirflowApiException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionHealthService;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ModelRunReadService {

    private static final String PLAN_DAG_PREFIX = "dts_plan_";
    private static final Pattern PLAN_DAG_ID = Pattern.compile(
        "^dts_plan_([0-9a-f]{8})([0-9a-f]{4})([0-9a-f]{4})([0-9a-f]{4})([0-9a-f]{12})$"
    );
    private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9_.~:+-]{1,250}");
    private static final Pattern TASK_ID = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,249}");

    private final PlanExecutionHealthRepository repository;
    private final PlanExecutionHealthService health;
    private final WarehousePlanActorProvider actors;
    private final AirflowClient airflow;
    private final AirflowProperties airflowProperties;
    private final String tenant;

    public ModelRunReadService(
        PlanExecutionHealthRepository repository,
        PlanExecutionHealthService health,
        WarehousePlanActorProvider actors,
        AirflowClient airflow,
        AirflowProperties airflowProperties,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant
    ) {
        this.repository = repository;
        this.health = health;
        this.actors = actors;
        this.airflow = airflow;
        this.airflowProperties = airflowProperties;
        this.tenant = tenant;
    }

    public static boolean isPlanDag(String dagId) {
        return dagId != null && dagId.startsWith(PLAN_DAG_PREFIX);
    }

    public RunInstance instance(String dagId, String runId) {
        RunScope scope = authorizedRun(dagId, runId);
        if (!airflowProperties.isEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂时无法读取运行实例。");
        }
        Map<String, Object> run;
        try {
            run = airflow.getDagRun(dagId, runId).orElse(Map.of());
        } catch (AirflowApiException failure) {
            throw unavailable("读取运行实例失败，请重试。", failure);
        }
        if (run.isEmpty() && scope.groupId() == null) {
            return null;
        }

        String state = text(run.get("state"));
        String status = state == null ? scope.status() : state;
        String startedAt = text(run.get("start_date"));
        String finishedAt = text(run.get("end_date"));
        Long durationMs = startedAt == null || finishedAt == null ? null
            : Duration.between(Instant.parse(startedAt), Instant.parse(finishedAt)).toMillis();
        return new RunInstance(
            scope.groupId() == null ? dagId + ":" + runId : scope.groupId().toString(),
            ExternalRunLogService.ENTRY_AIRFLOW,
            "AIRFLOW_DAG",
            "已发布模型加工",
            dagId,
            runId,
            status,
            startedAt,
            finishedAt,
            durationMs,
            scope.planId(),
            scope.status(),
            scope.errorCode(),
            scope.errorCode()
        );
    }

    public JsonNode tasks(String dagId, String runId) {
        authorizedRun(dagId, runId);
        try {
            return airflow.readTaskInstances(dagId, runId);
        } catch (AirflowApiException failure) {
            throw unavailable("读取执行步骤失败，请重试。", failure);
        }
    }

    public String log(String dagId, String runId, String taskId, int tryNumber) {
        if (taskId == null || !TASK_ID.matcher(taskId).matches() || tryNumber < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "执行步骤或尝试次数无效。");
        }
        authorizedRun(dagId, runId);
        try {
            return airflow.readTaskInstanceLog(dagId, runId, taskId, tryNumber);
        } catch (AirflowApiException failure) {
            if (failure.httpStatus().orElse(0) == 404) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该步骤的日志尚不可读取。", failure);
            }
            throw unavailable("读取执行日志失败，请重试。", failure);
        }
    }

    public void requireDagAccess(String dagId) {
        authorize(dagId, null);
    }

    private RunScope authorizedRun(String dagId, String runId) {
        if (!RUN_ID.matcher(runId).matches() || ".".equals(runId) || "..".equals(runId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "运行编号无效。");
        }
        return authorize(dagId, runId);
    }

    private RunScope authorize(String dagId, String runId) {
        var dag = PLAN_DAG_ID.matcher(dagId);
        if (!dag.matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "任务标识无效。");
        }
        UUID bindingId = UUID.fromString(dag.replaceFirst("$1-$2-$3-$4-$5"));
        RunScope scope = repository
            .findRunScope(tenant, bindingId, dagId, runId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到对应的调度任务。"));
        try {
            health.requireReadAccess(tenant, actors.currentActor().ownerId(), scope.planId());
        } catch (PlanExecutionException denied) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看该调度任务。", denied);
        }
        return scope;
    }

    private static ResponseStatusException unavailable(String message, AirflowApiException cause) {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, message, cause);
    }

    private static String text(Object value) {
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    public record RunInstance(
        String id,
        String entryKey,
        String artifactType,
        String artifactName,
        String dagId,
        String externalRunId,
        String status,
        String startedAt,
        String finishedAt,
        Long durationMs,
        UUID planId,
        String platformStatus,
        String errorCode,
        String message
    ) {}
}
