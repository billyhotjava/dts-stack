package com.yuzhi.dts.platform.service.modeling;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One metadata-to-model conversion policy; unknown or lossy conversions require a decision. */
public final class ModelFieldImportTypes {
    private ModelFieldImportTypes() {}
    public record Conversion(String modelType, List<String> warnings) {}
    public static Conversion inspect(String raw, Boolean nullable) {
        String type = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        String base = type.replaceAll("\\(.*\\)", "").trim();
        List<String> warnings = new ArrayList<>();
        String mapped = switch (base) {
            case "string", "text", "varchar", "character varying", "char", "character", "nvarchar", "nchar" -> "STRING";
            case "boolean", "bool" -> "BOOLEAN";
            case "smallint", "int2", "integer", "int", "int4", "tinyint" -> "INT";
            case "bigint", "int8" -> "BIGINT";
            case "decimal", "numeric", "number", "float", "float4", "float8", "double", "double precision", "real" -> "DECIMAL";
            case "date" -> "DATE";
            case "timestamp", "timestamp without time zone", "datetime" -> "TIMESTAMP";
            case "timestamptz", "timestamp with time zone" -> "TIMESTAMPTZ";
            case "json", "jsonb" -> "JSONB";
            default -> null;
        };
        if (mapped == null) warnings.add("不支持自动转换此类型，请明确选择目标类型");
        if ("DECIMAL".equals(mapped)) warnings.add("请确认数值精度、标度及范围符合目标类型");
        if (type.contains("(") && "STRING".equals(mapped)) warnings.add("目标字符串类型不保留来源长度约束");
        if (nullable == null) warnings.add("来源未提供允许为空信息，请明确确认");
        return new Conversion(mapped, List.copyOf(warnings));
    }
}
