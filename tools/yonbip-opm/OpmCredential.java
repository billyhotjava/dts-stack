import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.Console;
import java.io.InputStreamReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

public class OpmCredential {
    private static final int SDK_CHUNK_BYTES = 117;
    private static final OAEPParameterSpec OAEP_SHA256 =
        new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);

    public static void main(String[] args) throws Exception {
        if (Arrays.equals(args, new String[] { "--help" })) {
            System.out.println(
                "用法（JDK 21）：java tools/yonbip-opm/OpmCredential.java --biz-center <账套> --client-id <应用> --public-key-file <公钥文件> [--body <请求体>]"
            );
            System.out.println(
                "用法（仅 JRE 21 交付包）：java -jar tools/yonbip-opm/OpmCredential.jar --biz-center <账套> --client-id <应用> --public-key-file <公钥文件> [--body <请求体>]"
            );
            return;
        }

        Map<String, String> options = parseOptions(args);
        String bizCenter = identifier(options.get("--biz-center"), "--biz-center");
        String clientId = identifier(options.get("--client-id"), "--client-id");
        String publicKeyFile = options.get("--public-key-file");
        if (publicKeyFile == null || publicKeyFile.isBlank()) {
            throw new IllegalArgumentException("请通过 --public-key-file 提供用友 Base64 公钥文件");
        }

        String publicKeyText = readSingleLinePublicKey(Path.of(publicKeyFile));
        RSAPublicKey publicKey = parseRsaPublicKey(publicKeyText);
        String requestBody = options.getOrDefault("--body", "{}");
        String clientSecret = readSecret();
        if (clientSecret == null || clientSecret.isBlank()) {
            throw new IllegalArgumentException("应用密钥不能为空");
        }

        String loginSignature = sign(clientId + clientSecret + publicKeyText, publicKeyText);
        String businessSignature = sign(clientId + requestBody + publicKeyText, publicKeyText);
        String encryptedSecret = URLEncoder.encode(encrypt(publicKey, clientSecret), StandardCharsets.UTF_8);

        System.out.printf(
            "登录 URL%n/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=%s&biz_center=%s&client_secret={{secrets.password}}&signature=%s%n",
            clientId, bizCenter, loginSignature
        );
        System.out.printf("登录密码（托管密钥）%n%s%n", encryptedSecret);
        // Same fingerprint as dts-ingestion log field req_body_sha8: the signature above only matches this exact body.
        String bodySha8 = HexFormat.of()
            .formatHex(MessageDigest.getInstance("SHA-256").digest(requestBody.getBytes(StandardCharsets.UTF_8)))
            .substring(0, 8);
        System.out.printf("业务请求体指纹（对照 dts-ingestion 日志 req_body_sha8）%n%s%n", bodySha8);
        System.out.printf("""
            默认请求头
            {
              "client_id": "%s",
              "signature": "%s",
              "repeat_check": "Y",
              "ucg_flag": "y",
              "Content-Type": "application/json;charset=utf-8"
            }
            """, clientId, businessSignature);
    }

    private static Map<String, String> parseOptions(String[] args) {
        Set<String> allowed = Set.of("--biz-center", "--client-id", "--public-key-file", "--body");
        if (args.length % 2 != 0) {
            throw new IllegalArgumentException("参数和值必须成对提供。使用 --help 查看用法");
        }
        Map<String, String> options = new HashMap<>();
        for (int index = 0; index < args.length; index += 2) {
            String option = args[index];
            if (!allowed.contains(option) || options.putIfAbsent(option, args[index + 1]) != null) {
                throw new IllegalArgumentException("存在未知或重复的参数。使用 --help 查看用法");
            }
        }
        return options;
    }

    private static String readSingleLinePublicKey(Path file) throws Exception {
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        if (raw.startsWith("\uFEFF")) {
            raw = raw.substring(1);
        }
        String text = raw.strip();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("公钥文件不能为空");
        }
        if (text.contains("-----BEGIN") || text.contains("-----END")) {
            throw new IllegalArgumentException(
                "公钥文件包含 PEM 头尾标记，请去除头尾并整理为单行 Base64 文本（与用友 OPM 服务端存储格式保持一致）"
            );
        }
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                throw new IllegalArgumentException(
                    "公钥文件包含换行或空白字符，请整理为单行 Base64 文本后再计算签名（签名种子依赖公钥原文）"
                );
            }
        }
        return text;
    }

    private static RSAPublicKey parseRsaPublicKey(String publicKeyText) throws Exception {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(publicKeyText);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("公钥文件不是合法的单行 Base64 X.509 文本", ex);
        }
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decoded));
        } catch (Exception ex) {
            throw new IllegalArgumentException("公钥内容无法解析为 RSA X.509 公钥，请核对用友提供的公钥文本", ex);
        }
    }

    private static String identifier(String value, String option) {
        if (value == null || !value.matches("[a-zA-Z0-9._~-]+")) {
            throw new IllegalArgumentException(option + " 必须是可直接用于 URL 的非空编码");
        }
        return value;
    }

    private static String readSecret() throws Exception {
        Console console = System.console();
        if (console == null) {
            return new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
        }
        char[] password = console.readPassword("输入应用密钥（输入不回显）: ");
        if (password == null) {
            return null;
        }
        try {
            return new String(password);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static String sign(String text, String publicKeyText) throws Exception {
        SecureRandom random = SecureRandom.getInstance("SHA1PRNG", "SUN");
        random.setSeed(publicKeyText.getBytes(StandardCharsets.UTF_8));
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String salted = text + Base64.getEncoder().encodeToString(salt);
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(salted.getBytes(StandardCharsets.UTF_8))
        );
    }

    private static String encrypt(RSAPublicKey key, String secret) throws Exception {
        byte[] data = secret.getBytes(StandardCharsets.UTF_8);
        int modulusBytes = (key.getModulus().bitLength() + 7) / 8;
        int maxPlaintextBytes = modulusBytes - 2 * 32 - 2; // OAEP with SHA-256
        if (Math.min(data.length, SDK_CHUNK_BYTES) > maxPlaintextBytes) {
            throw new IllegalArgumentException("用友公钥模长无法容纳 SDK 的 RSA-OAEP 明文块");
        }

        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, key, OAEP_SHA256);
        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        for (int offset = 0; offset < data.length; offset += SDK_CHUNK_BYTES) {
            int length = Math.min(SDK_CHUNK_BYTES, data.length - offset);
            chunks.writeBytes(cipher.doFinal(data, offset, length));
        }
        return Base64.getEncoder().encodeToString(chunks.toByteArray());
    }
}
