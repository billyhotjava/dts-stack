package com.yuzhi.dts.platform.service.modeling;

import java.util.List;
import java.util.Map;

/**
 * The one place that turns ODS preparation codes into plain Chinese for users. Codes may carry a field name after a
 * colon (for example {@code ODS_EXTRA_COLUMN:remark}). Every "the data changed meanwhile" code shares one message.
 */
public final class OdsBlockerText {
    private OdsBlockerText() {}

    static final String RECHECK = "数据已变化，请重新检查";

    private static final Map<String, String> TEXT = Map.ofEntries(
            Map.entry("ODS_TARGET_ALREADY_OWNED", "该表正被另一个模型使用。请改用新表名，或先删除那个模型"),
            Map.entry("ODS_TARGET_DUPLICATE", "同一批次里有多个模型使用这张表"),
            Map.entry("ODS_TABLE_SELECTION_REQUIRED", "请在构建预检中为这张表选择维护方或兼容复用"),
            Map.entry("ODS_ADOPTION_FORBIDDEN", "变更目标表结构或维护方需要数仓管理范围授权"),
            Map.entry("ODS_TARGET_OWNERSHIP_REQUIRED", "该表已存在但不属于任何模型，请由数仓管理员核对后接管"),
            Map.entry("ODS_TARGET_REQUIRES_ORDINARY_TABLE", "目标不是普通表，需人工处理"),
            Map.entry("ODS_TARGET_REBUILDING", "本表或依赖表正在重建，请继续原重建作业"),
            Map.entry("ODS_TARGET_DEPENDENCIES_REQUIRE_REVIEW", "有视图或其他对象依赖这张表，需人工核对后再改结构"),
            Map.entry("ODS_PHYSICAL_OBJECT_CHANGED", "实际表已被替换，请重新核对管理归属和数据"),
            Map.entry("ODS_EMPTY_DATA_EVIDENCE_REQUIRED", "空表需要有效的接入完成记录，不能直接确认数据就绪"),
            Map.entry("ODS_COLUMN_TYPE_UNSUPPORTED", "字段 %s 的实际类型尚不支持，请核对下方结构；其他表可继续检查"),
            Map.entry("ODS_COLUMN_IDENTIFIER_UNSUPPORTED", "字段名 %s 不符合命名规则，请核对下方结构"),
            Map.entry("ODS_NEW_COLUMN_REQUIRES_DATA_PLAN", "新增字段 %s 不能为空，已有数据需要先补值，请核对下方结构"),
            Map.entry("ODS_COLUMN_NULLABILITY_DIFFERENCE", "字段 %s 是否允许为空与声明不一致"),
            Map.entry("ODS_COLUMN_KEY_DIFFERENCE", "字段 %s 的主键设置与声明不一致"),
            Map.entry("ODS_COLUMN_GENERATION_DIFFERENCE", "字段 %s 的自增设置与声明不一致"),
            Map.entry("ODS_COLUMN_DEFAULT_DIFFERENCE", "字段 %s 的默认值与声明不一致"),
            Map.entry("ODS_COLUMN_TYPE_DIFFERENCE", "字段 %s 的类型与声明不一致，且不能自动扩大"),
            Map.entry("ODS_EXTRA_COLUMN", "实际表多出字段 %s，模型里没有声明"),
            Map.entry("ODS_VIEW_REBUILD_FAILED", "依赖视图重建失败，本次修改已全部撤回，表结构未变"),
            Map.entry("ODS_VIEW_REBUILD_MISMATCH", "依赖视图重建后字段或权限与原来不一致，本次修改已全部撤回"));

    private static final String DEPENDENCIES = "ODS_TARGET_DEPENDENCIES_REQUIRE_REVIEW";
    private static final Map<String, String> DEPENDENCY_KINDS = Map.of(
            "VIEW", "视图",
            "VIEW_IN_USE", "被其他对象引用的视图",
            "MATERIALIZED_VIEW", "物化视图",
            "RULE", "规则",
            "FOREIGN_KEY", "外键所在表",
            "CONSTRAINT", "约束");

    /** Plain text for one code. */
    public static String text(String code) {
        if (code == null) return "";
        int colon = code.indexOf(':');
        String base = colon < 0 ? code : code.substring(0, colon);
        String field = colon < 0 ? "" : code.substring(colon + 1);
        if (base.equals(DEPENDENCIES) && !field.isEmpty()) return dependencies(field);
        if (base.endsWith("_STALE") || base.endsWith("_CHANGED") && !base.equals("ODS_PHYSICAL_OBJECT_CHANGED"))
            return RECHECK;
        String text = TEXT.get(base);
        if (text == null) return "字段结构不兼容，请核对下方声明与实际结构";
        return text.contains("%s") ? text.formatted(field) : text;
    }

    /** {@code KIND:schema.name;...;+N} → "物化视图 pm.mv、外键所在表 pm.child，另有 N 个". */
    private static String dependencies(String detail) {
        var names = new java.util.ArrayList<String>();
        String more = "";
        for (String item : detail.split(";")) {
            if (item.matches("\\+[0-9]+")) {
                more = "，另有 " + item.substring(1) + " 个";
                continue;
            }
            int colon = item.indexOf(':');
            String kind = colon < 0 ? null : DEPENDENCY_KINDS.get(item.substring(0, colon));
            names.add(kind == null ? item : kind + " " + item.substring(colon + 1));
        }
        return "以下对象依赖这张表，需人工核对后再改结构：" + String.join("、", names) + more;
    }

    public static List<String> texts(List<String> codes) {
        return codes.stream().map(OdsBlockerText::text).toList();
    }
}
