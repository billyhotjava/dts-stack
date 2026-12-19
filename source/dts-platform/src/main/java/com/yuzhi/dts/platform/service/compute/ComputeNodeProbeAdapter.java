package com.yuzhi.dts.platform.service.compute;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.compute.InfraComputeNode;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AcceleratorMetricSnapshot;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Probes compute nodes via the lightweight {@code dts-node-agent} HTTP API (Bearer Token auth)
 * and caches live accelerator utilisation metrics in memory.
 */
@Component
public class ComputeNodeProbeAdapter {

    private static final Logger log = LoggerFactory.getLogger(ComputeNodeProbeAdapter.class);
    private static final Pattern PROM_METRIC_LINE = Pattern.compile(
        "^([a-zA-Z_:][a-zA-Z0-9_:]*)\\{([^}]*)\\}\\s+([0-9eE.+-]+)"
    );
    private static final Pattern LABEL_KV = Pattern.compile("([a-zA-Z_][a-zA-Z0-9_]*)=\"([^\"]*)\"");

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Map<UUID, CachedNodeMetrics> metricsCache = new ConcurrentHashMap<>();

    public ComputeNodeProbeAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    public record ProbedAccelerator(
        int deviceIndex,
        String busId,
        String cardDevice,
        String renderDevice,
        String topologyGroup,
        String model,
        Integer vramTotalMb,
        String healthStatus
    ) {}

    public record NodeProbeResult(
        boolean reachable,
        String errorMessage,
        String arch,
        String cpuModel,
        Integer cpuSockets,
        Integer cpuCoresTotal,
        Integer memoryTotalGb,
        String osVersion,
        String dockerVersion,
        String driverVersion,
        String dtkVersion,
        String localStorageDesc,
        String networkDesc,
        boolean sharedMountOk,
        List<ProbedAccelerator> accelerators
    ) {}

    public record CachedNodeMetrics(
        Instant collectedAt,
        Map<Integer, AcceleratorMetricSnapshot> byDeviceIndex
    ) {}

    public record RunningDockerContainer(
        String containerId,
        String name,
        String sessionIdLabel,
        String usernameLabel
    ) {}

