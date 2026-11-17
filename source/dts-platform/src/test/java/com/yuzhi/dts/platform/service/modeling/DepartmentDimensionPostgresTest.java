package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import java.sql.DriverManager;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class DepartmentDimensionPostgresTest {
    private static final String MIGRATION = "config/liquibase/changelog/20261118_01_department_dimension.xml";
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");
    private JdbcTemplate jdbc;
    private final UUID definition=UUID.randomUUID(), legacy=UUID.randomUUID();

    @BeforeEach
    void schema() throws Exception {
        jdbc=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));
        jdbc.execute("drop schema public cascade; create schema public");
        jdbc.execute("""
            create table modeling_dimension_definition(id uuid primary key,status text);
            create table modeling_dimension_definition_revision(tenant_id text,dimension_definition_id uuid references modeling_dimension_definition(id),revision int,
                primary key(tenant_id,dimension_definition_id,revision));
            create table modeling_model_spec(id uuid primary key,tenant_id text,contract_version int,plan_id uuid,domain_id uuid,
                model_type text,implementation_mode text,status text,dimension_definition_id uuid,dimension_definition_revision int,
                constraint ck_model_spec_dimension_definition_ref check(contract_version=2 and (
                    (model_type='DIMENSION' and dimension_definition_id is not null and dimension_definition_revision is not null)
                    or (model_type='DIMENSION' and status='DRAFT' and domain_id is null and implementation_mode='DBT_MANAGED'
                        and dimension_definition_id is null and dimension_definition_revision is null)
                    or (model_type<>'DIMENSION' and dimension_definition_id is null and dimension_definition_revision is null))),
                foreign key(tenant_id,dimension_definition_id,dimension_definition_revision)
                    references modeling_dimension_definition_revision(tenant_id,dimension_definition_id,revision));
            create table modeling_model_spec_revision(model_spec_id uuid references modeling_model_spec(id),tenant_id text,revision int,
                dimension_definition_id uuid,dimension_definition_revision int,snapshot_json jsonb,
                foreign key(tenant_id,dimension_definition_id,dimension_definition_revision)
                    references modeling_dimension_definition_revision(tenant_id,dimension_definition_id,revision));
            create table warehouse_dimension_data(code text); insert into warehouse_dimension_data values ('ACCOUNT_01');
            """);
        jdbc.update("insert into modeling_dimension_definition values (?,'CURRENT')",definition);
        jdbc.update("insert into modeling_dimension_definition_revision values ('tenant',?,1)",definition);
        insert(legacy,"DIMENSION","PUBLISHED",definition,1);
        if(getClass().getClassLoader().getResource(MIGRATION)!=null)migrate(false);
    }

    @Test
    void retiredLegacyDefinitionsDoNotBlockNewDepartmentDimensionsOrTheirPublishedRevisions() {
        jdbc.update("update modeling_dimension_definition set status='RETIRED'");
        for(String status:new String[]{"DRAFT","DESIGNING","VALIDATING","READY_TO_PUBLISH","PUBLISHED"}) {
            UUID id=UUID.randomUUID();
            assertThatCode(()->insert(id,"DIMENSION",status,null,null)).doesNotThrowAnyException();
            jdbc.update("insert into modeling_model_spec_revision values (?,'tenant',1,null,null,'{\"modelType\":\"DIMENSION\"}')",id);
        }
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec_revision",Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("select dimension_definition_id from modeling_model_spec where id=?",UUID.class,legacy)).isEqualTo(definition);
        assertThat(jdbc.queryForObject("select code from warehouse_dimension_data",String.class)).isEqualTo("ACCOUNT_01");
    }

    @Test
    void rejectsPartialPinsAndPinsOnOtherModelTypes() {
        assertThatThrownBy(()->insert(UUID.randomUUID(),"DIMENSION","DRAFT",definition,null))
            .hasMessageContaining("ck_model_spec_dimension_definition_ref");
        assertThatThrownBy(()->insert(UUID.randomUUID(),"DIMENSION","DRAFT",null,1))
            .hasMessageContaining("ck_model_spec_dimension_definition_ref");
        assertThatThrownBy(()->insert(UUID.randomUUID(),"FACT","DRAFT",definition,1))
            .hasMessageContaining("ck_model_spec_dimension_definition_ref");
    }

    @Test
    void rollbackRefusesToInvalidateNewDepartmentDimensions() {
        UUID id=UUID.randomUUID();insert(id,"DIMENSION","DRAFT",null,null);
        assertThatThrownBy(()->migrate(true)).hasStackTraceContaining("ROLLBACK_BLOCKED_DEPARTMENT_DIMENSIONS");
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec where id=?",Integer.class,id)).isEqualTo(1);
    }

    @Test
    void schemaChangeAndRollbackPreserveExistingPinsAndPhysicalData() throws Exception {
        migrate(true);
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from modeling_dimension_definition_revision",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from warehouse_dimension_data",Integer.class)).isEqualTo(1);
        assertThatThrownBy(()->insert(UUID.randomUUID(),"DIMENSION","DRAFT",null,null))
            .hasMessageContaining("ck_model_spec_dimension_definition_ref");
    }

    private void insert(UUID id,String type,String status,UUID pin,Integer revision) {
        jdbc.update("insert into modeling_model_spec values (?,'tenant',2,?,?,?,?,?,?,?)",
            id,UUID.randomUUID(),UUID.randomUUID(),type,"DESIGNER_GENERATED",status,pin,revision);
    }
    private void migrate(boolean rollback) throws Exception {
        try(var connection=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
            var migration=new Liquibase(MIGRATION,new ClassLoaderResourceAccessor(),new JdbcConnection(connection))) {
            if(rollback)migration.rollback(1,"");else migration.update(new Contexts());
        }
    }
}
