package com.yuzhi.dts.platform.service.modeling;

import java.util.regex.Pattern;

/** Recognizes only the immutable synthetic model proxies emitted by the dbt authoring pipeline. */
public final class ManagedDbtDependencyProxy {

    private static final String PREFIX = "models/.dts_dependencies/dts_ref_";
    private static final String PLACEHOLDER = "select 1 as _dts_dependency_placeholder where 1 = 0";
    private static final Pattern PATH = Pattern.compile(Pattern.quote(PREFIX) + "[A-Za-z0-9_]+\\.sql");
    private static final Pattern SQL = Pattern.compile(
        "\\A" + Pattern.quote("{{ config(materialized='ephemeral', tags=['dts-managed-dependency']) }}\n"
            + "-- Managed dependency proxy for ")
            + "(model\\.[A-Za-z_][A-Za-z0-9_]*\\.([A-Za-z_][A-Za-z0-9_]*))"
            + Pattern.quote(". Do not rename or delete.\n" + PLACEHOLDER) + "\\n?\\z"
    );

    private ManagedDbtDependencyProxy() {}

    public record Target(String dbtUniqueId, String selector) {
        public String boundSql(String canonical) {
            return canonical.replace(PLACEHOLDER, "select * from {{ ref('" + selector + "') }}");
        }
    }

    public static boolean isOwnedPath(String path) {
        return path.startsWith(PREFIX);
    }

    public static Target target(String path, String sql) {
        if (!PATH.matcher(path).matches()) return null;
        var match = SQL.matcher(sql);
        return match.matches() ? new Target(match.group(1), match.group(2)) : null;
    }
}
