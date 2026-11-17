package com.yuzhi.dts.platform.service.modeling.imports.reset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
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
class ModelSpecImportResetPostgresIT {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:17.6");
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ModelSpecImportResetService service;
    private final UUID plan=UUID.randomUUID(),upstream=UUID.randomUUID(),downstream=UUID.randomUUID();
    @BeforeEach void schema() throws Exception {
        var source=new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
        jdbc=new JdbcTemplate(source);tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        jdbc.execute("drop schema public cascade;create schema public");
        try(var resource=getClass().getResourceAsStream("/modeling/model-delete-schema.sql")) {
            jdbc.execute(new String(resource.readAllBytes(),StandardCharsets.UTF_8));
        }
        try(var connection=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
            var migration=new Liquibase("config/liquibase/changelog/20261117_03_model_delete.xml",new ClassLoaderResourceAccessor(),
                DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
            migration.update(new Contexts(),new LabelExpression());
        }
        jdbc.update("insert into modeling_warehouse_plan values (?,'tenant')",plan);
        for(var id:java.util.List.of(upstream,downstream)) {
            jdbc.update("insert into modeling_model_spec(id,tenant_id,plan_id,status,name) values (?,'tenant',?,'PUBLISHED',?)",id,plan,id.equals(upstream)?"upstream":"downstream");
            tx.executeWithoutResult(status -> {
                UUID implementation=UUID.randomUUID();
                jdbc.update("insert into modeling_model_implementation(id,tenant_id,model_spec_id,implementation_revision,plan_id,project_key,dbt_unique_id) values (?,'tenant',?,1,?,'project',?)",implementation,id,plan,"model.project."+id);
                jdbc.update("insert into modeling_model_implementation_revision values ('tenant',?,1)",implementation);
            });
        }
        jdbc.update("update modeling_model_spec set depends_on=jsonb_build_array(jsonb_build_object('modelSpecId',?::text)) where id=?",upstream.toString(),downstream);
        var access=mock(ModelSpecPlanWriteAccessPort.class);when(access.canMaintain("tenant",plan,"actor")).thenReturn(true);
        var models=mock(ModelSpecApplicationService.class);
        doAnswer(call -> {
            jdbc.queryForObject("select modeling_delete_models('tenant',array[?]::uuid[])::text",String.class,call.getArgument(2,UUID.class));
            return null;
        }).when(models).retireForImportReset(eq("tenant"),eq("actor"),any(),any(),any());
        service=new ModelSpecImportResetService(jdbc,models,new ObjectMapper(),access);
    }
    @Test void resetPermanentlyRemovesImportsDownstreamFirstAndReplaysOnlyTheResetReceipt() {
        var preview=tx.execute(status -> service.preview("tenant","actor",new ModelSpecImportResetService.ResetScopeRequest(plan,"project")));
        assertThat(preview.blockers()).isEmpty();
        var request=new ModelSpecImportResetService.ResetRequest(plan,"project",preview.scopeChecksum(),"重新导入");
        var result=tx.execute(status -> service.reset("tenant","actor","operation",request));
        assertThat(result.modelCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_implementation",Integer.class)).isZero();
        assertThat(tx.execute(status -> service.reset("tenant","actor","operation",request)).replayed()).isTrue();
    }
    @Test void resetPreviewDoesNotRequireRollbackButBlocksRunningWork() {
        UUID candidate=UUID.randomUUID();
        jdbc.update("insert into modeling_model_release_candidate values (?,'tenant')",candidate);
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,'tenant',?,?,null)",UUID.randomUUID(),candidate,upstream);
        assertThat(tx.execute(status -> service.preview("tenant","actor",new ModelSpecImportResetService.ResetScopeRequest(plan,"project"))).blockers()).isEmpty();
        jdbc.update("insert into modeling_pipeline_run(id,tenant_id,model_spec_id,status) values (?,'tenant',?,'RUNNING')",UUID.randomUUID(),upstream);
        assertThat(tx.execute(status -> service.preview("tenant","actor",new ModelSpecImportResetService.ResetScopeRequest(plan,"project"))).blockers())
            .extracting(ModelSpecImportResetService.Blocker::code).containsExactly("MODEL_IMPORT_RESET_RUNNING");
    }
}
