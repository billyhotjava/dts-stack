package com.yuzhi.dts.ingestion.service.etl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Carries the worksheet's original row position alongside the business values. */
final class ManagedExcelRowPlan {
    private ManagedExcelRowPlan() {}

    @SuppressWarnings("unchecked")
    static void configure(Map<String, Object> job, Map<String, Object> source) {
        if (source == null || source.get("_fileId") == null || !(source.get("_fileLanding") instanceof Map<?, ?>)) return;
        if (!(job.get("job") instanceof Map<?, ?> body) || !(body.get("content") instanceof List<?> contents)
            || contents.size() != 1 || !(contents.getFirst() instanceof Map<?, ?> content)
            || !(content.get("reader") instanceof Map<?, ?> reader)
            || !(content.get("writer") instanceof Map<?, ?> writer)) {
            throw new IllegalStateException("FILE_ROW_REFERENCE_JOB_INVALID");
        }
        if (!"excelreader".equalsIgnoreCase(String.valueOf(reader.get("name")))
            || !"postgresqlwriter".equalsIgnoreCase(String.valueOf(writer.get("name")))) return;
        if (!(source.get("_fileColumns") instanceof List<?> sourceColumns) || sourceColumns.isEmpty()
            || !(reader.get("parameter") instanceof Map<?, ?> readerParameters)
            || !(writer.get("parameter") instanceof Map<?, ?> writerParameters)
            || !(writerParameters.get("column") instanceof List<?> columns)) {
            throw new IllegalStateException("FILE_ROW_REFERENCE_COLUMNS_REQUIRED");
        }
        String rowColumn = "\"" + DtsOdsTechnicalColumns.ROW_NUMBER + "\"";
        ((Map<String, Object>) readerParameters).put("sourceRowNumberKind", "WORKSHEET_ROW");
        ((Map<String, Object>) readerParameters).put("sourceRowNumberContractVersion", 1);
        ((Map<String, Object>) readerParameters).put("sourceLimits", Map.of(
            "maxBytes", FileParsingLimits.EXCEL_BYTES,
            "maxExpandedBytes", FileParsingLimits.MAX_EXPANDED_EXCEL_BYTES,
            "maxZipEntries", FileParsingLimits.MAX_EXCEL_ZIP_ENTRIES));
        var result = new ArrayList<Object>(columns);
        if (columns.size() == sourceColumns.size() + 1 && rowColumn.equals(columns.getLast())) {
            ((Map<String, Object>) readerParameters).put("includeSourceRowNumber", true);
            return;
        }
        if (columns.size() != sourceColumns.size())
            throw new IllegalStateException("FILE_ROW_REFERENCE_COLUMN_MISMATCH：文件读取与目标字段数量不一致");
        result.add(rowColumn);
        ((Map<String, Object>) writerParameters).put("column", result);
        ((Map<String, Object>) readerParameters).put("includeSourceRowNumber", true);
    }
}
