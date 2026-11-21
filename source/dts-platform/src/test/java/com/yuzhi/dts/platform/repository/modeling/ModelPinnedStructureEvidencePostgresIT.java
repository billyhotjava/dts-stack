package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.CandidateBuildScope;
import com.yuzhi.dts.platform.service.modeling.ModelingSourceScopeGuard;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import java.lang.reflect.InvocationTargetException;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

/** Real PostgreSQL query coverage; uses only an explicitly supplied disposable f2_ database. */
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class ModelPinnedStructureEvidencePostgresIT {
    private String url, user, password, schema;
    private JdbcTemplate jdbc;
    private ModelMaterializationBuildRepository repository;
    private final UUID plan = UUID.randomUUID();
    private final UUID candidate = UUID.randomUUID();
    private final UUID upstream = UUID.randomUUID();
    private final String checksum = "a".repeat(64);

    @BeforeEach
    void prepare() throws Exception {
        url = System.getenv("DTS_F2_PG_URL"); user = System.getenv("DTS_F2_PG_USER"); password = System.getenv("DTS_F2_PG_PASSWORD");
        schema = "qa_pinned_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = DriverManager.getConnection(url, user, password); var s = c.createStatement()) {
            try (var r = s.executeQuery("select current_database()")) { r.next(); assertThat(r.getString(1)).startsWith("f2_"); }
            s.execute("create schema " + schema);
        }
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
        jdbc.execute("create table modeling_model_release_candidate(tenant_id text,id uuid,version int,plan_id uuid,environment text,execution_target_key text,adapter text,origin text,status text default 'STRUCTURE_READY')");
        jdbc.execute("create table modeling_model_spec_revision(tenant_id text,model_spec_id uuid,revision int,content_checksum text)");
        jdbc.execute("create table modeling_model_implementation(tenant_id text,model_spec_id uuid,model_revision int,model_checksum text,status text,implementation_revision int,current_implementation_checksum text,dbt_unique_id text)");
        jdbc.execute("create table modeling_physical_relation_observation(tenant_id text,model_spec_id uuid,run_purpose text,release_candidate_id uuid,observed_at timestamptz,created_date timestamptz,id uuid,model_revision int,model_checksum text,implementation_revision int,implementation_checksum text,adapter text,database_name text,schema_name text,identifier text,verified boolean,relation_exists boolean,pipeline_run_id uuid,pipeline_run_group_id uuid,metadata_checksum text)");
        jdbc.execute("create table modeling_materialization_dispatch(tenant_id text,id uuid,candidate_id uuid,status text)");
        jdbc.execute("create table modeling_pipeline_run(id uuid,pipeline_run_group_id uuid,run_purpose text,status text)");
        jdbc.execute("create table modeling_ods_generation_fence(tenant_id text,model_spec_id uuid,execution_target_key text,suspended boolean,invalidated_before timestamptz)");
        addCandidate(candidate, "BATCH_WORKBENCH");
        jdbc.update("insert into modeling_model_spec_revision values (?,?,?,?)", "review", upstream, 1, checksum);
        jdbc.update("insert into modeling_model_implementation values (?,?,?,?,?,?,?,?)",
            "review", upstream, 1, checksum, "ACTIVE", 1, checksum, "model.review.upstream");
        repository = new ModelMaterializationBuildRepository(jdbc, new ObjectMapper(), new ModelMaterializationProperties());
        ReflectionTestUtils.setField(repository, "sourceScope", mock(ModelingSourceScopeGuard.class));
    }

    @AfterEach
    void cleanup() throws Exception {
        if (schema != null) try (var c = DriverManager.getConnection(url, user, password); var s = c.createStatement()) {
            s.execute("drop schema " + schema + " cascade");
        }
    }

    @Test
    void aTrialBuildCannotUseStructureOnlyEvidenceAsCalculatedData() {
        observe("STRUCTURE_BUILD", "empty_upstream", 2);
        assertThatThrownBy(this::load).isInstanceOf(InvocationTargetException.class)
            .cause().hasMessageContaining("has not been materialized");
    }

    @Test
    void aNewStructureObservationDoesNotDisplaceTheLastActualTrial() throws Exception {
        observe("BATCH_WORKBENCH", "calculated_upstream", 1);
        observe("STRUCTURE_BUILD", "empty_upstream", 2);
        Object row = load();
        var identifier = row.getClass().getDeclaredMethod("identifier"); identifier.setAccessible(true);
        assertThat(identifier.invoke(row)).isEqualTo("calculated_upstream");
    }

    @Test
    void aStructureBuildCanStillReferenceAnExistingStructure() throws Exception {
        jdbc.update("update modeling_model_release_candidate set origin='STRUCTURE_BUILD' where id=?", candidate);
        observe("STRUCTURE_BUILD", "empty_upstream", 2);
        assertThat(load()).isNotNull();
    }

    @Test
    void structureDispatchUsesTheLatestEligibleObservationAndRejectsAnObsoleteRevision() throws Exception {
        jdbc.update("update modeling_model_release_candidate set origin='STRUCTURE_BUILD' where id=?", candidate);
        observe("STRUCTURE_BUILD", "older", 1);
        observe("STRUCTURE_BUILD", "current_target", 2);
        jdbc.update("update modeling_model_release_candidate set version=15 where id in (select release_candidate_id from modeling_physical_relation_observation where identifier='older')");
        Object row = load();
        var identifier = row.getClass().getDeclaredMethod("identifier");
        identifier.setAccessible(true);
        assertThat(identifier.invoke(row)).isEqualTo("current_target");
        jdbc.update("update modeling_physical_relation_observation set implementation_revision=2 where identifier='current_target'");
        assertThatThrownBy(this::load).cause().hasMessageContaining("does not match");
    }

    private Object load() throws Exception {
        String origin = jdbc.queryForObject(
            "select origin from modeling_model_release_candidate where tenant_id=? and id=?", String.class, "review", candidate);
        var scope = new CandidateBuildScope("review", candidate, 1, UUID.randomUUID(), "postgres-primary", checksum,
            List.of(), CandidateOrigin.valueOf(origin));
        var method = ModelMaterializationBuildRepository.class.getDeclaredMethod("loadPinnedDependency", CandidateBuildScope.class, UUID.class, int.class);
        method.setAccessible(true);
        return method.invoke(repository, scope, upstream, 1);
    }

    private void addCandidate(UUID id, String origin) {
        jdbc.update("insert into modeling_model_release_candidate values (?,?,?,?,?,?,?,?)",
            "review", id, 1, plan, "dev", "postgres-primary", "postgres", origin);
    }

    private void observe(String origin, String identifier, int second) {
        UUID observedCandidate = UUID.randomUUID(); addCandidate(observedCandidate, origin);
        UUID run = UUID.randomUUID(), group = UUID.randomUUID();
        jdbc.update("insert into modeling_materialization_dispatch values (?,?,?, 'COMPLETED')", "review", group, observedCandidate);
        jdbc.update("insert into modeling_pipeline_run values (?,?,'RELEASE_BUILD','BUILT')", run, group);
        jdbc.update("insert into modeling_physical_relation_observation values (?,?,?,?,now()+(? * interval '1 second'),now(),?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            "review", upstream, "RELEASE_BUILD", observedCandidate, second, UUID.randomUUID(), 1, checksum, 1, checksum,
            "postgres", "warehouse", "public", identifier, true, true, run, group, checksum);
    }
}
