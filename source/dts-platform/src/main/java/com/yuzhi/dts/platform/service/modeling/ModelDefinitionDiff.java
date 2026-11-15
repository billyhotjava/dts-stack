package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Read-only design comparison; attention flags require review and never authorize DDL or data execution. */
public final class ModelDefinitionDiff {
    private ModelDefinitionDiff() {}

    public enum ChangeKind { ADDED, REMOVED, MODIFIED }
    public enum AttentionScope { STRUCTURE, SECURITY, REFERENCES, RULES }
    public record Attention(AttentionScope scope, String code, String message) {}
    public record Change(String path, String section, ChangeKind kind, JsonNode beforeValue, JsonNode afterValue,
        List<Attention> attention) {}
    public record Page(int totalChanges, int totalAttentionChanges, boolean structureReviewRequired, int offset, int limit,
        Integer nextOffset, List<Change> content) {}

    /** Pagination is validated at the API owner; totals and attention are computed over the entire comparison. */
    public static Page between(JsonNode before, JsonNode after, int offset, int limit) {
        List<Change> changes = new ArrayList<>();
        Map<String, JsonNode> oldFields = fields(before.get("fields"));
        Map<String, JsonNode> newFields = fields(after.get("fields"));
        Set<String> names = new TreeSet<>(oldFields.keySet());
        names.addAll(newFields.keySet());
        for (String name : names) {
            diff("/fields/" + escape(name), oldFields.get(name), newFields.get(name), changes);
        }
        var oldOrder = JsonNodeFactory.instance.arrayNode();
        var newOrder = JsonNodeFactory.instance.arrayNode();
        oldFields.keySet().forEach(oldOrder::add);
        newFields.keySet().forEach(newOrder::add);
        if (!oldOrder.equals(newOrder)) add("/fieldsOrder", oldOrder, newOrder, changes);

        Set<String> roots = keys(before, after);
        roots.remove("fields");
        for (String root : roots) diff("/" + escape(root), before.get(root), after.get(root), changes);
        changes.sort(Comparator.comparing(Change::path));
        int totalAttention = (int) changes.stream().filter(change -> !change.attention().isEmpty()).count();
        boolean structureReview = changes.stream().flatMap(change -> change.attention().stream())
            .anyMatch(attention -> attention.scope() == AttentionScope.STRUCTURE);
        int start = Math.min(offset, changes.size());
        int end = start + Math.min(limit, changes.size() - start);
        return new Page(changes.size(), totalAttention, structureReview, offset, limit,
            end < changes.size() ? end : null, List.copyOf(changes.subList(start, end)));
    }

    private static Map<String, JsonNode> fields(JsonNode fields) {
        Map<String, JsonNode> indexed = new LinkedHashMap<>();
        if (fields == null) return indexed;
        if (!fields.isArray()) throw ambiguousFields();
        for (JsonNode field : fields) {
            JsonNode name = field.get("name");
            if (name == null || !name.isTextual() || name.asText().isBlank() || indexed.containsKey(name.asText())) {
                throw ambiguousFields();
            }
            indexed.put(name.asText(), field);
        }
        return indexed;
    }

    private static ModelSpecException ambiguousFields() {
        return new ModelSpecException("MODEL_REVISION_FIELDS_AMBIGUOUS",
            "历史字段标识缺失或重复，无法可靠比较，请先核对设计快照", ModelSpecException.Kind.CONFLICT);
    }

    private static void diff(String path, JsonNode before, JsonNode after, List<Change> changes) {
        if (Objects.equals(before, after)) return;
        if (before != null && after != null && before.isObject() && after.isObject()) {
            for (String key : keys(before, after)) diff(path + "/" + escape(key), before.get(key), after.get(key), changes);
        } else if (before != null && after != null && before.isArray() && after.isArray()) {
            for (int i = 0; i < Math.max(before.size(), after.size()); i++) {
                diff(path + "/" + i, before.get(i), after.get(i), changes);
            }
        } else {
            add(path, before, after, changes);
        }
    }

