package com.yuzhi.dts.ingestion.service.infra;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class InfraServiceSettingsRepository {

    private static final Logger LOG = LoggerFactory.getLogger(InfraServiceSettingsRepository.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final InfraSettingsCryptoService cryptoService;

    public InfraServiceSettingsRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, InfraSettingsCryptoService cryptoService) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.cryptoService = cryptoService;
    }

    @PostConstruct
    public void ensureTable() {
        jdbcTemplate.execute(
            "create table if not exists infra_service_settings (" +
            "service varchar(64) primary key," +
            "settings_json text," +
            "secure_props bytea," +
            "secure_iv bytea," +
            "secure_key_version varchar(32)," +
            "updated_at timestamptz default now()," +
            "updated_by varchar(64)" +
            ")"
        );
    }

    public Optional<Map<String, Object>> findByService(String service) {
        if (!StringUtils.hasText(service)) {
            return Optional.empty();
        }
        String sql = "select settings_json, secure_props, secure_iv, secure_key_version from infra_service_settings where service = ?";
        return jdbcTemplate.query(
            sql,
            (ResultSetExtractor<Optional<Map<String, Object>>>) rs -> readSettings(rs, service),
            service.trim()
        );
    }

    public Optional<String> findUpdatedBy(String service) {
        if (!StringUtils.hasText(service)) {
            return Optional.empty();
        }
        String sql = "select updated_by from infra_service_settings where service = ?";
        return jdbcTemplate.query(
            sql,
            rs -> rs.next() ? Optional.ofNullable(rs.getString("updated_by")) : Optional.empty(),
            service.trim()
        );
    }

    public void upsert(String service, Map<String, Object> settings, String updatedBy) {
        if (!StringUtils.hasText(service) || settings == null) {
            return;
        }
        String json = writeJson(settings);
        byte[] plain = json == null ? new byte[0] : json.getBytes(StandardCharsets.UTF_8);
        byte[] secureProps = null;
        byte[] secureIv = null;
        String keyVersion = null;
        String storeJson = json;
        if (cryptoService.isEncryptionReady()) {
            try {
                secureIv = cryptoService.randomIv();
                secureProps = cryptoService.encrypt(plain, secureIv);
                keyVersion = cryptoService.currentKeyVersion();
                storeJson = writeJson(maskSecrets(settings));
            } catch (Exception ex) {
                LOG.warn("Failed to encrypt settings for {}: {}", service, ex.getMessage());
            }
        } else {
            keyVersion = cryptoService.plaintextKeyVersion();
        }
        String sql =
            "insert into infra_service_settings (service, settings_json, secure_props, secure_iv, secure_key_version, updated_at, updated_by) " +
            "values (?, ?, ?, ?, ?, ?, ?) " +
            "on conflict (service) do update set settings_json = excluded.settings_json, secure_props = excluded.secure_props, " +
            "secure_iv = excluded.secure_iv, secure_key_version = excluded.secure_key_version, updated_at = excluded.updated_at, updated_by = excluded.updated_by";
        Timestamp updatedAt = Timestamp.from(Instant.now());
        jdbcTemplate.update(sql, service.trim(), storeJson, secureProps, secureIv, keyVersion, updatedAt, updatedBy);
    }

    private Optional<Map<String, Object>> readSettings(ResultSet rs, String service) throws SQLException {
        if (!rs.next()) {
            return Optional.empty();
        }
        byte[] secureProps = rs.getBytes("secure_props");
        byte[] secureIv = rs.getBytes("secure_iv");
        String keyVersion = rs.getString("secure_key_version");
        boolean hasProps = secureProps != null && secureProps.length > 0;
        boolean hasIv = secureIv != null && secureIv.length > 0;
        boolean encrypted = hasProps || hasIv ||
            (StringUtils.hasText(keyVersion) && !cryptoService.plaintextKeyVersion().equals(keyVersion));
        try {
            String json;
            if (encrypted) {
                if (!hasProps || !hasIv) {
                    throw new GeneralSecurityException("Encrypted integration settings payload is incomplete");
                }
                byte[] plain = cryptoService.decryptStrict(secureProps, secureIv);
                json = new String(plain, StandardCharsets.UTF_8);
            } else {
                json = rs.getString("settings_json");
                if (!StringUtils.hasText(json)) {
                    return Optional.empty();
                }
            }
            Map<String, Object> settings = objectMapper.readValue(json, MAP_TYPE);
            if (settings == null) {
                throw new SettingsReadException(new IllegalArgumentException("Integration settings must be a JSON object"));
            }
            return Optional.of(settings);
        } catch (GeneralSecurityException | JsonProcessingException ex) {
            LOG.error("Unable to read persisted integration settings service={} cause={}", service, ex.getClass().getSimpleName());
            throw new SettingsReadException(ex);
        }
    }

    public static final class SettingsReadException extends IllegalStateException {

        public SettingsReadException(Throwable cause) {
            super("INFRA_SETTINGS_UNREADABLE: 集成配置无法读取，请联系管理员检查配置密钥与已保存配置。", cause);
        }
    }

    private String writeJson(Map<String, Object> settings) {
        try {
            return objectMapper.writeValueAsString(settings);
        } catch (Exception ex) {
            return null;
        }
    }

    private Map<String, Object> maskSecrets(Map<String, Object> settings) {
        if (settings == null || settings.isEmpty()) {
            return settings;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        settings.forEach(
            (key, value) -> {
                if (key == null) {
                    return;
                }
                String lowered = key.toLowerCase();
                if (value instanceof Map<?, ?> nested) {
                    out.put(key, maskSecrets(new LinkedHashMap(nested)));
                } else if (lowered.contains("password") || lowered.contains("secret") || lowered.contains("token") || lowered.equals("key")) {
                    out.put(key, "******");
                } else {
                    out.put(key, value);
                }
            }
        );
        return out;
    }
}
