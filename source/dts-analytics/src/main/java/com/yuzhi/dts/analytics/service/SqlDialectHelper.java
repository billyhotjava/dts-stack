package com.yuzhi.dts.analytics.service;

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
        String trimmed = stripTrailingSemicolons(sql);
        LimitStyle style = resolveLimitStyle(engine);
        return switch (style) {
            case LIMIT_OFFSET -> safeOffset > 0
                ? trimmed + " LIMIT " + limit + " OFFSET " + safeOffset
                : trimmed + " LIMIT " + limit;
            case ORACLE -> safeOffset > 0
                ? trimmed + " OFFSET " + safeOffset + " ROWS FETCH NEXT " + limit + " ROWS ONLY"
                : trimmed + " FETCH FIRST " + limit + " ROWS ONLY";
            case SQLSERVER -> {
                if (hasOrderBy) {
                    yield trimmed + " OFFSET " + safeOffset + " ROWS FETCH NEXT " + limit + " ROWS ONLY";
                }
                if (safeOffset > 0) {
                    yield trimmed + " ORDER BY (SELECT NULL) OFFSET " + safeOffset + " ROWS FETCH NEXT " + limit + " ROWS ONLY";
                }
                yield "SELECT TOP (" + limit + ") * FROM (" + trimmed + ") _dts_lim";
            }
        };
    }

    /**
     * Detects whether the SQL statement has a top-level {@code ORDER BY} clause (outside parentheses and string literals).
     */
    public static boolean hasTopLevelOrderBy(String sql) {
        if (!StringUtils.hasText(sql)) {
            return false;
        }
        int depth = 0;
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        int len = sql.length();
        for (int i = 0; i < len; i++) {
            char c = sql.charAt(i);
            if (inSingleQuote) {
                if (c == '\'') {
                    if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        inSingleQuote = false;
                    }
                }
                continue;
            }
            if (inDoubleQuote) {
                if (c == '"') {
                    if (i + 1 < len && sql.charAt(i + 1) == '"') {
                        i++;
                    } else {
                        inDoubleQuote = false;
                    }
                }
                continue;
            }
            if (c == '\'') {
                inSingleQuote = true;
                continue;
            }
            if (c == '"') {
                inDoubleQuote = true;
                continue;
            }
            if (c == '(') {
                depth++;
                continue;
            }
            if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
                continue;
            }
            if (depth == 0 && matchesKeyword(sql, i, "order")) {
                int cursor = i + 5;
                int wsStart = cursor;
                while (cursor < len && Character.isWhitespace(sql.charAt(cursor))) {
                    cursor++;
                }
                if (cursor > wsStart && matchesKeyword(sql, cursor, "by")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesKeyword(String sql, int offset, String keyword) {
        int kwLen = keyword.length();
        if (offset < 0 || offset + kwLen > sql.length()) {
            return false;
        }
        if (offset > 0 && isIdentifierChar(sql.charAt(offset - 1))) {
            return false;
        }
        if (offset + kwLen < sql.length() && isIdentifierChar(sql.charAt(offset + kwLen))) {
            return false;
        }
        return sql.regionMatches(true, offset, keyword, 0, kwLen);
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static String stripTrailingSemicolons(String sql) {
        String trimmed = sql.trim();
        while (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        return trimmed;
    }
}
