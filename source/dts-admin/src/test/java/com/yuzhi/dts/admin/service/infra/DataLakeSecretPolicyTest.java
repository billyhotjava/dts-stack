package com.yuzhi.dts.admin.service.infra;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DataLakeSecretPolicyTest {

    @Test
    void normalizeForStorage_liftsPlaintextPasswordAndStoresPlaceholder() {
        Map<String, Object> template = template("S3cret!pwd");

        DataLakeSecretPolicy.StorageNormalization normalized = DataLakeSecretPolicy.normalizeForStorage(template, Map.of());

        assertThat(normalized.extractedPassword()).isEqualTo("S3cret!pwd");
        assertThat(normalized.config()).containsEntry("password", DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);
        assertThat(normalized.config().toString()).doesNotContain("S3cret!pwd");
        assertThat(normalized.config()).containsEntry("username", "biadmin");
    }

    @Test
    void normalizeForStorage_keepsPlaceholderAndRestoresMaskedSecrets() {
        Map<String, Object> previous = new LinkedHashMap<>(template(DataLakeSecretPolicy.PASSWORD_PLACEHOLDER));
        previous.put("accessKey", "AK-REAL");
        Map<String, Object> incoming = new LinkedHashMap<>(template(DataLakeSecretPolicy.PASSWORD_PLACEHOLDER));
        incoming.put("accessKey", DataLakeSecretPolicy.MASK);

        DataLakeSecretPolicy.StorageNormalization normalized = DataLakeSecretPolicy.normalizeForStorage(incoming, previous);

        assertThat(normalized.extractedPassword()).isNull();
        assertThat(normalized.config()).containsEntry("password", DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);
        assertThat(normalized.config()).containsEntry("accessKey", "AK-REAL");
    }

    @Test
    void maskForDisplay_neverReturnsSecrets() {
        Map<String, Object> stored = new LinkedHashMap<>(template("legacy-plain"));
        stored.put("token", "tkn");

        Map<String, Object> masked = DataLakeSecretPolicy.maskForDisplay(stored);

        assertThat(masked).containsEntry("password", DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);
        assertThat(masked).containsEntry("token", DataLakeSecretPolicy.MASK);
        assertThat(masked.toString()).doesNotContain("legacy-plain").doesNotContain("tkn");
    }

    @Test
    void resolveForRuntime_substitutesPasswordReference() {
        Map<String, Object> stored = template(DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);

        Map<String, Object> runtime = DataLakeSecretPolicy.resolveForRuntime(stored, "real-pwd");

        assertThat(runtime).containsEntry("password", "real-pwd");
        assertThat(stored).containsEntry("password", DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);
        assertThat(runtime.get("connection")).isEqualTo(stored.get("connection"));
    }

    private static Map<String, Object> template(String password) {
        Map<String, Object> connection = new LinkedHashMap<>();
        connection.put("jdbcUrl", List.of("jdbc:postgresql://dts-pg:5432/biadmin"));
        connection.put("table", List.of("${table}"));
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("username", "biadmin");
        template.put("password", password);
        template.put("connection", List.of(connection));
        template.put("column", List.of("*"));
        template.put("writeMode", "insert");
        return template;
    }
}
