package com.yuzhi.dts.ingestion.service.etl;

import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import com.yuzhi.dts.ingestion.service.security.IngestionSensitiveConfigSupport;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

@Component
public class AirflowClient {

    private static final Logger LOG = LoggerFactory.getLogger(AirflowClient.class);

    /** Circuit breaker: consecutive failure count before tripping. */
    private static final int CIRCUIT_BREAKER_THRESHOLD = 5;
    /** Circuit breaker: how long to stay open (fast-fail) before retrying. */
    private static final Duration CIRCUIT_BREAKER_COOLDOWN = Duration.ofSeconds(30);

    private final RestTemplate restTemplate;
    private final AirflowProperties properties;
    private final IngestionSettingsService settingsService;

    // Simple circuit breaker state (atomic for thread safety)
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicLong circuitOpenUntil = new AtomicLong(0L);

    public AirflowClient(RestTemplateBuilder builder, AirflowProperties properties, IngestionSettingsService settingsService) {
        this.restTemplate = builder.setConnectTimeout(Duration.ofSeconds(10)).setReadTimeout(Duration.ofSeconds(30)).build();
        this.properties = properties;
        this.settingsService = settingsService;
    }

    private boolean isCircuitOpen() {
        int failures = consecutiveFailures.get();
        if (failures < CIRCUIT_BREAKER_THRESHOLD) {
            return false;
        }
        if (System.currentTimeMillis() >= circuitOpenUntil.get()) {
            // Cooldown expired — allow one probe request (half-open)
            consecutiveFailures.compareAndSet(failures, CIRCUIT_BREAKER_THRESHOLD - 1);
            return false;
        }
        return true;
    }

    private void recordSuccess() {
        consecutiveFailures.set(0);
        circuitOpenUntil.set(0L);
    }

    private void recordFailure() {
        int current = consecutiveFailures.incrementAndGet();
        if (current >= CIRCUIT_BREAKER_THRESHOLD) {
            circuitOpenUntil.set(System.currentTimeMillis() + CIRCUIT_BREAKER_COOLDOWN.toMillis());
            LOG.warn("[airflow-circuit] circuit OPEN — {} consecutive failures, cooling down for {}s",
                current, CIRCUIT_BREAKER_COOLDOWN.toSeconds());
        }
    }

