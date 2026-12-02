package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Real evidence queries run only in the explicitly supplied disposable f2_ database. */
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class ModelStructureEvidencePostgresIT {
    private static final String TENANT = "structure-review";
    private static final String MODEL_CHECKSUM = "a".repeat(64);
    private static final String IMPLEMENTATION_CHECKSUM = "b".repeat(64);
    private static final String BUNDLE = "c".repeat(64);
    private final UUID plan = UUID.randomUUID();
    private final UUID candidate = UUID.randomUUID();
    private final UUID group = UUID.randomUUID();
    private final UUID invocation = UUID.randomUUID();
    private String url, user, password, schema;
    private JdbcTemplate jdbc;
    private ModelReleaseProgressRepository progress;
    private PhysicalRelationObservationRepository observations;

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
            schema = "qa_structure_evidence_" + UUID.randomUUID().toString().replace("-", "");
            statement.execute("create schema " + schema);
        }
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password));
        jdbc.execute("create table modeling_model_spec(tenant_id text,id uuid,plan_id uuid,revision integer,current_checksum text)");
        jdbc.execute("create table modeling_model_implementation(id uuid,tenant_id text,model_spec_id uuid,plan_id uuid,model_revision integer,model_checksum text,implementation_revision integer,current_implementation_checksum text,status text,ownership text)");
        jdbc.execute("create table modeling_model_release_candidate(tenant_id text,id uuid,plan_id uuid,environment text,origin text,status text,version integer,last_modified_date timestamptz,execution_target_key text,adapter text,review_excluded_model_ids jsonb default '[]'::jsonb)");
        jdbc.execute("create table modeling_model_release_candidate_entry(id uuid,tenant_id text,candidate_id uuid,plan_id uuid,model_spec_id uuid,revision integer,checksum text,implementation_revision integer,implementation_checksum text,implementation_mode text,target_identifier text,reviewed_table jsonb,status text default 'STRUCTURE_FAILED')");
        jdbc.execute("create table modeling_materialization_dispatch(id uuid, tenant_id text, candidate_id uuid, candidate_version int, scoped_bundle_checksum text, status text)");
        jdbc.execute("create table modeling_pipeline_run(id uuid,tenant_id text,model_spec_id uuid,plan_id uuid,release_candidate_id uuid,release_candidate_entry_id uuid,release_candidate_version integer,pipeline_run_group_id uuid,model_revision integer,model_checksum text,implementation_revision integer,implementation_checksum text,environment text,run_purpose text,status text,message text,dbt_invocation_id uuid,scoped_bundle_checksum text,target text,attempt integer,started_date timestamptz,finished_date timestamptz,created_date timestamptz,last_modified_date timestamptz)");
        jdbc.execute("create table modeling_physical_relation_observation(id uuid,tenant_id text,release_candidate_id uuid,release_candidate_version integer,pipeline_run_group_id uuid,pipeline_run_id uuid,model_spec_id uuid,model_revision integer,model_checksum text,implementation_revision integer,implementation_checksum text,dbt_invocation_id uuid,scoped_bundle_checksum text,run_purpose text,adapter text,database_name text,schema_name text,identifier text,verified boolean,relation_exists boolean,observation_attempt integer,error_code text,observed_at timestamptz,created_date timestamptz)");
        jdbc.execute("alter table modeling_physical_relation_observation add column metadata_checksum text default repeat('a',64)");
        jdbc.execute("create table modeling_ods_generation_fence(tenant_id text,model_spec_id uuid,execution_target_key text,suspended boolean,invalidated_before timestamptz)");
        jdbc.update("insert into modeling_model_release_candidate values (?,?,?,?,?,?,?,now(),'pg-main','postgres')",
            TENANT, candidate, plan, "dev", "STRUCTURE_BUILD", "STRUCTURE_FAILED", 3);
        jdbc.update("insert into modeling_materialization_dispatch values (?,?,?,?,?,?)", group, TENANT, candidate, 2, BUNDLE, "FAILED");
        progress = new ModelReleaseProgressRepository(jdbc);
        observations = new PhysicalRelationObservationRepository(jdbc, new ObjectMapper());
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
    void aFailedBatchPreservesThreeVerifiedSuccessesAndDistinguishesFailureFromDependencySkip() {
        UUID ods = model("ods_patent", "DBT_SUCCEEDED");
        UUID type = model("dim_patent_type", "DBT_SUCCEEDED");
        UUID status = model("dim_patent_status", "DBT_SUCCEEDED");
        UUID dwd = model("dwd_patent", "FAILED");
        UUID dws = model("dws_patent", "SKIPPED_DEPENDENCY_FAILED");
        observe(ods, true, true, 1, invocation);
        observe(type, true, true, 1, invocation);
        observe(status, true, true, 1, invocation);

        var result = progress.latestStructureBuilds(TENANT, plan, "dev", List.of(ods, type, status, dwd, dws));

        assertThat(result.get(ods).status()).isEqualTo("STRUCTURE_READY");
        assertThat(result.get(type).status()).isEqualTo("STRUCTURE_READY");
        assertThat(result.get(status).status()).isEqualTo("STRUCTURE_READY");
        assertThat(result.get(dwd).status()).isEqualTo("STRUCTURE_FAILED");
        assertThat(result.get(dws).status()).isEqualTo("SKIPPED_DEPENDENCY_FAILED");
        assertThat(jdbc.queryForObject("select status from modeling_model_release_candidate where id=?", String.class, candidate))
            .isEqualTo("STRUCTURE_FAILED");
    }

    @Test
    void verifiedTableCanBeRecheckedWhenItsSharedDispatchIsGone() {
        UUID model = model("dwd_kept", "DBT_SUCCEEDED");
        observe(model, true, true, 1, invocation);
        jdbc.update("delete from modeling_materialization_dispatch where id=?", group);
        var repair = progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model);
        assertThat(repair.status()).isEqualTo("STRUCTURE_FAILED");
        assertThat(repair.message()).contains("重新核验");
        assertThat(repair.reasonCode()).isEqualTo("MODEL_STRUCTURE_DISPATCH_MISSING");
    }

    @Test
    void blockedOrCancelledDispatchIsNotStructureReady() {
        UUID model = model("dwd_blocked", "DBT_SUCCEEDED");
        observe(model, true, true, 1, invocation);
        jdbc.update("update modeling_materialization_dispatch set status='BLOCKED' where id=?", group);
        var blocked = progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model);
        assertThat(new ModelBuildWaitRepository(jdbc).hasVerifiedStructure(waiting(model))).isFalse();
        assertThat(blocked.status()).isEqualTo("STRUCTURE_FAILED");
        assertThat(blocked.message()).contains("重新核验");

        jdbc.update("update modeling_materialization_dispatch set status='SUBMITTED' where id=?", group);
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_FAILED");

        jdbc.update("update modeling_materialization_dispatch set status='COMPLETED' where id=?", group);
        jdbc.update("update modeling_pipeline_run set status='BUILT' where id=?", model);
        jdbc.update("update modeling_model_release_candidate set status='CANCELLED' where id=?", candidate);
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_FAILED");
    }

    @Test
    void failedNonStructureBatchIsNotStructureReady() {
        UUID model = model("dwd_failed_data", "DBT_SUCCEEDED");
        observe(model, true, true, 1, invocation);
        jdbc.update("update modeling_model_release_candidate set origin='BATCH_WORKBENCH', status='BUILD_FAILED' where id=?", candidate);
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model))).doesNotContainKey(model);
    }

    @Test
    void dbtSuccessWithoutCurrentVerifiedPhysicalEvidenceIsNotStructureReady() {
        UUID model = model("dim_unverified", "DBT_SUCCEEDED");
        observe(model, false, false, 1, invocation);
        jdbc.update("update modeling_model_release_candidate set status='STRUCTURE_READY'");

        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isNotEqualTo("STRUCTURE_READY");
    }

    @Test
    void recoveryRequiresTheObservationToBelongToASuccessfulPipeline() {
        UUID model = model("dwd_failed", "FAILED");
        observe(model, true, true, 1, invocation);

        assertThat(observations.builtRelations(TENANT, "dev", "pg-main", List.of(model))).isEmpty();
    }

    @Test
    void recoveryRejectsAnObservationFromAnotherInvocation() {
        UUID model = model("dim_wrong_invocation", "DBT_SUCCEEDED");
        observe(model, true, true, 1, UUID.randomUUID());

        assertThat(observations.builtRelations(TENANT, "dev", "pg-main", List.of(model))).isEmpty();
    }

    @Test
    void aVerifiedNodeOfAFailedStructureBatchIsReusableWithoutRebuildingItsTable() {
        UUID model = model("dim_kept", "DBT_SUCCEEDED");
        observe(model, true, true, 1, invocation);

        assertThat(observations.builtRelations(TENANT, "dev", "pg-main", List.of(model)))
            .containsEntry(model, "dim_kept");
    }

    @Test
    void theLatestFailedVerificationCannotFallBackToAnOlderSuccessfulObservation() {
        UUID model = model("dim_latest_failed", "DBT_SUCCEEDED");
        observe(model, true, true, 1, invocation);
        observe(model, false, false, 2, invocation);

        assertThat(observations.builtRelations(TENANT, "dev", "pg-main", List.of(model))).isEmpty();
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isNotEqualTo("STRUCTURE_READY");
    }

    @Test
    void latestObservationWithoutChecksumCannotUseAnEarlierVerifiedObservation() {
        UUID model = model("dim_metadata", "DBT_SUCCEEDED");
        observe(model, true, true, 1, invocation);
        observe(model, true, true, 2, invocation);
        jdbc.update("update modeling_physical_relation_observation set metadata_checksum=null where observation_attempt=2");

        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_FAILED");
        assertThat(new ModelBuildWaitRepository(jdbc).hasVerifiedStructure(waiting(model))).isFalse();
    }

    @Test
    void onlyTheSameTargetsFenceInvalidatesAnObservationUntilItIsVerifiedAgain() {
        UUID model = model("dim_fence", "DBT_SUCCEEDED");
        observe(model, true, true, 1, invocation);
        var waits = new ModelBuildWaitRepository(jdbc);
        jdbc.update("""
            insert into modeling_ods_generation_fence
            select tenant_id,model_spec_id,'other-target',true,created_date
              from modeling_physical_relation_observation where model_spec_id=?
            """, model);
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_READY");
        assertThat(waits.hasVerifiedStructure(waiting(model))).isTrue();

        jdbc.update("update modeling_ods_generation_fence set execution_target_key='pg-main', suspended=false");
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_FAILED");
        assertThat(waits.hasVerifiedStructure(waiting(model))).isFalse();
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).reasonCode())
            .isEqualTo("MODEL_ODS_GENERATION_INVALIDATED");

        observe(model, true, true, 2, invocation);
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_READY");
        assertThat(waits.hasVerifiedStructure(waiting(model))).isTrue();
        jdbc.update("update modeling_ods_generation_fence set suspended=true");
        assertThat(waits.hasVerifiedStructure(waiting(model))).isFalse();
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_FAILED");
    }

    @Test
    void aNewProcessingRevisionOrChecksumInvalidatesOldStructureEvidenceWithoutChangingModelRevision() {
        jdbc.update("update modeling_model_release_candidate set status='STRUCTURE_READY'");
        for (String changed : List.of("revision", "checksum")) {
            UUID model = model("dim_changed_" + changed, "DBT_SUCCEEDED");
            observe(model, true, true, 1, invocation);
            if ("revision".equals(changed)) {
                jdbc.update("update modeling_model_implementation set implementation_revision=5 where model_spec_id=?", model);
            } else {
                jdbc.update("update modeling_model_implementation set current_implementation_checksum=? where model_spec_id=?",
                    "d".repeat(64), model);
            }

            assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model))).doesNotContainKey(model);
            // Ownership of the same physical structure survives SQL-only processing changes; current READY does not.
            assertThat(observations.builtRelations(TENANT, "dev", "pg-main", List.of(model)))
                .containsEntry(model, "dim_changed_" + changed);
            assertThat(new ModelBuildWaitRepository(jdbc).hasVerifiedStructure(waiting(model))).isFalse();
        }
    }

    @Test
    void aNewModelRevisionKeepsPhysicalOwnershipWithoutClaimingCurrentBuildReadiness() {
        UUID model = model("dim_revised", "BUILT");
        observe(model, true, true, 1, invocation);
        jdbc.update("update modeling_model_release_candidate set status='STRUCTURE_READY'");
        jdbc.update("update modeling_model_release_candidate_entry set status='STRUCTURE_READY'");
        jdbc.update("update modeling_materialization_dispatch set status='COMPLETED'");
        String revisedChecksum = "d".repeat(64);
        jdbc.update("update modeling_model_spec set revision=3,current_checksum=? where id=?", revisedChecksum, model);
        jdbc.update("update modeling_model_implementation set model_revision=3,model_checksum=?,implementation_revision=5 where model_spec_id=?",
            revisedChecksum, model);

        assertThat(observations.builtRelations(TENANT, "dev", "pg-main", List.of(model)))
            .containsEntry(model, "dim_revised");
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model))).doesNotContainKey(model);

        var waits = new ModelBuildWaitRepository(jdbc);
        var selected = new ModelBuildWaitRepository.Wait(UUID.randomUUID(), TENANT, plan, "dev", model, 3, 5,
            "WITH_MISSING_UPSTREAMS", "reviewer", candidate, ModelBuildWaitRepository.Status.WAITING,
            null, null, null, null, 0, Instant.now(), Instant.now());
        assertThat(waits.hasVerifiedStructure(selected)).isFalse();

        UUID next = UUID.randomUUID();
        jdbc.update("insert into modeling_model_release_candidate values (?,?,?,?,?,?,?,now(),'pg-main','postgres')",
            TENANT, next, plan, "dev", "STRUCTURE_BUILD", "STRUCTURE_READY", 3);
        var kept = new ModelBuildWaitRepository.Wait(UUID.randomUUID(), TENANT, plan, "dev", model, 3, 5,
            "WITH_MISSING_UPSTREAMS", "reviewer", next, ModelBuildWaitRepository.Status.WAITING,
            null, null, null, null, 0, Instant.now(), Instant.now());
        assertThat(waits.hasVerifiedStructure(kept)).isTrue();
    }

    @Test
    void physicalOwnershipCannotComeFromAnotherTenantEnvironmentTargetOrModel() {
        UUID model = model("dim_scoped", "BUILT");
        observe(model, true, true, 1, invocation);

        assertThat(observations.builtRelations("other", "dev", "pg-main", List.of(model))).isEmpty();
        assertThat(observations.builtRelations(TENANT, "prod", "pg-main", List.of(model))).isEmpty();
        assertThat(observations.builtRelations(TENANT, "dev", "other", List.of(model))).isEmpty();
        assertThat(observations.builtRelations(TENANT, "dev", "pg-main", List.of(UUID.randomUUID()))).isEmpty();
    }

    @Test
    void aWaiterMayUseItsVerifiedNodeEvenWhenTheStructureBatchFailed() {
        UUID model = model("dim_wait_ready", "DBT_SUCCEEDED");
        observe(model, true, true, 1, invocation);

        assertThat(new ModelBuildWaitRepository(jdbc).hasVerifiedStructure(waiting(model))).isTrue();
    }

    @Test
    void aWaiterCannotUseARecordedRelationWhenItsPipelineFailed() {
        UUID model = model("dwd_wait_failed", "FAILED");
        observe(model, true, true, 1, invocation);

        assertThat(new ModelBuildWaitRepository(jdbc).hasVerifiedStructure(waiting(model))).isFalse();
    }

    @Test
    void aKeptModelMayUseEarlierVerifiedEvidenceWhenItWasNotAnEntryOfTheNewStructureBuild() {
        UUID model = model("dim_kept_wait", "BUILT");
        observe(model, true, true, 1, invocation);
        jdbc.update("update modeling_model_release_candidate_entry set status='BUILT'");
        jdbc.update("update modeling_materialization_dispatch set status='COMPLETED'");
        jdbc.update("update modeling_model_release_candidate set origin='BATCH_WORKBENCH',status='BUILT' where id=?", candidate);
        jdbc.update("update modeling_model_implementation set implementation_revision=5,current_implementation_checksum=? where model_spec_id=?",
            "d".repeat(64), model);
        UUID next = UUID.randomUUID();
        jdbc.update("insert into modeling_model_release_candidate values (?,?,?,?,?,?,?,now(),'pg-main','postgres')",
            TENANT, next, plan, "dev", "STRUCTURE_BUILD", "STRUCTURE_FAILED", 3);
        var wait = new ModelBuildWaitRepository.Wait(UUID.randomUUID(), TENANT, plan, "dev", model, 2, 5,
            "WITH_MISSING_UPSTREAMS", "reviewer", next, ModelBuildWaitRepository.Status.WAITING,
            null, null, null, null, 0, Instant.now(), Instant.now());

        assertThat(new ModelBuildWaitRepository(jdbc).hasVerifiedStructure(wait)).isTrue();
        assertThat(observations.builtRelations(TENANT, "dev", "pg-main", List.of(model))).containsEntry(model, "dim_kept_wait");
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model))).doesNotContainKey(model);
    }

    @Test
    void aSelectedNodesLatestFailedAttemptCannotUseAnEarlierSuccessfulAttempt() {
        UUID model = model("dwd_retry_failed", "DBT_SUCCEEDED");
        observe(model, true, true, 1, invocation);
        jdbc.update("""
            insert into modeling_pipeline_run
            select ?,tenant_id,model_spec_id,plan_id,release_candidate_id,release_candidate_entry_id,
                   release_candidate_version,pipeline_run_group_id,model_revision,model_checksum,
                   implementation_revision,implementation_checksum,environment,run_purpose,'FAILED','second attempt failed',
                   dbt_invocation_id,scoped_bundle_checksum,target,2,started_date,finished_date,
                   created_date - interval '1 second',last_modified_date
              from modeling_pipeline_run where id=?
            """, UUID.randomUUID(), model);

        assertThat(new ModelBuildWaitRepository(jdbc).hasVerifiedStructure(waiting(model))).isFalse();
        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_FAILED");
    }

    @Test
    void aNewStructureFailureOverridesAnOlderVerifiedDataBuild() {
        UUID model = model("dwd_old_data", "FAILED");
        dataBuild(model, true, -30);

        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_FAILED");
    }

    @Test
    void aNewerVerifiedDataBuildCanProveStructureAfterAnOlderStructureFailure() {
        UUID model = model("dwd_new_data", "FAILED");
        dataBuild(model, true, 30);

        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_READY");
    }

    @Test
    void anUnverifiedBuiltDataCandidateCannotProveStructureReady() {
        UUID model = model("dwd_unverified_data", "FAILED");
        dataBuild(model, false, 30);

        assertThat(progress.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_FAILED");
    }

    private void dataBuild(UUID model, boolean verified, int seconds) {
        UUID dataCandidate = UUID.randomUUID(), dataEntry = UUID.randomUUID(), run = UUID.randomUUID();
        UUID dataGroup = UUID.randomUUID(), dataInvocation = UUID.randomUUID();
        jdbc.update("insert into modeling_materialization_dispatch values (?,?,?,?,?,?)", dataGroup, TENANT, dataCandidate, 2, BUNDLE, "COMPLETED");
        jdbc.update("insert into modeling_model_release_candidate values (?,?,?,?,?,?,?,now(),'pg-main','postgres')",
            TENANT, dataCandidate, plan, "dev", "BATCH_WORKBENCH", "BUILT", 3);
        jdbc.update("""
            insert into modeling_model_release_candidate_entry
            select ?,tenant_id,?,plan_id,model_spec_id,revision,checksum,implementation_revision,
                   implementation_checksum,implementation_mode,target_identifier,null::jsonb,'BUILT'
              from modeling_model_release_candidate_entry where candidate_id=? and model_spec_id=?
            """, dataEntry, dataCandidate, candidate, model);
        jdbc.update("""
            insert into modeling_pipeline_run
            select ?,tenant_id,model_spec_id,plan_id,?,?,2,?,model_revision,model_checksum,
                   implementation_revision,implementation_checksum,environment,run_purpose,'BUILT',null,
                   ?,scoped_bundle_checksum,target,1,started_date,finished_date,
                   created_date+(? * interval '1 second'),last_modified_date
              from modeling_pipeline_run where id=?
            """, run, dataCandidate, dataEntry, dataGroup, dataInvocation, seconds, model);
        jdbc.update("""
            insert into modeling_physical_relation_observation
            select ?,tenant_id,release_candidate_id,release_candidate_version,pipeline_run_group_id,id,model_spec_id,
                   model_revision,model_checksum,implementation_revision,implementation_checksum,dbt_invocation_id,
                   scoped_bundle_checksum,run_purpose,'postgres','warehouse','public',target,?,true,1,null,
                   created_date+interval '1 second',created_date+interval '1 second'
              from modeling_pipeline_run where id=?
            """, UUID.randomUUID(), verified, run);
    }

    private ModelBuildWaitRepository.Wait waiting(UUID model) {
        return new ModelBuildWaitRepository.Wait(UUID.randomUUID(), TENANT, plan, "dev", model, 2, 4,
            "WITH_MISSING_UPSTREAMS", "reviewer", candidate, ModelBuildWaitRepository.Status.WAITING,
            null, null, null, null, 0, Instant.now(), Instant.now());
    }

    private UUID model(String name, String pipelineStatus) {
        UUID model = UUID.randomUUID();
        UUID entry = UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec values (?,?,?,?,?)", TENANT, model, plan, 2, MODEL_CHECKSUM);
        jdbc.update("insert into modeling_model_implementation values (?,?,?,?,?,?,?,?,?,?)",
            UUID.randomUUID(), TENANT, model, plan, 2, MODEL_CHECKSUM, 4, IMPLEMENTATION_CHECKSUM, "ACTIVE", "DBT_MANAGED");
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,?,?,?,?,?,?,?,?,?,?)",
            entry, TENANT, candidate, plan, model, 2, MODEL_CHECKSUM, 4, IMPLEMENTATION_CHECKSUM, "DBT_MANAGED", name);
        jdbc.update("insert into modeling_pipeline_run values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            model, TENANT, model, plan, candidate, entry, 2, group, 2, MODEL_CHECKSUM, 4, IMPLEMENTATION_CHECKSUM,
            "dev", "RELEASE_BUILD", pipelineStatus, pipelineStatus, invocation, BUNDLE, name, 1,
            java.sql.Timestamp.from(Instant.parse("2026-11-03T00:00:00Z")),
            java.sql.Timestamp.from(Instant.parse("2026-11-03T00:01:00Z")),
            java.sql.Timestamp.from(Instant.parse("2026-11-03T00:00:00Z")),
            java.sql.Timestamp.from(Instant.parse("2026-11-03T00:01:00Z")));
        return model;
    }

    private void observe(UUID model, boolean verified, boolean exists, int attempt, UUID observedInvocation) {
        String name = jdbc.queryForObject("select target from modeling_pipeline_run where id=?", String.class, model);
        jdbc.update("insert into modeling_physical_relation_observation values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            UUID.randomUUID(), TENANT, candidate, 2, group, model, model, 2, MODEL_CHECKSUM, 4, IMPLEMENTATION_CHECKSUM,
            observedInvocation, BUNDLE, "RELEASE_BUILD", "postgres", "warehouse", "public", name,
            verified, exists, attempt, verified ? null : "MODEL_PHYSICAL_RELATION_NOT_FOUND",
            java.sql.Timestamp.from(Instant.parse("2026-11-03T00:01:00Z").plusSeconds(attempt)),
            java.sql.Timestamp.from(Instant.parse("2026-11-03T00:01:00Z").plusSeconds(attempt)));
    }
}
