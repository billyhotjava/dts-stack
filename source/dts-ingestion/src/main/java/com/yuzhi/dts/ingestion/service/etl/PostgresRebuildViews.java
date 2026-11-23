package com.yuzhi.dts.ingestion.service.etl;

import static com.yuzhi.dts.ingestion.service.etl.AtomicModelRefreshPlan.quote;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** PostgreSQL catalog snapshots for the target transaction of a confirmed file table rebuild. */
final class PostgresRebuildViews {

    private static final String OWNED_SEQUENCES = """
        WITH owned_sequences AS (
            SELECT seq.relname,seq.relnamespace,seq.relowner,seq.relacl
              FROM pg_catalog.pg_depend d JOIN pg_catalog.pg_class seq ON seq.oid=d.objid AND seq.relkind='S'
             WHERE d.classid='pg_catalog.pg_class'::regclass AND d.refclassid='pg_catalog.pg_class'::regclass
               AND d.refobjid=?::oid AND d.refobjsubid>0 AND d.deptype IN ('a','i')
        )
        """;
    // PostgreSQL does not record pg_depend rows for pinned built-in objects.
    private static final Pattern EXPRESSION_BINDING = Pattern.compile(
        ":(?:funcid|opno|opfuncid|aggfnoid|winfnoid|hashfuncid|negfuncid|eqop|sortop|hashfunc|samplehandler|elemfuncid) [0-9]+"
    );
    private static final Pattern WHOLE_ROW = Pattern.compile(":varattno 0 :vartype ([0-9]+)");

    private PostgresRebuildViews() {}

    record ViewRef(String schema, String name) {
        String qualified() {
            return quote(schema) + "." + quote(name);
        }
    }

    private record ViewDefinition(ViewRef ref, String definition, Access access, List<ViewColumn> columns, ViewSemantics semantics) {}

    private record ViewColumn(String name, int type, int typeModifier, int collation, String comment) {}

    private record ViewSemantics(String externalDependencies, List<String> expressionBindings, List<InputColumn> inputs) {}

    private record InputColumn(String name, String type, int typeModifier, long collation) {}

    private record Privilege(String role, String name, boolean grantable) {
        String grantee() {
            return role == null ? "PUBLIC" : quote(role);
        }
    }

    private record Access(String owner, String comment, List<Privilege> privileges) {}

    static final class Candidates {
        private final Map<Long, ViewRef> views;

        private Candidates(Map<Long, ViewRef> views) {
            this.views = views;
        }

        List<ViewRef> views() {
            return List.copyOf(views.values());
        }

        void lock(Connection connection) throws SQLException {
            try (var statement = connection.createStatement()) {
                for (var view : views.values()) {
                    // LOCK TABLE, including ONLY, recursively locks a view's base relations.
                    // Setting the already-qualified schema to itself locks just the view and cannot move it.
                    statement.execute("ALTER VIEW " + view.qualified() + " SET SCHEMA " + quote(view.schema()));
                }
            }
        }

        /** Called after the same transaction has locked the views and then the ODS table. */
        Plan capture(Connection connection, long targetOid) throws SQLException {
            if (!views.equals(findCandidates(connection, targetOid).views)) {
                throw new IllegalStateException("FILE_RECREATE_DEPENDENCIES_CHANGED：原表的依赖视图已变化，请重新执行。");
            }
            if (views.isEmpty()) return new Plan(null, List.of());
            String searchPath = searchPath(connection);
            setSearchPath(connection, "pg_catalog");
            String target = qualifiedRelation(connection, targetOid);
            List<ViewDefinition> definitions = new ArrayList<>(views.size());
            for (var view : views.entrySet()) {
                definitions.add(captureView(connection, view.getValue(), view.getKey(), targetOid));
            }
            setSearchPath(connection, searchPath);
            return new Plan(target, List.copyOf(definitions));
        }
    }

    static final class Plan {
        private final String target;
        private final List<ViewDefinition> definitions;

        private Plan(String target, List<ViewDefinition> definitions) {
            this.target = target;
            this.definitions = definitions;
        }

