package com.yuzhi.dts.platform.service.modeling.imports.check;

import static org.assertj.core.api.Assertions.assertThat;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelPackageDirectorySnapshotTest {
    @TempDir Path workspace;

    @Test void aDirectoryOverTheEntryBudgetHasTheSameCodeAsAPlatformZip() throws Exception {
        Path project = Files.createDirectory(workspace.resolve("project"));
        Files.writeString(project.resolve("dbt_project.yml"), "name: demo\n");
        Files.writeString(project.resolve("model.sql"), "select 1");
        Path archive = workspace.resolve("input.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (String name : new String[] {"dbt_project.yml", "model.sql"}) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(Files.readAllBytes(project.resolve(name)));
                zip.closeEntry();
            }
        }
        var limits = ModelImportLimits.fromConfigured(Map.of("archive-entries", 1L));
        var directory = ModelPackageOfflineCheck.check(project, limits);
        var uploaded = ModelPackageOfflineCheck.check(archive, limits);
        assertThat(directory.errors()).isEqualTo(1);
        assertThat(uploaded.errors()).isEqualTo(1);
        assertThat(directory.findings().getFirst().code()).isEqualTo(uploaded.findings().getFirst().code())
            .isEqualTo("MODEL_IMPORT_ARCHIVE_TOO_LARGE");
    }

    @Test void capturesOnlyRegularAllowedFilesAndKeepsTheSourceUntouched() throws Exception {
        Path project = Files.createDirectory(workspace.resolve("project"));
        Files.writeString(project.resolve("model.sql"), "select 1");
        Files.writeString(project.resolve("profiles.yml"), "secret");
        Files.createSymbolicLink(project.resolve("external.sql"), workspace.resolve("outside.sql"));
        var snapshot = ModelPackageDirectorySnapshot.capture(project, ModelImportLimits.defaults());
        assertThat(snapshot.entries()).containsExactly("model.sql");
        assertThat(Files.readString(project.resolve("profiles.yml"))).isEqualTo("secret");
    }

    @Test void excludesOnlyTheRootLogsDirectoryAndKeepsBusinessFoldersNamedLogs() throws Exception {
        Path project = Files.createDirectory(workspace.resolve("project"));
        Files.createDirectories(project.resolve("logs"));
        Files.writeString(project.resolve("logs/dbt.log"), "noise");
        Files.createDirectories(project.resolve("models/logs"));
        Files.writeString(project.resolve("models/logs/fct_access_logs.sql"), "select 1");
        Files.createDirectories(project.resolve("models/.cache"));
        Files.writeString(project.resolve("models/.cache/tmp.sql"), "select 2");
        var snapshot = ModelPackageDirectorySnapshot.capture(project, ModelImportLimits.defaults());
        assertThat(snapshot.entries()).containsExactly("models/logs/fct_access_logs.sql");
    }
}
