package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SemanticMetadata;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit, source-free ODS structures use the existing schema-only build and ingestion target. */
public final class ModelOdsStructureSupport {
    public static final String MATERIALIZATION = "dts_schema_only";
    public static final String MARKER = "dts_ods_landing";
    private static final java.util.regex.Pattern SQL_SCHEMA_ONLY = java.util.regex.Pattern.compile(
        "\\bmaterialized\\s*=\\s*['\"]dts_schema_only['\"]",
        java.util.regex.Pattern.CASE_INSENSITIVE
    );
    private static final java.util.regex.Pattern SQL_ODS_LANDING = java.util.regex.Pattern.compile(
        "\\bdts_ods_landing\\s*=\\s*true\\b",
        java.util.regex.Pattern.CASE_INSENSITIVE
    );

    private ModelOdsStructureSupport() {}

    /**
     * Identifies an ODS landing definition in a dbt model package (F3/S16/T01):
     * {@code materialized='dts_schema_only'} AND {@code dts_ods_landing=True}, whether parsed
     * from compiled manifest config or raw dbt source-project SQL.
     */
    public static boolean isOdsLandingTemplate(PackageModel model) {
        if (model == null) return false;
        Map<String, Object> cfg = model.config();
        boolean configMarker = cfg != null && isTrueFlag(cfg.get(MARKER));
        boolean configSchemaOnly = MATERIALIZATION.equalsIgnoreCase(model.materialization())
            || (cfg != null && MATERIALIZATION.equalsIgnoreCase(String.valueOf(cfg.get("materialized"))));
        if (configMarker && configSchemaOnly) {
            return true;
        }
        String sql = model.sql() == null ? null : model.sql().effectiveSql();
        if (sql == null || sql.isBlank()) {
            return false;
        }
        return isOdsLandingSql(sql);
    }

    public static boolean isOdsLandingSql(String sql) {
        if (sql == null || sql.isBlank()) return false;
        return SQL_SCHEMA_ONLY.matcher(sql).find() && SQL_ODS_LANDING.matcher(sql).find();
    }

    private static boolean isTrueFlag(Object value) {
        if (value instanceof Boolean b) return b;
        return value != null && "true".equalsIgnoreCase(String.valueOf(value).trim());
    }

    public static String materialization(String raw, SemanticMetadata semantics, Map<String, Object> config) {
        if (!Boolean.TRUE.equals(config.get(MARKER))) return raw;
        if (semantics == null || !"SOURCE".equals(semantics.modelType()) || !"ODS".equals(semantics.layer()) ||
            !MATERIALIZATION.equals(raw)) throw invalid("Only SOURCE/ODS can declare the structure marker");
        return "table";
    }

    public static boolean isStructure(PackageModel model) {
        if (model.config() == null || !Boolean.TRUE.equals(model.config().get(MARKER))) return false;
        materialization(String.valueOf(model.config().get("materialized")), model.semantics(), model.config());
        if ((model.dependencies() != null && model.dependencies().stream().anyMatch(d -> !d.startsWith("macro."))) ||
            (model.semantics().sourceRefs() != null && !model.semantics().sourceRefs().isEmpty())) {
            throw invalid("ODS structure creation must not depend on another model or physical source");
        }
        Object configured = model.config().get("dts_columns");
        if (!(configured instanceof List<?> columns) || columns.isEmpty() || model.columns() == null || columns.size() != model.columns().size()) {
            throw invalid("Creation columns must match declared model columns");
        }
        Map<String, Map<?, ?>> byName = new HashMap<>();
        for (Object column : columns) {
            if (!(column instanceof Map<?, ?> values) || !(values.get("name") instanceof String name) ||
                !name.matches("[a-z_][a-z0-9_]{0,62}") || byName.put(name, values) != null ||
                !(values.get("data_type") instanceof String) || !(values.get("nullable") instanceof Boolean)) {
                throw invalid("Creation columns require unique safe names, types and nullability");
            }
        }
        Set<String> keys = new HashSet<>();
        for (var column : model.columns()) {
            Map<?, ?> values = byName.get(column.name());
            if (values == null) throw invalid("Missing creation column " + column.name());
            try {
                if (!OdsSchemaDiff.physicalType(column.dataType()).equals(OdsSchemaDiff.physicalType((String)values.get("data_type")))) {
                    throw invalid("Creation type differs for " + column.name());
                }
            } catch (IllegalArgumentException exception) {
                throw invalid("Unsupported or mismatched creation type for " + column.name());
            }
            boolean notNull = column.tests() != null && column.tests().stream().anyMatch(t -> t.equals("not_null") || t.startsWith("not_null_"));
            if (Boolean.TRUE.equals(values.get("nullable")) == notNull) throw invalid("Creation nullability differs for " + column.name());
            String role = column.role() == null && model.semantics().fieldRoles() != null
                ? model.semantics().fieldRoles().get(column.name()) : column.role();
            if ("KEY".equals(role)) keys.add(column.name());
            if (values.containsKey("identity") && (!Boolean.TRUE.equals(values.get("identity")) || !"KEY".equals(role) || !notNull ||
                !Set.of("bigint", "integer", "smallint").contains(values.get("data_type")))) {
                throw invalid("Identity requires a non-null integer key");
            }
            if (values.containsKey("default")) {
                Object defaultValue = values.get("default");
                if (!(defaultValue instanceof String defaultName) ||
                    !Set.of("CURRENT_TIMESTAMP", "EXCEL_SOURCE").contains(defaultName) ||
                    Boolean.TRUE.equals(values.get("identity"))) {
                    throw invalid("Unsupported column default");
                }
                String physicalType = ModelFieldPhysicalTypeContract.canonicalPostgresType((String) values.get("data_type"));
                if (("CURRENT_TIMESTAMP".equals(defaultName) && !physicalType.startsWith("timestamp ")) ||
                    ("EXCEL_SOURCE".equals(defaultName) && !"text".equals(physicalType))) {
                    throw invalid("Default type differs for " + column.name());
                }
            }
        }
        if (!(model.config().get("dts_primary_keys") instanceof List<?> primaryKeys) ||
            primaryKeys.size() != keys.size() || !new HashSet<>(primaryKeys).equals(keys)) {
            throw invalid("Creation primary key differs from model keys");
        }
        return true;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException("MODEL_ODS_STRUCTURE_PACKAGE_INVALID: " + message);
    }
}
