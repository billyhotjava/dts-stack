package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.*;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

/** Uses only an explicitly supplied disposable f2_ database and a private schema. */
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class ModelIngestionTargetPostgresIT {
    private static final String TENANT = "ingestion-review";
    private static final String MODEL = "a".repeat(64);
    private static final String IMPLEMENTATION = "b".repeat(64);
    private static final String FINGERPRINT = "f".repeat(64);
    private final UUID plan = UUID.randomUUID(), modelId = UUID.randomUUID(), implementationId = UUID.randomUUID();
    private final UUID source = UUID.randomUUID(), physicalVersion = UUID.randomUUID();
    private final UUID structureCandidate = UUID.randomUUID();
    private final Long oid = 101L;
    private String url, user, password, schema;
    private boolean schemaCreated;
    private JdbcTemplate jdbc;
    private ModelReleaseCandidateRepository candidates;
    private CandidatePublicationEvidenceRepository evidence;
    private ModelIngestionTargetService service;
    private ModelSpecContract.ModelSpecView model;
    private ModelLifecycleContract.ImplementationView implementation;
    private OdsSchemaDiff.Table actualTable;

    @BeforeEach
    void prepare() throws Exception {
        url = System.getenv("DTS_F2_PG_URL"); user = System.getenv("DTS_F2_PG_USER"); password = System.getenv("DTS_F2_PG_PASSWORD");
        schema = "qa_ingestion_target_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("select current_database()")) {
                rows.next(); assertThat(rows.getString(1)).startsWith("f2_");
            }
            statement.execute("create schema " + schema);
            schemaCreated = true;
        }
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
        jdbc.execute("""
            create table modeling_model_release_candidate (
              id uuid,tenant_id text,plan_id uuid,environment text,status text,version int,idempotency_key text,request_hash text,
              created_by text,created_date timestamptz,submitted_by text,submitted_date timestamptz,approved_by text,approved_date timestamptz,
              published_by text,published_date timestamptz,last_modified_by text,last_modified_date timestamptz,origin text,
              execution_target_key text,adapter text,profile_key text,target_name text,review_excluded_model_ids jsonb)
            """);
        jdbc.execute("""
            create table modeling_model_release_candidate_entry (
              id uuid,tenant_id text,candidate_id uuid,plan_id uuid,model_spec_id uuid,revision int,checksum text,
              implementation_id uuid,implementation_mode text,status text,sort_order int,selected_reason text,
              implementation_revision int,implementation_checksum text,dbt_unique_id text,target_identifier text,
              artifact_bundle_checksum text,dependency_snapshot_checksum text)
            """);
        jdbc.execute("""
            create table modeling_pipeline_run (id uuid,tenant_id text,pipeline_run_group_id uuid,release_candidate_id uuid,
              release_candidate_entry_id uuid,run_purpose text,status text,model_revision int,model_checksum text,
              implementation_revision int,implementation_checksum text,target text,dbt_invocation_id uuid,
              model_spec_id uuid,release_candidate_version int,scoped_bundle_checksum text,attempt int,created_date timestamptz)
            """);
        jdbc.execute("""
            create table modeling_materialization_dispatch (id uuid,tenant_id text,candidate_id uuid,status text,attempt int,last_modified_at timestamptz,candidate_version int,scoped_bundle_checksum text)
            """);
        jdbc.execute("""
            create table modeling_physical_relation_observation (id uuid,tenant_id text,release_candidate_id uuid,
              pipeline_run_group_id uuid,pipeline_run_id uuid,model_spec_id uuid,model_revision int,model_checksum text,
              implementation_revision int,implementation_checksum text,adapter text,database_name text,schema_name text,
              identifier text,actual_type text,actual_columns jsonb,metadata_checksum text,observed_at timestamptz,
              observation_attempt int,created_date timestamptz,verified boolean,relation_exists boolean,
              release_candidate_version int,dbt_invocation_id uuid,scoped_bundle_checksum text,run_purpose text)
            """);
        jdbc.execute("""
            create table modeling_ods_generation_fence (tenant_id text,model_spec_id uuid,execution_target_key text,
              suspended boolean,invalidated_before timestamptz)
            """);
        jdbc.execute("""
            create table modeling_model_implementation (tenant_id text, id uuid, model_spec_id uuid, status text,
                model_revision int, model_checksum text, implementation_revision int, current_implementation_checksum text)
            """);
        jdbc.update("insert into modeling_model_implementation values (?,?,?,'ACTIVE',1,?,1,?)",
            TENANT, implementationId, modelId, MODEL, IMPLEMENTATION);
        candidates = new ModelReleaseCandidateRepository(jdbc);
        evidence = new CandidatePublicationEvidenceRepository(jdbc, new ObjectMapper());
        var models = mock(ModelSpecApplicationService.class);
        var snapshots = mock(ModelSpecReader.class);
        var implementations = mock(ModelLifecycleRepository.class);
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        var targets = mock(ModelExecutionTargetCatalogResolver.class);
        model = mock(ModelSpecContract.ModelSpecView.class);
        implementation = mock(ModelLifecycleContract.ImplementationView.class);
        when(model.id()).thenReturn(modelId); when(model.planId()).thenReturn(plan);
        when(model.modelType()).thenReturn(ModelSpecContract.ModelType.SOURCE); when(model.layer()).thenReturn(ModelSpecContract.Layer.ODS);
        when(model.revision()).thenReturn(1); when(model.checksum()).thenReturn(MODEL);
        var key = mock(ModelSpecContract.ModelField.class);
        when(key.name()).thenReturn("id"); when(key.dataType()).thenReturn("bigint");
        when(key.role()).thenReturn(ModelSpecContract.FieldRole.KEY); when(key.nullable()).thenReturn(false);
        when(model.fields()).thenReturn(List.of(key));
        when(models.get(TENANT, modelId)).thenReturn(model); when(snapshots.get(TENANT, modelId)).thenReturn(model);
        when(implementation.id()).thenReturn(implementationId); when(implementation.revision()).thenReturn(1);
        when(implementation.modelChecksum()).thenReturn(MODEL); when(implementation.implementationRevision()).thenReturn(1);
        when(implementation.implementationChecksum()).thenReturn(IMPLEMENTATION);
        when(implementation.inputMode()).thenReturn(ModelLifecycleContract.InputMode.GENERATED);
        when(implementation.inputs()).thenReturn(List.of(new ModelLifecycleContract.GeneratedInput("SCHEMA_ONLY", Map.of())));
        when(implementations.findImplementation(TENANT, modelId)).thenReturn(java.util.Optional.of(implementation));
        when(access.ingestionBindable(TENANT, List.of(modelId), "writer")).thenReturn(java.util.Set.of(modelId));
        when(targets.resolve(any())).thenReturn(new ModelExecutionTargetCatalogResolver.ResolvedCatalogTarget("postgres-primary", source, "postgres"));
        service = new ModelIngestionTargetService(models, implementations, candidates, evidence, targets, access);
        ReflectionTestUtils.setField(service, "snapshots", snapshots);
        var registry = mock(OdsPreparationRepository.class);
        var registered = mock(OdsPreparationRepository.Target.class);
        when(registered.tenantId()).thenReturn(TENANT); when(registered.modelId()).thenReturn(modelId);
        when(registered.executionTargetKey()).thenReturn("postgres-primary"); when(registered.objectId()).thenReturn(oid);
        when(registered.fingerprint()).thenReturn(FINGERPRINT); when(registered.physicalVersion()).thenReturn(physicalVersion);
        when(registry.targets(source, "warehouse", "ods", List.of("orders"))).thenReturn(List.of(registered));
        var inspector = mock(OdsTargetSchemaInspector.class);
        var actual = mock(OdsTargetSchemaInspector.Observation.class);
        actualTable = mock(OdsSchemaDiff.Table.class);
        when(actualTable.objectId()).thenReturn(oid); when(actual.structure()).thenReturn(actualTable);
        when(actual.fingerprint()).thenReturn(FINGERPRINT);
        when(inspector.inspect(List.of("orders"))).thenReturn(Map.of("orders", actual));
        ReflectionTestUtils.setField(service, "odsTargets", registry);
        ReflectionTestUtils.setField(service, "schemas", inspector);
        UUID entry = addCandidate(structureCandidate, "STRUCTURE_BUILD", "STRUCTURE_READY", 0);
        addEvidence(structureCandidate, entry);
    }

    @AfterEach
    void cleanup() throws Exception {
        if (schemaCreated) try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            statement.execute("drop schema " + schema + " cascade");
        }
    }

    @Test
    void autoAddedOdsCanBeBoundFromItsStructureEvidenceWithoutAnOdsTrial() {
        assertThat(candidates.findLatestForModelCurrentRevision(TENANT, plan, modelId, 1, MODEL, "dev")).isEmpty();
        var target = service.resolveForUser(TENANT, "writer", modelId, "dev");
        assertThat(target.candidateId()).isEqualTo(structureCandidate);
        assertThat(target.tableName()).isEqualTo("orders");
        assertThat(target.objectId()).isEqualTo(oid);
        assertThat(target.physicalVersion()).isEqualTo(physicalVersion);
    }

    @Test
    void newerDraftAndCancelledReleasesWithoutEvidenceDoNotHideTheBuiltOds() {
        addCandidate(UUID.randomUUID(), "BATCH_WORKBENCH", "CANCELLED", 2);
        addCandidate(UUID.randomUUID(), "BATCH_WORKBENCH", "DRAFT", 3);
        assertThat(service.resolveForUser(TENANT, "writer", modelId, "dev").candidateId()).isEqualTo(structureCandidate);
    }

    @ParameterizedTest
    @ValueSource(strings = {"QUALITY_RUNNING", "QUALITY_FAILED", "QUALITY_PASSED", "CANCELLED"})
    void qualityWorkflowCannotHideOrInvalidateTheAlreadyBuiltOds(String status) {
        var binding = service.resolveForUser(TENANT, "writer", modelId, "dev");
        UUID trial = UUID.randomUUID();
        addEvidence(trial, addCandidate(trial, "BATCH_WORKBENCH", status, 5));

        var target = service.resolveForUser(TENANT, "writer", modelId, "dev");

        assertThat(target.tableName()).isEqualTo("orders");
        assertThat(target.objectId()).isEqualTo(oid);
        assertThat(service.validateForExecution(TENANT, binding)).isEqualTo(binding);
    }

    @Test
    void aLaterOrdinaryTrialDoesNotInvalidateTheExistingPhysicalBinding() {
        var binding = service.resolveForUser(TENANT, "writer", modelId, "dev");
        UUID trial = UUID.randomUUID();
        addEvidence(trial, addCandidate(trial, "SINGLE_MODEL_INTENT", "BUILT", 5));
        assertThat(service.resolveForUser(TENANT, "writer", modelId, "dev").candidateId()).isEqualTo(trial);
        assertThat(service.validateForExecution(TENANT, binding)).isEqualTo(binding);
    }

    @Test
    void ingestionChecksOnlyItsModelWhilePublicationStillRequiresTheWholeCandidate() {
        addEntry(structureCandidate, UUID.randomUUID(), "STRUCTURE_READY");
        assertThat(service.resolveForUser(TENANT, "writer", modelId, "dev").candidateId()).isEqualTo(structureCandidate);
        assertThatThrownBy(() -> evidence.requireCurrent(candidates.find(TENANT, structureCandidate).orElseThrow(), false))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                failure -> assertThat(failure.code()).isEqualTo("MODEL_RELEASE_CURRENT_PHYSICAL_OBSERVATION_REQUIRED"));
    }

    @Test
    void registrationCanResolveOneVerifiedViewAndRejectsAnUnverifiedResult() {
        addEntry(structureCandidate, UUID.randomUUID(), "STRUCTURE_READY");
        jdbc.update("update modeling_physical_relation_observation set actual_type='VIEW' where model_spec_id=?", modelId);
        var candidate = candidates.find(TENANT, structureCandidate).orElseThrow();

        assertThat(evidence.requireRegistrationOutput(candidate, modelId).relationType().name()).isEqualTo("VIEW");
        assertThatThrownBy(() -> evidence.requireCurrentForModel(candidate, modelId, false))
            .isInstanceOf(ModelReleaseCandidateException.class);

        var run = jdbc.queryForMap(
            "select id, pipeline_run_group_id, dbt_invocation_id from modeling_pipeline_run where model_spec_id=?", modelId);
        addObservation(structureCandidate, (UUID) run.get("pipeline_run_group_id"), (UUID) run.get("id"),
            (UUID) run.get("dbt_invocation_id"), 2, false);
        assertThatThrownBy(() -> evidence.requireRegistrationOutput(candidate, modelId))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                failure -> assertThat(failure.code()).isEqualTo("MODEL_RELEASE_CURRENT_PHYSICAL_OBSERVATION_REQUIRED"));
    }

    @Test
    void excludingAModelFromPublicationKeepsItsPhysicalOutputReadable() throws Exception {
        UUID selectedModel = UUID.randomUUID();
        addEvidence(structureCandidate, addEntry(structureCandidate, selectedModel, "STRUCTURE_READY"));
        var candidate = candidates.find(TENANT, structureCandidate).orElseThrow();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var selection = new com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchPublicationScope(jdbc, mapper, null, null);
        org.springframework.test.util.ReflectionTestUtils.setField(evidence, "importBatchScope", selection);
        jdbc.update("update modeling_model_release_candidate set review_excluded_model_ids=?::jsonb where id=?",
            mapper.writeValueAsString(List.of(modelId)), structureCandidate);
        assertThat(evidence.requireCurrent(candidate, false))
            .extracting(CandidatePublicationEvidenceRepository.PublicationEntryEvidence::modelSpecId)
            .containsExactly(selectedModel);
        assertThat(evidence.requireRegistrationOutput(candidate, modelId).modelSpecId()).isEqualTo(modelId);
    }

    @Test
    void registrationRejectsBuildEvidenceAfterTheProcessingRevisionChanges() {
        var candidate = candidates.find(TENANT, structureCandidate).orElseThrow();
        assertThat(evidence.requireRegistrationOutput(candidate, modelId).modelSpecId()).isEqualTo(modelId);
        jdbc.update("update modeling_model_implementation set implementation_revision=2");
        assertThatThrownBy(() -> evidence.requireRegistrationOutput(candidate, modelId))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                failure -> assertThat(failure.code()).isEqualTo("MODEL_RELEASE_CURRENT_PHYSICAL_OBSERVATION_REQUIRED"));
    }

    @Test
    void publicationReturnsBothEntriesWhenTheWholeCandidateHasExactBuiltEvidence() {
        UUID secondModel = UUID.randomUUID();
        UUID secondEntry = addEntry(structureCandidate, secondModel, "STRUCTURE_READY");
        addEvidence(structureCandidate, secondEntry);

        var rows = evidence.requireCurrent(candidates.find(TENANT, structureCandidate).orElseThrow(), false);

        assertThat(rows).extracting(CandidatePublicationEvidenceRepository.PublicationEntryEvidence::modelSpecId)
            .containsExactly(modelId, secondModel);
        assertThat(rows).extracting(CandidatePublicationEvidenceRepository.PublicationEntryEvidence::identifier)
            .containsExactly("orders", "other_orders");
    }

    @Test
    void aChangedPhysicalObjectOrImplementationStillInvalidatesTheBinding() {
        var binding = service.resolveForUser(TENANT, "writer", modelId, "dev");
        when(actualTable.objectId()).thenReturn(oid + 1);
        stale(binding);
        when(actualTable.objectId()).thenReturn(oid);
        jdbc.update("update modeling_model_release_candidate_entry set implementation_revision=2");
        jdbc.update("update modeling_pipeline_run set implementation_revision=2");
        jdbc.update("update modeling_physical_relation_observation set implementation_revision=2");
        stale(binding);
    }

    @ParameterizedTest
    @ValueSource(strings = {"environment", "model", "implementation", "observation", "dispatch", "fence"})
    void anIngestionTargetNeverBorrowsStaleOrUnverifiedEvidence(String mismatch) {
        switch (mismatch) {
            case "environment" -> jdbc.update("update modeling_model_release_candidate set environment='test'");
            case "model" -> jdbc.update("update modeling_model_release_candidate_entry set checksum=?", "c".repeat(64));
            case "implementation" -> jdbc.update("update modeling_model_release_candidate_entry set implementation_revision=2");
            case "observation" -> jdbc.update("update modeling_physical_relation_observation set verified=false");
            case "dispatch" -> jdbc.update("update modeling_materialization_dispatch set status='FAILED'");
            case "fence" -> jdbc.update("insert into modeling_ods_generation_fence values (?,?,?,true,current_timestamp)", TENANT, modelId, "postgres-primary");
        }
        assertThatThrownBy(() -> service.resolveForUser(TENANT, "writer", modelId, "dev"))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                failure -> assertThat(failure.code()).isEqualTo("MODEL_INGESTION_TARGET_NOT_MATERIALIZED"));
    }

    @Test
    void verifiedOdsFromAFailedStructureBatchCanBeIngestedWithoutAuthorizingPublication() {
        partialStructure();
        var target = service.resolveForUser(TENANT, "writer", modelId, "dev");
        assertThat(target.candidateId()).isEqualTo(structureCandidate);
        assertThat(service.validateForExecution(TENANT, target)).isEqualTo(target);
        assertThatThrownBy(() -> evidence.requireCurrent(candidates.find(TENANT, structureCandidate).orElseThrow(), false))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                failure -> assertThat(failure.code()).isEqualTo("MODEL_RELEASE_CURRENT_PHYSICAL_OBSERVATION_REQUIRED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ordinary", "failed", "skipped", "invocation", "bundle", "dispatch-bundle", "version", "latest-observation", "latest-run"})
    void partialStructureEvidenceCannotBorrowAnotherInvocationOrAnEarlierSuccess(String mismatch) {
        partialStructure();
        switch (mismatch) {
            case "ordinary" -> jdbc.update("update modeling_model_release_candidate set origin='BATCH_WORKBENCH'");
            case "failed" -> jdbc.update("update modeling_pipeline_run set status='FAILED'");
            case "skipped" -> jdbc.update("update modeling_pipeline_run set status='SKIPPED_DEPENDENCY_FAILED'");
            case "invocation" -> jdbc.update("update modeling_physical_relation_observation set dbt_invocation_id=?", UUID.randomUUID());
            case "bundle" -> jdbc.update("update modeling_physical_relation_observation set scoped_bundle_checksum=?", "d".repeat(64));
            case "dispatch-bundle" -> jdbc.update("update modeling_materialization_dispatch set scoped_bundle_checksum=?", "d".repeat(64));
            case "version" -> jdbc.update("update modeling_pipeline_run set release_candidate_version=2");
            case "latest-observation" -> {
                var row = jdbc.queryForMap("select id,pipeline_run_group_id,dbt_invocation_id from modeling_pipeline_run");
                addObservation(structureCandidate, (UUID) row.get("pipeline_run_group_id"), (UUID) row.get("id"),
                    (UUID) row.get("dbt_invocation_id"), 2, false);
            }
            case "latest-run" -> {
                UUID entry = jdbc.queryForObject("select id from modeling_model_release_candidate_entry", UUID.class);
                UUID retry = addEvidence(structureCandidate, entry);
                jdbc.update("update modeling_pipeline_run set attempt=2,status='FAILED' where id=?", retry);
                jdbc.update("update modeling_materialization_dispatch set status='FAILED' where id=(select pipeline_run_group_id from modeling_pipeline_run where id=?)", retry);
            }
        }
        assertThatThrownBy(() -> service.resolveForUser(TENANT, "writer", modelId, "dev"))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                failure -> assertThat(failure.code()).isEqualTo("MODEL_INGESTION_TARGET_NOT_MATERIALIZED"));
    }

    @Test
    void newerModelAndImplementationDraftsKeepTheDeployedBindingAndColumnContract() {
        var binding = service.resolveForUser(TENANT, "writer", modelId, "dev");
        var deployed = mock(ModelSpecContract.ModelSpecView.class);
        when(deployed.id()).thenReturn(modelId); when(deployed.planId()).thenReturn(plan);
        when(deployed.revision()).thenReturn(1); when(deployed.checksum()).thenReturn(MODEL);
        when(deployed.modelType()).thenReturn(ModelSpecContract.ModelType.SOURCE);
        when(deployed.layer()).thenReturn(ModelSpecContract.Layer.ODS);
        var deployedFields = model.fields();
        when(deployed.fields()).thenReturn(deployedFields);
        var snapshots = (ModelSpecReader) ReflectionTestUtils.getField(service, "snapshots");
        when(snapshots.revision(TENANT, new ModelSpecContract.ModelRevisionRef(modelId, 1))).thenReturn(deployed);
        when(model.revision()).thenReturn(2); when(model.checksum()).thenReturn("c".repeat(64));
        when(implementation.revision()).thenReturn(2); when(implementation.modelChecksum()).thenReturn("c".repeat(64));
        when(implementation.implementationRevision()).thenReturn(2);
        when(implementation.implementationChecksum()).thenReturn("d".repeat(64));

        assertThat(binding.columns()).containsExactly(new ModelIngestionTargetService.Column("id", "bigint", false, true));
        assertThat(service.validateForExecution(TENANT, binding)).isEqualTo(binding);
        assertThat(service.resolveForUser(TENANT, "writer", modelId, "dev")).isEqualTo(binding);
    }

    @Test
    void editingAnOlderCandidateDoesNotMakeItTheLatestDeployment() {
        UUID trial = UUID.randomUUID();
        addEvidence(trial, addCandidate(trial, "SINGLE_MODEL_INTENT", "BUILT", 5));
        jdbc.update("update modeling_model_release_candidate set last_modified_date=current_timestamp + interval '1 day' where id=?",
            structureCandidate);
        assertThat(service.resolveForUser(TENANT, "writer", modelId, "dev").candidateId()).isEqualTo(trial);
    }

    private void partialStructure() {
        // Dispatch/observation retain their execution version; the terminal candidate has advanced.
        jdbc.update("update modeling_model_release_candidate set status='STRUCTURE_FAILED',version=3");
        jdbc.update("update modeling_model_release_candidate_entry set status='STRUCTURE_FAILED'");
        jdbc.update("update modeling_pipeline_run set status='DBT_SUCCEEDED'");
        jdbc.update("update modeling_materialization_dispatch set status='FAILED'");
    }

    private void stale(ModelIngestionTargetService.Target binding) {
        assertThatThrownBy(() -> service.validateForExecution(TENANT, binding))
            .isInstanceOfSatisfying(ModelReleaseCandidateException.class,
                failure -> assertThat(failure.code()).isEqualTo("MODEL_INGESTION_TARGET_STALE"));
    }

    private UUID addCandidate(UUID id, String origin, String status, int second) {
        jdbc.update("""
            insert into modeling_model_release_candidate (id,tenant_id,plan_id,environment,status,version,idempotency_key,request_hash,
              created_by,created_date,last_modified_by,last_modified_date,origin,execution_target_key,adapter,profile_key,target_name)
            values (?,?,?,'dev',?,1,?,?,'writer',current_timestamp,'writer',current_timestamp + (? * interval '1 second'),?,
              'postgres-primary','postgres','profile','dev')
            """, id, TENANT, plan, status, "candidate-" + id, MODEL, second, origin);
        return addEntry(id, modelId, status);
    }

    private UUID addEntry(UUID candidate, UUID entryModel, String status) {
        UUID entry = UUID.randomUUID();
        int order = jdbc.queryForObject("select count(*) from modeling_model_release_candidate_entry where candidate_id=?", Integer.class, candidate);
        String identifier = entryModel.equals(modelId) ? "orders" : "other_orders";
        jdbc.update("""
            insert into modeling_model_release_candidate_entry values (?,?,?,?,?,1,?,?,'DBT_MANAGED',?,?,'auto upstream',1,?,?,?, ?,?)
            """, entry, TENANT, candidate, plan, entryModel, MODEL, implementationId, status, order, IMPLEMENTATION,
            "model.review." + identifier, identifier, MODEL, MODEL);
        return entry;
    }

    private UUID addEvidence(UUID candidate, UUID entry) {
        UUID group = UUID.randomUUID(), run = UUID.randomUUID(), invocation = UUID.randomUUID();
        var entryPins = jdbc.queryForMap("select model_spec_id,target_identifier from modeling_model_release_candidate_entry where id=?", entry);
        jdbc.update("insert into modeling_materialization_dispatch values (?,?,?,'COMPLETED',1,current_timestamp,1,?)", group, TENANT, candidate, MODEL);
        jdbc.update("""
            insert into modeling_pipeline_run values (?,?,?,?,?,'RELEASE_BUILD','BUILT',1,?,1,?,?,?,?,1,?,1,current_timestamp)
            """, run, TENANT, group, candidate, entry, MODEL, IMPLEMENTATION, entryPins.get("target_identifier"), invocation,
            entryPins.get("model_spec_id"), MODEL);
        addObservation(candidate, group, run, invocation, 1, true);
        return run;
    }

    private void addObservation(UUID candidate, UUID group, UUID run, UUID invocation, int attempt, boolean verified) {
        var runPins = jdbc.queryForMap("select model_spec_id,target from modeling_pipeline_run where id=?", run);
        jdbc.update("""
            insert into modeling_physical_relation_observation values (?,?,?,?,?,?,1,?,1,?,'postgres','warehouse','ods',?,'TABLE',
              '[{"ordinalPosition":1,"name":"id","dataType":"bigint","nullable":false}]'::jsonb,?,current_timestamp,?,current_timestamp,?,true,
              1,?,?,'RELEASE_BUILD')
            """, UUID.randomUUID(), TENANT, candidate, group, run, runPins.get("model_spec_id"), MODEL, IMPLEMENTATION,
            runPins.get("target"), MODEL, attempt, verified, invocation, MODEL);
    }
}
