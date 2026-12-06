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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
    void fullSnapshotPublishesOnlyCompleteResultsAndSkipsNonBusinessTables(@TempDir Path tempDir) throws Exception {
        InMemoryJdbcFixture fixture = new InMemoryJdbcFixture();
        // System & unsafe tables MUST be filtered out
        fixture.addTable("pg_catalog", "pg_class", List.of(col("relname", "varchar", Types.VARCHAR)), List.of(Map.of("relname", "x")));
        fixture.addTable("information_schema", "tables", List.of(col("table_name", "varchar", Types.VARCHAR)), List.of(Map.of("table_name", "y")));
        fixture.addTable("public", "evil;drop_table", List.of(col("id", "varchar", Types.VARCHAR)), List.of(Map.of("id", "1")));

        // A lower row limit must fail without publishing an incomplete artifact.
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

        BackupCommandExecutor.BackupExecutionResult refused = executor.execute(req);
        assertThat(refused.succeededProcess()).isFalse();
        assertThat(refused.errorMessage()).contains("超过每表 3 行备份上限");
        assertThat(refused.producedArtifactPath()).doesNotExist();
        try (var artifacts = Files.list(requested.getParent())) {
            assertThat(artifacts).isEmpty();
        }

        JdbcBackupSnapshotExecutor completeExecutor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            5
        );
        BackupCommandExecutor.BackupExecutionResult res = completeExecutor.execute(req);

        assertThat(res.succeededProcess()).isTrue();
        assertThat(res.producedArtifactPath()).isNotNull();
        assertThat(res.producedArtifactPath().getFileName().toString()).endsWith(".json.gz");
        assertThat(Files.exists(res.producedArtifactPath())).isTrue();
        assertThat(res.metadata().get("engine")).isEqualTo("JDBC_SNAPSHOT");
        assertThat(res.metadata().get("effectiveMode")).isEqualTo("FULL");
        assertThat(res.metadata().get("tableCount")).isEqualTo(1);
        assertThat(res.metadata().get("totalRows")).isEqualTo(5L);
        assertThat(res.metadata().get("truncatedTables")).isEqualTo(0);

        JsonNode snapshot = readGzipJson(res.producedArtifactPath());
        assertThat(snapshot.path("format").asText()).isEqualTo(JdbcBackupSnapshotExecutor.SNAPSHOT_FORMAT);
        assertThat(snapshot.path("manifest").path("effectiveMode").asText()).isEqualTo("FULL");
        assertThat(snapshot.path("tables")).hasSize(1);
        JsonNode tbl = snapshot.path("tables").get(0);
        assertThat(tbl.path("schema").asText()).isEqualTo("public");
        assertThat(tbl.path("table").asText()).isEqualTo("security_backup_plan");
        assertThat(tbl.path("rowCount").asLong()).isEqualTo(5L);
        assertThat(tbl.path("truncated").asBoolean()).isFalse();
        assertThat(tbl.path("rows")).hasSize(5);
    }

    @Test
    void refusesOversizedBinaryValuesWithoutPublishingArtifact(@TempDir Path tempDir) {
        InMemoryJdbcFixture fixture = new InMemoryJdbcFixture();
        fixture.addTable(
            "public",
            "file_assets",
            List.of(col("content", "bytea", Types.BINARY)),
            List.of(Map.of("content", new byte[1024 * 1024 + 1]))
        );
        JdbcBackupSnapshotExecutor executor = new JdbcBackupSnapshotExecutor(fixture.dataSource(), objectMapper);
        var request = new BackupCommandExecutor.BackupExecutionRequest(
            UUID.randomUUID(), "platform_pg", "FULL", "FULL_DB", tempDir.resolve("full.bak"), 14, 60
        );

        var result = executor.execute(request);

        assertThat(result.succeededProcess()).isFalse();
        assertThat(result.errorMessage()).contains("大字段");
        assertThat(result.producedArtifactPath()).doesNotExist();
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
        fixture.addTableWithPk(
            "public",
            "catalog_dataset",
            "id",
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

        // 2. Second INCREMENTAL run with parent & sinceTimestamp = t1 ->
        //    catalog_dataset exports only d2 (>= t1), while static_lookup (no update timestamp) falls back to FULL_FALLBACK (1 row)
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
        assertThat(incRes.metadata().get("totalRows")).isEqualTo(2L);
        assertThat(incRes.metadata().get("parentRunId")).isEqualTo(baselineRunId.toString());

        JsonNode incJson = readGzipJson(incRes.producedArtifactPath());
        assertThat(incJson.path("manifest").path("parentRunId").asText()).isEqualTo(baselineRunId.toString());
        assertThat(incJson.path("manifest").path("parentChecksum").asText()).isEqualTo(baselineSha);
        assertThat(incJson.path("manifest").path("parentArtifactUri").asText())
            .isEqualTo(baselineRes.producedArtifactPath().toAbsolutePath().toString());
        JsonNode staticTableNode = findTableNode(incJson, "static_lookup");
        assertThat(staticTableNode).isNotNull();
        assertThat(staticTableNode.path("filterMode").asText()).isEqualTo("FULL_FALLBACK");
        assertThat(staticTableNode.path("rowCount").asLong()).isEqualTo(1L);

        // 3. Controlled isolated-schema replay (dryRun=false) across 2-node chain
        String incSha = JdbcBackupSnapshotExecutor.computeFileSha256(incRes.producedArtifactPath());
        SecurityBackupPlan plan = new SecurityBackupPlan();
        plan.setId(planId);
        plan.setTargetKey("platform_pg");
        plan.setTitle("增量快照计划");

        SecurityBackupRun baseRun = buildRun(baselineRunId, plan, baselineRes.producedArtifactPath(), baselineSha);
        SecurityBackupRun incRun = buildRun(UUID.randomUUID(), plan, incRes.producedArtifactPath(), incSha);

        Map<String, Object> controlledReport = executor.verifyAndRestore(incRun, List.of(baseRun, incRun), false);
        assertThat(controlledReport.get("verified")).isEqualTo(Boolean.TRUE);
        assertThat(controlledReport.get("restored")).isEqualTo(Boolean.TRUE);
        assertThat(controlledReport.get("dryRun")).isEqualTo(Boolean.FALSE);
        assertThat(controlledReport.get("chainDepth")).isEqualTo(2);
        assertThat(String.valueOf(controlledReport.get("isolatedSchema"))).startsWith("dts_restore_");
        assertThat(controlledReport.get("replayedTables")).isEqualTo(2);
        assertThat(controlledReport.get("restoreStatus")).isEqualTo("ISOLATED_RESTORED");
    }

    @Test
    void incrementalExportsFullFallbackCapturesActivePrimaryKeysAndReplaysUpsertsAndDeletesIntoIsolatedSchema(
        @TempDir Path tempDir
    ) throws Exception {
        Instant t0 = Instant.parse("2026-12-01T00:00:00Z");
        Instant t1 = Instant.parse("2026-12-01T02:00:00Z");
        Instant t2 = Instant.parse("2026-12-01T04:00:00Z");

        InMemoryJdbcFixture fixture = new InMemoryJdbcFixture();
        // Table 1: has update timestamp (last_modified_date) + single-column PK (id)
        fixture.addTableWithPk(
            "public",
            "catalog_dataset",
            "id",
            List.of(
                col("id", "varchar", Types.VARCHAR),
                col("name", "varchar", Types.VARCHAR),
                col("last_modified_date", "timestamptz", Types.TIMESTAMP)
            ),
            List.of(
                row("id", "d1", "name", "dataset_v1", "last_modified_date", Timestamp.from(t0)),
                row("id", "d2", "name", "to_be_deleted", "last_modified_date", Timestamp.from(t0))
            )
        );
        // Table 2: ONLY has created_at (no update timestamp!) + single-column PK (id) -> MUST use FULL_FALLBACK
        fixture.addTableWithPk(
            "public",
            "created_only_audit",
            "id",
            List.of(
                col("id", "varchar", Types.VARCHAR),
                col("label", "varchar", Types.VARCHAR),
                col("created_at", "timestamptz", Types.TIMESTAMP)
            ),
            List.of(
                row("id", "a1", "label", "old_label", "created_at", Timestamp.from(t0)),
                row("id", "a2", "label", "removed_audit", "created_at", Timestamp.from(t0))
            )
        );

        JdbcBackupSnapshotExecutor executor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            1000
        );

        UUID planId = UUID.randomUUID();
        SecurityBackupPlan plan = new SecurityBackupPlan();
        plan.setId(planId);
        plan.setTargetKey("platform_pg");
        plan.setTitle("增量删改回放演练");

        // 1. Baseline snapshot
        BackupCommandExecutor.BackupExecutionResult baseRes = executor.execute(
            new BackupCommandExecutor.BackupExecutionRequest(
                planId,
                "platform_pg",
                "INCREMENTAL",
                "FULL_DB",
                tempDir.resolve("base.bak"),
                30,
                60
            )
        );
        assertThat(baseRes.succeededProcess()).isTrue();
        String baseSha = JdbcBackupSnapshotExecutor.computeFileSha256(baseRes.producedArtifactPath());
        UUID baseRunId = UUID.randomUUID();

        // 2. Mutate live tables between baseline and incremental:
        //    catalog_dataset: update d1 -> dataset_v2, delete d2, insert d3
        //    created_only_audit: update a1 -> updated_label (created_at unchanged!), delete a2
        fixture.updateRow(
            "public",
            "catalog_dataset",
            "id",
            "d1",
            Map.of("name", "dataset_v2", "last_modified_date", Timestamp.from(t2))
        );
        fixture.deleteRow("public", "catalog_dataset", "id", "d2");
        fixture.addRow(
            "public",
            "catalog_dataset",
            row("id", "d3", "name", "dataset_new", "last_modified_date", Timestamp.from(t2))
        );
        fixture.updateRow("public", "created_only_audit", "id", "a1", Map.of("label", "updated_label"));
        fixture.deleteRow("public", "created_only_audit", "id", "a2");

        // 3. Incremental snapshot
        BackupCommandExecutor.BackupExecutionResult incRes = executor.execute(
            new BackupCommandExecutor.BackupExecutionRequest(
                planId,
                "platform_pg",
                "INCREMENTAL",
                "FULL_DB",
                tempDir.resolve("inc.bak"),
                30,
                60,
                baseRunId,
                baseRes.producedArtifactPath().toAbsolutePath().toString(),
                baseSha,
                t1
            )
        );
        assertThat(incRes.succeededProcess()).isTrue();

        JsonNode incJson = readGzipJson(incRes.producedArtifactPath());
        JsonNode dsNode = findTableNode(incJson, "catalog_dataset");
        assertThat(dsNode.path("filterMode").asText()).isEqualTo("INCREMENTAL");
        assertThat(dsNode.path("primaryKeyColumn").asText()).isEqualTo("id");
        assertThat(readStringArray(dsNode.path("activePrimaryKeys"))).containsExactlyInAnyOrder("d1", "d3");
        assertThat(dsNode.path("rows")).hasSize(2);

        JsonNode auditNode = findTableNode(incJson, "created_only_audit");
        assertThat(auditNode.path("filterMode").asText()).isEqualTo("FULL_FALLBACK");
        assertThat(auditNode.path("primaryKeyColumn").asText()).isEqualTo("id");
        assertThat(readStringArray(auditNode.path("activePrimaryKeys"))).containsExactly("a1");
        assertThat(auditNode.path("rows")).hasSize(1);

        // 4. Replay full + incremental chain into isolated restore schema
        String incSha = JdbcBackupSnapshotExecutor.computeFileSha256(incRes.producedArtifactPath());
        SecurityBackupRun baseRun = buildRun(baseRunId, plan, baseRes.producedArtifactPath(), baseSha);
        SecurityBackupRun incRun = buildRun(UUID.randomUUID(), plan, incRes.producedArtifactPath(), incSha);

        Map<String, Object> report = executor.verifyAndRestore(incRun, List.of(baseRun, incRun), false, "dts_restore_drill_gap16");
        assertThat(report.get("verified")).isEqualTo(Boolean.TRUE);
        assertThat(report.get("restored")).isEqualTo(Boolean.TRUE);
        assertThat(report.get("isolatedSchema")).isEqualTo("dts_restore_drill_gap16");
        assertThat(report.get("replayedTables")).isEqualTo(2);
        assertThat(((Number) report.get("replayedRows")).longValue()).isEqualTo(7L);
        assertThat(((Number) report.get("deletedRowsReplayed")).longValue()).isEqualTo(2L);
        assertThat(report.get("chainDepth")).isEqualTo(2);
        assertThat(report.get("checksum")).isEqualTo(incSha);

        // Verify exact state inside isolated schema
        List<Map<String, Object>> restoredDsRows = fixture.getRows("dts_restore_drill_gap16", "catalog_dataset");
        assertThat(restoredDsRows).hasSize(2);
        assertThat(restoredDsRows)
            .extracting(r -> r.get("id") + ":" + r.get("name"))
            .containsExactlyInAnyOrder("d1:dataset_v2", "d3:dataset_new");

        List<Map<String, Object>> restoredAuditRows = fixture.getRows("dts_restore_drill_gap16", "created_only_audit");
        assertThat(restoredAuditRows).hasSize(1);
        assertThat(restoredAuditRows.get(0).get("id")).isEqualTo("a1");
        assertThat(restoredAuditRows.get(0).get("label")).isEqualTo("updated_label");
    }

    @Test
    void incrementalForcesFullFallbackForCompositePkAndNoPkTablesWithTimestampAndReplaysDeletesUpdatesWithoutDuplicates(
        @TempDir Path tempDir
    ) throws Exception {
        Instant t0 = Instant.parse("2026-12-01T00:00:00Z");
        Instant t1 = Instant.parse("2026-12-01T02:00:00Z");
        Instant t2 = Instant.parse("2026-12-01T04:00:00Z");

        InMemoryJdbcFixture fixture = new InMemoryJdbcFixture();
        fixture.addTableWithCompositePk(
            "public",
            "order_line_items",
            List.of("tenant_id", "line_id"),
            List.of(
                col("tenant_id", "varchar", Types.VARCHAR),
                col("line_id", "varchar", Types.VARCHAR),
                col("qty", "varchar", Types.VARCHAR),
                col("last_modified_date", "timestamptz", Types.TIMESTAMP)
            ),
            List.of(
                row("tenant_id", "t1", "line_id", "l1", "qty", "10", "last_modified_date", Timestamp.from(t0)),
                row("tenant_id", "t1", "line_id", "l2", "qty", "20", "last_modified_date", Timestamp.from(t0))
            )
        );
        fixture.addTable(
            "public",
            "no_pk_events",
            List.of(
                col("event_code", "varchar", Types.VARCHAR),
                col("payload", "varchar", Types.VARCHAR),
                col("last_modified_date", "timestamptz", Types.TIMESTAMP)
            ),
            List.of(
                row("event_code", "e1", "payload", "v1", "last_modified_date", Timestamp.from(t0)),
                row("event_code", "e2", "payload", "remove_me", "last_modified_date", Timestamp.from(t0))
            )
        );

        JdbcBackupSnapshotExecutor executor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            1000
        );

        UUID planId = UUID.randomUUID();
        SecurityBackupPlan plan = new SecurityBackupPlan();
        plan.setId(planId);
        plan.setTargetKey("platform_pg");
        plan.setTitle("复合主键与无主键降级演练");

        BackupCommandExecutor.BackupExecutionResult baseRes = executor.execute(
            new BackupCommandExecutor.BackupExecutionRequest(
                planId,
                "platform_pg",
                "INCREMENTAL",
                "FULL_DB",
                tempDir.resolve("base-composite.bak"),
                30,
                60
            )
        );
        assertThat(baseRes.succeededProcess()).isTrue();
        String baseSha = JdbcBackupSnapshotExecutor.computeFileSha256(baseRes.producedArtifactPath());
        UUID baseRunId = UUID.randomUUID();

        // Mutate both tables: update, delete, insert
        fixture.updateRow("public", "order_line_items", "line_id", "l1", Map.of("qty", "15", "last_modified_date", Timestamp.from(t2)));
        fixture.deleteRow("public", "order_line_items", "line_id", "l2");
        fixture.addRow(
            "public",
            "order_line_items",
            row("tenant_id", "t1", "line_id", "l3", "qty", "30", "last_modified_date", Timestamp.from(t2))
        );
        fixture.updateRow("public", "no_pk_events", "event_code", "e1", Map.of("payload", "v2", "last_modified_date", Timestamp.from(t2)));
        fixture.deleteRow("public", "no_pk_events", "event_code", "e2");
        fixture.addRow(
            "public",
            "no_pk_events",
            row("event_code", "e3", "payload", "added", "last_modified_date", Timestamp.from(t2))
        );

        BackupCommandExecutor.BackupExecutionResult incRes = executor.execute(
            new BackupCommandExecutor.BackupExecutionRequest(
                planId,
                "platform_pg",
                "INCREMENTAL",
                "FULL_DB",
                tempDir.resolve("inc-composite.bak"),
                30,
                60,
                baseRunId,
                baseRes.producedArtifactPath().toAbsolutePath().toString(),
                baseSha,
                t1
            )
        );
        assertThat(incRes.succeededProcess()).isTrue();

        JsonNode incJson = readGzipJson(incRes.producedArtifactPath());
        JsonNode compositeNode = findTableNode(incJson, "order_line_items");
        assertThat(compositeNode).isNotNull();
        assertThat(compositeNode.path("filterMode").asText()).isEqualTo("FULL_FALLBACK");
        assertThat(compositeNode.path("primaryKeyColumn").isNull()).isTrue();
        assertThat(compositeNode.path("incrementalColumn").isNull()).isTrue();
        assertThat(compositeNode.path("rows")).hasSize(2);

        JsonNode noPkNode = findTableNode(incJson, "no_pk_events");
        assertThat(noPkNode).isNotNull();
        assertThat(noPkNode.path("filterMode").asText()).isEqualTo("FULL_FALLBACK");
        assertThat(noPkNode.path("primaryKeyColumn").isNull()).isTrue();
        assertThat(noPkNode.path("incrementalColumn").isNull()).isTrue();
        assertThat(noPkNode.path("rows")).hasSize(2);

        String incSha = JdbcBackupSnapshotExecutor.computeFileSha256(incRes.producedArtifactPath());
        SecurityBackupRun baseRun = buildRun(baseRunId, plan, baseRes.producedArtifactPath(), baseSha);
        SecurityBackupRun incRun = buildRun(UUID.randomUUID(), plan, incRes.producedArtifactPath(), incSha);

        Map<String, Object> report = executor.verifyAndRestore(incRun, List.of(baseRun, incRun), false, "dts_restore_drill_t041");
        assertThat(report.get("verified")).isEqualTo(Boolean.TRUE);
        assertThat(report.get("restored")).isEqualTo(Boolean.TRUE);

        List<Map<String, Object>> restoredComposite = fixture.getRows("dts_restore_drill_t041", "order_line_items");
        assertThat(restoredComposite).hasSize(2);
        assertThat(restoredComposite)
            .extracting(r -> r.get("tenant_id") + ":" + r.get("line_id") + ":" + r.get("qty"))
            .containsExactlyInAnyOrder("t1:l1:15", "t1:l3:30");

        List<Map<String, Object>> restoredNoPk = fixture.getRows("dts_restore_drill_t041", "no_pk_events");
        assertThat(restoredNoPk).hasSize(2);
        assertThat(restoredNoPk)
            .extracting(r -> r.get("event_code") + ":" + r.get("payload"))
            .containsExactlyInAnyOrder("e1:v2", "e3:added");
    }

    @Test
    void verifyAndRestoreRejectsProductionOrInvalidTargetSchemas(@TempDir Path tempDir) throws Exception {
        Path externalFile = tempDir.resolve("backup.tar");
        Files.writeString(externalFile, "BINARY-ARCHIVE", StandardCharsets.UTF_8);
        String sha = JdbcBackupSnapshotExecutor.computeFileSha256(externalFile);
        SecurityBackupRun run = buildRun(UUID.randomUUID(), null, externalFile, sha);
        JdbcBackupSnapshotExecutor executor = new JdbcBackupSnapshotExecutor(null, objectMapper);

        assertThatThrownBy(() -> executor.verifyAndRestore(run, List.of(run), false, "public"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("禁止");
        assertThatThrownBy(() -> executor.verifyAndRestore(run, List.of(run), false, "pg_catalog"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> executor.verifyAndRestore(run, List.of(run), false, "information_schema"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> executor.verifyAndRestore(run, List.of(run), false, "Invalid-Schema!"))
            .isInstanceOf(IllegalArgumentException.class);

        // External non-pg_dump archive CLI guidance matches real bin/dts-backup --restore flags
        Map<String, Object> report = executor.verifyAndRestore(run, List.of(run), false);
        assertThat(report.get("verified")).isEqualTo(Boolean.TRUE);
        assertThat(report.get("restored")).isEqualTo(Boolean.FALSE);
        assertThat(String.valueOf(report.get("restoreCommand")))
            .contains("bin/dts-backup --restore")
            .contains("--target-dir");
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

    private JsonNode findTableNode(JsonNode snapshot, String tableName) {
        for (JsonNode t : snapshot.path("tables")) {
            if (tableName.equalsIgnoreCase(t.path("table").asText())) {
                return t;
            }
        }
        return null;
    }

    private List<String> readStringArray(JsonNode arr) {
        List<String> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode item : arr) {
                out.add(item.asText());
            }
        }
        return out;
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
        private static final Pattern SELECT_SINGLE_COL_PATTERN = Pattern.compile("^SELECT\\s+\"([^\"]+)\"\\s+FROM\\s+\"([^\"]+)\"\\.\"([^\"]+)\"");
        private static final Pattern WHERE_COL_PATTERN = Pattern.compile("WHERE\\s+\"([^\"]+)\"\\s*>=");
        private static final Pattern CREATE_SCHEMA_PATTERN = Pattern.compile("(?i)^CREATE\\s+SCHEMA\\s+IF\\s+NOT\\s+EXISTS\\s+\"([^\"]+)\"");
        private static final Pattern DROP_TABLE_PATTERN = Pattern.compile("(?i)^DROP\\s+TABLE\\s+IF\\s+EXISTS\\s+\"([^\"]+)\"\\.\"([^\"]+)\"");
        private static final Pattern CREATE_TABLE_PATTERN = Pattern.compile("(?i)^CREATE\\s+TABLE\\s+\"([^\"]+)\"\\.\"([^\"]+)\"\\s*\\((.+)\\)$");
        private static final Pattern TRUNCATE_PATTERN = Pattern.compile("(?i)^TRUNCATE\\s+TABLE\\s+\"([^\"]+)\"\\.\"([^\"]+)\"");
        private static final Pattern INSERT_PATTERN = Pattern.compile(
            "(?i)^INSERT\\s+INTO\\s+\"([^\"]+)\"\\.\"([^\"]+)\"\\s*\\(([^)]+)\\)\\s*VALUES\\s*\\(([^)]+)\\)(.*)$"
        );
        private static final Pattern ON_CONFLICT_PATTERN = Pattern.compile("(?i)ON\\s+CONFLICT\\s*\\(\"([^\"]+)\"\\)\\s+DO\\s+(UPDATE|NOTHING)");
        private static final Pattern DELETE_PATTERN = Pattern.compile(
            "(?i)^DELETE\\s+FROM\\s+\"([^\"]+)\"\\.\"([^\"]+)\"\\s+WHERE\\s+\"([^\"]+)\"\\s*=\\s*\\?"
        );
        private static final Pattern QUOTED_IDENT_PATTERN = Pattern.compile("\"([^\"]+)\"");

        private final List<FakeTable> tables = new ArrayList<>();
        private final Set<String> schemas = new LinkedHashSet<>(List.of("public"));

        void addTable(String schema, String table, List<FakeColumn> columns, List<Map<String, Object>> rows) {
            addTableWithPk(schema, table, null, columns, rows);
        }

        void addTableWithPk(
            String schema,
            String table,
            String primaryKeyColumn,
            List<FakeColumn> columns,
            List<Map<String, Object>> rows
        ) {
            addTableWithCompositePk(
                schema,
                table,
                primaryKeyColumn != null ? List.of(primaryKeyColumn) : List.of(),
                columns,
                rows
            );
        }

        void addTableWithCompositePk(
            String schema,
            String table,
            List<String> primaryKeyColumns,
            List<FakeColumn> columns,
            List<Map<String, Object>> rows
        ) {
            schemas.add(schema);
            List<Map<String, Object>> copiedRows = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                copiedRows.add(new LinkedHashMap<>(r));
            }
            tables.add(new FakeTable(schema, table, List.copyOf(primaryKeyColumns), new ArrayList<>(columns), copiedRows));
        }

        void addRow(String schema, String table, Map<String, Object> newRow) {
            FakeTable t = findTable(schema, table);
            if (t != null) {
                t.rows.add(new LinkedHashMap<>(newRow));
            }
        }

        void updateRow(String schema, String table, String pkCol, Object pkVal, Map<String, Object> updates) {
            FakeTable t = findTable(schema, table);
            if (t == null) return;
            for (Map<String, Object> r : t.rows) {
                if (Objects.equals(String.valueOf(r.get(pkCol)), String.valueOf(pkVal))) {
                    r.putAll(updates);
                    return;
                }
            }
        }

        void deleteRow(String schema, String table, String pkCol, Object pkVal) {
            FakeTable t = findTable(schema, table);
            if (t == null) return;
            t.rows.removeIf(r -> Objects.equals(String.valueOf(r.get(pkCol)), String.valueOf(pkVal)));
        }

        List<Map<String, Object>> getRows(String schema, String table) {
            FakeTable t = findTable(schema, table);
            return t != null ? List.copyOf(t.rows) : List.of();
        }

        private FakeTable findTable(String schema, String table) {
            for (FakeTable t : tables) {
                if (t.schema.equalsIgnoreCase(schema) && t.table.equalsIgnoreCase(table)) {
                    return t;
                }
            }
            return null;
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
            final boolean[] autoCommit = new boolean[] { true };
            return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] { Connection.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "isReadOnly" -> readOnly[0];
                    case "setReadOnly" -> {
                        readOnly[0] = Boolean.TRUE.equals(args[0]);
                        yield null;
                    }
                    case "getAutoCommit" -> autoCommit[0];
                    case "setAutoCommit" -> {
                        autoCommit[0] = Boolean.TRUE.equals(args[0]);
                        yield null;
                    }
                    case "commit", "rollback", "close" -> null;
                    case "getMetaData" -> createMetaData();
                    case "prepareStatement" -> createPreparedStatement(String.valueOf(args[0]));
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
                    case "getPrimaryKeys" -> {
                        String schema = args[1] != null ? String.valueOf(args[1]) : null;
                        String table = args[2] != null ? String.valueOf(args[2]) : null;
                        List<FakeColumn> metaCols = List.of(col("COLUMN_NAME", "varchar", Types.VARCHAR));
                        List<Map<String, Object>> rows = new ArrayList<>();
                        for (FakeTable t : tables) {
                            if (
                                !t.primaryKeyColumns.isEmpty() &&
                                (schema == null || schema.equalsIgnoreCase(t.schema)) &&
                                (table == null || table.equalsIgnoreCase(t.table))
                            ) {
                                for (String pkCol : t.primaryKeyColumns) {
                                    rows.add(row("COLUMN_NAME", pkCol));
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
                    case "setTimestamp", "setInt", "setLong", "setDouble", "setBoolean", "setBigDecimal", "setString", "setObject" -> {
                        params.put((Integer) args[0], args[1]);
                        yield null;
                    }
                    case "setNull" -> {
                        params.put((Integer) args[0], null);
                        yield null;
                    }
                    case "setFetchSize", "setMaxRows", "close" -> null;
                    case "execute" -> {
                        executeUpdateOrDdl(sql, params);
                        yield false;
                    }
                    case "executeUpdate" -> executeUpdateOrDdl(sql, params);
                    case "executeQuery" -> executeQuery(sql, params);
                    default -> defaultValue(method.getReturnType());
                }
            );
        }

        private int executeUpdateOrDdl(String sql, Map<Integer, Object> params) {
            String trimmed = sql.trim();

            Matcher csm = CREATE_SCHEMA_PATTERN.matcher(trimmed);
            if (csm.find()) {
                schemas.add(csm.group(1));
                return 0;
            }

            Matcher dtm = DROP_TABLE_PATTERN.matcher(trimmed);
            if (dtm.find()) {
                String schema = dtm.group(1);
                String table = dtm.group(2);
                tables.removeIf(t -> t.schema.equalsIgnoreCase(schema) && t.table.equalsIgnoreCase(table));
                return 0;
            }

            Matcher ctm = CREATE_TABLE_PATTERN.matcher(trimmed);
            if (ctm.find()) {
                String schema = ctm.group(1);
                String table = ctm.group(2);
                String body = ctm.group(3);
                List<FakeColumn> cols = new ArrayList<>();
                String pkCol = null;
                for (String part : body.split(",")) {
                    String p = part.trim();
                    if (p.toUpperCase(Locale.ROOT).startsWith("PRIMARY KEY")) {
                        Matcher pm = QUOTED_IDENT_PATTERN.matcher(p);
                        if (pm.find()) {
                            pkCol = pm.group(1);
                        }
                    } else {
                        Matcher cm = QUOTED_IDENT_PATTERN.matcher(p);
                        if (cm.find()) {
                            String colName = cm.group(1);
                            String typeToken = p.substring(cm.end()).trim();
                            cols.add(new FakeColumn(colName, typeToken.isEmpty() ? "text" : typeToken.toLowerCase(Locale.ROOT), Types.VARCHAR));
                        }
                    }
                }
                tables.removeIf(t -> t.schema.equalsIgnoreCase(schema) && t.table.equalsIgnoreCase(table));
                tables.add(new FakeTable(schema, table, pkCol != null ? List.of(pkCol) : List.of(), cols, new ArrayList<>()));
                return 0;
            }

            Matcher trm = TRUNCATE_PATTERN.matcher(trimmed);
            if (trm.find()) {
                FakeTable target = findTable(trm.group(1), trm.group(2));
                if (target != null) {
                    target.rows.clear();
                }
                return 0;
            }

            Matcher im = INSERT_PATTERN.matcher(trimmed);
            if (im.find()) {
                String schema = im.group(1);
                String table = im.group(2);
                String colsList = im.group(3);
                String tail = im.group(5);
                FakeTable target = findTable(schema, table);
                if (target == null) {
                    throw new IllegalStateException("Table not found: " + schema + "." + table);
                }
                List<String> colNames = new ArrayList<>();
                Matcher cm = QUOTED_IDENT_PATTERN.matcher(colsList);
                while (cm.find()) {
                    colNames.add(cm.group(1));
                }
                Map<String, Object> newRow = new LinkedHashMap<>();
                for (int i = 0; i < colNames.size(); i++) {
                    newRow.put(colNames.get(i), params.get(i + 1));
                }
                Matcher ocm = ON_CONFLICT_PATTERN.matcher(tail);
                if (ocm.find()) {
                    String pkCol = ocm.group(1);
                    String action = ocm.group(2);
                    Object pkVal = newRow.get(pkCol);
                    for (int idx = 0; idx < target.rows.size(); idx++) {
                        Map<String, Object> existing = target.rows.get(idx);
                        if (Objects.equals(String.valueOf(existing.get(pkCol)), String.valueOf(pkVal))) {
                            if ("UPDATE".equalsIgnoreCase(action)) {
                                target.rows.set(idx, newRow);
                            }
                            return 1;
                        }
                    }
                }
                target.rows.add(newRow);
                return 1;
            }

            Matcher dm = DELETE_PATTERN.matcher(trimmed);
            if (dm.find()) {
                String schema = dm.group(1);
                String table = dm.group(2);
                String pkCol = dm.group(3);
                FakeTable target = findTable(schema, table);
                if (target == null) {
                    return 0;
                }
                Object targetVal = params.get(1);
                int before = target.rows.size();
                target.rows.removeIf(r -> Objects.equals(String.valueOf(r.get(pkCol)), String.valueOf(targetVal)));
                return before - target.rows.size();
            }
            return 0;
        }

        private ResultSet executeQuery(String sql, Map<Integer, Object> params) {
            Matcher singleCol = SELECT_SINGLE_COL_PATTERN.matcher(sql.trim());
            if (singleCol.find()) {
                String colName = singleCol.group(1);
                String schema = singleCol.group(2);
                String table = singleCol.group(3);
                FakeTable target = findTable(schema, table);
                if (target == null) {
                    return createResultSet(List.of(), List.of());
                }
                List<Map<String, Object>> projected = new ArrayList<>();
                for (Map<String, Object> r : target.rows) {
                    Map<String, Object> one = new LinkedHashMap<>();
                    one.put(colName, r.get(colName));
                    projected.add(one);
                }
                Object limitParam = params.get(1);
                if (limitParam instanceof Integer lim && lim >= 0 && projected.size() > lim) {
                    projected = projected.subList(0, lim);
                }
                return createResultSet(List.of(col(colName, "varchar", Types.VARCHAR)), projected);
            }

            Matcher fm = FROM_PATTERN.matcher(sql);
            if (!fm.find()) {
                return createResultSet(List.of(), List.of());
            }
            String schema = fm.group(1);
            String table = fm.group(2);
            FakeTable target = findTable(schema, table);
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

        private record FakeTable(
            String schema,
            String table,
            List<String> primaryKeyColumns,
            List<FakeColumn> columns,
            List<Map<String, Object>> rows
        ) {}
    }
}
