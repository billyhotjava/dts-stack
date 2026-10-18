package com.yuzhi.dts.platform.service.modeling.imports;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class ModelImportLimitsTest {

    @Test
    void defaultsAdmitAboutTwoThousandDbtModels() {
        ModelImportLimits limits = ModelImportLimits.defaults();

        // S106 Q5: sized from ModelImportScaleProbe on 2,016 dbt models (6,347 graph nodes, 62 MiB manifest).
        assertThat(limits.get(Limit.ARCHIVE_BYTES)).isEqualTo(64L * 1024 * 1024);
        assertThat(limits.count(Limit.ARCHIVE_ENTRIES)).isEqualTo(10_000);
        assertThat(limits.count(Limit.GRAPH_NODES)).isEqualTo(8_000);
        assertThat(limits.count(Limit.COLUMNS)).isEqualTo(150_000);
        assertThat(limits.get(Limit.PACKAGE_BYTES)).isEqualTo(64L * 1024 * 1024);
        assertThat(limits.count(Limit.PREVIEW_PLAN_RUNS)).isEqualTo(50);
        for (Limit limit : Limit.values()) {
            assertThat(limit.defaultValue()).as(limit.key()).isPositive().isLessThanOrEqualTo(limit.hardCap());
        }
    }

    @Test
    void acceptsValuesWithinTheHardCap() {
        ModelImportLimits limits = ModelImportLimits.fromConfigured(Map.of("graph-nodes", 3_000L, "columns", 100_000L));

        assertThat(limits.count(Limit.GRAPH_NODES)).isEqualTo(3_000);
        assertThat(limits.count(Limit.COLUMNS)).isEqualTo(100_000);
        assertThat(limits.count(Limit.GRAPH_EDGES)).isEqualTo(40_000);
    }

    @Test
    void ignoresValuesAboveTheHardCapBelowOneOrUnderUnknownKeys() {
        Map<String, Long> configured = new HashMap<>();
        configured.put("graph-nodes", Limit.GRAPH_NODES.hardCap() + 1);
        configured.put("archive-bytes", 0L);
        configured.put("columns", null);
        configured.put("not-a-limit", 7L);

        ModelImportLimits limits = ModelImportLimits.fromConfigured(configured);

        assertThat(limits.count(Limit.GRAPH_NODES)).isEqualTo(8_000);
        assertThat(limits.get(Limit.ARCHIVE_BYTES)).isEqualTo(Limit.ARCHIVE_BYTES.defaultValue());
        assertThat(limits.count(Limit.COLUMNS)).isEqualTo(150_000);
    }

    @Test
    void exceededMessageNamesThePropertyTheValueAndTheActualSize() {
        ModelImportLimits limits = ModelImportLimits.fromConfigured(Map.of("graph-nodes", 800L));

        assertThat(limits.exceeded(Limit.GRAPH_NODES, 812))
            .contains("dts.modeling.import.limits.graph-nodes = 800")
            .contains("实际 812")
            .contains("硬上限 20000");
        assertThat(limits.exceeded(Limit.GRAPH_NODES)).doesNotContain("实际");
    }

    @Test
    void applicationYamlDeclaresEveryLimitWithItsDefault() throws IOException {
        Map<String, Object> declared = null;
        // Test resources shadow config/application.yml on the classpath; read the shipped file.
        try (InputStream input = Files.newInputStream(Path.of("src/main/resources/config/application.yml"))) {
            for (Object document : new Yaml().loadAll(input)) {
                Map<String, Object> limits = child(child(child(child(document, "dts"), "modeling"), "import"), "limits");
                if (limits != null) {
                    assertThat(declared).as("limits declared once").isNull();
                    declared = limits;
                }
            }
        }
        assertThat(declared).isNotNull();

        assertThat(declared).hasSize(Limit.values().length);
        for (Limit limit : Limit.values()) {
            String placeholder = String.valueOf(declared.get(limit.key()));
            assertThat(placeholder).as(limit.key()).endsWith(":" + limit.defaultValue() + "}");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> child(Object parent, String key) {
        return parent instanceof Map<?, ?> map && map.get(key) instanceof Map<?, ?> value ? (Map<String, Object>) value : null;
    }
}
