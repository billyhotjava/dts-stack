package com.yuzhi.dts.analytics.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.util.StringUtils;

/**
 * Formats dialect-aware SQL row-limit and pagination clauses per analytics database engine.
 * Preserves PostgreSQL-compatible {@code LIMIT N} when engine is unspecified or unknown.
 */
public final class SqlDialectHelper {

    public enum LimitStyle {
        LIMIT_OFFSET,
        ORACLE,
        SQLSERVER,
    }

    private SqlDialectHelper() {}

    public static LimitStyle resolveLimitStyle(String engine) {
        if (!StringUtils.hasText(engine)) {
            return LimitStyle.LIMIT_OFFSET;
        }
        String normalized = engine.trim().toLowerCase(Locale.ROOT);
        if (normalized.equals("oracle") || normalized.startsWith("jdbc:oracle:")) {
            return LimitStyle.ORACLE;
        }
        if (
            normalized.equals("sqlserver") ||
            normalized.equals("mssql") ||
            normalized.equals("microsoft sql server") ||
            normalized.startsWith("jdbc:sqlserver:")
        ) {
            return LimitStyle.SQLSERVER;
        }
        return LimitStyle.LIMIT_OFFSET;
    }

    public static String applyLimit(String sql, String engine, int limit) {
        return applyLimit(sql, engine, limit, 0);
    }

    public static String applyLimit(String sql, String engine, int limit, int offset) {
        return applyLimit(sql, engine, limit, offset, hasTopLevelOrderBy(sql));
    }

    public static String applyLimit(String sql, String engine, int limit, int offset, boolean hasOrderBy) {
        if (!StringUtils.hasText(sql)) {
            throw new IllegalArgumentException("sql is required");
        }
        if (limit < 0) {
            throw new IllegalArgumentException("limit must be non-negative");
        }
        int safeOffset = Math.max(0, offset);
        String trimmed = stripTrailingSemicolonsAndComments(sql);
        if (!StringUtils.hasText(trimmed)) {
            throw new IllegalArgumentException("sql is required");
        }
        if (hasTopLevelLimit(trimmed)) {
            return trimmed;
        }
        boolean effectiveHasOrderBy = hasOrderBy || hasTopLevelOrderBy(trimmed);
        LimitStyle style = resolveLimitStyle(engine);
        return switch (style) {
            case LIMIT_OFFSET -> safeOffset > 0
                ? trimmed + " LIMIT " + limit + " OFFSET " + safeOffset
                : trimmed + " LIMIT " + limit;
            case ORACLE -> safeOffset > 0
                ? trimmed + " OFFSET " + safeOffset + " ROWS FETCH NEXT " + limit + " ROWS ONLY"
                : trimmed + " FETCH FIRST " + limit + " ROWS ONLY";
            case SQLSERVER -> effectiveHasOrderBy
                ? trimmed + " OFFSET " + safeOffset + " ROWS FETCH NEXT " + limit + " ROWS ONLY"
                : trimmed + " ORDER BY (SELECT NULL) OFFSET " + safeOffset + " ROWS FETCH NEXT " + limit + " ROWS ONLY";
        };
    }

