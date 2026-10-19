package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;
import org.yaml.snakeyaml.Yaml;

class PackageDisplayNameAndFloorTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void readsCamelAndSnakeNamesWithoutTrustingClaimedValueSources(boolean snake) throws Exception {
        var raw = mapper.createObjectNode();
        raw.put(snake ? "display_name" : "displayName", "订单事实");
        raw.put(snake ? "classification_floor" : "classificationFloor", "SECRET");
        raw.putObject("valueSource").put("classificationFloor", "DIRECTORY_RULE");
        var result = mapper.valueToTree(DbtModelPackageConverter.semanticFrom(raw, "probe"));
        assertThat(result.path("displayName").asText()).isEqualTo("订单事实");
        assertThat(result.path("classificationFloor").asText()).isEqualTo("SECRET");
        assertThat(result.path("valueSource").path("classificationFloor").asText()).isEqualTo("PACKAGE_META");
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void preservesDeclarationsThroughManifestAndSourceOnlyInspection(boolean sourceOnly) throws Exception {
        var result = inspect(sourceOnly, "SECRET");
        assertThat(result.models()).hasSize(1);
        var semantic = mapper.valueToTree(result.models().getFirst().semantics());
        assertThat(semantic.path("displayName").asText()).isEqualTo("订单事实");
        assertThat(semantic.path("classificationFloor").asText()).isEqualTo("SECRET");
        assertThat(result.models().getFirst().name()).isEqualTo("orders");
    }

    @Test void directoryRulesFillOnlyAnUndeclaredFloor() throws Exception {
        var rules = PackageConventionRules.parse(new Yaml().load(
            "rules:\n- match: {namePrefix: orders}\n  set: {classificationFloor: INTERNAL}\n"));
        var declared = DbtModelPackageConverter.semanticFrom(mapper.readTree("{\"classificationFloor\":\"SECRET\"}"), "probe");
        var kept = mapper.valueToTree(rules.apply(declared, "models/orders.sql", "orders", List.of()));
        assertThat(kept.path("classificationFloor").asText()).isEqualTo("SECRET");
        var filled = mapper.valueToTree(rules.apply(null, "models/orders.sql", "orders", List.of()));
        assertThat(filled.path("classificationFloor").asText()).isEqualTo("INTERNAL");
        assertThat(filled.path("valueSource").path("classificationFloor").asText()).isEqualTo("DIRECTORY_RULE");
    }

    @Test void anUnknownClassificationFloorIsRejectedWithTheFieldName() {
        assertThatThrownBy(() -> inspect(false, "NOT_A_DATA_LEVEL")).hasMessageContaining("classificationFloor");
    }

    @Test void legacyMetadataDoesNotGainNullProperties() throws Exception {
        var result = mapper.valueToTree(DbtModelPackageConverter.semanticFrom(mapper.readTree("{\"modelType\":\"FACT\"}"), "probe"));
        assertThat(result.has("displayName")).isFalse();
        assertThat(result.has("classificationFloor")).isFalse();
    }

    private ModelPackage inspect(boolean sourceOnly, String floor) throws Exception {
        Map<String, Object> meta = Map.of("modelType", "FACT", "layer", "DWD",
            "grain", Map.of("statement", "一行一笔订单", "keys", List.of("id")),
            "displayName", "订单事实", "classificationFloor", floor);
        Map<String, String> files;
        if (sourceOnly) {
            String schema = new Yaml().dump(Map.of("version", 2, "models", List.of(Map.of(
                "name", "orders", "config", Map.of("contract", Map.of("enforced", true)),
                "meta", Map.of("dts", meta), "columns", List.of(Map.of("name", "id", "data_type", "bigint"))))));
            files = Map.of("dbt_project.yml", "name: meta_probe\nversion: 1.0\nconfig-version: 2\n",
                "models/orders.sql", "select 1::bigint as id", "models/schema.yml", schema);
        } else {
            var manifest = mapper.createObjectNode();
            manifest.putObject("metadata").put("project_name", "meta_probe").put("dbt_version", "1.9.0")
                .put("dbt_schema_version", "https://schemas.getdbt.com/dbt/manifest/v12.json").put("adapter_type", "postgres");
            var node = manifest.putObject("nodes").putObject("model.meta_probe.orders");
            node.put("unique_id", "model.meta_probe.orders").put("name", "orders").put("resource_type", "model")
                .put("package_name", "meta_probe").put("original_file_path", "models/orders.sql").put("raw_code", "select id from raw_orders");
            node.putObject("meta").set("dts", mapper.valueToTree(meta));
            node.putObject("config").put("materialized", "table").putObject("contract").put("enforced", true);
            node.putObject("columns").putObject("id").put("name", "id").put("data_type", "bigint");
            node.putObject("depends_on").putArray("nodes").add("source.meta_probe.raw.orders");
            manifest.putObject("sources").putObject("source.meta_probe.raw.orders").put("unique_id", "source.meta_probe.raw.orders")
                .put("name", "orders").put("resource_type", "source").put("original_file_path", "models/schema.yml").putObject("columns");
            files = Map.of("target/manifest.json", mapper.writeValueAsString(manifest));
        }
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return new DbtModelArchiveInspectService(mapper, new SafeZipExtractor()).inspect(
            new MockMultipartFile("archive", "meta.zip", "application/zip", bytes.toByteArray()));
    }
}
