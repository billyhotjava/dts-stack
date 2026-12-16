package com.yuzhi.dts.platform.service.compute;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.compute.ComputeNodeProbeAdapter.ProbedAccelerator;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StringUtils;

/** Executes a fixed, read-only inventory program using the preloaded DTK image only. */
final class DcuHardwareProbe {

    private final HttpClient client;
    private final String endpoint;
    private final ObjectMapper mapper;
    private final String image;
    private final String script;

    DcuHardwareProbe(HttpClient client, String endpoint, ObjectMapper mapper, String image) throws IOException {
        this.client = client;
        this.endpoint = endpoint;
        this.mapper = mapper;
        if (!StringUtils.hasText(image)) {
            throw new IllegalArgumentException("未配置加速卡探活镜像 IMAGE_DTS_JUPYTER_DCU");
        }
        this.image = image;
        this.script = new ClassPathResource("compute/dcu_probe.py").getContentAsString(StandardCharsets.UTF_8);
    }

    List<ProbedAccelerator> collect() throws IOException, InterruptedException {
        // First inspect kernel metadata with no DCU access. Only these exact paths can be passed to hy-smi.
        JsonNode mapping = runProbeContainer("mapping", List.of());
        if (!mapping.isArray() || mapping.isEmpty() || mapping.size() > 8) {
            throw new IllegalStateException("未取得可核验的 DRM 设备映射");
        }
        Set<String> paths = new HashSet<>();
        paths.add("/dev/kfd");
        Map<String, JsonNode> byBus = new LinkedHashMap<>();
        for (JsonNode card : mapping) {
            String bus = card.path("busId").asText();
            String device = card.path("cardDevice").asText();
            String render = card.path("renderDevice").asText();
            if (!device.matches("/dev/dri/card[0-9]+") || !render.matches("/dev/dri/renderD[0-9]+")
                || !bus.matches("[0-9a-f]{4}:[0-9a-f]{2}:[0-9a-f]{2}[.][0-7]")
                || !paths.add(device) || !paths.add(render) || byBus.put(bus, card) != null) {
                throw new IllegalStateException("DRM 设备路径或 PCI 地址异常");
            }
        }
        JsonNode inventory = runProbeContainer("inventory", paths.stream().sorted().toList());
        if (!inventory.isArray() || inventory.isEmpty()) {
            throw new IllegalStateException("hy-smi 未返回设备清单");
        }
        Set<Integer> indices = new HashSet<>();
        List<ProbedAccelerator> cards = new ArrayList<>();
        for (JsonNode result : inventory) {
            ProbedAccelerator card = mapper.treeToValue(result, ProbedAccelerator.class);
            JsonNode measured = byBus.remove(card.busId());
            if (measured == null || !result.path("deviceIndex").isInt() || !indices.add(card.deviceIndex())
                || card.deviceIndex() < 0 || card.deviceIndex() > 7
                || !measured.path("cardDevice").asText().equals(card.cardDevice())
                || !measured.path("renderDevice").asText().equals(card.renderDevice())
                || card.vramTotalMb() == null || card.vramTotalMb() <= 0) {
                throw new IllegalStateException("hy-smi 与 DRM 实测映射不一致");
            }
            cards.add(card);
        }
        return cards;
    }

    private JsonNode runProbeContainer(String operation, List<String> paths) throws IOException, InterruptedException {
        Map<String, Object> host = new LinkedHashMap<>();
        host.put("ReadonlyRootfs", true);
        host.put("NetworkMode", "none");
        host.put("CapDrop", List.of("ALL"));
        host.put("SecurityOpt", List.of("no-new-privileges"));
        host.put("Memory", 256 * 1024 * 1024);
        host.put("NanoCpus", 1_000_000_000);
        host.put("PidsLimit", 32);
        if (!paths.isEmpty()) {
            host.put("Devices", paths.stream().map(path -> Map.of(
                "PathOnHost", path, "PathInContainer", path, "CgroupPermissions", "r")).toList());
            host.put("GroupAdd", List.of("video", "render"));
        }
        var config = Map.of(
            "Image", image, "User", "1000:1000", "Tty", true,
            "Entrypoint", List.of("python3", "-B", "-c", script, operation),
            "Cmd", List.of(), "Labels", Map.of("dts.probe", "dcu"), "HostConfig", host
        );
        String id = mapper.readTree(invokeDocker("POST", "/containers/create", mapper.writeValueAsString(config))).path("Id").asText();
        if (!id.matches("[0-9a-f]{64}")) {
            throw new IllegalStateException("Docker 未返回有效的探针容器 ID");
        }
        String base = "/containers/" + id;
        // The close operation runs even if start, wait or log parsing fails.
        try (AutoCloseableProbe probe = () -> invokeDocker("DELETE", base + "?force=1&v=1", null)) {
            invokeDocker("POST", base + "/start", null);
            JsonNode wait = mapper.readTree(invokeDocker("POST", base + "/wait", null));
            if (wait.path("StatusCode").asInt(-1) != 0) {
                throw new IllegalStateException("只读探针执行失败，请检查镜像、hy-smi 及设备访问权限");
            }
            return mapper.readTree(invokeDocker("GET", base + "/logs?stdout=1&tail=1", null));
        }
    }

    @FunctionalInterface
    private interface AutoCloseableProbe extends AutoCloseable {
        @Override
        void close() throws IOException, InterruptedException;
    }

    private String invokeDocker(String method, String path, String data) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint + path))
            .timeout(Duration.ofSeconds(path.endsWith("/wait") ? 10 : 5))
            .header("Content-Type", "application/json")
            .method(method, data == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(data))
            .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("Docker 探针调用失败 (HTTP " + response.statusCode() + ")");
        }
        return response.body();
    }
}
