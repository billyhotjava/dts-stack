package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.mock.web.MockMultipartFile;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class DbtSchemaCompletionTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void embeddedDbtPathsReferenceTheCanonicalMetadataSchemasLocally() throws Exception {
        var input = getClass().getResourceAsStream("/modeling/dts-dbt-schema-v1.schema.json");
        assertThat(input).isNotNull();
        JsonNode schema = mapper.readTree(input);
        assertThat(schema.path("$id").asText()).doesNotStartWith("http");
        JsonNode model = schema.at("/properties/models/items");
        assertThat(model.at("/properties/meta/$ref").asText()).isEqualTo("#/$defs/modelMetaContainer");
        assertThat(model.at("/properties/config/properties/meta/$ref").asText()).isEqualTo("#/$defs/modelMetaContainer");
        assertThat(model.at("/properties/columns/items/properties/meta/$ref").asText()).isEqualTo("#/$defs/columnMetaContainer");
        assertThat(schema.at("/properties/sources/items/properties/tables/items/properties/meta/$ref").asText()).isEqualTo("#/$defs/sourceMetaContainer");
        List<String> references = new ArrayList<>();
        schema.findValues("$ref").forEach(value -> references.add(value.asText()));
        for (String reference : references) {
            if (reference.startsWith("#")) assertThat(schema.at(reference.substring(1)).isMissingNode()).as(reference).isFalse();
            else {
                String[] parts=reference.split("#",2);
                var resource=getClass().getResourceAsStream("/modeling/"+parts[0]);
                assertThat(resource).as(reference).isNotNull();
                JsonNode target=mapper.readTree(resource);
                if(parts.length>1) assertThat(target.at(parts[1]).isMissingNode()).as(reference).isFalse();
            }
        }
    }

    @Test void legacyVersionIsV1AndNewerVersionAddsAWarningWithoutBlockingKnownRules() {
        var legacy = PackageConventionRules.parse(new Yaml().load("rules: []"));
        var current = PackageConventionRules.parse(new Yaml().load("schemaVersion: 1\nrules: []"));
        var future = PackageConventionRules.parse(new Yaml().load("schemaVersion: 2\nrules: []"));
        assertThat(legacy.warnings()).isEmpty();
        assertThat(current.warnings()).isEmpty();
        assertThat(future.warnings()).singleElement().satisfies(issue -> {
            assertThat(issue.severity()).isEqualTo("WARNING");
            assertThat(issue.code()).isEqualTo("MODEL_IMPORT_META_SCHEMA_VERSION_NEWER");
        });
    }

    @Test void newerSpecificationWarningSurvivesInspectionAndIsCoveredByTheChecksum() throws Exception {
        Map<String,String> files = Map.of(
            "dbt_project.yml", "name: version_probe\nversion: 1.0\nconfig-version: 2\n",
            "dts_project.yml", "schemaVersion: 2\nrules: []\n",
            "models/probe.sql", "select 1 as id"
        );
        var bytes = new ByteArrayOutputStream();
        try(var zip = new ZipOutputStream(bytes,StandardCharsets.UTF_8)) {
            for(var entry:files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        var service = new DbtModelArchiveInspectService(mapper,new SafeZipExtractor());
        var result = service.inspect(new MockMultipartFile("file","project.zip","application/zip",bytes.toByteArray()));
        assertThat(result.issues()).filteredOn(issue -> issue.code().equals("MODEL_IMPORT_META_SCHEMA_VERSION_NEWER")).hasSize(1);
        assertThat(result.packageChecksum()).isEqualTo(ModelPackageChecksum.compute(result));
    }
}
