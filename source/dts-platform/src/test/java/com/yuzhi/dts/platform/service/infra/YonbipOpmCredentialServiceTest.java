package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.infra.dto.YonbipOpmCredentialRequest;
import com.yuzhi.dts.platform.service.infra.dto.YonbipOpmCredentialResult;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class YonbipOpmCredentialServiceTest {

    private static KeyPair rsaKeyPair;
    private static String singleLinePublicKey;
    private final YonbipOpmCredentialService service = new YonbipOpmCredentialService();

    @BeforeAll
    static void generateKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        rsaKeyPair = generator.generateKeyPair();
        singleLinePublicKey = Base64.getEncoder().encodeToString(rsaKeyPair.getPublic().getEncoded());
    }

    @Test
    void generatesValidEncryptedSecretAndDeterministicOpmSignatures() throws Exception {
        String secret = "sim-dts-opm-secret-2026";
        YonbipOpmCredentialResult result = service.generate(
            new YonbipOpmCredentialRequest("SIM_BC01", "SIM_DTS_APP", secret, singleLinePublicKey, null)
        );

        String expectedLoginSig = expectedOpmSign("SIM_DTS_APP" + secret + singleLinePublicKey, singleLinePublicKey);
        String expectedBizSig = expectedOpmSign("SIM_DTS_APP{}" + singleLinePublicKey, singleLinePublicKey);

        assertThat(result.loginUrl()).isEqualTo(
            "/nccloud/opm/accesstoken?grant_type=client_credentials&client_id=SIM_DTS_APP&biz_center=SIM_BC01" +
            "&client_secret={{secrets.password}}&signature=" +
            expectedLoginSig
        );
        assertThat(result.tokenPath()).isEqualTo("data.access_token");
        assertThat(result.expiresInPath()).isEqualTo("data.expires_in");
        assertThat(result.loginMethod()).isEqualTo("POST");
        assertThat(result.loginContentType()).isEqualTo("application/x-www-form-urlencoded");
        assertThat(result.tokenPlacement()).isEqualTo("header");
        assertThat(result.tokenHeaderName()).isEqualTo("access_token");
        assertThat(result.requestBodyUsed()).isEqualTo("{}");
        assertThat(result.defaultHeaders()).containsEntry("client_id", "SIM_DTS_APP");
        assertThat(result.defaultHeaders()).containsEntry("signature", expectedBizSig);
        assertThat(result.defaultHeaders()).containsEntry("repeat_check", "Y");
        assertThat(result.defaultHeaders()).containsEntry("ucg_flag", "y");
        assertThat(result.defaultHeaders()).containsEntry("Content-Type", "application/json;charset=utf-8");

        // Round-trip decrypt URL-encoded RSA-OAEP-SHA256 ciphertext with the matching private key
        String base64Cipher = URLDecoder.decode(result.encryptedClientSecret(), StandardCharsets.UTF_8);
        byte[] cipherBytes = Base64.getDecoder().decode(base64Cipher);
        Cipher decryptCipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        decryptCipher.init(
            Cipher.DECRYPT_MODE,
            rsaKeyPair.getPrivate(),
            new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)
        );
        String decrypted = new String(decryptCipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        assertThat(decrypted).isEqualTo(secret);
    }

    @Test
    void stripsUtf8BomAndSupportsCustomRequestBody() throws Exception {
        String customBody = "{\"orgCode\":\"ORG01\"}";
        YonbipOpmCredentialResult result = service.generate(
            new YonbipOpmCredentialRequest("BC_01", "APP-01", "sec", "\uFEFF" + singleLinePublicKey, customBody)
        );

        String expectedBizSig = expectedOpmSign("APP-01" + customBody + singleLinePublicKey, singleLinePublicKey);
        assertThat(result.defaultHeaders()).containsEntry("signature", expectedBizSig);
        assertThat(result.requestBodyUsed()).isEqualTo(customBody);
    }

    @Test
    void signsExactUtf8BusinessBodyWithoutLoginCredentials() throws Exception {
        String body = "{ \"组织\" : \"A\" }\n";
        String signature = service.signBusinessBody("APP01", singleLinePublicKey, body);
        assertThat(signature).isEqualTo(expectedOpmSign("APP01" + body + singleLinePublicKey, singleLinePublicKey));
        assertThat(service.signBusinessBody("APP01", singleLinePublicKey, body.trim())).isNotEqualTo(signature);
        assertThatThrownBy(() -> service.signBusinessBody("APP01", singleLinePublicKey, " "))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsPemHeadersAndWhitespaceInPublicKey() {
        String pem = "-----BEGIN PUBLIC KEY-----\n" + singleLinePublicKey + "\n-----END PUBLIC KEY-----";
        assertThatThrownBy(() ->
            service.generate(new YonbipOpmCredentialRequest("BC01", "APP01", "sec", pem, "{}"))
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("PEM");

        String multiline = singleLinePublicKey.substring(0, 40) + "\n" + singleLinePublicKey.substring(40);
        assertThatThrownBy(() ->
            service.generate(new YonbipOpmCredentialRequest("BC01", "APP01", "sec", multiline, "{}"))
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("换行或空白字符");
    }

    @Test
    void rejectsInvalidIdentifiersAndMasksToString() {
        assertThatThrownBy(() ->
            service.generate(new YonbipOpmCredentialRequest("BC 01", "APP01", "sec", singleLinePublicKey, "{}"))
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("biz_center");

        YonbipOpmCredentialRequest req = new YonbipOpmCredentialRequest(
            "BC01",
            "APP01",
            "super-secret-value",
            singleLinePublicKey,
            "{}"
        );
        assertThat(req.toString()).doesNotContain("super-secret-value").doesNotContain(singleLinePublicKey);

        YonbipOpmCredentialResult result = service.generate(req);
        assertThat(result.toString())
            .doesNotContain(result.encryptedClientSecret())
            .doesNotContain(result.defaultHeaders().get("signature"));
    }

    private static String expectedOpmSign(String text, String publicKeyText) throws Exception {
        SecureRandom random = SecureRandom.getInstance("SHA1PRNG", "SUN");
        random.setSeed(publicKeyText.getBytes(StandardCharsets.UTF_8));
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String salted = text + Base64.getEncoder().encodeToString(salt);
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(salted.getBytes(StandardCharsets.UTF_8))
        );
    }
}
