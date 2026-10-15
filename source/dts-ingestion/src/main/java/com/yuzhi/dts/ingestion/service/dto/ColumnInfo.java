package com.yuzhi.dts.ingestion.service.dto;

/**
 * Parsed file column. {@code label} keeps the original header text (e.g. Chinese) next to the generated SQL
 * name so CSV and Excel uploads show the same "文件字段" in the access wizard (S10DC-173).
 */
public record ColumnInfo(String name, String inferredType, int typeConfidence, String label) {
    public ColumnInfo(String name, String inferredType, int typeConfidence) {
        this(name, inferredType, typeConfidence, null);
    }
}
