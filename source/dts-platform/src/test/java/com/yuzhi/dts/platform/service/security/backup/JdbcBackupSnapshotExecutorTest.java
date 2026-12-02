package com.yuzhi.dts.platform.service.security.backup;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcBackupSnapshotExecutorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void fullSnapshotExportsSafeTablesSkipsSystemAndUnsafeNamesAndHonorsRowLimit(@TempDir Path tempDir) throws Exception {
        InMemoryJdbcFixture fixture = new InMemoryJdbcFixture();
        // System & unsafe tables MUST be filtered out
        fixture.addTable("pg_catalog", "pg_class", List.of(col("relname", "varchar", Types.VARCHAR)), List.of(Map.of("relname", "x")));
        fixture.addTable("information_schema", "tables", List.of(col("table_name", "varchar", Types.VARCHAR)), List.of(Map.of("table_name", "y")));
        fixture.addTable("public", "evil;drop_table", List.of(col("id", "varchar", Types.VARCHAR)), List.of(Map.of("id", "1")));

        // Valid user table with 5 rows; executor maxRowsPerTable = 3 -> truncated = true
        Instant t1 = Instant.parse("2026-12-01T01:00:00Z");
        fixture.addTable(
            "public",
            "security_backup_plan",
            List.of(
                col("id", "uuid", Types.OTHER),
                col("title", "varchar", Types.VARCHAR),
                col("last_modified_date", "timestamptz", Types.TIMESTAMP)
            ),
            List.of(
                row("id", "p1", "title", "plan-1", "last_modified_date", Timestamp.from(t1)),
                row("id", "p2", "title", "plan-2", "last_modified_date", Timestamp.from(t1.plusSeconds(10))),
                row("id", "p3", "title", "plan-3", "last_modified_date", Timestamp.from(t1.plusSeconds(20))),
                row("id", "p4", "title", "plan-4", "last_modified_date", Timestamp.from(t1.plusSeconds(30))),
                row("id", "p5", "title", "plan-5", "last_modified_date", Timestamp.from(t1.plusSeconds(40)))
            )
        );

        JdbcBackupSnapshotExecutor executor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            3
        );

        Path requested = tempDir.resolve("out").resolve("platform-full.bak");
        BackupCommandExecutor.BackupExecutionRequest req = new BackupCommandExecutor.BackupExecutionRequest(
            UUID.randomUUID(),
            "platform_pg",
            "FULL",
            "FULL_DB",
            requested,
            14,
            60
        );

        BackupCommandExecutor.BackupExecutionResult res = executor.execute(req);

        assertThat(res.succeededProcess()).isTrue();
        assertThat(res.producedArtifactPath()).isNotNull();
        assertThat(res.producedArtifactPath().getFileName().toString()).endsWith(".json.gz");
        assertThat(Files.exists(res.producedArtifactPath())).isTrue();
        assertThat(res.metadata().get("engine")).isEqualTo("JDBC_SNAPSHOT");
        assertThat(res.metadata().get("effectiveMode")).isEqualTo("FULL");
        assertThat(res.metadata().get("tableCount")).isEqualTo(1);
        assertThat(res.metadata().get("totalRows")).isEqualTo(3L);
        assertThat(res.metadata().get("truncatedTables")).isEqualTo(1);

        JsonNode snapshot = readGzipJson(res.producedArtifactPath());
        assertThat(snapshot.path("format").asText()).isEqualTo(JdbcBackupSnapshotExecutor.SNAPSHOT_FORMAT);
        assertThat(snapshot.path("manifest").path("effectiveMode").asText()).isEqualTo("FULL");
        assertThat(snapshot.path("tables")).hasSize(1);
        JsonNode tbl = snapshot.path("tables").get(0);
        assertThat(tbl.path("schema").asText()).isEqualTo("public");
        assertThat(tbl.path("table").asText()).isEqualTo("security_backup_plan");
        assertThat(tbl.path("rowCount").asLong()).isEqualTo(3L);
        assertThat(tbl.path("truncated").asBoolean()).isTrue();
        assertThat(tbl.path("rows")).hasSize(3);
    }

    @Test
    void fallsBackToWritableFallbackDirWhenStoragePathIsUnwritable(@TempDir Path tempDir) throws Exception {
        InMemoryJdbcFixture fixture = new InMemoryJdbcFixture();
        fixture.addTable(
            "public",
            "sys_config",
            List.of(col("k", "varchar", Types.VARCHAR), col("v", "varchar", Types.VARCHAR)),
            List.of(row("k", "site", "v", "dts"))
        );

        // Create a regular file as parent blocker so createDirectories fails reliably even under root
        Path blockerFile = tempDir.resolve("unwritable-blocker");
        Files.writeString(blockerFile, "not-a-directory", StandardCharsets.UTF_8);
        Path fallbackDir = tempDir.resolve("app-fallback-backups");

        JdbcBackupSnapshotExecutor executor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            fallbackDir.toString(),
            1000
        );

        Path unreachableTarget = blockerFile.resolve("nested").resolve("config-full.bak");
        BackupCommandExecutor.BackupExecutionRequest req = new BackupCommandExecutor.BackupExecutionRequest(
            UUID.randomUUID(),
            "sys_config",
            "FULL",
            "CONFIG",
            unreachableTarget,
            7,
            60
        );

        BackupCommandExecutor.BackupExecutionResult res = executor.execute(req);

        assertThat(res.succeededProcess()).isTrue();
        assertThat(res.producedArtifactPath()).isNotNull();
        assertThat(res.producedArtifactPath().toAbsolutePath().startsWith(fallbackDir.toAbsolutePath())).isTrue();
        assertThat(Files.exists(res.producedArtifactPath())).isTrue();
        assertThat(res.metadata().get("storageFallbackUsed")).isEqualTo(Boolean.TRUE);
    }

    @Test
    void incrementalModeDegradesToFullBaselineWithoutParentAndLinksChainWithParent(@TempDir Path tempDir) throws Exception {
        Instant t0 = Instant.parse("2026-12-01T00:00:00Z");
        Instant t1 = Instant.parse("2026-12-01T02:00:00Z");
        Instant t2 = Instant.parse("2026-12-01T04:00:00Z");

        InMemoryJdbcFixture fixture = new InMemoryJdbcFixture();
        fixture.addTable(
            "public",
            "catalog_dataset",
            List.of(
                col("id", "varchar", Types.VARCHAR),
                col("name", "varchar", Types.VARCHAR),
                col("last_modified_date", "timestamptz", Types.TIMESTAMP)
            ),
            List.of(
                row("id", "d1", "name", "old_dataset", "last_modified_date", Timestamp.from(t0)),
                row("id", "d2", "name", "new_dataset", "last_modified_date", Timestamp.from(t2))
            )
        );
        fixture.addTable(
            "public",
            "static_lookup",
            List.of(col("code", "varchar", Types.VARCHAR)),
            List.of(row("code", "A"))
        );

        JdbcBackupSnapshotExecutor executor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            1000
        );

        UUID planId = UUID.randomUUID();
        // 1. First INCREMENTAL run without parent -> FULL_BASELINE
        BackupCommandExecutor.BackupExecutionRequest baselineReq = new BackupCommandExecutor.BackupExecutionRequest(
            planId,
            "platform_pg",
            "INCREMENTAL",
            "FULL_DB",
            tempDir.resolve("run1.bak"),
            30,
            60
        );
        BackupCommandExecutor.BackupExecutionResult baselineRes = executor.execute(baselineReq);
        assertThat(baselineRes.succeededProcess()).isTrue();
        assertThat(baselineRes.metadata().get("effectiveMode")).isEqualTo("FULL_BASELINE");
        assertThat(baselineRes.metadata().get("totalRows")).isEqualTo(3L);

        String baselineSha = JdbcBackupSnapshotExecutor.computeFileSha256(baselineRes.producedArtifactPath());
        UUID baselineRunId = UUID.randomUUID();

        // 2. Second INCREMENTAL run with parent & sinceTimestamp = t1 -> only row d2 (>= t1) exported
        BackupCommandExecutor.BackupExecutionRequest incReq = new BackupCommandExecutor.BackupExecutionRequest(
            planId,
            "platform_pg",
            "INCREMENTAL",
            "FULL_DB",
            tempDir.resolve("run2.bak"),
            30,
            60,
            baselineRunId,
            baselineRes.producedArtifactPath().toAbsolutePath().toString(),
            baselineSha,
            t1
        );
        BackupCommandExecutor.BackupExecutionResult incRes = executor.execute(incReq);
        assertThat(incRes.succeededProcess()).isTrue();
        assertThat(incRes.metadata().get("effectiveMode")).isEqualTo("INCREMENTAL");
        assertThat(incRes.metadata().get("totalRows")).isEqualTo(1L);
        assertThat(incRes.metadata().get("parentRunId")).isEqualTo(baselineRunId.toString());

        JsonNode incJson = readGzipJson(incRes.producedArtifactPath());
        assertThat(incJson.path("manifest").path("parentRunId").asText()).isEqualTo(baselineRunId.toString());
        assertThat(incJson.path("manifest").path("parentChecksum").asText()).isEqualTo(baselineSha);
        assertThat(incJson.path("manifest").path("parentArtifactUri").asText())
            .isEqualTo(baselineRes.producedArtifactPath().toAbsolutePath().toString());

        // 3. Controlled live schema check (dryRun=false) across 2-node chain
        String incSha = JdbcBackupSnapshotExecutor.computeFileSha256(incRes.producedArtifactPath());
        SecurityBackupPlan plan = new SecurityBackupPlan();
        plan.setId(planId);
        plan.setTargetKey("platform_pg");
        plan.setTitle("增量快照计划");

        SecurityBackupRun baseRun = buildRun(baselineRunId, plan, baselineRes.producedArtifactPath(), baselineSha);
        SecurityBackupRun incRun = buildRun(UUID.randomUUID(), plan, incRes.producedArtifactPath(), incSha);

        Map<String, Object> controlledReport = executor.verifyAndRestore(incRun, List.of(baseRun, incRun), false);
        assertThat(controlledReport.get("verified")).isEqualTo(Boolean.TRUE);
        assertThat(controlledReport.get("dryRun")).isEqualTo(Boolean.FALSE);
        assertThat(controlledReport.get("chainDepth")).isEqualTo(2);
        assertThat(controlledReport.get("schemaCompatible")).isEqualTo(Boolean.TRUE);
        assertThat(controlledReport.get("compatibleTables")).isEqualTo(2);
        assertThat(controlledReport.get("restoreStatus")).isEqualTo("VERIFIED_COMPATIBLE");
    }

    @Test
    void verifyAndRestoreHandlesExternalPgDumpArchiveWithCliGuidance(@TempDir Path tempDir) throws Exception {
        Path pgDumpFile = tempDir.resolve("external.dump");
        byte[] payload = "PGDMP-CUSTOM-ARCHIVE-BYTES".getBytes(StandardCharsets.UTF_8);
        Files.write(pgDumpFile, payload);
        String sha = JdbcBackupSnapshotExecutor.computeFileSha256(pgDumpFile);

        SecurityBackupRun run = buildRun(UUID.randomUUID(), null, pgDumpFile, sha);
        JdbcBackupSnapshotExecutor executor = new JdbcBackupSnapshotExecutor(null, objectMapper);

        Map<String, Object> report = executor.verifyAndRestore(run, List.of(run), false);
        assertThat(report.get("verified")).isEqualTo(Boolean.TRUE);
        assertThat(report.get("checksumMatched")).isEqualTo(Boolean.TRUE);
        assertThat(report.get("artifactFormat")).isEqualTo("EXTERNAL_PG_DUMP");
        assertThat(String.valueOf(report.get("restoreCommand"))).contains("pg_restore");
    }

    private JsonNode readGzipJson(Path path) throws Exception {
        try (InputStream in = Files.newInputStream(path); GZIPInputStream gzip = new GZIPInputStream(in)) {
            return objectMapper.readTree(gzip);
        }
    }

    private SecurityBackupRun buildRun(UUID id, SecurityBackupPlan plan, Path artifact, String sha256) throws Exception {
        SecurityBackupRun run = new SecurityBackupRun();
        run.setId(id);
        run.setPlan(plan);
        run.setResult("SUCCESS");
        run.setArtifactUri(artifact.toAbsolutePath().toString());
        run.setDetailsJson(objectMapper.writeValueAsString(Map.of("sha256", sha256)));
        return run;
    }

    static FakeColumn col(String name, String typeName, int jdbcType) {
        return new FakeColumn(name, typeName, jdbcType);
    }

    static Map<String, Object> row(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }

    record FakeColumn(String name, String typeName, int jdbcType) {}

    /**
     * Lightweight pure-Java in-memory JDBC fixture for deterministic unit tests without Docker/H2.
     */
    static final class InMemoryJdbcFixture {

        private static final Pattern FROM_PATTERN = Pattern.compile("FROM\\s+\"([^\"]+)\"\\.\"([^\"]+)\"");
        private static final Pattern WHERE_COL_PATTERN = Pattern.compile("WHERE\\s+\"([^\"]+)\"\\s*>=");

        private final List<FakeTable> tables = new ArrayList<>();

        void addTable(String schema, String table, List<FakeColumn> columns, List<Map<String, Object>> rows) {
            tables.add(new FakeTable(schema, table, columns, new ArrayList<>(rows)));
        }

        void addRow(String schema, String table, Map<String, Object> newRow) {
            for (FakeTable t : tables) {
                if (t.schema.equalsIgnoreCase(schema) && t.table.equalsIgnoreCase(table)) {
                    t.rows.add(newRow);
                    return;
                }
            }
        }

        DataSource dataSource() {
            return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[] { DataSource.class },
                (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName())) {
                        return createConnection();
                    }
                    return defaultValue(method.getReturnType());
                }
            );
        }

        private Connection createConnection() {
            final boolean[] readOnly = new boolean[] { false };
            return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] { Connection.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "isReadOnly" -> readOnly[0];
                    case "setReadOnly" -> {
                        readOnly[0] = Boolean.TRUE.equals(args[0]);
                        yield null;
                    }
                    case "getMetaData" -> createMetaData();
                    case "prepareStatement" -> createPreparedStatement(String.valueOf(args[0]));
                    case "close" -> null;
                    default -> defaultValue(method.getReturnType());
                }
            );
        }

        private DatabaseMetaData createMetaData() {
            return (DatabaseMetaData) Proxy.newProxyInstance(
                DatabaseMetaData.class.getClassLoader(),
                new Class<?>[] { DatabaseMetaData.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getTables" -> {
                        List<FakeColumn> metaCols = List.of(
                            col("TABLE_SCHEM", "varchar", Types.VARCHAR),
                            col("TABLE_NAME", "varchar", Types.VARCHAR)
                        );
                        List<Map<String, Object>> rows = new ArrayList<>();
                        for (FakeTable t : tables) {
                            rows.add(row("TABLE_SCHEM", t.schema, "TABLE_NAME", t.table));
                        }
                        yield createResultSet(metaCols, rows);
                    }
                    case "getColumns" -> {
                        String schema = args[1] != null ? String.valueOf(args[1]) : null;
                        String table = args[2] != null ? String.valueOf(args[2]) : null;
                        List<FakeColumn> metaCols = List.of(
                            col("COLUMN_NAME", "varchar", Types.VARCHAR),
                            col("TYPE_NAME", "varchar", Types.VARCHAR),
                            col("DATA_TYPE", "int4", Types.INTEGER)
                        );
                        List<Map<String, Object>> rows = new ArrayList<>();
                        for (FakeTable t : tables) {
                            if (
                                (schema == null || schema.equalsIgnoreCase(t.schema)) &&
                                (table == null || "%".equals(table) || table.equalsIgnoreCase(t.table))
                            ) {
                                for (FakeColumn c : t.columns) {
                                    rows.add(row("COLUMN_NAME", c.name(), "TYPE_NAME", c.typeName(), "DATA_TYPE", c.jdbcType()));
                                }
                            }
                        }
                        yield createResultSet(metaCols, rows);
                    }
                    default -> defaultValue(method.getReturnType());
                }
            );
        }

        private PreparedStatement createPreparedStatement(String sql) {
            Map<Integer, Object> params = new HashMap<>();
            return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[] { PreparedStatement.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "setTimestamp", "setInt", "setObject" -> {
                        params.put((Integer) args[0], args[1]);
                        yield null;
                    }
                    case "setFetchSize", "setMaxRows", "close" -> null;
                    case "executeQuery" -> executeQuery(sql, params);
                    default -> defaultValue(method.getReturnType());
                }
            );
        }

        private ResultSet executeQuery(String sql, Map<Integer, Object> params) {
            Matcher fm = FROM_PATTERN.matcher(sql);
            if (!fm.find()) {
                return createResultSet(List.of(), List.of());
            }
            String schema = fm.group(1);
            String table = fm.group(2);
            FakeTable target = tables.stream()
                .filter(t -> t.schema.equalsIgnoreCase(schema) && t.table.equalsIgnoreCase(table))
                .findFirst()
                .orElse(null);
            if (target == null) {
                return createResultSet(List.of(), List.of());
            }

            if (sql.toUpperCase(Locale.ROOT).startsWith("SELECT COUNT(*)")) {
                return createResultSet(
                    List.of(col("count", "int8", Types.BIGINT)),
                    List.of(row("count", (long) target.rows.size()))
                );
            }

            List<Map<String, Object>> filtered = new ArrayList<>(target.rows);
            Matcher wm = WHERE_COL_PATTERN.matcher(sql);
            if (wm.find()) {
                String tsCol = wm.group(1);
                Object bound = params.get(1);
                if (bound instanceof Timestamp sinceTs) {
                    Instant since = sinceTs.toInstant();
                    filtered = filtered.stream()
                        .filter(r -> {
                            Object val = r.get(tsCol);
                            if (val instanceof Timestamp rowTs) {
                                return !rowTs.toInstant().isBefore(since);
                            }
                            if (val instanceof Instant rowInst) {
                                return !rowInst.isBefore(since);
                            }
                            return false;
                        })
                        .toList();
                }
            }

            Object limitParam = wm.reset().find() ? params.get(2) : params.get(1);
            if (limitParam instanceof Integer lim && lim >= 0 && filtered.size() > lim) {
                filtered = filtered.subList(0, lim);
            }
            return createResultSet(target.columns, filtered);
        }

        private ResultSet createResultSet(List<FakeColumn> columns, List<Map<String, Object>> rows) {
            final int[] index = new int[] { -1 };
            ResultSetMetaData rsMeta = (ResultSetMetaData) Proxy.newProxyInstance(
                ResultSetMetaData.class.getClassLoader(),
                new Class<?>[] { ResultSetMetaData.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getColumnCount" -> columns.size();
                    case "getColumnLabel", "getColumnName" -> columns.get(((Integer) args[0]) - 1).name();
                    case "getColumnTypeName" -> columns.get(((Integer) args[0]) - 1).typeName();
                    case "getColumnType" -> columns.get(((Integer) args[0]) - 1).jdbcType();
                    default -> defaultValue(method.getReturnType());
                }
            );

            return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[] { ResultSet.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "next" -> {
                        index[0]++;
                        yield index[0] < rows.size();
                    }
                    case "getMetaData" -> rsMeta;
                    case "getString" -> {
                        Object v = readCell(columns, rows.get(index[0]), args[0]);
                        yield v != null ? String.valueOf(v) : null;
                    }
                    case "getInt" -> {
                        Object v = readCell(columns, rows.get(index[0]), args[0]);
                        yield v instanceof Number n ? n.intValue() : 0;
                    }
                    case "getLong" -> {
                        Object v = readCell(columns, rows.get(index[0]), args[0]);
                        yield v instanceof Number n ? n.longValue() : 0L;
                    }
                    case "getObject" -> readCell(columns, rows.get(index[0]), args[0]);
                    case "close" -> null;
                    default -> defaultValue(method.getReturnType());
                }
            );
        }

        private Object readCell(List<FakeColumn> columns, Map<String, Object> row, Object arg) {
            if (arg instanceof Integer idx) {
                return row.get(columns.get(idx - 1).name());
            }
            return row.get(String.valueOf(arg));
        }

        private Object defaultValue(Class<?> returnType) {
            if (returnType == boolean.class) return false;
            if (returnType == int.class) return 0;
            if (returnType == long.class) return 0L;
            if (returnType == double.class) return 0.0d;
            if (returnType == float.class) return 0.0f;
            if (returnType == short.class) return (short) 0;
            if (returnType == byte.class) return (byte) 0;
            return null;
        }

        private record FakeTable(String schema, String table, List<FakeColumn> columns, List<Map<String, Object>> rows) {}
    }
}
