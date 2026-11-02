package com.yuzhi.dts.platform.service.modeling;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reads {@code dts_columns=[{...}, ...]} from the config call of an ODS model SQL. Packages imported
 * before 2026-11-02 did not copy this declaration into the implementation input, while dbt still
 * builds from it; reading the SQL keeps platform preparation and the dbt run on one definition.
 * Only the literal list the import validator accepts is read: flat dicts of strings, booleans,
 * None and integers.
 */
final class OdsDeclaredColumns {
    private static final Pattern KEY = Pattern.compile("\\bdts_columns\\s*=");

    private OdsDeclaredColumns() {}

    static List<Map<String, Object>> fromModelSql(String sql) {
        if (sql == null) throw invalid();
        var matcher = KEY.matcher(sql);
        if (!matcher.find()) throw invalid();
        int start = matcher.end();
        if (matcher.find()) throw invalid();
        var parser = new Parser(sql, start);
        var columns = parser.columns();
        if (columns.isEmpty()) throw invalid();
        return columns;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("ODS_DECLARED_COLUMNS_INVALID");
    }

    private static final class Parser {
        private final String text;
        private int at;

        Parser(String text, int at) {
            this.text = text;
            this.at = at;
        }

        List<Map<String, Object>> columns() {
            expect('[');
            List<Map<String, Object>> result = new ArrayList<>();
            if (consume(']')) return result;
            do {
                result.add(column());
            } while (consume(','));
            expect(']');
            return Collections.unmodifiableList(result);
        }

        private Map<String, Object> column() {
            expect('{');
            Map<String, Object> result = new LinkedHashMap<>();
            if (consume('}')) return result;
            do {
                skip();
                String key = string();
                expect(':');
                if (result.containsKey(key)) throw invalid();
                result.put(key, value());
            } while (consume(','));
            expect('}');
            return Collections.unmodifiableMap(result);
        }

        private Object value() {
            skip();
            if (at >= text.length()) throw invalid();
            char c = text.charAt(at);
            if (c == '\'' || c == '"') return string();
            int end = at;
            while (end < text.length() && (Character.isLetterOrDigit(text.charAt(end)) || text.charAt(end) == '-')) end++;
            String word = text.substring(at, end);
            at = end;
            return switch (word) {
                case "True", "true" -> Boolean.TRUE;
                case "False", "false" -> Boolean.FALSE;
                case "None", "none" -> null;
                default -> {
                    if (!word.matches("-?[0-9]{1,9}")) throw invalid();
                    yield Integer.valueOf(word);
                }
            };
        }

        private String string() {
            if (at >= text.length()) throw invalid();
            char quote = text.charAt(at);
            if (quote != '\'' && quote != '"') throw invalid();
            var result = new StringBuilder();
            for (at++; at < text.length(); at++) {
                char c = text.charAt(at);
                if (c == quote) {
                    at++;
                    return result.toString();
                }
                if (c == '\\') {
                    if (++at >= text.length()) throw invalid();
                    c = text.charAt(at);
                }
                result.append(c);
            }
            throw invalid();
        }

        private boolean consume(char expected) {
            skip();
            if (at < text.length() && text.charAt(at) == expected) {
                at++;
                return true;
            }
            return false;
        }

        private void expect(char expected) {
            if (!consume(expected)) throw invalid();
        }

        private void skip() {
            while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
        }
    }
}
