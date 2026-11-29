package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorContext;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ApiOpmExampleJsonIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    private static final String SANITIZED_FIXTURE_PATH = "/fixtures/yonbip-opm-budget-exec-sanitized.json";
    private static final String CLIENT_ID = "SYNTHETIC_APP";
    private static final String BIZ_CENTER = "SYNTHETIC_BC";
    private static final String CLIENT_SECRET = "synthetic-client-secret-for-it-01";

    private final ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetDatabase() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.execute("DROP SCHEMA public CASCADE");
        jdbc.execute("CREATE SCHEMA public");
    }

    @Test
    void managedOpmSnapshotPublishesCompleteBatchesAndPreservesPreviousDataOnFailure() throws Exception {
        OpmBundle opm = generateOpmBundle();
        ArrayNode initial = sanitizedFixtureRows();
        assertThat(initial).hasSize(116);
        assertThat(initial.get(0)).isEqualTo(initial.get(115));

        AtomicReference<JsonNode> response = new AtomicReference<>(envelope(true, initial.size(), initial));
        AtomicInteger logins = new AtomicInteger();
        AtomicInteger businessStatus = new AtomicInteger(200);
        AtomicReference<String> activeToken = new AtomicReference<>("fixture-token-1");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/nccloud/opm/accesstoken", exchange -> {
            boolean valid = verifyLoginExchange(exchange, opm);
            if (valid) {
                logins.incrementAndGet();
            }
            respond(
                exchange,
                valid ? 200 : 400,
                mapper.readTree(
                    "{\"success\":true,\"code\":1000000000,\"data\":{\"access_token\":\"" + activeToken.get() + "\",\"expires_in\":3600}}"
                )
            );
        });
        server.createContext("/nccloud/api/pim/bi/queryData", exchange -> {
            boolean valid = verifyBusinessExchange(exchange, opm, activeToken.get(), "{}");
            respond(exchange, valid ? businessStatus.get() : 400, response.get());
        });

        UUID sourceId = UUID.randomUUID();
        ApiProperties policy = new ApiProperties();
        // Local HTTP stub. Production private destinations are exercised by ApiHttpEngineTest & OpmViaJwtLoginCheck.
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, policy, InetAddress::getAllByName, true);
        var targets = allowTargets();
        var executor = new ApiIngestionExecutor(engine, landing(policy, targets), null, policy);
        IngestionTask task = task(100L, "opm-snapshot", sourceId);
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            ExecutionPlan plan = plan(task, sourceId, baseUrl, opm, "/nccloud/api/pim/bi/queryData", "data.datas", "ods_api_erp_snapshot", Map.of(), false, false);
            assertThat(executor.execute(plan, task, execution(1)).rowsWritten()).isEqualTo(116);
            assertRecords("ods_api_erp_snapshot", initial);

            ArrayNode changed = initial.deepCopy();
            changed.remove(1);
            ObjectNode updatedRow = ((ObjectNode) changed.get(1)).deepCopy();
            updatedRow.put("budget_name", "合成预算项目变更");
            changed.set(1, updatedRow);
            ObjectNode addedRow = ((ObjectNode) initial.get(0)).deepCopy();
            addedRow.put("material_code", "SYN-MAT-999");
            addedRow.put("pray_mny", new BigDecimal("1234567890123456.123456"));
            changed.add(addedRow);
            response.set(envelope(true, changed.size(), changed));
            assertThat(executor.execute(plan, task, execution(3)).rowsWritten()).isEqualTo(116);
            assertRecords("ods_api_erp_snapshot", changed);
            assertThat(logins.get()).isEqualTo(1);

            reject(executor, plan, task, 2, "已有更新的 API 快照");
            // Tuning expiresInPath or passwordRef does not change data scope and must still publish to the same table
            ExecutionPlan tunedAuthPlan = plan(
                task, sourceId, baseUrl, opm, "/nccloud/api/pim/bi/queryData", "data.datas", "ods_api_erp_snapshot",
                Map.of(), false, false, null, "application/x-www-form-urlencoded"
            );
            assertThat(executor.execute(tunedAuthPlan, task, execution(30)).rowsWritten()).isEqualTo(116);
            assertRecords("ods_api_erp_snapshot", changed);

            reject(
                executor,
                plan(task, sourceId, baseUrl, opm, "/nccloud/api/pim/bi/queryData", "data.datas", "ods_api_erp_snapshot", Map.of("org", "new-scope"), false, false),
                task,
                40,
                "取数范围已变更"
            );
            response.set(envelope(true, initial.size() + 1, initial));
            reject(executor, plan, task, 50, "总条数不一致");

            // Business failure with empty array & business failure with data=null both preserve previous snapshot
            response.set(envelope(false, 0, mapper.createArrayNode()));
            ExecutionPlan permitsEmpty = plan(task, sourceId, baseUrl, opm, "/nccloud/api/pim/bi/queryData", "data.datas", "ods_api_erp_snapshot", Map.of(), true, false);
            assertThatThrownBy(() -> executor.execute(permitsEmpty, task, execution(55))).isInstanceOf(ApiHttpException.class);
            assertRecords("ods_api_erp_snapshot", changed);

            ObjectNode bizFailNull = mapper.createObjectNode().put("success", false).put("code", 1).put("message", "denied").put("errorStack", "secret-stack");
            bizFailNull.putNull("data");
            response.set(bizFailNull);
            assertThatThrownBy(() -> executor.execute(plan, task, execution(60)))
                .isInstanceOf(ApiHttpException.class)
                .hasMessageNotContaining("secret-stack");
            assertRecords("ods_api_erp_snapshot", changed);

            response.set(envelope(true, 0, mapper.createArrayNode()));
            reject(executor, plan, task, 70, "禁止用空快照");
            assertRecords("ods_api_erp_snapshot", changed);

            response.set(envelope(true, changed.size(), changed));
            jdbc.execute("ALTER TABLE ods_api_erp_snapshot ADD CONSTRAINT reject_insert CHECK (false) NOT VALID");
            assertThatThrownBy(() -> executor.execute(plan, task, execution(80))).isInstanceOf(IllegalStateException.class);
            assertRecords("ods_api_erp_snapshot", changed);
            jdbc.execute("ALTER TABLE ods_api_erp_snapshot DROP CONSTRAINT reject_insert");

            jdbc.execute("""
                CREATE FUNCTION skip_snapshot_delete() RETURNS trigger LANGUAGE plpgsql AS
                'BEGIN RETURN NULL; END;'
                """);
            jdbc.execute("""
                CREATE TRIGGER skip_snapshot_delete BEFORE DELETE ON ods_api_erp_snapshot
                FOR EACH ROW EXECUTE FUNCTION skip_snapshot_delete()
                """);
            ObjectNode triggerCheckRow = addedRow.deepCopy();
            triggerCheckRow.put("material_code", "SYN-MAT-TRIGGER-CHECK");
            response.set(envelope(true, 1, mapper.createArrayNode().add(triggerCheckRow)));
            reject(executor, plan, task, 90, "目标表行数或批次归属校验失败");
            assertRecords("ods_api_erp_snapshot", changed);
            jdbc.execute("DROP TRIGGER skip_snapshot_delete ON ods_api_erp_snapshot");

            businessStatus.set(206);
            reject(executor, plan, task, 100, "一页完整响应");
            businessStatus.set(200);
            response.set(envelope(true, 1, mapper.createArrayNode().addNull()));
            reject(executor, plan, task, 110, "每条记录必须是 JSON 对象");
            assertRecords("ods_api_erp_snapshot", changed);
            response.set(envelope(true, changed.size(), changed));

            when(targets.checkUnboundTarget(any(), any(), anyString(), anyString()))
                .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, false, false));
            reject(executor, plan, task, 120, "写入权限未获验证");
            assertRecords("ods_api_erp_snapshot", changed);
            when(targets.checkUnboundTarget(any(), any(), anyString(), anyString()))
                .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, true, true));

            response.set(envelope(true, 0, mapper.createArrayNode()));
            assertThat(executor.execute(permitsEmpty, task, execution(130)).rowsWritten()).isZero();
            assertRecords("ods_api_erp_snapshot", mapper.createArrayNode());

            IngestionTask otherTask = task(101L, "other-task", sourceId);
            response.set(envelope(true, changed.size(), changed));
            reject(
                executor,
                plan(otherTask, sourceId, baseUrl, opm, "/nccloud/api/pim/bi/queryData", "data.datas", "ods_api_erp_snapshot", Map.of(), false, false),
                otherTask,
                140,
                "已归属其他任务"
            );
        } finally {
            executor.shutdownWorkers();
            server.stop(0);
        }
    }

    @Test
    void midStreamDisconnectPreservesPreviousSnapshot() throws Exception {
        OpmBundle opm = generateOpmBundle();
        ArrayNode initial = sanitizedFixtureRows();
        byte[] okResponseBytes = mapper.writeValueAsBytes(envelope(true, initial.size(), initial));
        byte[] tokenResponseBytes = mapper.writeValueAsBytes(
            mapper.readTree("{\"success\":true,\"code\":1000000000,\"data\":{\"access_token\":\"tok-stream\",\"expires_in\":3600}}")
        );
        AtomicBoolean disconnectBusiness = new AtomicBoolean(false);
        ExecutorService socketPool = Executors.newCachedThreadPool();

        try (ServerSocket serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            socketPool.submit(() -> {
                while (!serverSocket.isClosed()) {
                    try (Socket client = serverSocket.accept()) {
                        String requestHead = readHttpHead(client.getInputStream());
                        OutputStream out = client.getOutputStream();
                        if (requestHead.contains("POST /nccloud/opm/accesstoken")) {
                            writeRawHttpResponse(out, tokenResponseBytes);
                        } else if (disconnectBusiness.get()) {
                            // Advertise 50KB body, send truncated JSON fragment, and close abruptly mid-stream
                            byte[] partial = "{\"success\":true,\"code\":1000000000,\"data\":{\"total\":116,\"datas\":[{\"pk_org\":\"partial"
                                .getBytes(StandardCharsets.UTF_8);
                            String header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 50000\r\nConnection: close\r\n\r\n";
                            out.write(header.getBytes(StandardCharsets.US_ASCII));
                            out.write(partial);
                            out.flush();
                        } else {
                            writeRawHttpResponse(out, okResponseBytes);
                        }
                    } catch (IOException ignored) {
                        // expected when test shuts down ServerSocket
                    }
                }
            });

            UUID sourceId = UUID.randomUUID();
            ApiProperties policy = new ApiProperties();
            ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, policy, InetAddress::getAllByName, true);
            var executor = new ApiIngestionExecutor(engine, landing(policy, allowTargets()), null, policy);
            IngestionTask task = task(200L, "opm-disconnect", sourceId);
            String baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort();
            ExecutionPlan plan = plan(task, sourceId, baseUrl, opm, "/nccloud/api/pim/bi/queryData", "data.datas", "ods_api_erp_disconnect", Map.of(), false, false);
            try {
                assertThat(executor.execute(plan, task, execution(1)).rowsWritten()).isEqualTo(116);
                assertRecords("ods_api_erp_disconnect", initial);

                disconnectBusiness.set(true);
                assertThatThrownBy(() -> executor.execute(plan, task, execution(2))).isInstanceOf(ApiHttpException.class);
                assertRecords("ods_api_erp_disconnect", initial);
            } finally {
                executor.shutdownWorkers();
            }
        } finally {
            socketPool.shutdownNow();
        }
    }

    @Test
    void token401RefreshRetryFailureAndExpiryRefreshWorkEndToEnd() throws Exception {
        OpmBundle opm = generateOpmBundle();
        ArrayNode rows = mapper.createArrayNode();
        ArrayNode fullFixture = sanitizedFixtureRows();
        rows.add(fullFixture.get(0));
        rows.add(fullFixture.get(1));

        AtomicInteger logins = new AtomicInteger();
        AtomicInteger tokenExpirySeconds = new AtomicInteger(3600);
        AtomicBoolean failLogin = new AtomicBoolean(false);
        AtomicBoolean expireBusinessOnce = new AtomicBoolean(false);
        AtomicReference<String> currentToken = new AtomicReference<>("");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/nccloud/opm/accesstoken", exchange -> {
            if (failLogin.get()) {
                respond(exchange, 500, mapper.readTree("{\"success\":false,\"code\":\"LOGIN_ERR\",\"message\":\"auth down\"}"));
                return;
            }
            boolean valid = verifyLoginExchange(exchange, opm);
            if (!valid) {
                respond(exchange, 400, mapper.readTree("{\"success\":false,\"code\":\"BAD_LOGIN\"}"));
                return;
            }
            String token = "tok-" + logins.incrementAndGet();
            currentToken.set(token);
            respond(
                exchange,
                200,
                mapper.readTree(
                    "{\"success\":true,\"code\":1000000000,\"data\":{\"access_token\":\"" + token + "\",\"expires_in\":" + tokenExpirySeconds.get() + "}}"
                )
            );
        });
        server.createContext("/nccloud/api/pim/bi/queryData", exchange -> {
            String supplied = exchange.getRequestHeaders().getFirst("access_token");
            if (expireBusinessOnce.compareAndSet(true, false) || !currentToken.get().equals(supplied)) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            boolean valid = verifyBusinessExchange(exchange, opm, currentToken.get(), "{}");
            respond(exchange, valid ? 200 : 400, envelope(true, rows.size(), rows));
        });

        UUID sourceId = UUID.randomUUID();
        ApiProperties policy = new ApiProperties();
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, policy, InetAddress::getAllByName, true);
        var executor = new ApiIngestionExecutor(engine, landing(policy, allowTargets()), null, policy);
        IngestionTask task = task(300L, "opm-token-lifecycle", sourceId);
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            // Default OPM configuration (no Idempotency-Key) still evicts stale token and re-authenticates once on 401 (ADR-F9-07 Option B)
            ExecutionPlan plan = plan(task, sourceId, baseUrl, opm, "/nccloud/api/pim/bi/queryData", "data.datas", "ods_api_erp_token", Map.of(), false, false);

            // 1. Initial login + cache reuse
            assertThat(executor.execute(plan, task, execution(1)).rowsWritten()).isEqualTo(2);
            assertThat(executor.execute(plan, task, execution(2)).rowsWritten()).isEqualTo(2);
            assertThat(logins.get()).isEqualTo(1);

            // 2. Business 401 -> re-login and recover
            expireBusinessOnce.set(true);
            assertThat(executor.execute(plan, task, execution(3)).rowsWritten()).isEqualTo(2);
            assertThat(logins.get()).isEqualTo(2);

            // 3. Business 401 + login failure -> fails cleanly and preserves snapshot
            expireBusinessOnce.set(true);
            failLogin.set(true);
            assertThatThrownBy(() -> executor.execute(plan, task, execution(4))).isInstanceOf(ApiHttpException.class);
            assertRecords("ods_api_erp_token", rows);
            failLogin.set(false);

            // 4. Short expiresInPath (<= 60s refresh skew) -> proactive re-login on next execution
            tokenExpirySeconds.set(10);
            assertThat(executor.execute(plan, task, execution(5)).rowsWritten()).isEqualTo(2);
            assertThat(logins.get()).isEqualTo(3);
            assertThat(executor.execute(plan, task, execution(6)).rowsWritten()).isEqualTo(2);
            assertThat(logins.get()).isEqualTo(4);
        } finally {
            executor.shutdownWorkers();
            server.stop(0);
        }
    }

    @Test
    void secondResourceOnSameManagedConnectionLandsIndependently() throws Exception {
        OpmBundle opm = generateOpmBundle();
        ArrayNode budgetRows = mapper.createArrayNode();
        ArrayNode fullFixture = sanitizedFixtureRows();
        budgetRows.add(fullFixture.get(0));
        budgetRows.add(fullFixture.get(1));

        ArrayNode projectRows = mapper.createArrayNode();
        projectRows.add(mapper.createObjectNode().put("project_code", "SYN-PRJ-01").put("project_name", "合成项目档案一"));
        projectRows.add(mapper.createObjectNode().put("project_code", "SYN-PRJ-02").put("project_name", "合成项目档案二"));
        projectRows.add(mapper.createObjectNode().put("project_code", "SYN-PRJ-03").put("project_name", "合成项目档案三"));

        AtomicInteger logins = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/nccloud/opm/accesstoken", exchange -> {
            boolean valid = verifyLoginExchange(exchange, opm);
            if (valid) {
                logins.incrementAndGet();
            }
            respond(
                exchange,
                valid ? 200 : 400,
                mapper.readTree("{\"success\":true,\"code\":1000000000,\"data\":{\"access_token\":\"shared-tok\",\"expires_in\":3600}}")
            );
        });
        server.createContext("/nccloud/api/pim/bi/queryData", exchange -> {
            boolean valid = verifyBusinessExchange(exchange, opm, "shared-tok", "{}");
            respond(exchange, valid ? 200 : 400, envelope(true, budgetRows.size(), budgetRows));
        });
        server.createContext("/nccloud/api/pim/bi/queryProjects", exchange -> {
            boolean valid = verifyBusinessExchange(exchange, opm, "shared-tok", "{}");
            ObjectNode root = mapper.createObjectNode().put("success", true).put("code", 1000000000);
            root.putObject("data").put("total", projectRows.size()).set("items", projectRows);
            respond(exchange, valid ? 200 : 400, root);
        });

        UUID sharedSourceId = UUID.randomUUID();
        ApiProperties policy = new ApiProperties();
        ApiHttpEngine engine = new ApiHttpEngine(duration -> {}, policy, InetAddress::getAllByName, true);
        var executor = new ApiIngestionExecutor(engine, landing(policy, allowTargets()), null, policy);
        IngestionTask taskA = task(401L, "opm-budget", sharedSourceId);
        IngestionTask taskB = task(402L, "opm-projects", sharedSourceId);
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            ExecutionPlan planA = plan(taskA, sharedSourceId, baseUrl, opm, "/nccloud/api/pim/bi/queryData", "data.datas", "ods_api_erp_budget_exec", Map.of(), false, false);
            ExecutionPlan planB = plan(taskB, sharedSourceId, baseUrl, opm, "/nccloud/api/pim/bi/queryProjects", "data.items", "ods_api_erp_projects", Map.of(), false, false);

            assertThat(executor.execute(planA, taskA, execution(1)).rowsWritten()).isEqualTo(2);
            assertThat(executor.execute(planB, taskB, execution(2)).rowsWritten()).isEqualTo(3);
            assertThat(logins.get()).isEqualTo(1);
            assertRecords("ods_api_erp_budget_exec", budgetRows);
            assertRecords("ods_api_erp_projects", projectRows);
        } finally {
            executor.shutdownWorkers();
            server.stop(0);
        }
    }

    private record OpmBundle(
        KeyPair keyPair,
        String publicKeyText,
        String loginUrl,
        String encryptedSecret,
        Map<String, Object> defaultHeaders
    ) {}

    private OpmBundle generateOpmBundle() throws Exception {
        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
        keyGen.initialize(2048);
        KeyPair pair = keyGen.generateKeyPair();
        String pubKeyText = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());

        Path tool = locateOpmCredentialTool();
        Path pubFile = Files.createTempFile("opm-it-pubkey-", ".txt");
        try {
            Files.writeString(pubFile, pubKeyText, StandardCharsets.UTF_8);
            ProcessBuilder pb = new ProcessBuilder(
                "java",
                tool.toString(),
                "--biz-center",
                BIZ_CENTER,
                "--client-id",
                CLIENT_ID,
                "--public-key-file",
                pubFile.toString()
            );
            pb.redirectErrorStream(true);
            Process process = pb.start();
            try (OutputStream stdin = process.getOutputStream()) {
                stdin.write((CLIENT_SECRET + "\n").getBytes(StandardCharsets.UTF_8));
                stdin.flush();
            }
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.waitFor()).as("OpmCredential output: %s", stdout).isZero();
            assertThat(stdout).doesNotContain(CLIENT_SECRET);

            List<String> lines = stdout.lines().toList();
            String loginUrl = null;
            String encryptedSecret = null;
            StringBuilder headersJson = new StringBuilder();
            boolean inHeaders = false;
            for (int i = 0; i < lines.size(); i++) {
                String trimmed = lines.get(i).trim();
                if ("登录 URL".equals(trimmed) && i + 1 < lines.size()) {
                    loginUrl = lines.get(++i).trim();
                } else if ("登录密码（托管密钥）".equals(trimmed) && i + 1 < lines.size()) {
                    encryptedSecret = lines.get(++i).trim();
                } else if ("默认请求头".equals(trimmed)) {
                    inHeaders = true;
                } else if (inHeaders) {
                    headersJson.append(lines.get(i)).append('\n');
                }
            }
            Map<String, Object> headers = mapper.readValue(
                headersJson.toString(),
                new TypeReference<LinkedHashMap<String, Object>>() {}
            );
            assertThat(loginUrl).contains("client_secret={{secrets.password}}");
            assertThat(encryptedSecret).isNotBlank();
            return new OpmBundle(pair, pubKeyText, loginUrl, encryptedSecret, headers);
        } finally {
            Files.deleteIfExists(pubFile);
        }
    }

    private Path locateOpmCredentialTool() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve("tools/yonbip-opm/OpmCredential.java");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("未找到 tools/yonbip-opm/OpmCredential.java");
    }

    private boolean verifyLoginExchange(HttpExchange exchange, OpmBundle opm) throws IOException {
        byte[] body = exchange.getRequestBody().readAllBytes();
        if (!"POST".equals(exchange.getRequestMethod())
            || !"application/x-www-form-urlencoded".equals(exchange.getRequestHeaders().getFirst("Content-Type"))
            || body.length != 0) {
            return false;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        if (query.size() != 5
            || !"client_credentials".equals(query.get("grant_type"))
            || !CLIENT_ID.equals(query.get("client_id"))
            || !BIZ_CENTER.equals(query.get("biz_center"))) {
            return false;
        }
        try {
            String decrypted = rsaDecrypt(opm.keyPair().getPrivate(), query.get("client_secret"));
            String expectedSignature = opmSign(CLIENT_ID + CLIENT_SECRET + opm.publicKeyText(), opm.publicKeyText());
            return CLIENT_SECRET.equals(decrypted) && expectedSignature.equals(query.get("signature"));
        } catch (Exception ex) {
            throw new IOException("OPM login verification failed", ex);
        }
    }

    private boolean verifyBusinessExchange(HttpExchange exchange, OpmBundle opm, String expectedToken, String expectedBody) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        try {
            String expectedSignature = opmSign(CLIENT_ID + body + opm.publicKeyText(), opm.publicKeyText());
            return "POST".equals(exchange.getRequestMethod())
                && expectedBody.equals(body)
                && expectedToken.equals(exchange.getRequestHeaders().getFirst("access_token"))
                && CLIENT_ID.equals(exchange.getRequestHeaders().getFirst("client_id"))
                && "Y".equals(exchange.getRequestHeaders().getFirst("repeat_check"))
                && "y".equals(exchange.getRequestHeaders().getFirst("ucg_flag"))
                && expectedSignature.equals(exchange.getRequestHeaders().getFirst("signature"));
        } catch (Exception ex) {
            throw new IOException("OPM business verification failed", ex);
        }
    }

    private static String opmSign(String text, String publicKeyText) throws Exception {
        SecureRandom random = SecureRandom.getInstance("SHA1PRNG", "SUN");
        random.setSeed(publicKeyText.getBytes(StandardCharsets.UTF_8));
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String salted = text + Base64.getEncoder().encodeToString(salt);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(salted.getBytes(StandardCharsets.UTF_8)));
    }

    private static String rsaDecrypt(PrivateKey privateKey, String base64Ciphertext) throws Exception {
        if (base64Ciphertext == null) {
            return null;
        }
        byte[] data = Base64.getDecoder().decode(base64Ciphertext);
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(
            Cipher.DECRYPT_MODE,
            privateKey,
            new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)
        );
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int off = 0; off < data.length; off += 256) {
            out.write(cipher.doFinal(data, off, Math.min(256, data.length - off)));
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> query = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return query;
        }
        for (String pair : raw.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                query.put(pair.substring(0, idx), URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8));
            }
        }
        return query;
    }

    private ArrayNode sanitizedFixtureRows() throws IOException {
        try (InputStream in = getClass().getResourceAsStream(SANITIZED_FIXTURE_PATH)) {
            assertThat(in).as("missing fixture %s", SANITIZED_FIXTURE_PATH).isNotNull();
            JsonNode root = mapper.readTree(in);
            return (ArrayNode) root.path("data").path("datas").deepCopy();
        }
    }

    private ModelTargetGuard allowTargets() throws Exception {
        var targets = mock(ModelTargetGuard.class);
        when(targets.checkUnboundTarget(any(), any(), anyString(), anyString()))
            .thenReturn(new ModelTargetGuard.UnboundTargetPolicy(true, true, true));
        return targets;
    }

    @Test
    void upgradesBothHistoricalOpmReceiptFormatsAndIndexesExistingStore() throws Exception {
        var service = landing(new ApiProperties(), allowTargets());
        var task = task(300L, "snapshot-upgrade", UUID.fromString("00000000-0000-0000-0000-000000000123"));
        var auth = Map.of("provider", "jwtLogin", "tokenPath", "data.access_token", "loginUrl",
            "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=app&biz_center=ledger&client_secret={{secrets.password}}&signature=fixture");
        publishScopeFixture(service, task, auth, 1, "ledger");
        jdbc.execute("DROP INDEX dts_api_receipt_snapshot_target_exec_idx");

        // Unversioned digests for this fixed URL and UUID, from 47d931b00 and 502f0a58f respectively.
        setReceiptScope(1, "88c408645e0ee68787d056f2ff29df3fc534b9129d78ef8f8bc03da3e08b30c3");
        publishScopeFixture(service, task, auth, 2, "ledger");
        assertThat(jdbc.queryForObject("SELECT to_regclass('dts_api_receipt_snapshot_target_exec_idx') IS NOT NULL", Boolean.class)).isTrue();
        String versioned = jdbc.queryForObject(
            "SELECT metrics #>> '{snapshot,scope}' FROM dts_api_ingestion_batch_receipt WHERE execution_id=2", String.class);
        assertThat(versioned).startsWith("v3:");
        setReceiptScope(2, "b01f86ea15f45490a1f027621a63b2e3fd82e4261daa457e54a2ec5a55d2b00e");
        var otherLedger = new LinkedHashMap<>(auth);
        otherLedger.put("loginUrl", auth.get("loginUrl").replace("biz_center=ledger", "biz_center=other"));
        assertThatThrownBy(() -> publishScopeFixture(service, task, otherLedger, 3, "other")).hasStackTraceContaining("取数范围已变更");
        publishScopeFixture(service, task, auth, 4, "ledger");
        assertThat(jdbc.queryForObject(
            "SELECT metrics #>> '{snapshot,scope}' FROM dts_api_ingestion_batch_receipt WHERE execution_id=4", String.class)).isEqualTo(versioned);
    }

    @Test
    void protectsLoginBodyTenantAndRejectsUnverifiableHistoricalScope() throws Exception {
        var service = landing(new ApiProperties(), allowTargets());
        var task = task(300L, "tenant-scope", UUID.fromString("00000000-0000-0000-0000-000000000123"));
        var tenantA = Map.of("provider", "jwtLogin", "tokenPath", "data.access_token", "loginUrl", "/login", "loginBodyTemplate", "{\"tenant\":\"A\"}");
        var tenantB = new LinkedHashMap<>(tenantA);
        tenantB.put("loginBodyTemplate", "{\"tenant\":\"B\"}");
        publishScopeFixture(service, task, tenantA, 1, "A");
        assertThatThrownBy(() -> publishScopeFixture(service, task, tenantB, 2, "B")).hasStackTraceContaining("取数范围已变更");
        setReceiptScope(1, "a21b9be93a541566d2d32ecf2514f0292b427f8ff154229b6452b28238fb6c4d"); // weak hash shared by A and B
        assertThatThrownBy(() -> publishScopeFixture(service, task, tenantB, 3, "B")).hasStackTraceContaining("取数范围已变更");
        assertThat(jdbc.queryForObject("SELECT _dts_raw_record ->> 'tenant' FROM ods_api_scope_fixture", String.class)).isEqualTo("A");
        setReceiptScope(1, "7200ff3689d6804492e4fdbf90f1c1640960c4fcd422dde55ef481e0ce2c5ce5"); // full legacy hash for A
        publishScopeFixture(service, task, tenantA, 4, "A");
    }

    private void setReceiptScope(long executionId, String scope) {
        assertThat(jdbc.update("UPDATE dts_api_ingestion_batch_receipt SET metrics=jsonb_set(metrics, '{snapshot,scope}', to_jsonb(?::text)) WHERE execution_id=?",
            scope, executionId)).isEqualTo(1);
    }

    private void publishScopeFixture(ApiRawLandingService service, IngestionTask task, Map<String, String> auth, long executionId, String tenant) {
        String url = "https://erp.test";
        var resource = Map.of("resourceId", "budget", "path", "/budget", "method", "POST", "bodyTemplate", "{}",
            "recordPath", "data.datas", "targetTable", "ods_api_scope_fixture", "landing", Map.of("writeMode", "replace_snapshot"),
            "responsePolicy", Map.of("successPath", "success", "successValue", true, "codePath", "code", "successCode", "1000000000", "totalPath", "data.total"));
        var source = Map.of("baseUrl", url, "authProvider", "jwtLogin", "auth", auth, "resource", resource);
        var plan = new ExecutionPlan("api-http", "api", "1.0.0", null, Map.of("sourceConfig", source, "syncMode", "full_refresh"),
            List.of(), new ExecutionPlan.CheckpointPolicy("none", null, "fixture"), Map.of());
        var page = new ApiHttpEngine.ApiHttpResult("budget", java.net.URI.create(url + "/budget"), 200, Map.of(),
            new byte[0], 1, 1, List.of(mapper.createObjectNode().put("tenant", tenant)), null, 1L);
        assertThat(service.land(plan, task, execution(executionId), List.of(page)).rowsWritten()).isEqualTo(1);
    }

    private ApiRawLandingService landing(ApiProperties policy, ModelTargetGuard targets) throws Exception {
        var metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenAnswer(call ->
            DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        return new ApiRawLandingService(metadata, null, mapper, policy, targets);
    }

    private IngestionTask task(long id, String name, UUID sourceId) {
        IngestionTask task = new IngestionTask();
        task.setId(id);
        task.setName(name);
        task.setSourceDataSourceId(sourceId);
        task.setDestinationConfig(mapper.valueToTree(Map.of("jdbcUrl", POSTGRES.getJdbcUrl())));
        return task;
    }

    private ExecutionPlan plan(
        IngestionTask task,
        UUID sourceId,
        String baseUrl,
        OpmBundle opm,
        String path,
        String recordPath,
        String targetTable,
        Map<String, String> query,
        boolean allowEmpty,
        boolean enablePostRetry
    ) {
        return plan(task, sourceId, baseUrl, opm, path, recordPath, targetTable, query, allowEmpty, enablePostRetry,
            "data.expires_in", "application/x-www-form-urlencoded");
    }

    private ExecutionPlan plan(
        IngestionTask task,
        UUID sourceId,
        String baseUrl,
        OpmBundle opm,
        String path,
        String recordPath,
        String targetTable,
        Map<String, String> query,
        boolean allowEmpty,
        boolean enablePostRetry,
        String expiresInPath,
        String loginContentType
    ) {
        Map<String, Object> resource = Map.of(
            "resourceId", "erp_" + task.getId(),
            "path", path,
            "method", "POST",
            "query", query,
            "bodyTemplate", "{}",
            "recordPath", recordPath,
            "targetTable", targetTable,
            "responsePolicy", Map.of(
                "successPath", "success",
                "successValue", true,
                "codePath", "code",
                "successCode", "1000000000",
                "totalPath", "data.total"
            ),
            "landing", Map.of("writeMode", "replace_snapshot", "allowEmptySnapshot", allowEmpty)
        );
        Map<String, Object> headers = new LinkedHashMap<>(opm.defaultHeaders());
        if (enablePostRetry) {
            headers.put("Idempotency-Key", "dts-readonly-query");
        }
        Map<String, Object> auth = new LinkedHashMap<>();
        auth.put("provider", "jwtLogin");
        auth.put("loginUrl", opm.loginUrl());
        auth.put("tokenPath", "data.access_token");
        if (expiresInPath != null) {
            auth.put("expiresInPath", expiresInPath);
        }
        auth.put("tokenPlacement", "header");
        auth.put("tokenHeaderName", "access_token");
        if (loginContentType != null) {
            auth.put("loginContentType", loginContentType);
        }
        if (expiresInPath == null) {
            auth.put("passwordRef", "password");
        }
        Map<String, Object> config = Map.of(
            "sourceDataSourceId", sourceId.toString(),
            "baseUrl", baseUrl,
            "authProvider", "jwtLogin",
            "auth", auth,
            "secrets", Map.of("password", opm.encryptedSecret()),
            "requestPolicy", Map.of("allowHttp", true),
            "defaultHeaders", headers,
            "resource", resource
        );
        return new ApiHttpSourceConnector().buildExecutionPlan(
            new SourceConnectorContext(task.getId(), task.getName(), sourceId, "httpreader", config, "full_refresh", Map.of(), List.of())
        );
    }

    private IngestionExecution execution(long id) {
        IngestionExecution execution = new IngestionExecution();
        execution.setId(id);
        execution.setBatchId("fixture-batch-" + id);
        execution.setEffectiveConfigChecksum("fixture-config");
        execution.setRuntimeControlSnapshot(mapper.createObjectNode().put("apiCommitReceiptVersion", 1));
        return execution;
    }

    private JsonNode envelope(boolean success, long total, ArrayNode records) {
        var root = mapper.createObjectNode().put("success", success).put("code", success ? 1000000000 : 1);
        root.putObject("data").put("total", total).set("datas", records);
        return root;
    }

    private void respond(HttpExchange exchange, int status, JsonNode response) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(response);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var body = exchange.getResponseBody()) {
            body.write(bytes);
        }
    }

    private static String readHttpHead(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            buf.write(b);
            byte[] arr = buf.toByteArray();
            int len = arr.length;
            if (len >= 4 && arr[len - 4] == '\r' && arr[len - 3] == '\n' && arr[len - 2] == '\r' && arr[len - 1] == '\n') {
                break;
            }
        }
        return buf.toString(StandardCharsets.US_ASCII);
    }

    private static void writeRawHttpResponse(OutputStream out, byte[] body) throws IOException {
        String header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private void assertRecords(String table, ArrayNode expected) {
        List<JsonNode> actual = jdbc.query("SELECT _dts_raw_record::text FROM " + table, (row, index) -> {
            try {
                return mapper.readTree(row.getString(1));
            } catch (IOException error) {
                throw new IllegalStateException("测试目标不是合法 JSON", error);
            }
        });
        assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
    }

    private void reject(ApiIngestionExecutor executor, ExecutionPlan plan, IngestionTask task, long id, String reason) {
        assertThatThrownBy(() -> executor.execute(plan, task, execution(id)))
            .isInstanceOf(RuntimeException.class)
            .hasStackTraceContaining(reason);
    }
}
