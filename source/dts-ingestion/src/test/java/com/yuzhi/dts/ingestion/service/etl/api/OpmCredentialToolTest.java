package com.yuzhi.dts.ingestion.service.etl.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import org.junit.jupiter.api.Test;

/** S2-TC01 ~ S2-TC03 automated verification for standalone tools/yonbip-opm/OpmCredential.java. */
class OpmCredentialToolTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void signaturesAreDeterministicAcrossThreeJvmsAndSecretIsChunkEncryptedFromStdinWithoutEchoing() throws Exception {
        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
        keyGen.initialize(2048);
        KeyPair pair = keyGen.generateKeyPair();
        String pubKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String bizCenter = "SYN_BC";
        String clientId = "SYN_APP";
        // >117 UTF-8 bytes to verify multi-chunk OAEP-SHA256 (MGF1-SHA256) encryption
        String longUtf8Secret = "合成多块应用密钥-chunk-verification-" + "A1b2C3d4E5f6".repeat(12);
        assertThat(longUtf8Secret.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(117);

        Path tool = locateTool();
        Path pubFile = Files.createTempFile("opm-tool-test-pub-", ".txt");
        try {
            Files.writeString(pubFile, pubKey, StandardCharsets.UTF_8);

            // S2-TC01: run across 3 independent JVM processes (including explicit urandom egd)
            List<ParsedOutput> runs = new ArrayList<>();
            runs.add(runTool(tool, List.of(), bizCenter, clientId, pubFile, longUtf8Secret));
            runs.add(runTool(tool, List.of("-Djava.security.egd=file:/dev/urandom"), bizCenter, clientId, pubFile, longUtf8Secret));
            runs.add(runTool(tool, List.of(), bizCenter, clientId, pubFile, longUtf8Secret));

            String expectedTokenSig = independentSign(clientId + longUtf8Secret + pubKey, pubKey);
            String expectedBizSig = independentSign(clientId + "{}" + pubKey, pubKey);

            for (ParsedOutput run : runs) {
                // S2-TC03: plaintext secret never appears in output
                assertThat(run.rawOutput()).doesNotContain(longUtf8Secret);
                assertThat(run.loginUrl()).contains("client_secret={{secrets.password}}");
                assertThat(run.loginUrl()).contains("signature=" + expectedTokenSig);
                assertThat(run.defaultHeaders())
                    .containsEntry("client_id", clientId)
                    .containsEntry("signature", expectedBizSig)
                    .containsEntry("repeat_check", "Y")
                    .containsEntry("ucg_flag", "y")
                    .doesNotContainKey("Idempotency-Key");

                // S2-TC02: single URL decode + OAEP-SHA256 (MGF1-SHA256) 256-byte chunked decrypt restores exact UTF-8 secret
                String base64Cipher = URLDecoder.decode(run.encryptedSecret(), StandardCharsets.UTF_8);
                assertThat(rsaDecrypt(pair.getPrivate(), base64Cipher)).isEqualTo(longUtf8Secret);
            }
            // OAEP randomness produces distinct ciphertexts across runs while both decrypt identically
            assertThat(runs.get(0).encryptedSecret()).isNotEqualTo(runs.get(1).encryptedSecret());
        } finally {
            Files.deleteIfExists(pubFile);
        }
    }

    private record ParsedOutput(String loginUrl, String encryptedSecret, Map<String, Object> defaultHeaders, String rawOutput) {}

    private ParsedOutput runTool(
        Path tool, List<String> jvmArgs, String bizCenter, String clientId, Path pubFile, String secret
    ) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("java");
        cmd.addAll(jvmArgs);
        cmd.add(tool.toString());
        cmd.add("--biz-center");
        cmd.add(bizCenter);
        cmd.add("--client-id");
        cmd.add(clientId);
        cmd.add("--public-key-file");
        cmd.add(pubFile.toString());

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process process = pb.start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write((secret + "\n").getBytes(StandardCharsets.UTF_8));
            stdin.flush();
        }
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as("OpmCredential exit output: %s", stdout).isZero();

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
        Map<String, Object> headers = MAPPER.readValue(headersJson.toString(), new TypeReference<LinkedHashMap<String, Object>>() {});
        return new ParsedOutput(loginUrl, encryptedSecret, headers, stdout);
    }

    private static Path locateTool() {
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

    private static String independentSign(String text, String pubKey) throws Exception {
        SecureRandom random = SecureRandom.getInstance("SHA1PRNG", "SUN");
        random.setSeed(pubKey.getBytes(StandardCharsets.UTF_8));
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String salted = text + Base64.getEncoder().encodeToString(salt);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(salted.getBytes(StandardCharsets.UTF_8)));
    }

    private static String rsaDecrypt(PrivateKey privateKey, String base64) throws Exception {
        byte[] data = Base64.getDecoder().decode(base64);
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
}
