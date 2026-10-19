package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SelectiveDbtArtifactReaderTest {
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void retainsExecutableAndSemanticFieldsWhileSkippingUnusedGraphsAndDocs() throws Exception {
        String json = """
            {"metadata":{"project_name":"demo"},"nodes":{"model.demo.x":{"raw_code":"select id from x",
             "columns":{"id":{"name":"id","data_type":"int4","meta":{"dts":{"security_level":"SECRET"}}}},
             "config":{"meta":{"dts":{"classificationFloor":"SECRET"}}},"depends_on":{"nodes":["source.demo.ods.x"]},
             "docs":{"large":["unused"]},"unrendered_config":{"unused":true}}},
             "sources":{},"macros":{},"parent_map":{"ignored":["model.demo.x"]},"disabled":{"unused":1}}
            """;
        var result = read("manifest.json", json, ModelImportLimits.defaults());
        var full = mapper.readTree(json);
        assertThat(result.path("nodes").path("model.demo.x").path("raw_code")).isEqualTo(full.at("/nodes/model.demo.x/raw_code"));
        assertThat(result.path("nodes").path("model.demo.x").path("columns")).isEqualTo(full.at("/nodes/model.demo.x/columns"));
        assertThat(result.path("nodes").path("model.demo.x").path("config")).isEqualTo(full.at("/nodes/model.demo.x/config"));
        assertThat(result.has("parent_map")).isFalse();
        assertThat(result.path("nodes").path("model.demo.x").has("docs")).isFalse();
    }
    @Test void catalogKeepsPhysicalColumnTypesAndDropsStatistics() throws Exception {
        var result = read("catalog.json", """
            {"nodes":{"model.demo.x":{"metadata":{"schema":"dwd"},"stats":{"large":1},
             "columns":{"id":{"name":"id","type":"integer","stats":{"large":2}}}}},"sources":{}}
            """, ModelImportLimits.defaults());
        assertThat(result.at("/nodes/model.demo.x/columns/id/type").asText()).isEqualTo("integer");
        assertThat(result.at("/nodes/model.demo.x/stats").isMissingNode()).isTrue();
        assertThat(result.at("/nodes/model.demo.x/columns/id/stats").isMissingNode()).isTrue();
    }
    @Test void enforcesNodeAndColumnBudgetsWhileReading() throws Exception {
        var limit = ModelImportLimits.fromConfigured(Map.of("graph-nodes", 1L, "columns", 1L));
        assertThatThrownBy(() -> read("manifest.json", "{\"nodes\":{\"a\":{},\"b\":{}}}", limit))
            .isInstanceOf(DbtModelArchiveInspectService.ArchiveInspectionException.class).hasMessageContaining("graph-nodes");
        assertThatThrownBy(() -> read("manifest.json", "{\"nodes\":{\"a\":{\"columns\":{\"x\":{},\"y\":{}}}}}", limit))
            .isInstanceOf(DbtModelArchiveInspectService.ArchiveInspectionException.class).hasMessageContaining("columns");
    }
    @Test void rejectsDuplicateKeysAndTrailingDocuments() {
        assertThatThrownBy(() -> read("manifest.json", "{\"nodes\":{},\"nodes\":{}}", ModelImportLimits.defaults())).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> read("manifest.json", "{\"nodes\":{}} {}", ModelImportLimits.defaults())).isInstanceOf(Exception.class);
    }
    @Test void boundsBytesEvenWhenTheDiscardedPartIsLarge() {
        var limit = ModelImportLimits.fromConfigured(Map.of("manifest-bytes", 20L));
        assertThatThrownBy(() -> read("manifest.json", "{\"unused\":\"" + "x".repeat(200) + "\"}", limit))
            .isInstanceOf(DbtModelArchiveInspectService.ArchiveInspectionException.class).hasMessageContaining("manifest-bytes");
    }
    private com.fasterxml.jackson.databind.JsonNode read(String name, String json, ModelImportLimits limits) throws Exception {
        Path path = directory.resolve(name); Files.writeString(path, json);
        return SelectiveDbtArtifactReader.read(path, mapper, limits, Limit.MANIFEST_BYTES, 2000);
    }
}
