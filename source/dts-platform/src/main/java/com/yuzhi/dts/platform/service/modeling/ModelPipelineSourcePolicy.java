package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Admission of executable pipeline sources. Design-only draft persistence does not invoke this policy. */
@Component
public final class ModelPipelineSourcePolicy {
    private final ModelFieldSourcePreviewService previews;
    public ModelPipelineSourcePolicy(ModelFieldSourcePreviewService previews) { this.previews = previews; }

    public void validate(String tenant, ModelSpecContract.ModelSpecView owner, List<ImplementationInput> inputs, Object raw) {
        if (ModelTransformPipeline.isOrchestrationPipeline(raw)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> orchestrationPipeline = (Map<String, Object>) raw;
            boolean sourceFree = ModelImplementationInputPolicy.isPipelineOrchestration(
                inputs != null && !inputs.isEmpty() ? inputs.getFirst().mode() : null,
                inputs
            );
            ModelTransformPipeline.validateOrchestrationSourceCoverage(orchestrationPipeline, sourceFree ? 0 : inputs.size());
            if (sourceFree) {
                return;
            }
            Map<String, ModelFieldSourcePreviewService.Field> fields = loadAuthorizedSourceFields(tenant, owner, inputs);
            validateOrchestrationSources(owner, orchestrationPipeline, fields);
            return;
        }
        var plan = ModelTransformPipeline.read(raw);
        ModelTransformPipeline.validateSourceCoverage(plan, inputs.size());
        Map<String, ModelFieldSourcePreviewService.Field> fields = loadAuthorizedSourceFields(tenant, owner, inputs);
        Set<String> needed = new HashSet<>();
        collect(plan, plan.output(), needed);
        Map<String, Map<String, Integer>> levels = new HashMap<>();
        for (var node : plan.nodes()) {
            if (!needed.contains(node.id())) continue;
            Map<String, Integer> result = new LinkedHashMap<>();
            Map<String, Integer> input = node.inputs().isEmpty() ? Map.of() : levels.get(node.inputs().getFirst());
            switch (node.kind()) {
                case SOURCE -> {
                    int index = ((Number) node.config().get("inputIndex")).intValue();
                    for (var row : rows(node.config().get("fields"))) {
                        String ref = "src_" + index + "." + row.get("sourceField");
                        var actual = require(fields, ref);
                        if (!ModelFieldPhysicalTypeContract.postgresTypesMatch((String) row.get("dataType"), actual.rawType())) {
                            throw invalid("SOURCE_TYPE_CHANGED", "步骤 " + node.id() + " 的来源字段类型不匹配，请重新核对字段目录");
                        }
                        result.put((String) row.get("name"), sourceRank(fields, ref));
                    }
                }
                case BASELINE -> result.putAll(baselineLevels(node, plan, fields));
                case MAP -> {
                    for (var row : rows(node.config().get("fields"))) result.put((String) row.get("name"), input.get((String) row.get("sourceField")));
                }
                case FILTER -> {
                    int control = 0;
                    for (var row : rows(node.config().get("filters"))) control = Math.max(control, input.get((String) row.get("field")));
                    for (var field : input.entrySet()) result.put(field.getKey(), Math.max(field.getValue(), control));
                }
                case DEDUP -> {
                    int control = controls(node.config(), input, true);
                    for (var field : input.entrySet()) result.put(field.getKey(), Math.max(field.getValue(), control));
                }
                case JOIN -> {
                    var left = levels.get(node.inputs().get(0)); var right = levels.get(node.inputs().get(1));
                    int control = 0;
                    for (var row : rows(node.config().get("conditions"))) {
                        control = Math.max(control, Math.max(left.get((String) row.get("leftField")), right.get((String) row.get("rightField"))));
                    }
                    for (var row : rows(node.config().get("fields"))) {
                        int value = ("LEFT".equals(row.get("side")) ? left : right).get((String) row.get("field"));
                        result.put((String) row.get("name"), Math.max(value, control));
                    }
                }
                case AGGREGATE -> {
                    int grouped = 0;
                    for (Object key : (List<?>) node.config().get("groupBy")) grouped = Math.max(grouped, input.get(key));
                    for (Object key : (List<?>) node.config().get("groupBy")) result.put((String) key, grouped);
                    for (var row : rows(node.config().get("aggregations"))) {
                        int value = "*".equals(row.get("sourceField")) ? highest(input) : input.get((String) row.get("sourceField"));
                        result.put((String) row.get("name"), Math.max(value, grouped));
                    }
                }
                case UNION -> {
                    int distinctControl = Boolean.TRUE.equals(node.config().get("all")) ? 0 :
                        node.inputs().stream().map(levels::get).mapToInt(ModelPipelineSourcePolicy::highest).max().orElse(0);
                    for (var field : plan.fields().get(node.id())) {
                        int value = distinctControl;
                        for (String parent : node.inputs()) value = Math.max(value, levels.get(parent).getOrDefault(field.name(), 0));
                        result.put(field.name(), value);
                    }
                }
                case WINDOW -> {
                    result.putAll(input);
                    for (var row : rows(node.config().get("columns"))) {
                        String function = (String) row.get("function");
                        int control = controls(node.config(), input, !Set.of("RANK", "DENSE_RANK").contains(function));
                        int value = Set.of("SUM", "AVG").contains(function) ? input.get((String) row.get("sourceField")) : 0;
                        result.put((String) row.get("name"), Math.max(value, control));
                    }
                }
                case SORT -> {
                    int control = 0;
                    for (var row : rows(node.config().get("orderBy"))) {
                        Integer level = input.get((String) row.get("field"));
                        control = Math.max(control, level == null ? UNKNOWN : level);
                    }
                    for (var field : input.entrySet()) {
                        Integer value = field.getValue();
                        result.put(field.getKey(), Math.max(value == null ? UNKNOWN : value, control));
                    }
                }
                case SPLIT -> {
                    String mode = node.config().get("mode") instanceof String m ? m : "COLUMN_SPLIT";
                    if ("COLUMN_SPLIT".equals(mode)) {
                        String sourceField = node.config().get("sourceField") instanceof String sf ? sf : null;
                        boolean keepSource = !Boolean.FALSE.equals(node.config().get("keepSource"));
                        Integer sourceLevel = sourceField == null ? null : input.get(sourceField);
                        result.putAll(input);
                        if (!keepSource && sourceField != null) {
                            result.remove(sourceField);
                        }
                        if (sourceLevel != null && node.config().get("targets") instanceof List<?> targets) {
                            for (Object target : targets) {
                                if (target instanceof String targetName && !targetName.isBlank()) {
                                    result.put(targetName, sourceLevel);
                                }
                            }
                        }
                    } else if ("BRANCH_SPLIT".equals(mode)) {
                        String selectedBranch = node.config().get("selectedBranch") instanceof String s ? s.trim() : "";
                        boolean evaluateAll = selectedBranch.isEmpty() || "ELSE".equals(selectedBranch);
                        int control = 0;
                        for (var branch : rows(node.config().get("branches"))) {
                            if (!evaluateAll && !selectedBranch.equals(branch.get("key"))) {
                                continue;
                            }
                            for (var filter : rows(branch.get("filters"))) {
                                Integer level = input.get((String) filter.get("field"));
                                control = Math.max(control, level == null ? UNKNOWN : level);
                            }
                        }
                        for (var field : input.entrySet()) {
                            Integer value = field.getValue();
                            result.put(field.getKey(), Math.max(value == null ? UNKNOWN : value, control));
                        }
                    }
                }
                case TARGET -> {
                    for (Object name : (List<?>) node.config().get("fields")) result.put((String) name, input.get(name));
                }
            }
            levels.put(node.id(), result);
        }
        for (var field : owner.fields()) {
            Integer required = levels.get(plan.output()).get(field.name());
            if (required == null || required == UNKNOWN) throw invalid("SOURCE_CLASSIFICATION_REQUIRED",
                "字段 " + field.name() + " 依赖的来源密级尚未确认，请先核对字段目录");
            int rank = SecurityLevelCatalog.dataRank(field.securityLevel());
            if (SecurityLevelCatalog.DataSecurityLevel.parse(field.securityLevel()) == null || rank < required) {
                throw invalid("OUTPUT_CLASSIFICATION_CONFLICT", "字段 " + field.name() + " 的密级未确认或低于加工依赖，请检查字段设置");
            }
        }
    }

