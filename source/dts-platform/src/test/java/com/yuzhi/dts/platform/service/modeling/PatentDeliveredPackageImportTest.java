package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.converter.SafeZipExtractor;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArchiveInspectionReportProjector;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtCompatibilityEvaluator;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class PatentDeliveredPackageImportTest {
    @Test
    void currentOnlyPatentPackageIsConvertibleAndPreservesTheExistingDimensionIdentity() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (!Files.exists(root.resolve(".git"))) root = root.getParent();
        Path models = root.resolve("worklog/v2.2.3/s10/datagovernance/06-delivery/packages/patent");
        java.util.List<Path> archives;
        try (var paths = Files.list(models)) {
            archives = paths.filter(p -> p.toString().endsWith(".zip")).toList();
        }
        assertThat(archives).hasSize(1);
        Path archive = archives.getFirst();
        byte[] bytes = Files.readAllBytes(archive);
        String checksum = java.util.HexFormat.of().formatHex(
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        assertThat(Files.readString(archive.resolveSibling(archive.getFileName()+".sha256")).split("\\s+")[0])
            .isEqualTo(checksum);
        var modelPackage = new DbtModelArchiveInspectService(new ObjectMapper(),new SafeZipExtractor()).inspect(
            new MockMultipartFile("archive",archive.getFileName().toString(),"application/zip",bytes));
        assertThat(modelPackage.dbt().projectName()).isEqualTo("patent_reverse_model");
        assertThat(modelPackage.models()).hasSize(6);
        var report = new DbtArchiveInspectionReportProjector().project(
            modelPackage,new DbtCompatibilityEvaluator().evaluate(modelPackage));
        assertThat(report.diagnostics().stream().filter(d -> d.blocksImport()).map(d -> d.code()).toList()).isEmpty();
        var application = modelPackage.models().stream()
            .filter(m -> "APPLICATION".equals(m.semantics().modelType())).findFirst().orElseThrow();
        assertThat(application.semantics().consumptionScenarios()).allSatisfy(s -> assertThat(s).isNotBlank()).isNotEmpty();
        var lifecycle = modelPackage.models().stream()
            .filter(m -> m.name().equals("dim_patent_lifecycle_status")).findFirst().orElseThrow();
        assertThat(lifecycle.semantics().dimensionDefinitionCode()).isEqualTo("dim_89b157adafb64a4cb64f179207530243");
    }
}
