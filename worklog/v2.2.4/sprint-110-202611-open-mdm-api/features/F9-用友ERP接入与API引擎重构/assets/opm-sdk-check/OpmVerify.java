import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import nccloud.open.api.auto.token.cur.utils.APICurUtils;
import nccloud.open.api.auto.token.cur.utils.Encryption;
import nccloud.open.api.auto.token.cur.utils.SHA256Util;

/** 用合成密钥让官方 SDK 调用本机模拟 OPM 服务端，并与纯 JDK 的独立实现逐项比对。 */
public class OpmVerify {
    static final OAEPParameterSpec OAEP = new OAEPParameterSpec(
        "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail == null ? "" : "  | " + detail));
    }

    // 独立实现：SHA1PRNG(SUN) 以公钥文本为种子生成 16 字节盐，Base64 后拼在原文后做 SHA-256
    static String sign(String text, String pubKey) throws Exception {
        SecureRandom random = SecureRandom.getInstance("SHA1PRNG", "SUN");
        random.setSeed(pubKey.getBytes(StandardCharsets.UTF_8));
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String saltText = Base64.getEncoder().encodeToString(salt);
        byte[] digest = MessageDigest.getInstance("SHA-256")
            .digest((text + saltText).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    // 独立实现：按实际模长拆块解密
    static String rsaDecrypt(PrivateKey key, String base64, int modulusBytes) throws Exception {
        byte[] data = Base64.getDecoder().decode(base64);
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(Cipher.DECRYPT_MODE, key, OAEP);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int off = 0; off < data.length; off += modulusBytes) {
            out.write(cipher.doFinal(data, off, Math.min(modulusBytes, data.length - off)));
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    // 独立实现：DTS 侧加密（与 SDK 相同的 117 字节切块）
    static String rsaEncrypt(PublicKey key, String plain) throws Exception {
        byte[] data = plain.getBytes(StandardCharsets.UTF_8);
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, key, OAEP);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int off = 0; off < data.length; off += 117) {
            out.write(cipher.doFinal(data, off, Math.min(117, data.length - off)));
        }
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    record Captured(String method, String path, String rawQuery, Map<String, List<String>> headers, byte[] body) {}

    static Map<String, String> parseRawQuery(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null) return map;
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            map.put(pair.substring(0, i), pair.substring(i + 1)); // 保留原始编码
        }
        return map;
    }