    /**
     * Detects whether the SQL statement has a top-level {@code ORDER BY} clause
     * (outside parentheses, comments, and string/identifier literals).
     */
    public static boolean hasTopLevelOrderBy(String sql) {
        if (!StringUtils.hasText(sql)) {
            return false;
        }
        List<SqlToken> topTokens = topLevelTokens(scanTokens(sql));
        for (int i = 0; i + 1 < topTokens.size(); i++) {
            SqlToken current = topTokens.get(i);
            SqlToken next = topTokens.get(i + 1);
            if (current.word() && "ORDER".equals(current.upper()) && next.word() && "BY".equals(next.upper())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Detects whether the SQL statement already has a top-level row-limit clause
     * ({@code LIMIT}, {@code FETCH FIRST}, {@code FETCH NEXT}, or {@code SELECT [DISTINCT|ALL] TOP}).
     */
    public static boolean hasTopLevelLimit(String sql) {
        if (!StringUtils.hasText(sql)) {
            return false;
        }
        List<SqlToken> topTokens = topLevelTokens(scanTokens(sql));
        for (int i = 0; i < topTokens.size(); i++) {
            SqlToken token = topTokens.get(i);
            if (!token.word()) {
                continue;
            }
            if ("LIMIT".equals(token.upper())) {
                return true;
            }
            if ("FETCH".equals(token.upper()) && i + 1 < topTokens.size()) {
                SqlToken next = topTokens.get(i + 1);
                if (next.word() && ("FIRST".equals(next.upper()) || "NEXT".equals(next.upper()))) {
                    return true;
                }
            }
            if ("SELECT".equals(token.upper())) {
                int j = i + 1;
                while (
                    j < topTokens.size()
                    && topTokens.get(j).word()
                    && ("DISTINCT".equals(topTokens.get(j).upper()) || "ALL".equals(topTokens.get(j).upper()))
                ) {
                    j++;
                }
                if (j < topTokens.size() && topTokens.get(j).word() && "TOP".equals(topTokens.get(j).upper())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Strips trailing semicolons and trailing SQL comments ({@code --} and {@code /* *\/})
     * without affecting string literals or comments inside the statement.
     */
    public static String stripTrailingSemicolonsAndComments(String sql) {
        if (sql == null) {
            return "";
        }
        List<SqlToken> tokens = scanTokens(sql);
        int lastIdx = tokens.size() - 1;
        while (lastIdx >= 0 && (";".equals(tokens.get(lastIdx).text()) || "；".equals(tokens.get(lastIdx).text()))) {
            lastIdx--;
        }
        if (lastIdx < 0) {
            return "";
        }
        return sql.substring(0, tokens.get(lastIdx).end()).trim();
    }

    private static List<SqlToken> topLevelTokens(List<SqlToken> tokens) {
        List<SqlToken> out = new ArrayList<>();
        for (SqlToken token : tokens) {
            if (token.depth() == 0 && !";".equals(token.text()) && !"；".equals(token.text())) {
                out.add(token);
            }
        }
        return out;
    }

    private static List<SqlToken> scanTokens(String sql) {
        List<SqlToken> tokens = new ArrayList<>();
        int len = sql.length();
        int depth = 0;
        int i = 0;
        while (i < len) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            // Line comment --
            if (c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            // Block comment /* ... */
            if (c == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = (i + 1 < len) ? i + 2 : len;
                continue;
            }
            // Single-quoted string literal
            if (c == '\'') {
                int start = i++;
                while (i < len) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                tokens.add(new SqlToken(sql.substring(start, i), "", start, i, depth, false));
                continue;
            }
            // Double-quoted identifier
            if (c == '"') {
                int start = i++;
                while (i < len) {
                    if (sql.charAt(i) == '"') {
                        if (i + 1 < len && sql.charAt(i + 1) == '"') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                tokens.add(new SqlToken(sql.substring(start, i), "", start, i, depth, false));
                continue;
            }
            // Backtick-quoted identifier
            if (c == '`') {
                int start = i++;
                while (i < len) {
                    if (sql.charAt(i) == '`') {
                        if (i + 1 < len && sql.charAt(i + 1) == '`') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                tokens.add(new SqlToken(sql.substring(start, i), "", start, i, depth, false));
                continue;
            }
            // Bracket-quoted identifier [name]
            if (c == '[') {
                int start = i++;
                while (i < len && sql.charAt(i) != ']') {
                    i++;
                }
                if (i < len) {
                    i++;
                }
                tokens.add(new SqlToken(sql.substring(start, i), "", start, i, depth, false));
                continue;
            }
            // PostgreSQL dollar-quoted string $tag$...$tag$
            if (c == '$') {
                int tagEnd = matchDollarQuoteTagEnd(sql, i);
                if (tagEnd > i) {
                    int start = i;
                    String tag = sql.substring(i, tagEnd);
                    int closeIdx = sql.indexOf(tag, tagEnd);
                    i = closeIdx >= 0 ? closeIdx + tag.length() : len;
                    tokens.add(new SqlToken(sql.substring(start, i), "", start, i, depth, false));
                    continue;
                }
            }
            if (c == '(') {
                tokens.add(new SqlToken("(", "(", i, i + 1, depth, false));
                depth++;
                i++;
                continue;
            }
            if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
                tokens.add(new SqlToken(")", ")", i, i + 1, depth, false));
                i++;
                continue;
            }
            if (isWordStart(c)) {
                int start = i++;
                while (i < len && isIdentifierChar(sql.charAt(i))) {
                    i++;
                }
                String word = sql.substring(start, i);
                tokens.add(new SqlToken(word, word.toUpperCase(Locale.ROOT), start, i, depth, true));
                continue;
            }
            String sym = sql.substring(i, i + 1);
            tokens.add(new SqlToken(sym, sym, i, i + 1, depth, false));
            i++;
        }
        return tokens;
    }

    private static int matchDollarQuoteTagEnd(String sql, int start) {
        int len = sql.length();
        int i = start + 1;
        if (i < len && sql.charAt(i) == '$') {
            return i + 1;
        }
        if (i < len && isWordStart(sql.charAt(i))) {
            i++;
            while (i < len && isIdentifierChar(sql.charAt(i))) {
                i++;
            }
            if (i < len && sql.charAt(i) == '$') {
                return i + 1;
            }
        }
        return -1;
    }

    private static boolean isWordStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private record SqlToken(String text, String upper, int start, int end, int depth, boolean word) {}
}
