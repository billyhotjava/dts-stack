package com.yuzhi.dts.ingestion.service.etl.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

/**
 * S2/T02 正式写法引擎验证（S2-TC04）：
 * 1. 不依赖用友 SDK：调用仓库内纯 JDK 单文件工具 tools/yonbip-opm/OpmCredential.java 生成登录 URL、托管密钥与默认请求头。
 * 2. 登录 URL 使用 {{secrets.password}} 占位符，加密密钥存放在 secrets 中。
 * 3. 关闭测试专用放行开关（allowNonGlobalTargetsForTests=false），通过正式 private-targets 精确放行本地 RFC1918 地址。
 * 4. 校验 application/x-www-form-urlencoded 空体取令牌、responsePolicy 拦截业务失败空数组、401 重取及未批准私网拒绝。
 */
public class OpmViaJwtLoginCheck {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    static int pass = 0;
    static int fail = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
        } else {
            fail++;
        }
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail == null ? "" : "  | " + detail));
    }

    static String sign(String text, String pubKey) throws Exception {
        SecureRandom random = SecureRandom.getInstance("SHA1PRNG", "SUN");
        random.setSeed(pubKey.getBytes(StandardCharsets.UTF_8));
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String salted = text + Base64.getEncoder().encodeToString(salt);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(salted.getBytes(StandardCharsets.UTF_8)));
    }

    static String rsaDecrypt(PrivateKey key, String base64) throws Exception {
        byte[] data = Base64.getDecoder().decode(base64);
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)
        );
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int off = 0; off < data.length; off += 256) {
            out.write(cipher.doFinal(data, off, Math.min(256, data.length - off)));
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    static Map<String, String> query(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return map;
        }
        for (String pair : raw.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                map.put(pair.substring(0, idx), URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8));
            }
        }
        return map;
    }

    static void write(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json;charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            ex.getResponseBody().write(bytes);
        }
        ex.close();
    }

    static InetAddress discoverLocalPrivateIpv4() throws Exception {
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
        throw new IllegalStateException("未找到可用的本机 RFC1918 私网地址，无法在关闭测试开关的情况下绑定私网模拟服务端");
    }

    record ToolOutput(String loginUrl, String encryptedSecret, Map<String, Object> defaultHeaders, String rawOutput) {}

    static Path locateOpmCredentialTool() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve("tools/yonbip-opm/OpmCredential.java");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("未找到离线凭据工具 tools/yonbip-opm/OpmCredential.java");
    }

    static ToolOutput runOpmCredentialTool(String bizCenter, String clientId, String pubKey, String clientSecret) throws Exception {
        Path toolPath = locateOpmCredentialTool();
        Path pubFile = Files.createTempFile("opm-pubkey-", ".txt");
        try {
            Files.writeString(pubFile, pubKey, StandardCharsets.UTF_8);
            ProcessBuilder pb = new ProcessBuilder(
                "java",
                toolPath.toString(),
                "--biz-center",
                bizCenter,
                "--client-id",
                clientId,
                "--public-key-file",
                pubFile.toString()
            );
            pb.redirectErrorStream(true);
            Process process = pb.start();
            try (OutputStream stdin = process.getOutputStream()) {
                stdin.write((clientSecret + "\n").getBytes(StandardCharsets.UTF_8));
                stdin.flush();
            }
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = process.waitFor();
            if (code != 0) {
                throw new IllegalStateException("OpmCredential.java 执行失败 exit=" + code + " output=" + stdout);
            }
            List<String> lines = stdout.lines().toList();
            String loginUrl = null;
            String encryptedSecret = null;
            StringBuilder headersJson = new StringBuilder();
            boolean inHeaders = false;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if ("登录 URL".equals(line) && i + 1 < lines.size()) {
                    loginUrl = lines.get(++i).trim();
                } else if ("登录密码（托管密钥）".equals(line) && i + 1 < lines.size()) {
                    encryptedSecret = lines.get(++i).trim();
                } else if ("默认请求头".equals(line)) {
                    inHeaders = true;
                } else if (inHeaders) {
                    headersJson.append(lines.get(i)).append('\n');
                }
            }
            Map<String, Object> defaultHeaders = MAPPER.readValue(
                headersJson.toString(),
                new TypeReference<LinkedHashMap<String, Object>>() {}
            );
            return new ToolOutput(loginUrl, encryptedSecret, defaultHeaders, stdout);
        } finally {
            Files.deleteIfExists(pubFile);
        }
    }

    public static void main(String[] args) throws Exception {
        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
        keyGen.initialize(2048);
        KeyPair pair = keyGen.generateKeyPair();
        String pubKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String clientId = "TEST_APP";
        String bizCenter = "TEST_BC";
        String clientSecret = "synthetic-secret-123";

        // ---- 1. 调用 S2/T01 纯 JDK 离线工具生成正式配置 ----
        ToolOutput generated = runOpmCredentialTool(bizCenter, clientId, pubKey, clientSecret);
        check(
            "OpmCredential 产出保留托管密钥占位符且不泄露应用密钥原文",
            generated.loginUrl() != null
                && generated.loginUrl().contains("client_secret={{secrets.password}}")
                && generated.encryptedSecret() != null
                && !generated.rawOutput().contains(clientSecret)
                && !generated.defaultHeaders().containsKey("Idempotency-Key"),
            "headers=" + generated.defaultHeaders().keySet()
        );

        // ---- 2. 绑定本机 RFC1918 私网地址并启动严格模拟 OPM 服务端 ----
        InetAddress privateIp = discoverLocalPrivateIpv4();
        AtomicInteger logins = new AtomicInteger();
        AtomicInteger tokenSeq = new AtomicInteger();
        List<String> validTokens = new ArrayList<>();
        Map<String, String> lastLogin = new LinkedHashMap<>();
        String[] mode = { "ok" };

        HttpServer server = HttpServer.create(new InetSocketAddress(privateIp, 0), 0);
        server.createContext("/", ex -> {
            try {
                byte[] body = ex.getRequestBody().readAllBytes();
                String path = ex.getRequestURI().getPath();
                if ("/nccloud/opm/accesstoken".equals(path)) {
                    logins.incrementAndGet();
                    Map<String, String> q = query(ex.getRequestURI().getRawQuery());
                    lastLogin.clear();
                    lastLogin.putAll(q);
                    lastLogin.put("#contentType", ex.getRequestHeaders().getFirst("Content-Type"));
                    lastLogin.put("#bodyLen", String.valueOf(body.length));
                    boolean ok = "POST".equals(ex.getRequestMethod())
                        && "application/x-www-form-urlencoded".equals(ex.getRequestHeaders().getFirst("Content-Type"))
                        && body.length == 0
                        && q.size() == 5
                        && "client_credentials".equals(q.get("grant_type"))
                        && clientId.equals(q.get("client_id"))
                        && bizCenter.equals(q.get("biz_center"))
                        && clientSecret.equals(rsaDecrypt(pair.getPrivate(), q.get("client_secret")))
                        && sign(clientId + clientSecret + pubKey, pubKey).equals(q.get("signature"));
                    if (!ok) {
                        write(ex, 200, "{\"success\":false,\"code\":\"AUTH_BAD\",\"message\":\"bad token request\",\"data\":null}");
                        return;
                    }
                    String tok = "tok-" + tokenSeq.incrementAndGet();
                    synchronized (validTokens) {
                        validTokens.add(tok);
                    }
                    write(
                        ex,
                        200,
                        "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"" + tok + "\",\"expires_in\":7200}}"
                    );
                    return;
                }
                String tok = ex.getRequestHeaders().getFirst("access_token");
                String sig = ex.getRequestHeaders().getFirst("signature");
                String bodyText = new String(body, StandardCharsets.UTF_8);
                boolean sigOk = sign(clientId + bodyText + pubKey, pubKey).equals(sig);
                boolean headersOk = clientId.equals(ex.getRequestHeaders().getFirst("client_id"))
                    && "Y".equals(ex.getRequestHeaders().getFirst("repeat_check"))
                    && "y".equals(ex.getRequestHeaders().getFirst("ucg_flag"));
                boolean tokOk;
                synchronized (validTokens) {
                    tokOk = validTokens.contains(tok);
                }
                if ("expire-once".equals(mode[0])) {
                    mode[0] = "ok";
                    synchronized (validTokens) {
                        validTokens.clear();
                    }
                    write(ex, 401, "");
                    return;
                }
                if (!tokOk) {
                    write(ex, 401, "");
                    return;
                }
                if (!sigOk || !headersOk) {
                    write(ex, 200, "{\"success\":false,\"code\":\"SIGN_BAD\",\"message\":\"sign\",\"data\":null}");
                    return;
                }
                if ("biz-fail-null".equals(mode[0])) {
                    write(ex, 200, "{\"success\":false,\"code\":\"E1\",\"message\":\"x\",\"errorStack\":\"secret-stack\",\"data\":null}");
                    return;
                }
                if ("biz-fail-empty".equals(mode[0])) {
                    write(ex, 200, "{\"success\":false,\"code\":\"E1\",\"message\":\"x\",\"data\":{\"total\":0,\"datas\":[]}}");
                    return;
                }
                StringBuilder rows = new StringBuilder();
                for (int i = 0; i < 115; i++) {
                    rows.append(i == 0 ? "" : ",")
                        .append("{\"budget_code\":\"B").append(i).append("\",\"budget_name\":\"合成预算").append(i).append("\"}");
                }
                write(
                    ex,
                    200,
                    "{\"success\":true,\"code\":\"1000000000\",\"message\":null,\"data\":{\"total\":115,\"datas\":[" + rows + "]}}"
                );
            } catch (Exception e) {
                write(ex, 500, "");
            }
        });
        server.start();
        int port = server.getAddress().getPort();
        String approvedHost = "erp-opm.internal.test";
        String baseUrl = "http://" + approvedHost + ":" + port;

        try {
            // ---- 3. 正式 private-targets 放行，关闭测试专用开关 ----
            ApiProperties props = new ApiProperties();
            props.setPrivateTargets(List.of(approvedHost + ":" + port));
            ApiHttpEngine engine = new ApiHttpEngine(d -> {}, props, host -> new InetAddress[] { privateIp }, false);

            UUID sourceId = UUID.randomUUID();
            Map<String, Object> auth = new LinkedHashMap<>();
            auth.put("provider", "jwtLogin");
            auth.put("loginUrl", generated.loginUrl());
            auth.put("loginMethod", "POST");
            auth.put("loginContentType", "application/x-www-form-urlencoded");
            auth.put("tokenPath", "data.access_token");
            auth.put("expiresInPath", "data.expires_in");
            auth.put("tokenPlacement", "header");
            auth.put("tokenHeaderName", "access_token");

            Map<String, Object> defaultHeaders = new LinkedHashMap<>(generated.defaultHeaders());
            // 仅在模拟已确认重放安全时开启 POST 401 重试（ADR-F9-07）
            defaultHeaders.put("Idempotency-Key", "dts-readonly-query");

            Map<String, Object> resource = new LinkedHashMap<>();
            resource.put("resourceId", "budget_exec");
            resource.put("path", "/nccloud/api/pim/bi/queryData");
            resource.put("method", "POST");
            resource.put("bodyTemplate", "{}");
            resource.put("recordPath", "data.datas");
            resource.put(
                "responsePolicy",
                Map.of(
                    "successPath",
                    "success",
                    "successValue",
                    true,
                    "codePath",
                    "code",
                    "successCode",
                    "1000000000",
                    "totalPath",
                    "data.total"
                )
            );

            Map<String, Object> sourceConfig = new LinkedHashMap<>();
            sourceConfig.put("sourceDataSourceId", sourceId.toString());
            sourceConfig.put("baseUrl", baseUrl);
            sourceConfig.put("auth", auth);
            sourceConfig.put("defaultHeaders", defaultHeaders);
            sourceConfig.put("secrets", Map.of("password", generated.encryptedSecret()));
            sourceConfig.put("requestPolicy", Map.of("allowHttp", true));
            sourceConfig.put("resources", List.of(resource));

            ExecutionPlan plan = new ExecutionPlan(
                "api-http",
                "api",
                "1.2.0",
                null,
                Map.of("sourceConfig", sourceConfig, "sourceDataSourceId", sourceId.toString()),
                List.of(),
                new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
                Map.of("engine", "api-http")
            );

            // 1. 正常取令牌 + 取数（通过正式 private-targets，未开测试放行开关）
            var r1 = engine.execute(plan);
            int rows1 = r1.stream().mapToInt(r -> r.records().size()).sum();
            check(
                "经正式 private-targets 与托管密钥完成表单空体取令牌（密钥可解密、签名正确）",
                logins.get() == 1
                    && r1.get(0).statusCode() == 200
                    && "application/x-www-form-urlencoded".equals(lastLogin.get("#contentType"))
                    && "0".equals(lastLogin.get("#bodyLen")),
                "privateIp=" + privateIp.getHostAddress() + ", logins=" + logins.get() + ", ct=" + lastLogin.get("#contentType")
            );
            check(
                "业务请求通过严格校验，取到 115 行且声明总数一致",
                rows1 == 115 && Long.valueOf(115L).equals(r1.get(0).declaredTotal()),
                "rows=" + rows1 + ", declaredTotal=" + r1.get(0).declaredTotal()
            );

            // 2. 令牌缓存复用
            engine.execute(plan);
            check("第二次执行复用缓存令牌，不再登录", logins.get() == 1, "logins=" + logins.get());

            // 3. 令牌失效 401 -> 重新登录并重试一次
            mode[0] = "expire-once";
            var r3 = engine.execute(plan);
            check(
                "业务 401 后重新登录并重试成功",
                logins.get() == 2 && r3.stream().mapToInt(r -> r.records().size()).sum() == 115,
                "logins=" + logins.get()
            );

            // 4. 业务失败 data=null 且不泄露 errorStack
            mode[0] = "biz-fail-null";
            String err4 = null;
            try {
                engine.execute(plan);
            } catch (Exception e) {
                err4 = e.getMessage();
            }
            check("success=false 且 data=null 时任务失败", err4 != null, err4);
            check("失败信息不含 errorStack 内容", err4 != null && !err4.contains("secret-stack"), null);

            // 5. 业务失败但带空数组（通过 responsePolicy 拦截，修复 H04）
            mode[0] = "biz-fail-empty";
            ApiHttpException err5 = null;
            try {
                engine.execute(plan);
            } catch (ApiHttpException e) {
                err5 = e;
            }
            check(
                "success=false 但 data.datas=[] 时按 responsePolicy 拦截失败",
                err5 != null && "API_RUNTIME_BUSINESS_ERROR".equals(err5.getCode()),
                err5 == null ? "unexpected success" : err5.getCode()
            );

            // 6. 未批准的私网别名主机（同 IP）被拒绝
            Map<String, Object> aliasConfig = new LinkedHashMap<>(sourceConfig);
            aliasConfig.put("baseUrl", "http://alias.internal.test:" + port);
            ExecutionPlan aliasPlan = new ExecutionPlan(
                "api-http",
                "api",
                "1.2.0",
                null,
                Map.of("sourceConfig", aliasConfig, "sourceDataSourceId", sourceId.toString()),
                List.of(),
                new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
                Map.of("engine", "api-http")
            );
            ApiHttpException err6 = null;
            try {
                engine.execute(aliasPlan);
            } catch (ApiHttpException e) {
                err6 = e;
            }
            check(
                "同私网 IP 但未登记白名单的主机被拒绝",
                err6 != null && "API_RUNTIME_BLOCKED_URL".equals(err6.getCode()),
                err6 == null ? "unexpected success" : err6.getCode()
            );
        } finally {
            server.stop(0);
        }

        System.out.printf("%n结果：%d 通过，%d 失败%n", pass, fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
