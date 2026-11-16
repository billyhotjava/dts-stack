package com.yuzhi.dts.platform.service.modeling.serving;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.CatalogModelServingProjectionRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetKey;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import com.yuzhi.dts.platform.service.modeling.serving.CatalogModelServingContract.SuccessfulPublicationCommand;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class CatalogModelServingPublicationPostgresTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");
    private final UUID model = UUID.randomUUID(), candidate = UUID.randomUUID(), group = UUID.randomUUID(),
        pipeline = UUID.randomUUID(), evidence = UUID.randomUUID(), source = UUID.randomUUID(), asset = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-16T06:00:00Z");
    private JdbcTemplate jdbc;
    private CatalogModelServingProjectionRepository repository;
    private TransactionTemplate tx;
    private SuccessfulPublicationCommand command;

    @BeforeEach void reset() throws Exception {
        var datasource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(datasource);
        tx = new TransactionTemplate(new DataSourceTransactionManager(datasource));
        jdbc.execute("""
            drop table if exists modeling_catalog_model_serving_projection, modeling_physical_relation_observation,
                modeling_materialization_dispatch, modeling_pipeline_run, modeling_model_release_candidate_entry,
                modeling_model_release_candidate, modeling_model_lifecycle_event, catalog_dataset;
            create table modeling_catalog_model_serving_projection (
                tenant_id text, model_spec_id uuid, catalog_asset_type text, catalog_asset_key text,
                latest_published_ref jsonb, serving_ref jsonb, version bigint, sync_status text, sync_attempts int,
                created_at timestamptz, updated_at timestamptz, last_sync_error text, next_sync_at timestamptz,
                primary key (tenant_id, model_spec_id));
            create table modeling_model_release_candidate (
                id uuid primary key, tenant_id text, version int, status text, environment text, execution_target_key text);
            create table modeling_model_release_candidate_entry (
                tenant_id text, candidate_id uuid, model_spec_id uuid, revision int, checksum text,
                implementation_revision int, implementation_checksum text, status text, dbt_unique_id text);
            create table modeling_pipeline_run (id uuid primary key, pipeline_run_group_id uuid, run_purpose text, status text);
            create table modeling_materialization_dispatch (
                id uuid primary key, tenant_id text, candidate_id uuid, candidate_version int, attempt int,
                status text, last_modified_at timestamptz);
            create table modeling_physical_relation_observation (
                id uuid primary key, tenant_id text, model_spec_id uuid, model_revision int, model_checksum text,
                implementation_revision int, implementation_checksum text, release_candidate_id uuid,
                release_candidate_version int, pipeline_run_id uuid, pipeline_run_group_id uuid,
                observation_attempt int, adapter text, credential_version_ref text, database_name text,
                schema_name text, identifier text, actual_type text, relation_exists boolean, verified boolean,
                actual_columns jsonb, metadata_checksum text, observed_at timestamptz);
            create table catalog_dataset (id uuid primary key, source_id uuid, enabled boolean, hive_database text, hive_table text);
            create table modeling_model_lifecycle_event (
                id uuid primary key, tenant_id text, model_spec_id uuid, model_revision int, model_checksum text,
                event_type text, status text, details_json jsonb);
            """);
        jdbc.update("insert into modeling_model_release_candidate values (?, 'tenant', 11, 'PUBLISHED', 'prod', 'warehouse')", candidate);
        jdbc.update("insert into modeling_model_release_candidate_entry values ('tenant', ?, ?, 2, ?, 3, ?, 'PUBLISHED', 'model.project.budget')",
            candidate, model, "a".repeat(64), "b".repeat(64));
        jdbc.update("insert into modeling_pipeline_run values (?, ?, 'RELEASE_BUILD', 'BUILT')", pipeline, group);
        jdbc.update("insert into modeling_materialization_dispatch values (?, 'tenant', ?, 4, 1, 'COMPLETED', now())", group, candidate);
        jdbc.update("""
            insert into modeling_physical_relation_observation values (
                ?, 'tenant', ?, 2, ?, 3, ?, ?, 4, ?, ?, 1, 'postgres', 'test-credential-version',
                'warehouse', 'finance', 'budget', 'TABLE', true, true, '[]'::jsonb, ?, now())
            """, evidence, model, "a".repeat(64), "b".repeat(64), candidate, pipeline, group, "f".repeat(64));
        jdbc.update("insert into catalog_dataset values (?, ?, true, 'finance', 'budget')", asset, source);
        var mapper = new ObjectMapper().findAndRegisterModules();
        String facts = mapper.writeValueAsString(Map.of(
            "candidateId", candidate, "candidateVersion", 10, "implementationRevision", 3,
            "implementationChecksum", "b".repeat(64), "dbtUniqueId", "model.project.budget",
            "environment", "prod", "executionTargetKey", "warehouse",
            "pipelineRunId", pipeline, "physicalMetadataChecksum", "f".repeat(64)));
        jdbc.update("insert into modeling_model_lifecycle_event values (?, 'tenant', ?, 2, ?, 'RELEASE', 'PUBLISHED', ?::jsonb)",
            UUID.randomUUID(), model, "a".repeat(64), facts);
        repository = new CatalogModelServingProjectionRepository(jdbc, mapper);
        command = new SuccessfulPublicationCommand("tenant", model, 2, "a".repeat(64), 3, "b".repeat(64),
            candidate, 10, CatalogAssetType.SEMANTIC_MODEL, CatalogAssetKey.semanticModel(model.toString()),
            source, "postgres", asset, NOW);
    }

    @Test void committedPublicationUsesItsOriginalBuildAfterTheCandidateAdvances() {
        tx.executeWithoutResult(status -> {
            repository.projectLatestPublished(command);
            assertThat(repository.promoteServing(command).servingChanged()).isTrue();
            var serving = repository.findProjectionForPreview("tenant", model).orElseThrow().servingRef();
            assertThat(serving.modelRevision()).isEqualTo(2);
            assertThat(serving.implementationRevision()).isEqualTo(3);
            assertThat(serving.candidateVersion()).isEqualTo(4);
            assertThat(serving.pipelineRunId()).isEqualTo(pipeline);
        });
    }

    @Test void aPublishedStatusCannotReplaceTheFixedReleaseEvidence() {
        jdbc.update("update modeling_model_lifecycle_event set details_json=jsonb_set(details_json, '{implementationChecksum}', to_jsonb(?::text))",
            "9".repeat(64));
        tx.executeWithoutResult(status -> {
            repository.projectLatestPublished(command);
            assertThat(repository.promoteServing(command).outcomeCode()).isEqualTo("SERVING_NOT_READY");
            assertThat(repository.findProjectionForPreview("tenant", model).orElseThrow().servingRef()).isNull();
        });
    }

    @Test void withdrawnOrDifferentTargetEvidenceCannotPromoteData() {
        jdbc.update("update modeling_model_lifecycle_event set status='ROLLED_BACK'");
        tx.executeWithoutResult(status -> {
            repository.projectLatestPublished(command);
            assertThat(repository.promoteServing(command).outcomeCode()).isEqualTo("SERVING_NOT_READY");
        });
        jdbc.update("update modeling_model_lifecycle_event set status='PUBLISHED', details_json=jsonb_set(details_json, '{environment}', '\"test\"'::jsonb)");
        tx.executeWithoutResult(status ->
            assertThat(repository.promoteServing(command).outcomeCode()).isEqualTo("SERVING_NOT_READY"));
    }

    @Test void theExistingPublishingPathStillUsesTheSamePhysicalProof() {
        jdbc.update("update modeling_model_release_candidate set status='PUBLISHING', version=10");
        jdbc.update("update modeling_model_release_candidate_entry set status='PUBLISHING'");
        jdbc.update("delete from modeling_model_lifecycle_event");
        tx.executeWithoutResult(status -> {
            repository.projectLatestPublished(command);
            assertThat(repository.promoteServing(command).servingChanged()).isTrue();
        });
    }
}
