package com.yuzhi.dts.ingestion.web.rest;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.etl.ExecutionFailureClassifier;
import com.yuzhi.dts.ingestion.service.etl.api.ApiAuthProviderDescriptor;
import com.yuzhi.dts.ingestion.service.etl.api.ApiAuthProviderRegistry;
import com.yuzhi.dts.ingestion.security.SecurityUtils;
import com.yuzhi.dts.ingestion.service.etl.api.ApiConnectionDiagnosis;
import com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes;
import com.yuzhi.dts.ingestion.service.etl.api.ApiDiagnosticEventBuffer;
import com.yuzhi.dts.ingestion.service.etl.api.ApiHttpEngine;
import com.yuzhi.dts.ingestion.service.etl.api.ApiHttpException;
import com.yuzhi.dts.ingestion.service.etl.api.ApiSnapshotConfig;
import com.yuzhi.dts.ingestion.service.etl.api.ApiSourceConfigNormalizer;
import com.yuzhi.dts.ingestion.service.etl.api.ApiSourceContracts;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.client.RestClientException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.util.StringUtils;

@RestController
@RequestMapping("/api/ingestion/api")
public class ApiConnectorContractResource {

    private static final Logger LOG = LoggerFactory.getLogger(ApiConnectorContractResource.class);
    private static final String INFRA_MAINTAINER_EXPRESSION =
        "hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)";
    private static final long CONNECTION_TEST_TIMEOUT_MILLIS = 5_000L;
    private static final int CONNECTION_TEST_MAX_RESPONSE_BYTES = 1_048_576;
    private static final String OPM_TOKEN_PATH = "/nccloud/opm/accesstoken";
    private static final String OPM_BUDGET_QUERY = "/nccloud/api/pim/bi/queryData";
    /** Registered read-only YonBIP OPM queries that may be previewed or diagnosed with POST. */
    private static final Set<String> OPM_READ_QUERIES = Set.of(
        OPM_BUDGET_QUERY, "/nccloud/api/pim/bi/queryProject", "/nccloud/api/pim/bi/queryPBS"
    );
    private static final Duration DIAGNOSE_MIN_INTERVAL = Duration.ofSeconds(5);
    private static final Pattern OPM_SIGNATURE = Pattern.compile("[0-9a-fA-F]{64}");
    private static final int CONNECTION_TEST_MAX_BODY_BYTES = 65_536;
    private static final Set<String> CONNECTION_TEST_RESOURCE_KEYS = Set.of(
        "resourceId", "displayName", "path", "resourcePath", "recordPath", "method",
        "bodyTemplate", "responsePolicy", "opmBodySignature",
        "query", "pagination", "cursor", "targetTable", "landing", "schemaSnapshot"
    );
    private static final Set<String> FORBIDDEN_OVERRIDE_KEYS = Set.of(
        "baseurl", "url", "uri", "host", "hostname", "endpoint", "headers",
        "defaultheaders", "authorization", "auth", "secrets", "requestpolicy",
        "allowhttp", "allowedhosts"
    );
    private static final Pattern CONTROL_CHARACTER = Pattern.compile("[\\x00-\\x1f\\x7f]");

    private static final Set<String> TASK_DIAGNOSE_ALLOWED_METHODS = Set.of("GET", "POST", "PUT", "PATCH");

    private final ApiAuthProviderRegistry authProviderRegistry;
    private final com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver sourceResolver;
    private final ApiHttpEngine apiHttpEngine;
    private final ApiDiagnosticEventBuffer eventBuffer;
    private final IngestionTaskRepository taskRepository;
    private final ObjectMapper objectMapper;
    private final Set<UUID> runningDiagnoses = ConcurrentHashMap.newKeySet();
    private final ConcurrentMap<UUID, Instant> lastDiagnoseFinished = new ConcurrentHashMap<>();
    private final Set<Long> runningTaskDiagnoses = ConcurrentHashMap.newKeySet();
    private final ConcurrentMap<Long, Instant> lastTaskDiagnoseFinished = new ConcurrentHashMap<>();

    public ApiConnectorContractResource(
        ApiAuthProviderRegistry authProviderRegistry,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver sourceResolver,
        ApiHttpEngine apiHttpEngine,
        ApiDiagnosticEventBuffer eventBuffer
    ) {
        this(authProviderRegistry, sourceResolver, apiHttpEngine, eventBuffer, null, new ObjectMapper());
    }

