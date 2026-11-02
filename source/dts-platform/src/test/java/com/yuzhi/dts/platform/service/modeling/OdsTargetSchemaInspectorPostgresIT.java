package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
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
    @AfterEach void cleanup() throws Exception { if (schema != null) sql("drop schema " + schema + " cascade"); }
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
    @Test void dependentViewStopsCompatibilityDdlAndKeepsOldTable() throws Exception {
        sql("create view "+schema+".consumer as select name from "+schema+".ods_probe");
        var before = inspector.inspect(List.of("ods_probe")).get("ods_probe");
        assertThatThrownBy(() -> inspector.migrate("ods_probe",expected(),before.fingerprint())).hasMessageContaining("ODS_SCHEMA_MIGRATION_BLOCKED");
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
