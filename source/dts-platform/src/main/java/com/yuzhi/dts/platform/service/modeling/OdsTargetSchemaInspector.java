package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory.RuntimeTarget;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Catalog-only batched checks against the server's dbt target; credentials never leave this
 * adapter.
 */
@Service
public class OdsTargetSchemaInspector {
    private static final int MAX_TARGETS = 100;
    private final DbtTargetConnectionFactory targets;

    public OdsTargetSchemaInspector(DbtTargetConnectionFactory targets) {
        this.targets = targets;
    }

    public record Observation(
            String database,
            String schema,
            String table,
            String fingerprint,
            Instant inspectedAt,
            OdsSchemaDiff.Table structure) {}

    public Map<String, Observation> inspect(List<String> identifiers) {
        var target = targets.resolveRuntimeTarget();
        List<String> names = identifiers.stream().distinct().sorted().toList();
        if (names.size() > MAX_TARGETS)
            throw new IllegalArgumentException(
                    "ODS inspection supports at most 100 targets per batch");
        names.forEach(OdsTargetSchemaInspector::identifier);
        if (names.isEmpty()) return Map.of();
        try (Connection connection = targets.open(target)) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("SET LOCAL statement_timeout = '8s'");
            }
            requireTarget(connection, target);
            var result = inspect(connection, target, names);
            connection.rollback();
            return result;
        } catch (SQLException failure) {
            throw OdsPreparationFailure.database("ODS_SCHEMA_INSPECTION_FAILED", failure);
        } catch (RuntimeException failure) {
            throw OdsPreparationFailure.from(failure);
        }
    }

    public boolean hasRows(String name) {
        identifier(name);
        var target = targets.resolveRuntimeTarget();
        try (var c = targets.open(target)) {
            requireTarget(c, target);
            try (var q =
                    c.prepareStatement(
                            "select exists(select 1 from "
                                    + quote(target.schema())
                                    + "."
                                    + quote(name)
                                    + " limit 1)")) {
                q.setQueryTimeout(8);
                try (var r = q.executeQuery()) {
                    return r.next() && r.getBoolean(1);
                }
            }
        } catch (SQLException failure) {
            throw OdsPreparationFailure.database("ODS_SCHEMA_INSPECTION_FAILED", failure);
        }
    }

    /**
     * Rechecks the exact physical object under bounded locks and applies only the reviewed plan.
     */
    public Observation migrate(
            String name, List<OdsSchemaDiff.Column> expected, String expectedFingerprint) {
        identifier(name);
        var target = targets.resolveRuntimeTarget();
        try (Connection connection = targets.open(target)) {
            connection.setAutoCommit(false);
            try {
                requireTarget(connection, target);
                try (var statement = connection.createStatement()) {
                    statement.execute("SET LOCAL lock_timeout = '2s'");
                    statement.execute("SET LOCAL statement_timeout = '30s'");
                }
                try (var query =
                        connection.prepareStatement(
                                "select pg_try_advisory_xact_lock(hashtextextended(?, 0))")) {
                    query.setString(1, target.database() + "." + target.schema() + "." + name);
                    try (var rows = query.executeQuery()) {
                        if (!rows.next() || !rows.getBoolean(1))
                            throw new IllegalStateException("ODS_TARGET_BUSY：目标表正由其他操作处理");
                    }
                }
                // A real table lock also fences external SQL writers. No API/Airflow wait occurs in
                // this transaction.
                try (var statement = connection.createStatement()) {
                    statement.execute(
                            "LOCK TABLE "
                                    + quote(target.schema())
                                    + "."
                                    + quote(name)
                                    + " IN ACCESS EXCLUSIVE MODE");
                }
                var before = inspect(connection, target, List.of(name)).get(name);
                if (!Objects.equals(expectedFingerprint, before.fingerprint()))
                    throw new IllegalStateException("ODS_SCHEMA_PREVIEW_STALE：表结构已变化，请重新检查");
                var plan = OdsSchemaDiff.plan(expected, before.structure(), true);
                if (plan.action() == OdsSchemaDiff.Action.BLOCKED
                        || plan.action() == OdsSchemaDiff.Action.CREATE) {
                    throw new IllegalStateException(
                            "ODS_SCHEMA_MIGRATION_BLOCKED：" + String.join("；", plan.blockers()));
                }
                for (var change : plan.changes()) {
                    String relation = quote(target.schema()) + "." + quote(name);
                    String type = OdsSchemaDiff.physicalType(change.afterType());
                    String sql =
                            switch (change.kind()) {
                                case "ADD_NULLABLE" ->
                                        "ALTER TABLE "
                                                + relation
                                                + " ADD COLUMN "
                                                + quote(change.field())
                                                + " "
                                                + type;
                                case "WIDEN" ->
                                        "ALTER TABLE "
                                                + relation
                                                + " ALTER COLUMN "
                                                + quote(change.field())
                                                + " TYPE "
                                                + type;
                                default ->
                                        throw new IllegalStateException(
                                                "ODS_SCHEMA_ACTION_UNSUPPORTED");
                            };
                    try (var statement = connection.createStatement()) {
                        statement.execute(sql);
                    }
                }
                var after = inspect(connection, target, List.of(name)).get(name);
                if (OdsSchemaDiff.plan(expected, after.structure(), true).action()
                        != OdsSchemaDiff.Action.REUSE) {
                    throw new IllegalStateException("ODS_SCHEMA_VERIFICATION_FAILED");
                }
                connection.commit();
                return after;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        } catch (SQLException failure) {
            throw OdsPreparationFailure.database("ODS_SCHEMA_MIGRATION_FAILED", failure);
        } catch (RuntimeException failure) {
            throw OdsPreparationFailure.from(failure);
        }
    }

    Map<String, Observation> inspect(
            Connection connection, RuntimeTarget target, List<String> names) throws SQLException {
        var ids = connection.createArrayOf("text", names.toArray(String[]::new));
        try {
            Map<String, Long> objectIds = new LinkedHashMap<>();
            Map<String, String> kinds = new LinkedHashMap<>();
            Map<String, List<OdsSchemaDiff.Column>> columns = new LinkedHashMap<>();
            Map<String, List<String>> dependencies = new LinkedHashMap<>();
            try (var query =
                    connection.prepareStatement(
                            """
select c.relname, c.oid::bigint as object_id, c.relkind::text
  from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
 where n.nspname=? and c.relname=any(?) and c.relkind in ('r','p','v','m','f')
""")) {
                query.setQueryTimeout(8);
                query.setString(1, target.schema());
                query.setArray(2, ids);
                try (var rows = query.executeQuery()) {
                    while (rows.next()) {
                        String name = rows.getString("relname");
                        objectIds.put(name, rows.getLong("object_id"));
                        String kind = rows.getString("relkind");
                        kinds.put(name, "r".equals(kind) ? "TABLE" : kind);
                    }
                }
            }
            try (var query =
                    connection.prepareStatement(
                            """
select c.relname, a.attname, pg_catalog.format_type(a.atttypid,a.atttypmod) as physical_type,
       not a.attnotnull as nullable, a.attidentity::text as identity_kind,
       pg_catalog.pg_get_expr(d.adbin,d.adrelid) as default_expr,
       exists(select 1 from pg_catalog.pg_constraint k where k.conrelid=c.oid and k.contype='p' and a.attnum=any(k.conkey)) as primary_key
  from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
  join pg_catalog.pg_attribute a on a.attrelid=c.oid
  left join pg_catalog.pg_attrdef d on d.adrelid=c.oid and d.adnum=a.attnum
 where n.nspname=? and c.relname=any(?) and a.attnum>0 and not a.attisdropped order by c.relname,a.attnum
""")) {
                query.setQueryTimeout(8);
                query.setString(1, target.schema());
                query.setArray(2, ids);
                try (var rows = query.executeQuery()) {
                    while (rows.next()) {
                        String expression = rows.getString("default_expr"),
                                identity = rows.getString("identity_kind");
                        String generation =
                                identity != null && !identity.isBlank()
                                        ? "IDENTITY"
                                        : expression != null && expression.startsWith("nextval(")
                                                ? "SEQUENCE"
                                                : "NONE";
                        columns.computeIfAbsent(
                                        rows.getString("relname"), ignored -> new ArrayList<>())
                                .add(
                                        OdsSchemaDiff.Column.observed(
                                                rows.getString("attname"),
                                                rows.getString("physical_type"),
                                                rows.getBoolean("nullable"),
                                                rows.getBoolean("primary_key"),
                                                generation,
                                                "NONE".equals(generation)
                                                        ? defaultToken(expression)
                                                        : null));
                    }
                }
            }
            try (var query =
                    connection.prepareStatement(
                            """
select c.relname, 'DEPENDENCY' as dependency_kind
  from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
 where n.nspname=? and c.relname=any(?) and (
   exists(select 1 from pg_catalog.pg_depend d join pg_catalog.pg_rewrite r on r.oid=d.objid
           where d.refobjid=c.oid and r.ev_class<>c.oid)
   or exists(select 1 from pg_catalog.pg_constraint k where (k.confrelid=c.oid and k.contype='f')
             or (k.conrelid=c.oid and k.contype in ('f','c','u','x')))
 )
""")) {
                query.setQueryTimeout(8);
                query.setString(1, target.schema());
                query.setArray(2, ids);
                try (var rows = query.executeQuery()) {
                    while (rows.next())
                        dependencies
                                .computeIfAbsent(rows.getString(1), ignored -> new ArrayList<>())
                                .add("存在视图、外键或其他约束，需人工核对");
                }
            }
            Map<String, Observation> result = new LinkedHashMap<>();
            Instant inspectedAt = Instant.now();
            for (String name : names) {
                var table =
                        new OdsSchemaDiff.Table(
                                objectIds.containsKey(name),
                                kinds.get(name),
                                objectIds.get(name),
                                columns.getOrDefault(name, List.of()),
                                dependencies.getOrDefault(name, List.of()));
                String canonical =
                        target.dataSourceId()
                                + "|"
                                + target.credentialVersionRef()
                                + "|"
                                + target.database()
                                + "|"
                                + target.schema()
                                + "|"
                                + name
                                + "|"
                                + table;
                result.put(
                        name,
                        new Observation(
                                target.database(),
                                target.schema(),
                                name,
                                hash(canonical),
                                inspectedAt,
                                table));
            }
            return Map.copyOf(result);
        } finally {
            ids.free();
        }
    }

    private static String defaultToken(String expression) {
        if (expression == null) return null;
        String value = expression.trim().toLowerCase(java.util.Locale.ROOT);
        if (Set.of("current_timestamp", "now()", "transaction_timestamp()").contains(value))
            return "CURRENT_TIMESTAMP";
        if (value.matches("timezone\\s*\\(\\s*'asia/shanghai'(?:\\s*::\\s*text)?\\s*,\\s*now\\s*\\(\\s*\\)\\s*\\)"))
            return "SHANGHAI_CURRENT_TIMESTAMP";
        String textCast = "(?:\\s*::\\s*(?:text|varchar|character\\s+varying)(?:\\s*\\([1-9][0-9]*\\))?)?";
        if (value.matches("'excel'" + textCast)) return "EXCEL_SOURCE";
        // Keep the literal hashed in the fingerprint; only the reviewed technical fields may reuse it.
        if (value.matches("'(?:[^']|'')*'" + textCast))
            return "INGESTION_TEXT_LITERAL:" + hash(value);
        return "UNRECOGNIZED:" + hash(value);
    }

    private static void requireTarget(Connection connection, RuntimeTarget target)
            throws SQLException {
        if (!Objects.equals(connection.getCatalog(), target.database()))
            throw new IllegalStateException("ODS_EXECUTION_TARGET_MISMATCH");
        identifier(target.schema());
        if (!Set.of("postgres", "postgresql")
                .contains(target.type().toLowerCase(java.util.Locale.ROOT))) {
            throw new IllegalStateException("ODS_TARGET_ENGINE_UNSUPPORTED");
        }
    }

    private static void identifier(String value) {
        if (value == null || !value.matches("[a-z_][a-z0-9_]{0,62}"))
            throw new IllegalArgumentException("ODS_TARGET_IDENTIFIER_INVALID");
    }

    private static String quote(String value) {
        identifier(value);
        return "\"" + value + "\"";
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
