package com.yuzhi.dts.platform.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.ops.ModelRunReadService;
import com.yuzhi.dts.platform.service.ops.ModelRunReadService.RunInstance;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops/model-runs/{dagId}/{runId}")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).MODEL_RELEASE_DUTIES)")
public class ModelRunReadResource {

    private final ModelRunReadService runs;
    private final AuditService audit;

    public ModelRunReadResource(ModelRunReadService runs, AuditService audit) {
        this.runs = runs;
        this.audit = audit;
    }

    @GetMapping
    public ApiResponse<RunInstance> instance(@PathVariable String dagId, @PathVariable String runId) {
        RunInstance instance = runs.instance(dagId, runId);
        audit.auditAction("OPS_INSTANCES_READ", AuditStage.SUCCESS, dagId + "/" + runId, null);
        return ApiResponses.ok(instance);
    }

    @GetMapping("/tasks")
    public ApiResponse<JsonNode> tasks(@PathVariable String dagId, @PathVariable String runId) {
        JsonNode tasks = runs.tasks(dagId, runId);
        audit.auditAction("ETL_AIRFLOW_TASK_INSTANCES_READ", AuditStage.SUCCESS, dagId + "/" + runId, null);
        return ApiResponses.ok(tasks);
    }

    @GetMapping("/task-logs")
    public ApiResponse<Map<String, Object>> log(
        @PathVariable String dagId,
        @PathVariable String runId,
        @RequestParam String taskId,
        @RequestParam(defaultValue = "1") int tryNumber
    ) {
        String log = runs.log(dagId, runId, taskId, tryNumber);
        audit.auditAction("ETL_AIRFLOW_TASK_LOGS_READ", AuditStage.SUCCESS, dagId + "/" + runId + "/" + taskId, null);
        return ApiResponses.ok(Map.of("log", log));
    }
}
