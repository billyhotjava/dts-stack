package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named="DTS_F2_PG_URL", matches=".+")
class PlanManualRecoveryPostgresIT {
    private JdbcTemplate jdbc;
    private String schema;
    @BeforeEach void prepare() throws Exception {
        String url=System.getenv("DTS_F2_PG_URL"), user=System.getenv("DTS_F2_PG_USER"), password=System.getenv("DTS_F2_PG_PASSWORD");
        try (var connection=DriverManager.getConnection(url,user,password)) {
            assertThat(connection.getCatalog()).startsWith("f2_");
            schema="qa_manual_recovery_"+UUID.randomUUID().toString().replace("-", "");
            connection.createStatement().execute("create schema "+schema);
        }
        jdbc=new JdbcTemplate(new DriverManagerDataSource(url+"?currentSchema="+schema,user,password));
        jdbc.execute("create table modeling_plan_execution_binding(id uuid,tenant_id text,plan_id uuid)");
        jdbc.execute("create table modeling_run_plan(consumed_run_group_id uuid)");
        jdbc.execute("create table modeling_operational_run_dispatch(id uuid primary key,trigger_type text,status text,cancel_requested_at timestamptz,recovery_request_id uuid,last_error_code text,last_modified_at timestamptz,next_attempt_at timestamptz,claimed_at timestamptz,created_at timestamptz,dispatch_attempts int default 0,tenant_id text,binding_id uuid,binding_version int,airflow_dag_id text,airflow_run_id text,scope_checksum text,project_bundle_checksum text)");
    }
    @AfterEach void cleanup() {
        if (schema!=null) jdbc.execute("drop schema "+schema+" cascade");
    }
    @Test void unconsumedManualDispatchIsNotClaimedAndTheQueryUsesTheActualGroupKey() {
        UUID id=UUID.randomUUID();
        jdbc.update("insert into modeling_operational_run_dispatch(id,trigger_type,status,created_at) values(?,'MANUAL','PENDING',now())",id);
        assertThat(new PlanOperationalRunRepository(jdbc).claimRecoverableManual(Instant.now())).isEmpty();
        assertThat(jdbc.queryForObject("select dispatch_attempts from modeling_operational_run_dispatch where id=?",Integer.class,id)).isZero();
    }
    @Test void consumedPendingManualRunIsClaimedOnceAndKeepsItsRunGroup() {
        UUID group=UUID.randomUUID(),binding=UUID.randomUUID(),plan=UUID.randomUUID();
        jdbc.update("insert into modeling_plan_execution_binding values(?,'tenant',?)",binding,plan);
        jdbc.update("insert into modeling_run_plan values(?)",group);
        jdbc.update("insert into modeling_operational_run_dispatch(id,trigger_type,status,created_at,tenant_id,binding_id,binding_version) values(?,'MANUAL','PENDING',now(),'tenant',?,1)",group,binding);
        var repository=new PlanOperationalRunRepository(jdbc);
        var claimed=repository.claimRecoverableManual(Instant.now()).orElseThrow();
        assertThat(claimed.pipelineRunGroupId()).isEqualTo(group);
        assertThat(jdbc.queryForObject("select dispatch_attempts from modeling_operational_run_dispatch where id=?",Integer.class,group)).isEqualTo(1);
        assertThat(repository.claimRecoverableManual(Instant.now())).isEmpty();
    }

}
