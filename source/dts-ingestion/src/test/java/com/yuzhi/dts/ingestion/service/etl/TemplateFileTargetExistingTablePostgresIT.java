package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Task #72: a file task bound to an ODS template (text columns) whose target table already exists with
 * varchar(500) columns referenced by a downstream view. The run must write into the table as it is.
 */
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class TemplateFileTargetExistingTablePostgresIT {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String url = System.getenv("DTS_F2_PG_URL");
    private final String user = System.getenv("DTS_F2_PG_USER");
    private final String password = System.getenv("DTS_F2_PG_PASSWORD");

    @Test
    void templateTextColumnsWriteIntoExistingVarcharTableWithoutAlteringItOrItsView() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String table = "ods_tmpl_" + suffix;
        String view = "stg_tmpl_" + suffix;
        try (Connection connection = open(); var statement = connection.createStatement()) {
            assertThat(connection.getCatalog()).startsWith("f2_");
            statement.execute("CREATE TABLE public." + table + " (project_no varchar(500), remark varchar(500), "
                + "_dts_task_id varchar(64), _dts_execution_id varchar(128))");
            statement.execute("CREATE VIEW public." + view + " AS SELECT project_no, remark FROM public." + table);
            try {
                var execution = new IngestionExecution();

                provisioner().ensureTargetTables(templateFileTask(table, Map.of("project_no", "text", "remark", "text")),
                    null, execution);

                var binding = ManagedFileTargetBinding.get(execution);
                assertThat(binding).isNotNull();
                assertThat(binding.path("tableName").asText()).isEqualTo(table);
                assertThat(binding.path("schemaFingerprint").asText())
                    .isEqualTo(ManagedFileTargetBinding.fingerprint(connection, "public." + table));
                assertThat(columnType(connection, table, "project_no")).isEqualTo("character varying(500)");
                assertThat(columnType(connection, table, "remark")).isEqualTo("character varying(500)");
                try (var rows = statement.executeQuery("SELECT to_regclass('public." + view + "') IS NOT NULL")) {
                    rows.next();
                    assertThat(rows.getBoolean(1)).isTrue();
                }
            } finally {
                statement.execute("DROP VIEW IF EXISTS public." + view);
                statement.execute("DROP TABLE IF EXISTS public." + table);
            }
        }
    }

    @Test
    void templateTextStillCannotTargetAnExistingNumericColumn() throws Exception {
        String table = "ods_tmpl_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = open(); var statement = connection.createStatement()) {
            assertThat(connection.getCatalog()).startsWith("f2_");
            statement.execute("CREATE TABLE public." + table + " (project_no varchar(500), amount numeric(18,2), "
                + "_dts_task_id varchar(64), _dts_execution_id varchar(128))");
            try {
                assertThatThrownBy(() -> provisioner().ensureTargetTables(
                    templateFileTask(table, Map.of("project_no", "text", "amount", "text")), null, new IngestionExecution()))
                    .hasMessageContaining("FILE_TARGET_SCHEMA_MISMATCH")
                    .hasMessageContaining("amount");
                assertThat(columnType(connection, table, "amount")).isEqualTo("numeric(18,2)");
            } finally {
                statement.execute("DROP TABLE IF EXISTS public." + table);
            }
        }
    }

    private TargetTableProvisioner provisioner() throws Exception {
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        when(metadata.openConnection(any())).thenAnswer(invocation -> open());
        IngestionSourceResolver sources = mock(IngestionSourceResolver.class);
        when(sources.resolveJdbcInfo(any())).thenReturn(
            new JdbcMetadataService.JdbcConnectionInfo(url, user, password, null, null, Map.of()));
        return new TargetTableProvisioner(metadata, objectMapper, mock(IngestionSchemaSnapshotService.class), sources);
    }

    private IngestionTask templateFileTask(String table, Map<String, String> fileTypes) {
        IngestionTask task = new IngestionTask();
        task.setId(72L);
        task.setName("template-file-into-existing-table");
        task.setSourceType("txtfilereader");
        task.setDestinationType("postgresqlwriter");
        task.setSyncMode("full_refresh");
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("_fileId", "file-072");
        source.put("_fileColumns", fileTypes.entrySet().stream().sorted(Map.Entry.comparingByKey())
            .map(column -> Map.of("name", column.getKey(), "safeName", column.getKey(), "type", column.getValue()))
            .toList());
        source.put("_fileLanding", Map.of(
            "version", 1,
            "structureMode", "manual",
            "landingMode", "create_new",
            "loadMode", "replace",
            "targetTable", table,
            "recreateConfirmed", false
        ));
        task.setSourceConfig(objectMapper.valueToTree(source));
        task.setDestinationConfig(objectMapper.valueToTree(Map.of(
            "targetDataSourceId", UUID.randomUUID().toString(),
            "table", List.of(table),
            "odsTemplateRef", Map.of("templateCode", "pm_analytics_v3:" + table, "tableName", table, "revision", "2")
        )));
        task.setTableMapping(objectMapper.valueToTree(List.of(Map.of("source", "upload.xlsx", "target", table))));
        return task;
    }

    private Connection open() throws Exception {
        return DriverManager.getConnection(url, user, password);
    }

    private static String columnType(Connection connection, String table, String column) throws Exception {
        try (var query = connection.prepareStatement("""
            SELECT format_type(a.atttypid, a.atttypmod) FROM pg_attribute a
             WHERE a.attrelid = ?::regclass AND a.attname = ? AND NOT a.attisdropped
            """)) {
            query.setString(1, "public." + table);
            query.setString(2, column);
            try (var rows = query.executeQuery()) {
                rows.next();
                return rows.getString(1);
            }
        }
    }
}
