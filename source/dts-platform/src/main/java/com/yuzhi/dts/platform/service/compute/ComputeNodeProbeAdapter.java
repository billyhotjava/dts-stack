package com.yuzhi.dts.platform.service.compute;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.compute.InfraComputeNode;
import com.yuzhi.dts.platform.service.compute.dto.ComputeNodeDtos.AcceleratorMetricSnapshot;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Probes Docker mTLS compute nodes and scrapes dcu-exporter metrics with short-lived in-memory caching.
 */
@Component
public class ComputeNodeProbeAdapter {

    private static final Logger log = LoggerFactory.getLogger(ComputeNodeProbeAdapter.class);
    private static final Pattern PROM_METRIC_LINE = Pattern.compile(
        "^([a-zA-Z_:][a-zA-Z0-9_:]*)\\{([^}]*)\\}\\s+([0-9eE.+-]+)"
    );
    private static final Pattern LABEL_KV = Pattern.compile("([a-zA-Z_][a-zA-Z0-9_]*)=\"([^\"]*)\"");

    private final ObjectMapper objectMapper;
    private final Map<UUID, CachedNodeMetrics> metricsCache = new ConcurrentHashMap<>();

    public ComputeNodeProbeAdapter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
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
        Integer cpuCoresTotal,
        Integer memoryTotalGb,
        String osVersion,
        String dockerVersion,
        String driverVersion,
        String dtkVersion,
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

