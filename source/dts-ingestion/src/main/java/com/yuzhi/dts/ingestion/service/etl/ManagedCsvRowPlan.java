package com.yuzhi.dts.ingestion.service.etl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Selects the managed CSV reader whose positions include headers, empty records and skipped records. */
final class ManagedCsvRowPlan {
    private ManagedCsvRowPlan() {}

    @SuppressWarnings("unchecked")
    static void configure(Map<String, Object> job, Map<String, Object> source) {
        if (source == null || source.get("_fileId") == null || !(source.get("_fileLanding") instanceof Map<?, ?>)
            || !"csv".equalsIgnoreCase(String.valueOf(source.get("_fileType")))) return;
        if (!(job.get("job") instanceof Map<?, ?> body) || !(body.get("content") instanceof List<?> contents)
            || contents.size() != 1 || !(contents.getFirst() instanceof Map<?, ?> content)
            || !(content.get("reader") instanceof Map<?, ?> reader) || !(content.get("writer") instanceof Map<?, ?> writer)) {
            throw new IllegalStateException("FILE_ROW_REFERENCE_JOB_INVALID");
        }
        String readerName = String.valueOf(reader.get("name"));
        if (!("txtfilereader".equalsIgnoreCase(readerName) || "dtscsvreader".equalsIgnoreCase(readerName))
            || !"postgresqlwriter".equalsIgnoreCase(String.valueOf(writer.get("name")))) return;
        if (!(source.get("_fileColumns") instanceof List<?> sourceColumns) || sourceColumns.isEmpty()
            || !(reader.get("parameter") instanceof Map<?, ?> readerParameters)
            || !(readerParameters.get("column") instanceof List<?> projection) || projection.isEmpty()
            || !(writer.get("parameter") instanceof Map<?, ?> writerParameters)
            || !(writerParameters.get("column") instanceof List<?> columns)) {
            throw new IllegalStateException("FILE_ROW_REFERENCE_COLUMNS_REQUIRED");
        }
        String rowColumn = "\"" + DtsOdsTechnicalColumns.ROW_NUMBER + "\"";
        if (columns.size() == projection.size()) {
            var result = new ArrayList<Object>(columns);
            result.add(rowColumn);
            ((Map<String, Object>) writerParameters).put("column", result);
        } else if (columns.size() != projection.size() + 1 || !rowColumn.equals(columns.getLast())) {
            throw new IllegalStateException("FILE_ROW_REFERENCE_COLUMN_MISMATCH：文件读取与目标字段数量不一致");
        }
        var parameters = (Map<String, Object>) readerParameters;
        parameters.put("sourceColumnCount", sourceColumns.size());
        parameters.put("includeSourceRowNumber", true);
        parameters.put("sourceRowNumberKind", "CSV_RECORD");
        parameters.put("sourceRowNumberContractVersion", 1);
        parameters.put("sourceLimits", Map.of(
            "maxRecords", FileParsingLimits.MAX_ROWS + 1,
            "maxColumns", FileParsingLimits.MAX_COLUMNS,
            "maxCells", FileParsingLimits.MAX_CELLS,
            "maxCellChars", FileParsingLimits.MAX_CELL_CHARS,
            "maxTextChars", FileParsingLimits.MAX_TEXT_CHARS,
            "maxBytes", FileParsingLimits.CSV_BYTES));
        var configuredReader = new LinkedHashMap<>((Map<String, Object>) reader);
        configuredReader.put("name", "dtscsvreader");
        ((Map<String, Object>) content).put("reader", configuredReader);
    }
}