    @Autowired
    public ApiConnectorContractResource(
        ApiAuthProviderRegistry authProviderRegistry,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver sourceResolver,
        ApiHttpEngine apiHttpEngine,
        ApiDiagnosticEventBuffer eventBuffer,
        @Autowired(required = false) IngestionTaskRepository taskRepository,
        @Autowired(required = false) ObjectMapper objectMapper
    ) {
        this.authProviderRegistry = authProviderRegistry;
        this.sourceResolver = sourceResolver;
        this.apiHttpEngine = apiHttpEngine;
        this.eventBuffer = eventBuffer;
        this.taskRepository = taskRepository;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    public record ApiConnectionDiagnoseRequest(UUID dataSourceId, Map<String, Object> resource, Boolean freshLogin) {}

    public record ApiTaskDiagnoseRequest(
        Boolean freshLogin,
        String bodyTemplateOverride,
        String opmBodySignatureOverride
    ) {}

    public record ApiConnectionTestRequest(
        UUID dataSourceId,
        Map<String, Object> resource,
        Map<String, Object> requestPolicy,
        Map<String, Object> sourceConfig,
        Map<String, Object> secrets
    ) {
        public ApiConnectionTestRequest(UUID dataSourceId, Map<String, Object> resource, Map<String, Object> requestPolicy) {
            this(dataSourceId, resource, requestPolicy, null, null);
        }
    }

    @GetMapping("/contract")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<Map<String, Object>> getContract() {
        return ResponseEntity.ok(
            Map.of(
                "contractVersion",
                ApiSourceContracts.CONTRACT_VERSION,
                "connectorType",
                ApiConnectorTypes.CONNECTOR_TYPE,
                "sourceTypes",
                ApiConnectorTypes.supportedSourceTypes(),
                "defaultReaderType",
                ApiConnectorTypes.DEFAULT_READER_TYPE,
                "syncModes",
                List.of("full_refresh", "incremental"),
                "odsLanding",
                ApiSourceContracts.odsLandingDescriptor(),
                "authProviders",
                authProviderRegistry.listDescriptors()
            )
        );
    }

    @GetMapping("/auth-providers")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<List<ApiAuthProviderDescriptor>> listAuthProviders() {
        return ResponseEntity.ok(authProviderRegistry.listDescriptors());
    }

    @PostMapping("/test-connection")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<Map<String, Object>> testConnection(@RequestBody ApiConnectionTestRequest request) {
        return ResponseEntity.ok(runConnectionTest(request, false).body());
    }

    /**
     * Runs a connection test for a saved connection and explains the result for maintainers who cannot reach the
     * server: configuration checks, login / business-call / validation steps and a verdict, plus the run's own
     * sanitized {@code event=api_*} lines. Sample records are left out so the result can be sent back as is.
     */
    @PostMapping("/diagnose-connection")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<Map<String, Object>> diagnoseConnection(@RequestBody ApiConnectionDiagnoseRequest request) {
        if (request == null || request.dataSourceId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "MANAGED_API_DATASOURCE_REQUIRED: 诊断只接受已保存的数据源 dataSourceId");
        }
        UUID dataSourceId = request.dataSourceId();
        Instant startedAt = Instant.now();
        Instant last = lastDiagnoseFinished.get(dataSourceId);
        if (last != null && last.plus(DIAGNOSE_MIN_INTERVAL).isAfter(startedAt)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "API_DIAGNOSE_TOO_FREQUENT: 同一连接两次诊断至少间隔 5 秒");
        }
        if (!runningDiagnoses.add(dataSourceId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "API_DIAGNOSE_BUSY: 该连接正在诊断，请等本次完成");
        }
        String runId = UUID.randomUUID().toString();
        boolean freshLogin = !Boolean.FALSE.equals(request.freshLogin());
        boolean outboundAttempted = false;
        try {
            ConnectionTestRun run;
            MDC.put(ApiDiagnosticEventBuffer.RUN_ID_MDC_KEY, runId);
            try {
                run = runConnectionTest(new ApiConnectionTestRequest(dataSourceId, request.resource(), null), freshLogin, true);
            } finally {
                MDC.remove(ApiDiagnosticEventBuffer.RUN_ID_MDC_KEY);
            }
            outboundAttempted = run.outboundAttempted();
            List<ApiDiagnosticEventBuffer.Event> events = eventBuffer.forRun(runId);
            Map<String, Object> diagnosis = run.configRejectionReason() != null
                ? ApiConnectionDiagnosis.configRejected(run.sourceConfig(), run.probeResource(), run.configRejectionReason())
                : ApiConnectionDiagnosis.analyze(
                    run.sourceConfig(),
                    run.probeResource(),
                    run.body(),
                    events.stream().map(ApiDiagnosticEventBuffer.Event::message).toList()
                );
            Map<String, Object> test = new LinkedHashMap<>(run.body());
            test.remove("sampleRecords");
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("runId", runId);
            response.put("startedAt", startedAt.toString());
            response.put("freshLogin", freshLogin);
            response.put("target", buildDiagnosisTarget(null, null, dataSourceId, run.connectionName(), run.sourceConfig(), run.probeResource(), false, false));
            response.put("test", test);
            response.putAll(diagnosis);
            response.put("events", events);
            LOG.info(
                "event=api_connection_diagnose_done data_source_id={} run_id={} operator={} fresh_login={} verdict={} elapsed_ms={}",
                dataSourceId,
                runId,
                SecurityUtils.getCurrentUserLogin().orElse("-"),
                freshLogin,
                ((Map<?, ?>) diagnosis.get("verdict")).get("code"),
                Duration.between(startedAt, Instant.now()).toMillis()
            );
            return ResponseEntity.ok(response);
        } finally {
            if (outboundAttempted) {
                recordDiagnoseFinished(dataSourceId, Instant.now());
            }
            runningDiagnoses.remove(dataSourceId);
        }
    }

    /**
     * Runs a read-only, non-landing diagnosis for any saved API ingestion task using its persisted endpoint, method,
     * query/body/signature, and response policy, without hardcoding specific paths.
     */
    public ResponseEntity<Map<String, Object>> diagnoseTask(Long taskId, ApiTaskDiagnoseRequest request) {
        if (taskRepository == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "API_TASK_DIAGNOSE_UNAVAILABLE: 任务仓储未初始化");
        }
        if (taskId == null || taskId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TASK_DIAGNOSE_ID_INVALID: 任务编号无效");
        }
        IngestionTask task = taskRepository
            .findById(taskId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "API_TASK_NOT_FOUND: 接入任务不存在"));
        if ("deleted".equalsIgnoreCase(text(task.getStatus()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TASK_DIAGNOSE_DELETED: 已删除的任务不支持诊断");
        }
        Map<String, Object> rawTaskSourceConfig = readTaskSourceConfigMap(task.getSourceConfig());
        if (!isApiTask(task, rawTaskSourceConfig)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TASK_DIAGNOSE_NOT_API: 仅 API 接入任务支持接口诊断");
        }
        UUID dataSourceId = task.getSourceDataSourceId();
        if (dataSourceId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "MANAGED_API_DATASOURCE_REQUIRED: 该 API 任务未关联受管数据源连接");
        }

        Instant startedAt = Instant.now();
        Instant last = lastTaskDiagnoseFinished.get(taskId);
        if (last != null && last.plus(DIAGNOSE_MIN_INTERVAL).isAfter(startedAt)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "API_DIAGNOSE_TOO_FREQUENT: 同一任务两次诊断至少间隔 5 秒");
        }
        if (!runningTaskDiagnoses.add(taskId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "API_DIAGNOSE_BUSY: 该任务正在诊断，请等本次完成");
        }

        String runId = UUID.randomUUID().toString();
        boolean freshLogin = request == null || !Boolean.FALSE.equals(request.freshLogin());
        String bodyOverride = request == null ? null : request.bodyTemplateOverride();
        String sigOverride = request == null ? null : request.opmBodySignatureOverride();
        boolean outboundAttempted = false;
        try {
            ConnectionTestRun run;
            MDC.put(ApiDiagnosticEventBuffer.RUN_ID_MDC_KEY, runId);
            try {
                run = runSavedApiTaskProbe(task, dataSourceId, rawTaskSourceConfig, freshLogin, bodyOverride, sigOverride);
            } finally {
                MDC.remove(ApiDiagnosticEventBuffer.RUN_ID_MDC_KEY);
            }
            outboundAttempted = run.outboundAttempted();
            List<ApiDiagnosticEventBuffer.Event> events = eventBuffer.forRun(runId);
            Map<String, Object> diagnosis = ApiConnectionDiagnosis.analyze(
                run.sourceConfig(),
                run.probeResource(),
                run.body(),
                events.stream().map(ApiDiagnosticEventBuffer.Event::message).toList()
            );
            Map<String, Object> test = new LinkedHashMap<>(run.body());
            test.remove("sampleRecords");
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("runId", runId);
            response.put("startedAt", startedAt.toString());
            response.put("freshLogin", freshLogin);
            response.put(
                "target",
                buildDiagnosisTarget(
                    task.getId(),
                    task.getName(),
                    dataSourceId,
                    run.connectionName(),
                    run.sourceConfig(),
                    run.probeResource(),
                    bodyOverride != null,
                    StringUtils.hasText(sigOverride)
                )
            );
            response.put("test", test);
            response.putAll(diagnosis);
            response.put("events", events);
            LOG.info(
                "event=api_task_diagnose_done task_id={} data_source_id={} run_id={} operator={} fresh_login={} verdict={} elapsed_ms={}",
                taskId,
                dataSourceId,
                runId,
                SecurityUtils.getCurrentUserLogin().orElse("-"),
                freshLogin,
                ((Map<?, ?>) diagnosis.get("verdict")).get("code"),
                Duration.between(startedAt, Instant.now()).toMillis()
            );
            return ResponseEntity.ok(response);
        } finally {
            if (outboundAttempted) {
                recordTaskDiagnoseFinished(taskId, Instant.now());
            }
            runningTaskDiagnoses.remove(taskId);
        }
    }

    private void recordTaskDiagnoseFinished(Long taskId, Instant finishedAt) {
        lastTaskDiagnoseFinished.put(taskId, finishedAt);
        if (lastTaskDiagnoseFinished.size() > 64) {
            Instant cutoff = finishedAt.minus(DIAGNOSE_MIN_INTERVAL);
            lastTaskDiagnoseFinished.entrySet().removeIf(entry -> entry.getValue().isBefore(cutoff));
        }
    }

    private Map<String, Object> buildDiagnosisTarget(
        Long taskId,
        String taskName,
        UUID dataSourceId,
        String connectionName,
        Map<String, Object> sourceConfig,
        Map<String, Object> probeResource,
        boolean overriddenBody,
        boolean overriddenSignature
    ) {
        Map<String, Object> target = new LinkedHashMap<>();
        if (taskId != null) {
            target.put("taskId", taskId);
        }
        if (StringUtils.hasText(taskName)) {
            target.put("taskName", taskName.trim());
        }
        if (dataSourceId != null) {
            target.put("dataSourceId", dataSourceId.toString());
        }
        if (StringUtils.hasText(connectionName)) {
            target.put("connectionName", connectionName.trim());
        }
        Map<String, Object> safeSource = safeMap(sourceConfig);
        Map<String, Object> safeResource = safeMap(probeResource);
        Map<String, Object> auth = safeMap(safeSource.get("auth"));
        String authProvider = text(auth.get("provider"));
        if (!StringUtils.hasText(authProvider)) {
            authProvider = text(safeSource.get("authProvider"));
        }
        target.put("authProvider", StringUtils.hasText(authProvider) ? authProvider : "none");
        target.put("isYonbipOpm", ApiConnectionDiagnosis.isYonbipOpm(safeSource, safeResource));
        String method = text(safeResource.get("method"));
        target.put("method", StringUtils.hasText(method) ? method.toUpperCase(Locale.ROOT) : "GET");
        String path = text(safeResource.get("path"));
        if (StringUtils.hasText(path)) {
            // Use resourcePath rather than path so the platform response sanitizer preserves API relative paths.
            target.put("resourcePath", path);
        }
        String recordPath = text(safeResource.get("recordPath"));
        if (StringUtils.hasText(recordPath)) {
            target.put("recordPath", recordPath);
        }
        Map<String, Object> landing = safeMap(safeResource.get("landing"));
        target.put("writeMode", landing.getOrDefault("writeMode", "append_dedup"));
        target.put("hasResponsePolicy", !safeMap(safeResource.get("responsePolicy")).isEmpty());
        target.put("hasTaskSignature", StringUtils.hasText(text(safeResource.get("opmBodySignature"))));
        if (!"GET".equalsIgnoreCase(String.valueOf(target.get("method")))) {
            Object bodyObj = safeResource.get("bodyTemplate");
            String bodyText = bodyObj instanceof String value ? value : "";
            target.put("bodyBytes", bodyText.getBytes(StandardCharsets.UTF_8).length);
            target.put("reqBodySha8", ApiConnectionDiagnosis.sha8(bodyText));
        }
        if (overriddenBody) {
            target.put("overriddenBody", true);
        }
        if (overriddenSignature) {
            target.put("overriddenSignature", true);
        }
        return target;
    }

    private Map<String, Object> readTaskSourceConfigMap(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || !node.isObject()) {
            return Map.of();
        }
        return objectMapper.convertValue(node, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    private boolean isApiTask(IngestionTask task, Map<String, Object> sourceConfig) {
        if (ApiConnectorTypes.isApiSourceType(task.getSourceType())) {
            return true;
        }
        String connectorType = text(sourceConfig.get("connectorType"));
        String sourceCategory = text(sourceConfig.get("sourceCategory"));
        return "api".equalsIgnoreCase(connectorType) || "api".equalsIgnoreCase(sourceCategory);
    }

    private ConnectionTestRun runSavedApiTaskProbe(
        IngestionTask task,
        UUID dataSourceId,
        Map<String, Object> rawTaskSourceConfig,
        boolean freshLogin,
        String bodyOverride,
        String sigOverride
    ) {
        Instant startedAt = Instant.now();
        String loggedMethod = "-";
        String loggedPath = "-";
        Map<String, Object> sourceConfig = null;
        Map<String, Object> probeResource = null;
        String connectionName = null;
        boolean outboundAttempted = false;
        String previousDataSourceMdc = MDC.get(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY);
        MDC.put(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY, dataSourceId.toString());
        try {
            com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ApiConnectionInfo apiInfo = sourceResolver.resolveApiInfo(dataSourceId);
            connectionName = apiInfo == null ? null : apiInfo.name();
            sourceConfig = buildNormalizedSourceConfig(apiInfo, dataSourceId, task.getName());
            probeResource = buildSavedTaskProbeResource(task, rawTaskSourceConfig, sourceConfig, bodyOverride, sigOverride);
            if (freshLogin) {
                apiHttpEngine.evictCachedTokens(sourceConfig);
            }
            loggedMethod = String.valueOf(probeResource.getOrDefault("method", "GET"));
            loggedPath = stripQuery(text(probeResource.get("path")));
            String authProvider = text(safeMap(sourceConfig.get("auth")).get("provider"));
            if (!StringUtils.hasText(authProvider)) {
                authProvider = text(sourceConfig.get("authProvider"));
            }
            LOG.info(
                "event=api_connection_test_start data_source_id={} task_id={} auth={} method={} path={} has_response_policy={} write_mode={}",
                dataSourceId,
                task.getId(),
                StringUtils.hasText(authProvider) ? authProvider : "none",
                loggedMethod,
                loggedPath,
                probeResource.containsKey("responsePolicy"),
                safeMap(probeResource.get("landing")).getOrDefault("writeMode", "append_dedup")
            );
            ExecutionPlan plan = buildConnectionTestPlan(sourceConfig, probeResource);
            outboundAttempted = true;
            List<ApiHttpEngine.ApiHttpResult> results = apiHttpEngine.execute(plan);
            Map<String, Object> body = successResponse(results, probeResource, startedAt);
            LOG.info(
                "event=api_connection_test_ok data_source_id={} task_id={} method={} path={} connected={} http_status={} preview_status={} sample_count={} elapsed_ms={}",
                dataSourceId,
                task.getId(),
                loggedMethod,
                loggedPath,
                body.get("connected"),
                body.get("httpStatus"),
                body.get("previewStatus"),
                body.get("sampleCount"),
                body.get("elapsedMs")
            );
            return new ConnectionTestRun(body, sourceConfig, probeResource, connectionName, outboundAttempted, null);
        } catch (ResponseStatusException ex) {
            LOG.warn(
                "event=api_connection_test_rejected data_source_id={} task_id={} method={} path={} http_status={} reason={}",
                dataSourceId,
                task.getId(),
                loggedMethod,
                loggedPath,
                ex.getStatusCode().value(),
                ex.getReason()
            );
            throw ex;
        } catch (ApiHttpException ex) {
            Map<String, Object> response = handleApiHttpException(ex, startedAt);
            logConnectionTestFailure(dataSourceId, task.getId(), loggedMethod, loggedPath, response);
            return new ConnectionTestRun(response, sourceConfig, probeResource, connectionName, outboundAttempted, null);
        } catch (IllegalArgumentException ex) {
            LOG.warn(
                "event=api_connection_test_bad_request data_source_id={} task_id={} method={} path={} message={}",
                dataSourceId,
                task.getId(),
                loggedMethod,
                loggedPath,
                ex.getMessage()
            );
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        } catch (IllegalStateException | RestClientException ex) {
            Map<String, Object> response = failureResponse(null, ex.getMessage(), null, startedAt);
            logConnectionTestFailure(dataSourceId, task.getId(), loggedMethod, loggedPath, response);
            return new ConnectionTestRun(response, sourceConfig, probeResource, connectionName, outboundAttempted, null);
        } finally {
            if (previousDataSourceMdc == null) {
                MDC.remove(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY);
            } else {
                MDC.put(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY, previousDataSourceMdc);
            }
        }
    }

    private Map<String, Object> buildSavedTaskProbeResource(
        IngestionTask task,
        Map<String, Object> rawTaskSourceConfig,
        Map<String, Object> sourceConfig,
        String bodyOverride,
        String sigOverride
    ) {
        Map<String, Object> stripped = ApiSourceConfigNormalizer.stripConnectionOwnedConfig(rawTaskSourceConfig);
        Map<String, Object> normalizedTask = ApiSourceConfigNormalizer.normalize(stripped, task.getSourceDataSourceId(), task.getName());
        Map<String, Object> saved = firstConfiguredResource(normalizedTask);
        if (saved.isEmpty()) {
            saved = firstConfiguredResource(sourceConfig);
        }
        Map<String, Object> resource = new LinkedHashMap<>(saved);
        String resolvedPath = text(resource.get("path"));
        if (!StringUtils.hasText(resolvedPath)) {
            resolvedPath = text(resource.get("resourcePath"));
        }
        if (!StringUtils.hasText(resolvedPath)) {
            resolvedPath = text(sourceConfig.get("path"));
        }
        if (!StringUtils.hasText(resolvedPath)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TASK_DIAGNOSE_PATH_MISSING: 该任务未配置 API 接口路径");
        }
        validateRelativeResourcePath(resolvedPath);
        resource.put("path", resolvedPath);
        resource.remove("resourcePath");

        String rawMethod = text(resource.get("method"));
        String method = StringUtils.hasText(rawMethod) ? rawMethod.toUpperCase(Locale.ROOT) : "GET";
        if (!TASK_DIAGNOSE_ALLOWED_METHODS.contains(method)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TASK_DIAGNOSE_METHOD_FORBIDDEN: 仅支持 GET/POST/PUT/PATCH 任务诊断");
        }
        resource.put("method", method);

        if (bodyOverride != null) {
            if ("GET".equals(method)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_BODY_INVALID: GET 接口不支持覆盖请求体");
            }
            if (bodyOverride.getBytes(StandardCharsets.UTF_8).length > CONNECTION_TEST_MAX_BODY_BYTES) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_BODY_INVALID: bodyTemplate 长度超出限制");
            }
            if (bodyOverride.contains("{{")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_BODY_INVALID: 诊断请求体禁止包含模板占位符");
            }
            resource.put("bodyTemplate", bodyOverride);
        }
        if (sigOverride != null) {
            String trimmedSig = sigOverride.trim();
            if (!trimmedSig.isEmpty()) {
                if (!"POST".equals(method) || !(resource.get("bodyTemplate") instanceof String)
                    || !OPM_SIGNATURE.matcher(trimmedSig).matches()) {
                    throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "API_TEST_SIGNATURE_INVALID: OPM 签名必须为 64 位十六进制字符串，且仅适用于带文本请求体的 POST 接口"
                    );
                }
                resource.put("opmBodySignature", trimmedSig);
            }
        }
        if (!"incremental".equalsIgnoreCase(text(task.getSyncMode()))) {
            resource.remove("cursor");
        }
        resource.putIfAbsent("resourceId", "task_" + task.getId());
        Map<String, Object> pagination = new LinkedHashMap<>(safeMap(resource.get("pagination")));
        pagination.put("maxPages", 1);
        resource.put("pagination", pagination);
        return resource;
    }

    private Map<String, Object> handleApiHttpException(ApiHttpException ex, Instant startedAt) {
        if ("API_RUNTIME_RESPONSE_TOO_LARGE".equals(ex.getCode())) {
            Map<String, Object> response = baseResponse(startedAt);
            response.put("previewStatus", "response_limit");
            response.put("errorCode", ex.getCode());
            response.put("message", "接口已返回响应，超过预览容量，未验证完整样本或鉴权结果。");
            return response;
        }
        if ("API_RUNTIME_NETWORK".equals(ex.getCode()) && ex.getCause() instanceof SocketTimeoutException) {
            Map<String, Object> response = baseResponse(startedAt);
            response.put("previewStatus", "timeout");
            response.put("errorCode", ex.getCode());
            response.put("message", "连接或读取响应在 5 秒内未完成，本次未取得样本。");
            return response;
        }
        Integer status = ex.getStatusCode();
        if (status != null && status >= 200 && status < 300
            && ("API_RUNTIME_RESPONSE_PARSE".equals(ex.getCode()) || "API_RUNTIME_BUSINESS_ERROR".equals(ex.getCode()))) {
            Map<String, Object> response = baseResponse(startedAt);
            response.put("connected", true);
            response.put("httpStatus", status);
            response.put("previewStatus", "invalid_sample");
            response.put("errorCode", ex.getCode());
            response.put("message", ex.getMessage());
            return response;
        }
        return failureResponse(ex.getCode(), ex.getMessage(), ex.getStatusCode(), startedAt);
    }

    private void recordDiagnoseFinished(UUID dataSourceId, Instant finishedAt) {
        lastDiagnoseFinished.put(dataSourceId, finishedAt);
        if (lastDiagnoseFinished.size() > 64) {
            Instant cutoff = finishedAt.minus(DIAGNOSE_MIN_INTERVAL);
            lastDiagnoseFinished.entrySet().removeIf(entry -> entry.getValue().isBefore(cutoff));
        }
    }

    /** Recent sanitized API diagnostic lines kept in memory by this ingestion instance, oldest first. */
    @GetMapping("/diagnostic-events")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<Map<String, Object>> diagnosticEvents(
        @RequestParam(defaultValue = "200") int limit,
        @RequestParam(required = false) UUID dataSourceId
    ) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("capacity", ApiDiagnosticEventBuffer.CAPACITY);
        response.put("instanceStartedAt", eventBuffer.startedAt().toString());
        if (dataSourceId != null) {
            response.put("dataSourceId", dataSourceId.toString());
            response.put("events", eventBuffer.recentForDataSource(dataSourceId.toString(), limit));
        } else {
            response.put("events", eventBuffer.recent(limit));
        }
        return ResponseEntity.ok(response);
    }

    /** Build revision and diagnostic capabilities of the running ingestion image. */
    @GetMapping("/diagnostic-info")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<Map<String, Object>> diagnosticInfo() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("sourceRevision", envOrUnknown("DTS_SOURCE_REVISION"));
        response.put("buildTimestamp", envOrUnknown("DTS_BUILD_TIMESTAMP"));
        response.put("instanceStartedAt", eventBuffer.startedAt().toString());
        response.put("eventBufferCapacity", ApiDiagnosticEventBuffer.CAPACITY);
        response.put("capabilities", List.of("diagnostic_log", "sig_source", "req_body_sha8", "connection_diagnosis", "task_diagnosis"));
        return ResponseEntity.ok(response);
    }

    private static String envOrUnknown(String name) {
        String value = System.getenv(name);
        return StringUtils.hasText(value) ? value.trim() : "unknown";
    }

    /** Connection test result plus the resolved configuration a diagnosis needs (null when resolution failed). */
    private record ConnectionTestRun(
        Map<String, Object> body,
        Map<String, Object> sourceConfig,
        Map<String, Object> probeResource,
        String connectionName,
        boolean outboundAttempted,
        String configRejectionReason
    ) {}

    private ConnectionTestRun runConnectionTest(ApiConnectionTestRequest request, boolean freshLogin) {
        return runConnectionTest(request, freshLogin, false);
    }

    private ConnectionTestRun runConnectionTest(ApiConnectionTestRequest request, boolean freshLogin, boolean diagnosisMode) {
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求不能为空");
        }
        validateManagedConnectionTestRequest(request);
        Map<String, Object> requested = sanitizeProbeResource(request.resource());
        Instant startedAt = Instant.now();
        String loggedMethod = "-";
        String loggedPath = "-";
        Map<String, Object> sourceConfig = null;
        Map<String, Object> probeResource = null;
        String connectionName = null;
        boolean outboundAttempted = false;
        String previousDataSourceMdc = MDC.get(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY);
        MDC.put(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY, request.dataSourceId().toString());
        try {
            com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ApiConnectionInfo apiInfo = sourceResolver.resolveApiInfo(
                request.dataSourceId()
            );
            connectionName = apiInfo == null ? null : apiInfo.name();
            sourceConfig = buildNormalizedSourceConfig(apiInfo, request.dataSourceId(), "connection_test");
            try {
                probeResource = probeResource(sourceConfig, requested);
            } catch (ResponseStatusException ex) {
                if (diagnosisMode
                    && ex.getReason() != null
                    && ex.getReason().startsWith("API_TEST_POST_NOT_READ_ONLY")
                    && "POST".equals(requested.get("method"))
                    && OPM_READ_QUERIES.contains(requested.get("path"))) {
                    Map<String, Object> rejectedBody = failureResponse("CONFIG_NOT_OPM_CONNECTION", ex.getReason(), null, startedAt);
                    return new ConnectionTestRun(rejectedBody, sourceConfig, requested, connectionName, false, ex.getReason());
                }
                throw ex;
            }
            if (freshLogin) {
                apiHttpEngine.evictCachedTokens(sourceConfig);
            }
            loggedMethod = String.valueOf(probeResource.getOrDefault("method", "GET"));
            loggedPath = stripQuery(text(probeResource.get("path")));
            String authProvider = text(safeMap(sourceConfig.get("auth")).get("provider"));
            if (!StringUtils.hasText(authProvider)) {
                authProvider = text(sourceConfig.get("authProvider"));
            }
            LOG.info(
                "event=api_connection_test_start data_source_id={} auth={} method={} path={} has_response_policy={} write_mode={}",
                request.dataSourceId(),
                StringUtils.hasText(authProvider) ? authProvider : "none",
                loggedMethod,
                loggedPath,
                probeResource.containsKey("responsePolicy"),
                safeMap(probeResource.get("landing")).getOrDefault("writeMode", "append_dedup")
            );
            ExecutionPlan plan = buildConnectionTestPlan(sourceConfig, probeResource);
            outboundAttempted = true;
            List<ApiHttpEngine.ApiHttpResult> results = apiHttpEngine.execute(plan);
            Map<String, Object> body = successResponse(results, probeResource, startedAt);
            LOG.info(
                "event=api_connection_test_ok data_source_id={} method={} path={} connected={} http_status={} preview_status={} sample_count={} elapsed_ms={}",
                request.dataSourceId(),
                loggedMethod,
                loggedPath,
                body.get("connected"),
                body.get("httpStatus"),
                body.get("previewStatus"),
                body.get("sampleCount"),
                body.get("elapsedMs")
            );
            return new ConnectionTestRun(body, sourceConfig, probeResource, connectionName, outboundAttempted, null);
        } catch (ResponseStatusException ex) {
            LOG.warn(
                "event=api_connection_test_rejected data_source_id={} method={} path={} http_status={} reason={}",
                request.dataSourceId(),
                loggedMethod,
                loggedPath,
                ex.getStatusCode().value(),
                ex.getReason()
            );
            throw ex;
        } catch (ApiHttpException ex) {
            Map<String, Object> response = handleApiHttpException(ex, startedAt);
            logConnectionTestFailure(request.dataSourceId(), loggedMethod, loggedPath, response);
            return new ConnectionTestRun(response, sourceConfig, probeResource, connectionName, outboundAttempted, null);
        } catch (IllegalArgumentException ex) {
            LOG.warn(
                "event=api_connection_test_bad_request data_source_id={} method={} path={} message={}",
                request.dataSourceId(),
                loggedMethod,
                loggedPath,
                ex.getMessage()
            );
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        } catch (IllegalStateException | RestClientException ex) {
            Map<String, Object> response = failureResponse(null, ex.getMessage(), null, startedAt);
            logConnectionTestFailure(request.dataSourceId(), loggedMethod, loggedPath, response);
            return new ConnectionTestRun(response, sourceConfig, probeResource, connectionName, outboundAttempted, null);
        } finally {
            if (previousDataSourceMdc == null) {
                MDC.remove(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY);
            } else {
                MDC.put(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY, previousDataSourceMdc);
            }
        }
    }

    private void logConnectionTestFailure(UUID dataSourceId, String method, String path, Map<String, Object> response) {
        logConnectionTestFailure(dataSourceId, null, method, path, response);
    }

    private void logConnectionTestFailure(UUID dataSourceId, Long taskId, String method, String path, Map<String, Object> response) {
        if (taskId != null) {
            LOG.warn(
                "event=api_connection_test_failed data_source_id={} task_id={} method={} path={} connected={} http_status={} preview_status={} error_code={} elapsed_ms={} message={}",
                dataSourceId,
                taskId,
                method,
                path,
                response.get("connected"),
                response.get("httpStatus"),
                response.get("previewStatus"),
                response.get("errorCode"),
                response.get("elapsedMs"),
                response.get("message")
            );
            return;
        }
        LOG.warn(
            "event=api_connection_test_failed data_source_id={} method={} path={} connected={} http_status={} preview_status={} error_code={} elapsed_ms={} message={}",
            dataSourceId,
            method,
            path,
            response.get("connected"),
            response.get("httpStatus"),
            response.get("previewStatus"),
            response.get("errorCode"),
            response.get("elapsedMs"),
            response.get("message")
        );
    }

    private String stripQuery(String path) {
        if (!StringUtils.hasText(path)) {
            return "-";
        }
        int q = path.indexOf('?');
        return q >= 0 ? path.substring(0, q) : path;
    }

    private ExecutionPlan buildConnectionTestPlan(
        Map<String, Object> sourceConfig,
        Map<String, Object> probeResource
    ) {
        Map<String, Object> planSourceConfig = new LinkedHashMap<>(sourceConfig);
        planSourceConfig.put("requestPolicy", connectionTestPolicy(planSourceConfig, probeResource));
        planSourceConfig.put("retryPolicy", Map.of("maxRetries", 0));
        planSourceConfig.put("resources", List.of(probeResource));
        return new ExecutionPlan(
            "api-http",
            ApiConnectorTypes.CONNECTOR_TYPE,
            ApiSourceContracts.CONTRACT_VERSION,
            null,
            Map.of("sourceConfig", planSourceConfig),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "connection_test"),
            Map.of("engine", "api-http", "probe", "true")
        );
    }

    private Map<String, Object> buildNormalizedSourceConfig(
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ApiConnectionInfo apiInfo,
        UUID dataSourceId,
        String fallbackName
    ) {
        Map<String, Object> sourceConfig = sourceConfig(apiInfo);
        sourceConfig.put("sourceDataSourceId", dataSourceId.toString());
        return ApiSourceConfigNormalizer.normalize(sourceConfig, dataSourceId, StringUtils.hasText(fallbackName) ? fallbackName : "connection_test");
    }

    private Map<String, Object> sourceConfig(
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ApiConnectionInfo apiInfo
    ) {
        Map<String, Object> sourceConfig = new LinkedHashMap<>(safeMap(apiInfo.props()));
        if (StringUtils.hasText(apiInfo.baseUrl())) {
            sourceConfig.put("baseUrl", apiInfo.baseUrl());
        }
        sourceConfig.put("authProvider", apiInfo.authProvider());
        if (!safeMap(apiInfo.authConfig()).isEmpty()) {
            sourceConfig.put("auth", safeMap(apiInfo.authConfig()));
        }
        if (!safeMap(apiInfo.defaultHeaders()).isEmpty()) {
            sourceConfig.put("defaultHeaders", safeMap(apiInfo.defaultHeaders()));
        }
        if (!safeMap(apiInfo.secrets()).isEmpty()) {
            sourceConfig.put("secrets", safeMap(apiInfo.secrets()));
        }
        return sourceConfig;
    }

    private Map<String, Object> probeResource(Map<String, Object> sourceConfig, Map<String, Object> requested) {
        Map<String, Object> saved = requested.isEmpty() ? firstConfiguredResource(sourceConfig) : Map.of();
        Map<String, Object> resource = requested;
        if (!saved.isEmpty()) {
            Map<String, Object> previewFields = new LinkedHashMap<>(saved);
            previewFields.keySet().retainAll(CONNECTION_TEST_RESOURCE_KEYS);
            resource = sanitizeProbeResource(previewFields);
            if (saved.get("headers") instanceof Map<?, ?> headers && "GET".equals(resource.get("method"))) {
                resource.put("headers", headers);
            }
        }
        if (!StringUtils.hasText(text(resource.get("path")))) {
            String path = text(sourceConfig.get("path"));
            resource.put("path", StringUtils.hasText(path) ? path : "/");
        }
        validateRelativeResourcePath(text(resource.get("path")));
        resource.putIfAbsent("method", "GET");
        if ("POST".equals(resource.get("method"))
            && (!OPM_READ_QUERIES.contains(resource.get("path")) || !isManagedOpmConnection(sourceConfig))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "API_TEST_POST_NOT_READ_ONLY: POST 预览仅开放已登记的用友只读查询（预算执行明细、项目档案、PBS）");
        }
        resource.putIfAbsent("resourceId", "connection_test");
        Map<String, Object> pagination = new LinkedHashMap<>(safeMap(resource.get("pagination")));
        try {
            ApiSnapshotConfig.resolve(Map.of(
                "resource", resource, "requestPolicy", safeMap(sourceConfig.get("requestPolicy"))
            ), "full_refresh");
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_SNAPSHOT_INVALID: " + ex.getMessage(), ex);
        }
        pagination.put("maxPages", 1);
        resource.put("pagination", pagination);
        return resource;
    }

    private boolean isManagedOpmConnection(Map<String, Object> sourceConfig) {
        Map<String, Object> auth = new LinkedHashMap<>(safeMap(sourceConfig.get("auth")));
        safeMap(auth.get("config")).forEach(auth::putIfAbsent);
        String loginUrl = text(auth.get("loginUrl"));
        if (!"jwtLogin".equalsIgnoreCase(text(auth.getOrDefault("provider", sourceConfig.get("authProvider"))))
            || !"POST".equalsIgnoreCase(text(auth.getOrDefault("loginMethod", "POST"))) || !StringUtils.hasText(loginUrl)) {
            return false;
        }
        // Query values may contain managed-secret placeholders. Only the login endpoint identifies OPM here.
        String loginEndpoint = loginUrl.split("\\?", 2)[0];
        String baseUrl = text(sourceConfig.get("baseUrl"));
        if (!StringUtils.hasText(baseUrl)) {
            return false;
        }
        URI base;
        URI login;
        try {
            base = new URI(baseUrl);
            login = new URI(loginEndpoint);
        } catch (java.net.URISyntaxException ex) {
            return false;
        }
        if (!("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))
            || base.getHost() == null || base.getRawQuery() != null || base.getRawFragment() != null || base.getRawUserInfo() != null) {
            return false;
        }
        if (loginEndpoint.equals(OPM_TOKEN_PATH) || loginEndpoint.equals(OPM_TOKEN_PATH.substring(1))) {
            return true;
        }
        if (!login.isAbsolute() || login.getRawUserInfo() != null || login.getRawFragment() != null
            || !base.getScheme().equalsIgnoreCase(login.getScheme()) || !base.getHost().equalsIgnoreCase(login.getHost())
            || httpPort(base) != httpPort(login)) {
            return false;
        }
        String prefix = base.getRawPath().replaceFirst("/$", "");
        return OPM_TOKEN_PATH.equals(login.getRawPath()) || (prefix + OPM_TOKEN_PATH).equals(login.getRawPath());
    }

    private static int httpPort(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private Map<String, Object> firstConfiguredResource(Map<String, Object> props) {
        Map<String, Object> resource = safeMap(props.get("resource"));
        if (!resource.isEmpty()) {
            return resource;
        }
        Object resources = props.get("resources");
        if (resources instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                resource = safeMap(item);
                if (!resource.isEmpty()) {
                    return resource;
                }
            }
        }
        return Map.of();
    }

    private Map<String, Object> connectionTestPolicy(Map<String, Object> sourceConfig, Map<String, Object> resource) {
        Map<String, Object> policy = new LinkedHashMap<>(safeMap(sourceConfig.get("requestPolicy")));
        policy.put("connectTimeoutMillis", CONNECTION_TEST_TIMEOUT_MILLIS);
        policy.put("readTimeoutMillis", CONNECTION_TEST_TIMEOUT_MILLIS);
        policy.put("maxResponseBytes", CONNECTION_TEST_MAX_RESPONSE_BYTES);
        if (!"GET".equalsIgnoreCase(text(resource.get("method")))) {
            policy.put("followRedirects", false);
        }
        return policy;
    }

    private void validateManagedConnectionTestRequest(ApiConnectionTestRequest request) {
        if (request.dataSourceId() == null) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "MANAGED_API_DATASOURCE_REQUIRED: API 连通测试只接受已保存的数据源 dataSourceId"
            );
        }
        if (!safeMap(request.sourceConfig()).isEmpty()
            || !safeMap(request.secrets()).isEmpty()
            || !safeMap(request.requestPolicy()).isEmpty()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "API_TEST_OVERRIDE_FORBIDDEN: 禁止覆盖 sourceConfig、secrets 或 requestPolicy"
            );
        }
    }

    private Map<String, Object> sanitizeProbeResource(Map<String, Object> requested) {
        Map<String, Object> raw = safeMap(requested);
        if (raw.isEmpty()) {
            return new LinkedHashMap<>();
        }
        for (String key : raw.keySet()) {
            if (!CONNECTION_TEST_RESOURCE_KEYS.contains(key)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "API_TEST_RESOURCE_FIELD_FORBIDDEN: " + key
                );
            }
        }
        rejectForbiddenOverrides(raw);

        Map<String, Object> sanitized = new LinkedHashMap<>(raw);
        String path = text(raw.get("path"));
        String resourcePath = text(raw.get("resourcePath"));
        if (StringUtils.hasText(path) && StringUtils.hasText(resourcePath) && !path.equals(resourcePath)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_RESOURCE_PATH_CONFLICT");
        }
        String resolvedPath = StringUtils.hasText(path) ? path : resourcePath;
        if (StringUtils.hasText(resolvedPath)) {
            validateRelativeResourcePath(resolvedPath);
            sanitized.put("path", resolvedPath);
        }
        sanitized.remove("resourcePath");

        String method = text(raw.get("method"));
        String normalizedMethod = StringUtils.hasText(method) ? method.trim().toUpperCase(java.util.Locale.ROOT) : "GET";
        if (!"GET".equals(normalizedMethod) && !"POST".equals(normalizedMethod)) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "API_TEST_METHOD_FORBIDDEN: 连通测试与样本预览仅允许 GET 或 POST"
            );
        }
        if (raw.containsKey("bodyTemplate")) {
            Object rawBody = raw.get("bodyTemplate");
            if (rawBody != null) {
                if (!(rawBody instanceof String bodyText)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_BODY_INVALID: bodyTemplate 必须是文本");
                }
                if (!"POST".equals(normalizedMethod)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_BODY_INVALID: 仅 POST 预览支持 bodyTemplate");
                }
                if (bodyText.getBytes(StandardCharsets.UTF_8).length > CONNECTION_TEST_MAX_BODY_BYTES) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_BODY_INVALID: bodyTemplate 长度超出限制");
                }
                if (bodyText.contains("{{")) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_BODY_INVALID: 预览请求体禁止包含模板占位符");
                }
            }
        }
        if (raw.containsKey("responsePolicy") && raw.get("responsePolicy") != null && !(raw.get("responsePolicy") instanceof Map<?, ?>)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_RESPONSE_POLICY_INVALID: responsePolicy 必须是对象");
        }
        if ((raw.containsKey("landing") && !(raw.get("landing") instanceof Map<?, ?>))
            || (raw.containsKey("pagination") && !(raw.get("pagination") instanceof Map<?, ?>))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_RESOURCE_INVALID: landing 和 pagination 必须是对象");
        }
        if (raw.containsKey("opmBodySignature") && (!"POST".equals(normalizedMethod) || !(raw.get("bodyTemplate") instanceof String)
            || !(raw.get("opmBodySignature") instanceof String signature) || !OPM_SIGNATURE.matcher(signature).matches())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "API_TEST_SIGNATURE_INVALID: OPM 签名必须为 64 位十六进制字符串，并与 POST 请求体原文一同提交");
        }
        sanitized.put("method", normalizedMethod);
        return sanitized;
    }

    private void validateRelativeResourcePath(String path) {
        String value = path.trim();
        if (!value.startsWith("/")
            || value.startsWith("//")
            || value.contains("://")
            || value.contains("\\")
            || CONTROL_CHARACTER.matcher(value).find()) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "API_TEST_RESOURCE_PATH_INVALID: resource path 必须是严格相对路径"
            );
        }
    }

    private void rejectForbiddenOverrides(Object value) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = entry.getKey() == null
                    ? ""
                    : String.valueOf(entry.getKey()).replace("_", "").replace("-", "").toLowerCase(java.util.Locale.ROOT);
                if (FORBIDDEN_OVERRIDE_KEYS.contains(key)) {
                    throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "API_TEST_NETWORK_OVERRIDE_FORBIDDEN: " + entry.getKey()
                    );
                }
                rejectForbiddenOverrides(entry.getValue());
            }
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            iterable.forEach(this::rejectForbiddenOverrides);
        }
    }

    private Map<String, Object> successResponse(
        List<ApiHttpEngine.ApiHttpResult> results,
        Map<String, Object> probeResource,
        Instant startedAt
    ) {
        int sampleCount = results == null ? 0 : results.stream().mapToInt(result -> result.records().size()).sum();
        Integer httpStatus = results == null || results.isEmpty() ? null : results.get(0).statusCode();
        List<Object> sampleRecords = results == null
            ? List.of()
            : results.stream().flatMap(result -> result.records().stream()).limit(5).map(record -> (Object) record).toList();
        Map<String, Object> response = baseResponse(startedAt);
        Map<String, Object> landing = safeMap(probeResource.get("landing"));
        if ("replace_snapshot".equals(landing.get("writeMode"))) {
            ApiHttpEngine.ApiHttpResult page = results == null || results.size() != 1 ? null : results.getFirst();
            String issue = null;
            if (page == null || page.statusCode() != 200 || page.declaredTotal() == null || page.declaredTotal() != sampleCount) {
                issue = "快照需要单页 HTTP 200 响应，且实际记录数必须与源端声明的总数一致。";
            } else if (sampleCount == 0 && !Boolean.TRUE.equals(landing.get("allowEmptySnapshot"))) {
                issue = "当前任务禁止用空快照覆盖目标表。";
            } else if (page.records().stream().anyMatch(record -> record == null || !record.isObject())) {
                issue = "快照中的每条记录都必须是 JSON 对象。";
            }
            if (issue != null) {
                response.put("previewStatus", "snapshot_incomplete");
                response.put("message", issue);
            }
        }
        response.put("connected", true);
        if (httpStatus != null) {
            response.put("httpStatus", httpStatus);
        }
        response.put("authOk", true);
        response.put("sampleCount", sampleCount);
        response.put("recordPathResolved", StringUtils.hasText(text(probeResource.get("recordPath"))));
        if (!sampleRecords.isEmpty()) {
            response.put("sampleRecords", sampleRecords);
        }
        return response;
    }

    private Map<String, Object> failureResponse(String code, String message, Integer httpStatus, Instant startedAt) {
        String marker = StringUtils.hasText(code) ? code + " " + message : message;
        String category = ExecutionFailureClassifier.classify(marker);
        Map<String, Object> response = baseResponse(startedAt);
        response.put("connected", false);
        if (httpStatus != null) {
            response.put("httpStatus", httpStatus);
        }
        response.put("authOk", !ExecutionFailureClassifier.CATEGORY_PERMISSION.equals(category));
        response.put("sampleCount", 0);
        response.put("recordPathResolved", false);
        if (StringUtils.hasText(code)) {
            response.put("errorCode", code);
        }
        if (StringUtils.hasText(message)) {
            response.put("message", message);
        }
        response.put("failureCategory", category);
        response.put("advice", "API_RUNTIME_BLOCKED_URL".equals(code)
            ? "请核对 API 的协议、主机和端口。访问内网时请使用托管连接的同源地址。若现场设置了目标名单，请核实主机和端口已登记。"
            : ExecutionFailureClassifier.advice(category));
        return response;
    }

    private Map<String, Object> baseResponse(Instant startedAt) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("elapsedMs", Duration.between(startedAt, Instant.now()).toMillis());
        return response;
    }

    private Map<String, Object> safeMap(Map<String, Object> value) {
        return value == null ? Map.of() : value;
    }

    private Map<String, Object> safeMap(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null) {
                result.put(String.valueOf(key), item);
            }
        });
        return result;
    }

    private String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }
}