    public TriggerResult triggerDag(String dagId, Map<String, Object> payload) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl()) || !StringUtils.hasText(dagId)) {
            return new TriggerResult(false, 0, "Airflow 未启用或缺少 DAG", null);
        }
        if (isCircuitOpen()) {
            return new TriggerResult(false, -1, "Airflow 熔断中，请稍后重试", null);
        }
        URI uri = buildUri(settings, "/dags/" + dagId + "/dagRuns", null);
        try {
            HttpHeaders headers = defaultHeaders(settings);
            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(payload, headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.POST, entity, Map.class);
            recordSuccess();
            return new TriggerResult(true, response.getStatusCode().value(), null, response.getBody());
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow dag trigger failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
            // 4xx errors are Airflow-side issues, not connectivity — don't count toward circuit breaker
            if (ex.getStatusCode().is5xxServerError()) {
                recordFailure();
            }
            return new TriggerResult(false, ex.getStatusCode().value(), "Airflow DAG 触发失败", null);
        } catch (Exception ex) {
            LOG.warn("Airflow dag trigger error: {}", sanitized(ex.getMessage()));
            recordFailure();
            return new TriggerResult(false, -1, "Airflow DAG 触发调用失败", null);
        }
    }

    public Optional<Map<String, Object>> listDags(int limit) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl())) {
            return Optional.empty();
        }
        int safeLimit = Math.max(1, Math.min(limit, 200));
        URI uri = buildUri(settings, "/dags", Map.of("limit", safeLimit, "order_by", "dag_id"));
        try {
            HttpHeaders headers = defaultHeaders(settings);
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, entity, Map.class);
            return Optional.ofNullable(response.getBody());
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow dag list failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
        } catch (Exception ex) {
            LOG.warn("Airflow dag list error: {}", sanitized(ex.getMessage()));
        }
        return Optional.empty();
    }

    public boolean deleteDag(String dagId) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl()) || !StringUtils.hasText(dagId)) {
            return false;
        }
        URI uri = buildUri(settings, "/dags/" + dagId, null);
        try {
            HttpHeaders headers = deleteHeaders(settings);
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Void> response = restTemplate.exchange(uri, HttpMethod.DELETE, entity, Void.class);
            return response.getStatusCode().is2xxSuccessful();
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().value() == 404) {
                return false;
            }
            LOG.warn("Airflow DAG delete failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
            throw new IllegalStateException("AIRFLOW_DAG_DELETE_HTTP_FAILED: status=" + ex.getStatusCode().value());
        } catch (Exception ex) {
            LOG.warn("Airflow DAG delete failed detail={}", sanitized(ex.getMessage()));
            throw new IllegalStateException("AIRFLOW_DAG_DELETE_FAILED");
        }
    }

    /** Strict lifecycle variant used by admission reconciliation; 404 is idempotent success. */
    public void deleteDagStrict(String dagId) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl()) || !StringUtils.hasText(dagId)) {
            throw new IllegalStateException("Airflow DAG deletion is not configured: " + dagId);
        }
        URI uri = buildUri(settings, "/dags/" + dagId, null);
        try {
            HttpHeaders headers = deleteHeaders(settings);
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            restTemplate.exchange(uri, HttpMethod.DELETE, entity, Void.class);
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().value() == 404) {
                return;
            }
            LOG.warn("Airflow DAG strict delete failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
            throw new IllegalStateException(
                "AIRFLOW_DAG_DELETE_HTTP_FAILED: status=" + ex.getStatusCode().value()
            );
        } catch (Exception ex) {
            LOG.warn("Airflow DAG strict delete failed detail={}", sanitized(ex.getMessage()));
            throw new IllegalStateException("AIRFLOW_DAG_DELETE_FAILED");
        }
    }

    /** Deletion treats a missing DAG as inactive; other failures stop deletion immediately. */
    public boolean pauseForModelDeletion(String dagId) {
        AirflowSettings settings=resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl())) throw new IllegalStateException("AIRFLOW_NOT_CONFIGURED");
        try {
            var response=restTemplate.exchange(buildUri(settings,"/dags/"+dagId,null),HttpMethod.PATCH,
                new HttpEntity<>(Map.of("is_paused",true),defaultHeaders(settings)),Map.class);
            if (response.getBody()==null || !Boolean.TRUE.equals(response.getBody().get("is_paused"))) {
                throw new IllegalStateException("AIRFLOW_PAUSE_NOT_CONFIRMED");
            }
            return true;
        } catch (HttpStatusCodeException failure) {
            if (failure.getStatusCode().value()==404) return false;
            throw new IllegalStateException("AIRFLOW_MODEL_DELETE_PAUSE_FAILED: HTTP "+failure.getStatusCode().value(),failure);
        }
    }

    public void setDagPausedStrict(String dagId, boolean paused) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl()) || !StringUtils.hasText(dagId)) {
            throw new IllegalStateException("Airflow DAG state update is not configured: " + dagId);
        }
        // A freshly published DAG file is parsed by the Airflow scheduler on its
        // directory-scan interval (seconds). PATCHing before the first parse returns
        // 404; retry briefly so admission does not fail on the deploy race. The
        // background reconciliation loop still owns any longer-lived failure.
        URI uri = buildUri(settings, "/dags/" + dagId, null);
        int maxAttempts = 15;
        long retryDelayMillis = 2000L;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                HttpHeaders headers = defaultHeaders(settings);
                HttpEntity<Map<String, Object>> entity = new HttpEntity<>(Map.of("is_paused", paused), headers);
                restTemplate.exchange(uri, HttpMethod.PATCH, entity, Map.class);
                return;
            } catch (HttpStatusCodeException ex) {
                int status = ex.getStatusCode().value();
                if (status != 404 || attempt == maxAttempts) {
                    LOG.warn("Airflow DAG state update failed status={} body={}", status, sanitized(ex.getResponseBodyAsString()));
                    throw new IllegalStateException(
                        "AIRFLOW_DAG_STATE_UPDATE_HTTP_FAILED: status=" + status
                    );
                }
                LOG.info("Airflow DAG {} not parsed yet (attempt {}/{}), retrying in {}ms", dagId, attempt, maxAttempts, retryDelayMillis);
                sleepQuietly(retryDelayMillis);
            } catch (Exception ex) {
                LOG.warn("Airflow DAG state update failed detail={}", sanitized(ex.getMessage()));
                throw new IllegalStateException("AIRFLOW_DAG_STATE_UPDATE_FAILED");
            }
        }
        throw new IllegalStateException("AIRFLOW_DAG_STATE_UPDATE_HTTP_FAILED: status=404");
    }

    /**
     * Updates one explicitly task-owned DAG run. Airflow only accepts these
     * terminal/queue states on this endpoint; callers cannot inject arbitrary
     * path segments or state values.
     */
    public void setDagRunStateStrict(String dagId, String dagRunId, String state) {
        String normalizedState = state == null ? "" : state.trim().toLowerCase(java.util.Locale.ROOT);
        if (!List.of("success", "failed", "queued").contains(normalizedState)) {
            throw new IllegalArgumentException("Unsupported Airflow DAG run state");
        }
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled()
            || !StringUtils.hasText(settings.baseUrl())
            || !StringUtils.hasText(dagId)
            || !StringUtils.hasText(dagRunId)) {
            throw new IllegalStateException("AIRFLOW_DAG_RUN_STATE_UPDATE_NOT_CONFIGURED");
        }
        URI uri = buildUri(
            settings,
            "/dags/" + encodePathSegment(dagId) + "/dagRuns/" + encodePathSegment(dagRunId),
            null
        );
        try {
            HttpHeaders headers = defaultHeaders(settings);
            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(Map.of("state", normalizedState), headers);
            restTemplate.exchange(uri, HttpMethod.PATCH, entity, Map.class);
        } catch (HttpStatusCodeException ex) {
            LOG.warn(
                "Airflow DAG run state update failed status={} body={}",
                ex.getStatusCode().value(),
                sanitized(ex.getResponseBodyAsString())
            );
            throw new IllegalStateException(
                "AIRFLOW_DAG_RUN_STATE_UPDATE_HTTP_FAILED: status=" + ex.getStatusCode().value()
            );
        } catch (Exception ex) {
            LOG.warn("Airflow DAG run state update failed detail={}", sanitized(ex.getMessage()));
            throw new IllegalStateException("AIRFLOW_DAG_RUN_STATE_UPDATE_FAILED");
        }
    }


    /** Airflow 2.9 native endpoint: exact run only, no past/future/upstream/downstream expansion. */
    public void failTaskInstanceStrict(String dagId, String dagRunId, String taskId) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl())
            || !StringUtils.hasText(dagId) || !StringUtils.hasText(dagRunId) || !StringUtils.hasText(taskId))
            throw new IllegalStateException("AIRFLOW_TASK_STOP_NOT_CONFIGURED");
        URI uri = buildUri(settings, "/dags/" + encodePathSegment(dagId) + "/updateTaskInstancesState", null);
        Map<String, Object> body = Map.of(
            "dag_run_id", dagRunId, "task_id", taskId, "new_state", "failed", "dry_run", false,
            "include_upstream", false, "include_downstream", false, "include_future", false, "include_past", false);
        restTemplate.exchange(uri, HttpMethod.POST, new HttpEntity<>(body, defaultHeaders(settings)), Map.class);
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("AIRFLOW_DAG_STATE_UPDATE_INTERRUPTED", interrupted);
        }
    }

    public Optional<Map<String, Object>> getDagRun(String dagId, String dagRunId) {
        DagRunLookupResult lookup = getDagRunLookup(dagId, dagRunId);
        if (!lookup.found()) {
            return Optional.empty();
        }
        return Optional.ofNullable(lookup.dagRun());
    }

    public DagRunLookupResult getDagRunLookup(String dagId, String dagRunId) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl()) || !StringUtils.hasText(dagId) || !StringUtils.hasText(dagRunId)) {
            return DagRunLookupResult.disabled();
        }
        if (isCircuitOpen()) {
            return DagRunLookupResult.error(-1, "Airflow 熔断中");
        }
        URI uri = buildUri(settings, "/dags/" + dagId + "/dagRuns/" + dagRunId, null);
        try {
            HttpHeaders headers = defaultHeaders(settings);
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, entity, Map.class);
            recordSuccess();
            return DagRunLookupResult.found(response.getStatusCode().value(), response.getBody());
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().value() == 404) {
                recordSuccess();
                LOG.debug("Airflow dag run not found body={}", sanitized(ex.getResponseBodyAsString()));
                return DagRunLookupResult.notFound(ex.getStatusCode().value(), "Airflow DAG run 不存在");
            }
            LOG.warn("Airflow dag run fetch failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
            if (ex.getStatusCode().is5xxServerError()) {
                recordFailure();
            }
            return DagRunLookupResult.error(ex.getStatusCode().value(), "Airflow DAG run 查询失败");
        } catch (Exception ex) {
            LOG.warn("Airflow dag run fetch error: {}", sanitized(ex.getMessage()));
            recordFailure();
            return DagRunLookupResult.error(-1, "Airflow DAG run 查询调用失败");
        }
    }

    public record DagRunHistoryPage(java.util.List<Map<String, Object>> runs, long totalEntries) {}

    /** Empty means not configured. Remote/protocol failures propagate to durable history observation. */
    @SuppressWarnings("unchecked")
    public Optional<DagRunHistoryPage> listDagRunsForHistory(String dagId, int offset, int limit, java.time.Instant through) {
        if (!StringUtils.hasText(dagId) || dagId.length() > 250 || !dagId.matches("[A-Za-z0-9_.-]+")
            || offset < 0 || limit < 1 || limit > 20 || through == null)
            throw new IllegalArgumentException("AIRFLOW_HISTORY_PAGE_INVALID");
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl())) return Optional.empty();
        URI uri = buildUri(settings, "/dags/" + dagId + "/dagRuns",
            Map.of("limit", limit, "offset", offset, "order_by", "id", "execution_date_lte", through.toString()));
        Map<String,Object> body = restTemplate.exchange(uri, HttpMethod.GET,
            new HttpEntity<Void>(defaultHeaders(settings)), Map.class).getBody();
        if (body == null || !(body.get("dag_runs") instanceof java.util.List<?> runs)
            || runs.size() > limit || !(body.get("total_entries") instanceof Number total) || total.longValue() < 0)
            throw new IllegalStateException("AIRFLOW_HISTORY_RESPONSE_INVALID");
        var result = new java.util.ArrayList<Map<String,Object>>();
        var seen = new java.util.HashSet<String>();
        for (Object value : runs) {
            if (!(value instanceof Map<?,?> run) || !dagId.equals(run.get("dag_id"))
                || !(run.get("dag_run_id") instanceof String runId) || !StringUtils.hasText(runId) || runId.length() > 250 || runId.codePoints().anyMatch(Character::isISOControl))
                throw new IllegalStateException("AIRFLOW_HISTORY_RUN_INVALID");
            if (!seen.add(runId)) throw new IllegalStateException("AIRFLOW_HISTORY_DUPLICATE_RUN");
            result.add((Map<String,Object>)run);
        }
        return Optional.of(new DagRunHistoryPage(java.util.List.copyOf(result), total.longValue()));
    }

    public Optional<Map<String, Object>> listDagRuns(String dagId, int limit) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl()) || !StringUtils.hasText(dagId)) {
            return Optional.empty();
        }
        int safeLimit = Math.max(1, Math.min(limit, 200));
        URI uri = buildUri(settings, "/dags/" + dagId + "/dagRuns", Map.of("limit", safeLimit, "order_by", "-start_date"));
        try {
            HttpHeaders headers = defaultHeaders(settings);
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, entity, Map.class);
            return Optional.ofNullable(response.getBody());
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow dag runs list failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
        } catch (Exception ex) {
            LOG.warn("Airflow dag runs list error: {}", sanitized(ex.getMessage()));
        }
        return Optional.empty();
    }

    public Optional<String> getTaskLog(String dagId, String dagRunId, String taskId, int tryNumber) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled()
            || !StringUtils.hasText(settings.baseUrl())
            || !StringUtils.hasText(dagId)
            || !StringUtils.hasText(dagRunId)
            || !StringUtils.hasText(taskId)) {
            return Optional.empty();
        }
        int resolvedTry = Math.max(1, tryNumber);
        URI uri = buildUri(
            settings,
            "/dags/" + dagId + "/dagRuns/" + dagRunId + "/taskInstances/" + taskId + "/logs/" + resolvedTry,
            Map.of("full_content", true)
        );
        try {
            HttpHeaders headers = defaultHeaders(settings);
            headers.setAccept(List.of(MediaType.TEXT_PLAIN, MediaType.APPLICATION_JSON));
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<String> response = restTemplate.exchange(uri, HttpMethod.GET, entity, String.class);
            return Optional.ofNullable(response.getBody());
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().value() == 404) {
                LOG.debug("Airflow task log not ready dag={} run={} task={} try={} body={}", dagId, dagRunId, taskId, resolvedTry, sanitized(ex.getResponseBodyAsString()));
            } else {
                LOG.warn("Airflow task log fetch failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
            }
        } catch (Exception ex) {
            LOG.warn("Airflow task log fetch error: {}", sanitized(ex.getMessage()));
        }
        return Optional.empty();
    }

    public Optional<List<Map<String, Object>>> listTaskInstances(String dagId, String dagRunId) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled()
            || !StringUtils.hasText(settings.baseUrl())
            || !StringUtils.hasText(dagId)
            || !StringUtils.hasText(dagRunId)) {
            return Optional.empty();
        }
        URI uri = buildUri(
            settings,
            "/dags/" + dagId + "/dagRuns/" + dagRunId + "/taskInstances",
            Map.of("limit", 200)
        );
        try {
            HttpHeaders headers = defaultHeaders(settings);
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, entity, Map.class);
            Map body = response.getBody();
            return Optional.of(extractMapList(body, "task_instances"));
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().value() == 404) {
                LOG.debug("Airflow task instances not ready dag={} run={} body={}", dagId, dagRunId, sanitized(ex.getResponseBodyAsString()));
            } else {
                LOG.warn("Airflow task instance list failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
            }
        } catch (Exception ex) {
            LOG.warn("Airflow task instance list error: {}", sanitized(ex.getMessage()));
        }
        return Optional.empty();
    }

    public Optional<List<Map<String, Object>>> listImportErrors(int limit) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl())) {
            return Optional.empty();
        }
        int safeLimit = Math.max(1, Math.min(limit, 200));
        URI uri = buildUri(settings, "/importErrors", Map.of("limit", safeLimit));
        try {
            HttpHeaders headers = defaultHeaders(settings);
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, entity, Map.class);
            Map body = response.getBody();
            return Optional.of(extractMapList(body, "import_errors"));
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow import errors fetch failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
        } catch (Exception ex) {
            LOG.warn("Airflow import errors fetch error: {}", sanitized(ex.getMessage()));
        }
        return Optional.empty();
    }

    /**
     * Check whether a DAG is already registered in Airflow (single non-blocking call).
     */
    public boolean isDagRegistered(String dagId) {
        return dagExists(dagId);
    }

    public boolean waitForDag(String dagId, Duration timeout, Duration interval) {
        if (!StringUtils.hasText(dagId)) {
            return false;
        }
        Duration safeTimeout = timeout == null ? Duration.ZERO : timeout;
        Duration safeInterval = interval == null ? Duration.ofSeconds(1) : interval;
        long deadline = System.currentTimeMillis() + safeTimeout.toMillis();
        do {
            if (dagExists(dagId)) {
                return true;
            }
            if (safeTimeout.isZero() || safeTimeout.isNegative()) {
                return false;
            }
            try {
                Thread.sleep(Math.max(250L, safeInterval.toMillis()));
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                return false;
            }
        } while (System.currentTimeMillis() < deadline);
        return dagExists(dagId);
    }

    /** A positive proof requires both a paused DAG and a server-filtered zero count, never a truncated history. */
    public boolean isQuiescentForOdsMaintenance(String dagId) {
        if (dagId==null || !dagId.matches("[A-Za-z0-9_.-]{1,250}")) return false;
        AirflowSettings settings=resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl())) return false;
        try {
            var entity=new HttpEntity<Void>(defaultHeaders(settings));
            Map dag=restTemplate.exchange(buildUri(settings,"/dags/"+dagId,null),HttpMethod.GET,entity,Map.class).getBody();
            if(dag==null || !Boolean.TRUE.equals(dag.get("is_paused"))) return false;
            URI runs=UriComponentsBuilder.fromUri(buildUri(settings,"/dags/"+dagId+"/dagRuns",null))
                .queryParam("limit",1).queryParam("state","running","queued").build(true).toUri();
            Map result=restTemplate.exchange(runs,HttpMethod.GET,entity,Map.class).getBody();
            return result!=null && result.get("total_entries") instanceof Number total && total.longValue()==0;
        } catch (org.springframework.web.client.RestClientException failure) { return false; }
    }

    private boolean dagExists(String dagId) {
        AirflowSettings settings = resolveSettings();
        if (!settings.enabled() || !StringUtils.hasText(settings.baseUrl())) {
            return false;
        }
        if (isCircuitOpen()) {
            return false;
        }
        URI uri = buildUri(settings, "/dags/" + dagId, null);
        try {
            HttpHeaders headers = defaultHeaders(settings);
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, entity, Map.class);
            recordSuccess();
            return response.getStatusCode().is2xxSuccessful();
        } catch (HttpStatusCodeException ex) {
            int status = ex.getStatusCode().value();
            if (status == 401 || status == 403) {
                throw new DagAccessException(ex);
            }
            if (status == 404) {
                recordSuccess(); // 404 = Airflow is reachable, DAG just not there yet
                return false;
            }
            LOG.warn("Airflow dag check failed status={} body={}", ex.getStatusCode().value(), sanitized(ex.getResponseBodyAsString()));
            if (ex.getStatusCode().is5xxServerError()) {
                recordFailure();
            }
        } catch (Exception ex) {
            LOG.warn("Airflow dag check error: {}", sanitized(ex.getMessage()));
            recordFailure();
        }
        return false;
    }

    public static final class DagAccessException extends IllegalStateException {

        public DagAccessException(Throwable cause) {
            super("AIRFLOW_ACCESS_DENIED: Airflow认证或访问权限校验失败，请联系管理员检查集成配置。", cause);
        }
    }

    private HttpHeaders defaultHeaders(AirflowSettings settings) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (StringUtils.hasText(settings.username())) {
            String token = settings.username() + ":" + String.valueOf(settings.password());
            String encoded = java.util.Base64.getEncoder().encodeToString(token.getBytes());
            headers.set(HttpHeaders.AUTHORIZATION, "Basic " + encoded);
        }
        return headers;
    }

    private HttpHeaders deleteHeaders(AirflowSettings settings) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (StringUtils.hasText(settings.username())) {
            String token = settings.username() + ":" + String.valueOf(settings.password());
            String encoded = java.util.Base64.getEncoder().encodeToString(token.getBytes());
            headers.set(HttpHeaders.AUTHORIZATION, "Basic " + encoded);
        }
        return headers;
    }

    private URI buildUri(AirflowSettings settings, String path, Map<String, ?> params) {
        String base = settings.baseUrl();
        String apiPath = settings.apiPath() == null ? "/api/v1" : settings.apiPath();
        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(base).path(apiPath).path(path);
        if (params != null) {
            params.forEach(builder::queryParam);
        }
        return builder.build(true).toUri();
    }

    private String encodePathSegment(String value) {
        return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
    }

    private AirflowSettings resolveSettings() {
        IngestionSettingsService.SettingsSnapshot settings = settingsService.getSettings(IngestionSettingsService.SERVICE_AIRFLOW);
        boolean enabled = settings.getBoolean("enabled", properties.isEnabled());
        String baseUrl = settings.getString("baseUrl", properties.getBaseUrl());
        String apiPath = settings.getString("apiPath", properties.getApiPath());
        String username = settings.getString("username", properties.getUsername());
        String password = settings.getString("password", properties.getPassword());
        String fallbackUser = properties.getUsername();
        String fallbackPass = properties.getPassword();
        if ("airflow".equals(username) && StringUtils.hasText(fallbackUser) && !fallbackUser.equals(username)) {
            username = fallbackUser;
        }
        if ("airflow".equals(password) && StringUtils.hasText(fallbackPass) && !fallbackPass.equals(password)) {
            password = fallbackPass;
        }
        return new AirflowSettings(enabled, baseUrl, apiPath, username, password);
    }

    private String sanitized(String value) {
        return IngestionSensitiveConfigSupport.sanitizeText(value);
    }

    private List<Map<String, Object>> extractMapList(Map body, String key) {
        if (body == null || !(body.get(key) instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> converted = new LinkedHashMap<>();
                map.forEach((k, v) -> {
                    if (k != null) {
                        converted.put(k.toString(), v);
                    }
                });
                result.add(converted);
            }
        }
        return result;
    }

    public record TriggerResult(boolean success, int statusCode, String message, Map<String, Object> payload) {}

    public record DagRunLookupResult(Map<String, Object> dagRun, int statusCode, String message) {
        public static DagRunLookupResult disabled() {
            return new DagRunLookupResult(Map.of(), 0, null);
        }

        public static DagRunLookupResult found(int statusCode, Map<String, Object> dagRun) {
            return new DagRunLookupResult(dagRun == null ? Map.of() : dagRun, statusCode, null);
        }

        public static DagRunLookupResult notFound(int statusCode, String message) {
            return new DagRunLookupResult(Map.of(), statusCode, message);
        }

        public static DagRunLookupResult error(int statusCode, String message) {
            return new DagRunLookupResult(Map.of(), statusCode, message);
        }

        public boolean found() {
            return dagRun != null && !dagRun.isEmpty();
        }

        public boolean notFound() {
            return statusCode == 404;
        }
    }

    private record AirflowSettings(boolean enabled, String baseUrl, String apiPath, String username, String password) {}
}
