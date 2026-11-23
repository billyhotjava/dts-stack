package com.yuzhi.dts.platform.service.modeling.imports.reconciliation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.DriftAction;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.DriftDecision;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.DriftInput;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.FieldConflict;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.RenameMapping;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Pure three-way decision engine; business metadata is retained independently of technical drift. */
@Component
public class ModelSpecImportThreeWayReconciler {

    private static final Set<String> PRESERVED_BUSINESS_FIELDS = Set.of(
        "planId",
        "domainId",
        "modelType",
        "layer",
        "name",
        "businessName",
        "description",
        "businessDefinition",
        "implementationMode",
        "businessActivityRef",
        "consumptionScenario",
        "grain",
        "factShape",
        "timeSemantics",
        "dimensionRefs",
        "metricRefs",
        "generationStrategy",
        "dimensionProfile",
        "dimensionDefinitionRef",
        "dataMartId",
        "businessProcessId",
        "subjectDomainId",
        "variantCode",
        "implementationPolicy",
        "governanceBindings"
    );
    private static final Set<String> PRESERVED_FIELD_BUSINESS_FIELDS = Set.of(
        "displayName",
        "role",
        "securityLevel",
        "dimensionAttributeCode",
        "redundant",
        "redundancySourceRef"
    );

    /**
     * Governance attributes merged field by field against the accepted package values (S106 F5-T02). Structural
     * references (plan, domain, model type, implementation, dimension pins) stay with the platform as before.
     */
    static final List<String> MERGED_BUSINESS_FIELDS = List.of(
        "domainId",
        "name",
        "businessName",
        "description",
        "businessDefinition",
        "layer",
        "businessActivityRef",
        "consumptionScenario",
        "grain",
        "factShape",
        "timeSemantics",
        "generationStrategy",
        "dataMartId",
        "businessProcessId",
        "subjectDomainId"
    );
    /**
     * Required structural attributes and update-coalesced platform references that an absent incoming value
     * must never clear: omitting them on re-import means "not re-specified", and ModelSpecSnapshotCodec.asCreate
     * likewise preserves the current platform value on null updates.
     */
    private static final Set<String> NON_CLEARABLE_MERGED_FIELDS = Set.of(
        "domainId",
        "name",
        "layer",
        "dataMartId",
        "businessProcessId",
        "subjectDomainId"
    );
    static final List<String> MERGED_FIELD_ATTRIBUTES = List.of("displayName", "role", "securityLevel", "dimensionAttributeCode");
    public static final String KEEP_CURRENT = "KEEP_CURRENT";
    public static final String ACCEPT_INCOMING = "ACCEPT_INCOMING";

    private final ObjectMapper objectMapper;

    public ModelSpecImportThreeWayReconciler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public DriftDecision evaluate(DriftInput input) {
        Objects.requireNonNull(input, "input is required");
        JsonNode proposed = preserveBusinessSemantics(input.currentModelSpec(), input.incomingModelSpec());
        if (input.base() == null) {
            return new DriftDecision(DriftAction.CONFLICT, "BASE_CHECKPOINT_MISSING", false, proposed);
        }
        List<FieldConflict> conflicts = new ArrayList<>();
        if (input.base().acceptedBusiness() != null && proposed instanceof ObjectNode merged) {
            mergeBusiness(input.base().acceptedBusiness(), input.currentModelSpec(), input.incomingModelSpec(), merged, input.fieldResolutions(), conflicts);
        }
        boolean mappingChanged =
            input.currentMapping().modelSpecRevision() != input.base().mappedModelSpecRevision() ||
            !Objects.equals(input.currentMapping().modelSpecEtag(), input.base().mappedModelSpecEtag());
        if (mappingChanged && !input.mappingRevalidated()) {
            return new DriftDecision(DriftAction.BLOCKED_REMAP, "MAPPING_STALE", true, proposed, conflicts);
        }

        boolean externalChanged = !Objects.equals(
            input.incomingExternalChecksum(),
            input.base().acceptedExternalChecksum()
        );
        boolean internalChanged = !Objects.equals(
            input.currentTechnical().implementationChecksum(),
            input.base().acceptedImplementationChecksum()
        );
        if (!externalChanged && !internalChanged) {
            return new DriftDecision(DriftAction.SKIP, "NO_CHANGE", mappingChanged, proposed, conflicts);
        }
        if (!externalChanged) {
            return new DriftDecision(DriftAction.SKIP, "CURRENT_ONLY_CHANGED", mappingChanged, proposed, conflicts);
        }
        if (!internalChanged) {
            return new DriftDecision(DriftAction.UPDATE, "INCOMING_ONLY_CHANGED", mappingChanged, proposed, conflicts);
        }
        if (Objects.equals(input.currentTechnical().implementationChecksum(), input.incomingExternalChecksum())) {
            return new DriftDecision(DriftAction.SKIP, "CONVERGED_CHANGE", mappingChanged, proposed, conflicts);
        }
        return new DriftDecision(DriftAction.CONFLICT, "BOTH_CHANGED_DIVERGED", mappingChanged, proposed, conflicts);
    }

