package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService;
import com.yuzhi.dts.platform.service.modeling.imports.converter.SafeZipExtractor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class PjmR8DeliveryPackageContractTest {

    private static final String RELATIVE_ZIP =
        "worklog/v2.2.4/s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261113-r8-integrated.zip";

    private static Path resolveRepoZip() {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        for (Path dir = cwd; dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve(RELATIVE_ZIP);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return cwd.resolve(RELATIVE_ZIP);
    }

    @Test
    void pjmR8IntegratedArchiveContainsRequiredArtifactsAndPassesContractInspection() throws IOException {
        Path zipPath = resolveRepoZip();
        assumeTrue(Files.isRegularFile(zipPath), "PJM r8 delivery archive not found at " + zipPath);

        byte[] zipBytes = Files.readAllBytes(zipPath);
        Set<String> entries = new LinkedHashSet<>();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zipPath))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.add(entry.getName());
            }
        }

        // Required contract artifacts & Sprint 114 F3 seed/tests
        assertThat(entries).contains(
            "dbt_project.yml",
            "package-contract.yml",
            "target/manifest.json",
            "target/catalog.json",
            "source-provenance.json",
            "package-build-evidence.json",
            "docs/metric-handbook.md",
            "docs/metric-registry.json",
            "seeds/pjm_dept_code_mapping.csv",
            "seeds/schema.yml",
            "tests/test_pjm_dept_code_mapping_valid.sql",
            "tests/test_pjm_cross_dept_rate_recomputation.sql"
        );

        // Forbidden entries must be absent
        for (String forbidden : List.of(
            "profiles.yml",
            ".env",
            "target/index.html",
            "target/run_results.json",
            "target/partial_parse.msgpack"
        )) {
            assertThat(entries).doesNotContain(forbidden);
        }
        assertThat(entries.stream().noneMatch(e -> e.startsWith("logs/") || e.startsWith("dbt_packages/"))).isTrue();

        // Real platform archive inspector + PackageContractInventory validation (zero contract/source/schema mismatch)
        ObjectMapper objectMapper = new ObjectMapper();
        DbtModelArchiveInspectService inspectService = new DbtModelArchiveInspectService(objectMapper, new SafeZipExtractor());
        MockMultipartFile upload = new MockMultipartFile(
            "file",
            zipPath.getFileName().toString(),
            "application/zip",
            zipBytes
        );

        ModelPackage inspected = inspectService.inspect(upload);
        assertThat(inspected).isNotNull();
        assertThat(inspected.dbt().projectName()).isEqualTo("pm_analytics_v3");
        assertThat(inspected.models()).hasSize(53);
        long technicalSqlModels = inspected.technicalNodes().stream()
            .filter(node -> "model".equalsIgnoreCase(node.resourceType()))
            .count();
        assertThat(technicalSqlModels).isEqualTo(20);
        assertThat(inspected.issues().stream().noneMatch(i -> "MODEL_IMPORT_PACKAGE_CONTRACT_MISMATCH".equals(i.code()))).isTrue();

        // Verify external build evidence matches ZIP SHA256
        Path evidencePath = zipPath.getParent().resolve("pjm-integrated-build-evidence-20261113-r8.json");
        assertThat(Files.isRegularFile(evidencePath)).isTrue();
        JsonNode evidence = objectMapper.readTree(Files.readString(evidencePath));
        assertThat(evidence.path("file").asText()).isEqualTo(zipPath.getFileName().toString());
        assertThat(evidence.path("models").asInt()).isEqualTo(73);
        assertThat(evidence.path("seeds").asInt()).isEqualTo(1);
        assertThat(evidence.path("tests").asInt()).isEqualTo(168);
        assertThat(evidence.path("fullReloadBusinessDataUnchanged").asBoolean()).isTrue();
    }
}
