package com.yuzhi.dts.platform.service.infra;

import com.yuzhi.dts.platform.service.infra.dto.YonbipOpmCredentialRequest;
import com.yuzhi.dts.platform.service.infra.dto.YonbipOpmCredentialResult;
import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import org.springframework.stereotype.Service;

/**
 * Pure JDK 21 implementation of YonBIP/NCC OPM 2021.05+ (client_credentials + L0) credential
 * calculation. Never executes external JARs, never writes secrets to disk, and never logs secret
 * inputs. Keep crypto parity with tools/yonbip-opm/OpmCredential.java.
 */
@Service
public class YonbipOpmCredentialService {

    private static final int SDK_CHUNK_BYTES = 117;
    private static final int MAX_IDENTIFIER_LENGTH = 128;
    private static final int MAX_SECRET_LENGTH = 4096;
    private static final int MAX_PUBLIC_KEY_LENGTH = 8192;
    private static final int MAX_BODY_LENGTH = 65536;
    private static final String DEFAULT_REQUEST_BODY = "{}";
    private static final OAEPParameterSpec OAEP_SHA256 = new OAEPParameterSpec(
        "SHA-256",
        "MGF1",
        MGF1ParameterSpec.SHA256,
        PSource.PSpecified.DEFAULT
    );

    public YonbipOpmCredentialResult generate(YonbipOpmCredentialRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求参数不能为空");
        }
        String bizCenter = validateIdentifier(request.bizCenter(), "账套编码（biz_center）");
        String clientId = validateIdentifier(request.clientId(), "应用编码（client_id）");
        String clientSecret = validateClientSecret(request.clientSecret());
        String publicKeyText = normalizeSingleLinePublicKey(request.publicKey());
        RSAPublicKey publicKey = parseRsaPublicKey(publicKeyText);
        String requestBody = normalizeRequestBody(request.requestBody());

        try {
            String loginSignature = sign(clientId + clientSecret + publicKeyText, publicKeyText);
            String businessSignature = sign(clientId + requestBody + publicKeyText, publicKeyText);
            String encryptedSecret = URLEncoder.encode(encrypt(publicKey, clientSecret), StandardCharsets.UTF_8);

            String loginUrl =
                "/nccloud/opm/accesstoken?grant_type=client_credentials" +
                "&client_id=" +
                clientId +
                "&biz_center=" +
                bizCenter +
                "&client_secret={{secrets.password}}" +
                "&signature=" +
                loginSignature;

            Map<String, String> defaultHeaders = new LinkedHashMap<>();
            defaultHeaders.put("client_id", clientId);
            defaultHeaders.put("signature", businessSignature);
            defaultHeaders.put("repeat_check", "Y");
            defaultHeaders.put("ucg_flag", "y");
            defaultHeaders.put("Content-Type", "application/json;charset=utf-8");

            return new YonbipOpmCredentialResult(
                loginUrl,
                encryptedSecret,
                "data.access_token",
                "data.expires_in",
                "POST",
                "application/x-www-form-urlencoded",
                "header",
                "access_token",
                Collections.unmodifiableMap(defaultHeaders),
                requestBody
            );
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("用友 OPM 凭据密码学计算失败", ex);
        }
    }

    public String signManagedBusinessBody(Map<String, Object> props, String publicKey, String requestBody) {
        Map<?, ?> headers = connectionHeaders(props);
        if (headers.isEmpty() && props.get("api") instanceof Map<?, ?> api) {
            headers = connectionHeaders(api);
        }
        if (headers.isEmpty() && props.get("readerConfig") instanceof Map<?, ?> reader) {
            headers = connectionHeaders(reader);
        }
        String clientId = null;
        for (var entry : headers.entrySet()) {
            if (entry.getKey() instanceof String name && name.equalsIgnoreCase("client_id")) {
                if (!(entry.getValue() instanceof String value) || value.isBlank() || (clientId != null && !clientId.equals(value))) {
                    throw new IllegalArgumentException("API 数据源默认请求头中的 client_id 无效或存在冲突");
                }
                clientId = value;
            }
        }
        if (clientId == null) {
            throw new IllegalArgumentException("API 数据源默认请求头缺少应用编码 client_id");
        }
        return signBusinessBody(clientId, publicKey, requestBody);
    }

    private static Map<?, ?> connectionHeaders(Map<?, ?> props) {
        if (props.get("defaultHeaders") instanceof Map<?, ?> headers) return headers;
        return props.get("headers") instanceof Map<?, ?> headers ? headers : Map.of();
    }

    public String signBusinessBody(String rawClientId, String rawPublicKey, String requestBody) {
        String clientId = validateIdentifier(rawClientId, "应用编码（client_id）");
        String publicKey = normalizeSingleLinePublicKey(rawPublicKey);
        parseRsaPublicKey(publicKey);
        if (requestBody == null || requestBody.isBlank() || requestBody.length() > MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("请输入不超过 65536 个字符的业务请求体原文");
        }
        try {
            return sign(clientId + requestBody + publicKey, publicKey);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("用友业务请求体签名失败", ex);
        }
    }

    private static String validateIdentifier(String raw, String label) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || value.length() > MAX_IDENTIFIER_LENGTH || !value.matches("[a-zA-Z0-9._~-]+")) {
            throw new IllegalArgumentException(label + " 必须是可直接用于 URL 的非空编码（仅允许字母、数字及 . _ ~ -）");
        }
        return value;
    }

    private static String validateClientSecret(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("应用密钥（client_secret）不能为空");
        }
        if (raw.length() > MAX_SECRET_LENGTH) {
            throw new IllegalArgumentException("应用密钥（client_secret）长度超出限制");
        }
        if (raw.indexOf('\r') >= 0 || raw.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("应用密钥（client_secret）不能包含换行符");
        }
        return raw;
    }

    private static String normalizeSingleLinePublicKey(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("RSA 公钥不能为空");
        }
        String text = raw;
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        text = text.strip();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("RSA 公钥不能为空");
        }
        if (text.length() > MAX_PUBLIC_KEY_LENGTH) {
            throw new IllegalArgumentException("RSA 公钥长度超出限制");
        }
        if (text.contains("-----BEGIN") || text.contains("-----END")) {
            throw new IllegalArgumentException(
                "公钥包含 PEM 头尾标记，请去除头尾并整理为单行 Base64 文本（与用友 OPM 服务端存储格式保持一致）"
            );
        }
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                throw new IllegalArgumentException(
                    "公钥包含换行或空白字符，请整理为单行 Base64 文本后再计算签名（签名种子依赖公钥原文）"
                );
            }
        }
        return text;
    }

    private static RSAPublicKey parseRsaPublicKey(String publicKeyText) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(publicKeyText);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("公钥不是合法的单行 Base64 X.509 文本");
        }
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decoded));
        } catch (Exception ex) {
            throw new IllegalArgumentException("公钥内容无法解析为 RSA X.509 公钥，请核对用友提供的公钥文本");
        }
    }

    private static String normalizeRequestBody(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_REQUEST_BODY;
        }
        if (raw.length() > MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("业务请求体原文长度超出限制");
        }
        return raw;
    }

    private static String sign(String text, String publicKeyText) throws GeneralSecurityException {
        SecureRandom random = SecureRandom.getInstance("SHA1PRNG", "SUN");
        random.setSeed(publicKeyText.getBytes(StandardCharsets.UTF_8));
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String salted = text + Base64.getEncoder().encodeToString(salt);
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(salted.getBytes(StandardCharsets.UTF_8))
        );
    }

    private static String encrypt(RSAPublicKey key, String secret) throws GeneralSecurityException {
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
