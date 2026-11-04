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
            Map.entry("ODS_EXTRA_COLUMN", "实际表多出字段 %s，模型里没有声明"));

    /** Plain text for one code. */
    public static String text(String code) {
        if (code == null) return "";
        int colon = code.indexOf(':');
        String base = colon < 0 ? code : code.substring(0, colon);
        String field = colon < 0 ? "" : code.substring(colon + 1);
        if (base.endsWith("_STALE") || base.endsWith("_CHANGED") && !base.equals("ODS_PHYSICAL_OBJECT_CHANGED"))
            return RECHECK;
        String text = TEXT.get(base);
        if (text == null) return "字段结构不兼容，请核对下方声明与实际结构";
        return text.contains("%s") ? text.formatted(field) : text;
    }

    public static List<String> texts(List<String> codes) {
        return codes.stream().map(OdsBlockerText::text).toList();
    }
}