    public NodeProbeResult probeNode(InfraComputeNode node, String decryptedAgentToken) {
        if (node == null || !StringUtils.hasText(node.getAgentUrl())) {
            return failed("节点未配置 Agent 地址（手工档案模式）");
        }
        String baseUrl = normalizeAgentBaseUrl(node.getAgentUrl());
        if (baseUrl == null) {
            return failed("节点 Agent 地址格式无效，请使用 http://主机:端口 或 https://主机:端口");
        }
        if (!StringUtils.hasText(decryptedAgentToken)) {
            return failed("节点未配置 Agent 访问 Token");
        }
        try {
            String query = StringUtils.hasText(node.getSharedMountPath())
                ? "?sharedMountPath=" + URLEncoder.encode(node.getSharedMountPath().trim(), StandardCharsets.UTF_8)
                : "";
            HttpRequest req = authorizedGet(baseUrl + "/api/v1/hardware" + query, decryptedAgentToken, Duration.ofSeconds(8));
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 401 || resp.statusCode() == 403) {
                return failed("节点 Agent Token 认证失败（HTTP " + resp.statusCode() + "），请核对 Token 是否一致");
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return failed("节点 Agent 返回异常状态码: HTTP " + resp.statusCode());
            }
            JsonNode body = objectMapper.readTree(resp.body());
            String arch = textOrNull(body.path("arch").asText(null));
            String cpuModel = textOrNull(body.path("cpuModel").asText(null));
            Integer cpuSockets = intOrNull(body.path("cpuSockets"));
            Integer cores = intOrNull(body.path("cpuCoresTotal"));
            Integer memGb = intOrNull(body.path("memoryTotalGb"));
            String osVersion = textOrNull(body.path("osVersion").asText(null));
            String dockerVersion = textOrNull(body.path("dockerVersion").asText(null));
            String driverVersion = textOrNull(body.path("driverVersion").asText(null));
            String dtkVersion = textOrNull(body.path("dtkVersion").asText(null));
            String localStorageDesc = textOrNull(body.path("localStorageDesc").asText(null));
            String networkDesc = textOrNull(body.path("networkDesc").asText(null));
            boolean sharedMountOk = body.has("sharedMountOk") ? body.path("sharedMountOk").asBoolean(true) : true;

            List<ProbedAccelerator> probedAccs = new ArrayList<>();
            Map<Integer, AcceleratorMetricSnapshot> liveMetrics = new LinkedHashMap<>();
            JsonNode accArr = body.path("accelerators");
            if (accArr.isArray()) {
                for (JsonNode item : accArr) {
                    Integer idx = intOrNull(item.path("deviceIndex"));
                    if (idx == null || idx < 0) {
                        continue;
                    }
                    probedAccs.add(
                        new ProbedAccelerator(
                            idx,
                            textOrNull(item.path("busId").asText(null)),
                            textOrNull(item.path("cardDevice").asText(null)),
                            textOrNull(item.path("renderDevice").asText(null)),
                            textOrNull(item.path("topologyGroup").asText(null)),
                            textOrNull(item.path("model").asText(null)),
                            intOrNull(item.path("vramTotalMb")),
                            StringUtils.hasText(item.path("healthStatus").asText(null))
                                ? item.path("healthStatus").asText().trim().toUpperCase(Locale.ROOT)
                                : "HEALTHY"
                        )
                    );
                    Integer vramUsed = intOrNull(item.path("vramUsedMb"));
                    Integer util = intOrNull(item.path("utilizationPct"));
                    Integer temp = intOrNull(item.path("temperatureC"));
                    Integer power = intOrNull(item.path("powerWatts"));
                    if (vramUsed != null || util != null || temp != null || power != null) {
                        liveMetrics.put(idx, new AcceleratorMetricSnapshot(idx, vramUsed, util, temp, power));
                    }
                }
            }
            if (node.getId() != null && !liveMetrics.isEmpty()) {
                metricsCache.put(node.getId(), new CachedNodeMetrics(Instant.now(), Map.copyOf(liveMetrics)));
            } else if (StringUtils.hasText(node.getDcuExporterUrl())) {
                scrapeExporter(node.getId(), node.getDcuExporterUrl());
            }

            return new NodeProbeResult(
                true,
                null,
                arch,
                cpuModel,
                cpuSockets,
                cores,
                memGb,
                osVersion,
                dockerVersion,
                driverVersion != null ? driverVersion : node.getDriverVersion(),
                dtkVersion != null ? dtkVersion : node.getDtkVersion(),
                localStorageDesc,
                networkDesc,
                sharedMountOk,
                List.copyOf(probedAccs)
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return failed("节点探活被中断");
        } catch (Exception ex) {
            String safeMessage = buildConnectionErrorMessage(baseUrl, ex);
            log.warn("Compute node agent probe failed nodeCode={}: {}", node.getNodeCode(), safeMessage);
            return failed(safeMessage);
        }
    }

