package com.yuzhi.dts.platform.service.modeling.imports.check;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** S106 F1-T03: the offline check runs the platform's own import and pre-build rules. */
class ModelPackageOfflineCheckTest {

    @TempDir
    Path workspace;

    @Test
    void theFixedPjmPackagePassesTheSameRulesTheTrialPlatformAccepted() throws Exception {
        var report = ModelPackageOfflineCheck.check(archive("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/pjm/models/pjm-dbt-model-v4.zip"));

        assertThat(report.models()).isEqualTo(43);
        assertThat(report.findings()).filteredOn(finding -> "MODELING_SOURCE_READ_SET_UNVERIFIABLE".equals(finding.code())).isEmpty();
        assertThat(report.errors()).as(report.findings().toString()).isZero();
    }

    @Test
    void reportsAModelWhoseMacroCannotBeVerifiedBeforeBuild() throws Exception {
        Path project = workspace.resolve("demo");
        Files.createDirectories(project.resolve("models"));
        Files.createDirectories(project.resolve("macros"));
        Files.writeString(project.resolve("dbt_project.yml"), "name: demo\nmodel-paths: [models]\nmacro-paths: [macros]\n");
        Files.writeString(project.resolve("macros/clean.sql"), "{% macro clean(col) %}{% if col %}trim({{ col }}){% endif %}{% endmacro %}\n");
        Files.writeString(project.resolve("models/stg_orders.sql"), "select {{ clean('o.name') }} as name from {{ source('ods', 'orders') }} o\n");
        Files.writeString(project.resolve("models/orders.sql"), "select id from {{ ref('stg_orders') }}\n");
        Files.writeString(project.resolve("profiles.yml"), "secret: x\n");

        var report = ModelPackageOfflineCheck.check(project);

        assertThat(report.findings())
            .filteredOn(finding -> "MODELING_SOURCE_READ_SET_UNVERIFIABLE".equals(finding.code()))
            .extracting(ModelPackageOfflineCheck.Finding::model)
            .containsExactly("model.demo.stg_orders");
        assertThat(report.errors()).isPositive();
    }

    @Test
    void anUnreadableArchiveIsOneErrorWithThePlatformCode() throws Exception {
        Path bad = workspace.resolve("bad.zip");
        Files.writeString(bad, "not a zip");

        var report = ModelPackageOfflineCheck.check(bad);

        assertThat(report.findings()).singleElement().satisfies(finding -> {
            assertThat(finding.severity()).isEqualTo("ERROR");
            assertThat(finding.code()).startsWith("MODEL_IMPORT_ARCHIVE_");
        });
    }

    @Test
    void pjmFieldRoleFindingsMatchImportInspectionForBothPublishedArchives() throws Exception {
        String prefix = "worklog/v2.2.4/s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261113-";
        var historical = ModelPackageOfflineCheck.check(archive(prefix + "r7-integrated.zip"));
        assertThat(historical.errors()).isEqualTo(1);
        assertThat(historical.findings()).filteredOn(f -> f.code().equals("FIELD_ROLE_MISSING"))
            .singleElement().satisfies(f -> {
                assertThat(f.model()).isEqualTo("model.pm_analytics_v3.biz_dwd_budget_v2");
                assertThat(f.message()).contains("is_latest_snapshot");
            });
        assertThat(ModelPackageOfflineCheck.check(archive(prefix + "r8-integrated.zip")).errors()).isZero();
    }

    private static Path archive(String relative) {
        Path path = Path.of(relative);
        return Files.isRegularFile(path) ? path : Path.of("../..").resolve(relative);
    }

    @Test
    void containerChecksFollowTheDeployedImportLimitsAndReadPipedArchives() throws Exception {
        var limits = ModelPackageOfflineCheck.limitsFrom(java.util.Map.of(
            "DTS_MODEL_IMPORT_GRAPH_NODES", "900",
            "DTS_MODEL_IMPORT_COLUMNS", "not-a-number",
            "DTS_MODEL_IMPORT_ASYNC_APPLY", "true"
        ));
        assertThat(limits.count(com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit.GRAPH_NODES)).isEqualTo(900);
        assertThat(limits.count(com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit.COLUMNS))
            .isEqualTo((int) com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit.COLUMNS.defaultValue());

        byte[] zip = {'P', 'K', 3, 4, 1, 2, 3};
        Path piped = ModelPackageOfflineCheck.stdinArchive(new java.io.ByteArrayInputStream(zip), limits);
        assertThat(Files.readAllBytes(piped)).isEqualTo(zip);
        assertThat(piped.getFileName()).hasToString("stdin.zip");
    }
}
