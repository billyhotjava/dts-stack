package com.yuzhi.dts.platform.service.modeling;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * F2's bounded, side-effect-free ODS comparison. No SQL from an uploaded package is executed here.
 */
public final class OdsSchemaDiff {
    private static final int MAX_COLUMNS = 2000;
    private static final Pattern NAME = Pattern.compile("[a-z_][a-z0-9_]{0,62}");
    // Same reviewed technical fields as dts_schema_existing_type_matches; never infer this from a
    // prefix.
    private static final Set<String> TECHNICAL_STRINGS =
            Set.of(
                    "_dts_source_system",
                    "_dts_source_table",
                    "_dts_batch_id",
                    "_dts_execution_id",
                    "_dts_task_id",
                    "_dts_source_file",
                    "_dts_source_sheet",
                    "_dts_file_hash");

    /**
     * Dependency entries are {@code KIND:schema.name}. Only {@code VIEW:} (a plain view nothing else uses) can be rebuilt
     * automatically; every other kind still needs a person.
     */
    public static final String REBUILDABLE_VIEW = "VIEW:";
    public static final String REBUILD_VIEW = "REBUILD_VIEW";
    private static final int MAX_NAMED_DEPENDENCIES = 5;

    private OdsSchemaDiff() {}

    public enum Action {
        CREATE,
        REUSE,
        MIGRATE,
        BLOCKED
    }

    public record Column(
            String name,
            String dataType,
            boolean nullable,
            boolean primaryKey,
            String generation,
            String defaultValue,
            boolean observedUnsupported) {
        public Column(
                String name,
                String dataType,
                boolean nullable,
                boolean primaryKey,
                String generation,
                String defaultValue) {
            this(name, dataType, nullable, primaryKey, generation, defaultValue, false);
        }

        public static Column observed(
                String name,
                String dataType,
                boolean nullable,
                boolean primaryKey,
                String generation,
                String defaultValue) {
            try {
                return new Column(name, dataType, nullable, primaryKey, generation, defaultValue);
            } catch (IllegalArgumentException unsupported) {
                return new Column(
                        name, dataType, nullable, primaryKey, generation, defaultValue, true);
            }
        }

        public Column {
            if (name == null || name.isEmpty() || name.length()>63 || (!observedUnsupported && !NAME.matcher(name).matches()))
                throw new IllegalArgumentException("Invalid ODS field name");
            if (observedUnsupported) {
                if (dataType == null || dataType.length() > 512)
                    throw new IllegalArgumentException("Invalid observed ODS field type");
            } else dataType = physicalType(dataType);
            generation = generation == null ? "NONE" : generation;
            if (!Set.of("NONE", "GENERATED", "IDENTITY", "SEQUENCE").contains(generation)) {
                throw new IllegalArgumentException("Invalid ODS generation kind");
            }
        }
    }

    public record Table(
            boolean exists,
            String kind,
            Long objectId,
            List<Column> columns,
            List<String> dependencies) {
        public Table {
            columns = List.copyOf(columns == null ? List.of() : columns);
            dependencies = List.copyOf(dependencies == null ? List.of() : dependencies);
            if (columns.size() > MAX_COLUMNS)
                throw new IllegalArgumentException("Too many ODS fields");
        }
    }

    public record Change(String kind, String field, String beforeType, String afterType) {}

    public record Plan(
            Action action, List<Change> changes, List<String> blockers, String dataState) {
        public Plan {
            changes = List.copyOf(changes);
            blockers = List.copyOf(blockers);
        }
    }

    public static Plan plan(List<Column> expected, Table actual, boolean managed) {
        return plan(expected, actual, managed, false);
    }

