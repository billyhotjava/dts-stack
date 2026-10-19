package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArtifactJson.field;
import static com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArtifactJson.firstNonBlank;
import static com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArtifactJson.strings;
import static com.yuzhi.dts.platform.service.modeling.imports.converter.DbtArtifactJson.text;
import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.DimensionAttributeBlueprint;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.DimensionDefinitionBlueprint;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Grain;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageGroupKeys;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SemanticMetadata;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceRef;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.TimeSemantics;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** One metadata projection for manifest and safely parsed schema YAML; claimed provenance is ignored. */
final class DbtSemanticMetadataReader {
    private DbtSemanticMetadataReader() {}

    private static final com.fasterxml.jackson.databind.ObjectMapper YAML_VALUES = new com.fasterxml.jackson.databind.ObjectMapper();

    static SemanticMetadata fromModel(Object yamlModel, String path) {
        return fromModel(YAML_VALUES.valueToTree(yamlModel), path + "#meta.dts");
    }

    static SemanticMetadata fromModel(JsonNode node, String fallback) {
        JsonNode dts = node.path("meta").path("dts");
        if (!dts.isObject()) dts = node.path("config").path("meta").path("dts");
        String resourcePath = text(node, "original_file_path");
        return semanticFrom(dts, resourcePath == null ? fallback : resourcePath + "#meta.dts");
    }

    private static String displayName(JsonNode dts) {
        JsonNode value = field(dts, "displayName", "display_name");
        if (value == null) return null;
        if (!value.isTextual() || value.asText().isBlank() || value.asText().trim().length() > 256) {
            throw new DbtModelArchiveInspectService.ArchiveInspectionException("MODEL_IMPORT_META_INVALID", "displayName 必须为 1 至 256 个字符的业务名称");
        }
        return value.asText().trim();
    }

    private static String classificationFloor(JsonNode dts) {
        JsonNode value = field(dts, "classificationFloor", "classification_floor");
        if (value == null) return null;
        if (!value.isTextual() || com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel.parse(value.asText()) == null) {
            throw new DbtModelArchiveInspectService.ArchiveInspectionException("MODEL_IMPORT_META_INVALID", "classificationFloor 不是有效的数据密级");
        }
        return com.yuzhi.dts.common.security.SecurityLevelCatalog.requireDataLevel(value.asText()).code();
    }

    static SemanticMetadata sourceSemantics(
        SemanticMetadata declared, String inferredLayer, String inferredDomain, List<SourceRef> refs,
        String evidence, boolean technical
    ) {
        if (declared == null) {
            return new SemanticMetadata(null, inferredLayer, null, null, null, inferredDomain, refs,
                List.of(), Map.of(), null, null, evidence, technical);
        }
        return withStructuralSourceRefs(new SemanticMetadata(
            declared.modelType(), firstNonBlank(declared.layer(), inferredLayer), declared.grain(), declared.factShape(),
            declared.timeSemantics(), firstNonBlank(declared.domainCode(), inferredDomain), declared.sourceRefs(),
            declared.consumptionScenarios(), declared.fieldRoles(), declared.dimensionStrategy(),
            declared.dimensionDefinitionCode(), declared.dimensionDefinition(), declared.overrideSource(),
            technical || declared.technicalOnly() || "STG".equalsIgnoreCase(declared.modelType()),
            declared.groupKeys(), declared.previousKeys(), declared.valueSource(), declared.displayName(), declared.classificationFloor()
        ), refs);
    }

    static SemanticMetadata semanticFrom(JsonNode dts, String overrideSource) {
        if (dts == null || !dts.isObject()) {
            return null;
        }
        JsonNode grain = dts.path("grain");
        JsonNode time = field(dts, "timeSemantics", "time_semantics");
        return new SemanticMetadata(
            text(dts, "modelType", "model_type"),
            text(dts, "layer", "target_layer"),
            grain.isObject() ? new Grain(text(grain, "statement"), strings(grain.path("keys"))) : null,
            text(dts, "factShape", "fact_shape"),
            time != null && time.isObject() ? new TimeSemantics(text(time, "type"), strings(time.path("fields"))) : null,
            text(dts, "domainCode", "domain_code"),
            sourceRefs(field(dts, "sourceRefs", "source_refs")),
            strings(field(dts, "consumptionScenarios", "consumption_scenarios")),
            stringMap(field(dts, "fieldRoles", "field_roles")),
            text(dts, "dimensionStrategy", "dimension_strategy"),
            text(dts, "dimensionDefinitionCode", "dimension_definition_code"),
            dimensionDefinition(field(dts, "dimensionDefinition", "dimension_definition")),
            firstNonBlank(text(dts, "overrideSource", "override_source"), overrideSource),
            booleanValue(dts, "technicalOnly", "technical_only"),
            PackageGroupKeys.of(
                text(dts, "businessProcessKey", "business_process_key"),
                text(dts, "dataMartKey", "data_mart_key"),
                text(dts, "subjectDomainKey", "subject_domain_key")
            ),
            strings(field(dts, "previousKeys", "previous_keys")),
            metaValueSources(dts),
            displayName(dts),
            classificationFloor(dts)
        );
    }


