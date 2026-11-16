package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.*;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class IngestionRuntimeArtifactServiceTest {
    @TempDir Path directory;
    IngestionExecutionRepository executions;
    IngestionRuntimeArtifactService service;
    IngestionExecution execution;
    Path job;
    @BeforeEach void setUp() throws Exception {
        executions=mock(IngestionExecutionRepository.class);
        var jobs=mock(AddaxJobService.class);var dags=mock(AirflowDagService.class);
        when(jobs.managedJobDirectory()).thenReturn(directory);
        var manager=mock(PlatformTransactionManager.class);when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service=new IngestionRuntimeArtifactService(executions,jobs,dags,mock(AirflowClient.class),mock(IngestionRuntimeControl.class),new ObjectMapper(),
            mock(AuditService.class),new SimpleMeterRegistry(),manager,7);
        var task=new IngestionTask();task.setId(1L);execution=new IngestionExecution();execution.setId(2L);execution.setTask(task);
        execution.setStatus("preparing");execution.setPreparationClaimId(UUID.randomUUID());
        when(executions.findByIdForUpdate(2L)).thenReturn(Optional.of(execution));
        when(executions.findSharedRuntimeArtifactPaths(any(),eq(2L))).thenReturn(List.of());
        job=directory.resolve("execution-2.json");Files.writeString(job,"{\"job\":{}}");
        service.capture(2,execution.getPreparationClaimId(),List.of(new IngestionRuntimeArtifactService.Artifact("job",job)));
        execution.setStatus("success");execution.setEndTime(Instant.now().minusSeconds(9*86400));
    }
    @Test void expiredOwnedFilesAreRemovedAndRepeatedCleanupIsIdempotent() throws Exception {
        var preview=service.preview(1,2);assertThat(preview.eligible()).isTrue();
        assertThat(preview.files()).extracting(IngestionRuntimeArtifactService.FilePreview::name).containsExactly("execution-2.json");
        assertThat(service.cleanup(1,2,preview.manifestChecksum()).cleanedAt()).isNotNull();
        assertThat(job).doesNotExist();assertThat(execution.getStatus()).isEqualTo("success");
        service.cleanup(1,2,preview.manifestChecksum());
    }
    @Test void contentChangeAndStalePreviewNeverAuthorizeDeletion() throws Exception {
        var preview=service.preview(1,2);Files.writeString(job,"changed");
        assertThatThrownBy(()->service.cleanup(1,2,preview.manifestChecksum())).isInstanceOf(IllegalStateException.class);
        assertThat(job).exists();
        assertThatThrownBy(()->service.cleanup(1,2,"stale")).hasMessage("ARTIFACT_PREVIEW_CHANGED");
    }
    @Test void runningCancellationAndUnconfirmedCommitRetainAllFiles() throws Exception {
        for(String status:List.of("running","cancel_requested")){
            execution.setStatus(status);assertThat(service.preview(1,2).eligible()).isFalse();
        }
        execution.setStatus("failed");execution.setFailureCategory("COMMIT_UNCONFIRMED");
        assertThat(service.preview(1,2).eligible()).isFalse();assertThat(job).exists();
    }
    @Test void sharedRevisionReferencePreventsCleanup() throws Exception {
        when(executions.findSharedRuntimeArtifactPaths(any(),eq(2L))).thenReturn(List.of(job.toString()));
        var preview=service.preview(1,2);assertThat(preview.eligible()).isFalse();
        assertThatThrownBy(()->service.cleanup(1,2,preview.manifestChecksum())).hasMessageContaining("ARTIFACT_RETENTION_BLOCKED");
        assertThat(job).exists();
    }
    @Test void pathEscapeAndSymlinkAreRejectedAndForeignTasksCannotObserveFiles() throws Exception {
        assertThatThrownBy(()->service.capture(2,execution.getPreparationClaimId(),List.of(
            new IngestionRuntimeArtifactService.Artifact("job",directory.resolve("../outside")))))
            .hasMessage("ARTIFACT_PATH_OUTSIDE_MANAGED_ROOT");
        var link=directory.resolve("link.json");Files.createSymbolicLink(link,job);
        assertThatThrownBy(()->service.capture(2,execution.getPreparationClaimId(),List.of(
            new IngestionRuntimeArtifactService.Artifact("job",link))))
            .hasMessage("ARTIFACT_PATH_OUTSIDE_MANAGED_ROOT");
        assertThatThrownBy(()->service.preview(9,2)).isInstanceOf(NoSuchElementException.class);
    }
}
