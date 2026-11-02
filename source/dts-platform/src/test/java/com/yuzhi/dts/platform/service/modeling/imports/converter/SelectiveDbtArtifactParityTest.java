package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.classifier.ModelConversionClassifier;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Defaults;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class SelectiveDbtArtifactParityTest {
    @Test void selectedTreesProduceExactlyTheSamePackageAsFullPjmArtifacts() throws Exception {
        Path repository = Path.of("").toAbsolutePath();
        while (repository != null && !Files.isRegularFile(repository.resolve("imgversion.conf"))) repository = repository.getParent();
        assertThat(repository).isNotNull();
        var fixture = repository.resolve("worklog/v2.2.3/s10/_tools/datagovernance/legacy-inputs/pjm/models/pjm-dbt-model-v4.zip");
        var limits = ModelImportLimits.defaults(); var mapper = new ObjectMapper();
        try (var archive = new SafeZipExtractor(limits).extract(
            new MockMultipartFile("archive", "pjm.zip", "application/zip", Files.readAllBytes(fixture)))) {
            Path manifest;
            try (var files = Files.walk(archive.root())) {
                manifest = files.filter(path -> path.toString().endsWith("target/manifest.json")).findFirst().orElseThrow();
            }
            Path project = manifest.getParent().getParent(), catalog = manifest.resolveSibling("catalog.json");
            var converter = new DbtModelPackageConverter(mapper, new ModelConversionClassifier());
            var full = converter.convert(new DbtModelPackageConverter.ConversionRequest("parity",
                mapper.readTree(manifest.toFile()), mapper.readTree(catalog.toFile()), project, Map.of(), Set.of(), new Defaults(null, null)));
            var selected = converter.convert(new DbtModelPackageConverter.ConversionRequest("parity",
                SelectiveDbtArtifactReader.read(manifest, mapper, limits, Limit.MANIFEST_BYTES, 2000),
                SelectiveDbtArtifactReader.read(catalog, mapper, limits, Limit.CATALOG_BYTES, 2000),
                project, Map.of(), Set.of(), new Defaults(null, null)));
            assertThat(selected).isEqualTo(full);
            assertThat(selected.packageChecksum()).isEqualTo(full.packageChecksum());
        }
    }
}