    private Map<String, ModelFieldSourcePreviewService.Field> loadAuthorizedSourceFields(
        String tenant,
        ModelSpecContract.ModelSpecView owner,
        List<ImplementationInput> inputs
    ) {
        Map<String, ModelFieldSourcePreviewService.Field> fields = new LinkedHashMap<>();
        Map<ImplementationInput, ModelFieldSourcePreviewService.Preview> sourceMetadata = new HashMap<>();
        for (int index = 0; index < inputs.size(); index++) {
            var input = inputs.get(index);
            var physical = input instanceof PhysicalAssetInput pin ? pin : null;
            var upstream = input instanceof UpstreamModelInput pin ? pin : null;
            if (physical == null && upstream == null) throw invalid("SOURCE_KIND", "多步骤加工需要固定的实际来源");
            var preview = sourceMetadata.computeIfAbsent(input, ignored -> previews.preview(tenant, new ModelFieldSourcePreviewService.Request(
                physical == null ? "UPSTREAM_MODEL" : "PHYSICAL_ASSET", null, owner.planId(),
                physical == null ? null : physical.sourceBindingId(), physical == null ? null : physical.resolvedVersion(),
                upstream == null ? null : upstream.modelSpecId(), upstream == null ? null : upstream.revision(), upstream == null ? null : upstream.checksum(),
                owner.id(), owner.revision(), owner.checksum(), null, owner.modelType())));
            if (!preview.canAssociate()) throw invalid("SOURCE_UNAVAILABLE", "来源字段不可用或当前模型不允许使用此来源");
            for (var field : preview.fields()) fields.put("src_" + index + "." + field.name(), field);
        }
        return fields;
    }

