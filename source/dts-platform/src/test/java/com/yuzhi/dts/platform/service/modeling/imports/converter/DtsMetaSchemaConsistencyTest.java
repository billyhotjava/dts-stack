package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SemanticMetadata;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceNode;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.TechnicalNode;
import java.io.InputStream;
import java.lang.reflect.RecordComponent;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * S106 F1-T02: the published schemas for meta.dts, dts_project.yml and dts_retire.yml must match what the
 * import actually reads. Adding a key to the code without the schema (or the reverse) fails here.
 */
class DtsMetaSchemaConsistencyTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** One value for every documented key; the converter must read each of them. */
    private static final String FULL_META = """
        {
          "modelType": "FACT",
          "displayName": "预算事实",
          "classificationFloor": "SECRET",
          "layer": "DWD",
          "grain": {"statement": "一行一笔预算", "keys": ["budget_id"]},
          "factShape": "TRANSACTION",
          "timeSemantics": {"type": "EVENT_TIME", "fields": ["budget_date"]},
          "domainCode": "FINANCE",
          "businessProcessKey": "BUDGET",
          "dataMartKey": "PM",
          "subjectDomainKey": "COST",
          "sourceRefs": [{"kind": "TABLE", "ref": "source.pm.ods_budget", "layer": "ODS"}],
          "consumptionScenarios": ["REPORT"],
          "fieldRoles": {"budget_id": "KEY"},
          "dimensionStrategy": "TYPE1",
          "dimensionDefinitionCode": "BUDGET_TYPE",
          "dimensionDefinition": {"name": "预算类型", "abbreviation": "BT", "definition": "预算分类",
            "attributes": [{"code": "BT_CODE", "name": "编码", "definition": "编码", "primaryKey": true,
              "standardRef": "STD-1", "standardVersion": "1", "order": 1}]},
          "overrideSource": "manifest.meta.dts",
          "technicalOnly": true,
          "previousKeys": ["model.finance.fact_budget_v1"],
          "valueSource": {"layer": "PACKAGE_META"}
        }
        """;

    @Test
    void everyDocumentedMetaDtsKeyIsReadAndEverySemanticFieldIsDocumented() throws Exception {
        JsonNode schema = schema("dts-meta-v1.schema.json");
        JsonNode sample = MAPPER.readTree(FULL_META);
        assertThat(names(sample)).isEqualTo(names(schema.path("properties")));

        SemanticMetadata semantics = DbtModelPackageConverter.semanticFrom(sample, "fallback");

        for (RecordComponent component : SemanticMetadata.class.getRecordComponents()) {
            Object value = component.getAccessor().invoke(semantics);
            assertThat(value).as(component.getName()).isNotNull();
            if (value instanceof Collection<?> collection) assertThat(collection).as(component.getName()).isNotEmpty();
            if (value instanceof Map<?, ?> map) assertThat(map).as(component.getName()).isNotEmpty();
        }
        assertThat(semantics.technicalOnly()).isTrue();
        assertThat(semantics.groupKeys().businessProcessKey()).isEqualTo("BUDGET");
        assertThat(semantics.groupKeys().dataMartKey()).isEqualTo("PM");
        assertThat(semantics.groupKeys().subjectDomainKey()).isEqualTo("COST");
        assertThat(semantics.previousKeys()).containsExactly("model.finance.fact_budget_v1");
        assertThat(names(schema.path("$defs").path("columnMeta").path("properties"))).containsExactly("dimensionAttributeCode");
    }

    @Test
    void conventionAndRetirementSchemasMatchTheirReaders() throws Exception {
        JsonNode project = schema("dts-project-v1.schema.json").path("properties").path("rules").path("items").path("properties");
        assertThat(names(project.path("set").path("properties"))).isEqualTo(new TreeSet<>(PackageConventionRules.SET_KEYS));
        assertThat(names(project.path("match").path("properties"))).containsExactlyInAnyOrder("path", "namePrefix", "tag");

        JsonNode retire = schema("dts-retire-v1.schema.json").path("properties").path("retire").path("items").path("properties");
        assertThat(names(retire)).containsExactlyInAnyOrder("unique_id", "model", "reason");
    }

    @Test
    void publishedPackageSchemaDescribesEveryFieldOfThePackageContract() throws Exception {
        JsonNode schema = schema("dts-model-package-v1.schema.json");
        JsonNode defs = schema.path("$defs");
        assertThat(names(schema.path("properties"))).isEqualTo(components(ModelPackage.class));
        assertThat(names(defs.path("source").path("properties"))).isEqualTo(components(SourceNode.class));
        assertThat(names(defs.path("model").path("properties"))).isEqualTo(components(PackageModel.class));
        assertThat(names(defs.path("technicalNode").path("properties"))).isEqualTo(components(TechnicalNode.class));
        assertThat(names(defs.path("semantics").path("properties"))).isEqualTo(components(SemanticMetadata.class));
    }

    private static Set<String> components(Class<? extends Record> type) {
        Set<String> names = new TreeSet<>();
        for (RecordComponent component : type.getRecordComponents()) {
            var property = component.getAccessor().getAnnotation(com.fasterxml.jackson.annotation.JsonProperty.class);
            var field = component.getAnnotation(com.fasterxml.jackson.annotation.JsonProperty.class);
            names.add(field != null && !field.value().isEmpty() ? field.value() : property != null && !property.value().isEmpty() ? property.value() : component.getName());
        }
        return names;
    }

    private static JsonNode schema(String name) throws Exception {
        try (InputStream input = DtsMetaSchemaConsistencyTest.class.getResourceAsStream("/modeling/" + name)) {
            assertThat(input).as(name).isNotNull();
            return MAPPER.readTree(input);
        }
    }

    private static Set<String> names(JsonNode object) {
        Set<String> names = new TreeSet<>();
        object.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
