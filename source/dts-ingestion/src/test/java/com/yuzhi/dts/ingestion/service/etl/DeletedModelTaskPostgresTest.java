package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.DriverManager;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import liquibase.*;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class DeletedModelTaskPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:17.6");
    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private final UUID removed=UUID.randomUUID(),kept=UUID.randomUUID();
    @BeforeEach void schema() throws Exception {
        var source=new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
        jdbc=new JdbcTemplate(source);
        transaction=new TransactionTemplate(new DataSourceTransactionManager(source));
        jdbc.execute("drop schema public cascade;create schema public");
        try (var fixture=getClass().getResourceAsStream("/model-deletion/schema.sql")) {
            jdbc.execute(new String(fixture.readAllBytes(),StandardCharsets.UTF_8));
        }
    }
    private void migrate() throws Exception {
        try (var connection=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
             var migration=new Liquibase("config/liquibase/changelog/20261117_01_deleted_model_task_cleanup.xml",new ClassLoaderResourceAccessor(),
                 DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
            migration.update(new Contexts(),new LabelExpression());
        }
    }
    private void task(long id,UUID model,String executionStatus) {
        jdbc.update("insert into ingestion_task(id,status,airflow_enabled,destination_config,airflow_dag_id) values (?,'active',true,jsonb_build_object('modelTarget',jsonb_build_object('modelSpecId',?::text)),?)",id,model.toString(),"task"+id);
        jdbc.update("insert into ingestion_execution(id,task_id,status) values (?,?,?)",id*10,id,executionStatus);
        jdbc.update("insert into ingestion_incremental_state values (?)",id);
        jdbc.update("insert into ingestion_incremental_audit values (?)",id);
        jdbc.update("insert into catalog_ingestion_lineage_receipt values (?)",id);
    }
    private int count(String table) {return jdbc.queryForObject("select count(*) from "+table,Integer.class);}
    @Test void upgradePurgesArchivedAndMissingBindingsWithoutPausingAndPreservesCurrentModels() throws Exception {
        jdbc.update("insert into modeling_model_spec values (?,'ARCHIVED'),(?,'PUBLISHED')",removed,kept);
        task(7,removed,"running");task(8,kept,"success");task(9,UUID.randomUUID(),"success");
        jdbc.execute("create table warehouse_data(id int);insert into warehouse_data values (1)");
        migrate();migrate();
        assertThat(jdbc.queryForList("select id from ingestion_task",Long.class)).containsExactly(8L);
        assertThat(count("ingestion_execution")).isEqualTo(1);
        assertThat(count("ingestion_incremental_state")).isEqualTo(1);
        assertThat(count("ingestion_incremental_audit")).isEqualTo(1);
        assertThat(count("ingestion_deleted_task_artifact")).isEqualTo(2);
        assertThat(count("modeling_model_spec")).isEqualTo(2);
        assertThat(count("warehouse_data")).isEqualTo(1);
        // Catalog is a separate owner; its callback removes receipts after the task cleanup.
        assertThat(count("catalog_ingestion_lineage_receipt")).isEqualTo(3);
    }
    @Test void normalOwnerCleanupWaitsForRunningTaskAndUsesOnlyItsOwnTables() throws Exception {
        jdbc.update("insert into modeling_model_spec values (?,'PUBLISHED')",removed);
        task(7,removed,"running");
        jdbc.update("insert into ingestion_task_revision values (71,7,'old7','/dags/old7.py')");
        jdbc.update("insert into ingestion_schema_snapshot values (7,70)");
        jdbc.update("insert into ingestion_history_sync values (7)");
        jdbc.update("insert into ingestion_lineage_delivery values (70)");
        migrate();
        jdbc.execute("drop table modeling_model_spec");
        var airflow=mock(AirflowClient.class);
        when(airflow.pauseForModelDeletion(anyString())).thenReturn(true);
        when(airflow.isQuiescentForOdsMaintenance(anyString())).thenReturn(true);
        var service=new DeletedModelTaskPurgeService(jdbc,airflow,mock(IngestionRuntimeControl.class),new ObjectMapper());
        assertThat(transaction.<Boolean>execute(tx->{try{return service.deleteWhenIdle(removed);}catch(Exception e){throw new AssertionError(e);}})).isFalse();
        assertThat(count("ingestion_task")).isEqualTo(1);
        assertThat(count("ingestion_execution")).isEqualTo(1);
        jdbc.update("update ingestion_execution set status='success'");
        transaction.executeWithoutResult(tx->{try {assertThat(service.deleteWhenIdle(removed)).isTrue();} catch(Exception e){throw new AssertionError(e);}tx.setRollbackOnly();});
        assertThat(count("ingestion_task")).isEqualTo(1);
        assertThat(count("ingestion_deleted_task_artifact")).isZero();
        assertThat(transaction.<Boolean>execute(tx->{try{return service.deleteWhenIdle(removed);}catch(Exception e){throw new AssertionError(e);}})).isTrue();
        for (String table:java.util.List.of("ingestion_task","ingestion_execution","ingestion_schema_snapshot","ingestion_task_revision","ingestion_incremental_state","ingestion_incremental_audit","ingestion_history_sync","ingestion_lineage_delivery"))
            assertThat(count(table)).as(table).isZero();
        assertThat(jdbc.queryForObject("select dag_ids::text from ingestion_deleted_task_artifact",String.class)).contains("old7","task7");
    }
    @Test void unfinishedRollbackAndUnknownExecutionAreWaitingStatesAndNeverEraseMetadata() throws Exception {
        jdbc.update("insert into modeling_model_spec values (?,'PUBLISHED')",removed);
        task(7,removed,"unknown");migrate();
        assertThat(jdbc.queryForObject("select ingestion_delete_model_tasks(array[?]::text[],false)::text",String.class,removed.toString())).contains("\"waiting\": true");
        jdbc.update("update ingestion_execution set status='success'");
        jdbc.update("insert into ingestion_rollback_operation values (7,'EXECUTING')");
        assertThat(jdbc.queryForObject("select ingestion_delete_model_tasks(array[?]::text[],false)::text",String.class,removed.toString())).contains("\"waiting\": true");
        assertThat(count("ingestion_task")).isEqualTo(1);
        assertThat(count("ingestion_deleted_task_artifact")).isZero();
    }
}
