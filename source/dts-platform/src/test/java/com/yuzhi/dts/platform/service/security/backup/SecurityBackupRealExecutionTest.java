package com.yuzhi.dts.platform.service.security.backup;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import com.yuzhi.dts.platform.domain.security.SecurityDisasterRecoveryDrill;
import com.yuzhi.dts.platform.repository.security.SecurityBackupPlanRepository;
import com.yuzhi.dts.platform.repository.security.SecurityBackupRunRepository;
import com.yuzhi.dts.platform.repository.security.SecurityDisasterRecoveryDrillRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class SecurityBackupRealExecutionTest {

    private SecurityBackupPlanRepository planRepo;
    private SecurityBackupRunRepository runRepo;
    private SecurityDisasterRecoveryDrillRepository drillRepo;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        planRepo = mock(SecurityBackupPlanRepository.class);
        runRepo = mock(SecurityBackupRunRepository.class);
        drillRepo = mock(SecurityDisasterRecoveryDrillRepository.class);
        objectMapper = new ObjectMapper();
        when(planRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doAnswer(inv -> {
            SecurityBackupRun r = inv.getArgument(0);
            if (r != null && r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        }).when(runRepo).save(any());
        doAnswer(inv -> {
            SecurityDisasterRecoveryDrill d = inv.getArgument(0);
            if (d != null && d.getId() == null) d.setId(UUID.randomUUID());
            return d;
        }).when(drillRepo).save(any());
    }

    @Test
    void succeedsOnlyWhenCommandExitsZeroAndProducesVerifiedNonEmptyArtifactWithSha256(@TempDir Path tempDir) throws Exception {
        SecurityBackupPlan plan = plan(tempDir);
        when(planRepo.findById(plan.getId())).thenReturn(Optional.of(plan));

        byte[] dumpBytes = "PGDMP-REAL-BACKUP-PAYLOAD-2026".getBytes(StandardCharsets.UTF_8);
        String expectedSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(dumpBytes));

        BackupCommandExecutor executor = req -> {
            try {
                Files.createDirectories(req.targetArtifactPath().getParent());
                Files.write(req.targetArtifactPath(), dumpBytes);
                return new BackupCommandExecutor.BackupExecutionResult(0, false, "dump ok", "", req.targetArtifactPath(), null);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        };

        SecurityBackupService service = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, executor);
        SecurityBackupRun run = service.triggerPlan(plan.getId(), "opadmin");

        assertThat(run.getResult()).isEqualTo("SUCCESS");
        assertThat(plan.getLastResult()).isEqualTo("SUCCESS");
        assertThat(run.getArtifactUri()).isNotBlank();
        assertThat(Files.exists(Path.of(run.getArtifactUri()))).isTrue();

        Map<String, Object> details = objectMapper.readValue(run.getDetailsJson(), new TypeReference<>() {});
        assertThat(details.get("exitCode")).isEqualTo(0);
        assertThat(((Number) details.get("artifactSizeBytes")).longValue()).isEqualTo(dumpBytes.length);
        assertThat(details.get("sha256")).isEqualTo(expectedSha);
    }

    @Test
    void recordsFailedWhenCommandReturnsNonZeroOrTimesOut(@TempDir Path tempDir) throws Exception {
        SecurityBackupPlan plan = plan(tempDir);
        when(planRepo.findById(plan.getId())).thenReturn(Optional.of(plan));

        // Non-zero exit code
        BackupCommandExecutor nonZeroExec = req ->
            new BackupCommandExecutor.BackupExecutionResult(2, false, "", "pg_dump: connection refused", req.targetArtifactPath(), "pg_dump failed");
        SecurityBackupService nonZeroSvc = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, nonZeroExec);
        SecurityBackupRun failedRun = nonZeroSvc.triggerPlan(plan.getId(), "opadmin");

        assertThat(failedRun.getResult()).isEqualTo("FAILED");
        assertThat(plan.getLastResult()).isEqualTo("FAILED");
        assertThat(failedRun.getArtifactUri()).isNull();
        assertThat(failedRun.getSummary()).contains("pg_dump failed");

        // Timeout
        BackupCommandExecutor timeoutExec = req ->
            new BackupCommandExecutor.BackupExecutionResult(-1, true, "", "", req.targetArtifactPath(), "命令超时");
        SecurityBackupService timeoutSvc = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, timeoutExec);
        SecurityBackupRun timeoutRun = timeoutSvc.triggerPlan(plan.getId(), "scheduler");

        assertThat(timeoutRun.getResult()).isEqualTo("FAILED");
        assertThat(timeoutRun.getArtifactUri()).isNull();
        assertThat(timeoutRun.getSummary()).contains("超时");
    }

    @Test
    void recordsFailedWhenExitCodeIsZeroButArtifactMissingOrEmpty(@TempDir Path tempDir) {
        SecurityBackupPlan plan = plan(tempDir);
        when(planRepo.findById(plan.getId())).thenReturn(Optional.of(plan));

        // Exit 0 without producing any file -> MUST NOT forge SUCCESS
        BackupCommandExecutor missingFileExec = req ->
            new BackupCommandExecutor.BackupExecutionResult(0, false, "pretend ok", "", req.targetArtifactPath(), null);
        SecurityBackupService missingSvc = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, missingFileExec);
        SecurityBackupRun missingRun = missingSvc.triggerPlan(plan.getId(), "opadmin");
        assertThat(missingRun.getResult()).isEqualTo("FAILED");
        assertThat(missingRun.getArtifactUri()).isNull();
        assertThat(missingRun.getSummary()).contains("未产出有效备份文件");

        // Exit 0 with 0-byte empty file -> MUST NOT forge SUCCESS
        BackupCommandExecutor emptyFileExec = req -> {
            try {
                Files.createDirectories(req.targetArtifactPath().getParent());
                Files.write(req.targetArtifactPath(), new byte[0]);
                return new BackupCommandExecutor.BackupExecutionResult(0, false, "wrote empty", "", req.targetArtifactPath(), null);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        };
        SecurityBackupService emptySvc = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, emptyFileExec);
        SecurityBackupRun emptyRun = emptySvc.triggerPlan(plan.getId(), "opadmin");
        assertThat(emptyRun.getResult()).isEqualTo("FAILED");
        assertThat(emptyRun.getArtifactUri()).isNull();
        assertThat(emptyRun.getSummary()).contains("为空");
    }

    @Test
    void defaultExecutorFailsOnMissingBinaryAndSucceedsWithRealBackupScript(@TempDir Path tempDir) throws Exception {
        SecurityBackupPlan plan = plan(tempDir);
        when(planRepo.findById(plan.getId())).thenReturn(Optional.of(plan));

        // 1. Missing binary -> FAILED
        DefaultBackupCommandExecutor missingBinaryExec = new DefaultBackupCommandExecutor("/nonexistent/dts-backup-not-found", 10);
        SecurityBackupService missingSvc = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, missingBinaryExec);
        SecurityBackupRun failed = missingSvc.triggerPlan(plan.getId(), "opadmin");
        assertThat(failed.getResult()).isEqualTo("FAILED");
        assertThat(failed.getSummary()).contains("不存在");

        // 2. Real executable shell script writing non-empty bytes to $DTS_BACKUP_OUTPUT -> SUCCESS with real SHA-256
        Path script = tempDir.resolve("mock-backup.sh");
        Files.writeString(script, "#!/usr/bin/env bash\nset -e\necho \"BACKUP-$DTS_BACKUP_TYPE-$DTS_BACKUP_TARGET\" > \"$DTS_BACKUP_OUTPUT\"\n", StandardCharsets.UTF_8);
        script.toFile().setExecutable(true);

        DefaultBackupCommandExecutor realExec = new DefaultBackupCommandExecutor(script.toAbsolutePath().toString(), 15);
        SecurityBackupService realSvc = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, realExec);
        SecurityBackupRun ok = realSvc.triggerPlan(plan.getId(), "opadmin");
        assertThat(ok.getResult()).isEqualTo("SUCCESS");
        assertThat(ok.getArtifactUri()).isNotBlank();
        assertThat(Files.readString(Path.of(ok.getArtifactUri()), StandardCharsets.UTF_8)).contains("BACKUP-FULL-platform_pg");
    }

    @Test
    void defaultExecutorDelegatesToJdbcSnapshotForFullAndIncrementalChainWithSha256AndNotes(@TempDir Path tempDir) throws Exception {
        JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture fixture = createSampleFixtureWithPk();
        JdbcBackupSnapshotExecutor jdbcExecutor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            1000
        );
        DefaultBackupCommandExecutor defaultExec = new DefaultBackupCommandExecutor("", 15, jdbcExecutor);

        SecurityBackupPlan incPlan = plan(tempDir);
        incPlan.setBackupType("INCREMENTAL");
        when(planRepo.findById(incPlan.getId())).thenReturn(Optional.of(incPlan));

        Map<UUID, SecurityBackupRun> storedRuns = new LinkedHashMap<>();
        List<SecurityBackupRun> orderedRuns = new ArrayList<>();
        doAnswer(inv -> {
            SecurityBackupRun r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
            }
            storedRuns.put(r.getId(), r);
            orderedRuns.add(0, r);
            return r;
        }).when(runRepo).save(any());
        when(runRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(storedRuns.get(inv.getArgument(0))));
        when(runRepo.findTop50ByPlanIdOrderByStartedAtDesc(incPlan.getId())).thenAnswer(inv -> List.copyOf(orderedRuns));

        SecurityBackupService service = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, defaultExec, jdbcExecutor);

        // 1. First trigger on INCREMENTAL plan with no prior SUCCESS run -> FULL_BASELINE
        SecurityBackupRun baselineRun = service.triggerPlan(incPlan.getId(), "opadmin");
        assertThat(baselineRun.getResult()).isEqualTo("SUCCESS");
        assertThat(baselineRun.getArtifactUri()).endsWith(".json.gz");
        assertThat(Files.exists(Path.of(baselineRun.getArtifactUri()))).isTrue();

        Map<String, Object> baseDetails = objectMapper.readValue(baselineRun.getDetailsJson(), new TypeReference<>() {});
        String expectedBaseSha = JdbcBackupSnapshotExecutor.computeFileSha256(Path.of(baselineRun.getArtifactUri()));
        assertThat(baseDetails.get("engine")).isEqualTo("JDBC_SNAPSHOT");
        assertThat(baseDetails.get("effectiveMode")).isEqualTo("FULL_BASELINE");
        assertThat(baseDetails.get("sha256")).isEqualTo(expectedBaseSha);
        assertThat(((Number) baseDetails.get("tableCount")).longValue()).isEqualTo(1L);
        assertThat(((Number) baseDetails.get("totalRows")).longValue()).isEqualTo(2L);
        assertThat(incPlan.getNotes()).contains("engine=JDBC_SNAPSHOT", "mode=FULL_BASELINE", "tables=1", "rows=2");

        // 2. Insert a newer row after baselineRun.finishedAt and trigger second INCREMENTAL backup
        fixture.addRow(
            "public",
            "security_sensitive_rule",
            JdbcBackupSnapshotExecutorTest.row(
                "id",
                "r3",
                "name",
                "bank_card",
                "last_modified_date",
                Timestamp.from(Instant.now().plusSeconds(60))
            )
        );

        SecurityBackupRun incRun = service.triggerPlan(incPlan.getId(), "scheduler");
        assertThat(incRun.getResult()).isEqualTo("SUCCESS");
        assertThat(incRun.getArtifactUri()).endsWith(".json.gz");
        assertThat(incRun.getArtifactUri()).isNotEqualTo(baselineRun.getArtifactUri());

        Map<String, Object> incDetails = objectMapper.readValue(incRun.getDetailsJson(), new TypeReference<>() {});
        String expectedIncSha = JdbcBackupSnapshotExecutor.computeFileSha256(Path.of(incRun.getArtifactUri()));
        assertThat(incDetails.get("effectiveMode")).isEqualTo("INCREMENTAL");
        assertThat(incDetails.get("parentRunId")).isEqualTo(baselineRun.getId().toString());
        assertThat(incDetails.get("parentChecksum")).isEqualTo(expectedBaseSha);
        assertThat(incDetails.get("sha256")).isEqualTo(expectedIncSha);
        assertThat(((Number) incDetails.get("totalRows")).longValue()).isEqualTo(1L);
        assertThat(incPlan.getNotes()).contains("mode=INCREMENTAL", "parentRunId=" + baselineRun.getId());

        // 3. Verify incremental chain end-to-end
        Map<String, Object> verifyReport = service.verifyRun(incRun.getId());
        assertThat(verifyReport.get("verified")).isEqualTo(Boolean.TRUE);
        assertThat(verifyReport.get("checksumMatched")).isEqualTo(Boolean.TRUE);
        assertThat(verifyReport.get("checksum")).isEqualTo(expectedIncSha);
        assertThat(verifyReport.get("chainDepth")).isEqualTo(2);
        assertThat(verifyReport.get("tableCount")).isEqualTo(1);
        assertThat(((Number) verifyReport.get("totalRows")).longValue()).isEqualTo(3L);
    }

    @Test
    void verifyRunRejectsTamperedArtifactAndTamperedParentChain(@TempDir Path tempDir) throws Exception {
        JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture fixture = createSampleFixtureWithPk();
        JdbcBackupSnapshotExecutor jdbcExecutor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            1000
        );
        DefaultBackupCommandExecutor defaultExec = new DefaultBackupCommandExecutor("", 15, jdbcExecutor);

        SecurityBackupPlan incPlan = plan(tempDir);
        incPlan.setBackupType("INCREMENTAL");
        when(planRepo.findById(incPlan.getId())).thenReturn(Optional.of(incPlan));

        Map<UUID, SecurityBackupRun> storedRuns = new LinkedHashMap<>();
        List<SecurityBackupRun> orderedRuns = new ArrayList<>();
        doAnswer(inv -> {
            SecurityBackupRun r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
            }
            storedRuns.put(r.getId(), r);
            orderedRuns.add(0, r);
            return r;
        }).when(runRepo).save(any());
        when(runRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(storedRuns.get(inv.getArgument(0))));
        when(runRepo.findTop50ByPlanIdOrderByStartedAtDesc(incPlan.getId())).thenAnswer(inv -> List.copyOf(orderedRuns));

        SecurityBackupService service = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, defaultExec, jdbcExecutor);
        SecurityBackupRun baseRun = service.triggerPlan(incPlan.getId(), "opadmin");
        SecurityBackupRun incRun = service.triggerPlan(incPlan.getId(), "opadmin");

        Path incArtifact = Path.of(incRun.getArtifactUri());
        byte[] originalIncBytes = Files.readAllBytes(incArtifact);

        // 1. Tamper target file -> verifyRun & restoreRun MUST reject and NOT record a drill
        Files.write(incArtifact, "TAMPERED".getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        assertThatThrownBy(() -> service.verifyRun(incRun.getId()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("校验和不一致");
        assertThatThrownBy(() -> service.restoreRun(incRun.getId(), true, "opadmin"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("校验和不一致");
        verify(drillRepo, never()).save(any());

        // 2. Restore child bytes, tamper parent file -> chain verify MUST STILL reject
        Files.write(incArtifact, originalIncBytes);
        Path baseArtifact = Path.of(baseRun.getArtifactUri());
        Files.write(baseArtifact, "PARENT-TAMPERED".getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        assertThatThrownBy(() -> service.verifyRun(incRun.getId()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("校验和不一致");
    }

    @Test
    void restoreRunDryRunSucceedsAndAutoRecordsDisasterRecoveryDrill(@TempDir Path tempDir) throws Exception {
        JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture fixture = createSampleFixture();
        JdbcBackupSnapshotExecutor jdbcExecutor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            1000
        );
        DefaultBackupCommandExecutor defaultExec = new DefaultBackupCommandExecutor("", 15, jdbcExecutor);

        SecurityBackupPlan fullPlan = plan(tempDir);
        when(planRepo.findById(fullPlan.getId())).thenReturn(Optional.of(fullPlan));

        Map<UUID, SecurityBackupRun> storedRuns = new LinkedHashMap<>();
        doAnswer(inv -> {
            SecurityBackupRun r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
            }
            storedRuns.put(r.getId(), r);
            return r;
        }).when(runRepo).save(any());
        when(runRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(storedRuns.get(inv.getArgument(0))));
        when(runRepo.findTop50ByPlanIdOrderByStartedAtDesc(fullPlan.getId())).thenAnswer(inv -> List.copyOf(storedRuns.values()));

        SecurityBackupService service = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, defaultExec, jdbcExecutor);
        SecurityBackupRun fullRun = service.triggerPlan(fullPlan.getId(), "opadmin");
        String expectedSha = JdbcBackupSnapshotExecutor.computeFileSha256(Path.of(fullRun.getArtifactUri()));

        Map<String, Object> restoreReport = service.restoreRun(fullRun.getId(), true, "secadmin");
        assertThat(restoreReport.get("verified")).isEqualTo(Boolean.TRUE);
        assertThat(restoreReport.get("dryRun")).isEqualTo(Boolean.TRUE);
        assertThat(restoreReport.get("restored")).isEqualTo(Boolean.FALSE);
        assertThat(restoreReport.get("restoreMode")).isEqualTo("VERIFY_ONLY");
        assertThat(restoreReport.get("checksumMatched")).isEqualTo(Boolean.TRUE);
        assertThat(restoreReport.get("checksum")).isEqualTo(expectedSha);
        assertThat(restoreReport.get("chainDepth")).isEqualTo(1);
        assertThat(restoreReport.get("tableCount")).isEqualTo(1);
        assertThat(((Number) restoreReport.get("totalRows")).longValue()).isEqualTo(2L);
        assertThat(restoreReport.get("drillRecorded")).isEqualTo(Boolean.TRUE);
        assertThat(restoreReport.get("drillId")).isNotNull();

        ArgumentCaptor<SecurityDisasterRecoveryDrill> drillCaptor = ArgumentCaptor.forClass(SecurityDisasterRecoveryDrill.class);
        verify(drillRepo, times(1)).save(drillCaptor.capture());
        SecurityDisasterRecoveryDrill savedDrill = drillCaptor.getValue();
        assertThat(savedDrill.getResult()).isEqualTo("SUCCESS");
        assertThat(savedDrill.getScenario()).contains("VERIFY_ONLY");
        assertThat(savedDrill.getTargetKey()).isEqualTo("platform_pg");
        assertThat(savedDrill.getEvidenceUri()).isEqualTo(fullRun.getArtifactUri());
        assertThat(savedDrill.getSummary()).contains(expectedSha, "secadmin");

        Map<String, Object> drillDetails = objectMapper.readValue(savedDrill.getDetailsJson(), new TypeReference<>() {});
        assertThat(drillDetails.get("checksum")).isEqualTo(expectedSha);
        assertThat(drillDetails.get("dryRun")).isEqualTo(Boolean.TRUE);
        assertThat(drillDetails.get("restoreMode")).isEqualTo("VERIFY_ONLY");
        assertThat(drillDetails.get("restored")).isEqualTo(Boolean.FALSE);
        assertThat(drillDetails.get("chainDepth")).isEqualTo(1);
    }

    @Test
    void restoreRunWithIsolatedTargetSchemaReplaysUpsertsAndDeletesAndRecordsIsolatedRestoreDrill(@TempDir Path tempDir) throws Exception {
        JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture fixture = createSampleFixtureWithPk();
        JdbcBackupSnapshotExecutor jdbcExecutor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            1000
        );
        DefaultBackupCommandExecutor defaultExec = new DefaultBackupCommandExecutor("", 15, jdbcExecutor);

        SecurityBackupPlan incPlan = plan(tempDir);
        incPlan.setBackupType("INCREMENTAL");
        when(planRepo.findById(incPlan.getId())).thenReturn(Optional.of(incPlan));

        Map<UUID, SecurityBackupRun> storedRuns = new LinkedHashMap<>();
        List<SecurityBackupRun> orderedRuns = new ArrayList<>();
        doAnswer(inv -> {
            SecurityBackupRun r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
            }
            storedRuns.put(r.getId(), r);
            orderedRuns.add(0, r);
            return r;
        }).when(runRepo).save(any());
        when(runRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(storedRuns.get(inv.getArgument(0))));
        when(runRepo.findTop50ByPlanIdOrderByStartedAtDesc(incPlan.getId())).thenAnswer(inv -> List.copyOf(orderedRuns));

        SecurityBackupService service = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, defaultExec, jdbcExecutor);

        // 1. Baseline snapshot (r1, r2)
        SecurityBackupRun baseRun = service.triggerPlan(incPlan.getId(), "opadmin");
        assertThat(baseRun.getResult()).isEqualTo("SUCCESS");

        // 2. Update r1, delete r2, add r3 -> trigger incremental backup
        Instant futureTs = Instant.now().plusSeconds(120);
        fixture.updateRow(
            "public",
            "security_sensitive_rule",
            "id",
            "r1",
            Map.of("name", "id_card_v2", "last_modified_date", Timestamp.from(futureTs))
        );
        fixture.deleteRow("public", "security_sensitive_rule", "id", "r2");
        fixture.addRow(
            "public",
            "security_sensitive_rule",
            JdbcBackupSnapshotExecutorTest.row(
                "id",
                "r3",
                "name",
                "bank_card",
                "last_modified_date",
                Timestamp.from(futureTs)
            )
        );
        SecurityBackupRun incRun = service.triggerPlan(incPlan.getId(), "opadmin");
        assertThat(incRun.getResult()).isEqualTo("SUCCESS");

        // 3. Execute real isolated-schema transactional restore (dryRun=false, targetSchema="dts_restore_drill_sec")
        Map<String, Object> restoreReport = service.restoreRun(incRun.getId(), false, "opadmin", "dts_restore_drill_sec");
        assertThat(restoreReport.get("verified")).isEqualTo(Boolean.TRUE);
        assertThat(restoreReport.get("restored")).isEqualTo(Boolean.TRUE);
        assertThat(restoreReport.get("dryRun")).isEqualTo(Boolean.FALSE);
        assertThat(restoreReport.get("restoreMode")).isEqualTo("ISOLATED_RESTORE");
        assertThat(restoreReport.get("isolatedSchema")).isEqualTo("dts_restore_drill_sec");
        assertThat(restoreReport.get("replayedTables")).isEqualTo(1);
        assertThat(((Number) restoreReport.get("deletedRowsReplayed")).longValue()).isEqualTo(1L);
        assertThat(restoreReport.get("chainDepth")).isEqualTo(2);

        List<Map<String, Object>> restoredRows = fixture.getRows("dts_restore_drill_sec", "security_sensitive_rule");
        assertThat(restoredRows)
            .extracting(r -> r.get("id") + ":" + r.get("name"))
            .containsExactlyInAnyOrder("r1:id_card_v2", "r3:bank_card");

        ArgumentCaptor<SecurityDisasterRecoveryDrill> drillCaptor = ArgumentCaptor.forClass(SecurityDisasterRecoveryDrill.class);
        verify(drillRepo, times(1)).save(drillCaptor.capture());
        SecurityDisasterRecoveryDrill savedDrill = drillCaptor.getValue();
        assertThat(savedDrill.getResult()).isEqualTo("SUCCESS");
        assertThat(savedDrill.getScenario()).contains("ISOLATED_RESTORE");
        assertThat(savedDrill.getSummary()).contains("dts_restore_drill_sec", "ISOLATED_RESTORE");

        Map<String, Object> drillDetails = objectMapper.readValue(savedDrill.getDetailsJson(), new TypeReference<>() {});
        assertThat(drillDetails.get("restoreMode")).isEqualTo("ISOLATED_RESTORE");
        assertThat(drillDetails.get("restored")).isEqualTo(Boolean.TRUE);
        assertThat(drillDetails.get("isolatedSchema")).isEqualTo("dts_restore_drill_sec");
        assertThat(((Number) drillDetails.get("deletedRowsReplayed")).longValue()).isEqualTo(1L);
    }

    @Test
    void incrementalPlanDegradesToFullFallbackWhenTableLacksPrimaryKey(@TempDir Path tempDir) throws Exception {
        JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture fixture = createSampleFixture();
        JdbcBackupSnapshotExecutor jdbcExecutor = new JdbcBackupSnapshotExecutor(
            fixture.dataSource(),
            objectMapper,
            tempDir.resolve("fallback").toString(),
            1000
        );
        DefaultBackupCommandExecutor defaultExec = new DefaultBackupCommandExecutor("", 15, jdbcExecutor);

        SecurityBackupPlan incPlan = plan(tempDir);
        incPlan.setBackupType("INCREMENTAL");
        when(planRepo.findById(incPlan.getId())).thenReturn(Optional.of(incPlan));

        Map<UUID, SecurityBackupRun> storedRuns = new LinkedHashMap<>();
        List<SecurityBackupRun> orderedRuns = new ArrayList<>();
        doAnswer(inv -> {
            SecurityBackupRun r = inv.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
            }
            storedRuns.put(r.getId(), r);
            orderedRuns.add(0, r);
            return r;
        }).when(runRepo).save(any());
        when(runRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(storedRuns.get(inv.getArgument(0))));
        when(runRepo.findTop50ByPlanIdOrderByStartedAtDesc(incPlan.getId())).thenAnswer(inv -> List.copyOf(orderedRuns));

        SecurityBackupService service = new SecurityBackupService(planRepo, runRepo, drillRepo, objectMapper, defaultExec, jdbcExecutor);
        SecurityBackupRun baselineRun = service.triggerPlan(incPlan.getId(), "opadmin");
        assertThat(baselineRun.getResult()).isEqualTo("SUCCESS");

        fixture.addRow(
            "public",
            "security_sensitive_rule",
            JdbcBackupSnapshotExecutorTest.row(
                "id",
                "r3",
                "name",
                "bank_card",
                "last_modified_date",
                Timestamp.from(Instant.now().plusSeconds(60))
            )
        );

        SecurityBackupRun incRun = service.triggerPlan(incPlan.getId(), "scheduler");
        assertThat(incRun.getResult()).isEqualTo("SUCCESS");
        Map<String, Object> incDetails = objectMapper.readValue(incRun.getDetailsJson(), new TypeReference<>() {});
        assertThat(((Number) incDetails.get("totalRows")).longValue()).isEqualTo(3L);

        try (GZIPInputStream gzip = new GZIPInputStream(Files.newInputStream(Path.of(incRun.getArtifactUri())))) {
            Map<String, Object> snapshot = objectMapper.readValue(gzip, new TypeReference<>() {});
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> tables = (List<Map<String, Object>>) snapshot.get("tables");
            assertThat(tables).hasSize(1);
            assertThat(tables.get(0).get("filterMode")).isEqualTo("FULL_FALLBACK");
            assertThat(tables.get(0).get("primaryKeyColumn")).isNull();
            assertThat(tables.get(0).get("incrementalColumn")).isNull();
        }
    }

    private JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture createSampleFixtureWithPk() {
        JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture fixture = new JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture();
        Instant past = Instant.now().minusSeconds(3600);
        fixture.addTableWithPk(
            "public",
            "security_sensitive_rule",
            "id",
            List.of(
                JdbcBackupSnapshotExecutorTest.col("id", "varchar", Types.VARCHAR),
                JdbcBackupSnapshotExecutorTest.col("name", "varchar", Types.VARCHAR),
                JdbcBackupSnapshotExecutorTest.col("last_modified_date", "timestamptz", Types.TIMESTAMP)
            ),
            List.of(
                JdbcBackupSnapshotExecutorTest.row("id", "r1", "name", "id_card", "last_modified_date", Timestamp.from(past)),
                JdbcBackupSnapshotExecutorTest.row(
                    "id",
                    "r2",
                    "name",
                    "mobile_phone",
                    "last_modified_date",
                    Timestamp.from(past.plusSeconds(60))
                )
            )
        );
        return fixture;
    }

    private JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture createSampleFixture() {
        JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture fixture = new JdbcBackupSnapshotExecutorTest.InMemoryJdbcFixture();
        Instant past = Instant.now().minusSeconds(3600);
        fixture.addTable(
            "public",
            "security_sensitive_rule",
            List.of(
                JdbcBackupSnapshotExecutorTest.col("id", "varchar", Types.VARCHAR),
                JdbcBackupSnapshotExecutorTest.col("name", "varchar", Types.VARCHAR),
                JdbcBackupSnapshotExecutorTest.col("last_modified_date", "timestamptz", Types.TIMESTAMP)
            ),
            List.of(
                JdbcBackupSnapshotExecutorTest.row("id", "r1", "name", "id_card", "last_modified_date", Timestamp.from(past)),
                JdbcBackupSnapshotExecutorTest.row(
                    "id",
                    "r2",
                    "name",
                    "mobile_phone",
                    "last_modified_date",
                    Timestamp.from(past.plusSeconds(60))
                )
            )
        );
        return fixture;
    }

    private SecurityBackupPlan plan(Path storageDir) {
        SecurityBackupPlan plan = new SecurityBackupPlan();
        plan.setId(UUID.randomUUID());
        plan.setTargetKey("platform_pg");
        plan.setTitle("平台主库每日全量备份");
        plan.setBackupType("FULL");
        plan.setScopeType("FULL_DB");
        plan.setStoragePath(storageDir.toAbsolutePath().toString());
        plan.setRetentionDays(14);
        plan.setEnabled(Boolean.TRUE);
        return plan;
    }
}
