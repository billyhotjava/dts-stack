package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class ScreenComplianceServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void applyMasking_keepsDataWhenMaskingDisabled() {
        ScreenComplianceService service = new ScreenComplianceService(objectMapper);

        DatasetQueryService.DatasetResult input = sampleResult();
        DatasetQueryService.DatasetResult masked = service.applyMasking(input);

        assertThat(masked.rows()).isEqualTo(input.rows());
    }

    @Test
    void applyMasking_masksDefaultSensitiveColumns() {
        ScreenComplianceService service = new ScreenComplianceService(objectMapper);

        ObjectNode update = objectMapper.createObjectNode();
        update.put("maskingEnabled", true);
        service.updatePolicy(update, "tester");

        DatasetQueryService.DatasetResult masked = service.applyMasking(sampleResult());

        assertThat(masked.rows()).hasSize(1);
        List<Object> row = masked.rows().get(0);
        assertThat(row.get(0)).isEqualTo("张*");
        assertThat(row.get(1)).isEqualTo("138****5678");
        assertThat(row.get(2)).isEqualTo("u***@corp.local");
        assertThat(row.get(3)).isEqualTo("normal");
    }

    @Test
    void applyMasking_respectsCustomMaskRules() {
        ScreenComplianceService service = new ScreenComplianceService(objectMapper);

        ObjectNode update = objectMapper.createObjectNode();
        update.put("maskingEnabled", true);
        ArrayNode maskRules = objectMapper.createArrayNode();
        maskRules.add("salary");
        update.set("maskRules", maskRules);
        service.updatePolicy(update, "tester");

        List<Map<String, Object>> cols = List.of(
                Map.of("name", "employee_name"),
                Map.of("name", "salary_amount"));
        List<List<Object>> rows = List.of(List.of("Alice", "998877"));
        DatasetQueryService.DatasetResult input =
                new DatasetQueryService.DatasetResult(rows, cols, List.of(), "UTC");

        DatasetQueryService.DatasetResult masked = service.applyMasking(input);

        assertThat(masked.rows().get(0).get(0)).isEqualTo("Alice");
        assertThat(masked.rows().get(0).get(1)).isEqualTo("******");
    }

    @Test
    void applyMasking_enforcesPlatformMaskingStrategiesEvenWhenHeuristicDisabled() {
        ScreenComplianceService service = new ScreenComplianceService(objectMapper);
        // Default policy has maskingEnabled = false
        assertThat(service.currentPolicy().path("maskingEnabled").asBoolean()).isFalse();

        List<Map<String, Object>> cols = List.of(
                Map.of("name", "PHONE"),
                Map.of("name", "Email"),
                Map.of("name", "id_card"),
                Map.of("name", "secret_note"),
                Map.of("name", "hash_col"),
                Map.of("name", "partial_col"),
                Map.of("name", "redact_col"),
                Map.of("name", "default_only_col"),
                Map.of("name", "plain_col"));
        List<List<Object>> rows = List.of(List.of(
                "13812345678",
                "alice@corp.local",
                "110101199001011234",
                "classified",
                "raw-secret",
                "abcdefgh",
                "top-secret",
                "fallback-val",
                "visible"));
        DatasetQueryService.DatasetResult input =
                new DatasetQueryService.DatasetResult(rows, cols, List.of(), "UTC");

        PlatformPermissionClient.SourcePolicy policy = new PlatformPermissionClient.SourcePolicy(
                true,
                true,
                List.of(),
                List.of("default_only_col"),
                Map.of(
                        "phone", "MASK_PHONE",
                        "email", "MASK_EMAIL",
                        "ID_CARD", "MASK_ID_CARD",
                        "secret_note", "NULL",
                        "hash_col", "HASH",
                        "partial_col", "PARTIAL",
                        "redact_col", "REDACT"),
                false,
                "platform-masking",
                "READY");

        DatasetQueryService.DatasetResult masked = service.applyMasking(input, policy);

        List<Object> row = masked.rows().get(0);
        assertThat(row.get(0)).isEqualTo("138****5678");
        assertThat(row.get(1)).isEqualTo("a***@corp.local");
        assertThat(row.get(2)).isEqualTo("110********234");
        assertThat(row.get(3)).isNull();
        assertThat(String.valueOf(row.get(4))).matches("^[0-9a-f]{64}$");
        assertThat(row.get(5)).isEqualTo("ab****gh");
        assertThat(row.get(6)).isEqualTo("***");
        assertThat(row.get(7)).isEqualTo("***");
        assertThat(row.get(8)).isEqualTo("visible");
    }

    @Test
    void applyMasking_skipsAllMaskingWhenPlatformPolicyBypassed() {
        ScreenComplianceService service = new ScreenComplianceService(objectMapper);

        DatasetQueryService.DatasetResult input = sampleResult();
        PlatformPermissionClient.SourcePolicy bypassedPolicy = new PlatformPermissionClient.SourcePolicy(
                true,
                true,
                List.of("dept = 'INFO'"),
                List.of("mobile_phone"),
                Map.of("mobile_phone", "MASK_PHONE", "email_address", "NULL"),
                true,
                "platform-permission",
                "READY");

        DatasetQueryService.DatasetResult result = service.applyMasking(input, bypassedPolicy);

        assertThat(result.rows()).isEqualTo(input.rows());
    }

    @Test
    void applyMasking_normalizesAllPlatformStrategyAliasesAndFailsClosedOnUnknown() {
        ScreenComplianceService service = new ScreenComplianceService(objectMapper);

        List<Map<String, Object>> cols = List.of(
                Map.of("name", "c_phone"),
                Map.of("name", "c_id"),
                Map.of("name", "c_email"),
                Map.of("name", "c_nullify"),
                Map.of("name", "c_tokenize"),
                Map.of("name", "c_mask"),
                Map.of("name", "c_fixed"),
                Map.of("name", "c_none"),
                Map.of("name", "c_unknown"));
        List<List<Object>> rows = List.of(List.of(
                "13812345678",
                "110101199001011234",
                "alice@corp.local",
                "should-vanish",
                "tok-val",
                "abcdefgh",
                "fixed-val",
                "keep-me",
                "unrecognized-rule"));
        DatasetQueryService.DatasetResult input =
                new DatasetQueryService.DatasetResult(rows, cols, List.of(), "UTC");

        PlatformPermissionClient.SourcePolicy policy = new PlatformPermissionClient.SourcePolicy(
                true,
                true,
                List.of(),
                List.of(),
                Map.of(
                        "c_phone", "PHONE_MASK",
                        "c_id", "ID_CARD_MASK",
                        "c_email", "EMAIL_MASK",
                        "c_nullify", "NULLIFY",
                        "c_tokenize", "TOKENIZE",
                        "c_mask", "MASK",
                        "c_fixed", "FIXED",
                        "c_none", "NONE",
                        "c_unknown", "SOME_FUTURE_ALGO"),
                false,
                "platform-masking",
                "READY");

        DatasetQueryService.DatasetResult masked = service.applyMasking(input, policy);

        List<Object> row = masked.rows().get(0);
        assertThat(row.get(0)).isEqualTo("138****5678");
        assertThat(row.get(1)).isEqualTo("110********234");
        assertThat(row.get(2)).isEqualTo("a***@corp.local");
        assertThat(row.get(3)).isNull();
        assertThat(String.valueOf(row.get(4))).startsWith("TK-").hasSize(19);
        assertThat(row.get(5)).isEqualTo("ab****gh");
        assertThat(row.get(6)).isEqualTo("***");
        assertThat(row.get(7)).isEqualTo("keep-me");
        assertThat(row.get(8)).isEqualTo("***");
    }

    @Test
    void applyMasking_matchesAliasedColumnsBySourceNameAndScrubsNumericFingerprintMetadata() {
        ScreenComplianceService service = new ScreenComplianceService(objectMapper);

        List<Map<String, Object>> cols = List.of(
                Map.of("name", "p", "display_name", "p", "source_name", "phone"),
                Map.of("name", "s", "display_name", "s", "base_name", "salary"),
                Map.of("name", "amount", "display_name", "amount", "source_name", "amount"));
        Map<String, Object> salaryMeta = new LinkedHashMap<>();
        salaryMeta.put("name", "s");
        salaryMeta.put("source_name", "salary");
        salaryMeta.put("fingerprint", Map.of(
                "global", Map.of("distinct-count", 2, "nil%", 0.0),
                "type", Map.of("type/Number", Map.of("min", 10000.0, "max", 50000.0, "avg", 30000.0, "q1", 10000.0, "q3", 50000.0))));
        salaryMeta.put("min", 10000.0);
        salaryMeta.put("max", 50000.0);
        salaryMeta.put("avg", 30000.0);
        salaryMeta.put("q1", 10000.0);
        salaryMeta.put("q3", 50000.0);
        salaryMeta.put("sd", 20000.0);

        Map<String, Object> phoneMeta = new LinkedHashMap<>();
        phoneMeta.put("name", "p");
        phoneMeta.put("fingerprint", Map.of("global", Map.of("distinct-count", 2, "nil%", 0.0)));

        Map<String, Object> amountMeta = new LinkedHashMap<>();
        amountMeta.put("name", "amount");
        amountMeta.put("fingerprint", Map.of("type", Map.of("type/Number", Map.of("min", 1.0, "max", 9.0))));

        DatasetQueryService.DatasetResult input = new DatasetQueryService.DatasetResult(
                List.of(List.of("13812345678", 50000, 9)),
                cols,
                List.of(phoneMeta, salaryMeta, amountMeta),
                "UTC");

        PlatformPermissionClient.SourcePolicy policy = new PlatformPermissionClient.SourcePolicy(
                true,
                true,
                List.of(),
                List.of("phone", "salary"),
                Map.of("phone", "PHONE_MASK", "salary", "NULLIFY", "p", "NONE"),
                false,
                "platform-masking",
                "READY");

        DatasetQueryService.DatasetResult masked = service.applyMasking(input, policy);

        assertThat(masked.rows().get(0)).containsExactly("138****5678", null, 9);
        assertThat(masked.resultsMetadataColumns().get(0)).doesNotContainKey("fingerprint");
        assertThat(masked.resultsMetadataColumns().get(1))
                .doesNotContainKeys("fingerprint", "min", "max", "avg", "q1", "q3", "sd");
        assertThat(masked.resultsMetadataColumns().get(2)).containsKey("fingerprint");
    }

    @Test
    void datasetQueryServiceRecordsSourceNameSoAliasedSelectCannotBypassMaskingOrLeakExtrema() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:masking_alias_test;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("");
        try (HikariDataSource ds = new HikariDataSource(config)) {
            try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
                stmt.execute("DROP TABLE IF EXISTS emp_sensitive");
                stmt.execute("CREATE TABLE emp_sensitive (phone VARCHAR(32), salary INT, dept VARCHAR(16))");
                stmt.execute("INSERT INTO emp_sensitive VALUES ('13812345678', 50000, 'D01')");
                stmt.execute("INSERT INTO emp_sensitive VALUES ('13987654321', 80000, 'D01')");
            }
            ExternalDatabaseDataSourceRegistry registry = Mockito.mock(ExternalDatabaseDataSourceRegistry.class);
            Mockito.when(registry.get(1L)).thenReturn(ds);

            DatasetQueryService queryService = new DatasetQueryService(registry);
            DatasetQueryService.DatasetResult raw = queryService.runNative(
                    1L,
                    "SELECT phone AS p, salary AS s, dept FROM emp_sensitive",
                    DatasetQueryService.DatasetConstraints.defaults());

            assertThat(raw.cols().get(0).get("name").toString()).isEqualToIgnoringCase("p");
            assertThat(raw.cols().get(0).get("source_name").toString()).isEqualToIgnoringCase("phone");
            assertThat(raw.cols().get(1).get("name").toString()).isEqualToIgnoringCase("s");
            assertThat(raw.cols().get(1).get("source_name").toString()).isEqualToIgnoringCase("salary");
            assertThat(raw.resultsMetadataColumns().get(1)).containsKey("fingerprint");

            ScreenComplianceService complianceService = new ScreenComplianceService(objectMapper);
            PlatformPermissionClient.SourcePolicy policy = new PlatformPermissionClient.SourcePolicy(
                    true,
                    true,
                    List.of(),
                    List.of("phone", "salary"),
                    Map.of("phone", "PHONE_MASK", "salary", "NULLIFY"),
                    false,
                    "platform-masking",
                    "READY");
            DatasetQueryService.DatasetResult masked = complianceService.applyMasking(raw, policy);

            assertThat(masked.rows().get(0)).containsExactly("138****5678", null, "D01");
            assertThat(masked.rows().get(1)).containsExactly("139****4321", null, "D01");
            assertThat(masked.resultsMetadataColumns().get(0)).doesNotContainKey("fingerprint");
            assertThat(masked.resultsMetadataColumns().get(1)).doesNotContainKey("fingerprint");
            assertThat(masked.resultsMetadataColumns().get(2)).containsKey("fingerprint");
        }
    }

    interface PgLikeResultSetMetaData extends java.sql.ResultSetMetaData {
        String getBaseColumnName(int column) throws java.sql.SQLException;
    }

    @Test
    void datasetQueryServiceResolvesPostgresBaseColumnNameWhenDriverAliasesColumnName() throws Exception {
        PgLikeResultSetMetaData meta = Mockito.mock(PgLikeResultSetMetaData.class);
        Mockito.when(meta.getColumnName(1)).thenReturn("p");
        Mockito.when(meta.getBaseColumnName(1)).thenReturn("phone");

        assertThat(DatasetQueryService.resolveSourceColumnName(meta, 1)).isEqualTo("phone");
    }

    private DatasetQueryService.DatasetResult sampleResult() {
        List<Map<String, Object>> cols = List.of(
                Map.of("name", "user_name"),
                Map.of("name", "mobile_phone"),
                Map.of("name", "email_address"),
                Map.of("name", "biz_tag"));

        List<List<Object>> rows = List.of(List.of("张三", "13812345678", "user@corp.local", "normal"));
        return new DatasetQueryService.DatasetResult(rows, cols, List.of(), "UTC");
    }
}
