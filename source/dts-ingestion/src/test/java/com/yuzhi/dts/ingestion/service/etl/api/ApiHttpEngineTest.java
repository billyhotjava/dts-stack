package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.util.unit.DataSize;

class ApiHttpEngineTest {

    private static final String TEST_KEYSTORE_BASE64 =
        "MIIKyAIBAzCCCnIGCSqGSIb3DQEHAaCCCmMEggpfMIIKWzCCBbIGCSqGSIb3DQEHAaCCBaMEggWfMIIFmzCCBZcGCyqGSIb3DQEMCgECoIIFQDCCBTwwZgYJKoZIhvcNAQUNMFkwOAYJKoZIhvcNAQUMMCsEFF0iQpatiOY4gg4EQvnmyfGTxWeCAgInEAIBIDAMBggqhkiG9w0CCQUAMB0GCWCGSAFlAwQBKgQQVexEYTY+krNyODrnYMcdhASCBNA8CfiOsqRFRBcOVQjtyxHJEGVntpzq9PtTZxYFL7DtVpvrIDZBEHsg78S8LYVXliA9TWIBVGODXVcDx2o/jkyqoK+WPFY3d/rPoUHxDXPNIcWHxzrGJ/ODW6D/v9Al/1u6seyxy1fO11HXrJLx97g3kQlXlG3sBEw7EoguoGQnRDfzYSoCOOHvl7Ikz/0IzEwXEkhrkGQogiqcJBPJAoauh3I216hbS6NZ0EhSYRwTLdw2pa/owiS6tPcdcVZamW3LzMiLA/goqYaJlN8vIJzCIrYJxtne5wUezwtAj2qTA48CD7Gg23AV2ihNQ8eCa3Y2EYuDT9E1RTXdxH+sQ/Qpz8nCdNXVSYuyJHtyWB5ZygjAPiR4/TPGh7cP0xyq14wdToHb/Ohx2Aohbodew+Q4cJaquLLGxJF1z4Jzv7/MigQRpDWq9PBnf/vHBM5TGnWzJHLBYdLqbbPN0EHRJK0y2rXJj8ntRizb5ErStrPLFXwhwsaWcJ/x20ZD2LXxU7b1yrVlh7ehJFlw6bC8N8dID0MlZBQvHr7/HS3kSrt47uWSbuAkgaq5FnwQZxMhen9dGmAO6y95q5/XyYlFRnjkgXg7SWJ9lFYd1/9QpXInFMlr0+3/cA2WDqgUkVY164grXTOWK8kqSBzs3qnP0R1IKdTDN6Xs/k9gi+/bMc+lVSn9v2tG4kyQmJpXUna7uVWoCwwYVwcOpAk4vRLBRHKKEnP+iuwvEFGSwAyfU7PU5TNU0OKlDAw8nEWpxJDgGJfCVPwhKZdiGeOl31B+t6YcGz0+J0Yby1a6AbW+PFmIbpeNtSoaR1cVJJzOBAYSoZWuBvwoE8xSCWTMzFHVW93bb2B8ac9uuHEH2M2KVBjaAssX+G7PMI4c7JTOEP1WmuvSM3YBCkPyr40CJhb9OOEPLuxTR9QAnUQnnX+Cxa9ovOUQgsypijbS9+/Wk6YgpzLEni71dJOOpNk0sAVvBmp/htDZtZFxDFkazeqKXY/cSebjTcv6PNsPSvR0gZOFeEJ7xQEO5UePhNZOy30l2b3mYbakjxyR9S8jk+xg7X0rV06dEqIAo6t+njxT+oQvJzrfUPZaCWDHiPXQHTX0lOQvoVd2NHXBoUiUjJTMtmM63r9ji5BuEv6QrZbiq2BXx+PSPHmsQlXVKnQ09Z6mfLPV97xoOx+9OcrcqwaEfc6bycfaK42zFKQzWpSGgtDMSyZyTEZTpPH9aaflM17H9nZkctOBt7sTwQdhbWR26+wlDSYtPW/Lp7vA54XZKW6PUkBHPoCElVT4OAZSsR77rNScCbVpvgBZZSsEhGwkXMxcltJQbOSuYk/BaSTABmQz4nqH+BMTUbku7nVZAqpS31ksdSKHDRqmnYPoEke6K+4igEfrh2pc2gIyANUMlI/RAgoWmp1CMBIgzeaIlng3pgClIwy/m6HcmRKnHtoYSyCJSvtGOZQhiwxUydALUPFSZTur6/eJ4kCMPRAa49LERAgz82xjo24dz1yHPIIbD7tPSqQ/JCgCtUtWUOUXsX+woFQ999IQYfrBYyX3dzaNN9AsbqM726/ItjtJxNM6tDAAQGTIIp9SJAeOvrkWBBCkCxIdl1MECBQSeLMsZjv+fWM+TlKaDH6owP7E49GlMvm9ZzFEMB8GCSqGSIb3DQEJFDESHhAAYQBwAGkALQB0AGUAcwB0MCEGCSqGSIb3DQEJFTEUBBJUaW1lIDE3ODEyNDQzNTc3NjkwggShBgkqhkiG9w0BBwagggSSMIIEjgIBADCCBIcGCSqGSIb3DQEHATBmBgkqhkiG9w0BBQ0wWTA4BgkqhkiG9w0BBQwwKwQU0lI0R71EHov9bPlgeDPUbqrwVwECAicQAgEgMAwGCCqGSIb3DQIJBQAwHQYJYIZIAWUDBAEqBBCtEDUUIk75yOQps6wUPBFugIIEEINsCUjjQJnW+02ffPvnMSZ2omq+GXurAuPM1pw0aI4VarVnHnX8XGB8/FoVJQ0MNe5xAcCBWEaIMrBjpbYUqNpkbM0BUjfgRIOe4/KAAPCY0RwtNWZmxlZnO0QtBFNB2jIc5wSl5QYhM7KwHZFLbk4d+ffwMulG/ZxJqbQdB6YWXPoVTjNrzh4zC2IvxGJ3+ZvFyELp7xhrabv2IXsgv9vgdfrUjG8x88D9jM91o0ETFGHqbVZnEIXvzdHYB+7psPXP6zmRlVC+33H3lN5P89MH5zEq3Q/BIzQihZM8GjQNHDFyFd9OKY7PK0Jb3k4pyGkQMj/97VeZoRpMH6gwbohhBQoaYob/Kj5CbCcC5x+BWqt3Yt0DlVAuvXfoq6YriGmms/9bmHY6YjY0/F3AzG0lWQe4dzlMT57/o488Cqr54FVFnioMjSfrnOOKqUxDOa9Q1BU4l4Z/QWox+UQnQVmrOVnrJJ8dXspoHRrxrsI6SMOtrc9XTVjKuXYiuCqkpw5EcBsynQY4qHrIlPufqdasErDE8zyBCFrZ+jmAq/BB7tjS755WZwGFnkQpwSJj1fp5jVaYjFzBhUZHWUgsObTASE4dyNuwlXQ3FLUoMH1d3GMMgSW7bZn7WKAYD1cgRMCqRojL0Au9X+q1LgvQC6E77FcqIkI8d0KeY6Ua3whmVgFpeKmEp98M72QLRRgB/335IuTQa0WUcm1d2xw2mduwiS8A4GfLkCjwvKyUi3Le8tlkW8k9A5Vtru77SCYotyfX1IS8Cj0r6wtoQltfo2Ikt8yppxzQENhx8ev/atFJSL1WLPujsvjOpzkMXdBaJXLBerEBv+kw0Y3e2fSNRoQheyHTy2OJVpdXd0N86YCvZiKS3mK3BXawcHSrgtKMMdRXg4i3LG/5x17cEBhy4MV8YmiUi9A6w6TMt1G4BYhQuTu8oYD/pEj5PeEP7lf9mv2fIWbIrz4rsdD91Z1I/fdPp0TuB/mgWsFhLa5Lrrx+vqCXInogLwqDWBw5ObPGMRor5jRJvxHMJvR0slrOl3mXYhWgwIqJ42CExGt1mLy9cntAtNF0ZdJa05X+kxyGbXwQmBBYPsS9KRQOZMMVgB5mtqs6Vgwkn+NozZP/IKil8FKqdMwNFg3WVGYGWgxU8zCjN5jwMfURf8p1v7RoDMCjox+XgxA0tWZHc0i/k9SyYiBIPYpYKrF5w7Hsq/HyZzwXYnmIEGkaoLrYEbtkF2dGeKc0tHNxROTnpZCpAJv5wgF/GQi68YKovZAZ9yYGziux0BhTBBvoMioVPf7G5b1YADN5F2C6I1vTDiS0OfxSp4/Cz4Lk8K6KC4e6FQKDxp5iP51Z+iYOwfKnWEtdao59khZUhhegQoEv8jjeBXujME0wMTANBglghkgBZQMEAgEFAAQgpvVcl7rxzLleOYQhfaHnDzzeNiwDAQwCgjRYYSwCQBAEFNb3cWJmOqyOM7HZEHP5gDigG73QAgInEA==";
    private static final char[] TEST_KEYSTORE_PASSWORD = "changeit".toCharArray();

