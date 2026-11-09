package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FileOdsContractTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void fileAutoIdCreatesPrimaryKeyThroughThePublicProvisioningPath(boolean managed) throws Exception {
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData db = mock(DatabaseMetaData.class);
        ResultSet tables = mock(ResultSet.class);
        Statement statement = mock(Statement.class);
        List<String> sql = new ArrayList<>();
        when(metadata.openConnection(any())).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(db);
        when(db.getTables(any(), any(), any(), any())).thenReturn(tables);
        when(tables.next()).thenReturn(false);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.execute(any())).thenAnswer(call -> { sql.add(call.getArgument(0)); return true; });
        IngestionTask task = new IngestionTask();
        task.setName("file-ods-contract");
        task.setSourceType("excelreader");
        task.setDestinationType("postgresqlwriter");
        task.setSyncMode("full_refresh");
        var source = mapper.createObjectNode();
        source.put("_fileId", "file-ods-contract").put("_autoId", true);
        source.set("_fileColumns", mapper.valueToTree(List.of(Map.of("name", "device_no", "type", "string"))));
        if (managed) source.set("_fileLanding", mapper.valueToTree(Map.of(
            "landingMode", "create_new", "targetTable", "public.ods_contract")));
        task.setSourceConfig(source);
        task.setDestinationConfig(mapper.valueToTree(Map.of(
            "jdbcUrl", "jdbc:postgresql://qa/qa", "table", List.of("public.ods_contract"))));
        task.setTableMapping(mapper.valueToTree(List.of(Map.of("source", "contract.xlsx", "target", "public.ods_contract"))));
        new TargetTableProvisioner(metadata, mapper, mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)).ensureTargetTables(task);
        String create = sql.stream().filter(s -> s.toLowerCase().startsWith("create table")).findFirst().orElseThrow();
        assertThat(create.toLowerCase()).contains("\"id\" bigserial primary key");
        assertThat(create.toLowerCase()).contains("\"device_no\" varchar(500)", "\"_dts_source_system\" varchar(200)");
        verify(connection).commit();
    }

    @Test
    void addaxUsesTheCanonicalTechnicalColumnTypes() throws Exception {
        AddaxJobService service = mock(AddaxJobService.class, CALLS_REAL_METHODS);
        Method method = AddaxJobService.class.getDeclaredMethod("mapExtraColumnType", String.class, Map.class);
        method.setAccessible(true);
        for (var column : DtsOdsTechnicalColumns.commonJdbcColumns()) {
            String actual = (String) method.invoke(service, "string", Map.of("name", column.name()));
            String expected = column.columnSize() == null ? column.typeName() :
                column.typeName() + "(" + column.columnSize() + ")";
            if (column.columnSize() == null) continue;
            assertThat(actual).as(column.name()).isEqualToIgnoringCase(expected);
        }
        for (var column : DtsOdsTechnicalColumns.fileJdbcColumns()) {
            if (column.columnSize() == null) continue;
            assertThat((String) method.invoke(service, "string", Map.of("name", column.name())))
                .as(column.name()).isEqualToIgnoringCase(column.typeName() + "(" + column.columnSize() + ")");
        }
    }

    @Test
    void exportsActualProductionLandingSqlForPackageBuilds() throws Exception {
        java.nio.file.Path root = java.nio.file.Path.of("").toAbsolutePath();
        while (!java.nio.file.Files.exists(root.resolve(".git"))) root = root.getParent();
        var contract = mapper.createObjectNode();
        contract.put("sourceCommit", new String(new ProcessBuilder("git", "-C", root.toString(), "rev-parse", "HEAD")
            .start().getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim());
        contract.put("businessStringType", "varchar(500)");
        var columns = contract.putArray("technicalColumns");
        var technical = new ArrayList<>(DtsOdsTechnicalColumns.commonJdbcColumns());
        technical.addAll(DtsOdsTechnicalColumns.fileJdbcColumns());
        for (var column : technical) columns.addObject().put("name", column.name())
            .put("data_type", DtsOdsTechnicalColumns.technicalSqlType(column.name()).toLowerCase(java.util.Locale.ROOT)).put("nullable", true);
        var landing = contract.putObject("landingSql");
        for (String path : List.of("../_tools/datagovernance/legacy-inputs/pjm/models/ods/pjm-ods-model.zip", "../_tools/datagovernance/legacy-inputs/finance/models/ods/finance-ods-model.zip", "03-modeling/finance/extensions/research-contract/ods/ods-tables.json", "03-modeling/patent/dbt/ods-tables.json")) {
            try (var zip = path.endsWith(".zip") ? new java.util.zip.ZipFile(root.resolve("worklog/v2.2.3/s10/datagovernance").resolve(path).toFile()) : null) {
                var tables = zip == null ? mapper.readTree(root.resolve("worklog/v2.2.3/s10/datagovernance").resolve(path).toFile()).get("tables")
                    : mapper.readTree(zip.getInputStream(zip.getEntry("ods-tables.json"))).get("tables");
                for (var table : tables) {
                    String name = table.get("name").asText();
                    var fileColumns = new ArrayList<Map<String, Object>>();
                    for (var column : table.get("columns")) {
                        String field = column.get("name").asText();
                        if (!field.equals("id") && !DtsOdsTechnicalColumns.isTechnicalColumn(field))
                            fileColumns.add(Map.of("name", field, "type", "string", "length", 500));
                    }
                    var sql = captureJdbcLandingSql(name, fileColumns);
                    var writer = new java.util.LinkedHashMap<String, Object>();
                    writer.put("table", List.of("public." + name));
                    var extras = new ArrayList<Map<String, Object>>();
                    for (var column : technical) {
                        var extra = new java.util.LinkedHashMap<String, Object>();
                        extra.put("name", column.name());
                        extra.put("type", column.columnSize() == null ? column.typeName().toLowerCase() : "string");
                        if (!column.name().equals(DtsOdsTechnicalColumns.ROW_NUMBER)) {
                            extra.put("defaultValue", column.name().equals(DtsOdsTechnicalColumns.IMPORT_TIME) ?
                                "timezone('Asia/Shanghai', now())" :
                                column.name().equals(DtsOdsTechnicalColumns.EXECUTION_ID) ? "'package-fixture'" :
                                "'" + name + ".xlsx'");
                        }
                        extras.add(extra);
                    }
                    writer.put("_extraColumns", extras);
                    AddaxJobService addax = mock(AddaxJobService.class, CALLS_REAL_METHODS);
                    var create = AddaxJobService.class.getDeclaredMethod("injectFileSourceCreateTablePreSql",
                        Map.class, List.class, boolean.class, String.class, String.class);
                    create.setAccessible(true);
                    create.invoke(addax, writer, fileColumns, true, "postgresqlwriter", name + ".xlsx");
                    var defaults = AddaxJobService.class.getDeclaredMethod("injectExtraColumnsPostSql",
                        Map.class, String.class, String.class);
                    defaults.setAccessible(true);
                    defaults.invoke(addax, writer, "postgresqlwriter", name + ".xlsx");
                    sql.addAll((List<String>) writer.get("preSql"));
                    landing.set(name, mapper.valueToTree(Map.of("preSql", sql, "postSql",
                        writer.getOrDefault("postSql", List.of()))));
                }
            }
        }
        assertThat(landing.size()).isEqualTo(20);
        var hashes = contract.putObject("sourceHashes");
        for (String name : List.of("AddaxJobService", "DtsOdsTechnicalColumns", "TargetTableProvisioner")) {
            String path = "source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/" + name + ".java";
            hashes.put(path, java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(java.nio.file.Files.readAllBytes(root.resolve(path)))));
        }
        java.nio.file.Path output = root.resolve("source/dts-ingestion/target/file-ods-contract.json");
        java.nio.file.Files.createDirectories(output.getParent());
        mapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), contract);
    }

    private List<String> captureJdbcLandingSql(String table, List<Map<String, Object>> fileColumns) throws Exception {
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData db = mock(DatabaseMetaData.class);
        ResultSet tables = mock(ResultSet.class);
        Statement statement = mock(Statement.class);
        List<String> sql = new ArrayList<>();
        when(metadata.openConnection(any())).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(db);
        when(db.getTables(any(), any(), any(), any())).thenReturn(tables);
        when(tables.next()).thenReturn(false);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.execute(any())).thenAnswer(call -> { sql.add(call.getArgument(0)); return true; });
        IngestionTask task = new IngestionTask();
        task.setName("file-ods-contract"); task.setSourceType("excelreader");
        task.setDestinationType("postgresqlwriter"); task.setSyncMode("full_refresh");
        var source = mapper.createObjectNode().put("_fileId", "qa-file").put("_autoId", true);
        source.set("_fileColumns", mapper.valueToTree(fileColumns));
        source.set("_fileLanding", mapper.valueToTree(Map.of("landingMode", "create_new",
            "targetTable", "public." + table)));
        task.setSourceConfig(source);
        task.setDestinationConfig(mapper.valueToTree(Map.of("jdbcUrl", "jdbc:postgresql://qa/qa",
            "table", List.of("public." + table))));
        task.setTableMapping(mapper.valueToTree(List.of(Map.of("source", table + ".xlsx", "target", "public." + table))));
        new TargetTableProvisioner(metadata, mapper, mock(IngestionSchemaSnapshotService.class),
            mock(IngestionSourceResolver.class)).ensureTargetTables(task);
        assertThat(sql).anyMatch(s -> s.contains("\"id\" bigserial primary key"));
        return sql;
    }

    @Test
    void generatedIdentityDoesNotReplaceAnOriginalFileId() throws Exception {
        var sql = captureJdbcLandingSql("ods_identity_collision", List.of(
            Map.of("name", "id", "type", "string"),
            Map.of("name", "_dts_source_system", "type", "string")));
        String create = sql.stream().filter(v -> v.toLowerCase().startsWith("create table")).findFirst().orElseThrow();
        assertThat(create.toLowerCase()).contains("\"id\" bigserial primary key", "\"id_2\" varchar(500)",
            "\"_dts_source_system_2\" varchar(500)", "\"_dts_source_system\" varchar(200)");
    }
}