    private void validateOrchestrationSources(
        ModelSpecContract.ModelSpecView owner,
        Map<String, Object> orchestrationPipeline,
        Map<String, ModelFieldSourcePreviewService.Field> fields
    ) {
        Object rawNodes = orchestrationPipeline.get("nodes");
        if (!(rawNodes instanceof List<?> nodes)) {
            return;
        }
        Map<String, Integer> ownerFieldRanks = new HashMap<>();
        int maxOwnerRank = -1;
        for (var ownerField : owner.fields()) {
            if (SecurityLevelCatalog.DataSecurityLevel.parse(ownerField.securityLevel()) != null) {
                int rank = SecurityLevelCatalog.dataRank(ownerField.securityLevel());
                ownerFieldRanks.put(ownerField.name(), rank);
                maxOwnerRank = Math.max(maxOwnerRank, rank);
            }
        }
        for (Object item : nodes) {
            if (!(item instanceof Map<?, ?> node) || !"SOURCE".equals(node.get("kind"))) {
                continue;
            }
            if (!(node.get("config") instanceof Map<?, ?> config) || config.containsKey("sourceRef")) {
                continue;
            }
            if (!(config.get("inputIndex") instanceof Number indexNumber)) {
                continue;
            }
            int index = indexNumber.intValue();
            String nodeId = node.get("id") instanceof String s ? s : "source";
            for (var row : rows(config.get("fields"))) {
                Object rawSourceField = row.get("sourceField");
                if (!(rawSourceField instanceof String sourceField) || sourceField.isBlank()) {
                    continue;
                }
                String ref = "src_" + index + "." + sourceField;
                var actual = require(fields, ref);
                Object declaredType = row.get("dataType");
                if (declaredType instanceof String typeText && !typeText.isBlank()
                    && !ModelFieldPhysicalTypeContract.postgresTypesMatch(typeText, actual.rawType())) {
                    throw invalid("SOURCE_TYPE_CHANGED", "步骤 " + nodeId + " 的来源字段类型不匹配，请重新核对字段目录");
                }
                int srcRank = sourceRank(fields, ref);
                if (srcRank == UNKNOWN) {
                    throw invalid("SOURCE_CLASSIFICATION_REQUIRED", "来源字段 " + sourceField + " 的密级尚未确认，请先核对字段目录");
                }
                String targetName = row.get("name") instanceof String n && !n.isBlank() ? n : sourceField;
                Integer allowedRank = ownerFieldRanks.get(targetName);
                int effectiveAllowed = allowedRank != null ? allowedRank : maxOwnerRank;
                if (effectiveAllowed >= 0 && srcRank > effectiveAllowed) {
                    throw invalid("OUTPUT_CLASSIFICATION_CONFLICT", "字段 " + targetName + " 的密级未确认或低于加工依赖，请检查字段设置");
                }
            }
        }
    }

