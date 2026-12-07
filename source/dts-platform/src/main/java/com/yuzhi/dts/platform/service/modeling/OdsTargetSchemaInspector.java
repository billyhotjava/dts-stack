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
import java.util.HashSet;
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
    @org.springframework.beans.factory.annotation.Value("${dts.modeling.ods.lock-timeout-ms:2000}")
    private int lockTimeoutMs = 2000;
    @org.springframework.beans.factory.annotation.Value("${dts.modeling.ods.statement-timeout-ms:30000}")
    private int statementTimeoutMs = 30000;

    public OdsTargetSchemaInspector(DbtTargetConnectionFactory targets) {
        this.targets = targets;
    }

    public record Observation(
            String database,
            String schema,
            String table,
            String fingerprint,
            Instant inspectedAt,
            OdsSchemaDiff.Table structure,
            java.util.UUID dataSourceId,
            String ingestionFingerprint, Long estimatedRows, Long bytes, String columnSignature, boolean legacyEmptyView) {
        public Observation(String database, String schema, String table, String fingerprint, Instant inspectedAt,
                OdsSchemaDiff.Table structure, java.util.UUID dataSourceId, String ingestionFingerprint, Long estimatedRows, Long bytes,
                String columnSignature) {
            this(database,schema,table,fingerprint,inspectedAt,structure,dataSourceId,ingestionFingerprint,estimatedRows,bytes,columnSignature,false);
        }
        public Observation(String database, String schema, String table, String fingerprint, Instant inspectedAt,
                OdsSchemaDiff.Table structure, java.util.UUID dataSourceId, String ingestionFingerprint, Long estimatedRows, Long bytes) {
            this(database,schema,table,fingerprint,inspectedAt,structure,dataSourceId,ingestionFingerprint,estimatedRows,bytes,null);
        }
        public Observation(String database, String schema, String table, String fingerprint, Instant inspectedAt,
                OdsSchemaDiff.Table structure, java.util.UUID dataSourceId, String ingestionFingerprint) {
            this(database, schema, table, fingerprint, inspectedAt, structure, dataSourceId, ingestionFingerprint, null, null);
        }
        public Observation(String database, String schema, String table, String fingerprint, Instant inspectedAt,
            OdsSchemaDiff.Table structure, java.util.UUID dataSourceId) {
            this(database, schema, table, fingerprint, inspectedAt, structure, dataSourceId, fingerprint);
        }
        public Observation(String database, String schema, String table, String fingerprint, Instant inspectedAt,
            OdsSchemaDiff.Table structure) {
            this(database, schema, table, fingerprint, inspectedAt, structure, null);
        }
    }

    public Map<String, Observation> inspect(List<String> identifiers) {
        return inspect(identifiers, null);
    }

    Map<String, Observation> inspect(List<String> identifiers, String schema) {
        var runtime = targets.resolveRuntimeTarget();
        var target = schema == null ? runtime : new RuntimeTarget(runtime.dataSourceId(), runtime.database(), schema,
                runtime.type(), runtime.jdbcUrl(), runtime.username(), runtime.password(), runtime.credentialVersionRef());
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
        return migrate(name, expected, expectedFingerprint, null);
    }

    Observation migrate(String name, List<OdsSchemaDiff.Column> expected, String expectedFingerprint, java.util.UUID backupId) {
        identifier(name);
        var target = targets.resolveRuntimeTarget();
        try (Connection connection = targets.open(target)) {
            connection.setAutoCommit(false);
            try {
                requireTarget(connection, target);
                try (var statement = connection.createStatement()) {
                    if (lockTimeoutMs <= 0 || statementTimeoutMs <= 0) throw new IllegalStateException("ODS_MIGRATION_TIMEOUT_INVALID");
                    statement.execute("SET LOCAL lock_timeout = " + lockTimeoutMs);
                    statement.execute("SET LOCAL statement_timeout = " + statementTimeoutMs);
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
                var plan = OdsSchemaDiff.plan(expected, before.structure(), true, backupId != null);
                if (plan.action() == OdsSchemaDiff.Action.BLOCKED
                        || plan.action() == OdsSchemaDiff.Action.CREATE) {
                    throw new IllegalStateException(
                            "ODS_SCHEMA_MIGRATION_BLOCKED：" + String.join("；", plan.blockers()));
                }
                if (backupId != null) {
                    String backup = quote(target.schema()) + "." + quote("_dts_ods_backup_" + backupId.toString().replace("-", ""));
                    try (var statement = connection.createStatement()) {
                        statement.execute("CREATE TABLE " + backup + " AS TABLE " + quote(target.schema()) + "." + quote(name));
                    }
                }
                var views = plan.changes().stream()
                        .filter(change -> OdsSchemaDiff.REBUILD_VIEW.equals(change.kind()))
                        .map(OdsSchemaDiff.Change::field)
                        .toList();
                List<ViewCopy> copies = new ArrayList<>();
                String searchPath = null;
                if (!views.isEmpty()) {
                    try (var statement = connection.createStatement()) {
                        for (String view : views) statement.execute("LOCK TABLE " + qualified(view) + " IN ACCESS EXCLUSIVE MODE");
                    }
                    // With the table and its views locked, nobody can add a reader; recheck that nothing moved meanwhile.
                    if (!Objects.equals(expectedFingerprint, inspect(connection, target, List.of(name)).get(name).fingerprint()))
                        throw new IllegalStateException("ODS_SCHEMA_PREVIEW_STALE：表结构已变化，请重新检查");
                    try (var statement = connection.createStatement();
                            var rows = statement.executeQuery("select pg_catalog.current_setting('search_path')")) {
                        rows.next();
                        searchPath = rows.getString(1);
                    }
                    try (var statement = connection.createStatement()) {
                        // Every name in the saved definitions is then written with its schema.
                        statement.execute("SET LOCAL search_path TO pg_catalog");
                    }
                    try {
                        for (String view : views) copies.add(captureView(connection, view));
                        try (var statement = connection.createStatement()) {
                            for (var copy : copies) statement.execute("DROP VIEW " + copy.relation() + " RESTRICT");
                        }
                    } catch (SQLException failure) {
                        throw viewFailure(failure);
                    }
                }
                for (var change : plan.changes()) {
                    if (OdsSchemaDiff.REBUILD_VIEW.equals(change.kind())) continue;
                    String relation = quote(target.schema()) + "." + quote(name);
                    String type = change.afterType() == null ? null : OdsSchemaDiff.physicalType(change.afterType());
                    String sql =
                            switch (change.kind()) {
                                case "ADD_NULLABLE" ->
                                        "ALTER TABLE "
                                                + relation
                                                + " ADD COLUMN "
                                                + quote(change.field())
                                                + " "
                                                + type;
                                case "DROP_COLUMN" -> "ALTER TABLE " + relation + " DROP COLUMN " + quote(change.field()) + " RESTRICT";
                                case "WIDEN", "ALTER_TYPE" ->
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
                for (var copy : copies) {
                    try {
                        recreateView(connection, copy);
                    } catch (SQLException failure) {
                        throw viewFailure(failure);
                    }
                }
                if (searchPath != null) {
                    try (var query = connection.prepareStatement("select pg_catalog.set_config('search_path', ?, true)")) {
                        query.setString(1, searchPath);
                        query.execute();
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
            Map<String, Long> rowCounts = new LinkedHashMap<>(), sizes = new LinkedHashMap<>();
            Map<String, String> signatures = new LinkedHashMap<>();
            Map<String, String> kinds = new LinkedHashMap<>();
            Set<String> legacyEmptyViews = new HashSet<>();
            Map<String, List<OdsSchemaDiff.Column>> columns = new LinkedHashMap<>();
            Map<String, List<String>> dependencies = new LinkedHashMap<>();
            try (var query =
                    connection.prepareStatement(
                            """
select c.relname, c.oid::bigint as object_id, c.relkind::text, c.reltuples::bigint as estimated_rows,
       case when c.relkind in ('r','m') then pg_total_relation_size(c.oid) end as bytes,
       case when c.relkind='v' then pg_catalog.pg_get_viewdef(c.oid) ~ 'WHERE false[[:space:]]+LIMIT 0[)]'
            else false end as legacy_empty_view,
       md5(jsonb_build_array(
         (select jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,a.attidentity,
                   a.attgenerated,a.attcollation,d.adbin::text) order by a.attnum)
            from pg_catalog.pg_attribute a left join pg_catalog.pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
           where a.attrelid=c.oid and a.attnum>0 and not a.attisdropped),
         (select jsonb_agg(to_jsonb(k) order by k.oid) from pg_catalog.pg_constraint k where k.conrelid=c.oid)
       )::text) as column_signature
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
                        signatures.put(name, rows.getString("column_signature"));
                        rowCounts.put(name,rows.getObject("estimated_rows",Long.class));
                        sizes.put(name,rows.getObject("bytes",Long.class));
                        String kind = rows.getString("relkind");
                        kinds.put(name, "r".equals(kind) ? "TABLE" : kind);
                        if (rows.getBoolean("legacy_empty_view")) legacyEmptyViews.add(name);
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
            try (var query = connection.prepareStatement(DEPENDENCIES)) {
                query.setQueryTimeout(8);
                query.setString(1, target.schema());
                query.setArray(2, ids);
                try (var rows = query.executeQuery()) {
                    while (rows.next()) {
                        String kind = rows.getString("dependency_kind"),
                                schema = rows.getString("object_schema"),
                                object = rows.getString("object_name");
                        // A view is only rebuilt when its name can be written without quoting tricks.
                        if ("VIEW".equals(kind) && !(IDENTIFIER.matcher(schema).matches() && IDENTIFIER.matcher(object).matches()))
                            kind = "VIEW_IN_USE";
                        dependencies
                                .computeIfAbsent(rows.getString("relname"), ignored -> new ArrayList<>())
                                .add(kind + ":" + (schema == null ? object : schema + "." + object));
                    }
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
                String targetPrefix =
                        target.dataSourceId()
                                + "|"
                                + target.credentialVersionRef()
                                + "|"
                                + target.database()
                                + "|"
                                + target.schema()
                                + "|"
                                + name
                                + "|";
                String fingerprint = hash(targetPrefix + table);
                // Dependent views matter for reviewed DDL. They do not change writes to the base table.
                var writeDependencies = table.dependencies().stream()
                        .filter(d -> !(d.startsWith("VIEW:") || d.startsWith("VIEW_IN_USE:") || d.startsWith("MATERIALIZED_VIEW:")))
                        .toList();
                String ingestionFingerprint = writeDependencies.size() == table.dependencies().size()
                        ? fingerprint
                        : hash(targetPrefix + new OdsSchemaDiff.Table(table.exists(), table.kind(), table.objectId(),
                                table.columns(), writeDependencies));
                result.put(
                        name,
                        new Observation(
                                target.database(),
                                target.schema(),
                                name,
                                fingerprint,
                                inspectedAt,
                                table,
                                target.dataSourceId(), ingestionFingerprint, rowCounts.get(name), sizes.get(name), signatures.get(name),
                                legacyEmptyViews.contains(name)));
            }
            return Map.copyOf(result);
        } finally {
            ids.free();
        }
    }

    /**
     * Objects that stop ALTER TYPE, as {@code KIND:schema.name}. VIEW means a plain view that nothing else uses (no other
     * view, function, trigger, extra rule, column default or column grant), so it can be dropped and recreated as is.
     */
    private static final String DEPENDENCIES =
            """
with targets as (
  select c.oid, c.relname
    from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
   where n.nspname=? and c.relname=any(?)
), readers as (
  select distinct t.relname, v.oid, v.relkind, vn.nspname, v.relname as object_name, r.rulename='_RETURN' as select_rule
    from targets t
    join pg_catalog.pg_depend d on d.refclassid='pg_catalog.pg_class'::regclass and d.refobjid=t.oid
                               and d.classid='pg_catalog.pg_rewrite'::regclass
    join pg_catalog.pg_rewrite r on r.oid=d.objid
    join pg_catalog.pg_class v on v.oid=r.ev_class
    join pg_catalog.pg_namespace vn on vn.oid=v.relnamespace
   where r.ev_class<>t.oid
)
select distinct relname,
       case when relkind='m' then 'MATERIALIZED_VIEW'
            when relkind<>'v' or not select_rule then 'RULE'
            when exists(select 1 from pg_catalog.pg_depend x
                         where x.refclassid='pg_catalog.pg_class'::regclass and x.refobjid=readers.oid and x.deptype<>'i'
                           and not (x.classid='pg_catalog.pg_rewrite'::regclass and x.objid in
                                    (select own.oid from pg_catalog.pg_rewrite own
                                      where own.ev_class=readers.oid and own.rulename='_RETURN')))
              or exists(select 1 from pg_catalog.pg_attribute a where a.attrelid=readers.oid and a.attacl is not null)
              then 'VIEW_IN_USE'
            else 'VIEW' end as dependency_kind,
       nspname as object_schema, object_name
  from readers
union
select t.relname, 'FOREIGN_KEY', kn.nspname, kc.relname
  from targets t
  join pg_catalog.pg_constraint k on k.confrelid=t.oid and k.contype='f' and k.conrelid<>t.oid
  join pg_catalog.pg_class kc on kc.oid=k.conrelid
  join pg_catalog.pg_namespace kn on kn.oid=kc.relnamespace
union
select t.relname, 'CONSTRAINT', null, k.conname
  from targets t join pg_catalog.pg_constraint k on k.conrelid=t.oid and k.contype in ('f','c','u','x')
 order by 1, 2, 3, 4
""";

    /** One plain view, captured right before it is dropped so it can be recreated as it was. */
    private record ViewCopy(
            String relation, String create, List<String> restore, List<String> columns, List<String> privileges) {}

    private static ViewCopy captureView(Connection connection, String qualified) throws SQLException {
        int dot = qualified.indexOf('.');
        String schema = qualified.substring(0, dot), name = qualified.substring(dot + 1);
        identifier(schema);
        identifier(name);
        String relation = quote(schema) + "." + quote(name);
        String create;
        List<String> restore = new ArrayList<>(), columns = new ArrayList<>();
        long oid;
        try (var query = connection.prepareStatement(
                """
select c.oid,
       pg_catalog.format('CREATE VIEW %I.%I%s AS %s', n.nspname, c.relname,
              case when c.reloptions is null then '' else ' WITH (' || pg_catalog.array_to_string(c.reloptions, ', ') || ')' end,
              pg_catalog.rtrim(pg_catalog.pg_get_viewdef(c.oid), ';')) as create_sql,
       pg_catalog.format('ALTER VIEW %I.%I OWNER TO %I', n.nspname, c.relname, pg_catalog.pg_get_userbyid(c.relowner)) as owner_sql,
       case when d.description is not null
            then pg_catalog.format('COMMENT ON VIEW %I.%I IS %L', n.nspname, c.relname, d.description) end as comment_sql
  from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
  left join pg_catalog.pg_description d on d.objoid=c.oid and d.classoid='pg_catalog.pg_class'::regclass and d.objsubid=0
 where n.nspname=? and c.relname=? and c.relkind='v'
""")) {
            query.setString(1, schema);
            query.setString(2, name);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException("ODS_SCHEMA_PREVIEW_STALE：依赖视图已变化，请重新检查");
                oid = rows.getLong("oid");
                create = rows.getString("create_sql");
                restore.add(rows.getString("owner_sql"));
                if (rows.getString("comment_sql") != null) restore.add(rows.getString("comment_sql"));
            }
        }
        try (var query = connection.prepareStatement(
                """
select a.attname,
       case when d.description is not null
            then pg_catalog.format('COMMENT ON COLUMN %I.%I.%I IS %L', ?, ?, a.attname, d.description) end as comment_sql
  from pg_catalog.pg_attribute a
  left join pg_catalog.pg_description d on d.objoid=a.attrelid and d.classoid='pg_catalog.pg_class'::regclass and d.objsubid=a.attnum
 where a.attrelid=? and a.attnum>0 and not a.attisdropped order by a.attnum
""")) {
            query.setString(1, schema);
            query.setString(2, name);
            query.setLong(3, oid);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    columns.add(rows.getString("attname"));
                    if (rows.getString("comment_sql") != null) restore.add(rows.getString("comment_sql"));
                }
            }
        }
        // Grants to anyone but the owner; the owner's own rights come with ownership.
        try (var query = connection.prepareStatement(
                """
select pg_catalog.format('GRANT %s ON %I.%I TO %s%s', e.privilege_type, ?, ?,
              case when e.grantee=0 then 'PUBLIC' else pg_catalog.quote_ident(pg_catalog.pg_get_userbyid(e.grantee)) end,
              case when e.is_grantable then ' WITH GRANT OPTION' else '' end)
  from pg_catalog.pg_class c, pg_catalog.aclexplode(c.relacl) e
 where c.oid=? and e.grantee<>c.relowner order by 1
""")) {
            query.setString(1, schema);
            query.setString(2, name);
            query.setLong(3, oid);
            try (var rows = query.executeQuery()) {
                while (rows.next()) restore.add(rows.getString(1));
            }
        }
        return new ViewCopy(relation, create, List.copyOf(restore), List.copyOf(columns), privileges(connection, oid));
    }

    /** Effective privileges (who, what, may grant on); a missing ACL means the owner's defaults. */
    private static List<String> privileges(Connection connection, long oid) throws SQLException {
        List<String> result = new ArrayList<>();
        try (var query = connection.prepareStatement(
                """
select e.grantee::text || ':' || e.privilege_type || ':' || e.is_grantable::text
  from pg_catalog.pg_class c, pg_catalog.aclexplode(coalesce(c.relacl, pg_catalog.acldefault('r', c.relowner))) e
 where c.oid=? order by 1
""")) {
            query.setLong(1, oid);
            try (var rows = query.executeQuery()) {
                while (rows.next()) result.add(rows.getString(1));
            }
        }
        return result;
    }

    private static void recreateView(Connection connection, ViewCopy view) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(view.create());
        }
        long oid;
        List<String> columns = new ArrayList<>(), revokes = new ArrayList<>();
        try (var query = connection.prepareStatement(
                "select ?::regclass::oid::bigint")) {
            query.setString(1, view.relation());
            try (var rows = query.executeQuery()) {
                rows.next();
                oid = rows.getLong(1);
            }
        }
        // Default privileges may hand the new view extra grants; clear them before restoring the old ones.
        try (var query = connection.prepareStatement(
                """
select distinct pg_catalog.format('REVOKE ALL ON %s FROM %s', ?,
              case when e.grantee=0 then 'PUBLIC' else pg_catalog.quote_ident(pg_catalog.pg_get_userbyid(e.grantee)) end)
  from pg_catalog.pg_class c, pg_catalog.aclexplode(c.relacl) e where c.oid=? and e.grantee<>c.relowner
""")) {
            query.setString(1, view.relation());
            query.setLong(2, oid);
            try (var rows = query.executeQuery()) {
                while (rows.next()) revokes.add(rows.getString(1));
            }
        }
        try (var statement = connection.createStatement()) {
            for (String sql : revokes) statement.execute(sql);
            for (String sql : view.restore()) statement.execute(sql);
        }
        try (var query = connection.prepareStatement(
                "select attname from pg_catalog.pg_attribute where attrelid=? and attnum>0 and not attisdropped order by attnum")) {
            query.setLong(1, oid);
            try (var rows = query.executeQuery()) {
                while (rows.next()) columns.add(rows.getString(1));
            }
        }
        if (!columns.equals(view.columns()) || !privileges(connection, oid).equals(view.privileges()))
            throw new IllegalStateException("ODS_VIEW_REBUILD_MISMATCH：" + view.relation());
    }

    /** Lock waits stay retryable; anything else while handling a view is reported as a failed rebuild. */
    private static OdsPreparationFailure viewFailure(SQLException failure) {
        var typed = OdsPreparationFailure.database("ODS_VIEW_REBUILD_FAILED", failure);
        return typed.retryable() ? typed : new OdsPreparationFailure("ODS_VIEW_REBUILD_FAILED", false, failure);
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

    private static final java.util.regex.Pattern IDENTIFIER = java.util.regex.Pattern.compile("[a-z_][a-z0-9_]{0,62}");

    private static void identifier(String value) {
        if (value == null || !IDENTIFIER.matcher(value).matches())
            throw new IllegalArgumentException("ODS_TARGET_IDENTIFIER_INVALID");
    }

    private static String qualified(String schemaAndName) {
        int dot = schemaAndName.indexOf('.');
        if (dot < 0) throw new IllegalArgumentException("ODS_TARGET_IDENTIFIER_INVALID");
        return quote(schemaAndName.substring(0, dot)) + "." + quote(schemaAndName.substring(dot + 1));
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
