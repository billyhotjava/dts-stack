package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Only runs against an explicitly supplied disposable database; never uses a Spring/production datasource. */
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class OdsTargetSchemaInspectorPostgresIT {
    private String url, user, password, schema;
    private OdsTargetSchemaInspector inspector;
    private Connection open() throws Exception { return DriverManager.getConnection(url, user, password); }
    private void sql(String sql) throws Exception {
        try (var c = open(); var s = c.createStatement()) { s.execute(sql); }
    }
    @BeforeEach void prepare() throws Exception {
        url = System.getenv("DTS_F2_PG_URL");
        user = System.getenv("DTS_F2_PG_USER");
        password = System.getenv("DTS_F2_PG_PASSWORD");
        try (var c = open(); var s = c.createStatement(); var r = s.executeQuery("select current_database()")) {
            r.next(); assertThat(r.getString(1)).startsWith("f2_");
        }
        schema = "qa_f2_" + UUID.randomUUID().toString().replace("-", "");
        sql("create schema " + schema);
        sql("create table " + schema + ".ods_probe (id bigserial primary key, name varchar(10))");
        sql("insert into " + schema + ".ods_probe(id,name) values (10,'old-row')");
        var factory = mock(DbtTargetConnectionFactory.class);
        var target = new DbtTargetConnectionFactory.RuntimeTarget(UUID.randomUUID(), "f2_ods_probe", schema, "postgres",
            url, user, password, "test-credential-version");
        when(factory.resolveRuntimeTarget()).thenReturn(target);
        when(factory.open(target)).thenAnswer(ignored -> open());
        inspector = new OdsTargetSchemaInspector(factory);
    }
    @AfterEach void cleanup() throws Exception {
        if (schema != null) {
            sql("drop schema if exists " + schema + "_v cascade");
            sql("drop schema " + schema + " cascade");
        }
    }
    private List<OdsSchemaDiff.Column> expected() {
        return List.of(new OdsSchemaDiff.Column("id","bigint",false,true,"GENERATED",null),
            new OdsSchemaDiff.Column("name","varchar(50)",true,false,"NONE",null),
            new OdsSchemaDiff.Column("remark","text",true,false,"NONE",null));
    }
    @Test void batchedPreviewReadsRealLengthKeySequenceAndMissingTableWithoutWriting() throws Exception {
        var observations = inspector.inspect(List.of("ods_probe", "ods_missing"));
        var actual = observations.get("ods_probe");
        assertThat(actual.structure().columns()).extracting(OdsSchemaDiff.Column::dataType).containsExactly("bigint","varchar(10)");
        assertThat(actual.structure().columns().getFirst().generation()).isEqualTo("SEQUENCE");
        assertThat(actual.structure().columns().getFirst().primaryKey()).isTrue();
        assertThat(observations.get("ods_missing").structure().exists()).isFalse();
        assertThat(inspector.inspect(List.of("ods_probe")).get("ods_probe").fingerprint()).isEqualTo(actual.fingerprint());
        try (var c = open(); var s = c.createStatement(); var r = s.executeQuery("select id,name from "+schema+".ods_probe")) {
            assertThat(r.next()).isTrue();assertThat(r.getLong(1)).isEqualTo(10);assertThat(r.getString(2)).isEqualTo("old-row");
            assertThat(r.next()).isFalse();
        }
    }
    @Test void downstreamViewsDoNotInvalidateAnIngestionBindingButChangesToTheTableDo() throws Exception {
        var before = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        var f = new ModelIngestionTargetDeploymentTest.Fixture();
        when(f.registration.objectId()).thenReturn(before.structure().objectId());
        // Existing pre-dbt registration used the full fingerprint.
        when(f.registration.fingerprint()).thenReturn(before.fingerprint());
        when(f.schemas.inspect(List.of("orders"))).thenReturn(Map.of("orders", before));
        var binding = f.service.resolveForUser("tenant", "writer", f.id, "dev");

        sql("create view " + schema + ".stg_probe as select name from " + schema + ".ods_probe");
        var withView = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        assertThat(withView.fingerprint()).isNotEqualTo(before.fingerprint());
        assertThat(withView.ingestionFingerprint()).isEqualTo(before.fingerprint());
        when(f.schemas.inspect(List.of("orders"))).thenReturn(Map.of("orders", withView));
        assertThat(f.service.resolveForUser("tenant", "writer", f.id, "dev")).isEqualTo(binding);
        assertThat(f.service.validateForExecution("tenant", binding)).isEqualTo(binding);
        assertThatThrownBy(() -> inspector.migrate("ods_probe", expected(), before.fingerprint()))
            .hasMessageContaining("ODS_SCHEMA_PREVIEW_STALE");

        // Both a legacy registration with the view and a new write baseline work.
        when(f.registration.fingerprint()).thenReturn(withView.fingerprint());
        assertThat(f.service.validateForExecution("tenant", binding)).isEqualTo(binding);
        when(f.registration.fingerprint()).thenReturn(withView.ingestionFingerprint());
        sql("drop view " + schema + ".stg_probe");
        var withoutView = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        when(f.schemas.inspect(List.of("orders"))).thenReturn(Map.of("orders", withoutView));
        assertThat(f.service.validateForExecution("tenant", binding)).isEqualTo(binding);

        sql("alter table " + schema + ".ods_probe alter column name set default 'external'");
        var changed = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        when(f.schemas.inspect(List.of("orders"))).thenReturn(Map.of("orders", changed));
        assertThatThrownBy(() -> f.service.validateForExecution("tenant", binding))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                error -> assertThat(error.code()).isEqualTo("MODEL_INGESTION_TARGET_STALE"));
    }

    @Test void newCheckConstraintChangesFingerprintEvenWithAnExistingView() throws Exception {
        sql("create view " + schema + ".consumer as select id from " + schema + ".ods_probe");
        var before = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        sql("alter table " + schema + ".ods_probe add constraint name_required check (name is not null)");
        var after = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        assertThat(after.structure().objectId()).isEqualTo(before.structure().objectId());
        assertThat(after.structure().columns()).isEqualTo(before.structure().columns());
        assertThat(after.fingerprint()).isNotEqualTo(before.fingerprint());
        assertThat(after.ingestionFingerprint()).isNotEqualTo(before.ingestionFingerprint());
    }
    @Test void approvedMigrationPreservesObjectIdRowsKeysAndNullHistoricalValues() throws Exception {
        var before = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        var after = inspector.migrate("ods_probe", expected(), before.fingerprint());
        assertThat(after.structure().objectId()).isEqualTo(before.structure().objectId());
        assertThat(OdsSchemaDiff.plan(expected(),after.structure(),true).action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
        try (var c = open();var s = c.createStatement();var r = s.executeQuery("select id,name,remark from "+schema+".ods_probe")) {
            assertThat(r.next()).isTrue();assertThat(r.getLong(1)).isEqualTo(10);assertThat(r.getString(2)).isEqualTo("old-row");
            assertThat(r.getString(3)).isNull();assertThat(r.next()).isFalse();
        }
        assertThatThrownBy(() -> inspector.migrate("ods_probe", expected(), before.fingerprint())).hasMessageContaining("ODS_SCHEMA_PREVIEW_STALE");
    }
    @Test void structuralDriftAfterPreviewIsRejectedBeforeAnyPlannedAlter() throws Exception {
        var before = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        sql("alter table "+schema+".ods_probe add column external text");
        assertThatThrownBy(() -> inspector.migrate("ods_probe",expected(),before.fingerprint())).hasMessageContaining("ODS_SCHEMA_PREVIEW_STALE");
        assertThat(inspector.inspect(List.of("ods_probe")).get("ods_probe").structure().columns())
            .extracting(OdsSchemaDiff.Column::name).containsExactly("id","name","external");
    }
    @Test void addingACascadingForeignKeyBlocksSelectionAndExecutionWithALegacyRegistration() throws Exception {
        sql("create view " + schema + ".consumer as select id, name from " + schema + ".ods_probe");
        var observed = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        var legacyTable = new OdsSchemaDiff.Table(true, "TABLE", observed.structure().objectId(),
            observed.structure().columns(), List.of("存在视图、外键或其他约束，需人工核对"));
        String oldInput = observed.dataSourceId() + "|test-credential-version|f2_ods_probe|" + schema + "|ods_probe|" + legacyTable;
        String legacy = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(oldInput.getBytes(StandardCharsets.UTF_8)));

        var f = new ModelIngestionTargetDeploymentTest.Fixture();
        when(f.registration.objectId()).thenReturn(observed.structure().objectId());
        when(f.registration.fingerprint()).thenReturn(observed.fingerprint());
        when(f.schemas.inspect(List.of("orders"))).thenReturn(Map.of("orders", observed));
        var binding = f.service.resolveForUser("tenant", "writer", f.id, "dev");

        sql("create table " + schema + ".child (order_id bigint references " + schema + ".ods_probe(id) on delete cascade)");
        var changed = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        assertThat(changed.structure().objectId()).isEqualTo(observed.structure().objectId());
        assertThat(changed.structure().columns()).isEqualTo(observed.structure().columns());
        assertThat(changed.structure().dependencies()).contains("FOREIGN_KEY:" + schema + ".child");
        assertThat(changed.fingerprint()).isNotEqualTo(observed.fingerprint());
        when(f.schemas.inspect(List.of("orders"))).thenReturn(Map.of("orders", changed));
        when(f.registration.fingerprint()).thenReturn(legacy);

        assertThatThrownBy(() -> f.service.resolveForUser("tenant", "writer", f.id, "dev"))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                error -> assertThat(error.code()).isEqualTo("MODEL_INGESTION_TARGET_STALE"));
        assertThatThrownBy(() -> f.service.validateForExecution("tenant", binding))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                error -> assertThat(error.code()).isEqualTo("MODEL_INGESTION_TARGET_STALE"));
    }

    private String query(String sql) throws Exception {
        try (var c = open(); var s = c.createStatement(); var r = s.executeQuery(sql)) {
            assertThat(r.next()).isTrue();
            return r.getString(1);
        }
    }
    @Test void plainViewIsRebuiltAroundTheWidenWithOptionsGrantsAndComments() throws Exception {
        String views = schema + "_v";
        sql("create schema " + views);
        sql("create view " + views + ".consumer with (security_barrier=true) as select id, name from " + schema + ".ods_probe where id > 0");
        sql("comment on view " + views + ".consumer is '消费视图'");
        sql("comment on column " + views + ".consumer.name is '名称'");
        sql("grant select on " + views + ".consumer to public");
        var before = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        assertThat(before.structure().dependencies()).containsExactly("VIEW:" + views + ".consumer");
        assertThat(OdsSchemaDiff.plan(expected(), before.structure(), true).changes()).extracting(OdsSchemaDiff.Change::kind)
            .containsExactly("WIDEN", "ADD_NULLABLE", "REBUILD_VIEW");
        var after = inspector.migrate("ods_probe", expected(), before.fingerprint());
        assertThat(after.structure().dependencies()).containsExactly("VIEW:" + views + ".consumer");
        assertThat(OdsSchemaDiff.plan(expected(), after.structure(), true).action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
        String view = "'" + views + ".consumer'::regclass";
        assertThat(query("select name from " + views + ".consumer")).isEqualTo("old-row");
        assertThat(query("select format_type(atttypid, atttypmod) from pg_attribute where attrelid=" + view + " and attname='name'"))
            .isEqualTo("character varying(50)");
        assertThat(query("select obj_description(" + view + ", 'pg_class')")).isEqualTo("消费视图");
        assertThat(query("select col_description(" + view + ", 2)")).isEqualTo("名称");
        assertThat(query("select has_table_privilege('public', " + view + ", 'select')::text")).isEqualTo("true");
        assertThat(query("select array_to_string(reloptions, ',') from pg_class where oid=" + view)).isEqualTo("security_barrier=true");
    }
    @Test void viewsInUseAndMaterializedViewsStopCompatibilityDdlAndKeepOldTable() throws Exception {
        sql("create view " + schema + ".consumer as select name from " + schema + ".ods_probe");
        sql("create view " + schema + ".consumer_of_consumer as select name from " + schema + ".consumer");
        sql("create view " + schema + ".ruled as select id, name from " + schema + ".ods_probe");
        sql("create rule ruled_insert as on insert to " + schema + ".ruled do instead nothing");
        sql("create materialized view " + schema + ".snapshot as select name from " + schema + ".ods_probe");
        var before = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        assertThat(before.structure().dependencies()).containsExactly(
            "MATERIALIZED_VIEW:" + schema + ".snapshot", "VIEW_IN_USE:" + schema + ".consumer", "VIEW_IN_USE:" + schema + ".ruled");
        assertThatThrownBy(() -> inspector.migrate("ods_probe", expected(), before.fingerprint()))
            .hasMessageContaining("ODS_SCHEMA_MIGRATION_BLOCKED");
        assertThat(inspector.inspect(List.of("ods_probe")).get("ods_probe").fingerprint()).isEqualTo(before.fingerprint());
    }
    @Test void externalWriterForcesBoundedLockFailureAndRollsBackThisTable() throws Exception {
        var before = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        try (var writer = open()) {
            writer.setAutoCommit(false);
            try (var s = writer.createStatement()) { s.executeUpdate("update "+schema+".ods_probe set name='busy' where id=10"); }
            long started=System.nanoTime();
            assertThatThrownBy(() -> inspector.migrate("ods_probe",expected(),before.fingerprint())).hasMessageContaining("ODS_TARGET_BUSY").isInstanceOf(OdsPreparationFailure.class).satisfies(e->assertThat(((OdsPreparationFailure)e).retryable()).isTrue());
            assertThat(java.time.Duration.ofNanos(System.nanoTime()-started)).isLessThan(java.time.Duration.ofSeconds(10));
            writer.rollback();
        }
        assertThat(inspector.inspect(List.of("ods_probe")).get("ods_probe").fingerprint()).isEqualTo(before.fingerprint());
    }
    @Test void unsafeTargetNameIsRejectedBeforeOpeningAConnection() {
        assertThatThrownBy(() -> inspector.inspect(List.of("ods_probe; drop schema public"))).isInstanceOf(IllegalArgumentException.class);
    }
}
