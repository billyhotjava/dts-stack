package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import java.sql.DriverManager;
import java.util.UUID;
import liquibase.*;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named="DTS_F2_PG_URL",matches=".+")
class IngestionHistorySyncMigrationPostgresIT {
    static final String STATE="config/liquibase/changelog/20261116_05_ingestion_history_sync.xml";
    static final String ORDER="config/liquibase/changelog/20261116_06_ingestion_attempt_order_index.xml";
    String url,user,password,schema;
    JdbcTemplate base,sql;
    @BeforeEach void open() throws Exception {
        url=System.getenv("DTS_F2_PG_URL");user=System.getenv("DTS_F2_PG_USER");password=System.getenv("DTS_F2_PG_PASSWORD");
        try (var c=DriverManager.getConnection(url,user,password)) {
            assertThat(c.getCatalog()).startsWith("f2_");
        }
        schema="qa_history_migration_"+UUID.randomUUID().toString().replace("-","");
        base=new JdbcTemplate(new DriverManagerDataSource(url,user,password));
        base.execute("create schema "+schema);
        sql=new JdbcTemplate(new DriverManagerDataSource(url+"?currentSchema="+schema,user,password));
        sql.execute("create table ingestion_task(id bigint primary key)");
        sql.execute("insert into ingestion_task values (1),(2)");
        sql.execute("create table ingestion_execution(id bigint primary key,task_id bigint,created_at timestamp)");
        sql.execute("insert into ingestion_execution values (1,1,timestamp '2026-01-01')");
    }
    @AfterEach void close() { if (base!=null && schema!=null) base.execute("drop schema "+schema+" cascade"); }

    void migrate(String path,boolean rollback) throws Exception {
        try (var c=DriverManager.getConnection(url+"?currentSchema="+schema,user,password)) {
            var database=DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(c));
            database.setDefaultSchemaName(schema);
            try (var lb=new Liquibase(path,new ClassLoaderResourceAccessor(),database)) {
                if (rollback) lb.rollback(1,new Contexts(),new LabelExpression());
                else lb.update(new Contexts(),new LabelExpression());
            }
        }
    }

    @Test void historySchemaIsAdditiveAndRollbackPreservesExecutionFacts() throws Exception {
        migrate(STATE,false);
        assertThat(sql.queryForObject("select count(*) from ingestion_history_sync",Long.class)).isZero();
        assertThat(sql.queryForObject("select count(*) from ingestion_execution",Long.class)).isEqualTo(1);
        sql.execute("insert into ingestion_history_sync(task_id,source_key,dag_id,status,checked_at,next_offset) values (1,'legacy:original-dag','original-dag','SCANNING',now(),20)");
        assertThatThrownBy(() -> sql.execute("insert into ingestion_history_sync(task_id,source_key,dag_id,status,checked_at,next_offset) values (1,'legacy:original-dag','original-dag','CHECKED',now(),0)"))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        migrate(STATE,true);
        assertThat(sql.queryForObject("select to_regclass('ingestion_history_sync') is null",Boolean.class)).isTrue();
        assertThat(sql.queryForObject("select count(*) from ingestion_execution",Long.class)).isEqualTo(1);
        assertThat(sql.queryForObject("select count(*) from ingestion_task",Long.class)).isEqualTo(2);
        migrate(STATE,false);
        sql.execute("insert into ingestion_history_sync(task_id,source_key,dag_id,status,checked_at,next_offset) values (2,'legacy:cleanup-dag','cleanup-dag','CHECKED',now(),0)");
        sql.execute("delete from ingestion_task where id=2");
        assertThat(sql.queryForObject("select count(*) from ingestion_history_sync",Long.class)).isZero();
    }

    @Test void attemptOrderIndexSupportsTheActualTupleQueryAndCanBeRolledBack() throws Exception {
        sql.execute("insert into ingestion_execution select g,case when g<=10000 then 1 else 2 end,"
            +"timestamp '2026-01-01'+g*interval '1 second' from generate_series(2,20000) g");
        migrate(ORDER,false);
        sql.execute("analyze ingestion_execution");
        String plan=sql.queryForObject("explain(format json) select (select latest.id from ingestion_execution latest "
            +"where latest.task_id=1 order by latest.created_at desc,latest.id desc limit 1)<>10000",String.class);
        assertThat(plan).contains("idx_ingestion_task_attempt_order");
        assertThat(sql.queryForObject("select indisvalid and indisready from pg_index where indexrelid='idx_ingestion_task_attempt_order'::regclass",Boolean.class)).isTrue();
        migrate(ORDER,true);
        assertThat(sql.queryForObject("select to_regclass('idx_ingestion_task_attempt_order') is null",Boolean.class)).isTrue();
        assertThat(sql.queryForObject("select count(*) from ingestion_execution",Long.class)).isEqualTo(20000);
    }

    @Test void invalidExistingIndexCannotBeMistakenForASuccessfulMigration() throws Exception {
        sql.execute("insert into ingestion_execution values(2,1,timestamp '2026-01-02')");
        assertThatThrownBy(() -> sql.execute("create unique index concurrently idx_ingestion_task_attempt_order on ingestion_execution(task_id)"))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(sql.queryForObject("select indisvalid from pg_index where indexrelid='idx_ingestion_task_attempt_order'::regclass",Boolean.class)).isFalse();
        assertThatThrownBy(() -> migrate(ORDER,false)).isInstanceOf(liquibase.exception.LiquibaseException.class)
            .hasStackTraceContaining("Ingestion attempt order index is not valid");
        assertThat(sql.queryForObject("select count(*) from ingestion_execution",Long.class)).isEqualTo(2);
        sql.execute("drop index concurrently idx_ingestion_task_attempt_order");
        migrate(ORDER,false);
        assertThat(sql.queryForObject("select indisvalid and indisready from pg_index where indexrelid='idx_ingestion_task_attempt_order'::regclass",Boolean.class)).isTrue();
    }
}
