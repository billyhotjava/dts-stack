package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ImportIssue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DbtPackageDependencyCheckTest {

    @TempDir
    Path archive;

    @Test
    void aPackageWithoutDeclarationsOrWithThePlatformVersionPasses() throws Exception {
        Path project = project("eqp");
        assertThat(DbtPackageDependencyCheck.inspect(archive)).isEmpty();

        Files.writeString(project.resolve("packages.yml"), """
            packages:
              - package: dbt-labs/dbt_utils
                version: [">=1.3.0", "<2.0.0"]
            """);
        Files.writeString(project.resolve("dependencies.yml"), """
            packages:
              - package: dbt-labs/DBT_UTILS
                version: 1.4.1
            """);
        assertThat(DbtPackageDependencyCheck.inspect(archive)).isEmpty();
    }

    @Test
    void everyDeclarationTheOfflineRuntimeCannotSatisfyBlocksThePackage() throws Exception {
        Path project = project("finance");
        Files.writeString(project.resolve("packages.yml"), """
            packages:
              - package: dbt-labs/dbt_utils
                version: [">=1.0.0", "<1.2.0"]
              - package: calogica/dbt_expectations
                version: 0.10.4
              - git: "https://github.com/dbt-labs/dbt-utils.git"
                revision: 1.4.1
              - local: ../shared
            """);
        Files.writeString(project.resolve("dependencies.yml"), """
            projects:
              - name: core_platform
            """);

        List<ImportIssue> issues = DbtPackageDependencyCheck.inspect(archive);

        assertThat(issues).extracting(ImportIssue::fieldPath).containsExactly(
            "packages.yml.packages[0].version",
            "packages.yml.packages[1]",
            "packages.yml.packages[2]",
            "packages.yml.packages[3]",
            "dependencies.yml.projects");
        assertThat(issues).allSatisfy(issue -> {
            assertThat(issue.code()).isEqualTo(DbtPackageDependencyCheck.CODE);
            assertThat(issue.severity()).isEqualTo("ERROR");
            assertThat(issue.modelUniqueId()).isNull();
        });
        assertThat(issues.get(1).message()).contains("calogica/dbt_expectations", "dbt-labs/dbt_utils 1.4.1");
    }

    @Test
    void installedPackagesAndBuildOutputDoNotDeclareForTheAuthoredProject() throws Exception {
        project("eqp");
        Path installed = Files.createDirectories(archive.resolve("eqp/dbt_packages/dbt_expectations"));
        Files.writeString(installed.resolve("dbt_project.yml"), "name: dbt_expectations\n");
        Files.writeString(installed.resolve("packages.yml"), "packages:\n  - package: calogica/dbt_date\n    version: 0.10.1\n");

        assertThat(DbtPackageDependencyCheck.inspect(archive)).isEmpty();
    }

    @Test
    void anUnreadableDeclarationIsRejectedLikeOtherPackageFiles() throws Exception {
        Files.writeString(project("eqp").resolve("packages.yml"), "packages: [unterminated\n");

        assertThatThrownBy(() -> DbtPackageDependencyCheck.inspect(archive))
            .isInstanceOf(DbtModelArchiveInspectService.ArchiveInspectionException.class)
            .extracting(failure -> ((DbtModelArchiveInspectService.ArchiveInspectionException) failure).code())
            .isEqualTo("MODEL_IMPORT_DBT_PACKAGES_INVALID");
    }

    @Test
    void versionRequirementsFollowDbtHubConstraints() {
        assertThat(DbtPackageDependencyCheck.satisfies("1.4.1", "1.4.1")).isTrue();
        assertThat(DbtPackageDependencyCheck.satisfies("=1.4.1", "1.4.1")).isTrue();
        assertThat(DbtPackageDependencyCheck.satisfies(List.of(">=1.3.0", "<3.0.0"), "1.4.1")).isTrue();
        assertThat(DbtPackageDependencyCheck.satisfies(List.of(">1.4.1"), "1.4.1")).isFalse();
        assertThat(DbtPackageDependencyCheck.satisfies("<=1.4.0", "1.4.1")).isFalse();
        // A missing, partial, pre-release or non-literal requirement cannot be proven against the shipped version.
        assertThat(DbtPackageDependencyCheck.satisfies(null, "1.4.1")).isFalse();
        assertThat(DbtPackageDependencyCheck.satisfies(1.4, "1.4.1")).isFalse();
        assertThat(DbtPackageDependencyCheck.satisfies("1.4.1-rc1", "1.4.1")).isFalse();
        assertThat(DbtPackageDependencyCheck.satisfies("{{ var('utils_version') }}", "1.4.1")).isFalse();
    }

    @Test
    void theInspectorBlocksADeliveredPackageThatDeclaresAnUnshippedDependency() throws Exception {
        Path repository = Path.of("").toAbsolutePath();
        while (repository != null && !Files.isRegularFile(repository.resolve("imgversion.conf"))) repository = repository.getParent();
        assertThat(repository).isNotNull();
        byte[] delivered = Files.readAllBytes(repository.resolve("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/eqp/models/eqp-dbt-model-20261019-integrated.zip"));
        var output = new java.io.ByteArrayOutputStream();
        try (
            var in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(delivered));
            var out = new java.util.zip.ZipOutputStream(output)
        ) {
            for (var entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                out.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                in.transferTo(out);
                out.closeEntry();
            }
            out.putNextEntry(new java.util.zip.ZipEntry("packages.yml"));
            out.write("packages:\n  - package: calogica/dbt_expectations\n    version: 0.10.4\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        var service = new DbtModelArchiveInspectService(new com.fasterxml.jackson.databind.ObjectMapper(), new SafeZipExtractor());

        var result = service.inspect(new org.springframework.mock.web.MockMultipartFile("archive", "eqp.zip", "application/zip", output.toByteArray()));

        assertThat(result.issues())
            .filteredOn(issue -> DbtPackageDependencyCheck.CODE.equals(issue.code()))
            .singleElement()
            .satisfies(issue -> {
                assertThat(issue.severity()).isEqualTo("ERROR");
                assertThat(issue.fieldPath()).isEqualTo("packages.yml.packages[0]");
            });
    }

    private Path project(String name) throws Exception {
        Path project = Files.createDirectories(archive.resolve(name));
        Files.writeString(project.resolve("dbt_project.yml"), "name: " + name + "\n");
        return project;
    }
}
