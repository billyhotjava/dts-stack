package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.PlatformTransactionManager;

class DeletedModelRuntimeFilesTest {
    @TempDir Path directory;
    @Test void verifiesManifestOwnershipAndContentBeforeRemovingDeletedTaskFiles() throws Exception {
        var executions=mock(IngestionExecutionRepository.class);var jobs=mock(AddaxJobService.class);
        when(jobs.managedJobDirectory()).thenReturn(directory);
        when(executions.findSharedRuntimeArtifactPaths(any(),eq(2L))).thenReturn(List.of());
        var mapper=new ObjectMapper();
        var service=new IngestionRuntimeArtifactService(executions,jobs,mock(AirflowDagService.class),mock(AirflowClient.class),
            mock(IngestionRuntimeControl.class),mapper,mock(AuditService.class),new SimpleMeterRegistry(),mock(PlatformTransactionManager.class),7);
        Path file=directory.resolve("job2.json");Files.writeString(file,"{}");
        var manifest=mapper.createObjectNode().put("executionId",2);
        manifest.putArray("files").addObject().put("kind","job").put("path",file.toString()).put("bytes",2)
            .put("sha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        when(executions.findSharedRuntimeArtifactPaths(any(),eq(2L))).thenReturn(List.of(file.toString()));
        assertThatThrownBy(()->service.cleanupDeletedModelFiles(manifest)).hasMessage("ARTIFACT_SHARED_REFERENCE");
        when(executions.findSharedRuntimeArtifactPaths(any(),eq(2L))).thenReturn(List.of());
        Files.writeString(file,"changed");
        assertThatThrownBy(()->service.cleanupDeletedModelFiles(manifest)).hasMessage("ARTIFACT_CONTENT_CHANGED");
        assertThat(file).exists();
        Files.writeString(file,"{}");service.cleanupDeletedModelFiles(manifest);service.cleanupDeletedModelFiles(manifest);
        assertThat(file).doesNotExist();
    }
}
