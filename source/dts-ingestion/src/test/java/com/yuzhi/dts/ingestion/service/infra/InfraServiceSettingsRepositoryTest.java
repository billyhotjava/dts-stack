package com.yuzhi.dts.ingestion.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.InfraSecurityProperties;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

class InfraServiceSettingsRepositoryTest {

    @Test
    void encryptedSettingsWithWrongKeyMustNotUseMaskedFallback() throws Exception {
        InfraSettingsCryptoService writer = crypto((byte) 1);
        byte[] iv = writer.randomIv();
        byte[] encrypted = writer.encryptStrict("{\"password\":\"fixture-password\"}".getBytes(StandardCharsets.UTF_8), iv);
        InfraServiceSettingsRepository repository = row(encrypted, iv, "v1", "{\"password\":\"******\"}", crypto((byte) 2));

        assertThatThrownBy(() -> repository.findByService("airflow"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageStartingWith("INFRA_SETTINGS_UNREADABLE:")
            .hasCauseInstanceOf(java.security.GeneralSecurityException.class)
            .message().doesNotContain("fixture-password", "******");
    }

    @Test
    void encryptedSettingsRequireTheReadKey() throws Exception {
        InfraSettingsCryptoService writer = crypto((byte) 1);
        byte[] iv = writer.randomIv();
        byte[] encrypted = writer.encryptStrict("{\"enabled\":true}".getBytes(StandardCharsets.UTF_8), iv);
        InfraServiceSettingsRepository repository = row(encrypted, iv, "v1", "{\"password\":\"******\"}", crypto(null));

        assertThatThrownBy(() -> repository.findByService("airflow"))
            .isInstanceOf(IllegalStateException.class).hasMessageStartingWith("INFRA_SETTINGS_UNREADABLE:");
    }

    @Test
    void incompleteEncryptedSettingsMustNotUseTheFallback() throws Exception {
        InfraServiceSettingsRepository repository = row(new byte[] {1, 2}, null, "v1", "{\"password\":\"******\"}", crypto((byte) 1));

        assertThatThrownBy(() -> repository.findByService("airflow"))
            .isInstanceOf(IllegalStateException.class).hasMessageStartingWith("INFRA_SETTINGS_UNREADABLE:");
    }

    @Test
    void invalidDecryptedJsonMustRemainAnExplicitFailure() throws Exception {
        InfraSettingsCryptoService crypto = crypto((byte) 1);
        byte[] iv = crypto.randomIv();
        byte[] encrypted = crypto.encryptStrict("{\"password\":\"fixture-password\"".getBytes(StandardCharsets.UTF_8), iv);
        InfraServiceSettingsRepository repository = row(encrypted, iv, "v1", "{\"password\":\"******\"}", crypto);

        assertThatThrownBy(() -> repository.findByService("airflow"))
            .isInstanceOf(IllegalStateException.class).hasMessageStartingWith("INFRA_SETTINGS_UNREADABLE:")
            .hasCauseInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class)
            .message().doesNotContain("fixture-password");
    }

    @Test
    void validEncryptedSettingsKeepTheirActualValues() throws Exception {
        InfraSettingsCryptoService crypto = crypto((byte) 1);
        byte[] iv = crypto.randomIv();
        byte[] encrypted = crypto.encryptStrict("{\"password\":\"fixture-password\",\"enabled\":true}".getBytes(StandardCharsets.UTF_8), iv);

        assertThat(row(encrypted, iv, "v1", "{\"password\":\"******\"}", crypto).findByService("airflow"))
            .contains(Map.of("password", "fixture-password", "enabled", true));
    }

    @Test
    void supportedPlaintextAndLegacyRowsRemainReadableWithoutAKey() throws Exception {
        for (String version : new String[] {"PLAINTEXT", null}) {
            assertThat(row(null, null, version, "{\"enabled\":false}", crypto(null)).findByService("airflow"))
                .contains(Map.of("enabled", false));
        }
    }

    @Test
    void anAbsentRowRemainsNormallyUnconfigured() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(false);
        answerRows(jdbc, rows);

        assertThat(new InfraServiceSettingsRepository(jdbc, new ObjectMapper(), crypto(null)).findByService("airflow")).isEmpty();
    }

    @Test
    void findUpdatedByReturnsPersistedActorOrEmptyWhenMissing() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true, false);
        when(rows.getString("updated_by")).thenReturn("system");
        answerRows(jdbc, rows);

        InfraServiceSettingsRepository repository = new InfraServiceSettingsRepository(jdbc, new ObjectMapper(), crypto(null));
        assertThat(repository.findUpdatedBy("airflow")).contains("system");
        assertThat(repository.findUpdatedBy("airflow")).isEmpty();
    }

    static InfraSettingsCryptoService crypto(Byte marker) {
        InfraSecurityProperties properties = new InfraSecurityProperties();
        if (marker != null) {
            byte[] key = new byte[16];
            java.util.Arrays.fill(key, marker);
            properties.setEncryptionKey(Base64.getEncoder().encodeToString(key));
        }
        InfraSettingsCryptoService crypto = new InfraSettingsCryptoService(properties);
        crypto.init();
        return crypto;
    }

    static InfraServiceSettingsRepository row(byte[] props, byte[] iv, String version, String json, InfraSettingsCryptoService crypto)
        throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true);
        when(rows.getBytes("secure_props")).thenReturn(props);
        when(rows.getBytes("secure_iv")).thenReturn(iv);
        when(rows.getString("secure_key_version")).thenReturn(version);
        when(rows.getString("settings_json")).thenReturn(json);
        answerRows(jdbc, rows);
        return new InfraServiceSettingsRepository(jdbc, new ObjectMapper(), crypto);
    }

    private static void answerRows(JdbcTemplate jdbc, ResultSet rows) {
        doAnswer(invocation -> ((ResultSetExtractor<?>) invocation.getArgument(1)).extractData(rows))
            .when(jdbc).query(anyString(), any(ResultSetExtractor.class), eq("airflow"));
    }
}
