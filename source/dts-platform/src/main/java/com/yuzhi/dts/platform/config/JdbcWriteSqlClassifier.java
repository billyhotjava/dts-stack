package com.yuzhi.dts.platform.config;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Classifies SQL statements executed against the primary platform DataSource to determine
 * whether they require an active read-write Spring transaction when Hikari disables auto-commit.
 */
public final class JdbcWriteSqlClassifier {

    public enum Kind {
        READ_ONLY,
        WRITE_DML_DDL,
        TRANSACTION_LOCK,
    }

    private static final Set<String> DIRECT_WRITE_KEYWORDS = Set.of(
        "INSERT",
        "UPDATE",
        "DELETE",
        "MERGE",
        "CREATE",
        "ALTER",
        "DROP",
        "TRUNCATE",
        "REINDEX",
        "CLUSTER",
        "GRANT",
        "REVOKE",
        "COMMENT",
        "REFRESH",
        "DO",
        "CALL"
    );

    private static final Set<String> CTE_WRITE_KEYWORDS = Set.of("INSERT", "UPDATE", "DELETE", "MERGE");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern SINGLE_QUOTED_LITERAL = Pattern.compile("'(?:''|[^'])*'");
    private static final Pattern NUMERIC_LITERAL = Pattern.compile("\\b\\d+(?:\\.\\d+)?\\b");

    private JdbcWriteSqlClassifier() {}

    public static Kind classify(String sql) {
        if (sql == null || sql.isBlank()) {
            return Kind.READ_ONLY;
        }
        Scanner scanner = new Scanner(sql);
        String first = scanner.nextKeywordOrIdent();
        while ("(".equals(first)) {
            first = scanner.nextKeywordOrIdent();
        }
        if (first == null) {
            return Kind.READ_ONLY;
        }

        if (DIRECT_WRITE_KEYWORDS.contains(first)) {
            return Kind.WRITE_DML_DDL;
        }
        if ("COPY".equals(first)) {
            return classifyCopy(scanner);
        }
        if ("LOCK".equals(first)) {
            return Kind.TRANSACTION_LOCK;
        }
        if ("WITH".equals(first)) {
            return classifyCte(scanner);
        }
        if ("SELECT".equals(first) || "VALUES".equals(first) || "TABLE".equals(first)) {
            return classifyReadOrLock(scanner);
        }
        return Kind.READ_ONLY;
    }

    private static Kind classifyCopy(Scanner scanner) {
        String token;
        while ((token = scanner.nextKeywordOrIdent()) != null) {
            if ("FROM".equals(token)) {
                return Kind.WRITE_DML_DDL;
            }
            if ("TO".equals(token)) {
                return Kind.READ_ONLY;
            }
        }
        return Kind.WRITE_DML_DDL;
    }

    private static Kind classifyCte(Scanner scanner) {
        boolean foundLock = false;
        String prev = null;
        String prevPrev = null;
        String token;
        while ((token = scanner.nextKeywordOrIdent()) != null) {
            if (CTE_WRITE_KEYWORDS.contains(token)) {
                if ("UPDATE".equals(token) && isForRowLock(prevPrev, prev, token)) {
                    foundLock = true;
                } else {
                    return Kind.WRITE_DML_DDL;
                }
            }
            if (isAdvisoryXactLock(token) || isForRowLock(prevPrev, prev, token)) {
                foundLock = true;
            }
            prevPrev = prev;
            prev = token;
        }
        return foundLock ? Kind.TRANSACTION_LOCK : Kind.READ_ONLY;
    }

    private static Kind classifyReadOrLock(Scanner scanner) {
        String prev = null;
        String prevPrev = null;
        String prevPrevPrev = null;
        String token;
        while ((token = scanner.nextKeywordOrIdent()) != null) {
            if (isAdvisoryXactLock(token)) {
                return Kind.TRANSACTION_LOCK;
            }
            if (isForRowLock(prevPrev, prev, token) || isForNoKeyUpdate(prevPrevPrev, prevPrev, prev, token)) {
                return Kind.TRANSACTION_LOCK;
            }
            prevPrevPrev = prevPrev;
            prevPrev = prev;
            prev = token;
        }
        return Kind.READ_ONLY;
    }

    private static boolean isAdvisoryXactLock(String token) {
        return "PG_ADVISORY_XACT_LOCK".equals(token)
            || "PG_TRY_ADVISORY_XACT_LOCK".equals(token)
            || "PG_ADVISORY_XACT_LOCK_SHARED".equals(token)
            || "PG_TRY_ADVISORY_XACT_LOCK_SHARED".equals(token);
    }

