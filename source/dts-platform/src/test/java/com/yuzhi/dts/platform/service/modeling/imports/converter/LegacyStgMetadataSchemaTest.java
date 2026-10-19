package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;

/** Existing technical-node metadata must remain valid in the offline editor schema. */
class LegacyStgMetadataSchemaTest {
    @Test void schemaAcceptsTheModelTypesUsedByTheRealPjmPackageWithoutMakingStgABusinessType() throws Exception {
        var mapper = new ObjectMapper();
        JsonNode metaSchema = mapper.readTree(getClass().getResourceAsStream("/modeling/dts-meta-v1.schema.json"));
        Set<String> allowed = new HashSet<>();
        metaSchema.at("/properties/modelType/enum").forEach(value -> allowed.add(value.asText()));
        Path fixture = Path.of("../../worklog/v2.2.3/s10/v4/pjm/pjm-dbt-model.zip");
        assertThat(Files.exists(fixture)).isTrue();
        int legacyStg = 0;
        try (var zip = new ZipFile(fixture.toFile())) {
            JsonNode manifest = mapper.readTree(zip.getInputStream(zip.getEntry("target/manifest.json")));
            for (JsonNode node : manifest.path("nodes")) {
                if (!"model".equals(node.path("resource_type").asText())) continue;
                JsonNode meta = node.path("meta").path("dts");
                if (meta.isMissingNode()) meta = node.path("config").path("meta").path("dts");
                String type = meta.path("modelType").asText();
                if (!type.isBlank()) assertThat(allowed).as(node.path("unique_id").asText()).contains(type);
                if ("STG".equals(type)) legacyStg++;
            }
        }
        assertThat(legacyStg).isEqualTo(10);
        JsonNode packageSchema = mapper.readTree(getClass().getResourceAsStream("/modeling/dts-model-package-v1.schema.json"));
        Set<String> businessTypes = new HashSet<>();
        packageSchema.at("/$defs/semantics/properties/modelType/enum").forEach(value -> businessTypes.add(value.asText()));
        assertThat(businessTypes).contains("FACT", "DIMENSION").doesNotContain("STG");
    }
}
