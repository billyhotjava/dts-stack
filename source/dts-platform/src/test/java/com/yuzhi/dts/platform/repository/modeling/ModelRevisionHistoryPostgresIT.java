package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Exercises the exact history SELECT against PostgreSQL in an explicitly supplied disposable f3_ database. */
@EnabledIfEnvironmentVariable(named = "DTS_F3_PG_URL", matches = ".+")
class ModelRevisionHistoryPostgresIT {
    private final UUID model = UUID.randomUUID();
    private final UUID plan = UUID.randomUUID();
    private final UUID domain = UUID.randomUUID();
    private String url, user, password, schema;
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private ModelSpecRepository repository;

    @BeforeEach
    void setup() throws Exception {
        url=System.getenv("DTS_F3_PG_URL");user=System.getenv("DTS_F3_PG_USER");password=System.getenv("DTS_F3_PG_PASSWORD");
        schema="qa_revision_"+UUID.randomUUID().toString().replace("-","");
        try(var connection=DriverManager.getConnection(url,user,password);var statement=connection.createStatement()){
            try(var result=statement.executeQuery("select current_database()")){
                result.next();assertThat(result.getString(1)).startsWith("f3_");
            }
            statement.execute("create schema "+schema);
        }
        dataSource=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"currentSchema="+schema,user,password);
        jdbc=new JdbcTemplate(dataSource);
        jdbc.execute("""
            create table modeling_model_spec(
                id uuid, tenant_id text, plan_id uuid, contract_version int,
                idempotency_key text, idempotency_request_hash text, idempotency_response_snapshot jsonb,
                created_date timestamptz default current_timestamp
            )
            """);
        jdbc.execute("""
            create table modeling_model_spec_revision(
                model_spec_id uuid, tenant_id text, contract_version int, revision int, status text,
                content_checksum text,snapshot_json jsonb,created_date timestamptz default current_timestamp,
                last_modified_date timestamptz,
                primary key(model_spec_id,revision)
            )
            """);
        jdbc.update("insert into modeling_model_spec(id,tenant_id,plan_id,contract_version) values (?,?,?,2)",model,"history",plan);
        repository=new ModelSpecRepository(jdbc,new ObjectMapper().findAndRegisterModules());
        for(int revision:List.of(1,3,5))seed(model,"history",revision,2);
    }

    @AfterEach
    void cleanup() throws Exception {
        if(dataSource!=null)try(var connection=DriverManager.getConnection(url,user,password);var statement=connection.createStatement()){
            statement.execute("drop schema "+schema+" cascade");
        }
    }

    @Test
    void sortsSavedRevisionsDescendingAndPreservesGaps() {
        var page=repository.listRevisionSnapshots("history",model,5,null,2);
        assertThat(page).extracting(row -> row.model().revision()).containsExactly(5,3);
        assertThat(page).allSatisfy(row->{
            assertThat(row.model().currentHead()).isFalse();
            assertThat(row.model().domainId()).isEqualTo(domain);
            assertThat(row.model().revisionChecksum()).hasSize(64);
            assertThat(row.savedAt()).isNotNull();
        });
    }

    @Test
    void appliesAStrictCursorWithoutRepeatingTheLastRevision() {
        assertThat(repository.listRevisionSnapshots("history",model,5,3,101))
            .extracting(row -> row.model().revision()).containsExactly(1);
    }

    @Test
    void scopesTheQueryByTenantModelAndCanonicalContract() {
        seed(model,"history",4,1);
        assertThat(repository.listRevisionSnapshots("other",model,5,null,101)).isEmpty();
        assertThat(repository.listRevisionSnapshots("history",UUID.randomUUID(),5,null,101)).isEmpty();
        assertThat(repository.listRevisionSnapshots("history",model,5,null,101))
            .extracting(row -> row.model().revision()).containsExactly(5,3,1);
    }

    @Test
    void excludesRevisionsAppendedAfterTheReadWindowWasPinned() {
        seed(model,"history",9,2);
        assertThat(repository.listRevisionSnapshots("history",model,5,null,101))
            .extracting(row -> row.model().revision()).containsExactly(5,3,1);
    }

    @Test
    void doesNotWriteOrRequireAnyLifecycleTables() {
        var before=jdbc.queryForList("select revision,status,content_checksum,snapshot_json::text from modeling_model_spec_revision order by revision");
        repository.listRevisionSnapshots("history",model,5,null,101);
        var after=jdbc.queryForList("select revision,status,content_checksum,snapshot_json::text from modeling_model_spec_revision order by revision");
        assertThat(after).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=? and table_name like '%lifecycle%'",Integer.class,schema)).isZero();
    }

    private void seed(UUID id,String tenant,int revision,int contract) {
        jdbc.update("""
            insert into modeling_model_spec_revision(model_spec_id,tenant_id,contract_version,revision,status,content_checksum,snapshot_json)
            values (?,?,?,?,'DRAFT',?,?::jsonb)
            """,id,tenant,contract,revision,Integer.toString(revision).repeat(64),"{\"domainId\":\""+domain+"\"}");
    }
}