    private static boolean isForRowLock(String prevPrev, String prev, String token) {
        if ("FOR".equals(prev) && ("UPDATE".equals(token) || "SHARE".equals(token))) {
            return true;
        }
        return "FOR".equals(prevPrev) && "KEY".equals(prev) && "SHARE".equals(token);
    }

    private static boolean isForNoKeyUpdate(String t0, String t1, String t2, String t3) {
        return "FOR".equals(t0) && "NO".equals(t1) && "KEY".equals(t2) && "UPDATE".equals(t3);
    }

    public static String abbreviate(String sql, int maxLen) {
        if (sql == null) {
            return "";
        }
        String compact = WHITESPACE.matcher(sql.trim()).replaceAll(" ");
        if (compact.length() <= maxLen) {
            return compact;
        }
        return compact.substring(0, Math.max(0, maxLen - 3)) + "...";
    }

    public static String dedupFingerprint(String sql) {
        if (sql == null) {
            return "";
        }
        String normalized = SINGLE_QUOTED_LITERAL.matcher(sql).replaceAll("'?'");
        normalized = NUMERIC_LITERAL.matcher(normalized).replaceAll("?");
        normalized = WHITESPACE.matcher(normalized.trim()).replaceAll(" ").toLowerCase(Locale.ROOT);
        return normalized.length() <= 180 ? normalized : normalized.substring(0, 180);
    }

    /**
     * Minimal lexical scanner skipping whitespace, SQL comments (-- and nested /* ... *\/),
     * quoted string literals ('...'), double-quoted identifiers ("..."), and PostgreSQL dollar-quoted strings.
     */
    private static final class Scanner {

        private final String sql;
        private final int len;
        private int pos;

        Scanner(String sql) {
            this.sql = sql;
            this.len = sql.length();
        }

        String nextKeywordOrIdent() {
            while (pos < len) {
                char c = sql.charAt(pos);
                if (Character.isWhitespace(c)) {
                    pos++;
                    continue;
                }
                if (c == '-' && pos + 1 < len && sql.charAt(pos + 1) == '-') {
                    pos += 2;
                    while (pos < len && sql.charAt(pos) != '\n') {
                        pos++;
                    }
                    continue;
                }
                if (c == '/' && pos + 1 < len && sql.charAt(pos + 1) == '*') {
                    skipBlockComment();
                    continue;
                }
                if (c == '\'') {
                    skipQuoted('\'');
                    continue;
                }
                if (c == '"') {
                    skipQuoted('"');
                    continue;
                }
                if (c == '$') {
                    String tag = tryReadDollarTag();
                    if (tag != null) {
                        skipDollarQuoted(tag);
                        continue;
                    }
                }
                if (c == '(') {
                    pos++;
                    return "(";
                }
                if (Character.isLetter(c) || c == '_') {
                    int start = pos++;
                    while (pos < len) {
                        char n = sql.charAt(pos);
                        if (Character.isLetterOrDigit(n) || n == '_') {
                            pos++;
                        } else {
                            break;
                        }
                    }
                    return sql.substring(start, pos).toUpperCase(Locale.ROOT);
                }
                pos++;
            }
            return null;
        }

        private void skipBlockComment() {
            int depth = 1;
            pos += 2;
            while (pos < len && depth > 0) {
                char c = sql.charAt(pos);
                if (c == '/' && pos + 1 < len && sql.charAt(pos + 1) == '*') {
                    depth++;
                    pos += 2;
                } else if (c == '*' && pos + 1 < len && sql.charAt(pos + 1) == '/') {
                    depth--;
                    pos += 2;
                } else {
                    pos++;
                }
            }
        }

        private void skipQuoted(char quote) {
            pos++;
            while (pos < len) {
                char c = sql.charAt(pos++);
                if (c == quote) {
                    if (pos < len && sql.charAt(pos) == quote) {
                        pos++;
                    } else {
                        return;
                    }
                }
            }
        }

        private String tryReadDollarTag() {
            int end = pos + 1;
            while (end < len) {
                char c = sql.charAt(end);
                if (c == '$') {
                    return sql.substring(pos, end + 1);
                }
                if (Character.isLetterOrDigit(c) || c == '_') {
                    end++;
                } else {
                    return null;
                }
            }
            return null;
        }

        private void skipDollarQuoted(String tag) {
            pos += tag.length();
            int close = sql.indexOf(tag, pos);
            if (close < 0) {
                pos = len;
            } else {
                pos = close + tag.length();
            }
        }
    }
}
