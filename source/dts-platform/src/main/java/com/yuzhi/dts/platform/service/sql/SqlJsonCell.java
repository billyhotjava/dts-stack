package com.yuzhi.dts.platform.service.sql;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.sql.dto.ColumnMetaDto;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.postgresql.util.PGobject;

/** Keeps database JSON text intact across JDBC, the result cache and downloads. */
final class SqlJsonCell {

    private SqlJsonCell() {}

    static String jsonType(Object type) {
        if ("json".equals(type)) return "json";
        if ("jsonb".equals(type)) return "jsonb";
        return null;
    }

    static Object fromJdbc(Object value) {
        return value instanceof PGobject pg && jsonType(pg.getType()) != null ? pg.getValue() : value;
    }

    private static String legacyType(Object value) {
        if (value instanceof Map<?, ?> map && map.size() == 3 && Boolean.FALSE.equals(map.get("null"))
            && map.get("value") instanceof String) {
            return jsonType(map.get("type"));
        }
        return null;
    }

    static String text(Object value, ColumnMetaDto column) {
        if (legacyType(value) != null) return (String) ((Map<?, ?>) value).get("value");
        if (jsonType(column.dataType()) != null && value instanceof String raw) return raw;
        return null;
    }

    static List<ColumnMetaDto> withLegacyTypes(List<ColumnMetaDto> columns, List<Map<String, Object>> rows) {
        return columns.stream().map(column -> {
            if (!"string".equals(column.dataType())) return column;
            return rows.stream().map(row -> legacyType(row.get(column.name()))).filter(java.util.Objects::nonNull)
                .findFirst().map(type -> new ColumnMetaDto(column.name(), type, column.nullable())).orElse(column);
        }).toList();
    }

    static Map<String, Object> unwrapLegacyRow(Map<String, Object> row) {
        Map<String, Object> result = new LinkedHashMap<>(row);
        result.replaceAll((key, value) -> legacyType(value) == null ? value : ((Map<?, ?>) value).get("value"));
        return result;
    }

    static void writeJson(ObjectMapper mapper, JsonGenerator generator, String raw) throws IOException {
        // Verify exactly one JSON value before emitting the original numeric lexemes and string escapes.
        try (var parser = mapper.getFactory().createParser(raw)) {
            if (parser.nextToken() == null) throw new IOException("查询结果包含空的 JSON 值");
            parser.skipChildren();
            if (parser.nextToken() != null) throw new IOException("查询结果包含多个 JSON 值");
        }
        generator.writeRawValue(raw);
    }
}
