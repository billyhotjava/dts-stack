package com.yuzhi.dts.common.ingestion;

import java.util.List;
import java.util.Map;

/** Resolves the configured schema for unqualified ingestion table names. */
public final class IngestionWriterSchema {

    private IngestionWriterSchema() {}

    public static String configuredSchema(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return null;
        }
        String schema = text(config.get("schema"));
        if (schema != null) {
            return schema;
        }
        if (config.get("schemas") instanceof List<?> schemas && !schemas.isEmpty()) {
            schema = text(schemas.getFirst());
            if (schema != null) {
                return schema;
            }
        }
        return config.get("connection") instanceof Map<?, ?> connection ? text(connection.get("schema")) : null;
    }

    private static String text(Object value) {
        String trimmed = value == null ? "" : value.toString().trim();
        return trimmed.isBlank() ? null : trimmed;
    }
}
