package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.web.rest.IngestionMaintenanceResource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

class IngestionRunArtifactRetentionServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    @TempDir
    Path uploadsDir;

    private IngestionExecutionRepository executionRepository;
    private IngestionTaskRepository taskRepository;
    private IngestionRuntimeArtifactService runtimeArtifactService;
    private AuditService auditService;
    private SimpleMeterRegistry meterRegistry;
    private IngestionRunArtifactRetentionService service;

    @BeforeEach
    void setUp() {
        executionRepository = mock(IngestionExecutionRepository.class);
        taskRepository = mock(IngestionTaskRepository.class);
        runtimeArtifactService = mock(IngestionRuntimeArtifactService.class);
        auditService = mock(AuditService.class);
        meterRegistry = new SimpleMeterRegistry();
        service = new IngestionRunArtifactRetentionService(
            executionRepository,
            taskRepository,
            runtimeArtifactService,
            () -> uploadsDir,
            auditService,
            meterRegistry,
            Clock.fixed(NOW, ZoneOffset.UTC),
            30,
            true,
            100,
            500
        );
    }

    @Test
    void dryRunReportsExpiredArtifactsAndUploadsWithoutDeletingAnything() throws Exception {
        Path expiredOrphan = writeAgedFile("orphan-001_old.xlsx.enc", "old-upload-bytes", 45);
        Path recentOrphan = writeAgedFile("orphan-002_fresh.xlsx.enc", "fresh-upload", 5);
        Path activeTaskFile = writeAgedFile("active-file-99_budget.xlsx.enc", "active-task-file", 60);

        IngestionTask activeTask = new IngestionTask();
        activeTask.setId(10L);
        activeTask.setStatus("active");
        activeTask.setSourceConfig(MAPPER.readTree("{\"_fileId\":\"active-file-99\"}"));
        when(taskRepository.findAll()).thenReturn(List.of(activeTask));
        when(executionRepository.findByStatusesIgnoreCase(any())).thenReturn(List.of());

        var execCandidate = candidate(10L, 200L);
        when(executionRepository.findArtifactCandidates(eq(0L), eq(NOW.minus(30, ChronoUnit.DAYS)), any()))
            .thenReturn(List.of(execCandidate));
        when(runtimeArtifactService.preview(10L, 200L)).thenReturn(
            new IngestionRuntimeArtifactService.Preview(
                200L,
                "a".repeat(64),
                true,
                null,
                NOW.minus(10, ChronoUnit.DAYS),
                null,
                List.of(new IngestionRuntimeArtifactService.FilePreview("job", "exec-200.json", 512L, "b".repeat(64), true))
            )
        );

        IngestionRunArtifactRetentionService.CleanupReport report = service.cleanupExpiredArtifacts(true);

        assertThat(report.dryRun()).isTrue();
        assertThat(report.retentionDays()).isEqualTo(30);
        assertThat(report.executionsScanned()).isEqualTo(1);
        assertThat(report.executionsEligible()).isEqualTo(1);
        assertThat(report.executionsCleaned()).isZero();
        assertThat(report.uploadFilesScanned()).isEqualTo(3);
        assertThat(report.uploadFilesEligible()).isEqualTo(1);
        assertThat(report.uploadFilesDeleted()).isZero();
        assertThat(report.uploadFilesSkippedProtected()).isEqualTo(1);
        assertThat(report.uploadFilesSkippedWithinRetention()).isEqualTo(1);
        assertThat(report.totalFilesDeleted()).isZero();
        assertThat(report.reclaimedBytes()).isEqualTo(512L + Files.size(expiredOrphan));
        assertThat(report.candidateFiles())
            .extracting(IngestionRunArtifactRetentionService.ArtifactCandidateSummary::name)
            .containsExactly("exec-200.json", "orphan-001_old.xlsx.enc");

        // Dry run must NOT delete any file or invoke cleanup/audit
        assertThat(expiredOrphan).exists();
        assertThat(recentOrphan).exists();
        assertThat(activeTaskFile).exists();
        verify(runtimeArtifactService, never()).cleanup(any(Long.class), any(Long.class), any());
        verify(auditService, never()).auditAction(any(), any(), any(), any());
    }

    @Test
    void actualCleanupDeletesOnlyExpiredUnreferencedFilesAndNeverTouchesActiveOrRunningTaskFiles() throws Exception {
        Path expiredOrphan = writeAgedFile("orphan-old_data.csv", "expired-csv-content", 40);
        Path runningTaskUpload = writeAgedFile("running-file-7_stream.xlsx.enc", "running-content", 90);
        Path deletedTaskUpload = writeAgedFile("deleted-task-file_old.xlsx.enc", "deleted-task-content", 45);
        Path symlinkFile = uploadsDir.resolve("link-old.csv");
        Files.createSymbolicLink(symlinkFile, runningTaskUpload);

        IngestionTask deletedTask = new IngestionTask();
        deletedTask.setId(11L);
        deletedTask.setStatus("deleted");
        deletedTask.setSourceConfig(MAPPER.readTree("{\"_fileId\":\"deleted-task-file\"}"));
        when(taskRepository.findAll()).thenReturn(List.of(deletedTask));

        // Even if a task was marked deleted, an in-flight running execution referencing a file protects it!
        IngestionTask runningTask = new IngestionTask();
        runningTask.setId(12L);
        runningTask.setStatus("deleted");
        runningTask.setSourceConfig(MAPPER.readTree("{\"_fileId\":\"running-file-7\"}"));
        IngestionExecution runningExec = new IngestionExecution();
        runningExec.setId(301L);
        runningExec.setStatus("running");
        runningExec.setTask(runningTask);
        when(executionRepository.findByStatusesIgnoreCase(any())).thenReturn(List.of(runningExec));

        var execEligible = candidate(12L, 302L);
        var execRunningSkipped = candidate(12L, 303L);
        when(executionRepository.findArtifactCandidates(eq(0L), eq(NOW.minus(30, ChronoUnit.DAYS)), any()))
            .thenReturn(List.of(execEligible, execRunningSkipped));
        when(runtimeArtifactService.preview(12L, 302L)).thenReturn(
            new IngestionRuntimeArtifactService.Preview(
                302L,
                "c".repeat(64),
                true,
                null,
                NOW.minus(5, ChronoUnit.DAYS),
                null,
                List.of(new IngestionRuntimeArtifactService.FilePreview("job", "exec-302.json", 256L, "d".repeat(64), true))
            )
        );
        when(runtimeArtifactService.preview(12L, 303L)).thenReturn(
            new IngestionRuntimeArtifactService.Preview(
                303L,
                "e".repeat(64),
                false,
                "运行尚未结束，或取消/提交仍待确认",
                null,
                null,
                List.of()
            )
        );

        IngestionRunArtifactRetentionService.CleanupReport report = service.cleanupExpiredArtifacts(false);

        assertThat(report.dryRun()).isFalse();
        assertThat(report.executionsCleaned()).isEqualTo(1);
        assertThat(report.executionsSkipped()).isEqualTo(1);
        assertThat(report.uploadFilesDeleted()).isEqualTo(2);
        assertThat(report.uploadFilesSkippedProtected()).isEqualTo(2); // runningTaskUpload + symlink
        assertThat(report.totalFilesDeleted()).isEqualTo(3);

        assertThat(expiredOrphan).doesNotExist();
        assertThat(deletedTaskUpload).doesNotExist();
        assertThat(runningTaskUpload).exists();
        assertThat(Files.isSymbolicLink(symlinkFile)).isTrue();

        verify(runtimeArtifactService).cleanup(12L, 302L, "c".repeat(64));
        verify(runtimeArtifactService, never()).cleanup(eq(12L), eq(303L), any());
        verify(auditService).auditAction(eq("INGESTION_ARTIFACT_RETENTION_CLEANUP"), any(), eq("ingestion-maintenance"), any());
        assertThat(meterRegistry.counter("dts.ingestion.retention.deleted").count()).isEqualTo(3.0);
    }

    @Test
    void maintenanceResourceSupportsDryRunAndRejectsInvalidRetentionDays() {
        when(taskRepository.findAll()).thenReturn(List.of());
        when(executionRepository.findByStatusesIgnoreCase(any())).thenReturn(List.of());
        when(executionRepository.findArtifactCandidates(eq(0L), any(), any())).thenReturn(List.of());

        IngestionMaintenanceResource resource = new IngestionMaintenanceResource(service);
        var ok = resource.cleanupExpiredArtifacts(true, 14);
        assertThat(ok.getBody()).isNotNull();
        assertThat(ok.getBody().getData().dryRun()).isTrue();
        assertThat(ok.getBody().getData().retentionDays()).isEqualTo(14);

        assertThatThrownBy(() -> resource.cleanupExpiredArtifacts(true, 0))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("ARTIFACT_RETENTION_INVALID");
    }

    private Path writeAgedFile(String name, String content, long ageDays) throws Exception {
        Path file = uploadsDir.resolve(name);
        Files.writeString(file, content);
        Files.setLastModifiedTime(file, FileTime.from(NOW.minus(ageDays, ChronoUnit.DAYS)));
        return file;
    }

    private static IngestionExecutionRepository.ArtifactCandidate candidate(long taskId, long executionId) {
        return new IngestionExecutionRepository.ArtifactCandidate() {
            @Override
            public Long getId() {
                return executionId;
            }

            @Override
            public Long getTaskId() {
                return taskId;
            }
        };
    }
}
