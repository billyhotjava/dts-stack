package com.yuzhi.dts.platform.service.modeling.imports.validator;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.service.modeling.imports.validator.ModelPackageValidator.ValidationIssue;
import java.util.List;

/** Optional package defaults are checked without changing the legacy required-field contract. */
final class ModelPackageSemanticDefaultsValidator {
    private ModelPackageSemanticDefaultsValidator() {}

    static void validate(JsonNode node, String path, List<ValidationIssue> issues) {
        JsonNode displayName = node.get("displayName");
        if (displayName != null && !displayName.isNull() && (!displayName.isTextual() || displayName.asText().isBlank() || displayName.asText().length() > 256)) {
            issues.add(issue(path + ".displayName", "必须为 1 至 256 个字符的业务名称"));
        }
        JsonNode floor = node.get("classificationFloor");
        if (floor != null && !floor.isNull() && (!floor.isTextual()
            || com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel.parse(floor.asText()) == null)) {
            issues.add(issue(path + ".classificationFloor", "必须为有效的数据密级"));
        }
    }

    private static ValidationIssue issue(String path, String message) {
        return new ValidationIssue("MODEL_PACKAGE_SCHEMA_INVALID", path, message, "按 dts-model-package-v1.schema.json 修复");
    }
}
