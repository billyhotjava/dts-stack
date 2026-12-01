package com.yuzhi.dts.platform.service.modeling;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.LiquibaseConfiguration;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.PendingViewImport;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedProjectException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyBindingViewImporterTest {

    @TempDir
    Path tempDir;

    @Test
    void continuesImportingOtherBindingsWhenOneImportFails() throws Exception {
        var deployments = mock(PlanExecutionDeploymentRepository.class);
        var projects = mock(DbtScopedProjectService.class);
        var migrations = mock(LiquibaseConfiguration.class);

        UUID planId = UUID.randomUUID();
        var conflictTask = new PendingViewImport("tenant", planId, UUID.randomUUID(), "1".repeat(64));
        var missingBundleTask = new PendingViewImport("tenant", planId, UUID.randomUUID(), "2".repeat(64));
        var malformedTask = new PendingViewImport("tenant", planId, UUID.randomUUID(), "4".repeat(64));
        var healthyTask = new PendingViewImport("tenant", planId, UUID.randomUUID(), "3".repeat(64));

        Path conflictDir = tempDir.resolve("conflict");
        Path healthyDir = tempDir.resolve("healthy");
        java.nio.file.Files.createDirectories(conflictDir);
        java.nio.file.Files.createDirectories(healthyDir);
        var conflictView = new PlanningViewMember(UUID.randomUUID(), "v_conflict", "v_conflict", 1, "a".repeat(64), 1, "b".repeat(64), "c".repeat(64));
        var healthyView = new PlanningViewMember(UUID.randomUUID(), "v_ok", "v_ok", 1, "d".repeat(64), 1, "e".repeat(64), "f".repeat(64));
        PlanningViewMember.write(conflictDir, List.of(conflictView));
        PlanningViewMember.write(healthyDir, List.of(healthyView));
        var malformedDir = java.nio.file.Files.createDirectory(tempDir.resolve("malformed"));
        java.nio.file.Files.writeString(malformedDir.resolve(".dts-planning-views.json"), "null");

        when(projects.hasWorkspace()).thenReturn(true);
        when(deployments.pendingViewImports()).thenReturn(List.of(conflictTask, missingBundleTask, malformedTask, healthyTask));
        when(projects.verifyCandidateProject(conflictTask.bundleChecksum())).thenReturn(conflictDir);
        doThrow(new PlanExecutionException("MODEL_PLAN_DEPLOY_CONFLICT", "conflict", PlanExecutionException.Kind.CONFLICT))
            .when(deployments).importBindingViews(conflictTask, List.of(conflictView));
        when(projects.verifyCandidateProject(missingBundleTask.bundleChecksum()))
            .thenThrow(new ScopedProjectException("MATERIALIZATION_BUNDLE_MISSING", "missing"));
        when(projects.verifyCandidateProject(malformedTask.bundleChecksum())).thenReturn(malformedDir);
        when(projects.verifyCandidateProject(healthyTask.bundleChecksum())).thenReturn(healthyDir);

        var importer = new LegacyBindingViewImporter(deployments, projects, migrations);
        importer.run(null);

        verify(migrations).awaitMigration();
        verify(deployments).recordPendingViewModels(conflictTask, List.of(conflictView));
        verify(deployments).importBindingViews(conflictTask, List.of(conflictView));
        verify(deployments).importBindingViews(healthyTask, List.of(healthyView));
    }
}
