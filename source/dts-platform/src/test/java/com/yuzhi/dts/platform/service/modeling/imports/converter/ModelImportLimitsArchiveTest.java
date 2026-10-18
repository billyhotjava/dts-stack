package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService.ArchiveInspectionException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/** S106 F4-T04: the import chain honours configured limits and names them when they are exceeded. */
class ModelImportLimitsArchiveTest {

    private static final int MODELS = 600;

    @Test
    void configuredGraphLimitRejectsALargerSourceProjectByName() throws Exception {
        DbtModelArchiveInspectService service = service(ModelImportLimits.fromConfigured(Map.of("graph-nodes", 500L)));

        assertThatThrownBy(() -> service.inspect(sourceProject(MODELS)))
            .isInstanceOfSatisfying(ArchiveInspectionException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_IMPORT_ARCHIVE_TOO_LARGE")
            )
            .hasMessageContaining("dts.modeling.import.limits.graph-nodes = 500")
            .hasMessageContaining("实际 " + MODELS);
    }

    @Test
    void raisedGraphLimitImportsTheSameSourceProject() throws Exception {
        DbtModelArchiveInspectService service = service(ModelImportLimits.fromConfigured(Map.of("graph-nodes", 1_000L)));

        ModelPackage result = service.inspect(sourceProject(MODELS));

        assertThat(result.models()).hasSize(MODELS);
    }

    @Test
    void configuredEntryLimitIsReportedThroughInspection() throws Exception {
        DbtModelArchiveInspectService service = service(ModelImportLimits.fromConfigured(Map.of("archive-entries", 10L)));

        assertThatThrownBy(() -> service.inspect(sourceProject(20)))
            .isInstanceOfSatisfying(ArchiveInspectionException.class, failure ->
                assertThat(failure.code()).isEqualTo("MODEL_IMPORT_ARCHIVE_TOO_LARGE")
            )
            .hasMessageContaining("dts.modeling.import.limits.archive-entries = 10");
    }

    @Test
    void configuredArchiveSizeIsEnforcedByTheExtractor() throws Exception {
        SafeZipExtractor extractor = new SafeZipExtractor(ModelImportLimits.fromConfigured(Map.of("archive-bytes", 1_024L)));

        assertThatThrownBy(() -> extractor.extract(sourceProject(MODELS)))
            .isInstanceOfSatisfying(SafeZipExtractor.ArchiveException.class, failure ->
                assertThat(failure.code()).isEqualTo("TOO_LARGE")
            )
            .hasMessageContaining("dts.modeling.import.limits.archive-bytes = 1024");
        assertThat(extractor.maxArchiveBytes()).isEqualTo(1_024L);
    }

    private static DbtModelArchiveInspectService service(ModelImportLimits limits) {
        return new DbtModelArchiveInspectService(new ObjectMapper(), new SafeZipExtractor(limits), limits);
    }

    private static MockMultipartFile sourceProject(int models) throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("dbt_project.yml", "name: limits_probe\nmodel-paths: [models]\n");
        for (int index = 0; index < models; index++) {
            files.put("models/m_" + index + ".sql", "select " + index + " as id");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream output = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> entry : files.entrySet()) {
                output.putNextEntry(new ZipEntry(entry.getKey()));
                output.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        return new MockMultipartFile("archive", "limits-probe.zip", "application/zip", bytes.toByteArray());
    }
}
