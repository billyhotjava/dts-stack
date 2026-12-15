package com.yuzhi.dts.platform.service.infra;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.InfraSecurityProperties;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.domain.service.InfraDataStorage;
import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;

@Component
public class InfraSecretService {

    private static final Logger LOG = LoggerFactory.getLogger(InfraSecretService.class);
    private static final String CIPHER_ALGORITHM = "AES/GCM/NoPadding";
    private static final int TAG_LENGTH = 128;
    private static final String PLAINTEXT_KEY_VERSION = "PLAINTEXT";

    private final InfraSecurityProperties properties;
    private final ObjectMapper objectMapper;
    private final SecureRandom secureRandom = new SecureRandom();

    private SecretKey secretKey;

    public InfraSecretService(InfraSecurityProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    public void init() {
        String encoded = properties.getEncryptionKey();
        if (!org.springframework.util.StringUtils.hasText(encoded)) {
            LOG.warn("dts.platform.infra.encryption-key is not configured; secret writes will be rejected");
            this.secretKey = null;
            return;
        }
        byte[] keyBytes = Base64.getDecoder().decode(encoded);
        this.secretKey = new SecretKeySpec(keyBytes, "AES");
    }

    public void applySecrets(InfraDataSource entity, Map<String, Object> secrets) {
        if (CollectionUtils.isEmpty(secrets)) {
            entity.setSecureProps(null);
            entity.setSecureIv(null);
            entity.setSecureKeyVersion(null);
            return;
        }
        requireEncryptionKey();
        try {
            byte[] plain = objectMapper.writeValueAsString(secrets).getBytes(StandardCharsets.UTF_8);
            byte[] iv = randomIv();
            byte[] cipher = encrypt(plain, iv);
            entity.setSecureProps(cipher);
            entity.setSecureIv(iv);
            entity.setSecureKeyVersion(properties.getKeyVersion());
        } catch (JsonProcessingException | GeneralSecurityException e) {
            throw new IllegalStateException("Failed to encrypt data source secrets", e);
        }
    }

    public Map<String, Object> readSecrets(InfraDataSource entity) {
        if (entity.getSecureProps() == null) {
            return Collections.emptyMap();
        }
        try {
            byte[] plain;
            if (PLAINTEXT_KEY_VERSION.equals(entity.getSecureKeyVersion())) {
                LOG.warn("Legacy plaintext credentials detected for data source {}; migrate them to encrypted storage", entity.getId());
                plain = entity.getSecureProps();
            } else if (secretKey == null) {
                plain = entity.getSecureProps();
            } else {
                plain = decrypt(entity.getSecureProps(), entity.getSecureIv());
            }
            return objectMapper.readValue(new String(plain, StandardCharsets.UTF_8), Map.class);
        } catch (Exception e) {
            LOG.warn("Failed to decrypt secrets for data source {}: {}", entity.getId(), e.getMessage());
            return Collections.emptyMap();
        }
    }

    public void applySecrets(InfraDataStorage entity, Map<String, Object> secrets) {
        if (CollectionUtils.isEmpty(secrets)) {
            entity.setSecureProps(null);
            entity.setSecureIv(null);
            entity.setSecureKeyVersion(null);
            return;
        }
        requireEncryptionKey();
        try {
            byte[] plain = objectMapper.writeValueAsString(secrets).getBytes(StandardCharsets.UTF_8);
            byte[] iv = randomIv();
            byte[] cipher = encrypt(plain, iv);
            entity.setSecureProps(cipher);
            entity.setSecureIv(iv);
            entity.setSecureKeyVersion(properties.getKeyVersion());
        } catch (JsonProcessingException | GeneralSecurityException e) {
            throw new IllegalStateException("Failed to encrypt storage secrets", e);
        }
    }

    /**
     * Encrypts an opaque UTF-8 secret payload (e.g., Docker mTLS PEM bundle or Hub API token)
     * into a compact versioned envelope {@code v1:<base64(iv)>:<base64(ciphertext)>}.
     */
    public String encryptText(String plaintext) {
        if (!org.springframework.util.StringUtils.hasText(plaintext)) {
            return null;
        }
        requireEncryptionKey();
        try {
            byte[] iv = randomIv();
            byte[] cipher = encrypt(plaintext.getBytes(StandardCharsets.UTF_8), iv);
            return "v1:" + Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(cipher);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to encrypt secret text", e);
        }
    }

    public String decryptText(String envelope) {
        if (!org.springframework.util.StringUtils.hasText(envelope)) {
            return null;
        }
        String trimmed = envelope.trim();
        if (!trimmed.startsWith("v1:")) {
            throw new IllegalStateException("Unsupported secret envelope format");
        }
        requireEncryptionKey();
        String[] parts = trimmed.split(":", 3);
        if (parts.length != 3) {
            throw new IllegalStateException("Malformed secret envelope");
        }
        try {
            byte[] iv = Base64.getDecoder().decode(parts[1]);
            byte[] cipher = Base64.getDecoder().decode(parts[2]);
            byte[] plain = decrypt(cipher, iv);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Failed to decrypt secret text", e);
        }
    }

    public boolean isEncryptionReady() {
        return secretKey != null;
    }

    private byte[] encrypt(byte[] plain, byte[] iv) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(CIPHER_ALGORITHM);
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH, iv));
        return cipher.doFinal(plain);
    }

    private byte[] decrypt(byte[] cipherText, byte[] iv) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(CIPHER_ALGORITHM);
        cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH, iv));
        return cipher.doFinal(cipherText);
    }

    private byte[] randomIv() {
        byte[] iv = new byte[12];
        secureRandom.nextBytes(iv);
        return iv;
    }

    private void requireEncryptionKey() {
        if (secretKey == null) {
            throw new IllegalStateException("Secret encryption key is not configured");
        }
    }
}
