package com.yuzhi.dts.platform.service.modeling.imports.scale;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService;
import com.yuzhi.dts.platform.service.modeling.imports.converter.SafeZipExtractor;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/**
 * Scale baseline for the archive inspection stage (S106 F0-T01). Not part of the default suite (no Test
 * suffix); run explicitly:
 *
 * <pre>
 * mvn -pl dts-platform -Dtest=ModelImportScaleProbe -Dsurefire.failIfNoSpecifiedTests=false \
 *     -Dscale.archives=/path/pjm-x1.zip,/path/pjm-x16.zip test
 * </pre>
 *
 * Packages come from tools/model-import/synthesize_dbt_package.py. Limits are raised to their hard caps so
 * the probe measures cost, and any remaining limit failure is reported with its configured name;
 * {@code -Dscale.limits=defaults} runs with the shipped defaults instead.
 */
class ModelImportScaleProbe {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void measuresInspectionAcrossSynthesizedPackages() throws Exception {
        String archives = System.getProperty("scale.archives", "");
        // -Dscale.limits=defaults checks that the shipped defaults admit the package instead of measuring cost.
        boolean defaults = "defaults".equals(System.getProperty("scale.limits"));
        Map<String, Long> caps = new LinkedHashMap<>();
        if (!defaults) for (ModelImportLimits.Limit limit : ModelImportLimits.Limit.values()) caps.put(limit.key(), limit.hardCap());
        ModelImportLimits limits = ModelImportLimits.fromConfigured(caps);
        DbtModelArchiveInspectService service = new DbtModelArchiveInspectService(MAPPER, new SafeZipExtractor(limits), limits);
        System.out.println("SCALE| archive | zipBytes | models | technical | columns | inspectMs | heapPeakMiB | packageJsonBytes | browserJsonBytes | result");
        for (String archive : Arrays.stream(archives.split(",")).map(String::trim).filter(value -> !value.isEmpty()).toList()) {
            Path path = Path.of(archive);
            byte[] bytes = Files.readAllBytes(path);
            MockMultipartFile file = new MockMultipartFile("archive", path.getFileName().toString(), "application/zip", bytes);
            System.gc();
            resetPeaks();
            long started = System.nanoTime();
            String result = "OK";
            ModelPackage modelPackage = null;
            try {
                modelPackage = service.inspect(file);
            } catch (RuntimeException failure) {
                result = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            }
            long elapsedMs = (System.nanoTime() - started) / 1_000_000;
            long peakMiB = heapPeakBytes() / (1024 * 1024);
            int models = modelPackage == null ? 0 : modelPackage.models().size();
            int technical = modelPackage == null || modelPackage.technicalNodes() == null ? 0 : modelPackage.technicalNodes().size();
            int columns = modelPackage == null ? 0 : modelPackage.models().stream().mapToInt(model -> model.columns() == null ? 0 : model.columns().size()).sum();
            long jsonBytes = modelPackage == null ? 0 : MAPPER.writeValueAsBytes(modelPackage).length;
            long browserBytes = modelPackage == null
                ? 0
                : MAPPER.writeValueAsBytes(
                    com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageDisplayProjection.withoutSqlText(modelPackage)
                ).length;
            System.out.printf(
                "SCALE| %s | %d | %d | %d | %d | %d | %d | %d | %d | %s%n",
                path.getFileName(),
                bytes.length,
                models,
                technical,
                columns,
                elapsedMs,
                peakMiB,
                jsonBytes,
                browserBytes,
                result
            );
        }
    }

    private static void resetPeaks() {
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP) pool.resetPeakUsage();
        }
    }

    private static long heapPeakBytes() {
        long total = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getPeakUsage() != null) total += pool.getPeakUsage().getUsed();
        }
        return total;
    }
}