    /** Renames are accepted only as an explicit one-to-one identity decision. */
    public Map<String, String> validateRenameMappings(List<RenameMapping> mappings) {
        if (mappings == null || mappings.isEmpty()) return Map.of();
        if (mappings.size() > ModelSpecImportReconciliationContract.MAX_ITEMS) {
            throw new IllegalArgumentException("Rename mapping exceeds 200 items");
        }
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        java.util.HashSet<String> targets = new java.util.HashSet<>();
        for (RenameMapping mapping : mappings) {
            Objects.requireNonNull(mapping, "Rename mapping cannot be null");
            if (result.putIfAbsent(mapping.oldUniqueId(), mapping.newUniqueId()) != null || !targets.add(mapping.newUniqueId())) {
                throw new IllegalArgumentException("Rename mappings must be bijective");
            }
        }
        return Map.copyOf(result);
    }

    /** The governance values a package carries, recorded with the accepted checkpoint as the next merge base. */
    public static ObjectNode businessSnapshot(ObjectMapper objectMapper, JsonNode modelSpec) {
        ObjectNode snapshot = objectMapper.createObjectNode();
        if (modelSpec == null || !modelSpec.isObject()) return snapshot;
        for (String field : MERGED_BUSINESS_FIELDS) {
            JsonNode value = modelSpec.get(field);
            if (value != null && !value.isNull()) snapshot.set(field, value.deepCopy());
        }
        ObjectNode fields = snapshot.putObject("fields");
        modelSpec.path("fields").forEach(field -> {
            String name = field.path("name").asText(null);
            if (name == null || name.isBlank() || fields.has(name.trim())) return;
            ObjectNode attributes = fields.putObject(name.trim());
            for (String attribute : MERGED_FIELD_ATTRIBUTES) {
                JsonNode value = field.get(attribute);
                if (value != null && !value.isNull()) attributes.set(attribute, value.deepCopy());
            }
        });
        return snapshot;
    }

