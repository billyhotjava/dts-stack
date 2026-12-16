package com.yuzhi.dts.platform.service.compute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DcuHardwareProbeTest {

    @Test
    void probeUsesMeasuredCards() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var created = new ArrayList<JsonNode>();
        var deleted = new AtomicInteger();
        String mapping = """
            [{"busId":"0000:81:00.0","cardDevice":"/dev/dri/card4","renderDevice":"/dev/dri/renderD133","vramTotalMb":65536}]
            """;
        String inventory = """
            [{"deviceIndex":0,"busId":"0000:81:00.0","cardDevice":"/dev/dri/card4","renderDevice":"/dev/dri/renderD133",
            "vramTotalMb":65536,"model":"BW100","healthStatus":"HEALTHY"}]
            """;
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/containers", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                String response = "{}";
                if (path.endsWith("/create")) {
                    created.add(mapper.readTree(exchange.getRequestBody()));
                    response = "{\"Id\":\"" + "a".repeat(64) + "\"}";
                } else if (path.endsWith("/wait")) {
                    response = "{\"StatusCode\":0}";
                } else if (path.endsWith("/logs")) {
                    response = created.size() == 1 ? mapping : inventory;
                } else if ("DELETE".equals(exchange.getRequestMethod())) {
                    deleted.incrementAndGet();
                }
                byte[] content = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, content.length);
                exchange.getResponseBody().write(content);
            }
        });
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            var cards = new DcuHardwareProbe(client, url, mapper, "test-image").collect();
            assertThat(cards).hasSize(1);
            assertThat(cards.getFirst().deviceIndex()).isZero();
            assertThat(cards.getFirst().cardDevice()).isEqualTo("/dev/dri/card4");
            assertThat(created.getFirst().get("HostConfig").has("Devices")).isFalse();
            var host = created.getLast().get("HostConfig");
            assertThat(host.get("ReadonlyRootfs").asBoolean()).isTrue();
            assertThat(host.get("NetworkMode").asText()).isEqualTo("none");
            assertThat(host.get("Devices")).hasSize(3);
            for (var device : host.get("Devices")) {
                assertThat(device.get("PathOnHost").asText()).isIn("/dev/kfd", "/dev/dri/card4", "/dev/dri/renderD133");
                assertThat(device.get("CgroupPermissions").asText()).isEqualTo("r");
            }
            assertThat(deleted.get()).isEqualTo(2);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void probeAlwaysCleansUp() throws Exception {
        var deleted = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/containers", exchange -> {
            try (exchange) {
                if (exchange.getRequestURI().getPath().endsWith("/create")) {
                    byte[] content = ("{\"Id\":\"" + "f".repeat(64) + "\"}").getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(201, content.length);
                    exchange.getResponseBody().write(content);
                } else if ("DELETE".equals(exchange.getRequestMethod())) {
                    deleted.incrementAndGet();
                    exchange.sendResponseHeaders(204, -1);
                } else {
                    exchange.sendResponseHeaders(500, -1);
                }
            }
        });
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            var probe = new DcuHardwareProbe(client, url, new ObjectMapper(), "test-image");
            assertThatThrownBy(probe::collect).isInstanceOf(IllegalStateException.class).hasMessageContaining("500");
            assertThat(deleted.get()).isEqualTo(1);
        } finally {
            server.stop(0);
        }
    }
}
