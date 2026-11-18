package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory.RuntimeTarget;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;

/**
 * Bounded, transactional rename/create/copy. Never executes uploaded SQL, TRUNCATE, or DROP
 * CASCADE.
 */
@Service
public class OdsRebuildNativeExecutor {
    private final DbtTargetConnectionFactory targets;
    private final OdsTargetSchemaInspector schemas;

    public OdsRebuildNativeExecutor(
            DbtTargetConnectionFactory targets, OdsTargetSchemaInspector schemas) {
        this.targets = targets;
        this.schemas = schemas;
    }

    public record Snapshot(long rows, String checksum, List<String> fields) {}

    public record Plan(
            OdsPreparationService.Preparation preparation,
            Snapshot snapshot,
            String originalComment) {}

    public record Result(
            long originalObjectId,
            long newObjectId,
            String backup,
            String fingerprint,
            String ingestionFingerprint,
            Snapshot snapshot,
            Snapshot copied) {}

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection c, RuntimeTarget target) throws Exception;
    }

    public Plan inspect(OdsPreparationService.Preparation preparation) {
        return transaction(
                preparation,
                (c, target) -> {
                    lock(c, target, preparation.tableName());
                    var actual =
                            schemas.inspect(c, target, List.of(preparation.tableName()))
                                    .get(preparation.tableName());
                    if (!preparation.fingerprint().equals(actual.fingerprint())
                            || actual.structure().objectId() == null)
                        throw problem("ODS_REBUILD_PREVIEW_STALE");
                    validate(c, preparation, actual);
                    var snapshot =
                            digest(
                                    c,
                                    relation(preparation.schemaName(), preparation.tableName()),
                                    actual.structure().columns().stream()
                                            .map(OdsSchemaDiff.Column::name)
                                            .toList());
                    return new Plan(
                            preparation, snapshot, comment(c, actual.structure().objectId()));
                });
    }

    public Result rebuild(UUID operation, Plan plan) {
        var p = plan.preparation();
        return transaction(
                p,
                (c, target) -> {
                    lock(c, target, p.tableName());
                    String backup = backup(operation);
                    var current = schemas.inspect(c, target, List.of(p.tableName(), backup));
                    var before = current.get(p.tableName());
                    if (marker(operation).equals(comment(c, before.structure().objectId()))) {
                        verifyBackup(c, plan, current.get(backup));
                        return result(operation, plan, before, null);
                    }
                    if (!p.fingerprint().equals(before.fingerprint())
                            || current.get(backup).structure().exists())
                        throw problem("ODS_REBUILD_PREVIEW_STALE");
                    validate(c, p, before);
                    requireSnapshot(
                            plan.snapshot(),
                            digest(
                                    c,
                                    relation(p.schemaName(), p.tableName()),
                                    plan.snapshot().fields()));
                    String original = relation(p.schemaName(), p.tableName()),
                            recovery = relation(p.schemaName(), backup);
                    try (var s = c.createStatement()) {
                        s.execute("ALTER TABLE " + original + " RENAME TO " + quote(backup));
                        String columns =
                                p.declaredColumns().stream()
                                        .map(OdsNativeStructureCreator::column)
                                        .collect(java.util.stream.Collectors.joining(","));
                        String keys =
                                p.declaredColumns().stream()
                                        .filter(OdsSchemaDiff.Column::primaryKey)
                                        .map(f -> quote(f.name()))
                                        .collect(java.util.stream.Collectors.joining(","));
                        s.execute(
                                "CREATE TABLE "
                                        + original
                                        + " ("
                                        + columns
                                        + (keys.isEmpty() ? "" : ", PRIMARY KEY (" + keys + ")")
                                        + ")");
                    }
                    setComment(c, original, marker(operation));
                    setComment(c, recovery, marker(operation));
                    var after =
                            schemas.inspect(c, target, List.of(p.tableName())).get(p.tableName());
                    if (OdsSchemaDiff.plan(p.declaredColumns(), after.structure(), true).action()
                            != OdsSchemaDiff.Action.REUSE)
                        throw problem("ODS_REBUILD_STRUCTURE_VERIFICATION_FAILED");
                    return result(operation, plan, after, null);
                });
    }

    public Result refill(UUID operation, Plan plan, Result saved) {
        var p = plan.preparation();
        return transaction(
                p,
                (c, target) -> {
                    lock(c, target, p.tableName());
                    lockTable(c, p.schemaName(), backup(operation));
                    var observations =
                            schemas.inspect(c, target, List.of(p.tableName(), backup(operation)));
                    verifyBackup(c, plan, observations.get(backup(operation)));
                    var actual = observations.get(p.tableName());
                    requireCurrent(c, operation, p, actual, saved);
                    var fields = copyFields(p);
                    Snapshot expected =
                            digest(c, relation(p.schemaName(), backup(operation)), fields);
                    Snapshot current = digest(c, relation(p.schemaName(), p.tableName()), fields);
                    if (current.rows() != 0) {
                        // An exact copy is the only accepted reconciliation after a committed copy
                        // / metadata-write crash.
                        requireSnapshot(expected, current);
                        return result(operation, plan, actual, current);
                    }
                    if (expected.rows() > 0) {
                        String names =
                                fields.stream()
                                        .map(OdsRebuildNativeExecutor::quote)
                                        .collect(java.util.stream.Collectors.joining(","));
                        try (var s = c.createStatement()) {
                            s.executeUpdate(
                                    "INSERT INTO "
                                            + relation(p.schemaName(), p.tableName())
                                            + " ("
                                            + names
                                            + ") SELECT "
                                            + names
                                            + " FROM "
                                            + relation(p.schemaName(), backup(operation)));
                        }
                    }
                    advanceIdentities(c, p);
                    var copied = digest(c, relation(p.schemaName(), p.tableName()), fields);
                    requireSnapshot(expected, copied);
                    return result(operation, plan, actual, copied);
                });
    }

    public OdsTargetSchemaInspector.Observation verify(UUID operation, Plan plan, Result saved) {
        var p = plan.preparation();
        return transaction(
                p,
                (c, target) -> {
                    lock(c, target, p.tableName());
                    lockTable(c, p.schemaName(), backup(operation));
                    var current =
                            schemas.inspect(c, target, List.of(p.tableName(), backup(operation)));
                    verifyBackup(c, plan, current.get(backup(operation)));
                    requireCurrent(c, operation, p, current.get(p.tableName()), saved);
                    if (saved == null || saved.copied() == null)
                        throw problem("ODS_REBUILD_REFILL_REQUIRED");
                    requireSnapshot(
                            saved.copied(),
                            digest(c, relation(p.schemaName(), p.tableName()), copyFields(p)));
                    return current.get(p.tableName());
                });
    }

    public OdsTargetSchemaInspector.Observation restore(UUID operation, Plan plan, Result saved) {
        var p = plan.preparation();
        return transaction(
                p,
                (c, target) -> {
                    lock(c, target, p.tableName());
                    var current =
                            schemas.inspect(c, target, List.of(p.tableName(), backup(operation)));
                    var original = current.get(p.tableName());
                    if (!current.get(backup(operation)).structure().exists()
                            && Objects.equals(p.objectId(), original.structure().objectId())
                            && p.fingerprint().equals(original.fingerprint())) return original;
                    lockTable(c, p.schemaName(), backup(operation));
                    verifyBackup(c, plan, current.get(backup(operation)));
                    requireCurrent(c, operation, p, original, saved);
                    var rows = digest(c, relation(p.schemaName(), p.tableName()), copyFields(p));
                    var expected =
                            digest(c, relation(p.schemaName(), backup(operation)), copyFields(p));
                    if (rows.rows() != 0)
                        requireSnapshot(expected, rows); // Never discard fresh writes.
                    try (var s = c.createStatement()) {
                        s.execute("DROP TABLE " + relation(p.schemaName(), p.tableName()));
                        s.execute(
                                "ALTER TABLE "
                                        + relation(p.schemaName(), backup(operation))
                                        + " RENAME TO "
                                        + quote(p.tableName()));
                    }
                    setComment(c, relation(p.schemaName(), p.tableName()), plan.originalComment());
                    var after =
                            schemas.inspect(c, target, List.of(p.tableName())).get(p.tableName());
                    if (!p.fingerprint().equals(after.fingerprint()))
                        throw problem("ODS_REBUILD_RESTORE_VERIFICATION_FAILED");
                    return after;
                });
    }

    public void requireOriginal(Plan plan) {
        var p = plan.preparation();
        transaction(
                p,
                (c, target) -> {
                    lock(c, target, p.tableName());
                    var actual =
                            schemas.inspect(c, target, List.of(p.tableName())).get(p.tableName());
                    if (!p.fingerprint().equals(actual.fingerprint()))
                        throw problem("ODS_REBUILD_ORIGINAL_CHANGED");
                    return true;
                });
    }

    private void validate(
            Connection c,
            OdsPreparationService.Preparation p,
            OdsTargetSchemaInspector.Observation actual)
            throws SQLException {
        if (!"TABLE".equals(actual.structure().kind())
                || !actual.structure().dependencies().isEmpty())
            throw problem("ODS_REBUILD_DEPENDENCIES_REQUIRE_REVIEW");
        try (var q =
                c.prepareStatement(
                        """
select c.relrowsecurity or c.relforcerowsecurity or c.relispartition or c.relacl is not null
 or c.relowner<>(select oid from pg_roles where rolname=current_user)
 or pg_total_relation_size(c.oid)>268435456
 or exists(select 1 from pg_trigger t where t.tgrelid=c.oid and not t.tgisinternal)
 or exists(select 1 from pg_index i where i.indrelid=c.oid and not i.indisprimary)
 or exists(select 1 from pg_inherits i where i.inhrelid=c.oid or i.inhparent=c.oid)
 or exists(select 1 from pg_publication_rel r where r.prrelid=c.oid)
 or exists(select 1 from pg_attribute a where a.attrelid=c.oid and a.attgenerated<>'')
from pg_class c where c.oid=?::oid
""")) {
            q.setLong(1, p.objectId());
            try (var r = q.executeQuery()) {
                if (!r.next() || r.getBoolean(1))
                    throw problem("ODS_REBUILD_EXTERNAL_DEPENDENCIES_OR_SIZE");
            }
        }
        var previous = new LinkedHashMap<String, OdsSchemaDiff.Column>();
        actual.structure().columns().forEach(f -> previous.put(f.name(), f));
        var desired = p.declaredColumns();
        var oldKeys =
                actual.structure().columns().stream()
                        .filter(OdsSchemaDiff.Column::primaryKey)
                        .map(OdsSchemaDiff.Column::name)
                        .toList();
        var newKeys =
                desired.stream()
                        .filter(OdsSchemaDiff.Column::primaryKey)
                        .map(OdsSchemaDiff.Column::name)
                        .toList();
        if (oldKeys.isEmpty() || !oldKeys.equals(newKeys))
            throw problem("ODS_REBUILD_STABLE_KEY_REQUIRED");
        for (var field : desired) {
            OdsNativeStructureCreator.column(field); // Reuse the trusted, closed DDL grammar.
            var old = previous.get(field.name());
            if (old == null) {
                if (!field.nullable() && field.defaultValue() == null)
                    throw problem("ODS_REBUILD_NEW_FIELD_REQUIRES_MAPPING");
            } else if (!old.dataType().equals(field.dataType())) {
                var allowed =
                        OdsSchemaDiff.plan(
                                List.of(
                                        new OdsSchemaDiff.Column(
                                                field.name(),
                                                field.dataType(),
                                                old.nullable(),
                                                old.primaryKey(),
                                                old.generation(),
                                                old.defaultValue())),
                                new OdsSchemaDiff.Table(
                                        true, "TABLE", p.objectId(), List.of(old), List.of()),
                                true);
                if (allowed.action() != OdsSchemaDiff.Action.MIGRATE)
                    throw problem("ODS_REBUILD_LOSSLESS_CONVERSION_REQUIRED");
            }
        }
        if (copyFields(p).isEmpty()) throw problem("ODS_REBUILD_COPY_MAPPING_REQUIRED");
    }

    private void verifyBackup(Connection c, Plan plan, OdsTargetSchemaInspector.Observation backup)
            throws SQLException {
        if (!backup.structure().exists()
                || !Objects.equals(plan.preparation().objectId(), backup.structure().objectId())
                || !backup.structure().columns().equals(plan.preparation().actualColumns()))
            throw problem("ODS_REBUILD_RECOVERY_POINT_CHANGED");
        requireSnapshot(
                plan.snapshot(),
                digest(
                        c,
                        relation(plan.preparation().schemaName(), backup.table()),
                        plan.snapshot().fields()));
    }

    private static void requireCurrent(
            Connection c,
            UUID operation,
            OdsPreparationService.Preparation p,
            OdsTargetSchemaInspector.Observation actual,
            Result saved)
            throws SQLException {
        if (actual.structure().objectId() == null
                || !marker(operation).equals(comment(c, actual.structure().objectId()))
                || (saved != null
                        && (!Objects.equals(actual.structure().objectId(), saved.newObjectId())
                                || !actual.fingerprint().equals(saved.fingerprint())))
                || OdsSchemaDiff.plan(p.declaredColumns(), actual.structure(), true).action()
                        != OdsSchemaDiff.Action.REUSE)
            throw problem("ODS_REBUILD_NEW_TARGET_CHANGED");
    }

    private static Result result(
            UUID op, Plan plan, OdsTargetSchemaInspector.Observation actual, Snapshot copied) {
        return new Result(
                plan.preparation().objectId(),
                actual.structure().objectId(),
                backup(op),
                actual.fingerprint(),
                actual.ingestionFingerprint(),
                plan.snapshot(),
                copied);
    }

    private static List<String> copyFields(OdsPreparationService.Preparation p) {
        var old =
                p.actualColumns().stream()
                        .map(OdsSchemaDiff.Column::name)
                        .collect(java.util.stream.Collectors.toSet());
        return p.declaredColumns().stream()
                .map(OdsSchemaDiff.Column::name)
                .filter(old::contains)
                .toList();
    }

    private static Snapshot digest(Connection c, String table, List<String> fields)
            throws SQLException {
        String projection =
                fields.stream()
                        .map(f -> "t." + quote(f))
                        .collect(java.util.stream.Collectors.joining(","));
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        long count = 0, bytes = 0;
        try (var q =
                c.prepareStatement(
                        "SELECT CASE WHEN octet_length(payload)<=1048576 THEN payload ELSE NULL END"
                            + " FROM (SELECT row_to_json(v)::text AS payload FROM (SELECT "
                                + projection
                                + " FROM "
                                + table
                                + " t) v) rows ORDER BY md5(payload),payload LIMIT 50001")) {
            q.setFetchSize(100);
            q.setQueryTimeout(30);
            try (var r = q.executeQuery()) {
                while (r.next()) {
                    if (++count > 50000) throw problem("ODS_REBUILD_ROW_LIMIT");
                    String text = r.getString(1);
                    if (text == null) throw problem("ODS_REBUILD_ROW_SIZE_LIMIT");
                    byte[] row = text.getBytes(StandardCharsets.UTF_8);
                    bytes += row.length;
                    if (bytes > 67108864) throw problem("ODS_REBUILD_DATA_SIZE_LIMIT");
                    sha.update(java.nio.ByteBuffer.allocate(4).putInt(row.length).array());
                    sha.update(row);
                }
            }
        }
        return new Snapshot(count, HexFormat.of().formatHex(sha.digest()), List.copyOf(fields));
    }

    private static void requireSnapshot(Snapshot expected, Snapshot actual) {
        if (!expected.equals(actual)) throw problem("ODS_REBUILD_DATA_VERIFICATION_FAILED");
    }

    private static void advanceIdentities(Connection c, OdsPreparationService.Preparation p)
            throws SQLException {
        for (var f : p.declaredColumns())
            if (!"NONE".equals(f.generation())) {
                Long high = null;
                try (var q =
                        c.prepareStatement(
                                "select"
                                    + " pg_sequence_last_value(pg_get_serial_sequence(?,?)::regclass)")) {
                    // Find the renamed original by its retained OID, never guess an old sequence
                    // name.
                    try (var original =
                            c.prepareStatement(
                                    "select n.nspname,c.relname from pg_class c join pg_namespace n"
                                        + " on n.oid=c.relnamespace where c.oid=?::oid")) {
                        original.setLong(1, p.objectId());
                        try (var r = original.executeQuery()) {
                            if (!r.next()) throw problem("ODS_REBUILD_RECOVERY_POINT_CHANGED");
                            q.setString(1, relation(r.getString(1), r.getString(2)));
                            q.setString(2, f.name());
                        }
                    }
                    try (var r = q.executeQuery()) {
                        if (r.next()) high = r.getObject(1, Long.class);
                    }
                }
                try (var q = c.prepareStatement("select pg_get_serial_sequence(?,?)")) {
                    q.setString(1, relation(p.schemaName(), p.tableName()));
                    q.setString(2, f.name());
                    try (var r = q.executeQuery()) {
                        if (!r.next() || r.getString(1) == null)
                            throw problem("ODS_REBUILD_IDENTITY_SEQUENCE_MISSING");
                        try (var v =
                                c.prepareStatement(
                                        "select setval(?::regclass,greatest(coalesce(max("
                                                + quote(f.name())
                                                + "),1),?),max("
                                                + quote(f.name())
                                                + ") is not null or ?) from "
                                                + relation(p.schemaName(), p.tableName()))) {
                            v.setString(1, r.getString(1));
                            v.setLong(2, high == null ? 1 : high);
                            v.setBoolean(3, high != null);
                            v.execute();
                        }
                    }
                }
            }
    }

    private <T> T transaction(OdsPreparationService.Preparation p, Work<T> work) {
        var target = targets.resolveRuntimeTarget();
        if (!Objects.equals(target.dataSourceId(), p.dataSourceId())
                || !Objects.equals(target.database(), p.databaseName())
                || !Objects.equals(target.schema(), p.schemaName())
                || !Set.of("postgres", "postgresql").contains(target.type().toLowerCase()))
            throw problem("ODS_EXECUTION_TARGET_CHANGED");
        try (var c = targets.open(target)) {
            c.setAutoCommit(false);
            try {
                if (!Objects.equals(c.getCatalog(), p.databaseName()))
                    throw problem("ODS_EXECUTION_TARGET_CHANGED");
                try (var s = c.createStatement()) {
                    s.execute("SET LOCAL lock_timeout='2s'");
                    s.execute("SET LOCAL statement_timeout='30s'");
                    s.execute("SET LOCAL standard_conforming_strings=on");
                    s.execute("SET LOCAL TIME ZONE 'UTC'");
                    s.execute("SET LOCAL DateStyle='ISO, YMD'");
                }
                T result = work.run(c, target);
                c.commit();
                return result;
            } catch (Exception failure) {
                c.rollback();
                throw failure;
            }
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("ODS_REBUILD_DATABASE_OPERATION_FAILED", failure);
        }
    }

    private static void lock(Connection c, RuntimeTarget target, String name) throws SQLException {
        try (var q =
                c.prepareStatement("select pg_try_advisory_xact_lock(hashtextextended(?,0))")) {
            q.setString(1, target.database() + "." + target.schema() + "." + name);
            try (var r = q.executeQuery()) {
                if (!r.next() || !r.getBoolean(1)) throw problem("ODS_TARGET_BUSY");
            }
        }
        lockTable(c, target.schema(), name);
    }

    private static void lockTable(Connection c, String schema, String table) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("LOCK TABLE " + relation(schema, table) + " IN ACCESS EXCLUSIVE MODE");
        }
    }

    private static String comment(Connection c, Long oid) throws SQLException {
        if (oid == null) return null;
        try (var q = c.prepareStatement("select obj_description(?::oid,'pg_class')")) {
            q.setLong(1, oid);
            try (var r = q.executeQuery()) {
                return r.next() ? r.getString(1) : null;
            }
        }
    }

    private static void setComment(Connection c, String table, String value) throws SQLException {
        // JDBC cannot parameterize COMMENT. Only the original server-read comment is escaped here.
        try (var s = c.createStatement()) {
            s.execute(
                    "COMMENT ON TABLE "
                            + table
                            + " IS "
                            + (value == null ? "NULL" : "'" + value.replace("'", "''") + "'"));
        }
    }

    private static String backup(UUID operation) {
        return "dts_ods_recovery_" + operation.toString().replace("-", "");
    }

    private static String marker(UUID operation) {
        return "dts:ods-rebuild:" + operation;
    }

    private static String relation(String schema, String table) {
        return quote(schema) + "." + quote(table);
    }

    private static String quote(String value) {
        if (value == null || !value.matches("[a-z_][a-z0-9_]{0,62}"))
            throw problem("ODS_TARGET_IDENTIFIER_INVALID");
        return "\"" + value + "\"";
    }

    private static IllegalStateException problem(String code) {
        return new IllegalStateException(code);
    }
}