    /**
     * Three-way merge of governance values: a value only the package changed is taken from the package, a value only
     * the platform changed is kept, and a value both changed differently is a conflict that keeps the platform value
     * unless ACCEPT_INCOMING was chosen for its path.
     */
    private void mergeBusiness(
        JsonNode base,
        JsonNode current,
        JsonNode incoming,
        ObjectNode merged,
        Map<String, String> resolutions,
        List<FieldConflict> conflicts
    ) {
        if (current == null || incoming == null) return;
        for (String field : MERGED_BUSINESS_FIELDS) {
            // Already realigned to the package (its referenced fields changed): nothing left to merge or report.
            if (same(merged.get(field), incoming.get(field))) continue;
            if (NON_CLEARABLE_MERGED_FIELDS.contains(field) && isEmpty(incoming.get(field))) continue;
            JsonNode chosen = decide(field, base.get(field), current.get(field), incoming.get(field), resolutions, conflicts);
            if (chosen == null) continue;
            if (chosen.isMissingNode()) merged.remove(field);
            else merged.set(field, chosen.deepCopy());
        }
        Map<String, JsonNode> currentFields = fieldsByName(current);
        Map<String, JsonNode> incomingFields = fieldsByName(incoming);
        JsonNode baseFields = base.path("fields");
        merged.path("fields").forEach(field -> {
            if (!(field instanceof ObjectNode target)) return;
            String name = field.path("name").asText("").trim();
            JsonNode currentField = currentFields.get(name);
            JsonNode incomingField = incomingFields.get(name);
            JsonNode baseField = baseFields.get(name);
            if (currentField == null || incomingField == null || baseField == null) return;
            for (String attribute : MERGED_FIELD_ATTRIBUTES) {
                JsonNode chosen = decide(
                    "fields." + name + "." + attribute,
                    baseField.get(attribute),
                    currentField.get(attribute),
                    incomingField.get(attribute),
                    resolutions,
                    conflicts
                );
                if (chosen == null) continue;
                if (chosen.isMissingNode()) target.remove(attribute);
                else target.set(attribute, chosen.deepCopy());
            }
        });
    }

    /** Null keeps what preserveBusinessSemantics chose (the platform value); otherwise the incoming value (missing = absent). */
    private static JsonNode decide(
        String path,
        JsonNode base,
        JsonNode current,
        JsonNode incoming,
        Map<String, String> resolutions,
        List<FieldConflict> conflicts
    ) {
        if (same(current, incoming) || same(incoming, base)) return null;
        JsonNode incomingValue = incoming == null || incoming.isNull() ? com.fasterxml.jackson.databind.node.MissingNode.getInstance() : incoming;
        if (same(current, base)) return incomingValue;
        String resolution = ACCEPT_INCOMING.equals(resolutions.get(path)) ? ACCEPT_INCOMING : KEEP_CURRENT;
        conflicts.add(new FieldConflict(path, copy(base), copy(current), copy(incoming), resolution));
        return ACCEPT_INCOMING.equals(resolution) ? incomingValue : null;
    }

    private static boolean same(JsonNode left, JsonNode right) {
        boolean leftEmpty = isEmpty(left);
        boolean rightEmpty = isEmpty(right);
        return leftEmpty || rightEmpty ? leftEmpty && rightEmpty : left.equals(right);
    }

    private static boolean isEmpty(JsonNode value) {
        return value == null || value.isNull() || value.isMissingNode();
    }

    private static JsonNode copy(JsonNode value) {
        return value == null || value.isMissingNode() ? null : value.deepCopy();
    }

