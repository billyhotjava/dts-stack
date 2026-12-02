package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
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

class ProcurementDeliveryPackageContractTest {

    private static final String RELATIVE_ZIP =
        "worklog/v2.2.4/s10/datagovernance/06-delivery/packages/procurement/procurement-dbt-model-20261202-r1-integrated.zip";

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
    void procurementR1IntegratedArchiveContainsRequiredArtifactsAndPassesContractInspection() throws IOException {
        Path zipPath = resolveRepoZip();
        assumeTrue(Files.isRegularFile(zipPath), "Procurement r1 delivery archive not found at " + zipPath);

        byte[] zipBytes = Files.readAllBytes(zipPath);
        String actualZipSha256 = ModelPackageChecksum.sha256(zipBytes);
        Set<String> entries = new LinkedHashSet<>();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zipPath))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.add(entry.getName());
            }
        }

        // Required dbt sources, models, tests, and offline contract/evidence artifacts
        assertThat(entries).contains(
            "dbt_project.yml",
            "package-contract.yml",
            "source-provenance.json",
            "package-build-evidence.json",
            "target/manifest.json",
            "target/catalog.json",
            "macros/nullif_placeholder.sql",
            "macros/parse_numeric_safe.sql",
            "models/sources.yml",
            "models/schema.yml",
            "models/stg/stg_proc_purchase_plan.sql",
            "models/stg/stg_proc_supplier_perf.sql",
            "models/stg/stg_proc_contract_progress.sql",
            "models/dwd/dwd_proc_plan_exec_detail.sql",
            "models/dwd/dwd_proc_supplier_fulfillment_detail.sql",
            "models/dwd/dwd_proc_contract_signing_detail.sql",
            "models/dws/dws_proc_plan_exec_by_dept.sql",
            "models/dws/dws_proc_supplier_eval_summary.sql",
            "models/dws/dws_proc_contract_progress_by_dept.sql",
            "models/ads/ads_proc_plan_exec_kpi.sql",
            "models/ads/ads_proc_supplier_perf_kpi.sql",
            "models/ads/ads_proc_contract_signing_kpi.sql",
            "tests/test_proc_plan_exec_reconciliation.sql",
            "tests/test_proc_supplier_score_bounds.sql",
            "tests/test_proc_contract_amount_consistency.sql",
            "tests/test_proc_cross_batch_retention.sql"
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
        assertThat(inspected.dbt().projectName()).isEqualTo("procurement_analytics");
        assertThat(inspected.sources()).hasSize(3);
        assertThat(inspected.models()).hasSize(9);
        long technicalSqlModels = inspected.technicalNodes().stream()
            .filter(node -> "model".equalsIgnoreCase(node.resourceType()))
            .count();
        assertThat(technicalSqlModels).isEqualTo(3);
        assertThat(
            inspected.issues().stream().noneMatch(i ->
                "MODEL_IMPORT_PACKAGE_CONTRACT_MISMATCH".equals(i.code())
                    || "MODEL_IMPORT_PACKAGE_SOURCE_MISMATCH".equals(i.code())
                    || "MODEL_IMPORT_PACKAGE_SCHEMA_MISMATCH".equals(i.code())
                    || "ERROR".equalsIgnoreCase(i.severity())
            )
        ).isTrue();

        // Verify external .sha256 sidecar and build evidence match the actual ZIP
        Path shaPath = zipPath.getParent().resolve(zipPath.getFileName().toString() + ".sha256");
        assertThat(Files.isRegularFile(shaPath)).isTrue();
        assertThat(Files.readString(shaPath).trim()).isEqualTo(actualZipSha256 + "  " + zipPath.getFileName());

        Path evidencePath = zipPath.getParent().resolve("procurement-integrated-build-evidence-20261202-r1.json");
        assertThat(Files.isRegularFile(evidencePath)).isTrue();
        JsonNode evidence = objectMapper.readTree(Files.readString(evidencePath));
        assertThat(evidence.path("file").asText()).isEqualTo(zipPath.getFileName().toString());
        assertThat(evidence.path("sha256").asText()).isEqualTo(actualZipSha256);
        assertThat(evidence.path("sizeBytes").asLong()).isEqualTo(zipBytes.length);
        assertThat(evidence.path("models").asInt()).isEqualTo(12);
        assertThat(evidence.path("canonicalModels").asInt()).isEqualTo(9);
        assertThat(evidence.path("technicalModels").asInt()).isEqualTo(3);
        assertThat(evidence.path("externalSources").asInt()).isEqualTo(3);
        assertThat(evidence.path("tests").asInt()).isEqualTo(46);
        assertThat(evidence.path("fullReloadBusinessDataUnchanged").asBoolean()).isTrue();
    }
}
