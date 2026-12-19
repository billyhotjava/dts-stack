package com.yuzhi.dts.platform.service.compute;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.yuzhi.dts.platform.domain.compute.InfraComputeNode;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ComputeNodeProbeAdapterTest {

    @Test
    void probeNodeParsesAgentHardwareAndMetricsWithBearerToken() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/hardware", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!"Bearer valid-token".equals(auth)) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            byte[] body = (
                "{" +
                "\"arch\":\"x86_64\"," +
                "\"cpuModel\":\"Intel Xeon W-10885M\"," +
                "\"cpuSockets\":2," +
                "\"cpuCoresTotal\":16," +
                "\"memoryTotalGb\":64," +
                "\"osVersion\":\"Ubuntu 24.04 LTS\"," +
                "\"dockerVersion\":\"28.5.2\"," +
                "\"localStorageDesc\":\"sda 1T NVMe\"," +
                "\"networkDesc\":\"eth0 10.0.0.10/24 10GbE\"," +
                "\"sharedMountOk\":true," +
                "\"accelerators\":[{" +
                "\"deviceIndex\":0,\"busId\":\"0000:01:00.0\",\"cardDevice\":\"/dev/dri/card1\"," +
                "\"renderDevice\":\"/dev/dri/renderD129\",\"model\":\"Accel-X\",\"vramTotalMb\":65536," +
                "\"healthStatus\":\"HEALTHY\",\"vramUsedMb\":2048,\"utilizationPct\":35,\"temperatureC\":48,\"powerWatts\":120" +
                "}]" +
                "}"
            ).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.createContext("/api/v1/containers", exchange -> {
            byte[] body = (
                "{\"containers\":[{\"containerId\":\"cid-1\",\"name\":\"/dts-nb-alice-1\"," +
                "\"sessionIdLabel\":\"sess-1\",\"usernameLabel\":\"alice\"}]}"
            ).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            ComputeNodeProbeAdapter adapter = new ComputeNodeProbeAdapter(new ObjectMapper());
            InfraComputeNode node = new InfraComputeNode();
            node.setId(UUID.randomUUID());
            node.setNodeCode("node-test");
            node.setAgentUrl("http://127.0.0.1:" + port);
            node.setSharedMountPath("/mnt/dts-shared");

            var unauthorized = adapter.probeNode(node, "wrong-token");
            assertThat(unauthorized.reachable()).isFalse();
            assertThat(unauthorized.errorMessage()).contains("Token 认证失败");

            var ok = adapter.probeNode(node, "valid-token");
            assertThat(ok.reachable()).isTrue();
            assertThat(ok.cpuModel()).isEqualTo("Intel Xeon W-10885M");
            assertThat(ok.cpuSockets()).isEqualTo(2);
            assertThat(ok.cpuCoresTotal()).isEqualTo(16);
            assertThat(ok.memoryTotalGb()).isEqualTo(64);
            assertThat(ok.osVersion()).isEqualTo("Ubuntu 24.04 LTS");
            assertThat(ok.dockerVersion()).isEqualTo("28.5.2");
            assertThat(ok.localStorageDesc()).isEqualTo("sda 1T NVMe");
            assertThat(ok.accelerators()).hasSize(1);
            assertThat(ok.accelerators().get(0).model()).isEqualTo("Accel-X");

            var cached = adapter.getCachedMetrics(node.getId());
            assertThat(cached).isNotNull();
            assertThat(cached.byDeviceIndex().get(0).vramUsedMb()).isEqualTo(2048);
            assertThat(cached.byDeviceIndex().get(0).temperatureC()).isEqualTo(48);

            var containers = adapter.listManagedContainers(node, "valid-token");
            assertThat(containers).isPresent();
            assertThat(containers.get()).hasSize(1);
            assertThat(containers.get().get(0).sessionIdLabel()).isEqualTo("sess-1");
        } finally {
            server.stop(0);
        }
    }
}
