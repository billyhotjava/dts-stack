package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.RecomputeModel;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ModelRunPlanRecomputeEvidencePostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");
    private final UUID plan = UUID.randomUUID(), binding = UUID.randomUUID(), model = UUID.randomUUID();
    private final UUID source = UUID.randomUUID(), reference = UUID.randomUUID();
    private final String modelHash = "a".repeat(64), implementationHash = "b".repeat(64), scope = "c".repeat(64);
    private final String deployment = "d".repeat(64), bundle = "e".repeat(64);
    private final Instant first = Instant.parse("2026-11-23T00:00:00Z");
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private JdbcTemplate jdbc;
    private ModelRunPlanRepository plans;

    @BeforeEach
    void createScope() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        new ResourceDatabasePopulator(new ClassPathResource("fixtures/f3-closeout/module-facts-schema.sql")).execute(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        plans = new ModelRunPlanRepository(jdbc, json);
        jdbc.execute("""
            alter table modeling_execution_binding_entry_snapshot add column plan_id uuid, add column environment text,
                add column execution_target_key text, add column dbt_unique_id text, add column target_identifier text;
            create table modeling_execution_binding_dispatch_entry_snapshot as
                select null::text as scope_checksum, s.* from modeling_execution_binding_entry_snapshot s where false;
            alter table modeling_pipeline_run add column scope_checksum text, add column target text, add column finished_date timestamp;
            alter table modeling_operational_run_dispatch add column scope_checksum text, add column target_name text;
            alter table modeling_physical_relation_observation add column observation_attempt int,
                add column execution_binding_id uuid, add column binding_version int;
            alter table modeling_run_plan add column plan_id uuid, add column binding_id uuid, add column binding_version int;
            create table modeling_model_spec (id uuid primary key, tenant_id text, name text);
            """);
        jdbc.update("insert into modeling_plan_execution_binding values (?,'t',?,'dev','warehouse',7,1,?,?,?,'ACTIVE',false,?,?)",
            binding, plan, scope, deployment, deployment, Timestamp.from(first), bundle);
        UUID entry = UUID.randomUUID();
        jdbc.update("insert into modeling_plan_execution_binding_entry values (?,'t',?,?,2,'model.dts.payments','payments')", entry, binding, model);
        jdbc.update("insert into modeling_model_spec values (?,'t','资金明细')", model);
        jdbc.update("""
            insert into modeling_execution_binding_entry_snapshot (entry_id,tenant_id,binding_id,plan_id,environment,execution_target_key,
                model_spec_id,model_revision,model_checksum,implementation_revision,implementation_checksum,dbt_unique_id,target_identifier)
            values (?,'t',?,?,'dev','warehouse',?,2,?,4,?,'model.dts.payments','payments')
            """, entry, binding, plan, model, modelHash, implementationHash);
        jdbc.update("insert into modeling_execution_binding_dispatch_entry_snapshot select ?, s.* from modeling_execution_binding_entry_snapshot s", scope);
    }

    @Test
    void readsTheLatestVerifiedFormalWriteEvenWhenTheAggregateJobFailed() throws Exception {
        var write = successfulWrite(Mode.INITIALIZE, first);
        successfulWrite(Mode.TRIAL, first.plusSeconds(30));

        var evidence = plans.recomputeEvidence("t", plan, binding);
        assertThat(evidence.environment()).isEqualTo("dev");
        assertThat(evidence.targetKey()).isEqualTo("warehouse");
        assertThat(evidence.models()).singleElement().satisfies(result -> {
            assertThat(result.name()).isEqualTo("资金明细");
            assertThat(result.lastSucceededAt()).isEqualTo(first);
            assertThat(result.lastPlan()).isEqualTo(write.plan());
            assertThat(result.lastVersionMatches()).isTrue();
            assertThat(result.lastScopeMatches()).isTrue();
        });
        jdbc.update("""
            insert into modeling_physical_relation_observation (id,tenant_id,pipeline_run_id,observation_attempt,verified)
            values (?,'t',?,2,false)
            """, UUID.randomUUID(), write.runId());
        assertThat(plans.recomputeEvidence("t", plan, binding).models()).singleElement()
            .extracting(RecomputeModel::lastPlan).isNull();
        var malformed = successfulWrite(Mode.INITIALIZE, first.plusSeconds(60));
        jdbc.update("update modeling_run_plan set document=jsonb_set(document,'{request,budget,maxInputRows}','0') where id=?", malformed.plan().id());
        assertThat(plans.recomputeEvidence("t", plan, binding).models()).singleElement().satisfies(result -> {
            assertThat(result.lastPlan()).isNull();
            assertThat(result.lastSucceededAt()).isNull();
        });
    }

    @Test
    void retainsArchivedWrittenVersionWithoutTreatingItAsTheCurrentPin() throws Exception {
        var write = successfulWrite(Mode.INCREMENTAL, first);
        jdbc.update("update modeling_plan_execution_binding set desired_scope_checksum=?, dependency_bundle_checksum=?",
            "f".repeat(64), "1".repeat(64));
        jdbc.update("update modeling_execution_binding_entry_snapshot set implementation_revision=5, implementation_checksum=?", "2".repeat(64));

        assertThat(plans.recomputeEvidence("t", plan, binding).models()).singleElement().satisfies(result -> {
            assertThat(result.implementationRevision()).isEqualTo(5);
            assertThat(result.lastPlan()).isEqualTo(write.plan());
            assertThat(result.lastVersionMatches()).isFalse();
            assertThat(result.lastScopeMatches()).isFalse();
        });
        jdbc.update("delete from modeling_execution_binding_entry_snapshot");
        assertThat(plans.recomputeEvidence("t", plan, binding).models()).singleElement().satisfies(result -> {
            assertThat(result.modelSpecId()).isEqualTo(model);
            assertThat(result.modelRevision()).isZero();
            assertThat(result.lastPlan()).isNull();
        });
        assertThatThrownBy(() -> plans.recomputeEvidence("another", plan, binding))
            .isInstanceOfSatisfying(ModelSpecException.class, failure -> assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.NOT_FOUND));
    }

    private PriorWrite successfulWrite(Mode mode, Instant at) throws Exception {
        UUID run = UUID.randomUUID(), group = UUID.randomUUID(), invocation = UUID.randomUUID();
        var range = mode == Mode.TRIAL ? new DateRange("business_date", LocalDate.parse("2026-11-01"), LocalDate.parse("2026-12-01")) : null;
        var input = new InputFact(reference, "ods-version", 17L, 27L, "batch-1", 10L, "public", "ods_payments",
            source.toString(), UUID.randomUUID().toString(), first, InputCoverage.UNSPECIFIED, 42L);
        var request = new Request(3, mode, List.of(new SourceBatch(reference, "ods-version", 17L, "batch-1", 27L, null)),
            range, new Budget(100, 100, BigDecimal.TEN, 60, 1));
        var view = new View(UUID.randomUUID(), plan, binding, 3, "dev", "warehouse", new Target(source, "warehouse", "public", "credential"),
            scope, deployment, bundle, "9".repeat(64), request, List.of(input), List.of(),
            List.of(new Estimate("MODEL", model, BigDecimal.ONE, 10)), at.minusSeconds(10), at.plusSeconds(300), null);
        Timestamp timestamp = Timestamp.from(at);
        jdbc.update("""
            insert into modeling_operational_run_dispatch (id,tenant_id,binding_id,binding_version,execution_target_key,status,scope_checksum,target_name)
            values (?,'t',?,3,'warehouse','FAILED',?,'dev')
            """, group, binding, scope);
        jdbc.update("""
            insert into modeling_pipeline_run (id,tenant_id,plan_id,model_spec_id,model_revision,model_checksum,implementation_revision,
                implementation_checksum,pipeline_run_group_id,run_purpose,dbt_invocation_id,scoped_bundle_checksum,environment,
                execution_binding_id,binding_version,status,dbt_selector,scope_checksum,target,finished_date,last_modified_date)
            values (?,'t',?,?,2,?,4,?,?,'OPERATIONAL_RUN',?,?,'dev',?,3,'SUCCEEDED','payments',?,'dev',?,?)
            """, run, plan, model, modelHash, implementationHash, group, invocation, bundle, binding, scope, timestamp, timestamp);
        jdbc.update("""
            insert into modeling_physical_relation_observation (id,tenant_id,pipeline_run_id,pipeline_run_group_id,model_spec_id,model_revision,
                model_checksum,implementation_revision,implementation_checksum,run_purpose,dbt_invocation_id,scoped_bundle_checksum,
                database_name,schema_name,identifier,data_source_id,object_id,verified,relation_exists,created_date,observation_attempt,
                metadata_checksum,execution_binding_id,binding_version)
            values (?,'t',?,?,?,2,?,4,?,'OPERATIONAL_RUN',?,?,'warehouse','public','payments',?,43,true,true,?,1,?,?,3)
            """, UUID.randomUUID(), run, group, model, modelHash, implementationHash, invocation, bundle, source, timestamp, modelHash, binding);
        jdbc.update("""
            insert into modeling_run_plan (id,tenant_id,plan_id,binding_id,binding_version,checksum,consumed_run_group_id,document)
            values (?,'t',?,?,3,?,?,?::jsonb)
            """, view.id(), plan, binding, view.checksum(), group, json.writeValueAsString(view));
        return new PriorWrite(run, view);
    }

    private record PriorWrite(UUID runId, View plan) {}
}
