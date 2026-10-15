package com.yuzhi.dts.admin.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.InfraSecurityProperties;
import com.yuzhi.dts.admin.domain.InfraDataSource;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AdminInfraSecretServiceTest {

    static final String TEST_KEY = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    static InfraSecretService service(String key, boolean allowPlaintext) {
        InfraSecurityProperties properties = new InfraSecurityProperties();
        properties.setEncryptionKey(key);
        properties.setAllowPlaintextSecrets(allowPlaintext);
        InfraSecretService service = new InfraSecretService(properties, new ObjectMapper());
        service.init();
        return service;
    }

    @Test
    void missingKey_rejectsSecretWritesInsteadOfSilentPlaintext() {
        InfraSecretService service = service("", false);
        InfraDataSource entity = new InfraDataSource();

        assertThat(service.isEncryptionEnabled()).isFalse();
        assertThatThrownBy(() -> service.applySecrets(entity, Map.of("password", "p")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("DTS_ADMIN_INFRA_ENCRYPTION_KEY");
        assertThat(entity.getSecureProps()).isNull();
    }

    @Test
    void missingKey_plaintextOnlyWhenExplicitlyAllowed() {
        InfraSecretService service = service(null, true);
        InfraDataSource entity = new InfraDataSource();

        service.applySecrets(entity, Map.of("password", "p"));

        assertThat(service.isStoredInPlaintext(entity)).isTrue();
        assertThat(service.readSecrets(entity)).containsEntry("password", "p");
    }

    @Test
    void configuredKey_encryptsAndReadsBack() {
        InfraSecretService service = service(TEST_KEY, false);
        InfraDataSource entity = new InfraDataSource();

        service.applySecrets(entity, Map.of("password", "S3cret!"));

        assertThat(entity.getSecureKeyVersion()).isEqualTo("v1");
        assertThat(new String(entity.getSecureProps(), StandardCharsets.UTF_8)).doesNotContain("S3cret!");
        assertThat(service.isStoredInPlaintext(entity)).isFalse();
        assertThat(service.readSecrets(entity)).containsEntry("password", "S3cret!");
    }

    @Test
    void configuredKey_stillReadsLegacyPlaintextRows() {
        InfraSecretService legacy = service(null, true);
        InfraDataSource entity = new InfraDataSource();
        legacy.applySecrets(entity, Map.of("password", "old"));

        InfraSecretService current = service(TEST_KEY, false);

        assertThat(current.isStoredInPlaintext(entity)).isTrue();
        assertThat(current.readSecrets(entity)).containsEntry("password", "old");
    }
}
