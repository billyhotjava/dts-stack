package com.yuzhi.dts.platform.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AirflowProperties;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class AirflowClient {

    private static final Logger LOG = LoggerFactory.getLogger(AirflowClient.class);

    private final RestTemplate restTemplate;
    private final AirflowProperties properties;
    private final ObjectMapper objectMapper;

    public AirflowClient(RestTemplateBuilder builder, AirflowProperties properties, ObjectMapper objectMapper) {
        this.restTemplate = builder.setConnectTimeout(Duration.ofSeconds(5)).setReadTimeout(Duration.ofSeconds(10)).build();
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public Optional<Map<String, Object>> triggerDag(String dagId, Map<String, Object> payload) {
        if (!properties.isEnabled() || !StringUtils.hasText(dagId)) {
            return Optional.empty();
        }
        URI uri = buildUri("/dags/" + dagId + "/dagRuns");
        try {
            HttpHeaders headers = defaultHeaders();
            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(payload, headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.POST, entity, Map.class);
            return Optional.ofNullable(response.getBody());
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow dag trigger failed status={} body={}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new AirflowApiException(
                "Airflow DAG 触发失败 (" + dagId + "): " + ex.getStatusCode() + " - " + ex.getResponseBodyAsString(),
                ex.getStatusCode().value(),
                ex
            );
        } catch (Exception ex) {
            LOG.warn("Airflow dag trigger error: {}", ex.getMessage());
            throw new RuntimeException("Airflow DAG 触发失败 (" + dagId + "): " + ex.getMessage(), ex);
        }
    }

    public Optional<Map<String, Object>> listDagRuns(String dagId, int limit) {
        if (!properties.isEnabled() || !StringUtils.hasText(dagId)) {
            return Optional.empty();
        }
        URI uri = buildUri("/dags/" + dagId + "/dagRuns", Map.of("order_by", "-execution_date", "limit", limit));
        try {
            HttpHeaders headers = defaultHeaders();
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, entity, Map.class);
            return Optional.ofNullable(response.getBody());
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow dag runs list failed status={} body={}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
        } catch (Exception ex) {
            LOG.warn("Airflow dag runs list error: {}", ex.getMessage());
        }
        return Optional.empty();
    }

    /**
     * Looks up one deterministic DagRun without falling back to a list scan.
     *
     * <p>A 404 is a normal empty result. Connectivity and other HTTP failures remain explicit so
     * dispatch reconciliation cannot mistake "Airflow unavailable" for "run does not exist".
     */
    public Optional<Map<String, Object>> getDagRun(
        String dagId,
        String dagRunId
    ) {
        if (
            !properties.isEnabled() ||
            !StringUtils.hasText(dagId) ||
            !StringUtils.hasText(dagRunId)
        ) {
            return Optional.empty();
        }
        URI uri = buildUri(
            "/dags/" + dagId.trim() + "/dagRuns/" + dagRunId.trim()
        );
        try {
            HttpHeaders headers = defaultHeaders();
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> response = restTemplate.exchange(
                uri,
                HttpMethod.GET,
                entity,
                Map.class
            );
            return Optional.ofNullable(response.getBody());
        } catch (HttpStatusCodeException failure) {
            if (failure.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw new AirflowApiException(
                "查询 DAG Run 失败 (" +
                dagId +
                "/" +
                dagRunId +
                "): HTTP " +
                failure.getStatusCode().value(),
                failure
            );
        } catch (RuntimeException failure) {
            throw new AirflowApiException(
                "查询 DAG Run 失败 (" +
                dagId +
                "/" +
                dagRunId +
                ")",
                failure
            );
        }
    }

    /** Airflow's default [api] maximum_page_limit; larger requests are silently capped server-side. */
    static final int DAG_PAGE_LIMIT = 100;

    public Optional<Map<String, Object>> listDags(int limit) {
        return listDagPages(Math.max(1, limit));
    }

    /** Lists every DAG, paging with offset so no DAG beyond the server page limit is skipped. */
    public Optional<Map<String, Object>> listAllDags() {
        return listDagPages(Integer.MAX_VALUE);
    }

    private Optional<Map<String, Object>> listDagPages(int limit) {
        if (!properties.isEnabled()) {
            return Optional.empty();
        }
        List<Object> dags = new ArrayList<>();
        Object totalEntries = null;
        try {
            HttpEntity<Void> entity = new HttpEntity<>(defaultHeaders());
            while (dags.size() < limit) {
                int pageLimit = Math.min(DAG_PAGE_LIMIT, limit - dags.size());
                URI uri = buildUri("/dags", Map.of("limit", pageLimit, "offset", dags.size(), "order_by", "dag_id"));
                ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, entity, Map.class);
                Map<?, ?> body = response.getBody();
                if (body == null) {
                    break;
                }
                totalEntries = body.get("total_entries");
                if (!(body.get("dags") instanceof List<?> page) || page.isEmpty()) {
                    break;
                }
                dags.addAll(page);
                if (totalEntries instanceof Number total && dags.size() >= total.longValue()) {
                    break;
                }
            }
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow dag list failed status={} body={}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            return Optional.empty();
        } catch (Exception ex) {
            LOG.warn("Airflow dag list error: {}", ex.getMessage());
            return Optional.empty();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dags", dags);
        result.put("total_entries", totalEntries != null ? totalEntries : dags.size());
        return Optional.of(result);
    }

    /** A missing DAG is already inactive; outages and non-404 failures must stop model deletion. */
    public void pauseDagForDeletion(String dagId) {
        if (!properties.isEnabled()) return;
        try {
            ResponseEntity<Map> response=restTemplate.exchange(buildUri("/dags/"+dagId),HttpMethod.PATCH,
                new HttpEntity<>(Map.of("is_paused",true),defaultHeaders()),Map.class);
            if (response.getBody()==null || !Boolean.TRUE.equals(response.getBody().get("is_paused"))) {
                throw new IllegalStateException("Airflow 未确认任务已暂停："+dagId);
            }
        } catch (HttpStatusCodeException failure) {
            if (failure.getStatusCode().value()!=404) throw failure;
        }
    }

    public void deleteDagMetadata(String dagId) {
        if (!properties.isEnabled()) return;
        try {
            restTemplate.exchange(buildUri("/dags/"+dagId),HttpMethod.DELETE,
                new HttpEntity<>(defaultHeaders()),Void.class);
        } catch (HttpStatusCodeException failure) {
            if (failure.getStatusCode().value()!=404) throw failure;
        }
    }

    public Optional<Map<String, Object>> setDagPaused(String dagId, boolean paused) {
        if (!properties.isEnabled() || !StringUtils.hasText(dagId)) {
            return Optional.empty();
        }
        URI uri = buildUri("/dags/" + dagId);
        try {
            HttpHeaders headers = defaultHeaders();
            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(Map.of("is_paused", paused), headers);
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.PATCH, entity, Map.class);
            return Optional.ofNullable(response.getBody());
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow dag state update failed status={} body={}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
        } catch (Exception ex) {
            LOG.warn("Airflow dag state update error: {}", ex.getMessage());
        }
        return Optional.empty();
    }

    public Optional<Map<String, Object>> getDag(String dagId) {
        if (!properties.isEnabled() || !StringUtils.hasText(dagId)) {
            return Optional.empty();
        }
        URI uri = buildUri("/dags/" + dagId);
        try {
            HttpHeaders headers = defaultHeaders();
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<Map> resp = restTemplate.exchange(uri, HttpMethod.GET, entity, Map.class);
            if (resp.getStatusCode().is2xxSuccessful() && resp.getBody() != null) {
                return Optional.of(resp.getBody());
            }
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode().value() == 404) {
                return Optional.empty(); // DAG not found yet
            }
            LOG.warn("Airflow getDag failed for {}: status={}", dagId, ex.getStatusCode());
            throw new AirflowApiException(
                "查询 DAG 失败 (" + dagId + "): " + ex.getStatusCode() + " - " + ex.getResponseBodyAsString(),
                ex
            );
        } catch (Exception ex) {
            LOG.warn("Airflow getDag error for {}: {}", dagId, ex.getMessage());
            throw new AirflowApiException("查询 DAG 失败 (" + dagId + "): " + ex.getMessage(), ex);
        }
        return Optional.empty();
    }

    public static class AirflowApiException extends RuntimeException {

        private final Integer httpStatus;

        public AirflowApiException(String message, Throwable cause) {
            this(message, null, cause);
        }

        public AirflowApiException(String message, Integer httpStatus, Throwable cause) {
            super(message, cause);
            this.httpStatus = httpStatus;
        }

        /** The HTTP status Airflow answered with, empty when no response was received. */
        public java.util.OptionalInt httpStatus() {
            return httpStatus == null ? java.util.OptionalInt.empty() : java.util.OptionalInt.of(httpStatus);
        }
    }

    /**
     * Fetch task instance log from Airflow REST API.
     * GET /api/v1/dags/{dagId}/dagRuns/{dagRunId}/taskInstances/{taskId}/logs/{tryNumber}
     */
    public String getTaskInstanceLog(String dagId, String dagRunId, String taskId, int tryNumber) {
        if (!properties.isEnabled()) {
            return null;
        }
        if (!StringUtils.hasText(dagId) || !StringUtils.hasText(dagRunId) || !StringUtils.hasText(taskId)) {
            return null;
        }
        int safeTry = Math.max(1, tryNumber);
        String path = "/dags/" + dagId + "/dagRuns/" + dagRunId + "/taskInstances/" + taskId + "/logs/" + safeTry;
        URI uri = buildUri(path);
        try {
            HttpHeaders headers = defaultHeaders();
            headers.setAccept(List.of(MediaType.TEXT_PLAIN));
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<String> response = restTemplate.exchange(uri, HttpMethod.GET, entity, String.class);
            return response.getBody();
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow task log fetch failed status={} body={}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            return "[error] Airflow returned status " + ex.getStatusCode().value() + ": " + ex.getResponseBodyAsString();
        } catch (Exception ex) {
            LOG.warn("Airflow task log fetch error: {}", ex.getMessage());
            return "[error] Failed to fetch log: " + ex.getMessage();
        }
    }

    /**
     * Reads one XCom entry of a task instance; a 404 means the task pushed no such value.
     * GET /api/v1/dags/{dagId}/dagRuns/{dagRunId}/taskInstances/{taskId}/xcomEntries/{key}
     */
    public Optional<String> getXcomValue(String dagId, String dagRunId, String taskId, String key) {
        URI uri = buildUri("/dags/" + dagId + "/dagRuns/" + dagRunId + "/taskInstances/" + taskId + "/xcomEntries/" + key);
        try {
            ResponseEntity<Map> response = restTemplate.exchange(uri, HttpMethod.GET, new HttpEntity<>(defaultHeaders()), Map.class);
            Object value = response.getBody() == null ? null : response.getBody().get("value");
            return Optional.ofNullable(value == null ? null : value.toString());
        } catch (HttpStatusCodeException failure) {
            if (failure.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw new AirflowApiException(
                "读取 XCom 失败 (" + dagId + "/" + dagRunId + "/" + taskId + "): HTTP " + failure.getStatusCode().value(),
                failure.getStatusCode().value(),
                failure
            );
        }
    }

    /**
     * List task instances for a DAG run.
     * GET /api/v1/dags/{dagId}/dagRuns/{dagRunId}/taskInstances
     */
    public JsonNode listTaskInstances(String dagId, String dagRunId) {
        if (!properties.isEnabled()) {
            return objectMapper.createObjectNode();
        }
        if (!StringUtils.hasText(dagId) || !StringUtils.hasText(dagRunId)) {
            return objectMapper.createObjectNode();
        }
        String path = "/dags/" + dagId + "/dagRuns/" + dagRunId + "/taskInstances";
        URI uri = buildUri(path);
        try {
            HttpHeaders headers = defaultHeaders();
            headers.setAccept(List.of(MediaType.APPLICATION_JSON));
            HttpEntity<Void> entity = new HttpEntity<>(headers);
            ResponseEntity<String> response = restTemplate.exchange(uri, HttpMethod.GET, entity, String.class);
            return objectMapper.readTree(response.getBody() != null ? response.getBody() : "{}");
        } catch (HttpStatusCodeException ex) {
            LOG.warn("Airflow listTaskInstances failed status={}", ex.getStatusCode().value());
            return objectMapper.createObjectNode();
        } catch (Exception ex) {
            LOG.warn("Airflow listTaskInstances error: {}", ex.getMessage());
            return objectMapper.createObjectNode();
        }
    }

    public JsonNode readDagRuns(String dagId, int limit) {
        requireEnabled();
        URI uri = UriComponentsBuilder
            .fromHttpUrl(properties.getBaseUrl())
            .pathSegment("api", "v1", "dags", dagId, "dagRuns")
            .queryParam("order_by", "-execution_date")
            .queryParam("limit", limit)
            .build()
            .encode()
            .toUri();
        return requireArray(read(uri, MediaType.APPLICATION_JSON, JsonNode.class), "dag_runs");
    }

    public JsonNode readTaskInstances(String dagId, String runId) {
        URI uri = runEndpoint(dagId, runId, "taskInstances");
        try {
            return requireArray(read(uri, MediaType.APPLICATION_JSON, JsonNode.class), "task_instances");
        } catch (AirflowApiException failure) {
            if (failure.httpStatus().orElse(0) != 404) {
                throw failure;
            }
            var empty = objectMapper.createObjectNode();
            empty.putArray("task_instances");
            return empty;
        }
    }

    public String readTaskInstanceLog(String dagId, String runId, String taskId, int tryNumber) {
        URI uri = runEndpoint(dagId, runId, "taskInstances", taskId, "logs", Integer.toString(tryNumber));
        String content = read(uri, MediaType.TEXT_PLAIN, String.class);
        return content == null ? "" : content;
    }

    private URI runEndpoint(String dagId, String runId, String... path) {
        requireEnabled();
        return UriComponentsBuilder
            .fromHttpUrl(properties.getBaseUrl())
            .pathSegment("api", "v1", "dags", dagId, "dagRuns", runId)
            .pathSegment(path)
            .build()
            .encode()
            .toUri();
    }

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new AirflowApiException("Airflow integration is not enabled", null);
        }
    }

    private <T> T read(URI uri, MediaType accept, Class<T> responseType) {
        HttpHeaders headers = defaultHeaders();
        headers.setAccept(List.of(accept));
        try {
            return restTemplate.exchange(uri, HttpMethod.GET, new HttpEntity<Void>(headers), responseType).getBody();
        } catch (HttpStatusCodeException failure) {
            throw new AirflowApiException("Airflow read failed", failure.getStatusCode().value(), failure);
        } catch (RestClientException failure) {
            throw new AirflowApiException("Airflow read failed", failure);
        }
    }

    private static JsonNode requireArray(JsonNode value, String field) {
        if (value == null || !value.path(field).isArray()) {
            throw new AirflowApiException("Unexpected Airflow response", null);
        }
        return value;
    }

    private HttpHeaders defaultHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (StringUtils.hasText(properties.getUsername())) {
            String token = properties.getUsername() + ":" + String.valueOf(properties.getPassword());
            String encoded = java.util.Base64.getEncoder().encodeToString(token.getBytes());
            headers.set(HttpHeaders.AUTHORIZATION, "Basic " + encoded);
        }
        return headers;
    }

    private URI buildUri(String path) {
        return buildUri(path, null);
    }

    private URI buildUri(String path, Map<String, ?> params) {
        String base = properties.getBaseUrl();
        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(base).path("/api/v1").path(path);
        if (params != null) {
            params.forEach(builder::queryParam);
        }
        return builder.build(true).toUri();
    }
}
