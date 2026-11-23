package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.DbtProperties;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DbtScheduledProjectComparisonTest {
    @TempDir Path workspace;

    @Test
    void metadataOnlyReleaseKeepsScheduleWhileDifferentSqlOrDependenciesRequireConfirmation() throws Exception {
        Files.writeString(workspace.resolve("dbt_project.yml"),
            "name: dts_test\nversion: 1.0.0\nconfig-version: 2\nprofile: dts_test\nmodel-paths: [models]\n");
        Files.createDirectories(workspace.resolve("models"));
        PlatformDbtMacrosFixture.install(workspace);
        var config = mock(DbtConfigService.class);
        when(config.resolveProjectDir()).thenReturn(workspace.toString());
        var service = new DbtScopedProjectService(config, new DbtProperties());
        UUID model = UUID.randomUUID();
        var r1 = root(model, 1, "select 1 as id\n");
        var r2 = root(model, 2, "select 1 as id\n");
        var r3 = root(model, 3, "select 2 as id\n");
        var first = service.prepareDeployment(List.of(r1));
        var second = service.prepareDeployment(List.of(r2));
        var changedSql = service.prepareDeployment(List.of(r3));
        assertThat(first.bundleChecksum()).isNotEqualTo(second.bundleChecksum());
        assertThat(service.sameScheduledProject(first.bundleChecksum(), List.of(r1), second.bundleChecksum(), List.of(r2))).isTrue();
        assertThat(service.sameScheduledProject(first.bundleChecksum(), List.of(r1), changedSql.bundleChecksum(), List.of(r3))).isFalse();

        Files.writeString(workspace.resolve("macros/custom_calculation.sql"), "{% macro custom_calculation() %}2{% endmacro %}\n");
        var changedMacro = service.prepareDeployment(List.of(r2));
        assertThat(service.sameScheduledProject(first.bundleChecksum(), List.of(r1), changedMacro.bundleChecksum(), List.of(r2))).isFalse();
    }

    private static CandidateArtifactEntry root(UUID model, int revision, String sql) throws Exception {
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8)));
        return new CandidateArtifactEntry(model, revision, Integer.toString(revision).repeat(64), 1, "a".repeat(64),
            "model.dts_test.finance", List.of(new CandidateArtifact("models/finance.sql", checksum, sql, "MODEL", "table")));
    }
}