    private static Set<String> keys(JsonNode before, JsonNode after) {
        Set<String> keys = new TreeSet<>();
        before.fieldNames().forEachRemaining(keys::add);
        after.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private static void add(String path, JsonNode before, JsonNode after, List<Change> changes) {
        ChangeKind kind = before == null ? ChangeKind.ADDED : after == null ? ChangeKind.REMOVED : ChangeKind.MODIFIED;
        changes.add(new Change(path, section(path), kind, before, after, attention(path, kind, before, after)));
    }

    private static List<Attention> attention(String path, ChangeKind kind, JsonNode before, JsonNode after) {
        if (path.equals("/fieldsOrder")) return attention(AttentionScope.STRUCTURE, "FIELD_ORDER_CHANGED", "字段顺序变化，部署时需核对目标列序");
        if (path.startsWith("/fields/")) {
            boolean wholeField = path.indexOf('/', "/fields/".length()) < 0;
            if (wholeField && kind == ChangeKind.REMOVED) {
                return attention(AttentionScope.STRUCTURE, "FIELD_REMOVED", "移除字段需确认存量结构迁移和下游影响");
            }
            if (wholeField && kind == ChangeKind.ADDED) {
                JsonNode nullable = after.get("nullable");
                return nullable != null && nullable.isBoolean() && !nullable.booleanValue()
                    ? attention(AttentionScope.STRUCTURE, "REQUIRED_FIELD_ADDED", "新增非空字段，存量数据需确认填充方式")
                    : attention(AttentionScope.STRUCTURE, "FIELD_ADDED", "新增字段，部署前需核对目标结构");
            }
            String property = path.substring(path.lastIndexOf('/') + 1);
            return switch (property) {
                case "displayName", "description" -> List.of();
                case "dataType" -> attention(AttentionScope.STRUCTURE, "FIELD_TYPE_CHANGED", "字段类型变化，部署前需核对类型转换与存量数据");
                case "nullable" -> before != null && before.isBoolean() && before.booleanValue() &&
                    after != null && after.isBoolean() && !after.booleanValue()
                    ? attention(AttentionScope.STRUCTURE, "NULLABILITY_TIGHTENED", "字段改为非空，需先核对存量空值与填充策略")
                    : attention(AttentionScope.STRUCTURE, "NULLABILITY_CHANGED", "空值约束变化，需核对目标字段约束");
                case "securityLevel" -> attention(AttentionScope.SECURITY, "SECURITY_LEVEL_CHANGED", "字段密级变化，需核对来源继承与访问范围");
                case "role" -> text(before).equals("KEY") || text(after).equals("KEY")
                    ? attention(AttentionScope.STRUCTURE, "KEY_CONTRACT_CHANGED", "主键角色变化，需核对粒度键和目标约束")
                    : attention(AttentionScope.RULES, "FIELD_ROLE_CHANGED", "字段角色变化，需核对模型粒度和加工规则");
                default -> attention(AttentionScope.RULES, "FIELD_DEFINITION_CHANGED", "字段定义变化，需核对关联规则");
            };
        }
        String root = path.substring(1).split("/", 2)[0];
        if (root.equals("description") || root.equals("consumptionScenario")) return List.of();
        if (Set.of("name", "layer", "warehouseLayerCode", "modelType", "materialization").contains(root)) {
            return attention(AttentionScope.STRUCTURE, "STORAGE_DECLARATION_CHANGED", "模型标识或存储声明变化，需核对结构部署计划");
        }
        if (root.equals("domainId") || root.equals("planId")) {
            return attention(AttentionScope.SECURITY, "OWNERSHIP_SCOPE_CHANGED", "模型归属变化，需重新核对维护与读取范围");
        }
        if (root.equals("standardBindings")) {
            return path.endsWith("/securityLevel")
                ? attention(AttentionScope.SECURITY, "SECURITY_LEVEL_CHANGED", "字段标准密级变化，需核对访问范围")
                : attention(AttentionScope.REFERENCES, "STANDARD_REFERENCE_CHANGED", "标准引用变化，需核对引用版本和字段契约");
        }
        if (Set.of("sourceRefs", "dependsOn", "dimensionRefs", "metricRefs").contains(root)) {
            return attention(AttentionScope.REFERENCES, "INPUT_REFERENCE_CHANGED", "来源或模型引用变化，需按固定版本核对加工依赖");
        }
        return attention(AttentionScope.RULES, "MODEL_RULE_CHANGED", "设计规则变化，需核对加工与部署适用性");
    }

    private static List<Attention> attention(AttentionScope scope, String code, String message) {
        return List.of(new Attention(scope, code, message));
    }

    private static String section(String path) {
        if (path.startsWith("/fields")) return "FIELDS";
        if (path.startsWith("/standardBindings")) return "STANDARDS";
        if (path.startsWith("/sourceRefs") || path.startsWith("/dependsOn") || path.startsWith("/dimensionRefs") || path.startsWith("/metricRefs")) return "REFERENCES";
        return "DESIGN";
    }

    private static String text(JsonNode value) {
        return value == null ? "" : value.asText();
    }

    private static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }
}
