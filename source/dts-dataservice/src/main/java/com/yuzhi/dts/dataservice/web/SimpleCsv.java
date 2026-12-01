package com.yuzhi.dts.dataservice.web;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sprint113 S8/T01: RFC 4180 CSV serializer with UTF-8 BOM. Supports single data API queries ({@code rows}),
 * batch results ({@code results}), metadata/dict lists ({@code items}/{@code columns}/{@code assets}/{@code codes}),
 * and flat key-value payloads.
 */
final class SimpleCsv {

    static final String UTF8_BOM = "\uFEFF";
    static final String CRLF = "\r\n";
    private static final List<String> LIST_KEYS = List.of("items", "columns", "assets", "codes", "data");

    private SimpleCsv() {}

    static String of(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return UTF8_BOM;
        }
        if (payload.get("results") instanceof List<?> results) {
            return ofBatch(results);
        }
        if (payload.get("rows") instanceof List<?> rows) {
            List<?> headers = payload.get("headers") instanceof List<?> h ? h : null;
            return ofRows(headers, rows);
        }
        for (String key : LIST_KEYS) {
            if (payload.get(key) instanceof List<?> list) {
                return ofRows(null, list);
            }
        }
        return ofRows(null, List.of(payload));
    }

    static String ofRows(List<?> rows) {
        return ofRows(null, rows);
    }

    static String ofRows(List<?> headers, List<?> rows) {
        Set<String> columns = new LinkedHashSet<>();
        if (headers != null) {
            for (Object h : headers) {
                if (h != null) {
                    columns.add(String.valueOf(h));
                }
            }
        }
        List<Map<String, Object>> normalized = new ArrayList<>();
        if (rows != null) {
            for (Object item : rows) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (entry.getKey() == null) {
                            continue;
                        }
                        String key = String.valueOf(entry.getKey());
                        columns.add(key);
                        copy.put(key, entry.getValue());
                    }
                    normalized.add(copy);
                } else if (item != null) {
                    columns.add("value");
                    Map<String, Object> single = new LinkedHashMap<>();
                    single.put("value", item);
                    normalized.add(single);
                }
            }
        }
        return renderTable(columns, normalized);
    }

    static byte[] toUtf8Bytes(Map<String, Object> payload) {
        return of(payload).getBytes(StandardCharsets.UTF_8);
    }

    static String escapeCell(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value);
        boolean needsQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ',' || c == '"' || c == '\r' || c == '\n') {
                needsQuotes = true;
                break;
            }
        }
        if (!needsQuotes) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() + 4);
        sb.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                sb.append("\"\"");
            } else {
                sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String ofBatch(List<?> results) {
        if (results.isEmpty()) {
            return UTF8_BOM;
        }
        boolean wrappedBatch = false;
        for (Object item : results) {
            if (item instanceof Map<?, ?> map && map.get("data") instanceof Map<?, ?>) {
                wrappedBatch = true;
                break;
            }
        }
        if (!wrappedBatch) {
            return ofRows(null, results);
        }
        Set<String> columns = new LinkedHashSet<>();
        columns.add("_batchIndex");
        List<Map<String, Object>> flatRows = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            Object item = results.get(i);
            if (!(item instanceof Map<?, ?> entry) || !(entry.get("data") instanceof Map<?, ?> data)) {
                continue;
            }
            Object batchIndex = entry.get("index") != null ? entry.get("index") : i;
            if (data.get("headers") instanceof List<?> headers) {
                for (Object h : headers) {
                    if (h != null) {
                        columns.add(String.valueOf(h));
                    }
                }
            }
            if (data.get("rows") instanceof List<?> subRows) {
                for (Object sub : subRows) {
                    if (!(sub instanceof Map<?, ?> rowMap)) {
                        continue;
                    }
                    Map<String, Object> flat = new LinkedHashMap<>();
                    flat.put("_batchIndex", batchIndex);
                    for (Map.Entry<?, ?> e : rowMap.entrySet()) {
                        if (e.getKey() == null) {
                            continue;
                        }
                        String key = String.valueOf(e.getKey());
                        columns.add(key);
                        flat.put(key, e.getValue());
                    }
                    flatRows.add(flat);
                }
            }
        }
        if (columns.size() <= 1 && flatRows.isEmpty()) {
            return UTF8_BOM;
        }
        return renderTable(columns, flatRows);
    }

    private static String renderTable(Set<String> columns, List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder(UTF8_BOM);
        if (columns.isEmpty()) {
            return sb.toString();
        }
        List<String> colList = List.copyOf(columns);
        for (int i = 0; i < colList.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escapeCell(colList.get(i)));
        }
        sb.append(CRLF);
        for (Map<String, Object> row : rows) {
            for (int i = 0; i < colList.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(escapeCell(row.get(colList.get(i))));
            }
            sb.append(CRLF);
        }
        return sb.toString();
    }
}