    public CachedNodeMetrics scrapeAgentMetrics(UUID nodeId, String agentUrl, String decryptedAgentToken) {
        if (nodeId == null || !StringUtils.hasText(agentUrl) || !StringUtils.hasText(decryptedAgentToken)) {
            return null;
        }
        String baseUrl = normalizeAgentBaseUrl(agentUrl);
        if (baseUrl == null) {
            return null;
        }
        try {
            HttpRequest req = authorizedGet(baseUrl + "/api/v1/metrics", decryptedAgentToken, Duration.ofSeconds(5));
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return null;
            }
            JsonNode body = objectMapper.readTree(resp.body());
            Map<Integer, AcceleratorMetricSnapshot> map = new LinkedHashMap<>();
            JsonNode accArr = body.path("accelerators");
            if (accArr.isArray()) {
                for (JsonNode item : accArr) {
                    Integer idx = intOrNull(item.path("deviceIndex"));
                    if (idx == null || idx < 0) {
                        continue;
                    }
                    map.put(
                        idx,
                        new AcceleratorMetricSnapshot(
                            idx,
                            intOrNull(item.path("vramUsedMb")),
                            intOrNull(item.path("utilizationPct")),
                            intOrNull(item.path("temperatureC")),
                            intOrNull(item.path("powerWatts"))
                        )
                    );
                }
            }
            CachedNodeMetrics snapshot = new CachedNodeMetrics(Instant.now(), Map.copyOf(map));
            metricsCache.put(nodeId, snapshot);
            return snapshot;
        } catch (Exception ex) {
            log.debug("Agent metrics scrape failed url={}: {}", baseUrl, sanitizeError(ex.getMessage()));
            return null;
        }
    }

    public Optional<List<RunningDockerContainer>> listManagedContainers(InfraComputeNode node, String decryptedAgentToken) {
        if (node == null || !StringUtils.hasText(node.getAgentUrl()) || !StringUtils.hasText(decryptedAgentToken)) {
            return Optional.empty();
        }
        String baseUrl = normalizeAgentBaseUrl(node.getAgentUrl());
        if (baseUrl == null) {
            return Optional.empty();
        }
        try {
            HttpRequest req = authorizedGet(baseUrl + "/api/v1/containers", decryptedAgentToken, Duration.ofSeconds(6));
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return Optional.empty();
            }
            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode arr = root.isArray() ? root : root.path("containers");
            if (!arr.isArray()) {
                return Optional.empty();
            }
            List<RunningDockerContainer> result = new ArrayList<>();
            for (JsonNode item : arr) {
                result.add(
                    new RunningDockerContainer(
                        item.path("containerId").asText(""),
                        item.path("name").asText(""),
                        item.path("sessionIdLabel").asText(""),
                        item.path("usernameLabel").asText("")
                    )
                );
            }
            return Optional.of(result);
        } catch (Exception ex) {
            log.debug("Failed to list containers via agent for node {}: {}", node.getNodeCode(), sanitizeError(ex.getMessage()));
            return Optional.empty();
        }
    }

    public CachedNodeMetrics getCachedMetrics(UUID nodeId) {
        return nodeId == null ? null : metricsCache.get(nodeId);
    }

    public void putCachedMetrics(UUID nodeId, CachedNodeMetrics snapshot) {
        if (nodeId != null && snapshot != null) {
            metricsCache.put(nodeId, snapshot);
        }
    }

    public CachedNodeMetrics scrapeExporter(UUID nodeId, String exporterUrl) {
        if (nodeId == null || !StringUtils.hasText(exporterUrl)) {
            return null;
        }
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(exporterUrl.trim()))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return null;
            }
            CachedNodeMetrics parsed = parsePrometheusMetrics(resp.body(), Instant.now());
            metricsCache.put(nodeId, parsed);
            return parsed;
        } catch (Exception ex) {
            log.debug("Exporter scrape failed url={}: {}", exporterUrl, sanitizeError(ex.getMessage()));
            return null;
        }
    }

    public CachedNodeMetrics parsePrometheusMetrics(String body, Instant collectedAt) {
        Map<Integer, Integer> vramUsed = new LinkedHashMap<>();
        Map<Integer, Integer> util = new LinkedHashMap<>();
        Map<Integer, Integer> temp = new LinkedHashMap<>();
        Map<Integer, Integer> power = new LinkedHashMap<>();
        if (StringUtils.hasText(body)) {
            for (String line : body.split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                Matcher m = PROM_METRIC_LINE.matcher(trimmed);
                if (!m.find()) {
                    continue;
                }
                String metric = m.group(1);
                String labelsRaw = m.group(2);
                double val;
                try {
                    val = Double.parseDouble(m.group(3));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                Integer idx = extractDeviceIndex(labelsRaw);
                if (idx == null) {
                    continue;
                }
                String lower = metric.toLowerCase(Locale.ROOT);
                if (lower.contains("vram_used") || lower.contains("memory_used")) {
                    int mb = lower.contains("bytes") ? (int) Math.round(val / (1024.0 * 1024.0)) : (int) Math.round(val);
                    vramUsed.put(idx, mb);
                } else if (lower.contains("util") || lower.contains("busy")) {
                    util.put(idx, (int) Math.round(val));
                } else if (lower.contains("temp")) {
                    temp.put(idx, (int) Math.round(val));
                } else if (lower.contains("power")) {
                    power.put(idx, (int) Math.round(val));
                }
            }
        }
        Map<Integer, AcceleratorMetricSnapshot> map = new LinkedHashMap<>();
        var allIndices = new java.util.TreeSet<Integer>();
        allIndices.addAll(vramUsed.keySet());
        allIndices.addAll(util.keySet());
        allIndices.addAll(temp.keySet());
        allIndices.addAll(power.keySet());
        for (Integer idx : allIndices) {
            map.put(idx, new AcceleratorMetricSnapshot(idx, vramUsed.get(idx), util.get(idx), temp.get(idx), power.get(idx)));
        }
        return new CachedNodeMetrics(collectedAt != null ? collectedAt : Instant.now(), Map.copyOf(map));
    }

    private Integer extractDeviceIndex(String labelsRaw) {
        Matcher kv = LABEL_KV.matcher(labelsRaw);
        while (kv.find()) {
            String key = kv.group(1).toLowerCase(Locale.ROOT);
            if ("device".equals(key) || "dcu".equals(key) || "gpu".equals(key) || "index".equals(key) || "minor".equals(key)) {
                String val = kv.group(2).replaceAll("[^0-9]", "");
                if (!val.isEmpty()) {
                    return Integer.parseInt(val);
                }
            }
        }
        return null;
    }

    private HttpRequest authorizedGet(String url, String token, Duration timeout) {
        return HttpRequest.newBuilder(URI.create(url))
            .timeout(timeout)
            .header("Authorization", "Bearer " + token.trim())
            .header("Accept", "application/json")
            .GET()
            .build();
    }

    private NodeProbeResult failed(String message) {
        return new NodeProbeResult(false, message, null, null, null, null, null, null, null, null, null, null, null, false, List.of());
    }

    private String normalizeAgentBaseUrl(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return null;
        }
        try {
            URI uri = URI.create(trimmed);
            if (!StringUtils.hasText(uri.getHost())) {
                return null;
            }
            return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private String buildConnectionErrorMessage(String baseUrl, Exception ex) {
        boolean isLoopback = baseUrl.contains("://127.0.0.1") || baseUrl.contains("://localhost");
        Throwable root = ex;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        if (root instanceof ConnectException) {
            if (isLoopback) {
                return "无法连接 " + baseUrl + "（dts-platform 运行在容器内时 127.0.0.1 指向容器自身，请改用宿主机 IP 或 Agent 容器地址）";
            }
            return "无法连接节点 Agent (" + baseUrl + ")，请确认 dts-node-agent 已启动且端口可达";
        }
        return sanitizeError(ex.getMessage());
    }

    private String sanitizeError(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "节点 Agent 连接失败";
        }
        String sanitized = raw.replaceAll("Bearer\\s+[A-Za-z0-9._\\-]+", "Bearer [REDACTED]");
        return sanitized.length() > 300 ? sanitized.substring(0, 300) : sanitized;
    }

    private Integer intOrNull(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            return node.asInt();
        }
        if (node.isNumber()) {
            return (int) Math.round(node.asDouble());
        }
        return null;
    }

    private String textOrNull(String v) {
        return StringUtils.hasText(v) ? v.trim() : null;
    }
}
