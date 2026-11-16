package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Locale;

/**
 * How a managed file batch treats the rows its own task wrote before. One uploaded file is one batch.
 * REPLACE keeps only the task's latest batch. APPEND keeps earlier files and replaces only what an
 * earlier run of the same file (same hash) wrote, so a re-run never duplicates rows. Rows written by
 * other tasks are never touched. A plan without a mode is REPLACE.
 */
public enum FileLoadMode {
    REPLACE,
    REPLACE_SCOPE,
    APPEND;

    public static FileLoadMode from(Object raw) {
        String text = raw == null ? "" : raw.toString().trim().toLowerCase(Locale.ROOT);
        return switch (text) {
            case "", "replace" -> REPLACE;
            case "replace_scope" -> REPLACE_SCOPE;
            case "append" -> APPEND;
            default -> throw new IllegalStateException("文件写入方式无效");
        };
    }

    public static FileLoadMode of(JsonNode sourceConfig) {
        if (sourceConfig == null) {
            return REPLACE;
        }
        JsonNode value = sourceConfig.path("_fileLanding").path("loadMode");
        return from(value.isMissingNode() || value.isNull() ? null : value.asText());
    }
}