    private HttpServer server;
    private ExecutorService serverExecutor;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            serverExecutor = null;
        }
    }

    @Test
    void execute_shouldUseConfiguredDefaultMaxResponseBytes() throws Exception {
        startServer(exchange -> write(exchange, 200, "12345"));
        ApiProperties properties = testProperties();
        properties.setMaxResponseBytes(DataSize.ofBytes(4));
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, properties, InetAddress::getAllByName, true);

        assertThatThrownBy(() -> engine.execute(plan(Map.of(), Map.of(), Map.of("path", "/orders"))))
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_RESPONSE_TOO_LARGE");
    }

    @Test
    void execute_shouldBlockHttpWhenGlobalPolicyDisallowsIt() throws Exception {
        startServer(exchange -> write(exchange, 200, "ok"));
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, new ApiProperties());

        assertThatThrownBy(() -> engine.execute(plan(Map.of(), Map.of(), Map.of("path", "/orders"))))
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_BLOCKED_URL");
    }

    @Test
    void execute_shouldRejectLoopbackIpBaseUrlUnlessHostIsExplicitlyAllowed() {
        ApiProperties properties = new ApiProperties();
        properties.setAllowHttp(true);
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, properties);

        assertThatThrownBy(() ->
            engine.execute(
                planWithBaseUrl("http://127.0.0.1:1", Map.of(), Map.of("maxRetries", 0), Map.of(), Map.of("path", "/orders"))
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_BLOCKED_URL");
    }

    @Test
    void execute_shouldRejectHostnameResolvingToLoopbackUnlessHostIsExplicitlyAllowed() {
        ApiProperties properties = new ApiProperties();
        properties.setAllowHttp(true);
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, properties);

        assertThatThrownBy(() ->
            engine.execute(
                planWithBaseUrl("http://localhost:1", Map.of(), Map.of("maxRetries", 0), Map.of(), Map.of("path", "/orders"))
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_BLOCKED_URL");
    }

    @Test
    void resolveTarget_shouldRejectIpv6UniqueLocalAddressEvenWhenHostIsAllowed() throws Exception {
        ApiProperties properties = new ApiProperties();
        properties.setAllowHttp(true);
        properties.setAllowedHosts(List.of("api.internal.example"));
        ApiHttpEngine engine = new ApiHttpEngine(
            duration -> {},
            properties,
            host -> new InetAddress[] { InetAddress.getByName("fc00::1") },
            false
        );

        assertThatThrownBy(() -> engine.resolveTarget("api.internal.example"))
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_BLOCKED_URL");
    }

    @Test
    void privateTargetsMustMatchHostPortAndConnectionOrigin() throws Exception {
        ApiProperties properties = new ApiProperties();
        properties.setPrivateTargets(List.of("erp.example.test:8443", "erp.example.test:8080"));
        InetAddress privateIp = InetAddress.getByName("10.18.24.7");
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, properties, host -> new InetAddress[] {privateIp}, false);
        String base = "https://erp.example.test:8443";

        var target = engine.resolveTarget(URI.create(base + "/orders"), Map.of("baseUrl", base));
        assertThat(new ApiHttpEngine.PinnedDnsResolver(target).resolve("erp.example.test")).containsExactly(privateIp);

        for (String disallowed : List.of("https://erp.example.test:443", "https://alias.example.test:8443")) {
            assertThatThrownBy(() -> engine.resolveTarget(URI.create(disallowed), Map.of("baseUrl", disallowed)))
                .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");
        }
        assertThatThrownBy(() -> engine.resolveTarget(URI.create(base), Map.of("baseUrl", "https://other.example.test:8443")))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");

        var http = URI.create("http://erp.example.test:8080");
        assertThatThrownBy(() -> engine.resolveTarget(http, Map.of("baseUrl", http.toString())))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");
        assertThat(engine.resolveTarget(http, Map.of("baseUrl", http.toString(), "requestPolicy", Map.of("allowHttp", true))).addresses())
            .containsExactly(privateIp);
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.18.24.7", "[fd7a:115c:a1e0::7]", "100.83.24.7"})
    void privateTargetsAreOptionalForSameOriginManagedConnections(String host) throws Exception {
        URI endpoint = URI.create("http://" + host + ":8081");
        InetAddress address = InetAddress.getByName(host);
        ApiProperties properties = new ApiProperties();
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, properties, name -> new InetAddress[] {address}, false);
        Map<String, Object> source = Map.of(
            "sourceDataSourceId", "erp-test", "baseUrl", endpoint.toString(), "requestPolicy", Map.of("allowHttp", true)
        );
        assertThat(engine.resolveTarget(endpoint, source).addresses()).containsExactly(address);

        assertThatThrownBy(() -> engine.resolveTarget(endpoint, Map.of("baseUrl", endpoint.toString(), "requestPolicy", Map.of("allowHttp", true))))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");
        assertThatThrownBy(() -> engine.resolveTarget(endpoint, Map.of("sourceDataSourceId", "erp-test", "baseUrl", endpoint.toString())))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");
        assertThatThrownBy(() -> engine.resolveTarget(URI.create("http://" + host + ":8082"), source))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");

        properties.setPrivateTargets(List.of(host + ":8081"));
        assertThat(engine.resolveTarget(endpoint, source).addresses()).containsExactly(address);
        properties.setPrivateTargets(List.of(host + ":8082"));
        assertThatThrownBy(() -> engine.resolveTarget(endpoint, source))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");
    }

    @Test
    void privateTargetsRejectAnyUnsafeDnsAnswerEvenForAnApprovedEndpoint() throws Exception {
        ApiProperties properties = new ApiProperties();
        properties.setPrivateTargets(List.of("erp.example.test:8443"));
        String base = "https://erp.example.test:8443";
        InetAddress privateIp = InetAddress.getByName("10.18.24.7");

        for (String unsafe : List.of(
            "127.0.0.1", "169.254.1.2", "239.0.0.1", "93.184.216.34",
            "100.100.0.1", "100.100.100.100", "100.100.100.200", "100.115.93.1",
            "fd00:ec2::254", "fd7a:115c:a1e0::53"
        )) {
            var unsafeIp = InetAddress.getByName(unsafe);
            for (ApiProperties policy : List.of(properties, new ApiProperties())) {
                ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, policy, host -> new InetAddress[] {privateIp, unsafeIp}, false);
                assertThatThrownBy(() -> engine.resolveTarget(URI.create(base), Map.of("baseUrl", base, "sourceDataSourceId", "erp-test")))
                    .as("Unsafe DNS answer %s", unsafe)
                    .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");
            }
        }

        var publicIp = InetAddress.getByName("93.184.216.34");
        ApiHttpEngine publicDns = new ApiHttpEngine(duration -> {}, properties, host -> new InetAddress[] {publicIp}, false);
        assertThatThrownBy(() -> publicDns.resolveTarget(URI.create(base), Map.of("baseUrl", base)))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");
        var publicUri = URI.create("https://public.example.test");
        assertThat(publicDns.resolveTarget(publicUri, Map.of("baseUrl", publicUri.toString())).addresses()).containsExactly(publicIp);
    }

    @Test
    void pinnedDnsResolver_shouldUseOnlyValidatedSnapshotAcrossRebindingAttempt() throws Exception {
        AtomicInteger resolutions = new AtomicInteger();
        InetAddress publicAddress = InetAddress.getByName("93.184.216.34");
        InetAddress reboundAddress = InetAddress.getByName("fc00::1");
        ApiProperties properties = new ApiProperties();
        properties.setAllowedHosts(List.of("api.example"));
        ApiHttpEngine engine = new ApiHttpEngine(
            duration -> {},
            properties,
            host -> resolutions.incrementAndGet() == 1
                ? new InetAddress[] { publicAddress }
                : new InetAddress[] { reboundAddress },
            false
        );

        ApiHttpEngine.ResolvedTarget target = engine.resolveTarget("api.example");
        ApiHttpEngine.PinnedDnsResolver pinned = new ApiHttpEngine.PinnedDnsResolver(target);

        assertThat(pinned.resolve("api.example")).containsExactly(publicAddress);
        assertThat(pinned.resolve("api.example")).containsExactly(publicAddress);
        assertThat(resolutions).hasValue(1);
    }

    @Test
    void execute_shouldAllowSelfSignedHttpsWhenVerifyTlsIsFalse() throws Exception {
        startHttpsServer(exchange -> write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}]}}"));
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            planWithBaseUrl(
                "https://127.0.0.1:" + server.getAddress().getPort(),
                Map.of(),
                Map.of("maxRetries", 0),
                Map.of("tls", Map.of("verifyTls", false)),
                Map.of("path", "/orders", "recordPath", "$.data.items")
            )
        );

        assertThat(results).hasSize(1);
        assertThat(results.get(0).records()).hasSize(1);
    }

    @Test
    void execute_shouldRejectSelfSignedHttpsByDefault() throws Exception {
        startHttpsServer(exchange -> write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}]}}"));
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() ->
            engine.execute(
                planWithBaseUrl(
                    "https://127.0.0.1:" + server.getAddress().getPort(),
                    Map.of(),
                    Map.of("maxRetries", 0),
                    Map.of(),
                    Map.of("path", "/orders", "recordPath", "$.data.items")
                )
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_NETWORK");
    }

    @Test
    void execute_shouldTrustCustomCaPemFromSecrets() throws Exception {
        startHttpsServer(exchange -> write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}]}}"));
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            planWithBaseUrl(
                "https://127.0.0.1:" + server.getAddress().getPort(),
                Map.of(),
                Map.of("maxRetries", 0),
                Map.of("tls", Map.of("caSecretRef", "serverCaPem"), "secrets", Map.of("serverCaPem", testServerCertificatePem())),
                Map.of("path", "/orders", "recordPath", "$.data.items")
            )
        );

        assertThat(results).hasSize(1);
        assertThat(results.get(0).records()).hasSize(1);
    }

    @Test
    void execute_shouldRejectResponseLargerThanRequestPolicy() throws Exception {
        startServer(exchange -> write(exchange, 200, "12345"));
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() -> engine.execute(plan(Map.of("maxResponseBytes", 4), Map.of(), Map.of("path", "/orders"))))
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_RESPONSE_TOO_LARGE");
    }

    @Test
    void execute_shouldKeepRedirectsDisabledByDefault() throws Exception {
        startServer(exchange -> {
            exchange.getResponseHeaders().add("Location", "/orders");
            write(exchange, 302, "");
        });
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() -> engine.execute(plan(Map.of(), Map.of(), Map.of("path", "/redirect"))))
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_REDIRECT");
    }

    @Test
    void execute_shouldFollowRedirectOnlyAfterValidatingEachHop() throws Exception {
        startServer(exchange -> {
            if ("/redirect".equals(exchange.getRequestURI().getPath())) {
                exchange.getResponseHeaders().add("Location", "/orders");
                write(exchange, 302, "");
                return;
            }
            write(exchange, 200, "ok");
        });
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(Map.of("followRedirects", true), Map.of(), Map.of("path", "/redirect"))
        );

        assertThat(results).hasSize(1);
        assertThat(results.get(0).uri().getPath()).isEqualTo("/orders");
        assertThat(results.get(0).attempts()).isEqualTo(2);
    }

    @Test
    void execute_shouldNotRetryPostWithoutStableIdempotencyKey() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        startServer(exchange -> {
            attempts.incrementAndGet();
            write(exchange, 500, "server-error");
        });
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() -> engine.execute(
            plan(Map.of(), Map.of("maxRetries", 2), Map.of("path", "/orders", "method", "POST", "bodyTemplate", "{}"))
        ))
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_SERVER");
        assertThat(attempts).hasValue(1);
    }

    @Test
    void execute_shouldRetryPostWithStableIdempotencyKey() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        startServer(exchange -> {
            if (attempts.incrementAndGet() == 1) {
                write(exchange, 500, "server-error");
                return;
            }
            write(exchange, 200, "ok");
        });
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of("maxRetries", 1),
                Map.of(
                    "path", "/orders",
                    "method", "POST",
                    "bodyTemplate", "{}",
                    "headers", Map.of("Idempotency-Key", "task-41-stable-key")
                )
            )
        );

        assertThat(results.get(0).attempts()).isEqualTo(2);
        assertThat(attempts).hasValue(2);
    }

    @Test
    void execute_shouldFailClosedWhenAllowedHostCannotResolve() {
        ApiProperties properties = new ApiProperties();
        properties.setAllowHttp(true);
        properties.setAllowedHosts(List.of("dts-unresolvable.invalid"));
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, properties);

        assertThatThrownBy(() -> engine.execute(
            planWithBaseUrl(
                "http://dts-unresolvable.invalid/orders",
                Map.of(),
                Map.of("maxRetries", 0),
                Map.of(),
                Map.of("path", "/orders")
            )
        ))
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_BLOCKED_URL");
    }

    @Test
    void execute_shouldRetry429UsingRetryAfterHeader() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        startServer(exchange -> {
            if (attempts.incrementAndGet() == 1) {
                exchange.getResponseHeaders().add("Retry-After", "0");
                write(exchange, 429, "later");
                return;
            }
            write(exchange, 200, "ok");
        });
        List<Duration> sleeps = new ArrayList<>();
        ApiHttpEngine engine = engine(sleeps::add);

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(Map.of(), Map.of("maxRetries", 1), Map.of("path", "/orders"))
        );

        assertThat(results).hasSize(1);
        assertThat(results.get(0).statusCode()).isEqualTo(200);
        assertThat(results.get(0).attempts()).isEqualTo(2);
        assertThat(results.get(0).bodyText()).isEqualTo("ok");
        assertThat(sleeps).contains(Duration.ZERO);
    }

    @Test
    void execute_shouldRetryServerErrorsUsingConfiguredBackoff() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        startServer(exchange -> {
            if (attempts.incrementAndGet() == 1) {
                write(exchange, 500, "server-error");
                return;
            }
            write(exchange, 200, "ok");
        });
        List<Duration> sleeps = new ArrayList<>();
        ApiHttpEngine engine = engine(sleeps::add);

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of("maxRetries", 1, "baseBackoffMillis", 25, "maxBackoffMillis", 25),
                Map.of("path", "/orders")
            )
        );

        assertThat(results).hasSize(1);
        assertThat(results.get(0).statusCode()).isEqualTo(200);
        assertThat(results.get(0).attempts()).isEqualTo(2);
        assertThat(sleeps).containsExactly(Duration.ofMillis(25));
    }

    @Test
    void execute_shouldClassifyReadTimeoutAsNetworkFailure() throws Exception {
        startServer(exchange -> {
            try {
                Thread.sleep(250);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            write(exchange, 200, "late");
        });
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() ->
            engine.execute(
                plan(Map.of("readTimeoutMillis", 50), Map.of("maxRetries", 0), Map.of("path", "/orders"))
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_NETWORK");
    }

    @Test
    void execute_shouldClassifyConnectTimeoutAsNetworkFailure() {
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() ->
            engine.execute(
                planWithBaseUrl(
                    "http://10.255.255.1:81",
                    Map.of("connectTimeoutMillis", 50, "allowedHosts", List.of("10.255.255.1")),
                    Map.of("maxRetries", 0),
                    Map.of(),
                    Map.of("path", "/orders")
                )
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_NETWORK");
    }

    @Test
    void execute_shouldApplyRateLimitAcrossRequestsForSameResource() throws Exception {
        startServer(exchange -> write(exchange, 200, "ok"));
        List<Duration> sleeps = new ArrayList<>();
        ApiHttpEngine engine = engine(sleeps::add);
        ExecutionPlan plan = plan(
            Map.of(),
            Map.of(),
            Map.of("path", "/orders", "rateLimit", Map.of("requestsPerSecond", 1, "burst", 1))
        );

        engine.execute(plan);
        engine.execute(plan);

        assertThat(sleeps).anySatisfy(duration -> assertThat(duration).isGreaterThanOrEqualTo(Duration.ofMillis(900)));
    }

    @Test
    void execute_shouldLimitConcurrentRequestsForSameResource() throws Exception {
        AtomicInteger activeRequests = new AtomicInteger();
        AtomicInteger peakRequests = new AtomicInteger();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        startServer(exchange -> {
            int active = activeRequests.incrementAndGet();
            peakRequests.accumulateAndGet(active, Math::max);
            firstEntered.countDown();
            try {
                release.await(2, TimeUnit.SECONDS);
                write(exchange, 200, "ok");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                write(exchange, 500, "interrupted");
            } finally {
                activeRequests.decrementAndGet();
            }
        });
        ApiHttpEngine engine = engine();
        ExecutionPlan plan = plan(
            Map.of(),
            Map.of(),
            Map.of("path", "/orders", "rateLimit", Map.of("maxConcurrency", 1))
        );

        CompletableFuture<List<ApiHttpEngine.ApiHttpResult>> first = CompletableFuture.supplyAsync(() -> engine.execute(plan));
        CompletableFuture<List<ApiHttpEngine.ApiHttpResult>> second = null;
        try {
            assertThat(firstEntered.await(1, TimeUnit.SECONDS)).isTrue();
            second = CompletableFuture.supplyAsync(() -> engine.execute(plan));
            Thread.sleep(100);
            assertThat(activeRequests).hasValue(1);
            assertThat(peakRequests).hasValue(1);
        } finally {
            release.countDown();
        }

        assertThat(first.join()).hasSize(1);
        assertThat(second).isNotNull();
        assertThat(second.join()).hasSize(1);
        assertThat(peakRequests).hasValue(1);
    }

    @Test
    void execute_shouldInjectBearerTokenFromResolvedSecrets() throws Exception {
        startServer(exchange -> write(exchange, 200, String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"))));
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "auth",
                    Map.of("provider", "bearerToken", "tokenRef", "accessToken"),
                    "secrets",
                    Map.of("accessToken", "token-123")
                ),
                Map.of("path", "/orders")
            )
        );

        assertThat(results).hasSize(1);
        assertThat(results.get(0).bodyText()).isEqualTo("Bearer token-123");
    }

    @Test
    void execute_shouldInjectApiKeyIntoHeaderOrQueryFromResolvedSecrets() throws Exception {
        startServer(exchange -> {
            String header = String.valueOf(exchange.getRequestHeaders().getFirst("X-API-Key"));
            String query = String.valueOf(exchange.getRequestURI().getRawQuery());
            write(exchange, 200, header + "|" + query);
        });
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> headerResults = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "auth",
                    Map.of("provider", "apiKey", "name", "X-API-Key", "location", "header", "valueRef", "apiKey"),
                    "secrets",
                    Map.of("apiKey", "key-123")
                ),
                Map.of("path", "/orders")
            )
        );
        List<ApiHttpEngine.ApiHttpResult> queryResults = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "auth",
                    Map.of("provider", "apiKey", "name", "api_key", "location", "query", "valueRef", "apiKey"),
                    "secrets",
                    Map.of("apiKey", "key-456")
                ),
                Map.of("path", "/orders")
            )
        );

        assertThat(headerResults.get(0).bodyText()).isEqualTo("key-123|null");
        assertThat(queryResults.get(0).bodyText()).isEqualTo("null|api_key=key-456");
    }

    @Test
    void execute_shouldInjectBasicAuthorizationFromResolvedSecrets() throws Exception {
        startServer(exchange -> write(exchange, 200, String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"))));
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "auth",
                    Map.of("provider", "basic", "username", "api-user", "passwordRef", "password"),
                    "secrets",
                    Map.of("password", "api-pass")
                ),
                Map.of("path", "/orders")
            )
        );

        String expected = "Basic " + Base64.getEncoder().encodeToString("api-user:api-pass".getBytes(StandardCharsets.UTF_8));
        assertThat(results.get(0).bodyText()).isEqualTo(expected);
    }

    @Test
    void execute_shouldLoginOnceAndCacheJwtTokenForBusinessRequests() throws Exception {
        AtomicInteger loginAttempts = new AtomicInteger();
        startServer(exchange -> {
            if ("/login".equals(exchange.getRequestURI().getPath())) {
                loginAttempts.incrementAndGet();
                write(exchange, 200, "{\"data\":{\"token\":\"jwt-token-123\"},\"expiresIn\":3600}");
                return;
            }
            write(exchange, 200, String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
        });
        ApiHttpEngine engine = engine();
        ExecutionPlan plan = plan(
            Map.of(),
            Map.of(),
            Map.of(
                "auth",
                Map.of(
                    "provider",
                    "jwtLogin",
                    "loginUrl",
                    "/login",
                    "loginBodyTemplate",
                    "{\"username\":\"{{secretRefs.username}}\",\"password\":\"{{secretRefs.password}}\"}",
                    "tokenPath",
                    "$.data.token",
                    "expiresInPath",
                    "$.expiresIn"
                ),
                "secrets",
                Map.of("username", "api-user", "password", "api-pass")
            ),
            Map.of("path", "/orders")
        );

        List<ApiHttpEngine.ApiHttpResult> first = engine.execute(plan);
        List<ApiHttpEngine.ApiHttpResult> second = engine.execute(plan);

        assertThat(first.get(0).bodyText()).isEqualTo("Bearer jwt-token-123");
        assertThat(second.get(0).bodyText()).isEqualTo("Bearer jwt-token-123");
        assertThat(loginAttempts).hasValue(1);
    }

    @Test
    void lateUnauthorizedResponseCannotEvictTheRefreshedToken() throws Exception {
        AtomicInteger logins = new AtomicInteger();
        CountDownLatch slowEntered = new CountDownLatch(1);
        CountDownLatch fastFinished = new CountDownLatch(1);
        startServer(exchange -> {
            String path = exchange.getRequestURI().getPath();
            if ("/login".equals(path)) {
                write(exchange, 200, "{\"token\":\"t" + logins.incrementAndGet() + "\"}");
                return;
            }
            String token = exchange.getRequestHeaders().getFirst("Authorization");
            if ("Bearer t1".equals(token) && "/slow".equals(path)) {
                slowEntered.countDown();
                try {
                    if (!fastFinished.await(10, TimeUnit.SECONDS)) throw new IOException("refresh timed out");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IOException(ex);
                }
            }
            boolean expired = "Bearer t1".equals(token) && !"/warm".equals(path);
            write(exchange, expired ? 401 : 200, token);
        });
        var engine = engine();
        Map<String, Object> source = Map.of("auth", Map.of("provider", "jwtLogin", "loginUrl", "/login", "tokenPath", "token"));
        engine.execute(plan(Map.of(), Map.of(), source, Map.of("path", "/warm")));
        var slow = CompletableFuture.supplyAsync(() -> engine.execute(plan(Map.of(), Map.of(), source, Map.of(
            "path", "/slow", "resourceId", "slow"
        ))));
        try {
            assertThat(slowEntered.await(5, TimeUnit.SECONDS)).isTrue();
            var fast = engine.execute(plan(Map.of(), Map.of(), source, Map.of("path", "/fast", "resourceId", "fast")));
            assertThat(fast.getFirst().bodyText()).isEqualTo("Bearer t2");
        } finally {
            fastFinished.countDown();
        }
        assertThat(slow.get(10, TimeUnit.SECONDS).getFirst().bodyText()).isEqualTo("Bearer t2");
        assertThat(logins).hasValue(2);
    }

    @Test
    void signedResourceSendsExactBodyAndOverridesOnlyItsOwnSignature() throws Exception {
        List<String> signatures = new java.util.concurrent.CopyOnWriteArrayList<>();
        startServer(exchange -> {
            signatures.addAll(exchange.getRequestHeaders().get("signature"));
            write(exchange, 200, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        });
        var engine = engine();
        String body = "{ \"组织\" : \"A\" }\n";
        String signature = "b".repeat(64);
        var source = Map.<String, Object>of("defaultHeaders", Map.of("Signature", "original"));
        var custom = plan(Map.of(), Map.of(), source, Map.of("method", "POST", "bodyTemplate", body, "opmBodySignature", signature, "recordPath", "$"));
        var original = plan(Map.of(), Map.of(), source, Map.of("method", "POST", "bodyTemplate", "{}", "recordPath", "$"));
        assertThat(engine.execute(custom).getFirst().bodyText()).isEqualTo(body);
        assertThat(engine.execute(original).getFirst().bodyText()).isEqualTo("{}");
        var invalid = plan(Map.of(), Map.of(), source, Map.of("method", "POST", "bodyTemplate", body, "opmBodySignature", "bad"));
        assertThatThrownBy(() -> engine.execute(invalid)).isInstanceOf(ApiHttpException.class);
        assertThat(signatures).containsExactly(signature, "original");
    }

    @Test
    void jwtLoginExpandsStoredQueryValueOnceAndIsolatesTokensByConnectionAndCredentials() throws Exception {
        List<String> loginQueries = new ArrayList<>();
        AtomicReference<String> loginContentType = new AtomicReference<>();
        startServer(exchange -> {
            if ("/login".equals(exchange.getRequestURI().getPath())) {
                loginQueries.add(exchange.getRequestURI().getRawQuery());
                loginContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
                write(exchange, 200, "{\"data\":{\"token\":\"token-" + loginQueries.size() + "\"}}");
                return;
            }
            write(exchange, 200, exchange.getRequestHeaders().getFirst("access_token"));
        });
        ApiHttpEngine engine = engine();
        Map<String, Object> auth = Map.of(
            "provider", "jwtLogin", "loginUrl", "/login?client_secret={{secrets.password}}&signature=synthetic",
            "loginContentType", "application/x-www-form-urlencoded", "tokenPath", "data.token",
            "tokenPlacement", "header", "tokenHeaderName", "access_token"
        );
        ExecutionPlan first = plan(Map.of(), Map.of(), Map.of(
            "auth", auth, "sourceDataSourceId", "connection-a", "secrets", Map.of("password", "A%2BB%3D")
        ), Map.of("path", "/orders"));
        ExecutionPlan second = plan(Map.of(), Map.of(), Map.of(
            "auth", auth, "sourceDataSourceId", "connection-b", "secrets", Map.of("password", "A%2BB%3D")
        ), Map.of("path", "/orders"));
        ExecutionPlan rotated = plan(Map.of(), Map.of(), Map.of(
            "auth", auth, "sourceDataSourceId", "connection-a", "secrets", Map.of("password", "C%2FD%3D")
        ), Map.of("path", "/orders"));

        assertThat(engine.execute(first).getFirst().bodyText()).isEqualTo("token-1");
        assertThat(engine.execute(first).getFirst().bodyText()).isEqualTo("token-1");
        assertThat(engine.execute(second).getFirst().bodyText()).isEqualTo("token-2");
        assertThat(engine.execute(rotated).getFirst().bodyText()).isEqualTo("token-3");
        assertThat(loginQueries).containsExactly(
            "client_secret=A%2BB%3D&signature=synthetic",
            "client_secret=A%2BB%3D&signature=synthetic",
            "client_secret=C%2FD%3D&signature=synthetic"
        );
        assertThat(loginContentType).hasValue("application/x-www-form-urlencoded");
    }

    @Test
    void jwtLoginRejectsMissingSecretAndInvalidExpandedUriWithoutEchoingQuery() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        startServer(exchange -> {
            hits.incrementAndGet();
            write(exchange, 200, "{}");
        });
        ApiHttpEngine engine = engine();
        var auth = Map.of("provider", "jwtLogin", "loginUrl",
            "/login?client_secret={{secretRefs.password}}&signature=synthetic-signature&bad=%", "tokenPath", "data.token");

        for (Map<String, String> secrets : List.of(Map.<String, String>of(), Map.of("password", "A%2BB%3D"))) {
            var execution = plan(Map.of(), Map.of(), Map.of("auth", auth, "secrets", secrets), Map.of("path", "/orders"));
            assertThatThrownBy(() -> engine.execute(execution))
                .isInstanceOf(ApiHttpException.class)
                .hasNoCause()
                .hasMessageNotContaining("synthetic-signature")
                .hasMessageNotContaining("A%2BB%3D");
        }
        assertThat(hits).hasValue(0);
    }

    @Test
    void postSerializesStructuredJsonAndPreservesSignedStringBody() throws Exception {
        AtomicReference<String> contentType = new AtomicReference<>();
        startServer(exchange -> {
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            write(exchange, 200, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        });
        ApiHttpEngine engine = engine();
        var structured = plan(Map.of(), Map.of(), Map.of("method", "POST", "bodyTemplate", Map.of("org", List.of("A")), "recordPath", "$"));
        assertThat(engine.execute(structured).getFirst().bodyText()).isEqualTo("{\"org\":[\"A\"]}");
        assertThat(contentType.get()).startsWith("application/json");

        String signed = " { \"org\": [ \"A\" ] }\n";
        var raw = plan(Map.of(), Map.of(), Map.of("method", "POST", "bodyTemplate", signed, "recordPath", "$"));
        assertThat(engine.execute(raw).getFirst().bodyText()).isEqualTo(signed);
    }

    @Test
    void postSerializesMultiFieldMapAndListBodyTemplateAsValidJsonNeverJavaToString() throws Exception {
        List<String> receivedBodies = new ArrayList<>();
        List<String> contentTypes = new ArrayList<>();
        startServer(exchange -> {
            contentTypes.add(exchange.getRequestHeaders().getFirst("Content-Type"));
            receivedBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            write(exchange, 200, "[{\"ok\":true}]");
        });
        ApiHttpEngine engine = engine();
        Map<String, Object> multiField = new LinkedHashMap<>();
        multiField.put("dept", "D01");
        multiField.put("page", 1);

        engine.execute(plan(Map.of(), Map.of(), Map.of("method", "POST", "bodyTemplate", multiField, "recordPath", "$")));
        engine.execute(plan(Map.of(), Map.of(), Map.of("method", "POST", "bodyTemplate", List.of(multiField), "recordPath", "$")));

        assertThat(receivedBodies)
            .containsExactly("{\"dept\":\"D01\",\"page\":1}", "[{\"dept\":\"D01\",\"page\":1}]")
            .allSatisfy(body -> assertThat(body).doesNotContain("{dept=D01, page=1}"));
        assertThat(contentTypes).allSatisfy(ct -> assertThat(ct).startsWith("application/json"));
    }

    @Test
    void execute_shouldFailExplicitlyWhenRecordPathIsBlankForJsonObjectResponse() throws Exception {
        startServer(exchange -> write(exchange, 200, "{\"data\":{\"datas\":[{\"id\":1},{\"id\":2}]}}"));
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() -> engine.execute(plan(Map.of(), Map.of(), Map.of("path", "/orders"))))
            .isInstanceOf(ApiHttpException.class)
            .hasMessageContaining("recordPath")
            .hasMessageContaining("JSON 对象")
            .extracting("code")
            .isEqualTo("API_RUNTIME_RESPONSE_PARSE");

        assertThatThrownBy(() -> engine.execute(plan(Map.of(), Map.of(), Map.of("path", "/orders", "recordPath", "   "))))
            .isInstanceOf(ApiHttpException.class)
            .hasMessageContaining("recordPath")
            .extracting("code")
            .isEqualTo("API_RUNTIME_RESPONSE_PARSE");
    }

    @Test
    void execute_shouldExtractTopLevelJsonArrayWhenRecordPathIsBlankOrRoot() throws Exception {
        startServer(exchange -> write(exchange, 200, "[{\"id\":1},{\"id\":2}]"));
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> blankPathResults = engine.execute(
            plan(Map.of(), Map.of(), Map.of("path", "/orders"))
        );
        assertThat(blankPathResults).hasSize(1);
        assertThat(blankPathResults.getFirst().records()).hasSize(2);
        assertThat(blankPathResults.getFirst().records().getFirst().path("id").asInt()).isEqualTo(1);

        List<ApiHttpEngine.ApiHttpResult> rootPathResults = engine.execute(
            plan(Map.of(), Map.of(), Map.of("path", "/orders", "recordPath", "$"))
        );
        assertThat(rootPathResults).hasSize(1);
        assertThat(rootPathResults.getFirst().records()).hasSize(2);
    }

    @Test
    void responsePolicyRequiresBusinessSuccessArrayAndExactIntegerTotal() throws Exception {
        AtomicReference<String> response = new AtomicReference<>(
            "{\"success\":true,\"code\":1000000000,\"data\":{\"rows\":[{\"id\":1}],\"total\":1}}"
        );
        startServer(exchange -> write(exchange, 200, response.get()));
        var plan = plan(Map.of(), Map.of(), Map.of("path", "/orders", "recordPath", "$.data.rows", "responsePolicy", Map.of(
            "successPath", "$.success", "successValue", true, "codePath", "$.code", "successCode", "1000000000",
            "totalPath", "$.data.total"
        )));
        ApiHttpEngine engine = engine();
        var page = engine.execute(plan).getFirst();
        assertThat(page.records()).hasSize(1);
        assertThat(page.declaredTotal()).isEqualTo(1L);

        response.set("{\"success\":false,\"code\":1000000000,\"message\":\"private-reply\",\"data\":{\"rows\":[],\"total\":0}}");
        assertThatThrownBy(() -> engine.execute(plan)).isInstanceOf(ApiHttpException.class)
            .hasMessage("API 返回业务失败，成功标识与配置不符，success 为布尔值 false，code=1000000000")
            .extracting("code").isEqualTo("API_RUNTIME_BUSINESS_ERROR");

        response.set("{\"success\":\"true\",\"code\":1000000000,\"data\":{\"rows\":[],\"total\":0}}");
        assertThatThrownBy(() -> engine.execute(plan)).isInstanceOf(ApiHttpException.class)
            .hasMessage("API 返回业务失败，成功标识与配置不符，success 为字符串 \"true\"，code=1000000000")
            .extracting("code").isEqualTo("API_RUNTIME_BUSINESS_ERROR");

        for (String privateCode : List.of("private-reply", "1234567890123")) {
            response.set("{\"success\":true,\"code\":\"" + privateCode + "\"}");
            assertThatThrownBy(() -> engine.execute(plan)).isInstanceOf(ApiHttpException.class)
                .hasMessage("API 返回业务失败，业务状态码与配置不符，success 为布尔值 true")
                .extracting("code").isEqualTo("API_RUNTIME_BUSINESS_ERROR");
        }

        for (String badData : List.of(
            "{\"rows\":{\"id\":1},\"total\":1}", "{\"rows\":[]}", "{\"rows\":[],\"total\":0.1}",
            "{\"rows\":[],\"total\":9223372036854775808}", "{\"rows\":[],\"total\":-1}"
        )) {
            response.set("{\"success\":true,\"code\":\"1000000000\",\"data\":" + badData + "}");
            assertThatThrownBy(() -> engine.execute(plan)).isInstanceOf(ApiHttpException.class)
                .extracting("code").isEqualTo("API_RUNTIME_RESPONSE_PARSE");
        }
    }

    @Test
    void execute_shouldUseJwtExpClaimWhenExpiresInPathIsMissing() throws Exception {
        AtomicInteger loginAttempts = new AtomicInteger();
        startServer(exchange -> {
            if ("/login".equals(exchange.getRequestURI().getPath())) {
                int attempt = loginAttempts.incrementAndGet();
                String token = unsignedJwtWithExp(Instant.now().plusSeconds(30), "token-" + attempt);
                write(exchange, 200, "{\"data\":{\"token\":\"" + token + "\"}}");
                return;
            }
            write(exchange, 200, String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
        });
        ApiHttpEngine engine = engine();
        ExecutionPlan plan = plan(
            Map.of(),
            Map.of(),
            Map.of(
                "auth",
                Map.of(
                    "provider",
                    "jwtLogin",
                    "loginUrl",
                    "/login",
                    "loginBodyTemplate",
                    "{\"username\":\"{{secretRefs.username}}\",\"password\":\"{{secretRefs.password}}\"}",
                    "tokenPath",
                    "$.data.token"
                ),
                "secrets",
                Map.of("username", "api-user", "password", "api-pass")
            ),
            Map.of("path", "/orders")
        );

        List<ApiHttpEngine.ApiHttpResult> first = engine.execute(plan);
        List<ApiHttpEngine.ApiHttpResult> second = engine.execute(plan);

        assertThat(first.get(0).bodyText()).startsWith("Bearer ");
        assertThat(second.get(0).bodyText()).startsWith("Bearer ");
        assertThat(second.get(0).bodyText()).isNotEqualTo(first.get(0).bodyText());
        assertThat(loginAttempts).hasValue(2);
    }

    @Test
    void execute_shouldKeepJwtDefaultTtlWhenNoExpiresInfoExists() throws Exception {
        AtomicInteger loginAttempts = new AtomicInteger();
        startServer(exchange -> {
            if ("/login".equals(exchange.getRequestURI().getPath())) {
                loginAttempts.incrementAndGet();
                write(exchange, 200, "{\"data\":{\"token\":\"opaque-jwt-token\"}}");
                return;
            }
            write(exchange, 200, String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
        });
        ApiHttpEngine engine = engine();
        ExecutionPlan plan = plan(
            Map.of(),
            Map.of(),
            Map.of(
                "auth",
                Map.of(
                    "provider",
                    "jwtLogin",
                    "loginUrl",
                    "/login",
                    "loginBodyTemplate",
                    "{\"username\":\"{{secretRefs.username}}\",\"password\":\"{{secretRefs.password}}\"}",
                    "tokenPath",
                    "$.data.token"
                ),
                "secrets",
                Map.of("username", "api-user", "password", "api-pass")
            ),
            Map.of("path", "/orders")
        );

        List<ApiHttpEngine.ApiHttpResult> first = engine.execute(plan);
        List<ApiHttpEngine.ApiHttpResult> second = engine.execute(plan);

        assertThat(first.get(0).bodyText()).isEqualTo("Bearer opaque-jwt-token");
        assertThat(second.get(0).bodyText()).isEqualTo("Bearer opaque-jwt-token");
        assertThat(loginAttempts).hasValue(1);
    }

    @Test
    void execute_shouldRefreshJwtTokenAndRetryOnceWhenBusinessRequestReturns401() throws Exception {
        AtomicInteger loginAttempts = new AtomicInteger();
        startServer(exchange -> {
            if ("/login".equals(exchange.getRequestURI().getPath())) {
                int attempt = loginAttempts.incrementAndGet();
                String token = attempt == 1 ? "expired-token" : "fresh-token";
                write(exchange, 200, "{\"data\":{\"token\":\"" + token + "\"},\"expiresIn\":3600}");
                return;
            }
            String authorization = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
            if ("Bearer expired-token".equals(authorization)) {
                write(exchange, 401, "expired");
                return;
            }
            write(exchange, 200, authorization);
        });
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(jwtPlan());

        assertThat(results.get(0).bodyText()).isEqualTo("Bearer fresh-token");
        assertThat(results.get(0).attempts()).isEqualTo(2);
        assertThat(loginAttempts).hasValue(2);
    }

    @Test
    void execute_shouldUseOAuth2ClientCredentialsTokenEndpointAndCacheAccessToken() throws Exception {
        AtomicInteger tokenAttempts = new AtomicInteger();
        startServer(exchange -> {
            if ("/oauth/token".equals(exchange.getRequestURI().getPath())) {
                tokenAttempts.incrementAndGet();
                write(exchange, 200, "{\"access_token\":\"oauth-token-123\",\"expires_in\":3600}");
                return;
            }
            write(exchange, 200, String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
        });
        ApiHttpEngine engine = engine();
        ExecutionPlan plan = plan(
            Map.of(),
            Map.of(),
            Map.of(
                "auth",
                Map.of(
                    "provider",
                    "oauth2ClientCredentials",
                    "tokenUrl",
                    "/oauth/token",
                    "clientId",
                    "client-1",
                    "clientSecretRef",
                    "clientSecret",
                    "scope",
                    "orders.read"
                ),
                "secrets",
                Map.of("clientSecret", "secret-1")
            ),
            Map.of("path", "/orders")
        );

        List<ApiHttpEngine.ApiHttpResult> first = engine.execute(plan);
        List<ApiHttpEngine.ApiHttpResult> second = engine.execute(plan);

        assertThat(first.get(0).bodyText()).isEqualTo("Bearer oauth-token-123");
        assertThat(second.get(0).bodyText()).isEqualTo("Bearer oauth-token-123");
        assertThat(tokenAttempts).hasValue(1);
    }

    @Test
    void execute_shouldRejectUnsupportedAuthProvider() throws Exception {
        startServer(exchange -> write(exchange, 200, "should-not-call"));
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() ->
            engine.execute(
                plan(
                    Map.of(),
                    Map.of(),
                    Map.of("auth", Map.of("provider", "customSignature"), "secrets", Map.of("secret", "super-secret")),
                    Map.of("path", "/orders")
                )
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .satisfies(error -> assertThat(((ApiHttpException) error).getCode()).isEqualTo("API_RUNTIME_AUTH_UNSUPPORTED"))
            .hasMessageContaining("customSignature")
            .satisfies(error -> assertThat(error.getMessage()).doesNotContain("super-secret"));
    }

    @Test
    void execute_shouldNotExposeJwtSecretsWhenLoginFails() throws Exception {
        startServer(exchange -> {
            if ("/login".equals(exchange.getRequestURI().getPath())) {
                write(exchange, 401, "{\"error\":\"api-pass super-secret-token\"}");
                return;
            }
            write(exchange, 200, "should-not-call");
        });
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() ->
            engine.execute(
                plan(
                    Map.of(),
                    Map.of(),
                    Map.of(
                        "auth",
                        Map.of(
                            "provider",
                            "jwtLogin",
                            "loginUrl",
                            "/login",
                            "loginBodyTemplate",
                            "{\"username\":\"{{secretRefs.username}}\",\"password\":\"{{secretRefs.password}}\"}",
                            "tokenPath",
                            "$.data.token"
                        ),
                        "secrets",
                        Map.of("username", "api-user", "password", "api-pass", "token", "super-secret-token")
                    ),
                    Map.of("path", "/orders")
                )
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .satisfies(error -> assertThat(((ApiHttpException) error).getCode()).isEqualTo("API_RUNTIME_AUTH"))
            .hasMessageContaining("JWT 登录失败: HTTP 401")
            .satisfies(error -> assertThat(error.getMessage()).doesNotContain("api-pass", "super-secret-token"));
    }

    @Test
    void execute_shouldFollowTokenPaginationUntilNoNextToken() throws Exception {
        startServer(exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            if (query != null && query.contains("pageToken=next-1")) {
                write(exchange, 200, "{\"data\":{\"items\":[{\"id\":2}]}}");
                return;
            }
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}],\"next\":\"next-1\"}}");
        });
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "auth",
                    Map.of("provider", "apiKey", "name", "api_key", "location", "query", "valueRef", "apiKey"),
                    "secrets",
                    Map.of("apiKey", "key-123")
                ),
                Map.of(
                    "path",
                    "/orders",
                    "recordPath",
                    "$.data.items",
                    "pagination",
                    Map.of("type", "token", "tokenParam", "pageToken", "nextTokenPath", "$.data.next")
                )
            )
        );

        assertThat(results).hasSize(2);
        assertThat(results.get(0).pageNo()).isEqualTo(1);
        assertThat(results.get(1).pageNo()).isEqualTo(2);
        assertThat(results.get(1).uri().getRawQuery()).contains("pageToken=next-1", "api_key=key-123");
        assertThat(results).allSatisfy(result -> assertThat(result.records()).hasSize(1));
    }

    @Test
    void execute_shouldFollowLinkHeaderEvenWhenFirstPageHasFewerRecordsThanPageSize() throws Exception {
        startServer(exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            if ("page=2".equals(query)) {
                write(exchange, 200, "{\"data\":{\"items\":[{\"id\":2}]}}");
                return;
            }
            String next = "http://127.0.0.1:" + server.getAddress().getPort() + "/orders?page=2";
            exchange.getResponseHeaders().add("Link", "<" + next + ">; rel=\"next\"");
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}]}}");
        });
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "path",
                    "/orders",
                    "recordPath",
                    "$.data.items",
                    "pagination",
                    Map.of("type", "page", "pageParam", "page", "pageSize", 100, "maxPages", 5)
                )
            )
        );

        assertThat(results).hasSize(2);
        assertThat(results.get(1).uri().getRawQuery()).isEqualTo("page=2");
    }

    @Test
    void execute_shouldFollowNextUrlPathFromResponseBody() throws Exception {
        startServer(exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            if (query != null && query.contains("page=2")) {
                write(exchange, 200, "{\"data\":{\"items\":[{\"id\":2}]}}");
                return;
            }
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}],\"nextUrl\":\"/orders?page=2\"}}");
        });
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "auth",
                    Map.of("provider", "apiKey", "name", "api_key", "location", "query", "valueRef", "apiKey"),
                    "secrets",
                    Map.of("apiKey", "key-123")
                ),
                Map.of(
                    "path",
                    "/orders",
                    "recordPath",
                    "$.data.items",
                    "pagination",
                    Map.of("type", "nextUrl", "nextUrlPath", "$.data.nextUrl")
                )
            )
        );

        assertThat(results).hasSize(2);
        assertThat(results.get(1).uri().getRawQuery()).contains("page=2", "api_key=key-123");
    }

    @Test
    void execute_shouldRejectCrossOriginNextUrlFromResponseBodyWhenHostIsNotAllowed() throws Exception {
        startServer(exchange ->
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}],\"nextUrl\":\"http://example.test/orders?page=2\"}}")
        );
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() ->
            engine.execute(
                plan(
                    Map.of(),
                    Map.of(),
                    Map.of(
                        "path",
                        "/orders",
                        "recordPath",
                        "$.data.items",
                        "pagination",
                        Map.of("type", "nextUrl", "nextUrlPath", "$.data.nextUrl")
                    )
                )
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_BLOCKED_URL");
    }

    @Test
    void execute_shouldRejectCrossOriginLinkHeaderWhenHostIsNotAllowed() throws Exception {
        startServer(exchange -> {
            exchange.getResponseHeaders().add("Link", "<http://example.test/orders?page=2>; rel=\"next\"");
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}]}}");
        });
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() ->
            engine.execute(
                plan(
                    Map.of(),
                    Map.of(),
                    Map.of(
                        "path",
                        "/orders",
                        "recordPath",
                        "$.data.items",
                        "pagination",
                        Map.of("type", "page", "pageParam", "page", "pageSize", 100, "maxPages", 5)
                    )
                )
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_BLOCKED_URL");
    }

    @Test
    void execute_shouldRejectCrossOriginJwtLoginUrlWhenHostIsNotAllowed() throws Exception {
        startServer(exchange -> write(exchange, 200, "should-not-call"));
        ApiHttpEngine engine = engine();

        assertThatThrownBy(() ->
            engine.execute(
                plan(
                    Map.of(),
                    Map.of(),
                    Map.of(
                        "auth",
                        Map.of(
                            "provider",
                            "jwtLogin",
                            "loginUrl",
                            "http://example.test/login",
                            "loginBodyTemplate",
                            "{\"username\":\"{{secretRefs.username}}\",\"password\":\"{{secretRefs.password}}\"}",
                            "tokenPath",
                            "$.data.token"
                        ),
                        "secrets",
                        Map.of("username", "api-user", "password", "api-pass")
                    ),
                    Map.of("path", "/orders")
                )
            )
        )
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_BLOCKED_URL");
    }

    @Test
    void execute_shouldContinuePageModeUntilEmptyPageInsteadOfStoppingOnShortPage() throws Exception {
        startServer(exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            if (query != null && query.contains("page=2")) {
                write(exchange, 200, "{\"data\":{\"items\":[]}}");
                return;
            }
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}]}}");
        });
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "path",
                    "/orders",
                    "recordPath",
                    "$.data.items",
                    "pagination",
                    Map.of("type", "page", "pageParam", "page", "pageSize", 100, "maxPages", 5)
                )
            )
        );

        assertThat(results).hasSize(2);
        assertThat(results.get(0).records()).hasSize(1);
        assertThat(results.get(1).records()).isEmpty();
        assertThat(results.get(1).uri().getRawQuery()).contains("page=2", "size=100");
    }

    @Test
    void execute_shouldAdvanceOffsetModeByPageSizeUntilEmptyPage() throws Exception {
        startServer(exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            if (query != null && query.contains("offset=100")) {
                write(exchange, 200, "{\"data\":{\"items\":[]}}");
                return;
            }
            write(exchange, 200, "{\"data\":{\"items\":[{\"id\":1}]}}");
        });
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "path",
                    "/orders",
                    "recordPath",
                    "$.data.items",
                    "pagination",
                    Map.of("type", "offset", "offsetParam", "offset", "pageSize", 100, "maxPages", 5)
                )
            )
        );

        assertThat(results).hasSize(2);
        assertThat(results.get(1).uri().getRawQuery()).contains("offset=100", "size=100");
    }

    @Test
    void execute_shouldInjectCursorInitialValueWithLookbackIntoQuery() throws Exception {
        startServer(exchange -> write(exchange, 200, String.valueOf(exchange.getRequestURI().getRawQuery())));
        ApiHttpEngine engine = engine();

        List<ApiHttpEngine.ApiHttpResult> results = engine.execute(
            plan(
                Map.of(),
                Map.of(),
                Map.of(
                    "path",
                    "/orders",
                    "cursor",
                    Map.of(
                        "type",
                        "datetime",
                        "field",
                        "updatedAt",
                        "injectInto",
                        "query",
                        "parameterName",
                        "updatedAfter",
                        "initialValue",
                        "2026-01-01T00:00:00Z",
                        "lookbackSeconds",
                        300
                    )
                )
            )
        );

        assertThat(results.get(0).bodyText()).contains("updatedAfter=2025-12-31T23%3A55%3A00Z");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void privateTargetsEnforcedAcrossBusinessTokenAndPrivateHttpsPaths(boolean configurePrivateTargets) throws Exception {
        InetAddress privateIp = discoverLocalPrivateIpv4();
        server = HttpServer.create(new InetSocketAddress(privateIp, 0), 0);
        server.createContext("/login", exchange -> write(exchange, 200, "{\"data\":{\"token\":\"priv-tok\"}}"));
        server.createContext("/orders", exchange -> {
            String token = exchange.getRequestHeaders().getFirst("access_token");
            write(exchange, "priv-tok".equals(token) ? 200 : 401, "{\"data\":{\"items\":[{\"id\":1}]}}");
        });
        String publicHost = "93.184.216.34";
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "https://" + publicHost + "/orders");
            write(exchange, 302, "");
        });
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.start();
        int port = server.getAddress().getPort();

        ApiProperties properties = new ApiProperties();
        if (configurePrivateTargets) {
            properties.setPrivateTargets(List.of("erp.internal.test:" + port, "erp.internal.test:8443"));
        }
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, properties, host -> {
            assertThat(host).as("private connection must reject the public redirect before dialing").isNotEqualTo(publicHost);
            return new InetAddress[] { privateIp };
        }, false);

        Map<String, Object> auth = Map.of(
            "provider", "jwtLogin",
            "loginUrl", "/login?client_secret={{secrets.password}}",
            "loginContentType", "application/x-www-form-urlencoded",
            "tokenPath", "data.token",
            "tokenPlacement", "header",
            "tokenHeaderName", "access_token"
        );
        ExecutionPlan approved = new ExecutionPlan(
            "api-http", "api", "1.2.0", null,
            Map.of("sourceConfig", Map.of(
                "sourceDataSourceId", "priv-ds-1",
                "baseUrl", "http://erp.internal.test:" + port,
                "auth", auth,
                "secrets", Map.of("password", "ENC%2BVAL%3D"),
                "requestPolicy", Map.of("allowHttp", true),
                "resources", List.of(Map.of("resourceId", "orders", "path", "/orders", "recordPath", "data.items"))
            )),
            List.of(), new ExecutionPlan.CheckpointPolicy("none", null, "task_success"), Map.of("engine", "api-http")
        );
        assertThat(engine.execute(approved).getFirst().records()).hasSize(1);

        ExecutionPlan crossOriginRedirect = planWithBaseUrl(
            "http://erp.internal.test:" + port,
            Map.of("allowHttp", true, "followRedirects", true, "allowedHosts", List.of("erp.internal.test", publicHost)),
            Map.of("maxRetries", 0),
            Map.of("sourceDataSourceId", "priv-redirect"),
            Map.of("path", "/redirect")
        );
        assertThatThrownBy(() -> engine.execute(crossOriginRedirect))
            .isInstanceOf(ApiHttpException.class).extracting("code").isEqualTo("API_RUNTIME_BLOCKED_URL");

        // Cross-origin login URL referencing managed secret is rejected even when another host shares the same private IP
        ExecutionPlan crossOriginLogin = new ExecutionPlan(
            "api-http", "api", "1.2.0", null,
            Map.of("sourceConfig", Map.of(
                "sourceDataSourceId", "priv-ds-2",
                "baseUrl", "http://erp.internal.test:" + port,
                "auth", Map.of(
                    "provider", "jwtLogin",
                    "loginUrl", "http://other.internal.test:" + port + "/login?client_secret={{secrets.password}}",
                    "tokenPath", "data.token"
                ),
                "secrets", Map.of("password", "ENC%2BVAL%3D"),
                "requestPolicy", Map.of("allowHttp", true),
                "resources", List.of(Map.of("resourceId", "orders", "path", "/orders"))
            )),
            List.of(), new ExecutionPlan.CheckpointPolicy("none", null, "task_success"), Map.of("engine", "api-http")
        );
        assertThatThrownBy(() -> engine.execute(crossOriginLogin))
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_BLOCKED_URL");

        // Private HTTPS must verify server TLS certificate (verifyTls=false is rejected)
        ExecutionPlan insecurePrivateHttps = new ExecutionPlan(
            "api-http", "api", "1.2.0", null,
            Map.of("sourceConfig", Map.of(
                "sourceDataSourceId", "priv-ds-3",
                "baseUrl", "https://erp.internal.test:8443",
                "tls", Map.of("verifyTls", false),
                "resources", List.of(Map.of("resourceId", "orders", "path", "/orders"))
            )),
            List.of(), new ExecutionPlan.CheckpointPolicy("none", null, "task_success"), Map.of("engine", "api-http")
        );
        assertThatThrownBy(() -> engine.execute(insecurePrivateHttps))
            .isInstanceOf(ApiHttpException.class)
            .extracting("code")
            .isEqualTo("API_RUNTIME_TLS");
    }

    @Test
    void jwtLoginAndBusinessFailuresRedactSecretsAcrossExceptionsLogsAndDiagnostics() throws Exception {
        String encryptedSecret = "SYN_ENC_SECRET_A%2BB%2FC%3D";
        String loginSignature = "SYN_LOGIN_SIG_9876543210";
        String businessSignature = "SYN_BIZ_SIG_1234567890";
        String accessToken = "SYN_ACCESS_TOKEN_ABCDEF";
        String securityKey = "SYN_SECURITY_KEY_XYZ999";
        String errorStack = "SYN_ERROR_STACK_SECRET_TRACE";
        String rawBodySnippet = "SYN_RAW_BODY_PRIVATE_PAYLOAD";
        List<String> forbiddenTokens = List.of(
            encryptedSecret,
            loginSignature,
            businessSignature,
            accessToken,
            securityKey,
            errorStack,
            rawBodySnippet,
            "client_secret="
        );

        Logger ingestionLogger = (Logger) LoggerFactory.getLogger("com.yuzhi.dts.ingestion");
        Logger httpClientLogger = (Logger) LoggerFactory.getLogger("org.apache.hc");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        ingestionLogger.addAppender(appender);
        httpClientLogger.addAppender(appender);
        try {
            AtomicReference<String> loginMode = new AtomicReference<>("http500");
            AtomicReference<String> bizMode = new AtomicReference<>("empty401");
            startServer(exchange -> {
                if ("/nccloud/opm/accesstoken".equals(exchange.getRequestURI().getPath())) {
                    if ("http500".equals(loginMode.get())) {
                        write(
                            exchange,
                            500,
                            "{\"message\":\"" + rawBodySnippet + "\",\"security_key\":\"" + securityKey + "\",\"errorStack\":\"" + errorStack + "\"}"
                        );
                        return;
                    }
                    write(
                        exchange,
                        200,
                        "{\"success\":true,\"code\":1000000000,\"data\":{\"access_token\":\"" + accessToken + "\",\"security_key\":\"" + securityKey + "\",\"expires_in\":3600}}"
                    );
                    return;
                }
                if ("empty401".equals(bizMode.get())) {
                    exchange.sendResponseHeaders(401, -1);
                    exchange.close();
                    return;
                }
                if ("biz500".equals(bizMode.get())) {
                    write(exchange, 500, "{\"message\":\"" + rawBodySnippet + "\",\"errorStack\":\"" + errorStack + "\"}");
                    return;
                }
                write(
                    exchange,
                    200,
                    "{\"success\":false,\"code\":5000,\"message\":\"" + rawBodySnippet + "\",\"errorStack\":\"" + errorStack + "\",\"data\":{\"total\":0,\"datas\":[]}}"
                );
            });

            ApiHttpEngine engine = engine();
            Map<String, Object> auth = Map.of(
                "provider", "jwtLogin",
                "loginUrl", "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=SYN_APP&biz_center=SYN_BC&client_secret={{secrets.password}}&signature=" + loginSignature,
                "loginContentType", "application/x-www-form-urlencoded",
                "tokenPath", "data.access_token",
                "expiresInPath", "data.expires_in",
                "tokenPlacement", "header",
                "tokenHeaderName", "access_token"
            );
            Map<String, Object> sourceOverrides = Map.of(
                "sourceDataSourceId", "s2-tc05-ds",
                "auth", auth,
                "secrets", Map.of("password", encryptedSecret),
                "defaultHeaders", Map.of("client_id", "SYN_APP", "signature", businessSignature, "repeat_check", "Y", "ucg_flag", "y")
            );
            Map<String, Object> resourceOverrides = Map.of(
                "path", "/nccloud/api/pim/bi/queryData",
                "method", "POST",
                "bodyTemplate", "{}",
                "recordPath", "data.datas",
                "responsePolicy", Map.of(
                    "successPath", "success",
                    "successValue", true,
                    "codePath", "code",
                    "successCode", "1000000000",
                    "totalPath", "data.total"
                )
            );
            ExecutionPlan plan = plan(Map.of(), Map.of("maxRetries", 0), sourceOverrides, resourceOverrides);

            // 1. Login HTTP 500
            Throwable login500 = org.assertj.core.api.Assertions.catchThrowableOfType(() -> engine.execute(plan), ApiHttpException.class);
            assertThat(login500).isNotNull();
            assertNoSecretLeakage(login500, appender.list, forbiddenTokens);

            // 2. Login network disconnect (immediate socket close)
            try (ServerSocket dropSocket = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
                ExecutorService dropper = Executors.newSingleThreadExecutor();
                dropper.submit(() -> {
                    try (var socket = dropSocket.accept()) {
                        // close immediately without sending response
                    } catch (IOException ignored) {}
                });
                try {
                    Map<String, Object> dropSource = new LinkedHashMap<>(sourceOverrides);
                    dropSource.put("baseUrl", "http://127.0.0.1:" + dropSocket.getLocalPort());
                    dropSource.put("requestPolicy", Map.of("allowHttp", true));
                    dropSource.put("resources", List.of(resourceOverrides));
                    ExecutionPlan dropPlan = new ExecutionPlan(
                        "api-http", "api", "1.2.0", null,
                        Map.of("sourceConfig", dropSource), List.of(),
                        new ExecutionPlan.CheckpointPolicy("none", null, "task_success"), Map.of("engine", "api-http")
                    );
                    Throwable loginDrop = org.assertj.core.api.Assertions.catchThrowableOfType(() -> engine.execute(dropPlan), ApiHttpException.class);
                    assertThat(loginDrop).isNotNull();
                    assertNoSecretLeakage(loginDrop, appender.list, forbiddenTokens);
                } finally {
                    dropper.shutdownNow();
                }
            }

            // 3. Business empty-body 401
            loginMode.set("ok");
            bizMode.set("empty401");
            Throwable biz401 = org.assertj.core.api.Assertions.catchThrowableOfType(() -> engine.execute(plan), ApiHttpException.class);
            assertThat(biz401).isNotNull();
            assertNoSecretLeakage(biz401, appender.list, forbiddenTokens);

            // 4. Business HTTP 200 failure with errorStack & raw body
            bizMode.set("bizFail");
            Throwable bizFail = org.assertj.core.api.Assertions.catchThrowableOfType(() -> engine.execute(plan), ApiHttpException.class);
            assertThat(bizFail).isNotNull();
            assertNoSecretLeakage(bizFail, appender.list, forbiddenTokens);

            // 5. Business HTTP 500
            bizMode.set("biz500");
            Throwable biz500 = org.assertj.core.api.Assertions.catchThrowableOfType(() -> engine.execute(plan), ApiHttpException.class);
            assertThat(biz500).isNotNull();
            assertNoSecretLeakage(biz500, appender.list, forbiddenTokens);
        } finally {
            ingestionLogger.detachAppender(appender);
            httpClientLogger.detachAppender(appender);
        }
    }

    @Test
    void execute_postWithoutIdempotencyKeyEvictsAndReauthenticatesOnceOn401WithoutEnabling500Retry() throws Exception {
        AtomicInteger loginAttempts = new AtomicInteger();
        AtomicInteger bizAttempts = new AtomicInteger();
        AtomicReference<String> mode = new AtomicReference<>("expireOnce");
        AtomicReference<String> validToken = new AtomicReference<>("tok-1");

        startServer(exchange -> {
            if ("/nccloud/opm/accesstoken".equals(exchange.getRequestURI().getPath())) {
                String tok = "tok-" + loginAttempts.incrementAndGet();
                validToken.set(tok);
                write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"" + tok + "\",\"expires_in\":3600}}");
                return;
            }
            bizAttempts.incrementAndGet();
            String supplied = exchange.getRequestHeaders().getFirst("access_token");
            String currentMode = mode.get();
            if ("always401".equals(currentMode)) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            if ("http500".equals(currentMode)) {
                write(exchange, 500, "{\"message\":\"server error\"}");
                return;
            }
            if ("expireOnce".equals(currentMode) && "tok-1".equals(supplied)) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            if (!validToken.get().equals(supplied)) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"total\":1,\"datas\":[{\"id\":1}]}}");
        });

        ApiHttpEngine engine = engine();
        ExecutionPlan postPlan = plan(
            Map.of(),
            Map.of(),
            Map.of(
                "auth", Map.of(
                    "provider", "jwtLogin",
                    "loginUrl", "/nccloud/opm/accesstoken?client_secret={{secrets.password}}",
                    "loginContentType", "application/x-www-form-urlencoded",
                    "tokenPath", "data.access_token",
                    "expiresInPath", "data.expires_in",
                    "tokenPlacement", "header",
                    "tokenHeaderName", "access_token"
                ),
                "secrets", Map.of("password", "ENC%2BSECRET%3D%3D"),
                "defaultHeaders", Map.of("Content-Type", "application/json;charset=utf-8")
            ),
            Map.of("path", "/nccloud/api/pim/bi/queryData", "method", "POST", "bodyTemplate", "{}", "recordPath", "data.datas")
        );

        // 1. POST without Idempotency-Key recovers from 401 by evicting stale token and re-logging in once
        List<ApiHttpEngine.ApiHttpResult> recovered = engine.execute(postPlan);
        assertThat(recovered).hasSize(1);
        assertThat(recovered.get(0).attempts()).isEqualTo(2);
        assertThat(recovered.get(0).records()).hasSize(1);
        assertThat(loginAttempts).hasValue(2);
        assertThat(bizAttempts).hasValue(2);

        // 2. Persistent 401 retries login at most once and evicts the rejected token so the next run re-authenticates cleanly
        mode.set("always401");
        assertThatThrownBy(() -> engine.execute(postPlan))
            .isInstanceOf(ApiHttpException.class)
            .satisfies(ex -> assertThat(((ApiHttpException) ex).getCode()).isEqualTo("API_RUNTIME_AUTH"));
        assertThat(loginAttempts).hasValue(3);
        assertThat(bizAttempts).hasValue(4);

        // Next run after server recovers must fetch a fresh token rather than reusing the rejected tok-3
        mode.set("ok");
        List<ApiHttpEngine.ApiHttpResult> afterRecovery = engine.execute(postPlan);
        assertThat(afterRecovery.get(0).attempts()).isEqualTo(1);
        assertThat(loginAttempts).hasValue(4);
        assertThat(bizAttempts).hasValue(5);

        // 3. HTTP 500 on POST without Idempotency-Key still does NOT retry
        mode.set("http500");
        assertThatThrownBy(() -> engine.execute(postPlan))
            .isInstanceOf(ApiHttpException.class)
            .satisfies(ex -> assertThat(((ApiHttpException) ex).getCode()).isEqualTo("API_RUNTIME_SERVER"));
        assertThat(bizAttempts).hasValue(6);
    }

    @Test
    void execute_postWithoutIdempotencyKeyEvictsAndReauthenticatesOnceOnHttp200TokenExpired() throws Exception {
        AtomicInteger loginAttempts = new AtomicInteger();
        AtomicInteger bizAttempts = new AtomicInteger();
        AtomicReference<String> mode = new AtomicReference<>("expireOnce");
        AtomicReference<String> validToken = new AtomicReference<>("tok-1");

        startServer(exchange -> {
            if ("/nccloud/opm/accesstoken".equals(exchange.getRequestURI().getPath())) {
                String tok = "tok-" + loginAttempts.incrementAndGet();
                validToken.set(tok);
                write(
                    exchange,
                    200,
                    "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"" + tok + "\",\"expires_in\":3600}}"
                );
                return;
            }
            bizAttempts.incrementAndGet();
            String supplied = exchange.getRequestHeaders().getFirst("access_token");
            String currentMode = mode.get();
            if ("alwaysExpired".equals(currentMode)) {
                write(exchange, 200, "{\"success\":false,\"code\":\"\",\"message\":\"token失效，请重新获取token\"}");
                return;
            }
            if ("expireOnce".equals(currentMode) && "tok-1".equals(supplied)) {
                write(exchange, 200, "{\"success\":false,\"code\":\"\",\"message\":\"token失效，请重新获取token\"}");
                return;
            }
            if (!validToken.get().equals(supplied)) {
                write(exchange, 200, "{\"success\":false,\"code\":\"\",\"message\":\"token失效，请重新获取token\"}");
                return;
            }
            write(exchange, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"total\":1,\"datas\":[{\"id\":1}]}}");
        });

        ApiHttpEngine engine = engine();
        Map<String, Object> responsePolicy = Map.of(
            "successPath", "success",
            "successValue", true,
            "codePath", "code",
            "successCode", "1000000000",
            "totalPath", "data.total"
        );
        ExecutionPlan postPlan = plan(
            Map.of(),
            Map.of(),
            Map.of(
                "auth", Map.of(
                    "provider", "jwtLogin",
                    "loginUrl", "/nccloud/opm/accesstoken?client_secret={{secrets.password}}",
                    "loginContentType", "application/x-www-form-urlencoded",
                    "tokenPath", "data.access_token",
                    "expiresInPath", "data.expires_in",
                    "tokenPlacement", "header",
                    "tokenHeaderName", "access_token"
                ),
                "secrets", Map.of("password", "ENC%2BSECRET%3D%3D"),
                "defaultHeaders", Map.of("Content-Type", "application/json;charset=utf-8")
            ),
            Map.of(
                "path", "/nccloud/api/pim/bi/queryData",
                "method", "POST",
                "bodyTemplate", "{}",
                "recordPath", "data.datas",
                "responsePolicy", responsePolicy
            )
        );

        // 1. Buffered preview/execution recovers from HTTP 200 token失效 by evicting stale token and re-logging in once
        List<ApiHttpEngine.ApiHttpResult> recovered = engine.execute(postPlan);
        assertThat(recovered).hasSize(1);
        assertThat(recovered.get(0).attempts()).isEqualTo(2);
        assertThat(recovered.get(0).records()).hasSize(1);
        assertThat(loginAttempts).hasValue(2);
        assertThat(bizAttempts).hasValue(2);

        // 2. Persistent HTTP 200 token失效 retries login at most once and evicts the rejected token
        mode.set("alwaysExpired");
        assertThatThrownBy(() -> engine.execute(postPlan))
            .isInstanceOf(ApiHttpException.class)
            .hasMessage("API 访问令牌已失效，请重新获取令牌")
            .satisfies(ex -> assertThat(((ApiHttpException) ex).getCode()).isEqualTo("API_RUNTIME_AUTH"));
        assertThat(loginAttempts).hasValue(3);
        assertThat(bizAttempts).hasValue(4);

        // 3. Streaming snapshot path also recovers when cached token expires with HTTP 200 token失效
        mode.set("ok");
        List<ApiHttpEngine.ApiHttpResult> warmed = engine.execute(postPlan);
        assertThat(warmed.get(0).attempts()).isEqualTo(1);
        assertThat(loginAttempts).hasValue(4);
        assertThat(bizAttempts).hasValue(5);

        validToken.set("server-evicted-tok-4");
        ApiSnapshotBodyReader snapshotReader = ApiSnapshotBodyReader.forSnapshot(
            new ApiSnapshotConfig("budget", false, Map.of("recordPath", "data.datas", "responsePolicy", responsePolicy))
        );
        AtomicInteger streamedRows = new AtomicInteger();
        engine.execute(postPlan, null, Map.of(), page -> {}, (page, body, maxResponseBytes) -> {
            try {
                var counts = snapshotReader.read(body, maxResponseBytes, maxResponseBytes, page.attempts(), (row, num) -> streamedRows.incrementAndGet());
                assertThat(counts.rows()).isEqualTo(1L);
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        assertThat(streamedRows).hasValue(1);
        assertThat(loginAttempts).hasValue(5);
        assertThat(bizAttempts).hasValue(7);
    }

    @Test
    void resolveDeclaredExpiresAt_normalizesSecondsMillisAndEpochBounds() {
        Instant now = Instant.parse("2026-12-01T04:00:00Z");
        assertThat(ApiHttpEngine.resolveDeclaredExpiresAt(0L, now)).isEqualTo(now);
        assertThat(ApiHttpEngine.resolveDeclaredExpiresAt(-30L, now)).isEqualTo(now);
        assertThat(ApiHttpEngine.resolveDeclaredExpiresAt(3600L, now)).isEqualTo(now.plusSeconds(3600L));
        assertThat(ApiHttpEngine.resolveDeclaredExpiresAt(1_800_000L, now)).isEqualTo(now.plusSeconds(1800L));
        assertThat(ApiHttpEngine.resolveDeclaredExpiresAt(7_200_000L, now)).isEqualTo(now.plusSeconds(7200L));
        assertThat(ApiHttpEngine.resolveDeclaredExpiresAt(now.plusSeconds(900L).getEpochSecond(), now))
            .isEqualTo(now.plusSeconds(900L));
        assertThat(ApiHttpEngine.resolveDeclaredExpiresAt(now.plusSeconds(900L).toEpochMilli(), now))
            .isEqualTo(now.plusSeconds(900L));
        assertThat(ApiHttpEngine.resolveDeclaredExpiresAt(now.plus(Duration.ofDays(30)).getEpochSecond(), now))
            .isEqualTo(now.plus(Duration.ofHours(24)));
    }

    private static void assertNoSecretLeakage(Throwable thrown, List<ILoggingEvent> logs, List<String> forbiddenTokens) {
        StringBuilder diagnostic = new StringBuilder();
        for (Throwable cur = thrown; cur != null; cur = cur.getCause()) {
            diagnostic.append(cur.getClass().getName()).append(": ").append(cur.getMessage()).append('\n');
        }
        for (ILoggingEvent event : logs) {
            diagnostic.append(event.getFormattedMessage()).append('\n');
            if (event.getThrowableProxy() != null) {
                diagnostic.append(event.getThrowableProxy().getMessage()).append('\n');
            }
        }
        String text = diagnostic.toString();
        for (String token : forbiddenTokens) {
            assertThat(text).as("diagnostic/log leaked sensitive token").doesNotContain(token);
        }
    }

    private static InetAddress discoverLocalPrivateIpv4() throws Exception {
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces.hasMoreElements()) {
            NetworkInterface iface = interfaces.nextElement();
            if (!iface.isUp() || iface.isLoopback()) {
                continue;
            }
            Enumeration<InetAddress> addresses = iface.getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress addr = addresses.nextElement();
                if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) {
                    return addr;
                }
            }
        }
        return InetAddress.getByName("10.18.24.7");
    }

    private void startServer(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.start();
    }

    private void startHttpsServer(com.sun.net.httpserver.HttpHandler handler) throws Exception {
        HttpsServer httpsServer = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpsServer.setHttpsConfigurator(new HttpsConfigurator(testServerSslContext()));
        server = httpsServer;
        server.createContext("/", handler);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.start();
    }

    private SSLContext testServerSslContext() throws Exception {
        KeyStore keyStore = testKeyStore();
        KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagerFactory.init(keyStore, TEST_KEYSTORE_PASSWORD);
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagerFactory.getKeyManagers(), null, null);
        return sslContext;
    }

    private String testServerCertificatePem() throws Exception {
        Certificate certificate = testKeyStore().getCertificate("api-test");
        String encoded = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(certificate.getEncoded());
        return "-----BEGIN CERTIFICATE-----\n" + encoded + "\n-----END CERTIFICATE-----";
    }

    private KeyStore testKeyStore() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(new ByteArrayInputStream(Base64.getDecoder().decode(TEST_KEYSTORE_BASE64)), TEST_KEYSTORE_PASSWORD);
        return keyStore;
    }

    private ApiHttpEngine engine() {
        return engine(duration -> {});
    }

    private ApiHttpEngine engine(ApiHttpEngine.Sleeper sleeper) {
        return new ApiHttpEngine(sleeper, testProperties(), InetAddress::getAllByName, true);
    }

    private ApiProperties testProperties() {
        ApiProperties properties = new ApiProperties();
        properties.setAllowHttp(true);
        properties.setAllowedHosts(List.of("127.0.0.1"));
        return properties;
    }

    private ExecutionPlan plan(
        Map<String, Object> requestPolicy,
        Map<String, Object> retryPolicy,
        Map<String, Object> resourceOverrides
    ) {
        return plan(requestPolicy, retryPolicy, Map.of(), resourceOverrides);
    }

    private ExecutionPlan plan(
        Map<String, Object> requestPolicy,
        Map<String, Object> retryPolicy,
        Map<String, Object> sourceOverrides,
        Map<String, Object> resourceOverrides
    ) {
        return planWithBaseUrl(
            "http://127.0.0.1:" + server.getAddress().getPort(),
            requestPolicy,
            retryPolicy,
            sourceOverrides,
            resourceOverrides
        );
    }

    private ExecutionPlan planWithBaseUrl(
        String baseUrl,
        Map<String, Object> requestPolicy,
        Map<String, Object> retryPolicy,
        Map<String, Object> sourceOverrides,
        Map<String, Object> resourceOverrides
    ) {
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("resourceId", "orders");
        resource.put("path", "/orders");
        resource.putAll(resourceOverrides);

        Map<String, Object> sourceConfig = new LinkedHashMap<>();
        sourceConfig.put("baseUrl", baseUrl);
        sourceConfig.putAll(sourceOverrides);
        if (!requestPolicy.isEmpty()) {
            sourceConfig.put("requestPolicy", requestPolicy);
        }
        if (!retryPolicy.isEmpty()) {
            sourceConfig.put("retryPolicy", retryPolicy);
        }
        sourceConfig.put("resources", List.of(resource));

        return new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of("sourceConfig", sourceConfig),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );
    }

    private ExecutionPlan jwtPlan() {
        return plan(
            Map.of(),
            Map.of(),
            Map.of(
                "auth",
                Map.of(
                    "provider",
                    "jwtLogin",
                    "loginUrl",
                    "/login",
                    "loginBodyTemplate",
                    "{\"username\":\"{{secretRefs.username}}\",\"password\":\"{{secretRefs.password}}\"}",
                    "tokenPath",
                    "$.data.token",
                    "expiresInPath",
                    "$.expiresIn"
                ),
                "secrets",
                Map.of("username", "api-user", "password", "api-pass")
            ),
            Map.of("path", "/orders")
        );
    }

    @Test
    void execute_shouldSkipBodyJsonParseOnProbeWhenPaginationOnlySetsMaxPages() throws Exception {
        startServer(exchange -> {
            if ("/login".equals(exchange.getRequestURI().getPath())) {
                write(exchange, 200, "{\"data\":{\"token\":\"probe-token\"},\"expiresIn\":600}");
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "text/html;charset=UTF-8");
            write(exchange, 200, "<!DOCTYPE html><html><body>ERP Portal</body></html>");
        });
        ExecutionPlan plan = plan(
            Map.of(),
            Map.of("maxRetries", 0),
            Map.of(
                "auth",
                Map.of(
                    "provider",
                    "jwtLogin",
                    "loginUrl",
                    "/login",
                    "loginBodyTemplate",
                    "{\"username\":\"{{secretRefs.username}}\",\"password\":\"{{secretRefs.password}}\"}",
                    "tokenPath",
                    "$.data.token",
                    "expiresInPath",
                    "$.expiresIn"
                ),
                "secrets",
                Map.of("username", "api-user", "password", "api-pass")
            ),
            Map.of("path", "/", "pagination", Map.of("maxPages", 1))
        );

        List<ApiHttpEngine.ApiHttpResult> results = engine().execute(plan);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).statusCode()).isEqualTo(200);
        assertThat(results.get(0).records()).isEmpty();
    }

    private String unsignedJwtWithExp(Instant expiresAt, String marker) {
        String header = base64Url("{\"alg\":\"none\",\"typ\":\"JWT\"}");
        String payload = base64Url("{\"exp\":" + expiresAt.getEpochSecond() + ",\"jti\":\"" + marker + "\"}");
        return header + "." + payload + ".";
    }

    private String base64Url(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
