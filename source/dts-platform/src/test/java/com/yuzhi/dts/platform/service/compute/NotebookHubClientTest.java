package com.yuzhi.dts.platform.service.compute;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class NotebookHubClientTest {

    @Test
    void deleteBodyRemovesNamedServer() throws Exception {
        var body = new AtomicReference<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/jupyter/hub/api/users/alice", exchange -> {
            try (exchange) {
                if (exchange.getRequestURI().getPath().endsWith("/servers/dts-a")) {
                    if (exchange.getRequestMethod().equals("DELETE")) {
                        body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    }
                    exchange.sendResponseHeaders(202, -1);
                } else {
                    exchange.sendResponseHeaders(409, -1);
                }
            }
        });
        server.start();
        try {
            NotebookHubClient client = new NotebookHubClient(new ObjectMapper());
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            assertThat(client.startNamedServer(base, "token", "alice", "dts-a", UUID.randomUUID(), "node", "cpu")).isFalse();
            assertThat(client.stopNamedServer(base + "/jupyter/", "token", "alice", "dts-a")).isFalse();
            assertThat(body.get()).isEqualTo("{\"remove\":true}");
        } finally {
            server.stop(0);
        }
    }
}