    static Plan plan(List<Column> expected, Table actual, boolean managed, boolean replace) {
        Objects.requireNonNull(actual, "actual table is required");
        if (expected == null || expected.isEmpty() || expected.size() > MAX_COLUMNS) {
            throw new IllegalArgumentException("ODS requires between 1 and 2000 fields");
        }
        expected.forEach(field -> physicalType(field.dataType()));
        var desired = index(expected);
        var current = index(actual.columns());
        if (!actual.exists())
            return new Plan(Action.CREATE, List.of(), List.of(), "WAITING_INGESTION");
        Set<String> blockers = new LinkedHashSet<>();
        List<Change> changes = new ArrayList<>();
        current.values().stream()
                .filter(Column::observedUnsupported)
                .forEach(field -> blockers.add((NAME.matcher(field.name()).matches()?"ODS_COLUMN_TYPE_UNSUPPORTED:":"ODS_COLUMN_IDENTIFIER_UNSUPPORTED:") + field.name()));
        if (!managed) blockers.add("ODS_TARGET_OWNERSHIP_REQUIRED");
        if (!"TABLE".equals(actual.kind())) blockers.add("ODS_TARGET_REQUIRES_ORDINARY_TABLE");
        for (Column field : desired.values()) {
            Column before = current.get(field.name());
            if (before == null) {
                if (field.nullable()
                        && !field.primaryKey()
                        && "NONE".equals(field.generation())
                        && field.defaultValue() == null) {
                    changes.add(new Change("ADD_NULLABLE", field.name(), null, field.dataType()));
                } else blockers.add("ODS_NEW_COLUMN_REQUIRES_DATA_PLAN:" + field.name());
                continue;
            }
            if (before.nullable() != field.nullable())
                blockers.add("ODS_COLUMN_NULLABILITY_DIFFERENCE:" + field.name());
            if (before.primaryKey() != field.primaryKey())
                blockers.add("ODS_COLUMN_KEY_DIFFERENCE:" + field.name());
            if (!sameGeneration(field, before))
                blockers.add("ODS_COLUMN_GENERATION_DIFFERENCE:" + field.name());
            if (!sameDefault(field, before))
                blockers.add("ODS_COLUMN_DEFAULT_DIFFERENCE:" + field.name());
            if (!field.dataType().equals(before.dataType())) {
                long required = stringCapacity(field.dataType()),
                        available = stringCapacity(before.dataType());
                if (required > 0 && available > 0 && required > available) {
                    changes.add(
                            new Change("WIDEN", field.name(), before.dataType(), field.dataType()));
                } else if (!(required > 0
                        && available >= required
                        && TECHNICAL_STRINGS.contains(field.name()))) {
                    if (replace && !before.primaryKey() && "NONE".equals(before.generation()))
                        changes.add(new Change("ALTER_TYPE", field.name(), before.dataType(), field.dataType()));
                    else blockers.add("ODS_COLUMN_TYPE_DIFFERENCE:" + field.name());
                }
            }
        }
        for (var extra : current.values()) {
            if (desired.containsKey(extra.name())) continue;
            if (replace && !extra.primaryKey() && !extra.observedUnsupported())
                changes.add(new Change("DROP_COLUMN", extra.name(), extra.dataType(), null));
            else if (extra.primaryKey() || (!extra.nullable() && extra.defaultValue() == null && "NONE".equals(extra.generation())))
                blockers.add("ODS_EXTRA_COLUMN:" + extra.name());
        }
        if (!changes.isEmpty() && !actual.dependencies().isEmpty()) {
            var blocking = actual.dependencies().stream().filter(d -> !d.startsWith(REBUILDABLE_VIEW)).toList();
            if (!blocking.isEmpty()) blockers.add("ODS_TARGET_DEPENDENCIES_REQUIRE_REVIEW:" + dependencyDetail(blocking));
            else if (changes.stream().anyMatch(change -> Set.of("WIDEN", "ALTER_TYPE", "DROP_COLUMN").contains(change.kind())))
                // PostgreSQL refuses ALTER TYPE under a view; plain views are dropped and recreated in the same transaction.
                actual.dependencies().forEach(view ->
                        changes.add(new Change(REBUILD_VIEW, view.substring(REBUILDABLE_VIEW.length()), null, null)));
        }
        if (!blockers.isEmpty())
            return new Plan(
                    Action.BLOCKED, List.of(), List.copyOf(blockers), "EXISTING_UNVERIFIED");
        return new Plan(
                changes.isEmpty() ? Action.REUSE : Action.MIGRATE,
                changes,
                List.of(),
                "EXISTING_UNVERIFIED");
    }

    private static String dependencyDetail(List<String> blocking) {
        var named = new ArrayList<>(blocking.subList(0, Math.min(blocking.size(), MAX_NAMED_DEPENDENCIES)));
        if (blocking.size() > MAX_NAMED_DEPENDENCIES) named.add("+" + (blocking.size() - MAX_NAMED_DEPENDENCIES));
        return String.join(";", named);
    }

    public static String physicalType(String value) {
        var type = ModelFieldPhysicalTypeContract.requireSupported(value);
        // Preserve an explicitly declared bound; STRING still means text.
        return type.logicalType().startsWith("varchar(") ? type.logicalType() : type.postgresType();
    }

    private static LinkedHashMap<String, Column> index(List<Column> fields) {
        var result = new LinkedHashMap<String, Column>();
        for (Column field : fields) {
            if (result.putIfAbsent(field.name(), field) != null)
                throw new IllegalArgumentException("Duplicate ODS field");
        }
        return result;
    }

    private static long stringCapacity(String type) {
        if (type.equals("text")) return Long.MAX_VALUE;
        if (!type.startsWith("varchar(")) return -1;
        return Long.parseLong(type.substring(8, type.length() - 1));
    }

    /** Legacy ingestion stores run context as defaults; reuse it without changing the table or its data. */
    private static boolean sameDefault(Column expected, Column actual) {
        if (Objects.equals(expected.defaultValue(), actual.defaultValue())) return true;
        String observed = actual.defaultValue();
        if (expected.defaultValue() == null && TECHNICAL_STRINGS.contains(expected.name())
                && stringCapacity(expected.dataType()) > 0 && stringCapacity(actual.dataType()) > 0
                && observed != null && (observed.startsWith("INGESTION_TEXT_LITERAL:") || observed.equals("EXCEL_SOURCE"))) {
            return true;
        }
        return expected.name().equals("_dts_import_time")
                && expected.dataType().equals("timestamp without time zone")
                && actual.dataType().equals(expected.dataType())
                && "CURRENT_TIMESTAMP".equals(expected.defaultValue())
                && "SHANGHAI_CURRENT_TIMESTAMP".equals(observed);
    }

    private static boolean sameGeneration(Column expected, Column actual) {
        if (Objects.equals(expected.generation(), actual.generation())) return true;
        return Set.of("GENERATED", "IDENTITY", "SEQUENCE").contains(expected.generation())
                && Set.of("GENERATED", "IDENTITY", "SEQUENCE").contains(actual.generation())
                && expected.primaryKey()
                && actual.primaryKey()
                && !expected.nullable()
                && !actual.nullable()
                && Set.of("integer", "bigint").contains(expected.dataType())
                && expected.dataType().equals(actual.dataType());
    }
}
