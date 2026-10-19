package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.StandardBinding;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewIssue;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Severity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Projects a declared package minimum into the existing field levels and checks the final merged projection.
 * Classification ordering and publication remain owned by SecurityLevelCatalog / ModelClassificationPublishGate. */
final class ModelImportClassificationFloor {
    private ModelImportClassificationFloor() {}

    static List<StandardBinding> completeBindings(PackageModel model, List<StandardBinding> bindings) {
        DataSecurityLevel floor = floor(model);
        if (floor == null) return bindings;
        List<StandardBinding> result = new ArrayList<>();
        Set<String> covered = new HashSet<>();
        for (StandardBinding binding : bindings) {
            String level = binding.securityLevel();
            if (level != null && !level.isBlank()) {
                if (!SecurityLevelCatalog.isDataAtLeast(level, floor.code())) {
                    throw invalid(binding.fieldName() + " 的确认密级不能低于 classificationFloor " + floor.code());
                }
                level = SecurityLevelCatalog.requireDataLevel(level).code();
            } else level = floor.code();
            result.add(new StandardBinding(binding.fieldName(), binding.standardElementId(), binding.standardElementVersion(),
                binding.referenceCode(), binding.referenceCodeVersion(), binding.measurementUnitId(), binding.measurementUnitVersion(), level));
            covered.add(binding.fieldName());
        }
        for (var column : model.columns() == null ? List.<com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column>of() : model.columns()) {
            if (covered.add(column.name())) result.add(new StandardBinding(column.name(), null, null, null, null, null, null, floor.code()));
        }
        return List.copyOf(result);
    }

    /** Use the existing field-level three-way merge paths for declared minima and confirmations. */
    static JsonNode incomingProjection(PackageModel model, JsonNode projection) {
        if (floor(model) == null || !(projection instanceof ObjectNode object)) return projection;
        ObjectNode result = object.deepCopy();
        Map<String, String> levels = new HashMap<>();
        result.path("standardBindings").forEach(binding ->
            merge(levels, binding.path("fieldName").asText(), binding.path("securityLevel").asText(null)));
        result.path("fields").forEach(field -> {
            if (field instanceof ObjectNode column) {
                String name = field.path("name").asText();
                merge(levels, name, field.path("securityLevel").asText(null));
                String level = levels.get(name);
                if (level != null) column.put("securityLevel", level);
            }
        });
        return result;
    }

    static List<PreviewIssue> projectionIssues(PackageModel model, JsonNode projection) {
        DataSecurityLevel floor = floor(model);
        if (floor == null) return List.of();
        Map<String, String> levels = new HashMap<>();
        List<String> names = new ArrayList<>();
        if (projection != null) {
            for (JsonNode field : projection.path("fields")) {
                String name = field.path("name").asText();
                if (name.isBlank()) continue;
                names.add(name);
                merge(levels, name, field.path("securityLevel").asText(null));
            }
            for (JsonNode binding : projection.path("standardBindings")) {
                merge(levels, binding.path("fieldName").asText(), binding.path("securityLevel").asText(null));
            }
        }
        List<String> missing = names.stream().filter(name ->
            DataSecurityLevel.parse(levels.get(name)) == null
                || !SecurityLevelCatalog.isDataAtLeast(levels.get(name), floor.code())
        ).toList();
        if (!names.isEmpty() && missing.isEmpty()) return List.of();
        String detail = names.isEmpty() ? "模型尚无可确认的字段契约"
            : missing.size() + " 个字段低于下限：" + String.join("、", missing.subList(0, Math.min(20, missing.size())));
        return List.of(new PreviewIssue(
            "MODEL_IMPORT_CLASSIFICATION_FLOOR_REQUIRED", Severity.ERROR,
            "$.package.models[" + model.dbtUniqueId() + "].semantics.classificationFloor", model.dbtUniqueId(),
            "最终合并结果必须满足包内密级下限 " + floor.labelZh() + "；" + detail,
            "提高字段密级后重新预览；有治理冲突时可选择采用导入值。缺少字段时请先补齐离线字段契约"
        ));
    }

    private static void merge(Map<String, String> levels, String name, String value) {
        DataSecurityLevel parsed = DataSecurityLevel.parse(value);
        if (!name.isBlank() && parsed != null) levels.merge(name, parsed.code(), SecurityLevelCatalog::maxDataCode);
    }

    private static DataSecurityLevel floor(PackageModel model) {
        String value = model.semantics() == null ? null : model.semantics().classificationFloor();
        if (value == null || value.isBlank()) return null;
        try { return SecurityLevelCatalog.requireDataLevel(value); }
        catch (IllegalArgumentException invalid) { throw invalid("classificationFloor 不是有效的数据密级"); }
    }

    private static ModelSpecImportPreviewException invalid(String message) {
        return new ModelSpecImportPreviewException("MODEL_IMPORT_SEMANTIC_OVERRIDE_INVALID", message, Kind.BAD_REQUEST, null);
    }
}