    static String header(Captured c, String name) {
        for (var e : c.headers().entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) return e.getValue().get(0);
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        String pubKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String clientId = "TEST_APP";
        String clientSecret = "synthetic-secret-" + "x".repeat(150); // 超过 117 字节，覆盖多块
        String bizCenter = "TEST_BC";

        List<Captured> captured = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", (HttpExchange ex) -> {
            byte[] body = ex.getRequestBody().readAllBytes();
            captured.add(new Captured(ex.getRequestMethod(), ex.getRequestURI().getRawPath(),
                ex.getRequestURI().getRawQuery(), new LinkedHashMap<>(ex.getRequestHeaders()), body));
            String resp;
            if (ex.getRequestURI().getPath().endsWith("/nccloud/opm/accesstoken")) {
                resp = "{\"success\":true,\"code\":\"1000000000\",\"message\":null,"
                    + "\"data\":{\"access_token\":\"tok-synthetic\",\"security_key\":\"unused\",\"expires_in\":7200}}";
            } else {
                resp = "{\"success\":true,\"code\":\"1000000000\",\"message\":null,"
                    + "\"data\":{\"total\":1,\"datas\":[{\"budget_code\":\"B1\",\"budget_name\":\"测试\"}]}}";
            }
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json;charset=utf-8");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        // ---- 1. 签名向量：SDK SHA256Util vs 独立实现 ----
        String[] vectors = {"", "{}", "{\"code\":[\"01\",\"T2001\"]}", "{\"name\":\"项目预算执行明细\",\"amount\":12.50}",
            clientId + clientSecret + pubKey};
        for (String v : vectors) {
            String sdk = SHA256Util.getSHA256(v, pubKey);
            String mine = sign(v, pubKey);
            check("签名一致 [" + (v.length() > 30 ? v.substring(0, 30) + "…" : v) + "]", sdk.equals(mine), null);
        }
        check("签名确定性（同输入两次相同）", SHA256Util.getSHA256("{}", pubKey).equals(SHA256Util.getSHA256("{}", pubKey)), null);
        System.out.println("INFO 本次 JVM {} 签名 = " + sign("{}", pubKey).substring(0, 16) + "…（跨进程比对用）");

        // ---- 2. RSA：SDK 加密 → 独立私钥解密；独立加密 → 独立解密；JDK 默认参数解密会失败 ----
        String sdkCipher = Encryption.pubEncrypt(pubKey, clientSecret);
        check("SDK 加密可被独立私钥还原（2048 位，按 256 字节拆块）",
            rsaDecrypt(pair.getPrivate(), sdkCipher, 256).equals(clientSecret), "密文长度 " + Base64.getDecoder().decode(sdkCipher).length + " 字节");
        check("DTS 独立加密可被还原", rsaDecrypt(pair.getPrivate(), rsaEncrypt(pair.getPublic(), clientSecret), 256).equals(clientSecret), null);
        boolean defaultMgfFails;
        try {
            Cipher c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
            c.init(Cipher.DECRYPT_MODE, pair.getPrivate()); // JDK 默认 MGF1 用 SHA-1
            c.doFinal(Base64.getDecoder().decode(sdkCipher), 0, 256);
            defaultMgfFails = false;
        } catch (Exception e) {
            defaultMgfFails = true;
        }
        check("不显式传 OAEP 参数（MGF1=SHA-1）时无法解密 SDK 密文", defaultMgfFails, "实现时必须显式传 MGF1ParameterSpec.SHA256");
        boolean sdkPriDecryptFails;
        try {
            String pri = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
            nccloud.open.api.auto.token.cur.utils.Decryption.priDecrypt(pri, sdkCipher);
            sdkPriDecryptFails = false;
        } catch (Exception e) {
            sdkPriDecryptFails = true;
        }
        check("SDK 自带 priDecrypt 按 128 字节拆块，对 2048 位密钥失败（与 DTS 无关）", sdkPriDecryptFails, null);

        // ---- 3. 让 SDK 真实调用模拟服务端 ----
        APICurUtils util = new APICurUtils();
        util.init("127.0.0.1", String.valueOf(port), bizCenter, clientId, clientSecret, pubKey, "ignored-user", null);
        String token = util.getToken();
        util.setApiUrl("nccloud/api/pim/bi/queryData");
        String bodyText = "{\"name\":\"项目预算执行明细\"}";
        String result = util.getAPIRetrun(token, bodyText);
        server.stop(0);

        check("共发出 2 个请求", captured.size() == 2, String.valueOf(captured.size()));
        Captured t = captured.get(0);
        Map<String, String> q = parseRawQuery(t.rawQuery());
        check("令牌请求：POST /nccloud/opm/accesstoken", "POST".equals(t.method()) && t.path().equals("/nccloud/opm/accesstoken"), t.method() + " " + t.path());
        check("令牌请求：Content-Type=application/x-www-form-urlencoded",
            "application/x-www-form-urlencoded".equals(header(t, "Content-Type")), header(t, "Content-Type"));
        check("令牌请求：请求体为空", t.body().length == 0, t.body().length + " bytes");
        check("令牌请求：参数全部在 URL 上", q.keySet().containsAll(List.of("grant_type", "client_id", "client_secret", "biz_center", "signature")) && q.size() == 5, q.keySet().toString());
        check("令牌请求：grant_type=client_credentials", "client_credentials".equals(q.get("grant_type")), null);
        check("令牌请求：没有 username/usercode（client 模式不用 ncc_user）", !q.containsKey("username") && header(t, "usercode") == null, null);
        String secretDecoded = URLDecoder.decode(q.get("client_secret"), StandardCharsets.UTF_8);
        check("令牌请求：client_secret 单次 URL 解码后可还原原文", rsaDecrypt(pair.getPrivate(), secretDecoded, 256).equals(clientSecret), null);
        check("令牌请求：signature = sign(clientId + 原始密钥 + 公钥)", sign(clientId + clientSecret + pubKey, pubKey).equals(q.get("signature")), null);

        Captured b = captured.get(1);
        check("业务请求：POST /nccloud/api/pim/bi/queryData，无 URL 参数", "POST".equals(b.method()) && b.path().equals("/nccloud/api/pim/bi/queryData") && b.rawQuery() == null, b.rawQuery());
        check("业务请求：Content-Type=application/json;charset=utf-8", "application/json;charset=utf-8".equals(header(b, "Content-Type")), header(b, "Content-Type"));
        check("业务请求：access_token 在请求头", "tok-synthetic".equals(header(b, "access_token")), null);
        check("业务请求：client_id 在请求头", clientId.equals(header(b, "client_id")), null);
        check("业务请求：repeat_check=Y、ucg_flag=y 在请求头", "Y".equals(header(b, "repeat_check")) && "y".equals(header(b, "ucg_flag")), null);
        check("业务请求：请求体为 UTF-8 原文（L0 不加密）", new String(b.body(), StandardCharsets.UTF_8).equals(bodyText), null);
        check("业务请求：signature = sign(clientId + 请求体原文 + 公钥)", sign(clientId + bodyText + pubKey, pubKey).equals(header(b, "signature")), null);
        check("业务请求：签名不含 access_token（换令牌后签名不变）", !sign(clientId + "tok-synthetic" + bodyText + pubKey, pubKey).equals(header(b, "signature")), null);
        check("SDK 返回原始响应正文（末尾追加 CRLF）", result.startsWith("{\"success\":true") && result.endsWith("\r\n"), null);

        System.out.println("\n请求头名称（业务请求）：" + b.headers().keySet());
        System.out.printf("%n结果：%d 通过，%d 失败%n", pass, fail);
        if (fail > 0) System.exit(1);
    }
}
