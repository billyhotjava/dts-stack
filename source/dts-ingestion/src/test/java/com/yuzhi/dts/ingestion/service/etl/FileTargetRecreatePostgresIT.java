package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class FileTargetRecreatePostgresIT {

    private final ObjectMapper json = new ObjectMapper();
    private final UUID dataSourceId = UUID.randomUUID();
    private final String schema = "qa_file_rebuild_" + UUID.randomUUID().toString().replace("-", "");
    private final String target = schema + ".ods_plan";
    private final String view = schema + ".stg_plan";
    private final String stage = schema + "." + AtomicModelRefreshPlan.stageName(27L);

    private JdbcTemplate jdbc;
    private TargetTableProvisioner provisioner;
    private AtomicModelRefreshService atomicRefresh;
    private PlatformInfraClient platform;
    private IngestionTask task;
    private IngestionExecution execution;

    @BeforeEach
    void prepareDatabase() throws Exception {
        String url = System.getenv("DTS_F2_PG_URL");
        String user = System.getenv("DTS_F2_PG_USER");
        String password = System.getenv("DTS_F2_PG_PASSWORD");
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
        assertThat(jdbc.queryForObject("select current_database()", String.class)).startsWith("f2_");
        jdbc.execute("create schema " + schema);
        jdbc.execute("create table " + target + " (id bigserial primary key, label varchar(30), obsolete_column text)");
        jdbc.update("insert into " + target + " (label) values ('old')");
        JdbcTemplate ledger = new JdbcTemplate(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
        ledger.execute("create table ingestion_task_revision(id bigint,task_id bigint,task_snapshot jsonb)");
        ledger.execute("""
            create table ingestion_execution(id bigint,task_id bigint,task_revision_id bigint,
                status text,created_at timestamptz default now(),target_tables jsonb)
            """);
        ledger.update("insert into ingestion_task_revision values (1, 5, '{}'::jsonb)");
        ledger.update("insert into ingestion_execution(id, task_id, task_revision_id, status) values (27, 5, 1, 'running')");

        var sources = mock(IngestionSourceResolver.class);
        var metadata = mock(JdbcMetadataService.class);
        var info = new JdbcMetadataService.JdbcConnectionInfo(url, user, password, null, null, Map.of());
        when(sources.resolveJdbcInfo(dataSourceId)).thenReturn(info);
        when(metadata.openConnection(any())).thenAnswer(call -> DriverManager.getConnection(url, user, password));
        platform = mock(PlatformInfraClient.class);
        provisioner = new TargetTableProvisioner(metadata, json, mock(IngestionSchemaSnapshotService.class), sources);
        atomicRefresh = new AtomicModelRefreshService(sources, metadata, platform, ledger);

        task = new IngestionTask();
        task.setId(5L);
        task.setName("rebuild-file-ods");
        task.setSourceType("txtfilereader");
        task.setDestinationType("postgresqlwriter");
        task.setSyncMode("full_refresh");
        task.setSourceConfig(json.valueToTree(Map.of(
            "_fileId", "uploaded-plan",
            "_autoId", true,
            "_fileColumns", List.of(
                Map.of("name", "label", "type", "text"),
                Map.of("name", "new_column", "type", "text")
            ),
            "_fileLanding", Map.of("landingMode", "recreate_existing", "loadMode", "replace",
                "structureMode", "reference_existing", "targetTable", target, "referenceTable", target, "recreateConfirmed", true)
        )));
        task.setDestinationConfig(json.valueToTree(Map.of("targetDataSourceId", dataSourceId, "table", List.of(target))));
        task.setTableMapping(json.valueToTree(List.of(Map.of("source", "plan.csv", "target", target))));
        execution = new IngestionExecution();
        execution.setId(27L);
        execution.setBatchId("batch-27");
        execution.setRowsRead(1L);
        execution.setRowsWritten(1L);
        execution.setRowsFailed(0L);
    }

    @AfterEach
    void dropTestSchema() {
        if (jdbc != null) jdbc.execute("drop schema if exists " + schema + " cascade");
    }

    @Test
    void rebuildsOdsAndItsRegisteredStgTogetherAndRecoversTheCommit() throws Exception {
        jdbc.execute("create view " + view + " as select upper(label) as label from " + target);
        jdbc.execute("alter default privileges in schema " + schema + " grant select on tables to public");
        jdbc.execute("alter default privileges in schema " + schema + " grant usage on sequences to public");
        allowView(true);
        long originalTarget = oid(target);
        long originalView = oid(view);

        assertThat(atomicRefresh.requiresCommitRecovery(task)).isFalse();
        stageFile();
        assertThat(atomicRefresh.requiresCommitRecovery(task, execution)).isTrue();
        assertThat(jdbc.queryForObject("select label from " + view, String.class)).isEqualTo("OLD");
        assertThat(oid(target)).isEqualTo(originalTarget);
        assertThat(oid(view)).isEqualTo(originalView);
        assertNoPublicGrant(stage);
        assertNoPublicGrant(identitySequence(stage));
        atomicRefresh.commit(task, execution);

        assertThat(oid(target)).isNotEqualTo(originalTarget);
        assertThat(oid(view)).isNotEqualTo(originalView);
        assertThat(jdbc.queryForObject("select label from " + view, String.class)).isEqualTo("NEW");
        assertThat(jdbc.queryForObject("select new_column || ':' || _dts_task_id from " + target, String.class)).isEqualTo("extra:5");
        assertNoPublicGrant(target);
        assertNoPublicGrant(view);
        assertNoPublicGrant(identitySequence(target));
        assertThat(atomicRefresh.observeCommit(task, execution).state()).isEqualTo(AtomicModelRefreshService.CommitState.COMMITTED);

        long rebuiltTarget = oid(target);
        atomicRefresh.commit(task, execution);
        assertThat(oid(target)).isEqualTo(rebuiltTarget);
        atomicRefresh.cleanup(task, execution.getId());
        assertThat(jdbc.queryForObject("insert into " + target + " (label) values ('later') returning id", Long.class)).isEqualTo(2L);
    }

    @Test
    void preservesOriginalObjectsWhenTheViewCannotBeRestored() throws Exception {
        jdbc.execute("create view " + view + " as select obsolete_column from " + target);
        allowView(true);
        long originalTarget = oid(target);
        long originalView = oid(view);
        stageFile();

        assertThatThrownBy(() -> atomicRefresh.commit(task, execution)).hasMessageContaining("FILE_RECREATE_");
        assertOriginalObjects(originalTarget, originalView);
    }

    @Test
    void neverDropsAnUnregisteredView() throws Exception {
        jdbc.execute("create view " + view + " as select upper(label) as label from " + target);
        allowView(false);
        long originalTarget = oid(target);
        long originalView = oid(view);
        stageFile();

        assertThatThrownBy(() -> atomicRefresh.commit(task, execution)).hasMessageContaining("FILE_RECREATE_");
        assertOriginalObjects(originalTarget, originalView);
    }

    @Test
    void leavesAModelOwnedOdsToTheModelingWorkflow() throws Exception {
        jdbc.execute("create view " + view + " as select upper(label) as label from " + target);
        allowView(true, true);
        long originalTarget = oid(target);
        long originalView = oid(view);
        stageFile();

        assertThatThrownBy(() -> atomicRefresh.commit(task, execution)).hasMessageContaining("FILE_RECREATE_MODEL_OWNED");
        assertOriginalObjects(originalTarget, originalView);
    }

    @Test
    void incompleteStagingPreservesTheOriginalTableAndView() throws Exception {
        jdbc.execute("create view " + view + " as select upper(label) as label from " + target);
        allowView(true);
        long originalTarget = oid(target);
        long originalView = oid(view);
        stageFile();
        execution.setRowsWritten(2L);
        execution.setRowsRead(2L);

        assertThatThrownBy(() -> atomicRefresh.commit(task, execution)).hasMessageContaining("MODEL_REFRESH_ROW_COUNT_MISMATCH");
        assertOriginalObjects(originalTarget, originalView);
    }

    @Test
    void doesNotStageFileDataInAPublishedSchema() throws Exception {
        String publication = schema + "_pub";
        jdbc.execute("create publication " + publication + " for tables in schema " + schema + " with (publish='insert')");
        try {
            assertThatThrownBy(this::stageFile).hasMessageContaining("FILE_RECREATE_ACCESS_UNSUPPORTED");
            assertThat(jdbc.queryForObject("select to_regclass(?) is null", Boolean.class, stage)).isTrue();
            assertThat(jdbc.queryForObject("select label from " + target, String.class)).isEqualTo("old");
        } finally {
            jdbc.execute("drop publication if exists " + publication);
        }
    }

    @Test
    void locksTheStgViewBeforeWaitingForExclusiveAccessToTheOdsTable() throws Exception {
        jdbc.execute("create view " + view + " as select upper(label) as label from " + target);
        allowView(true);
        stageFile();
        try (var worker = Executors.newSingleThreadExecutor()) {
            Future<Void> rebuild;
            try (var reader = DriverManager.getConnection(
                    System.getenv("DTS_F2_PG_URL"), System.getenv("DTS_F2_PG_USER"), System.getenv("DTS_F2_PG_PASSWORD"));
                 var sql = reader.createStatement()) {
                reader.setAutoCommit(false);
                sql.execute("LOCK TABLE " + target + " IN ACCESS SHARE MODE");
                rebuild = worker.submit(() -> {
                    atomicRefresh.commit(task, execution);
                    return null;
                });
                var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                Boolean viewLockGranted;
                do {
                    viewLockGranted = jdbc.query("""
                        select exists (
                            select 1 from pg_locks v where v.pid=t.pid and v.relation=?::regclass
                              and v.mode='AccessExclusiveLock' and v.granted
                        ) from pg_locks t
                        where t.relation=?::regclass and t.mode='AccessExclusiveLock' and not t.granted
                        """, rows -> rows.next() ? rows.getBoolean(1) : null, view, target);
                    if (viewLockGranted == null) Thread.sleep(25);
                } while (viewLockGranted == null && !rebuild.isDone() && System.nanoTime() < deadline);
                assertThat(viewLockGranted).as("view lock granted while waiting for the original ODS table").isTrue();
                reader.rollback();
            }
            rebuild.get(10, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("select label from " + view, String.class)).isEqualTo("NEW");
    }

    private void stageFile() throws Exception {
        provisioner.ensureTargetTables(task, null, execution);
        jdbc.update("update " + schema + ".ingestion_execution set target_tables = ?::jsonb where id=27",
            execution.getTargetTables().toString());
        execution.setTargetTables(json.readTree(jdbc.queryForObject(
            "select target_tables::text from " + schema + ".ingestion_execution where id=27", String.class)));
        atomicRefresh.prepare(task, execution);
        jdbc.update("insert into " + stage + " (label, new_column) values ('new', 'extra')");
    }

    private void allowView(boolean allowed) {
        allowView(allowed, false);
    }

    private void allowView(boolean allowed, boolean modelOwnedOds) {
        String database = jdbc.queryForObject("select current_database()", String.class);
        var item = new PlatformInfraClient.TargetStructurePolicyItem(database, schema, "stg_plan", "MODEL_DERIVED",
            false, false, List.of(), allowed, false);
        var ods = new PlatformInfraClient.TargetStructurePolicyItem(database, schema, "ods_plan", "INGESTION_ALLOWED",
            true, true, List.of(), false, modelOwnedOds);
        when(platform.inspectTargetStructurePolicy(eq(dataSourceId), any(), eq(5L)))
            .thenReturn(new PlatformInfraClient.TargetStructurePolicyResult(true, Map.of(view, item, target, ods)));
    }

    private long oid(String relation) {
        return jdbc.queryForObject("select ?::regclass::oid::bigint", Long.class, relation);
    }

    private String identitySequence(String relation) {
        return jdbc.queryForObject("select pg_get_serial_sequence(?, 'id')", String.class, relation);
    }

    private void assertNoPublicGrant(String relation) {
        assertThat(jdbc.queryForObject("""
            select exists(select 1 from pg_class c, aclexplode(c.relacl) a where c.oid=?::regclass and a.grantee=0)
            """, Boolean.class, relation)).isFalse();
    }

    private void assertOriginalObjects(long originalTarget, long originalView) throws Exception {
        assertThat(oid(target)).isEqualTo(originalTarget);
        assertThat(oid(view)).isEqualTo(originalView);
        assertThat(jdbc.queryForObject("select label from " + target, String.class)).isEqualTo("old");
        assertThat(atomicRefresh.observeCommit(task, execution).state()).isEqualTo(AtomicModelRefreshService.CommitState.NOT_COMMITTED);
    }
}
