package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What a re-import changes on an existing model (S106 F5-T01), computed from the current ModelSpec revision
 * snapshot and the proposed projection. It names changed attributes and fields only; SQL text is never
 * included, matching the preview display projection, and implementation change is reported as a flag.
 */
public final class ModelSpecImportChangeSummary {

    /** Model attributes an operator reviews on re-import; technical keys such as idempotency keys are excluded. */
    static final List<String> REVIEWED_ATTRIBUTES = List.of(
        "name",
        "description",
        "modelType",
        "layer",
        "warehouseLayerCode",
        "materialization",
        "domainId",
        "businessProcessId",
        "dataMartId",
        "subjectDomainId",
        "grain",
        "factShape",
        "timeSemantics",
        "sourceRefs",
        "dependsOn",
        "dimensionRefs",
        "standardBindings"
    );

    private ModelSpecImportChangeSummary() {}

    /** Returns null when neither the reviewed attributes, the fields nor the implementation changed. */
    public static ObjectNode summarize(ObjectMapper objectMapper, JsonNode current, JsonNode proposed, boolean implementationChanged) {
        if (current == null || proposed == null) {
            return null;
        }
        ArrayNode attributes = objectMapper.createArrayNode();
        for (String attribute : REVIEWED_ATTRIBUTES) {
            if (!Objects.equals(normalized(current.get(attribute)), normalized(proposed.get(attribute)))) {
                attributes.add(attribute);
            }
        }
        Map<String, JsonNode> currentFields = fieldsByName(current);
        Map<String, JsonNode> proposedFields = fieldsByName(proposed);
        ArrayNode added = objectMapper.createArrayNode();
        ArrayNode removed = objectMapper.createArrayNode();
        ArrayNode typeChanged = objectMapper.createArrayNode();
        ArrayNode otherwiseChanged = objectMapper.createArrayNode();
        proposedFields.forEach((name, field) -> {
            JsonNode before = currentFields.get(name);
            if (before == null) {
                added.add(name);
            } else if (!Objects.equals(text(before, "dataType"), text(field, "dataType"))) {
                typeChanged.add(
                    objectMapper.createObjectNode().put("name", name).put("from", text(before, "dataType")).put("to", text(field, "dataType"))
                );
            } else if (!Objects.equals(normalized(before), normalized(field))) {
                otherwiseChanged.add(name);
            }
        });
        currentFields.keySet().stream().filter(name -> !proposedFields.containsKey(name)).forEach(removed::add);
        if (
            attributes.isEmpty() &&
            added.isEmpty() &&
            removed.isEmpty() &&
            typeChanged.isEmpty() &&
            otherwiseChanged.isEmpty() &&
            !implementationChanged
        ) {
            return null;
        }
        ObjectNode summary = objectMapper.createObjectNode();
        summary.set("attributes", attributes);
        summary.set("fieldsAdded", added);
        summary.set("fieldsRemoved", removed);
        summary.set("fieldTypesChanged", typeChanged);
        summary.set("fieldsOtherwiseChanged", otherwiseChanged);
        summary.put("implementationChanged", implementationChanged);
        return summary;
    }

    private static Map<String, JsonNode> fieldsByName(JsonNode spec) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        JsonNode fields = spec.get("fields");
        if (fields != null && fields.isArray()) {
            fields.forEach(field -> {
                String name = text(field, "name");
                if (name != null) {
                    result.putIfAbsent(name, field);
                }
            });
        }
        return result;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    /** Missing, null and empty containers compare equal so absent optional attributes are not reported. */
    private static JsonNode normalized(JsonNode value) {
        if (value == null || value.isNull() || (value.isContainerNode() && value.isEmpty())) {
            return null;
        }
        return value;
    }
}