    private static final int UNKNOWN = 10000;
    private static int highest(Map<String, Integer> values) { return values.values().stream().mapToInt(Integer::intValue).max().orElse(0); }
    private static int controls(Map<String, Object> config, Map<String, Integer> input, boolean withTies) {
        int result = 0;
        for (Object value : (List<?>) config.getOrDefault("partitionBy", List.of())) result = Math.max(result, input.get(value));
        for (var row : rows(config.get("orderBy"))) result = Math.max(result, input.get((String) row.get("field")));
        if (withTies) for (Object value : (List<?>) config.getOrDefault("tieBreakers", List.of())) result = Math.max(result, input.get(value));
        return result;
    }
    private static Map<String, Integer> baselineLevels(ModelTransformPipeline.Node node, ModelTransformPipeline.Plan plan,
        Map<String, ModelFieldSourcePreviewService.Field> fields) {
        @SuppressWarnings("unchecked") Map<String, Object> settings = (Map<String, Object>) node.config().get("settings");
        Map<String, String> mappings = new HashMap<>();
        for (var row : rows(node.config().get("fieldMappings"))) mappings.put((String) row.get("targetField"), (String) row.get("sourceField"));
        Map<String, String> aggregates = new HashMap<>();
        for (var row : rows(settings.get("aggregations"))) aggregates.put((String) row.get("targetField"), (String) row.get("sourceField"));
        List<String> controls = new ArrayList<>();
        for (var row : rows(settings.get("filters"))) controls.add(mapped(mappings, (String) row.get("field")));
        for (var row : rows(settings.get("joins"))) {
            controls.add((String) row.get("leftField")); controls.add((String) row.get("rightField"));
        }
        for (String key : List.of("groupBy", "deduplicateBy", "dedupBy")) {
            for (Object value : (List<?>) settings.getOrDefault(key, List.of())) controls.add(mapped(mappings, (String) value));
        }
        if (settings.get("deduplication") instanceof Map<?, ?> dedup) {
            for (var row : rows(dedup.get("orderBy"))) controls.add(mapped(mappings, (String) row.get("field")));
            for (Object value : (List<?>) dedup.get("tieBreakers")) controls.add(mapped(mappings, (String) value));
        }
        int control = controls.stream().mapToInt(ref -> sourceRank(fields, ref)).max().orElse(0);
        Map<String, Integer> result = new LinkedHashMap<>();
        for (var field : plan.fields().get(node.id())) {
            String ref = mapped(mappings, aggregates.getOrDefault(field.name(), field.name()));
            result.put(field.name(), Math.max(sourceRank(fields, ref), control));
        }
        return result;
    }
    private static int sourceRank(Map<String, ModelFieldSourcePreviewService.Field> fields, String ref) {
        String qualified = ref;
        if (!ref.contains(".")) {
            List<String> matches = fields.keySet().stream().filter(key -> key.endsWith("." + ref)).toList();
            if (matches.size() != 1) throw invalid("SOURCE_FIELD_AMBIGUOUS", "来源字段缺失或存在同名歧义，请明确来源");
            qualified = matches.getFirst();
        }
        var field = require(fields, qualified);
        return SecurityLevelCatalog.DataSecurityLevel.parse(field.securityLevel()) == null ? UNKNOWN : SecurityLevelCatalog.dataRank(field.securityLevel());
    }

    private static String mapped(Map<String, String> mappings, String field) { return mappings.getOrDefault(field, field); }
    private static ModelFieldSourcePreviewService.Field require(Map<String, ModelFieldSourcePreviewService.Field> fields, String ref) {
        var field = fields.get(ref);
        if (field == null) throw invalid("SOURCE_FIELD_NOT_FOUND", "步骤引用的来源字段不存在，请重新核对字段目录");
        return field;
    }
    private static void collect(ModelTransformPipeline.Plan plan, String id, Set<String> needed) {
        if (!needed.add(id)) return;
        plan.node(id).inputs().forEach(input -> collect(plan, input, needed));
    }
    private static List<Map<?, ?>> rows(Object raw) {
        if (raw == null) return List.of();
        List<Map<?, ?>> result = new ArrayList<>();
        for (Object value : (List<?>) raw) result.add((Map<?, ?>) value);
        return result;
    }
    private static ModelSpecException invalid(String reason, String message) {
        return new ModelSpecException("MODEL_IMPLEMENTATION_PIPELINE_" + reason, message, ModelSpecException.Kind.UNPROCESSABLE);
    }
}
