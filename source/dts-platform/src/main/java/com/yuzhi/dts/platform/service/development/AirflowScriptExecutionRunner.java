package com.yuzhi.dts.platform.service.development;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AirflowProperties;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.DbtDagService;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * Runs Python/Shell scripts through the Airflow {@code dts_script_sandbox} DAG.
 *
 * <p>The platform container has no container runtime; Airflow already holds the Docker socket and
 * starts a throwaway container from the managed dts-dbt image with the same isolation contract as
 * {@link SandboxedScriptExecutionRunner} (no network, read-only root, no capabilities, resource
 * limits, nobody user). Selected unless {@code dts.development.script.isolation-mode} names the
 * local container runtime ({@code AUTO} / {@code CONTAINER}).
 */
@Component
@Primary
@ConditionalOnProperty(name = "dts.development.script.isolation-mode", havingValue = "AIRFLOW", matchIfMissing = true)
public class AirflowScriptExecutionRunner implements ScriptExecutionRunner {

    public static final String MODE_AIRFLOW_CONTAINER_SANDBOX = "AIRFLOW_CONTAINER_SANDBOX";
    static final String TASK_ID = "run_script";
    /** Mirrors MAX_SCRIPT_B64 in dts_runtime/script_sandbox.py (kernel limit for one env string). */
    static final int MAX_SCRIPT_BASE64_LENGTH = 96 * 1024;

    private static final Set<String> FINISHED_STATES = Set.of("success", "failed");

    private final AirflowClient airflowClient;
    private final AirflowProperties airflowProperties;
    private final DbtDagService dagService;
    private final ObjectMapper objectMapper;
    private final Duration pollInterval;
    private final Duration discoveryTimeout;
    private final Duration schedulingAllowance;

    @Autowired
    public AirflowScriptExecutionRunner(
        AirflowClient airflowClient,
        AirflowProperties airflowProperties,
        DbtDagService dagService,
        ObjectMapper objectMapper
    ) {
        this(airflowClient, airflowProperties, dagService, objectMapper, Duration.ofSeconds(2), Duration.ofSeconds(60), Duration.ofSeconds(180));
    }

    AirflowScriptExecutionRunner(
        AirflowClient airflowClient,
        AirflowProperties airflowProperties,
        DbtDagService dagService,
        ObjectMapper objectMapper,
        Duration pollInterval,
        Duration discoveryTimeout,
        Duration schedulingAllowance
    ) {
        this.airflowClient = airflowClient;
        this.airflowProperties = airflowProperties;
        this.dagService = dagService;
        this.objectMapper = objectMapper;
        this.pollInterval = pollInterval;
        this.discoveryTimeout = discoveryTimeout;
        this.schedulingAllowance = schedulingAllowance;
    }

    @Override
    public ExecutionResult execute(ExecutionRequest request) throws Exception {
        String scriptType = request.scriptType().trim().toUpperCase(Locale.ROOT);
        if (!"PYTHON".equals(scriptType) && !"SHELL".equals(scriptType)) {
            throw new IllegalArgumentException("沙箱执行器仅支持 PYTHON / SHELL 脚本，不支持: " + request.scriptType());
        }
        if (!airflowProperties.isEnabled()) {
            throw new SandboxedScriptExecutionRunner.SandboxUnavailableException("未启用 Airflow，无法在沙箱中执行 Python / Shell 脚本");
        }
        String script = Base64.getEncoder().encodeToString(request.content().getBytes(StandardCharsets.UTF_8));
        if (script.length() > MAX_SCRIPT_BASE64_LENGTH) {
            throw new IllegalArgumentException("脚本内容超过沙箱可接收的大小上限（约 72KB）");
        }

        String dagId = dagService.ensureScriptSandboxDag();
        awaitDagDiscovery(dagId);

        String dagRunId = "dts_script_" + request.runId().toString().replace("-", "");
        Map<String, Object> conf = new LinkedHashMap<>();
        conf.put("runId", request.runId().toString());
        conf.put("scriptType", scriptType);
        conf.put("scriptB64", script);
        conf.put("timeoutSeconds", request.timeoutSeconds());
        conf.put("maxOutputBytes", request.maxOutputBytes());
        conf.put("maxMemoryMb", request.maxMemoryMb());
        conf.put("maxProcesses", request.maxProcesses());
        airflowClient.triggerDag(dagId, Map.of("dag_run_id", dagRunId, "conf", conf));

        String state = awaitDagRun(dagId, dagRunId, Duration.ofSeconds(request.timeoutSeconds()).plus(schedulingAllowance));
        if (!"success".equals(state)) {
            throw new IllegalStateException("脚本沙箱任务失败 (state=" + state + ")，请在 Airflow 查看 " + dagId + "/" + dagRunId + " 的任务日志");
        }
        String payload = airflowClient
            .getXcomValue(dagId, dagRunId, TASK_ID, "return_value")
            .orElseThrow(() -> new IllegalStateException("脚本沙箱任务未返回执行结果: " + dagId + "/" + dagRunId));
        JsonNode result = objectMapper.readTree(payload);
        return new ExecutionResult(
            result.path("exitCode").asInt(),
            result.path("timedOut").asBoolean(),
            result.path("stdout").asText(""),
            result.path("stderr").asText(""),
            MODE_AIRFLOW_CONTAINER_SANDBOX
        );
    }

    private void awaitDagDiscovery(String dagId) throws InterruptedException {
        long deadline = System.nanoTime() + discoveryTimeout.toNanos();
        while (airflowClient.getDag(dagId).isEmpty()) {
            if (System.nanoTime() >= deadline) {
                throw new SandboxedScriptExecutionRunner.SandboxUnavailableException(
                    "Airflow 尚未加载脚本沙箱 DAG " + dagId + "，请确认 Airflow 调度器运行正常后重试"
                );
            }
            Thread.sleep(pollInterval.toMillis());
        }
    }

    private String awaitDagRun(String dagId, String dagRunId, Duration budget) throws InterruptedException {
        long deadline = System.nanoTime() + budget.toNanos();
        String state = "queued";
        while (true) {
            Object current = airflowClient.getDagRun(dagId, dagRunId).map(run -> run.get("state")).orElse(null);
            if (current != null) {
                state = current.toString();
                if (FINISHED_STATES.contains(state)) {
                    return state;
                }
            }
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException(
                    "脚本沙箱任务在 " + budget.toSeconds() + "s 内未结束 (state=" + state + ")：" + dagId + "/" + dagRunId
                );
            }
            Thread.sleep(pollInterval.toMillis());
        }
    }
}
