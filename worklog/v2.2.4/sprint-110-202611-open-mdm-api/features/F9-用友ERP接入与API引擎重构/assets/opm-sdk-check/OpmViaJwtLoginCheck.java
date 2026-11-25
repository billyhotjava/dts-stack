package com.yuzhi.dts.ingestion.service.etl.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.spec.MGF1ParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import nccloud.open.api.auto.token.cur.utils.Encryption;
import nccloud.open.api.auto.token.cur.utils.SHA256Util;

/**
 * 不改现有引擎代码：用现有 jwtLogin + defaultHeaders 配置调用严格校验的模拟 OPM 服务端。
 * 加密密钥和签名由官方 SDK 预先算好（模拟“运维用小工具离线计算一次”）。
 */
public class OpmViaJwtLoginCheck {
    static int pass = 0, fail = 0;
    static void check(String name, boolean ok, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail == null ? "" : "  | " + detail));
    }

    static String rsaDecrypt(PrivateKey key, String base64) throws Exception {
        byte[] data = Base64.getDecoder().decode(base64);
        Cipher c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        c.init(Cipher.DECRYPT_MODE, key, new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int off = 0; off < data.length; off += 256) out.write(c.doFinal(data, off, Math.min(256, data.length - off)));
        return out.toString(StandardCharsets.UTF_8);
    }

    static Map<String, String> query(String raw) {
        Map<String, String> m = new LinkedHashMap<>();
        if (raw == null) return m;
        for (String p : raw.split("&")) { int i = p.indexOf('='); m.put(p.substring(0, i), URLDecoder.decode(p.substring(i + 1), StandardCharsets.UTF_8)); }
        return m;
    }

    static void write(HttpExchange ex, int status, String body) throws java.io.IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json;charset=utf-8");
        ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) ex.getResponseBody().write(b);
        ex.close();
    }

    public static void main(String[] args) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair pair = g.generateKeyPair();
        String pubKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String clientId = "TEST_APP", bizCenter = "TEST_BC", clientSecret = "synthetic-secret-123";

        // ---- 离线预计算（官方 SDK）----
        String encSecret = Encryption.pubEncrypt(pubKey, clientSecret);
        String tokenSig = SHA256Util.getSHA256(clientId + clientSecret + pubKey, pubKey);
        String bodySig = SHA256Util.getSHA256(clientId + "{}" + pubKey, pubKey);

        // ---- 严格模拟服务端 ----
        AtomicInteger logins = new AtomicInteger(), business = new AtomicInteger();
        AtomicInteger tokenSeq = new AtomicInteger();
        List<String> validTokens = new ArrayList<>();
        Map<String, String> lastLogin = new LinkedHashMap<>();
        String[] mode = {"ok"};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            try {
                byte[] body = ex.getRequestBody().readAllBytes();
                String path = ex.getRequestURI().getPath();
                if (path.equals("/nccloud/opm/accesstoken")) {
                    logins.incrementAndGet();
                    Map<String, String> q = query(ex.getRequestURI().getRawQuery());
                    lastLogin.clear(); lastLogin.putAll(q);
                    lastLogin.put("#contentType", ex.getRequestHeaders().getFirst("Content-Type"));
                    lastLogin.put("#bodyLen", String.valueOf(body.length));
                    boolean ok = "client_credentials".equals(q.get("grant_type")) && clientId.equals(q.get("client_id"))
                        && bizCenter.equals(q.get("biz_center")) && clientSecret.equals(rsaDecrypt(pair.getPrivate(), q.get("client_secret")))
                        && SHA256Util.getSHA256(clientId + clientSecret + pubKey, pubKey).equals(q.get("signature"));
                    if (!ok) { write(ex, 200, "{\"success\":false,\"code\":\"AUTH_BAD\",\"message\":\"bad token request\",\"data\":null}"); return; }
                    String tok = "tok-" + tokenSeq.incrementAndGet();
                    synchronized (validTokens) { validTokens.add(tok); }
                    write(ex, 200, "{\"success\":true,\"code\":\"1000000000\",\"data\":{\"access_token\":\"" + tok + "\",\"expires_in\":7200}}");
                    return;
                }
                business.incrementAndGet();
                String tok = ex.getRequestHeaders().getFirst("access_token");
                String sig = ex.getRequestHeaders().getFirst("signature");
                String bodyText = new String(body, StandardCharsets.UTF_8);
                boolean sigOk = SHA256Util.getSHA256(clientId + bodyText + pubKey, pubKey).equals(sig);
                boolean headersOk = clientId.equals(ex.getRequestHeaders().getFirst("client_id"))
                    && "Y".equals(ex.getRequestHeaders().getFirst("repeat_check"));
                boolean tokOk; synchronized (validTokens) { tokOk = validTokens.contains(tok); }
                if ("expire-once".equals(mode[0])) { mode[0] = "ok"; synchronized (validTokens) { validTokens.clear(); } write(ex, 401, ""); return; }
                if (!tokOk) { write(ex, 401, ""); return; }
                if (!sigOk || !headersOk) { write(ex, 200, "{\"success\":false,\"code\":\"SIGN_BAD\",\"message\":\"sign\",\"data\":null}"); return; }
                if ("biz-fail-null".equals(mode[0])) { write(ex, 200, "{\"success\":false,\"code\":\"E1\",\"message\":\"x\",\"errorStack\":\"stack\",\"data\":null}"); return; }
                if ("biz-fail-empty".equals(mode[0])) { write(ex, 200, "{\"success\":false,\"code\":\"E1\",\"message\":\"x\",\"data\":{\"total\":0,\"datas\":[]}}"); return; }
                StringBuilder rows = new StringBuilder();
                for (int i = 0; i < 115; i++) rows.append(i == 0 ? "" : ",").append("{\"budget_code\":\"B").append(i).append("\",\"budget_name\":\"预算").append(i).append("\"}");
                write(ex, 200, "{\"success\":true,\"code\":\"1000000000\",\"message\":null,\"data\":{\"total\":115,\"datas\":[" + rows + "]}}");
            } catch (Exception e) {
                write(ex, 500, "");
            }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();

        // ---- 现有能力的配置 ----
        String loginUrl = "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=" + clientId + "&biz_center=" + bizCenter
            + "&client_secret=" + URLEncoder.encode(encSecret, StandardCharsets.UTF_8) + "&signature=" + tokenSig;
        Map<String, Object> auth = new LinkedHashMap<>();
        auth.put("provider", "jwtLogin");
        auth.put("loginUrl", loginUrl);
        auth.put("loginMethod", "POST");
        auth.put("tokenPath", "data.access_token");
        auth.put("expiresInPath", "data.expires_in");
        auth.put("tokenPlacement", "header");
        auth.put("tokenHeaderName", "access_token");
        Map<String, Object> defaultHeaders = new LinkedHashMap<>();
        defaultHeaders.put("client_id", clientId);
        defaultHeaders.put("signature", bodySig);
        defaultHeaders.put("repeat_check", "Y");
        defaultHeaders.put("ucg_flag", "y");
        defaultHeaders.put("Content-Type", "application/json;charset=utf-8");
        defaultHeaders.put("Idempotency-Key", "dts-readonly-query");
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("resourceId", "budget_exec");
        resource.put("path", "/nccloud/api/pim/bi/queryData");
        resource.put("method", "POST");
        resource.put("bodyTemplate", new LinkedHashMap<>()); // 前端提交的是对象 {}
        resource.put("recordPath", "data.datas");
        Map<String, Object> sourceConfig = new LinkedHashMap<>();
        sourceConfig.put("baseUrl", base);
        sourceConfig.put("auth", auth);
        sourceConfig.put("defaultHeaders", defaultHeaders);
        sourceConfig.put("secrets", Map.of());
        sourceConfig.put("resources", List.of(resource));
        ExecutionPlan plan = new ExecutionPlan("api-http", "api", "1.2.0", null, Map.of("sourceConfig", sourceConfig), List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"), Map.of("engine", "api-http"));

        ApiProperties props = new ApiProperties();
        props.setAllowHttp(true);
        props.setAllowedHosts(List.of("127.0.0.1"));
        ApiHttpEngine engine = new ApiHttpEngine(d -> {}, props, InetAddress::getAllByName, true); // true 仅为放行 127.0.0.1（对应 H01）

        // 1. 正常
        var r1 = engine.execute(plan);
        int rows1 = r1.stream().mapToInt(r -> r.records().size()).sum();
        check("取令牌请求通过严格校验（密钥可解密、签名正确）", logins.get() == 1 && r1.get(0).statusCode() == 200, "logins=" + logins.get());
        check("业务请求通过严格校验，取到 115 行", rows1 == 115, "rows=" + rows1);
        System.out.println("INFO 登录请求 Content-Type=" + lastLogin.get("#contentType") + "，请求体长度=" + lastLogin.get("#bodyLen") + "（SDK 为 form、空体）");
        // 2. 令牌缓存
        engine.execute(plan);
        check("第二次执行复用缓存令牌，不再登录", logins.get() == 1, "logins=" + logins.get());
        // 3. 令牌失效 401 → 重新登录并重试一次（靠 Idempotency-Key 打开 POST 重试）
        mode[0] = "expire-once";
        var r3 = engine.execute(plan);
        check("业务 401 后重新登录并重试成功", logins.get() == 2 && r3.stream().mapToInt(r -> r.records().size()).sum() == 115, "logins=" + logins.get());
        // 4. 业务失败 data=null
        mode[0] = "biz-fail-null";
        String err4 = null;
        try { engine.execute(plan); } catch (Exception e) { err4 = e.getMessage(); }
        check("success=false 且 data=null 时任务失败", err4 != null, err4);
        check("失败信息不含 errorStack 内容", err4 == null || !err4.contains("stack"), null);
        // 5. 业务失败但带空数组（现有引擎的缺口）
        mode[0] = "biz-fail-empty";
        int rows5 = -1; String err5 = null;
        try { rows5 = engine.execute(plan).stream().mapToInt(r -> r.records().size()).sum(); } catch (Exception e) { err5 = e.getMessage(); }
        System.out.println("INFO success=false 但 data.datas=[] 时：" + (err5 == null ? "被当作成功，0 行" : "失败 " + err5));
        server.stop(0);
        System.out.printf("%n结果：%d 通过，%d 失败%n", pass, fail);
        if (fail > 0) System.exit(1);
    }
}