    private static Map<String, JsonNode> fieldsByName(JsonNode spec) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        spec.path("fields").forEach(field -> {
            String name = field.path("name").asText(null);
            if (name != null && !name.isBlank()) result.putIfAbsent(name.trim(), field);
        });
        return result;
    }

    private JsonNode preserveBusinessSemantics(JsonNode current, JsonNode incoming) {
        ObjectNode merged = incoming != null && incoming.isObject()
            ? ((ObjectNode) incoming).deepCopy()
            : objectMapper.createObjectNode();
        if (current == null || !current.isObject()) return merged;
        ObjectNode business = (ObjectNode) current;
        for (String field : PRESERVED_BUSINESS_FIELDS) {
            JsonNode value = business.get(field);
            if (value != null) merged.set(field, value.deepCopy());
        }
        realignFieldReferences(incoming, merged);
        preserveFieldSemantics(business, merged);
        preserveStandardBindings(business, merged);
        return merged;
    }

    /**
     * Grain keys and time fields name concrete fields. When the package renamed or dropped a field they
     * reference, the preserved value no longer describes the incoming contract (the lifecycle gate then
     * rejects every compile), so the package's own grain / time semantics are taken instead.
     */
    private static void realignFieldReferences(JsonNode incoming, ObjectNode merged) {
        if (incoming == null || !incoming.isObject()) return;
        Set<String> fieldNames = new LinkedHashSet<>();
        merged.path("fields").forEach(field -> {
            if (field.path("name").isTextual()) fieldNames.add(field.path("name").asText());
        });
        if (fieldNames.isEmpty()) return;
        realign(incoming, merged, "grain", "keys", fieldNames);
        realign(incoming, merged, "timeSemantics", "fields", fieldNames);
    }

    private static void realign(JsonNode incoming, ObjectNode merged, String property, String names, Set<String> fieldNames) {
        JsonNode preserved = merged.path(property).path(names);
        if (!preserved.isArray()) return;
        for (JsonNode name : preserved) {
            if (!name.isTextual() || !fieldNames.contains(name.asText())) {
                JsonNode replacement = incoming.get(property);
                if (replacement == null) merged.remove(property);
                else merged.set(property, replacement.deepCopy());
                return;
            }
        }
    }

    private void preserveStandardBindings(ObjectNode current, ObjectNode incoming) {
        JsonNode currentFields = current.path("fields");
        JsonNode incomingFields = incoming.path("fields");
        JsonNode currentBindings = current.path("standardBindings");
        JsonNode incomingBindings = incoming.path("standardBindings");
        if (!currentFields.isArray() || !incomingFields.isArray() || !currentBindings.isArray() || !incomingBindings.isArray()) {
            if (current.has("standardBindings")) incoming.set("standardBindings", currentBindings.deepCopy());
            return;
        }
        Set<String> currentNames = new LinkedHashSet<>();
        Set<String> incomingNames = new LinkedHashSet<>();
        currentFields.forEach(field -> currentNames.add(field.path("name").asText(null)));
        incomingFields.forEach(field -> incomingNames.add(field.path("name").asText(null)));
        ArrayNode bindings = objectMapper.createArrayNode();
        Set<String> retainedNames = new LinkedHashSet<>();
        currentBindings.forEach(binding -> {
            String name = binding.path("fieldName").asText(null);
            // Remove bindings only for fields actually removed by this import. Keep malformed
            // existing bindings visible to the final contract validation instead of hiding them.
            if (name == null || incomingNames.contains(name) || !currentNames.contains(name)) {
                bindings.add(binding.deepCopy());
                retainedNames.add(name);
            }
        });
        incomingBindings.forEach(binding -> {
            String name = binding.path("fieldName").asText(null);
            // The preview resolver supplies explicitly confirmed bindings for added/unbound
            // fields. Existing field governance always takes precedence over package metadata.
            if (name == null || !retainedNames.contains(name)) bindings.add(binding.deepCopy());
        });
        incoming.set("standardBindings", bindings);
    }

    private void preserveFieldSemantics(ObjectNode current, ObjectNode incoming) {
        JsonNode currentFields = current.get("fields");
        JsonNode incomingFields = incoming.get("fields");
        if (currentFields == null || !currentFields.isArray() || incomingFields == null || !incomingFields.isArray()) {
            return;
        }
        Map<String, JsonNode> currentByName = new LinkedHashMap<>();
        currentFields.forEach(field -> {
            String name = field.path("name").asText(null);
            if (name != null && !name.isBlank()) currentByName.putIfAbsent(name.trim(), field);
        });
        ArrayNode fields = objectMapper.createArrayNode();
        incomingFields.forEach(field -> {
            if (!field.isObject()) {
                fields.add(field.deepCopy());
                return;
            }
            ObjectNode retained = ((ObjectNode) field).deepCopy();
            JsonNode currentField = currentByName.get(field.path("name").asText(""));
            if (currentField != null && currentField.isObject()) {
                for (String businessField : PRESERVED_FIELD_BUSINESS_FIELDS) {
                    JsonNode value = currentField.get(businessField);
                    if (value != null) retained.set(businessField, value.deepCopy());
                }
            }
            fields.add(retained);
        });
        incoming.set("fields", fields);
    }
}
