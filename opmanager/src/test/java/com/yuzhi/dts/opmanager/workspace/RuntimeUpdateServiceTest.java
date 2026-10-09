package com.yuzhi.dts.opmanager.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.opmanager.config.OpManagerProperties;
import com.yuzhi.dts.opmanager.runtime.ProcessCommandRunner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RuntimeUpdateServiceTest {

    @TempDir Path tempDir;

    @Test
    void preparesManagedCodeAndDeliveredVersionsPreservingSiteDataAndSecrets() throws Exception {
        TestContext context = fixture();
        WorkspaceOperationResult result = context.service().prepareRuntime();
        assertThat(result.success()).as(result.commands().toString()).isTrue();
        assertThat(Files.readString(context.target().resolve("services/dts-airflow/extra/dts_runtime/test.py"))).isEqualTo("new code\n");
        assertThat(Files.getPosixFilePermissions(context.target().resolve("services/dts-airflow/extra/dts_runtime")))
            .isEqualTo(PosixFilePermissions.fromString("rwxr-xr-x"));
        assertThat(Files.getPosixFilePermissions(context.target().resolve("services/dts-airflow/extra/dts_runtime/test.py")))
            .isEqualTo(PosixFilePermissions.fromString("rw-r--r--"));
        assertThat(Files.readString(context.target().resolve(".env")))
            .contains("IMAGE_DTS_ADMIN=dts-admin:new", "IMAGE_DTS_PG=postgres:site", "SECRET=site-secret");
        assertThat(Files.getPosixFilePermissions(context.target().resolve(".env"))).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        for (String path : List.of("services/dts-pg/data/sentinel", "services/dts-dbt/profiles/profiles.yml", "docker-compose.legacy.yml")) {
            assertThat(Files.readString(context.target().resolve(path))).isEqualTo("site content\n");
            assertThat(Files.getPosixFilePermissions(context.target().resolve(path))).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        }
        try (var stream = Files.list(context.properties().getDataDir().resolve("runtime-backups"))) {
            Path backup = stream.findFirst().orElseThrow();
            assertThat(Files.readString(backup.resolve("files/services/dts-airflow/extra/dts_runtime/test.py"))).isEqualTo("old code\n");
            assertThat(Files.readString(backup.resolve("files/.env"))).contains("IMAGE_DTS_ADMIN=dts-admin:old");
            assertThat(Files.readString(backup.resolve("added-files.txt"))).contains("bin/lib/dts-runtime-files.sh");
        }
    }

    @Test
    void rejectsTamperedRuntimeBeforeChangingDeployment() throws Exception {
        TestContext context = fixture();
        Files.writeString(context.source().resolve("services/dts-airflow/extra/dts_runtime/test.py"), "tampered\n");
        assertUnchangedAfterFailure(context);
    }

    @Test
    void rejectsTamperedImageBeforeChangingDeployment() throws Exception {
        TestContext context = fixture();
        Files.writeString(context.root().resolve("images/dts-admin_new.tar"), "tampered\n");
        assertUnchangedAfterFailure(context);
    }

    @Test
    void rejectsSymlinkTargetsBeforeChangingDeployment() throws Exception {
        TestContext context = fixture();
        Path code = context.target().resolve("services/dts-airflow/extra/dts_runtime/test.py");
        Path outside = tempDir.resolve("outside.py");
        Files.writeString(outside, "outside\n");
        Files.delete(code);
        Files.createSymbolicLink(code, outside);
        assertThat(context.service().prepareRuntime().success()).isFalse();
        assertThat(Files.readString(outside)).isEqualTo("outside\n");
        assertThat(Files.readString(context.target().resolve(".env"))).contains("IMAGE_DTS_ADMIN=dts-admin:old");
        assertThat(context.properties().getDataDir().resolve("runtime-backups")).doesNotExist();
    }

    private void assertUnchangedAfterFailure(TestContext context) throws Exception {
        assertThat(context.service().prepareRuntime().success()).isFalse();
        assertThat(Files.readString(context.target().resolve("services/dts-airflow/extra/dts_runtime/test.py"))).isEqualTo("old code\n");
        assertThat(Files.readString(context.target().resolve(".env"))).contains("IMAGE_DTS_ADMIN=dts-admin:old");
        assertThat(context.properties().getDataDir().resolve("runtime-backups")).doesNotExist();
    }

    private TestContext fixture() throws Exception {
        Path root = tempDir.resolve("packages");
        Path source = root.resolve("dts-stack");
        Path target = tempDir.resolve("target");
        write(source.resolve("bin/lib/dts-runtime-files.sh"), Files.readString(Path.of("../bin/lib/dts-runtime-files.sh")));
        write(source.resolve("services/dts-airflow/extra/dts_runtime/test.py"), "new code\n");
        write(source.resolve("imgversion.conf"), "IMAGE_DTS_ADMIN=dts-admin:new\nIMAGE_DTS_PG=postgres:new\n");
        write(root.resolve("images/dts-admin_new.tar"), "image archive\n");
        write(root.resolve("misc/release-manifest.json"), "{\"runtimeFilesRequired\":true,\"imagesIncluded\":true}\n");
        write(root.resolve("misc/checksums.txt"), digest(root.resolve("images/dts-admin_new.tar")) + "  dts-admin_new.tar\n");
        StringBuilder checksums = new StringBuilder();
        try (var paths = Files.walk(source)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                checksums.append(digest(file)).append("  dts-stack/").append(source.relativize(file)).append('\n');
            }
        }
        write(root.resolve("misc/files-checksums.txt"), checksums.toString());
        write(target.resolve("services/dts-airflow/extra/dts_runtime/test.py"), "old code\n");
        Files.setPosixFilePermissions(target.resolve("services/dts-airflow/extra/dts_runtime"), PosixFilePermissions.fromString("rwx------"));
        write(target.resolve(".env"), "IMAGE_DTS_ADMIN=dts-admin:old\nIMAGE_DTS_PG=postgres:site\nSECRET=site-secret\n");
        for (String path : List.of("services/dts-pg/data/sentinel", "services/dts-dbt/profiles/profiles.yml", "docker-compose.legacy.yml")) {
            write(target.resolve(path), "site content\n");
        }
        OpManagerProperties properties = new OpManagerProperties();
        properties.setPackageRoots(List.of(root));
        properties.setTargetStackDir(target);
        properties.setDataDir(tempDir.resolve("state"));
        return new TestContext(root, source, target, properties, new RuntimeUpdateService(properties, new ProcessCommandRunner()));
    }

    private void write(Path file, String text) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    }

    private String digest(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    private record TestContext(Path root, Path source, Path target, OpManagerProperties properties, RuntimeUpdateService service) {}
}
