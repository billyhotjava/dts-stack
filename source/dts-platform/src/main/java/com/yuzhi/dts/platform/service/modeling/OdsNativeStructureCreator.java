package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;

import org.springframework.stereotype.Service;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Creates only the validated structure grammar; uploaded SQL/default expressions are never
 * executed.
 */
@Service
public class OdsNativeStructureCreator {
    private final DbtTargetConnectionFactory targets;
    private final OdsTargetSchemaInspector schemas;

    public OdsNativeStructureCreator(
            DbtTargetConnectionFactory targets, OdsTargetSchemaInspector schemas) {
        this.targets = targets;
        this.schemas = schemas;
    }

    public OdsTargetSchemaInspector.Observation create(
            OdsPreparationService.Preparation plan, UUID operation) {
        var runtime = targets.resolveRuntimeTarget();
        if (!Objects.equals(plan.dataSourceId(), runtime.dataSourceId())
                || !Objects.equals(plan.databaseName(), runtime.database())
                || !Objects.equals(plan.schemaName(), runtime.schema()))
            throw new IllegalStateException("ODS_EXECUTION_TARGET_CHANGED");
        var current = schemas.inspect(List.of(plan.tableName())).get(plan.tableName());
        if (current.structure().exists()
                || !Objects.equals(plan.fingerprint(), current.fingerprint())) {
            throw new IllegalStateException("ODS_SCHEMA_PREVIEW_STALE");
        }
        try (var c = targets.open(runtime)) {
            c.setAutoCommit(false);
            try {
                if (!Objects.equals(c.getCatalog(), runtime.database()))
                    throw new IllegalStateException("ODS_EXECUTION_TARGET_CHANGED");
                try (var s = c.createStatement()) {
                    s.execute("SET LOCAL lock_timeout='2s'");
                    s.execute("SET LOCAL statement_timeout='30s'");
                    s.execute("CREATE SCHEMA IF NOT EXISTS " + quote(plan.schemaName()));
                    String columns =
                            plan.declaredColumns().stream()
                                    .map(OdsNativeStructureCreator::column)
                                    .collect(java.util.stream.Collectors.joining(","));
                    String keys =
                            plan.declaredColumns().stream()
                                    .filter(OdsSchemaDiff.Column::primaryKey)
                                    .map(f -> quote(f.name()))
                                    .collect(java.util.stream.Collectors.joining(","));
                    String relation = quote(plan.schemaName()) + "." + quote(plan.tableName());
                    s.execute(
                            "CREATE TABLE "
                                    + relation
                                    + " ("
                                    + columns
                                    + (keys.isEmpty() ? "" : ", PRIMARY KEY (" + keys + ")")
                                    + ")");
                    // Atomic provenance distinguishes our committed creation from a same-name
                    // external table after a crash.
                    s.execute("COMMENT ON TABLE " + relation + " IS 'dts:ods:" + operation + "'");
                }
                c.commit();
            } catch (SQLException | RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        } catch (SQLException failure) {
            throw OdsPreparationFailure.database("ODS_STRUCTURE_CREATION_FAILED", failure);
        }
        return schemas.inspect(List.of(plan.tableName())).get(plan.tableName());
    }

    public boolean createdBy(OdsPreparationService.Preparation plan, UUID operation) {
        return ("dts:ods:" + operation)
                .equals(
                        creationMarker(
                                plan.dataSourceId(),
                                plan.databaseName(),
                                plan.schemaName(),
                                plan.tableName()));
    }

    /**
     * Returns the provenance comment written on tables this class creates ({@code dts:ods:<approval
     * id>}), or null when the table is absent or the runtime target differs.
     */
    public String creationMarker(UUID dataSourceId, String database, String schema, String table) {
        var runtime = targets.resolveRuntimeTarget();
        if (!Objects.equals(dataSourceId, runtime.dataSourceId())
                || !Objects.equals(database, runtime.database())
                || !Objects.equals(schema, runtime.schema())) return null;
        try (var c = targets.open(runtime);
                var q =
                        c.prepareStatement(
                                """
select pg_catalog.obj_description(c.oid,'pg_class') from pg_catalog.pg_class c
  join pg_catalog.pg_namespace n on n.oid=c.relnamespace where n.nspname=? and c.relname=? and c.relkind='r'
""")) {
            q.setQueryTimeout(8);
            q.setString(1, schema);
            q.setString(2, table);
            try (var r = q.executeQuery()) {
                return r.next() ? r.getString(1) : null;
            }
        } catch (SQLException failure) {
            throw OdsPreparationFailure.database("ODS_CREATION_PROVENANCE_UNAVAILABLE", failure);
        }
    }

    static String column(OdsSchemaDiff.Column field) {
        String result = quote(field.name()) + " " + OdsSchemaDiff.physicalType(field.dataType());
        if (!"NONE".equals(field.generation())) {
            if (!field.primaryKey()
                    || field.nullable()
                    || !List.of("integer", "bigint").contains(field.dataType())) {
                throw new IllegalArgumentException("ODS_IDENTITY_CONFIGURATION_INVALID");
            }
            result += " GENERATED BY DEFAULT AS IDENTITY";
        } else if (field.defaultValue() != null) {
            result +=
                    " DEFAULT "
                            + switch (field.defaultValue()) {
                                case "CURRENT_TIMESTAMP" -> "CURRENT_TIMESTAMP";
                                case "EXCEL_SOURCE" -> "'excel'";
                                default ->
                                        throw new IllegalArgumentException(
                                                "ODS_COLUMN_DEFAULT_UNSUPPORTED");
                            };
        }
        return result + (field.nullable() ? "" : " NOT NULL");
    }

    private static String quote(String name) {
        if (name == null || !name.matches("[a-z_][a-z0-9_]{0,62}"))
            throw new IllegalArgumentException("ODS_TARGET_IDENTIFIER_INVALID");
        return "\"" + name + "\"";
    }
}