        void drop(Connection connection) throws SQLException {
            try (var statement = connection.createStatement()) {
                for (var view : definitions) statement.execute("DROP VIEW " + view.ref().qualified() + " RESTRICT");
            }
        }

        void restore(Connection connection) throws SQLException {
            if (definitions.isEmpty()) return;
            String searchPath = searchPath(connection);
            setSearchPath(connection, "pg_catalog");
            long targetOid = objectId(connection, target);
            try (var statement = connection.createStatement()) {
                for (var view : definitions) {
                    String relation = view.ref().qualified();
                    statement.execute(view.definition());
                    restoreAccess(connection, view.ref(), "VIEW", view.access());
                    for (var column : view.columns()) {
                        if (column.comment() != null) {
                            statement.execute("COMMENT ON COLUMN " + relation + "." + quote(column.name())
                                + " IS " + literal(column.comment()));
                        }
                    }
                    long viewOid = objectId(connection, relation);
                    if (!view.columns().equals(viewColumns(connection, viewOid))) {
                        throw new IllegalStateException("FILE_RECREATE_VIEW_CHANGED：恢复后的视图字段与原定义不一致 " + relation);
                    }
                    if (!view.semantics().equals(viewSemantics(connection, viewOid, targetOid))) {
                        throw new IllegalStateException(
                            "FILE_RECREATE_VIEW_SEMANTICS_CHANGED：恢复后的视图引用或字段计算语义发生变化 " + relation
                        );
                    }
                }
            }
            setSearchPath(connection, searchPath);
        }
    }

    static final class TargetAccess {
        private final Access access;

        private TargetAccess(Access access) {
            this.access = access;
        }

        void restore(Connection connection, String schema, String table) throws SQLException {
            var target = new ViewRef(schema, table);
            long targetOid = objectId(connection, target.qualified());
            revokeDefaultSequenceGrants(connection, targetOid);
            restoreAccess(connection, target, "TABLE", access);
            if (hasCustomSequenceAccess(connection, targetOid)) {
                throw new IllegalStateException("FILE_RECREATE_ACCESS_CHANGED：恢复后的自增序列权限不符合原表 " + target.qualified());
            }
        }
    }

