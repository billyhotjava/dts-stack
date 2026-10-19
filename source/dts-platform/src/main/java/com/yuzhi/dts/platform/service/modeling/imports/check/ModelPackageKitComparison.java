package com.yuzhi.dts.platform.service.modeling.imports.check;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelImportTypeCompatibility;
import com.yuzhi.dts.platform.service.modeling.imports.contract.DtsMetaSpecification;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelImportToolIdentity;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck.Finding;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Advisory platform-state approximation against the explicit exported kit; never claims live authorization. */
final class ModelPackageKitComparison {
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private ModelPackageKitComparison() {}

    static JsonNode read(Path path) throws IOException {
        byte[] bytes;
        try (var input = Files.newInputStream(path)) { bytes = input.readNBytes(MAX_BYTES + 1); }
        if (bytes.length > MAX_BYTES) throw new IOException("kit-manifest.json 超过 32 MiB");
        JsonNode kit = new ObjectMapper().readTree(bytes);
        if (kit == null || !kit.isObject() || !kit.path("kitVersion").isTextual()) throw new IOException("开发包清单格式无效");
        return kit;
    }

    private static final int MAX_FINDINGS = 200;

    static List<Finding> check(ModelPackage modelPackage, JsonNode kit) {
        if (kit == null) return List.of();
        List<Finding> findings = new ArrayList<>();
        if (kit.path("schemaVersion").asInt(1) > DtsMetaSpecification.CURRENT_VERSION) {
            findings.add(new Finding("WARNING", "MODEL_IMPORT_KIT_SCHEMA_NEWER", null,
                "开发包规范版本较新，只按当前工具已知规则核对；平台状态以导入预览为准"));
        }
        if (ModelImportToolIdentity.differs(kit.path("platformVersion").asText(null), kit.path("platformCommit").asText(null))) {
            findings.add(new Finding("WARNING", "MODEL_IMPORT_KIT_TOOL_VERSION_MISMATCH", null,
                "开发包与校验工具的发布版本不同，请从目标平台重新下载配套工具；平台预览仍会复核"));
        }
        if (!kit.path("sources").isArray()) {
            findings.add(new Finding("WARNING", "MODEL_IMPORT_KIT_SNAPSHOT_UNAVAILABLE", null,
                "此旧版开发包清单不含来源结构快照，只能执行通用规则；请重新导出开发包以核对来源"));
            return List.copyOf(findings);
        }
        Map<String, JsonNode> byAsset = new HashMap<>(), byName = new HashMap<>();
        for (JsonNode source : kit.path("sources")) {
            putUnique(byAsset, source.path("assetKey").asText(), source);
            putUnique(byName, source.path("namespace").asText() + "." + source.path("name").asText(), source);
        }
        for (var source : modelPackage.sources()) {
            String[] parts = source.dbtUniqueId().split("\\.", 4);
            String name = parts.length == 4 ? parts[2] + "." + parts[3] : source.name();
            JsonNode declared = source.assetKey() == null ? byName.get(name) : byAsset.get(source.assetKey());
            if (declared == null || declared.isMissingNode()) {
                findings.add(new Finding("WARNING", "MODEL_IMPORT_KIT_SOURCE_UNRESOLVED", source.dbtUniqueId(),
                    "来源不在开发包快照中或匹配不唯一；请在平台显式确认新来源"));
                continue;
            }
            Map<String, String> columns = new HashMap<>();
            for (JsonNode column : declared.path("columns")) columns.put(column.path("name").asText(), column.path("dataType").asText(null));
            if (columns.isEmpty()) continue; // Connection sources without harvested columns cannot prove a field absence.
            List<String> missing = new ArrayList<>(), changed = new ArrayList<>();
            for (var column : source.columns() == null ? List.<com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column>of() : source.columns()) {
                if (!columns.containsKey(column.name())) missing.add(column.name());
                else if (column.dataType() != null && columns.get(column.name()) != null &&
                    !ModelImportTypeCompatibility.matches(column.dataType(), columns.get(column.name()))) changed.add(column.name());
            }
            if (!missing.isEmpty()) findings.add(new Finding("ERROR", "MODEL_IMPORT_KIT_COLUMN_MISSING", source.dbtUniqueId(),
                "开发包快照缺少所声明字段：" + limited(missing)));
            if (!changed.isEmpty()) findings.add(new Finding("WARNING", "MODEL_IMPORT_KIT_COLUMN_TYPE_CHANGED", source.dbtUniqueId(),
                "字段类型与开发包快照不同：" + limited(changed) + "；请以平台当前来源结构为准"));
        }
        if (findings.size() <= MAX_FINDINGS) return List.copyOf(findings);
        // Every source is examined; only the listing is cut. The notice keeps the worst hidden severity so that
        // dropped warnings never fail the check and a dropped error still does.
        List<Finding> hidden = findings.subList(MAX_FINDINGS - 1, findings.size());
        String severity = hidden.stream().anyMatch(finding -> "ERROR".equals(finding.severity())) ? "ERROR" : "WARNING";
        List<Finding> shown = new ArrayList<>(findings.subList(0, MAX_FINDINGS - 1));
        shown.add(new Finding(severity, "MODEL_IMPORT_KIT_FINDINGS_TRUNCATED", null,
            "来源快照问题超过展示上限，另有 " + hidden.size() + " 项未列出；请先修复已列问题再重新核对"));
        return List.copyOf(shown);
    }

    private static void putUnique(Map<String, JsonNode> values, String key, JsonNode value) {
        if (key == null || key.isBlank()) return;
        if (values.containsKey(key)) values.put(key, com.fasterxml.jackson.databind.node.MissingNode.getInstance());
        else values.put(key, value);
    }

    private static String limited(List<String> values) {
        return String.join("、", values.subList(0, Math.min(20, values.size()))) + (values.size() > 20 ? " 等，共 " + values.size() + " 个" : "");
    }
}
