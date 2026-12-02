package com.yuzhi.dts.platform.service.security.backup;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import com.yuzhi.dts.platform.repository.security.SecurityBackupPlanRepository;
import com.yuzhi.dts.platform.repository.security.SecurityBackupRunRepository;
import com.yuzhi.dts.platform.repository.security.SecurityDisasterRecoveryDrillRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
        when(runRepo.save(any())).thenAnswer(inv -> {
            SecurityBackupRun r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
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