    /** Discover direct view candidates before locking the ODS table. */
    static Candidates findCandidates(Connection connection, long targetOid) throws SQLException {
        var views = new LinkedHashMap<Long, ViewRef>();
        try (var query = connection.prepareStatement("""
            SELECT DISTINCT v.oid::bigint, n.nspname, v.relname,
                   pg_catalog.pg_describe_object(d.classid,d.objid,d.objsubid) AS dependent_object
              FROM pg_catalog.pg_depend d
              LEFT JOIN pg_catalog.pg_rewrite r ON d.classid='pg_catalog.pg_rewrite'::regclass AND r.oid=d.objid
              LEFT JOIN pg_catalog.pg_class v ON v.oid=r.ev_class AND v.relkind='v' AND r.rulename='_RETURN'
              LEFT JOIN pg_catalog.pg_namespace n ON n.oid=v.relnamespace
              LEFT JOIN pg_catalog.pg_constraint own ON d.classid='pg_catalog.pg_constraint'::regclass AND own.oid=d.objid
             WHERE d.refclassid='pg_catalog.pg_class'::regclass AND d.refobjid=?::oid AND d.deptype='n'
               AND (own.conrelid IS NULL OR own.conrelid<>d.refobjid)
             ORDER BY n.nspname,v.relname,dependent_object
            """)) {
            query.setLong(1, targetOid);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    Long viewOid = rows.getObject(1, Long.class);
                    if (viewOid == null) throw unsupportedDependency(rows.getString("dependent_object"));
                    views.putIfAbsent(viewOid, new ViewRef(rows.getString("nspname"), rows.getString("relname")));
                }
            }
        }
        return new Candidates(views);
    }

    static TargetAccess captureTargetAccess(Connection connection, long targetOid) throws SQLException {
        try (var query = connection.prepareStatement("""
            SELECT c.relkind='r' AND c.relpersistence='p' AND c.relreplident='d' AND c.reloptions IS NULL AND c.reltablespace=0
                   AND NOT c.relispartition AND NOT c.relrowsecurity AND NOT c.relforcerowsecurity
                   AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_policy p WHERE p.polrelid=c.oid)
                   AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_rewrite r WHERE r.ev_class=c.oid)
                   AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_inherits i WHERE i.inhrelid=c.oid OR i.inhparent=c.oid)
                   AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_publication_rel p WHERE p.prrelid=c.oid)
                   AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_publication p WHERE p.puballtables)
                   AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_publication_namespace p WHERE p.pnnspid=c.relnamespace)
              FROM pg_catalog.pg_class c WHERE c.oid=?::oid
            """)) {
            query.setLong(1, targetOid);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || !rows.getBoolean(1) || hasUnsupportedAccess(connection, targetOid)
                    || hasCustomSequenceAccess(connection, targetOid)) {
                    throw new IllegalStateException(
                        "FILE_RECREATE_ACCESS_UNSUPPORTED：原表使用无法自动恢复的权限、存储、复制或触发器配置"
                    );
                }
            }
        }
        try (var query = connection.prepareStatement("""
            SELECT '约束 ' || c.conname FROM pg_catalog.pg_constraint c
             WHERE c.conrelid=?::oid AND c.contype IN ('c','f','u','x')
            UNION ALL
            SELECT '索引 ' || c.relname FROM pg_catalog.pg_index i JOIN pg_catalog.pg_class c ON c.oid=i.indexrelid
             WHERE i.indrelid=?::oid AND NOT i.indisprimary
            ORDER BY 1 LIMIT 1
            """)) {
            query.setLong(1, targetOid);
            query.setLong(2, targetOid);
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    throw new IllegalStateException("FILE_RECREATE_TABLE_STRUCTURE_UNSUPPORTED：原表存在需另行处理的 " + rows.getString(1));
                }
            }
        }
        return new TargetAccess(access(connection, targetOid));
    }

    private static boolean hasCustomSequenceAccess(Connection connection, long targetOid) throws SQLException {
        try (var query = connection.prepareStatement(OWNED_SEQUENCES + """
            SELECT 1 FROM owned_sequences seq WHERE NOT (
                 coalesce(seq.relacl,pg_catalog.acldefault('s',seq.relowner)) @> pg_catalog.acldefault('s',seq.relowner)
                 AND coalesce(seq.relacl,pg_catalog.acldefault('s',seq.relowner)) <@ pg_catalog.acldefault('s',seq.relowner)
             )
            """)) {
            query.setLong(1, targetOid);
            try (var rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static void revokeDefaultSequenceGrants(Connection connection, long targetOid) throws SQLException {
        try (var query = connection.prepareStatement(OWNED_SEQUENCES + """
            SELECT DISTINCT pg_catalog.format('REVOKE ALL PRIVILEGES ON SEQUENCE %I.%I FROM %s',
                n.nspname,seq.relname,
                CASE WHEN p.grantee=0 THEN 'PUBLIC' ELSE pg_catalog.quote_ident(pg_catalog.pg_get_userbyid(p.grantee)) END)
              FROM owned_sequences seq JOIN pg_catalog.pg_namespace n ON n.oid=seq.relnamespace
              CROSS JOIN LATERAL pg_catalog.aclexplode(seq.relacl) p
             WHERE p.grantee<>seq.relowner
            """)) {
            query.setLong(1, targetOid);
            List<String> revokes = new ArrayList<>();
            try (var rows = query.executeQuery()) {
                while (rows.next()) revokes.add(rows.getString(1));
            }
            try (var statement = connection.createStatement()) {
                for (String revoke : revokes) statement.execute(revoke);
            }
        }
    }

    private static ViewDefinition captureView(Connection connection, ViewRef view, long oid, long targetOid) throws SQLException {
        try (var query = connection.prepareStatement("""
            SELECT pg_catalog.format('CREATE VIEW %I.%I%s AS %s', n.nspname, c.relname,
                   CASE WHEN c.reloptions IS NULL THEN '' ELSE ' WITH (' || array_to_string(c.reloptions, ', ') || ')' END,
                   pg_catalog.pg_get_viewdef(c.oid)) AS definition
              FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace
             WHERE c.oid=?::oid AND n.nspname=? AND c.relname=? AND c.relkind='v'
               AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_rewrite r WHERE r.ev_class=c.oid AND r.rulename<>'_RETURN')
               AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_attrdef a WHERE a.adrelid=c.oid)
               AND NOT EXISTS (
                   SELECT 1 FROM pg_catalog.pg_depend d
                    WHERE d.refclassid='pg_catalog.pg_class'::regclass AND d.refobjid=c.oid AND d.deptype<>'i'
                      AND NOT EXISTS (
                          SELECT 1 FROM pg_catalog.pg_rewrite r
                           WHERE d.classid='pg_catalog.pg_rewrite'::regclass AND r.oid=d.objid
                             AND r.ev_class=c.oid AND r.rulename='_RETURN'
                      )
               )
            """)) {
            query.setLong(1, oid);
            query.setString(2, view.schema());
            query.setString(3, view.name());
            try (var rows = query.executeQuery()) {
                if (!rows.next() || hasUnsupportedAccess(connection, oid)) {
                    throw unsupportedDependency(view.schema() + "." + view.name());
                }
                return new ViewDefinition(view, rows.getString("definition"), access(connection, oid), viewColumns(connection, oid),
                    viewSemantics(connection, oid, targetOid));
            }
        }
    }

    private static ViewSemantics viewSemantics(Connection connection, long viewOid, long targetOid) throws SQLException {
        // Built-in concat uses the same string output for text and varchar regardless of declared length.
        // Keep checking concrete input types for other polymorphic functions, such as pg_typeof.
        try (var query = connection.prepareStatement("""
            SELECT r.ev_action::text, source.reltype::text,
                   coalesce((
                       SELECT jsonb_agg(jsonb_build_array(d.refclassid::bigint,d.refobjid::bigint,d.refobjsubid,d.deptype)
                                        ORDER BY d.refclassid,d.refobjid,d.refobjsubid,d.deptype)::text
                         FROM pg_catalog.pg_depend d
                        WHERE d.classid='pg_catalog.pg_rewrite'::regclass AND d.objid=r.oid
                          AND NOT (d.refclassid='pg_catalog.pg_class'::regclass AND d.refobjid IN (r.ev_class,source.oid))
                          AND NOT (d.refclassid='pg_catalog.pg_type'::regclass AND d.refobjid=source.reltype)
                   ),'[]'),
                   EXISTS (
                       SELECT 1
                         FROM pg_catalog.regexp_matches(r.ev_action::text, ':(?:funcid|aggfnoid|winfnoid) ([0-9]+)', 'g') AS f(ids)
                         JOIN pg_catalog.pg_proc p ON p.oid=f.ids[1]::oid
                         JOIN LATERAL unnest(p.proargtypes::oid[]) AS argument(oid) ON true
                         JOIN pg_catalog.pg_type t ON t.oid=argument.oid
                        WHERE t.typtype='p' AND t.typname LIKE 'any%'
                          AND p.oid<>'pg_catalog.concat("any")'::pg_catalog.regprocedure
                   )
              FROM pg_catalog.pg_rewrite r
              JOIN pg_catalog.pg_class source ON source.oid=?::oid
             WHERE r.ev_class=?::oid AND r.rulename='_RETURN'
            """)) {
            query.setLong(1, targetOid);
            query.setLong(2, viewOid);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalStateException("FILE_RECREATE_VIEW_SEMANTICS_CHANGED：无法核对视图的计算语义");
                }
                String action = rows.getString(1);
                String rowType = rows.getString(2);
                boolean readsWholeRow = WHOLE_ROW.matcher(action).results().anyMatch(match -> rowType.equals(match.group(1)));
                List<String> bindings = EXPRESSION_BINDING.matcher(action).results().map(match -> match.group()).toList();
                return new ViewSemantics(rows.getString(3), bindings,
                    sourceColumns(connection, viewOid, targetOid, readsWholeRow, rows.getBoolean(4)));
            }
        }
    }

    private static List<InputColumn> sourceColumns(
        Connection connection, long viewOid, long targetOid, boolean readsWholeRow, boolean observesInputTypes
    ) throws SQLException {
        try (var query = connection.prepareStatement("""
            SELECT a.attname,a.atttypid::text,a.atttypmod,a.attcollation::bigint,
                   a.atttypid IN ('pg_catalog.text'::regtype,'pg_catalog.varchar'::regtype)
              FROM pg_catalog.pg_attribute a
             WHERE a.attrelid=?::oid AND a.attnum>0 AND NOT a.attisdropped
               AND (? OR EXISTS (
                   SELECT 1 FROM pg_catalog.pg_depend d
                   JOIN pg_catalog.pg_rewrite r ON d.classid='pg_catalog.pg_rewrite'::regclass AND r.oid=d.objid
                  WHERE r.ev_class=?::oid AND r.rulename='_RETURN'
                    AND d.refclassid='pg_catalog.pg_class'::regclass AND d.refobjid=a.attrelid AND d.refobjsubid=a.attnum
               ))
             ORDER BY CASE WHEN ? THEN a.attnum ELSE 0 END, a.attname
            """)) {
            query.setLong(1, targetOid);
            query.setBoolean(2, readsWholeRow);
            query.setLong(3, viewOid);
            query.setBoolean(4, readsWholeRow);
            try (var rows = query.executeQuery()) {
                List<InputColumn> columns = new ArrayList<>();
                while (rows.next()) {
                    // Text and varchar can share a binding when no expression observes their concrete type.
                    boolean compatibleText = !readsWholeRow && !observesInputTypes && rows.getBoolean(5);
                    columns.add(new InputColumn(rows.getString(1), compatibleText ? "text" : rows.getString(2),
                        compatibleText ? -1 : rows.getInt(3), rows.getLong(4)));
                }
                return List.copyOf(columns);
            }
        }
    }

    private static boolean hasUnsupportedAccess(Connection connection, long oid) throws SQLException {
        try (var query = connection.prepareStatement("""
            SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_attribute a WHERE a.attrelid=o.oid AND a.attacl IS NOT NULL)
                OR EXISTS (SELECT 1 FROM pg_catalog.pg_trigger t WHERE t.tgrelid=o.oid AND NOT t.tgisinternal)
                OR EXISTS (SELECT 1 FROM pg_catalog.pg_seclabel s WHERE s.classoid='pg_catalog.pg_class'::regclass AND s.objoid=o.oid)
                OR EXISTS (SELECT 1 FROM pg_catalog.pg_class c, pg_catalog.aclexplode(c.relacl) a
                            WHERE c.oid=o.oid AND a.grantor<>c.relowner)
                OR EXISTS (SELECT 1 FROM pg_catalog.pg_depend d
                            WHERE d.classid='pg_catalog.pg_class'::regclass AND d.objid=o.oid AND d.deptype='e')
              FROM (SELECT ?::oid AS oid) o
            """)) {
            query.setLong(1, oid);
            try (var rows = query.executeQuery()) {
                rows.next();
                return rows.getBoolean(1);
            }
        }
    }

    private static List<ViewColumn> viewColumns(Connection connection, long oid) throws SQLException {
        try (var query = connection.prepareStatement("""
            SELECT a.attname,a.atttypid::int,a.atttypmod,a.attcollation::int,
                   pg_catalog.col_description(a.attrelid,a.attnum)
              FROM pg_catalog.pg_attribute a
             WHERE a.attrelid=?::oid AND a.attnum>0 AND NOT a.attisdropped ORDER BY a.attnum
            """)) {
            query.setLong(1, oid);
            try (var rows = query.executeQuery()) {
                List<ViewColumn> columns = new ArrayList<>();
                while (rows.next()) {
                    columns.add(new ViewColumn(rows.getString(1), rows.getInt(2), rows.getInt(3), rows.getInt(4), rows.getString(5)));
                }
                return List.copyOf(columns);
            }
        }
    }

    private static Access access(Connection connection, long oid) throws SQLException {
        try (var query = connection.prepareStatement("""
            SELECT pg_catalog.pg_get_userbyid(c.relowner), pg_catalog.obj_description(c.oid,'pg_class'),
                   CASE WHEN p.grantee<>0 THEN pg_catalog.pg_get_userbyid(p.grantee) END,
                   p.privilege_type,p.is_grantable
              FROM pg_catalog.pg_class c LEFT JOIN LATERAL
                   pg_catalog.aclexplode(coalesce(c.relacl,pg_catalog.acldefault('r',c.relowner))) p ON true
             WHERE c.oid=?::oid ORDER BY p.grantee,p.privilege_type,p.is_grantable
            """)) {
            query.setLong(1, oid);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException("FILE_RECREATE_OBJECT_CHANGED：原表或视图已变化");
                String owner = rows.getString(1);
                String comment = rows.getString(2);
                List<Privilege> privileges = new ArrayList<>();
                do {
                    String name = rows.getString(4);
                    if (name != null) privileges.add(new Privilege(rows.getString(3), name, rows.getBoolean(5)));
                } while (rows.next());
                return new Access(owner, comment, List.copyOf(privileges));
            }
        }
    }

    private static void restoreAccess(Connection connection, ViewRef object, String kind, Access original) throws SQLException {
        String relation = object.qualified();
        long oid = objectId(connection, relation);
        Access created = access(connection, oid);
        try (var statement = connection.createStatement()) {
            // A different creator's default privileges must not make the new relation more widely visible.
            for (String grantee : created.privileges().stream().filter(p -> !Objects.equals(p.role(), created.owner()))
                .map(Privilege::grantee).distinct().toList()) {
                statement.execute("REVOKE ALL PRIVILEGES ON " + relation + " FROM " + grantee);
            }
            if (!created.owner().equals(original.owner())) {
                statement.execute("ALTER " + kind + " " + relation + " OWNER TO " + quote(original.owner()));
            }
            for (var grant : original.privileges()) {
                if (!Objects.equals(grant.role(), original.owner())) {
                    statement.execute("GRANT " + grant.name() + " ON " + relation + " TO " + grant.grantee()
                        + (grant.grantable() ? " WITH GRANT OPTION" : ""));
                }
            }
            if (!Objects.equals(created.comment(), original.comment())) {
                statement.execute("COMMENT ON " + kind + " " + relation + " IS " + literal(original.comment()));
            }
        }
        if (!original.equals(access(connection, oid))) {
            throw new IllegalStateException("FILE_RECREATE_ACCESS_CHANGED：恢复后的所有者、权限或描述与原对象不一致 " + relation);
        }
    }

    private static long objectId(Connection connection, String relation) throws SQLException {
        try (var query = connection.prepareStatement("SELECT ?::regclass::oid::bigint")) {
            query.setString(1, relation);
            try (var rows = query.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private static String qualifiedRelation(Connection connection, long oid) throws SQLException {
        try (var query = connection.prepareStatement("""
            SELECT pg_catalog.format('%I.%I',n.nspname,c.relname)
              FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid=c.relnamespace
             WHERE c.oid=?::oid
            """)) {
            query.setLong(1, oid);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException("FILE_RECREATE_OBJECT_CHANGED：原表已变化");
                return rows.getString(1);
            }
        }
    }

    private static String searchPath(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT pg_catalog.current_setting('search_path')")) {
            rows.next();
            return rows.getString(1);
        }
    }

    private static void setSearchPath(Connection connection, String path) throws SQLException {
        try (var query = connection.prepareStatement("SELECT pg_catalog.set_config('search_path',?,true)")) {
            query.setString(1, path);
            query.execute();
        }
    }

    private static String literal(String value) {
        return value == null ? "NULL" : "E'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    private static IllegalStateException unsupportedDependency(String object) {
        return new IllegalStateException("FILE_RECREATE_DEPENDENCIES：存在无法自动重建的依赖对象 " + object);
    }
}
