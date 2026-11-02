package com.yuzhi.dts.ingestion.service.etl;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SQL identifier folding, not case-insensitive matching: quoted names refer to distinct PG objects.
 */
final class PostgresWriterIdentity {
    private PostgresWriterIdentity() {}

    record Relation(String schema, String table) {}

    static Relation parse(String value, String defaultSchema) {
        if (value == null || value.length() > 260) throw invalid();
        List<String> parts = new ArrayList<>();
        boolean quoted = false;
        int start = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '"') {
                if (quoted && i + 1 < value.length() && value.charAt(i + 1) == '"') i++;
                else quoted = !quoted;
            } else if (ch == '.' && !quoted) {
                parts.add(value.substring(start, i));
                start = i + 1;
            }
        }
        if (quoted) throw invalid();
        parts.add(value.substring(start));
        if (parts.size() > 2) throw invalid();
        String schema = parts.size() == 2 ? identifier(parts.getFirst()) : defaultSchema;
        String table = identifier(parts.getLast());
        if (schema == null || !schema.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) throw invalid();
        return new Relation(schema, table);
    }

    private static String identifier(String text) {
        String value = text.trim();
        boolean quoted = value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2;
        if (quoted) value = value.substring(1, value.length() - 1).replace("\"\"", "\"");
        if (!value.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) throw invalid();
        return quoted ? value : value.toLowerCase(Locale.ROOT);
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException(
                "MODEL_INGESTION_TARGET_IDENTITY_REQUIRED：无法确定实际写入表，请核对数据库、schema和表名");
    }
}