    private static Map<String, String> metaValueSources(JsonNode dts) {
        Map<String, String> sources = new TreeMap<>();
        for (String[] names : List.of(
            new String[] {"modelType", "model_type"}, new String[] {"layer", "target_layer"},
            new String[] {"domainCode", "domain_code"}, new String[] {"grain", "grain"},
            new String[] {"businessProcessKey", "business_process_key"}, new String[] {"dataMartKey", "data_mart_key"},
            new String[] {"subjectDomainKey", "subject_domain_key"}, new String[] {"fieldRoles", "field_roles"},
            new String[] {"dimensionDefinitionCode", "dimension_definition_code"},
            new String[] {"displayName", "display_name"}, new String[] {"classificationFloor", "classification_floor"}
        )) {
            JsonNode value = field(dts, names);
            if (value != null && !value.isNull() && (!value.isTextual() || !value.asText().isBlank())) sources.put(names[0], "PACKAGE_META");
        }
        return Map.copyOf(sources);
    }


    private static DimensionDefinitionBlueprint dimensionDefinition(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        List<DimensionAttributeBlueprint> attributes = new ArrayList<>();
        JsonNode attributeNodes = field(node, "attributes");
        if (attributeNodes != null && attributeNodes.isArray()) {
            attributeNodes.forEach(attribute -> {
                if (attribute != null && attribute.isObject()) {
                    attributes.add(
                        new DimensionAttributeBlueprint(
                            text(attribute, "code"),
                            text(attribute, "name"),
                            text(attribute, "definition"),
                            booleanValue(attribute, "primaryKey", "primary_key"),
                            text(attribute, "standardRef", "standard_ref"),
                            text(attribute, "standardVersion", "standard_version"),
                            attribute.path("order").asInt(0)
                        )
                    );
                }
            });
        }
        return new DimensionDefinitionBlueprint(
            text(node, "name"),
            text(node, "abbreviation"),
            text(node, "definition"),
            List.copyOf(attributes)
        );
    }


    private static List<SourceRef> sourceRefs(JsonNode sourceRefs) {
        if (sourceRefs == null || !sourceRefs.isArray()) {
            return List.of();
        }
        List<SourceRef> result = new ArrayList<>();
        sourceRefs.forEach(source -> {
            if (source.isObject()) {
                result.add(new SourceRef(text(source, "kind"), text(source, "ref"), text(source, "layer")));
            }
        });
        return List.copyOf(result);
    }


    private static Map<String, String> stringMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return Map.of();
        }
        Map<String, String> result = new TreeMap<>();
        node.fields().forEachRemaining(entry -> {
            String value = entry.getValue().isNull() ? null : entry.getValue().asText();
            if (value != null && !value.isBlank()) {
                result.put(entry.getKey(), value);
            }
        });
        return Map.copyOf(result);
    }


    private static boolean booleanValue(JsonNode node, String... names) {
        JsonNode value = field(node, names);
        return value != null && value.asBoolean(false);
    }


    static SemanticMetadata withStructuralSourceRefs(SemanticMetadata semantics, List<SourceRef> structuralRefs) {
        if (semantics == null || structuralRefs == null || structuralRefs.isEmpty()) {
            return semantics;
        }
        Map<String, SourceRef> merged = new TreeMap<>();
        structuralRefs.forEach(source -> merged.put(source.ref(), source));
        if (semantics.sourceRefs() != null) {
            semantics
                .sourceRefs()
                .stream()
                .filter(source -> source != null && source.ref() != null && !source.ref().isBlank())
                .forEach(source -> merged.put(source.ref(), source));
        }
        return new SemanticMetadata(
            semantics.modelType(),
            semantics.layer(),
            semantics.grain(),
            semantics.factShape(),
            semantics.timeSemantics(),
            semantics.domainCode(),
            List.copyOf(merged.values()),
            semantics.consumptionScenarios(),
            semantics.fieldRoles(),
            semantics.dimensionStrategy(),
            semantics.dimensionDefinitionCode(),
            semantics.dimensionDefinition(),
            semantics.overrideSource(),
            semantics.technicalOnly(),
            semantics.groupKeys(),
            semantics.previousKeys(),
            semantics.valueSource(),
            semantics.displayName(),
            semantics.classificationFloor()
        );
    }

}
