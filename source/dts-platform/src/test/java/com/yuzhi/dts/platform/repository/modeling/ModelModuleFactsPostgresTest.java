package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.DateRange;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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
class ModelModuleFactsPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:17.6");
    private final UUID plan=UUID.randomUUID(),model=UUID.randomUUID(),binding=UUID.randomUUID(),group=UUID.randomUUID();
    private final UUID invocation=UUID.randomUUID(),pipeline=UUID.randomUUID(),observation=UUID.randomUUID(),source=UUID.randomUUID();
    private final String modelHash="a".repeat(64),implementationHash="b".repeat(64),bundleHash="c".repeat(64);
    private final Instant committedAt=Instant.parse("2026-11-17T00:00:00Z");
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private JdbcTemplate jdbc;
    private ModelModuleFactsRepository facts;
    private PhysicalRelationObservationRepository ownership;
    private Scope scope;

    @BeforeEach void database() throws Exception {
        var dataSource=new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
        new ResourceDatabasePopulator(new ClassPathResource("fixtures/f3-closeout/module-facts-schema.sql")).execute(dataSource);
        jdbc=new JdbcTemplate(dataSource);facts=new ModelModuleFactsRepository(jdbc,json);ownership=new PhysicalRelationObservationRepository(jdbc,json);
        scope=new Scope(new ModelRef(model,2,modelHash),"prod","warehouse",new DateRange("event_date",LocalDate.parse("2026-11-01"),LocalDate.parse("2026-12-01")));
        jdbc.update("insert into modeling_plan_execution_binding values (?,'t',?,'prod','warehouse',7,3,?,?,?,'ACTIVE',true,?,?)",
            binding,plan,modelHash,bundleHash,bundleHash,Timestamp.from(committedAt),bundleHash);
        jdbc.update("insert into modeling_operational_run_dispatch values (?,'t',?,3,'warehouse','RUNNING',null,?,?)",
            group,binding,Timestamp.from(committedAt),Timestamp.from(committedAt));
        insertRun(pipeline,group,invocation,3,"SUCCEEDED",committedAt);
        insertObservation(observation,pipeline,group,invocation,true,source,42L,committedAt);
        String document=json.writeValueAsString(Map.of("request",Map.of("mode","BACKFILL","completeRangeReplacementConfirmed",true,
            "outputRange",Map.of("field","event_date","fromInclusive","2026-11-01","toExclusive","2026-12-01"))));
        jdbc.update("insert into modeling_run_plan values (?,'t',?,?,?::jsonb)",UUID.randomUUID(),"d".repeat(64),group,document);
    }

    @Test void oneConfirmedCommitIsVisibleBeforeTheWholeJobFinishesAndSurvivesTheNextFailure() {
        var original=facts.lastCommittedRun("t",scope).orElseThrow();
        assertThat(original.pipelineRunId()).isEqualTo(pipeline);
        assertThat(original.coverageCompleteness()).isEqualTo("UNKNOWN");
        assertThat(original.requestedRangeRelation()).isEqualTo(Coverage.EXACT);
        assertThat(original.completeRangeReplacementConfirmed()).isTrue();
        UUID failed=UUID.randomUUID(),failedGroup=UUID.randomUUID(),failedInvocation=UUID.randomUUID();
        Instant later=committedAt.plusSeconds(30);
        jdbc.update("insert into modeling_operational_run_dispatch values (?,'t',?,4,'warehouse','FAILED','TYPE_ERROR',?,?)",
            failedGroup,binding,Timestamp.from(later),Timestamp.from(later));
        insertRun(failed,failedGroup,failedInvocation,4,"FAILED",later);
        insertObservation(UUID.randomUUID(),failed,failedGroup,failedInvocation,false,source,42L,later);

        assertThat(facts.lastCommittedRun("t",scope).orElseThrow().pipelineRunId()).isEqualTo(pipeline);
        assertThat(facts.structure("t",scope).orElseThrow().verified()).isFalse();
        assertThat(ownership.latestIdentities("t","prod","warehouse",List.of(model)).get(model).observationId()).isEqualTo(observation);
        assertThat(facts.runs("t",scope,null,10).content()).extracting(Run::status).containsExactly("FAILED","SUCCEEDED");
    }

    @Test void theProgressBatchPinsImplementationEnvironmentAndPlanAndRetainsTheLastCommit() {
        jdbc.execute("alter table modeling_model_implementation add column model_revision integer, add column model_checksum text, add column status text, add column implementation_revision integer, add column current_implementation_checksum text");
        jdbc.update("insert into modeling_model_implementation (id,tenant_id,model_spec_id,model_revision,model_checksum,status,implementation_revision,current_implementation_checksum) values (?,'t',?,2,?,'ACTIVE',4,?)",UUID.randomUUID(),model,modelHash,implementationHash);
        var refs=List.of(scope.model());
        var first=facts.currentRuns("t","prod","warehouse",refs).get(model);
        assertThat(first.latestAttempt().pipelineRunId()).isEqualTo(pipeline);
        assertThat(first.lastCommitted().pipelineRunId()).isEqualTo(pipeline);
        UUID failed=UUID.randomUUID(),failedGroup=UUID.randomUUID(); Instant later=committedAt.plusSeconds(10);
        jdbc.update("insert into modeling_operational_run_dispatch values (?,'t',?,4,'warehouse','FAILED','TYPE_ERROR',?,?)",failedGroup,binding,Timestamp.from(later),Timestamp.from(later));
        insertRun(failed,failedGroup,UUID.randomUUID(),4,"FAILED",later);
        // Historical unplanned rows stay readable in history, but do not enter current planned-run progress.
        assertThat(facts.currentRuns("t","prod","warehouse",refs).get(model).latestAttempt().pipelineRunId()).isEqualTo(pipeline);
        jdbc.update("insert into modeling_run_plan values (?,'t',?,?,?::jsonb)",UUID.randomUUID(),"e".repeat(64),failedGroup,"{\"request\":{\"mode\":\"INITIALIZE\"}}");
        var current=facts.currentRuns("t","prod","warehouse",refs).get(model);
        assertThat(current.latestAttempt().pipelineRunId()).isEqualTo(failed);
        assertThat(current.lastCommitted().pipelineRunId()).isEqualTo(pipeline);
        assertThat(facts.currentRuns("another","prod","warehouse",refs)).isEmpty();
        assertThat(facts.currentRuns("t","test","warehouse",refs)).isEmpty();
        jdbc.update("update modeling_model_implementation set current_implementation_checksum=?","f".repeat(64));
        assertThat(facts.currentRuns("t","prod","warehouse",refs)).isEmpty();
        var online = new ModelProgressObservationRepository.Deployment(2,modelHash,4,implementationHash);
        var draft = new ModelRef(model,3,"new-draft");
        assertThat(facts.currentRuns("t","prod","warehouse",List.of(draft),Map.of(model,online))
            .get(model).lastCommitted().pipelineRunId()).isEqualTo(pipeline);
    }

    @Test void aHistoricalOwnershipConfirmationDoesNotCreateAnotherRunAndDoesNotFollowANewObservation() throws Exception {
        jdbc.update("update modeling_physical_relation_observation set data_source_id=null,object_id=null where id=?",observation);
        assertThat(ownership.latestIdentities("t","prod","warehouse",List.of(model)).get(model).dataSourceId()).isNull();
        UUID confirmation=UUID.randomUUID();
        String details=json.writeValueAsString(Map.of("environment","prod","executionTargetKey","warehouse",
            "target",PhysicalTarget.observed("t","prod","postgres",source,"warehouse","dwd","payments",42L)));
        jdbc.update("insert into modeling_model_lifecycle_event values (?,'t',?,'STRUCTURE_CONFIRMATION','CONFIRMED',?,?::jsonb,?)",
            confirmation,model,observation.toString(),details,Timestamp.from(committedAt.plusSeconds(1)));

        var confirmed=ownership.latestIdentities("t","prod","warehouse",List.of(model)).get(model);
        assertThat(confirmed.dataSourceId()).isEqualTo(source);
        assertThat(confirmed.objectId()).isEqualTo(42L);
        assertThat(confirmed.confirmationId()).isEqualTo(confirmation);
        var projected=facts.structure("t",scope).orElseThrow();
        assertThat(projected.ownershipConfirmationId()).isEqualTo(confirmation);
        assertThat(projected.physicalTarget().dataSourceId()).isEqualTo(source);
        assertThat(jdbc.queryForObject("select count(*) from modeling_pipeline_run",Integer.class)).isEqualTo(1);
        assertThat(facts.lastCommittedRun("t",scope).orElseThrow().pipelineRunId()).isEqualTo(pipeline);

        UUID newer=UUID.randomUUID();
        insertObservation(newer,pipeline,group,invocation,true,source,99L,committedAt.plusSeconds(2));
        var updated=ownership.latestIdentities("t","prod","warehouse",List.of(model)).get(model);
        assertThat(updated.observationId()).isEqualTo(newer);
        assertThat(updated.objectId()).isEqualTo(99L);
        assertThat(updated.confirmationId()).isNull();
    }

    @Test void anExistingTaskWithoutItsImmutableSnapshotRemainsVisibleAsUnknown() {
        jdbc.update("insert into modeling_plan_execution_binding_entry values (?,'t',?,?,2,'model.dts.payments','payments')",UUID.randomUUID(),binding,model);
        var jobs=facts.jobs("t",scope,null,10);
        assertThat(jobs.content()).singleElement().satisfies(job->{
            assertThat(job.bindingId()).isEqualTo(binding);
            assertThat(job.referenceStatus()).isEqualTo(ReferenceStatus.UNKNOWN);
            assertThat(job.model()).isNull();assertThat(job.implementation()).isNull();
        });
        assertThat(facts.retainedJobs("t",plan,"prod","warehouse",List.of(model)).get(model)).hasSize(1);
    }

    @Test void viewIsVisibleInTheTaskAndDeploymentGraphAtItsPinnedRevision() {
        jdbc.update("insert into modeling_plan_execution_binding_view values ('t',?,?,2,?,3,?,'payments')",
            binding,model,modelHash,implementationHash);
        assertThat(facts.jobs("t",scope,null,10).content()).singleElement().satisfies(job -> {
            assertThat(job.bindingId()).isEqualTo(binding);
            assertThat(job.referenceStatus()).isEqualTo(ReferenceStatus.KNOWN);
        });
        assertThat(new ModelVersionGraphRepository(jdbc).deployment("t",binding)).singleElement().satisfies(node -> {
            assertThat(node.modelId()).isEqualTo(model);
            assertThat(node.implementationRevision()).isEqualTo(3);
        });
    }

    @Test void wrongTenantOrEnvironmentCannotReadThisCommitAndUnrelatedCursorsAreRejected() {
        assertThat(facts.lastCommittedRun("other",scope)).isEmpty();
        var other=new Scope(scope.model(),"test","warehouse",null);
        assertThat(facts.lastCommittedRun("t",other)).isEmpty();
        assertThatThrownBy(()->facts.runs("t",scope,UUID.randomUUID(),10)).isInstanceOf(ModelSpecException.class)
            .extracting("code").isEqualTo("MODEL_FACT_CURSOR_INVALID");
    }

    @Test void selectedRunGraphReadsItsOwnImplementationAndScopeRatherThanTodaysTaskRevision() {
        UUID implementation=UUID.randomUUID();
        jdbc.update("insert into modeling_model_implementation values (?,'t',?,?,'GENERATED','[]')",implementation,plan,model);
        jdbc.update("insert into modeling_model_implementation_revision values ('t',?,4,?,'GENERATED','[]')",implementation,implementationHash);
        jdbc.update("insert into modeling_model_implementation_revision values ('t',?,9,?,'UPSTREAM_MODEL','[]')",implementation,"f".repeat(64));
        var graphs=new ModelVersionGraphRepository(jdbc);
        assertThat(graphs.binding("t",plan,binding).orElseThrow().version()).isEqualTo(7);
        assertThat(graphs.runContext("t",binding,group).orElseThrow().bindingVersion()).isEqualTo(3);
        assertThat(graphs.run("t",binding,group)).singleElement().satisfies(node->{
            assertThat(node.implementationRevision()).isEqualTo(4);
            assertThat(node.inputMode()).isEqualTo("GENERATED");
            assertThat(node.artifactMetadataVerified()).isTrue();
            assertThat(node.targetIdentifier()).isEqualTo("payments");
        });
    }

    @Test void registrationChecksTheLatestReceiptAndRebuildInvalidationBeforeReturningItsStoredSource() {
        jdbc.execute("create table modeling_model_spec(id uuid primary key, tenant_id text, revision int, current_checksum text)");
        jdbc.update("insert into modeling_model_spec values (?,'t',2,?)",model,modelHash);
        jdbc.execute("alter table modeling_model_implementation add column model_revision int, add column model_checksum text, add column status text, add column implementation_revision int, add column current_implementation_checksum text");
        jdbc.update("insert into modeling_model_implementation(id,tenant_id,model_spec_id,model_revision,model_checksum,status,implementation_revision,current_implementation_checksum) values (?,'t',?,2,?,'ACTIVE',4,?)",UUID.randomUUID(),model,modelHash,implementationHash);
        jdbc.update("update modeling_physical_relation_observation set metadata_checksum='metadata'");
        var receipt = new CandidatePublicationEvidenceRepository.PublicationEntryEvidence(
            UUID.randomUUID(),model,2,modelHash,4,implementationHash,"model.dts.payments","payments",bundleHash,bundleHash,
            group,pipeline,invocation,"postgres","warehouse","dwd","payments",
            com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.ExpectedRelationType.TABLE,"metadata",committedAt);
        assertThat(facts.registrationTarget("t",scope,true,receipt,observation)).get()
            .extracting(PhysicalTarget::dataSourceId).isEqualTo(source);
        assertThat(facts.registrationTarget("t",scope,true,receipt,UUID.randomUUID())).isEmpty();
        jdbc.update("update modeling_physical_relation_observation set data_source_id=null");
        assertThat(facts.registrationTarget("t",scope,false,receipt,null)).isEmpty();
        jdbc.update("update modeling_physical_relation_observation set data_source_id=?",source);

        UUID refreshRun=UUID.randomUUID(),refreshInvocation=UUID.randomUUID(),refresh=UUID.randomUUID();
        insertRun(refreshRun,group,refreshInvocation,3,"SUCCEEDED",committedAt.plusSeconds(1));
        insertObservation(refresh,refreshRun,group,refreshInvocation,true,source,42L,committedAt.plusSeconds(1));
        assertThat(facts.registrationTarget("t",scope,true,receipt,observation)).isEmpty();
        assertThat(facts.registrationTarget("t",scope,false,receipt,null)).isPresent();
        jdbc.update("update modeling_physical_relation_observation set object_id=43 where id=?",refresh);
        assertThat(facts.registrationTarget("t",scope,false,receipt,null)).isEmpty();
        jdbc.update("delete from modeling_physical_relation_observation where id=?",refresh);
        jdbc.update("insert into modeling_ods_generation_fence values ('t',?,'warehouse',true,null)",model);
        assertThat(facts.currentOutput("t",scope)).isEmpty();
        jdbc.update("update modeling_ods_generation_fence set suspended=false,invalidated_before=?",Timestamp.from(committedAt));
        assertThat(facts.registrationTarget("t",scope,false,receipt,null)).isEmpty();
        jdbc.update("update modeling_physical_relation_observation set created_date=? where id=?",
            Timestamp.from(committedAt.plusSeconds(2)), observation);
        assertThat(facts.currentOutput("t",scope)).isEmpty();

        UUID next=UUID.randomUUID();
        insertObservation(next,pipeline,group,invocation,true,source,43L,committedAt.plusSeconds(1));
        assertThat(facts.currentOutput("t",scope).orElseThrow().observationId()).isEqualTo(next);
        assertThat(facts.registrationTarget("t",scope,true,receipt,observation)).isEmpty();
        jdbc.update("update modeling_model_implementation set status='RETIRED'");
        assertThat(facts.currentOutput("t",scope)).isEmpty();
        jdbc.update("update modeling_model_implementation set status='ACTIVE'");
        insertObservation(UUID.randomUUID(),pipeline,group,invocation,false,source,43L,committedAt.plusSeconds(2));
        assertThat(facts.currentOutput("t",scope).orElseThrow().verified()).isFalse();
        assertThat(facts.registrationTarget("t",scope,true,receipt,observation)).isEmpty();
    }

    @Test void registrationSerializesNewObservationsAndRebuildFencesOnTheModel() throws Exception {
        jdbc.execute("create table modeling_model_spec(id uuid primary key, tenant_id text)");
        jdbc.update("insert into modeling_model_spec values (?,'t')",model);
        jdbc.execute("alter table modeling_model_implementation add column status text");
        jdbc.execute("alter table modeling_physical_relation_observation add foreign key(model_spec_id) references modeling_model_spec(id)");
        jdbc.execute("alter table modeling_ods_generation_fence add foreign key(model_spec_id) references modeling_model_spec(id)");
        var tx = new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        try (var producer = jdbc.getDataSource().getConnection(); var statement = producer.createStatement()) {
            statement.execute("set lock_timeout='200ms'");
            String fence = "insert into modeling_ods_generation_fence values ('t','" + model + "','warehouse',true,null)";
            String observationSql = "insert into modeling_physical_relation_observation(id,model_spec_id) values ('"
                + UUID.randomUUID() + "','" + model + "')";
            tx.executeWithoutResult(status -> {
                facts.lockOutputModels("t",List.of(model));
                for (String write : List.of(observationSql, fence)) {
                    assertThatThrownBy(() -> statement.executeUpdate(write)).isInstanceOfSatisfying(
                        java.sql.SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("55P03"));
                }
            });
            assertThat(statement.executeUpdate(observationSql)).isOne();
            assertThat(statement.executeUpdate(fence)).isOne();
        }
    }

    private void insertRun(UUID id,UUID runGroup,UUID invocationId,int bindingVersion,String status,Instant at) {
        jdbc.update("""
            insert into modeling_pipeline_run values (?,'t',?,?,2,?,4,?,?,'OPERATIONAL_RUN',?,?,'prod',?,?,?,
             'model.dts.payments',?,?)
            """,id,plan,model,modelHash,implementationHash,runGroup,invocationId,bundleHash,binding,bindingVersion,status,Timestamp.from(at),Timestamp.from(at));
    }
    private void insertObservation(UUID id,UUID run,UUID runGroup,UUID invocationId,boolean verified,UUID dataSource,Long oid,Instant at) {
        jdbc.update("""
            insert into modeling_physical_relation_observation values (?,'t',null,?,?,?,2,?,4,?,'OPERATIONAL_RUN',?,?,
             'postgres','warehouse','dwd','payments',?,?,?,true,'TABLE',?,null,?,?)
            """,id,run,runGroup,model,modelHash,implementationHash,invocationId,bundleHash,dataSource,oid,verified,"e".repeat(64),Timestamp.from(at),Timestamp.from(at));
    }
}