    public NodeProbeResult probeNode(InfraComputeNode node, String decryptedTlsJson) {
        if (node == null || !StringUtils.hasText(node.getDockerEndpoint())) {
            return new NodeProbeResult(false, "节点未配置 Docker 端点（手工档案模式）", null, null, null, null, null, null, true, List.of());
        }
        String baseUrl = toHttpsBaseUrl(node.getDockerEndpoint());
        try {
            HttpClient client = buildClient(baseUrl, decryptedTlsJson);
            HttpRequest infoReq = HttpRequest.newBuilder(URI.create(baseUrl + "/info"))
                .timeout(Duration.ofSeconds(8))
                .GET()
                .build();
            HttpResponse<String> infoResp = client.send(infoReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (infoResp.statusCode() < 200 || infoResp.statusCode() >= 300) {
                return new NodeProbeResult(
                    false,
                    "Docker 端点返回异常状态码: HTTP " + infoResp.statusCode(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    List.of()
                );
            }
            JsonNode info = objectMapper.readTree(infoResp.body());
            Integer cores = info.has("NCPU") && info.path("NCPU").isInt() ? info.path("NCPU").asInt() : null;
            Integer memGb = info.has("MemTotal") && info.path("MemTotal").isNumber()
                ? (int) Math.round(info.path("MemTotal").asLong() / (1024.0 * 1024.0 * 1024.0))
                : null;
            String osVersion = textOrNull(info.path("OperatingSystem").asText(null));
            String dockerVersion = textOrNull(info.path("ServerVersion").asText(null));

            // Scrape dcu-exporter metrics if configured (also refreshes live accelerator cache)
            List<ProbedAccelerator> probedAccs = new ArrayList<>();
            if (StringUtils.hasText(node.getDcuExporterUrl())) {
                CachedNodeMetrics scraped = scrapeExporter(node.getId(), node.getDcuExporterUrl());
                if (scraped != null) {
                    probedAccs.addAll(extractAcceleratorsFromMetrics(scraped, node.getExpectedDcuModel()));
                }
            }
            return new NodeProbeResult(
                true,
                null,
                cores,
                memGb,
                osVersion,
                dockerVersion,
                node.getDriverVersion(),
                node.getDtkVersion(),
                true,
                probedAccs
            );
        } catch (Exception ex) {
            String safeMessage = sanitizeError(ex.getMessage());
            log.warn("Compute node probe failed nodeCode={}: {}", node.getNodeCode(), safeMessage);
            return new NodeProbeResult(false, safeMessage, null, null, null, null, null, null, false, List.of());
        }
    }

    public List<RunningDockerContainer> listManagedContainers(InfraComputeNode node, String decryptedTlsJson) {
        if (node == null || !StringUtils.hasText(node.getDockerEndpoint())) {
            return List.of();
        }
        String baseUrl = toHttpsBaseUrl(node.getDockerEndpoint());
        try {
            HttpClient client = buildClient(baseUrl, decryptedTlsJson);
            String filters = java.net.URLEncoder.encode("{\"label\":[\"dts.session-id\"]}", StandardCharsets.UTF_8);
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/containers/json?all=false&filters=" + filters))
                .timeout(Duration.ofSeconds(6))
                .GET()
                .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return List.of();
            }
            JsonNode arr = objectMapper.readTree(resp.body());
            if (!arr.isArray()) {
                return List.of();
            }
            List<RunningDockerContainer> result = new ArrayList<>();
            for (JsonNode item : arr) {
                String cid = item.path("Id").asText("");
                String name = item.path("Names").isArray() && !item.path("Names").isEmpty()
                    ? item.path("Names").get(0).asText("")
                    : "";
                JsonNode labels = item.path("Labels");
                String sessionId = labels.path("dts.session-id").asText("");
                String username = labels.path("dts.username").asText("");
                result.add(new RunningDockerContainer(cid, name, sessionId, username));
            }
            return result;
        } catch (Exception ex) {
            log.debug("Failed to list Docker containers for node {}: {}", node.getNodeCode(), sanitizeError(ex.getMessage()));
            return List.of();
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
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(exporterUrl.trim()))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return null;
            }
            CachedNodeMetrics parsed = parsePrometheusMetrics(resp.body(), Instant.now());
            metricsCache.put(nodeId, parsed);
            return parsed;
        } catch (Exception ex) {
            log.debug("dcu-exporter scrape failed url={}: {}", exporterUrl, sanitizeError(ex.getMessage()));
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
                String lower = metric.toLowerCase(java.util.Locale.ROOT);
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
            String key = kv.group(1).toLowerCase(java.util.Locale.ROOT);
            if ("device".equals(key) || "dcu".equals(key) || "gpu".equals(key) || "index".equals(key) || "minor".equals(key)) {
                String val = kv.group(2).replaceAll("[^0-9]", "");
                if (!val.isEmpty()) {
                    return Integer.parseInt(val);
                }
            }
        }
        return null;
    }

    private List<ProbedAccelerator> extractAcceleratorsFromMetrics(CachedNodeMetrics scraped, String defaultModel) {
        List<ProbedAccelerator> list = new ArrayList<>();
        for (Integer idx : scraped.byDeviceIndex().keySet()) {
            list.add(
                new ProbedAccelerator(
                    idx,
                    null,
                    null,
                    null,
                    null,
                    StringUtils.hasText(defaultModel) ? defaultModel : "BW100-E5x16",
                    65536,
                    "HEALTHY"
                )
            );
        }
        return list;
    }

    private HttpClient buildClient(String baseUrl, String decryptedTlsJson) throws Exception {
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5));
        if (baseUrl.startsWith("https://") && StringUtils.hasText(decryptedTlsJson)) {
            JsonNode tls = objectMapper.readTree(decryptedTlsJson);
            String caPem = tls.path("caCert").asText(null);
            String certPem = tls.path("clientCert").asText(null);
            String keyPem = tls.path("clientKey").asText(null);
            if (StringUtils.hasText(caPem) && StringUtils.hasText(certPem) && StringUtils.hasText(keyPem)) {
                builder.sslContext(buildMtlsContext(caPem, certPem, keyPem));
            }
        }
        return builder.build();
    }

    private SSLContext buildMtlsContext(String caPem, String certPem, String keyPem) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        Certificate caCert = cf.generateCertificate(new ByteArrayInputStream(caPem.getBytes(StandardCharsets.UTF_8)));
        Certificate clientCert = cf.generateCertificate(new ByteArrayInputStream(certPem.getBytes(StandardCharsets.UTF_8)));

        KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        trustStore.load(null, null);
        trustStore.setCertificateEntry("docker-ca", caCert);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trustStore);

        PrivateKey privateKey = parsePkcs8PrivateKey(keyPem);
        KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        keyStore.load(null, null);
        keyStore.setKeyEntry("docker-client", privateKey, new char[0], new Certificate[] { clientCert });
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, new char[0]);

        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return ctx;
    }

    private PrivateKey parsePkcs8PrivateKey(String pem) throws Exception {
        String normalized = pem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replaceAll("\\s+", "");
        byte[] der = Base64.getDecoder().decode(normalized);
        KeyFactory kf = KeyFactory.getInstance("RSA");
        return kf.generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private String toHttpsBaseUrl(String endpoint) {
        String trimmed = endpoint.trim();
        if (trimmed.startsWith("tcp://")) {
            trimmed = "https://" + trimmed.substring("tcp://".length());
        } else if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            trimmed = "https://" + trimmed;
        }
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private String sanitizeError(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "节点连接失败";
        }
        String sanitized = raw.replaceAll("-----BEGIN [^-]+-----[\\s\\S]*?-----END [^-]+-----", "[REDACTED_CERT]");
        return sanitized.length() > 300 ? sanitized.substring(0, 300) : sanitized;
    }

    private String textOrNull(String v) {
        return StringUtils.hasText(v) ? v.trim() : null;
    }
}
