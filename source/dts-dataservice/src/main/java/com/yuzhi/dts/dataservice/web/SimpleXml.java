package com.yuzhi.dts.dataservice.web;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * XML form of open API results: preserves the single-query layout ({@code rows} of {@code col} elements) and
 * supports batch results ({@code results}), metadata lists, and data dictionary lists with full XML escaping
 * and tag-name sanitization (Sprint113 S8/T01).
 */
final class SimpleXml {

    private SimpleXml() {}

    static String of(Map<String, Object> payload) {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><response>");
        sb.append("<status>200</status>");
        if (payload == null) {
            return sb.append("</response>").toString();
        }
        if (payload.get("results") instanceof List<?> results) {
            appendBatch(sb, payload, results);
        } else if (payload.get("rows") instanceof List<?>) {
            appendQueryBody(sb, payload);
        } else {
            appendMapEntries(sb, payload);
        }
        sb.append("</response>");
        return sb.toString();
    }

    static byte[] toUtf8Bytes(Map<String, Object> payload) {
        return of(payload).getBytes(StandardCharsets.UTF_8);
    }

    private static void appendBatch(StringBuilder sb, Map<String, Object> payload, List<?> results) {
        Object count = payload.get("count");
        sb.append("<count>").append(escape(count != null ? count : results.size())).append("</count>");
        if (payload.get("maskedColumns") != null) {
            sb.append("<maskedColumns>").append(escape(payload.get("maskedColumns"))).append("</maskedColumns>");
        }
        sb.append("<results>");
        for (int i = 0; i < results.size(); i++) {
            Object item = results.get(i);
            if (item instanceof Map<?, ?> entry) {
                Object index = entry.get("index") != null ? entry.get("index") : i;
                sb.append("<result index=\"").append(escape(index)).append("\">");
                if (entry.get("data") instanceof Map<?, ?> data) {
                    appendQueryBody(sb, data);
                } else {
                    appendMapEntries(sb, entry);
                }
                sb.append("</result>");
            } else {
                sb.append("<result index=\"").append(i).append("\">").append(escape(item)).append("</result>");
            }
        }
        sb.append("</results>");
    }

    private static void appendQueryBody(StringBuilder sb, Map<?, ?> payload) {
        sb.append("<code>").append(escape(payload.get("code"))).append("</code>");
        sb.append("<name>").append(escape(payload.get("name"))).append("</name>");
        if (payload.get("nextAfter") != null) {
            sb.append("<nextAfter>").append(escape(payload.get("nextAfter"))).append("</nextAfter>");
        }
        sb.append("<rows>");
        if (payload.get("rows") instanceof List<?> rows) {
            for (Object item : rows) {
                if (!(item instanceof Map<?, ?> row)) {
                    continue;
                }
                sb.append("<row>");
                for (Map.Entry<?, ?> e : row.entrySet()) {
                    if (e.getKey() == null) {
                        continue;
                    }
                    sb.append("<col name=\"").append(escape(e.getKey())).append("\">");
                    sb.append(escape(e.getValue())).append("</col>");
                }
                sb.append("</row>");
            }
        }
        sb.append("</rows>");
    }

    private static void appendMapEntries(StringBuilder sb, Map<?, ?> map) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String tag = sanitizeTagName(String.valueOf(entry.getKey()));
            appendNode(sb, tag, entry.getValue());
        }
    }

    private static void appendNode(StringBuilder sb, String tag, Object value) {
        sb.append('<').append(tag).append('>');
        if (value instanceof List<?> list) {
            String itemTag = singularTag(tag);
            for (Object element : list) {
                appendNode(sb, itemTag, element);
            }
        } else if (value instanceof Map<?, ?> map) {
            appendMapEntries(sb, map);
        } else if (value != null) {
            sb.append(escape(value));
        }
        sb.append("</").append(tag).append('>');
    }

    private static String singularTag(String containerTag) {
        return switch (containerTag) {
            case "items" -> "item";
            case "assets" -> "asset";
            case "columns" -> "column";
            case "codes" -> "code";
            case "rows" -> "row";
            case "results" -> "result";
            default -> "item";
        };
    }

    /** Produces a valid XML 1.0 element name from an arbitrary key. */
    static String sanitizeTagName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "item";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 1);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean allowed =
                (c >= 'A' && c <= 'Z') ||
                (c >= 'a' && c <= 'z') ||
                (c >= '0' && c <= '9') ||
                c == '_' ||
                c == '-' ||
                c == '.';
            sb.append(allowed ? c : '_');
        }
        if (sb.isEmpty()) {
            return "item";
        }
        char first = sb.charAt(0);
        boolean validStart = (first >= 'A' && first <= 'Z') || (first >= 'a' && first <= 'z') || first == '_';
        if (!validStart || sb.toString().toLowerCase(Locale.ROOT).startsWith("xml")) {
            sb.insert(0, '_');
        }
        return sb.toString();
    }

    /** Escapes {@code & < > " '} and strips characters disallowed by XML 1.0. */
    static String escape(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value);
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&apos;");
                default -> {
                    if ((c >= 0x20 || c == '\t' || c == '\n' || c == '\r') && c != 0xFFFE && c != 0xFFFF) {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
