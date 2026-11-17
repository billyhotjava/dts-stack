package com.yuzhi.dts.dataservice.web;

import java.util.List;
import java.util.Map;

/** XML form of a single data API result, same layout the old platform entry returned (rows of named columns). */
final class SimpleXml {

    private SimpleXml() {}

    static String of(Map<String, Object> payload) {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><response>");
        sb.append("<status>200</status>");
        sb.append("<code>").append(escape(payload.get("code"))).append("</code>");
        sb.append("<name>").append(escape(payload.get("name"))).append("</name>");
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
        sb.append("</rows></response>");
        return sb.toString();
    }

    private static String escape(Object value) {
        if (value == null) {
            return "";
        }
        return String.valueOf(value)
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;");
    }
}
