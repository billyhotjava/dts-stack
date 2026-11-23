package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;

import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import java.sql.DriverManager;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class ManagedFileTargetBindingPostgresIT {
    @Test
    void defersVariableWidthBusinessTextChecksOnlyWhenReusingAnExistingFileTarget() throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("DTS_F2_PG_URL"),
            System.getenv("DTS_F2_PG_USER"), System.getenv("DTS_F2_PG_PASSWORD"));
            var statement = connection.createStatement()) {
            assertThat(connection.getCatalog()).startsWith("f2_");
            String table = "file_binding_" + UUID.randomUUID().toString().replace("-", "");
            String target = "public." + table;
            statement.execute("CREATE TABLE " + target + "(description text, subject varchar(32), label varchar, "
                + "amount numeric(18,2), status character(2), _dts_task_id varchar(32), _dts_execution_id varchar(128))");
            try {
                String dataSourceId = UUID.randomUUID().toString();
                var textMappings = Map.of("description", "varchar(500)", "subject", "text", "label", "varchar(32)");
                var execution = new IngestionExecution();
                ManagedFileTargetBinding.capture(connection, true, execution, dataSourceId, "public", table, textMappings);
                assertThat(ManagedFileTargetBinding.get(execution).path("schemaFingerprint").asText())
                    .isEqualTo(ManagedFileTargetBinding.fingerprint(connection, target));
                assertThatThrownBy(() -> ManagedFileTargetBinding.capture(connection, false, new IngestionExecution(),
                    dataSourceId, "public", table, textMappings)).hasMessageContaining("FILE_TARGET_SCHEMA_MISMATCH");

                for (var mismatch : Map.of("amount", "text", "status", "text", "_dts_task_id", "varchar(64)").entrySet()) {
                    assertThatThrownBy(() -> ManagedFileTargetBinding.capture(connection, true, new IngestionExecution(),
                        dataSourceId, "public", table, Map.of(mismatch.getKey(), mismatch.getValue())))
                        .hasMessageContaining("FILE_TARGET_SCHEMA_MISMATCH")
                        .hasMessageContaining(mismatch.getKey());
                }
            } finally {
                statement.execute("DROP TABLE " + target);
            }
        }
    }

    @Test
    void reusesWiderLineageStringsAndStillRejectsIncompatibleColumns() throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("DTS_F2_PG_URL"),
            System.getenv("DTS_F2_PG_USER"), System.getenv("DTS_F2_PG_PASSWORD"));
            var statement = connection.createStatement()) {
            assertThat(connection.getCatalog()).startsWith("f2_");
            String table = "file_binding_" + UUID.randomUUID().toString().replace("-", "");
            String target = "public." + table;
            statement.execute("CREATE TABLE " + target + "(budget_content varchar(500), "
                + "_dts_task_id varchar(500), _dts_execution_id varchar(500), "
                + "_dts_source_system text, _dts_source_sheet varchar, _dts_file_hash varchar(64), _dts_row_number bigint)");
            try {
                var execution = new IngestionExecution();
                String dataSourceId = UUID.randomUUID().toString();
                ManagedFileTargetBinding.capture(connection, false, execution, dataSourceId, "public", table, Map.of(
                    "budget_content", "varchar(500)", "_dts_task_id", "varchar(64)", "_dts_execution_id", "varchar(128)",
                    "_dts_source_system", "varchar(200)", "_dts_source_sheet", "varchar(200)"));
                assertThat(ManagedFileTargetBinding.get(execution).path("schemaFingerprint").asText()).hasSize(32);

                for (var mismatch : Map.of(
                    "budget_content", "text", "_dts_file_hash", "varchar(128)", "_dts_row_number", "integer").entrySet()) {
                    assertThatThrownBy(() -> ManagedFileTargetBinding.capture(connection, false, new IngestionExecution(),
                        dataSourceId, "public", table, Map.of(mismatch.getKey(), mismatch.getValue())))
                        .hasMessageContaining("FILE_TARGET_SCHEMA_MISMATCH")
                        .hasMessageContaining(mismatch.getKey());
                }
            } finally {
                statement.execute("DROP TABLE " + target);
            }
        }
    }

    @Test
    void capturesIdentityAndGeneratedColumnsAndRejectsChangedStructure() throws Exception {
        try (var connection = DriverManager.getConnection(System.getenv("DTS_F2_PG_URL"),
            System.getenv("DTS_F2_PG_USER"), System.getenv("DTS_F2_PG_PASSWORD"))) {
            assertThat(connection.getCatalog()).startsWith("f2_");
            String table = "file_binding_" + UUID.randomUUID().toString().replace("-", "");
            String target = "public." + table;
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE " + target + "(id bigint GENERATED BY DEFAULT AS IDENTITY, "
                    + "amount numeric(18,2), tax numeric GENERATED ALWAYS AS (amount / 10) STORED, "
                    + "_dts_task_id bigint, _dts_execution_id bigint)");
                try {
                    var execution = new IngestionExecution();
                    String dataSourceId = UUID.randomUUID().toString();
                    String fingerprint = ManagedFileTargetBinding.fingerprint(connection, target);
                    assertThat(fingerprint).hasSize(32);
                    ManagedFileTargetBinding.capture(connection, false, execution, dataSourceId,
                        "public", table, Map.of("amount", "decimal(18,2)"));
                    var binding = ManagedFileTargetBinding.get(execution);
                    assertThat(binding.path("ownership").asText()).isEqualTo("SOURCE_MANAGED");
                    assertThat(binding.path("schemaFingerprint").asText()).isEqualTo(fingerprint);
                    assertThat(binding.path("objectId").asLong()).isPositive();
                    ManagedFileTargetBinding.capture(connection, false, execution, dataSourceId,
                        "public", table, Map.of("amount", "decimal(18,2)"));
                    assertThat(ManagedFileTargetBinding.get(execution).path("bindingId"))
                        .isEqualTo(binding.path("bindingId"));
                    statement.execute("ALTER TABLE " + target + " ADD COLUMN remark text");
                    assertThat(ManagedFileTargetBinding.fingerprint(connection, target)).isNotEqualTo(fingerprint);
                    assertThatThrownBy(() -> ManagedFileTargetBinding.capture(connection, false, execution, dataSourceId,
                        "public", table, Map.of("amount", "decimal(18,2)")))
                        .hasMessageContaining("FILE_TARGET_BINDING_CHANGED");
                } finally {
                    statement.execute("DROP TABLE " + target);
                }
            }
        }
    }
}
