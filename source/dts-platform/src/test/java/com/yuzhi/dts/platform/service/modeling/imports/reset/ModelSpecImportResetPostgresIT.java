package com.yuzhi.dts.platform.service.modeling.imports.reset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.TransitionCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.reset.ModelSpecImportResetService.Blocker;
import com.yuzhi.dts.platform.service.modeling.imports.reset.ModelSpecImportResetService.ResetRequest;
import com.yuzhi.dts.platform.service.modeling.imports.reset.ModelSpecImportResetService.ResetScopeRequest;
import java.sql.DriverManager;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Reimporting deleted models: finished structure builds never block, a passed trial of only those models is ended. */
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class ModelSpecImportResetPostgresIT {

    private static final String TENANT = "review";
    private static final String ACTOR = "maintainer";
    private static final String PROJECT = "patent";
    private final UUID plan = UUID.randomUUID();
    private final UUID ods = UUID.randomUUID();
    private final UUID dim = UUID.randomUUID();
    private String url, user, password, schema;
    private JdbcTemplate jdbc;
    private ModelReleaseCandidateService candidates;
    private ModelSpecApplicationService modelSpecs;
    private ModelSpecImportResetService service;

    @BeforeEach
    void prepare() throws Exception {
        url = System.getenv("DTS_F2_PG_URL");
        user = System.getenv("DTS_F2_PG_USER");
        password = System.getenv("DTS_F2_PG_PASSWORD");
        try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("select current_database()")) {
                result.next();
                assertThat(result.getString(1)).startsWith("f2_");
            }
            schema = "qa_reset_" + UUID.randomUUID().toString().replace("-", "");
            statement.execute("create schema " + schema);
        }
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password));
        jdbc.execute("create table modeling_model_spec(tenant_id text,id uuid,plan_id uuid,name text,status text,revision integer,current_checksum text,depends_on jsonb,dimension_refs jsonb,import_reset_id uuid,contract_version integer)");
        jdbc.execute("create table modeling_model_implementation(tenant_id text,plan_id uuid,project_key text,model_spec_id uuid,dbt_unique_id text,import_reset_id uuid)");
        jdbc.execute("create table modeling_model_release_candidate(tenant_id text,id uuid,status text,version integer)");
        jdbc.execute("create table modeling_model_release_candidate_entry(tenant_id text,candidate_id uuid,model_spec_id uuid)");
        jdbc.execute("create table modeling_plan_execution_binding_entry(tenant_id text,binding_id uuid,model_spec_id uuid)");
        jdbc.execute("create table modeling_model_import_reset(id uuid,tenant_id text,plan_id uuid,project_key text,scope_checksum text,idempotency_key text,reason text,model_count integer,items_json jsonb,created_by text,created_date timestamptz)");
        addModel(ods, "ods_patent_register", "ARCHIVED");
        addModel(dim, "dim_patent_type", "ARCHIVED");
        ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
        when(access.canMaintain(TENANT, plan, ACTOR)).thenReturn(true);
        candidates = mock(ModelReleaseCandidateService.class);
        modelSpecs = mock(ModelSpecApplicationService.class);
        service = new ModelSpecImportResetService(jdbc, modelSpecs, new ObjectMapper(), access);
        service.useCandidates(candidates);
    }

    @AfterEach
    void cleanup() throws Exception {
        if (schema != null) {
            try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
                statement.execute("drop schema " + schema + " cascade");
            }
        }
    }

    @Test
    void finishedStructureBuildsDoNotBlockAndAPassedTrialOfTheseModelsIsEndedInsteadOfBlocking() {
        addCandidate("STRUCTURE_READY", 2, ods, dim);
        addCandidate("STRUCTURE_FAILED", 2, ods);
        addCandidate("CANCELLED", 3, ods);
        UUID trial = addCandidate("QUALITY_PASSED", 6, dim);
        UUID built = addCandidate("BUILT", 4, ods);

        var preview = service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT));

        assertThat(preview.blockers()).extracting(Blocker::code, Blocker::candidateId)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("MODEL_IMPORT_RESET_ACTIVE_CANDIDATE", built));
        assertThat(preview.retiredCandidates()).extracting(Blocker::candidateId, Blocker::modelName)
            .containsExactly(org.assertj.core.groups.Tuple.tuple(trial, "dim_patent_type"));
    }

    @Test
    void aPassedTrialThatAlsoHoldsAnotherModelStillBlocks() {
        UUID other = UUID.randomUUID();
        UUID trial = addCandidate("QUALITY_PASSED", 6, dim, other);

        var preview = service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT));

        assertThat(preview.retiredCandidates()).isEmpty();
        assertThat(preview.blockers()).extracting(Blocker::candidateId).containsExactly(trial);
    }

    @Test
    void aPassedTrialOfAModelThatIsStillInUseBlocks() {
        jdbc.update("update modeling_model_spec set status = 'DRAFT' where id = ?", dim);
        UUID trial = addCandidate("QUALITY_PASSED", 6, dim);

        var preview = service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT));

        assertThat(preview.retiredCandidates()).isEmpty();
        assertThat(preview.blockers()).extracting(Blocker::candidateId).containsExactly(trial);
    }

    @Test
    void theConfirmedScopeNamesTheBatchesTheResetEnds() {
        String without = service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT)).scopeChecksum();
        addCandidate("QUALITY_PASSED", 6, dim);

        assertThat(service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT)).scopeChecksum()).isNotEqualTo(without);
    }

    @Test
    void theResetEndsThePassedTrialBeforeRetiringTheModels() {
        addCandidate("STRUCTURE_READY", 2, ods, dim);
        UUID trial = addCandidate("QUALITY_PASSED", 6, dim);
        String checksum = service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT)).scopeChecksum();

        var result = service.reset(TENANT, ACTOR, "reset-key", new ResetRequest(plan, PROJECT, checksum, "重新导入已删除模型"));

        assertThat(result.modelCount()).isEqualTo(2);
        ArgumentCaptor<TransitionCommand> command = ArgumentCaptor.forClass(TransitionCommand.class);
        verify(candidates, times(1)).retireForImportReset(eq(TENANT), eq(ACTOR), eq(trial), command.capture());
        assertThat(command.getValue().expectedVersion()).isEqualTo(6);
        assertThat(command.getValue().targetStatus()).isEqualTo(DeliveryStatus.STALE);
        assertThat(command.getValue().idempotencyKey()).startsWith("import-reset-retire:").hasSizeLessThanOrEqualTo(128);
        var order = org.mockito.Mockito.inOrder(candidates, modelSpecs);
        order.verify(candidates).retireForImportReset(any(), any(), any(), any());
        order.verify(modelSpecs, times(2)).retireForImportReset(any(), any(), any(), any(), any());
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_import_reset", Integer.class)).isEqualTo(1);
    }

    @Test
    void withoutPassedTrialsTheResetTouchesNoBatch() {
        addCandidate("STRUCTURE_FAILED", 2, ods);
        String checksum = service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT)).scopeChecksum();

        service.reset(TENANT, ACTOR, "reset-key", new ResetRequest(plan, PROJECT, checksum, "重新导入已删除模型"));

        verify(candidates, never()).retireForImportReset(any(), any(), any(), any());
    }

    @Test
    void aPublishedBatchOfModelsArchivedWithoutRollbackIsEndedAndTheirScheduleEntriesDoNotBlock() {
        UUID ads = addCandidate("PUBLISHED", 9, ods);
        UUID dims = addCandidate("PUBLISHED", 4, dim);
        jdbc.update("insert into modeling_plan_execution_binding_entry values (?,?,?)", TENANT, UUID.randomUUID(), ods);
        jdbc.update("insert into modeling_plan_execution_binding_entry values (?,?,?)", TENANT, UUID.randomUUID(), dim);

        var preview = service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT));

        assertThat(preview.blockers()).isEmpty();
        assertThat(preview.retiredCandidates()).extracting(Blocker::candidateId).containsExactlyInAnyOrder(ads, dims);
        service.reset(TENANT, ACTOR, "reset-key", new ResetRequest(plan, PROJECT, preview.scopeChecksum(), "重新导入已删除模型"));
        verify(candidates).retireForImportReset(eq(TENANT), eq(ACTOR), eq(ads), any());
        verify(candidates).retireForImportReset(eq(TENANT), eq(ACTOR), eq(dims), any());
    }

    @Test
    void aPublishedBatchOrScheduleOfAModelStillInUseBlocks() {
        jdbc.update("update modeling_model_spec set status = 'PUBLISHED' where id = ?", dim);
        UUID published = addCandidate("PUBLISHED", 4, dim);
        jdbc.update("insert into modeling_plan_execution_binding_entry values (?,?,?)", TENANT, UUID.randomUUID(), dim);

        var preview = service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT));

        assertThat(preview.retiredCandidates()).isEmpty();
        assertThat(preview.blockers()).extracting(Blocker::code)
            .containsExactlyInAnyOrder("MODEL_IMPORT_RESET_PUBLISHED", "MODEL_IMPORT_RESET_EXECUTION_BINDING");
        assertThat(preview.blockers()).extracting(Blocker::candidateId).contains(published);
    }

    @Test
    void aPublishedBatchThatAlsoHoldsAModelOutsideTheResetStillBlocks() {
        UUID published = addCandidate("PUBLISHED", 4, dim, UUID.randomUUID());

        var preview = service.preview(TENANT, ACTOR, new ResetScopeRequest(plan, PROJECT));

        assertThat(preview.retiredCandidates()).isEmpty();
        assertThat(preview.blockers()).extracting(Blocker::code, Blocker::candidateId)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("MODEL_IMPORT_RESET_PUBLISHED", published));
    }

    private void addModel(UUID id, String name, String status) {
        jdbc.update("insert into modeling_model_spec values (?,?,?,?,?,1,?,'[]'::jsonb,'[]'::jsonb,null,2)",
            TENANT, id, plan, name, status, "c".repeat(64));
        jdbc.update("insert into modeling_model_implementation values (?,?,?,?,?,null)",
            TENANT, plan, PROJECT, id, "model." + PROJECT + "." + name);
    }

    private UUID addCandidate(String status, int version, UUID... models) {
        UUID candidate = UUID.randomUUID();
        jdbc.update("insert into modeling_model_release_candidate values (?,?,?,?)", TENANT, candidate, status, version);
        for (UUID model : models) {
            jdbc.update("insert into modeling_model_release_candidate_entry values (?,?,?)", TENANT, candidate, model);
        }
        return candidate;
    }
}
