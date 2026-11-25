package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository;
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
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Real PostgreSQL integration test reproducing the 1107 baseline FK chain
 * (materialization_dispatch -> dbt_runtime_profile_lease -> pipeline_run -> release_candidate_entry),
 * append-only triggers, check constraints, and partial unique indexes during ODS template migration.
 */
@Testcontainers
class OdsTemplateMigrationPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    private static final String TENANT = "default";

    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private OdsTemplateRepository templateRepository;
    private OdsTemplateMigrationService migrationService;

    private final UUID planId = UUID.randomUUID();
    private final UUID domainId = UUID.randomUUID();
    private final UUID dataSourceId = UUID.randomUUID();
    private final UUID odsModelId = UUID.randomUUID();
    private final UUID dwdModelId = UUID.randomUUID();
    private final UUID odsImplId = UUID.randomUUID();
    private final UUID dwdImplId = UUID.randomUUID();
    private final UUID candidateId = UUID.randomUUID();
    private final UUID odsCandidateEntryId = UUID.randomUUID();
    private final UUID dwdCandidateEntryId = UUID.randomUUID();
    private final UUID bindingId = UUID.randomUUID();
    private final UUID odsRunId = UUID.randomUUID();
    private final UUID dwdRunId = UUID.randomUUID();
    private final UUID leaseId = UUID.randomUUID();
    private final UUID dispatchId = UUID.randomUUID();
    private final UUID odsTargetId = UUID.randomUUID();
    private final UUID odsRebuildId = UUID.randomUUID();
    private final UUID dwdPubId = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(source);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        jdbc.execute("drop schema public cascade; create schema public");
        try (var fixture = getClass().getResourceAsStream("/modeling/model-delete-schema.sql")) {
            jdbc.execute(new String(fixture.readAllBytes(), StandardCharsets.UTF_8));
        }

        // Enrich with real 1107 columns, check constraints, and partial unique indexes BEFORE Liquibase runs.
        jdbc.execute("""
            create table modeling_data_domain(
                id uuid primary key,
                tenant_id text not null,
                code text not null
            );
            alter table modeling_warehouse_plan add column owner_department_id text default 'dept-fin';
            alter table modeling_model_spec
                add column domain_id uuid,
                add column model_type text default 'SOURCE',
                add column layer text default 'ODS',
                add column description text,
                add column grain_statement text,
                add column tags jsonb default '[]'::jsonb,
                add column fields jsonb default '[]'::jsonb,
                add column idempotency_key text default 'k',
                add column idempotency_request_hash text default repeat('b', 64),
                add column idempotency_response_snapshot jsonb default '{}'::jsonb,
                add column last_modified_by text,
                add column last_modified_date timestamptz default current_timestamp;
            alter table modeling_model_spec add constraint ck_model_spec_v2_identity check (
                contract_version = 2
                and status in ('DRAFT', 'DESIGNING', 'VALIDATING', 'READY_TO_PUBLISH', 'PUBLISHED', 'ARCHIVED')
                and (domain_id is not null or status = 'DRAFT')
            );
            create unique index uk_model_spec_v2_plan_name
                on modeling_model_spec (tenant_id, plan_id, lower(name))
                where contract_version = 2 and import_reset_id is null;

            alter table modeling_model_spec_revision add column snapshot_json jsonb default '{}'::jsonb;

            alter table modeling_model_implementation
                add column status text default 'ACTIVE',
                add column input_mode text default 'GENERATED',
                add column field_mappings_json jsonb default '[]'::jsonb,
                add column settings_json jsonb default '{}'::jsonb,
                add column last_modified_date timestamptz default current_timestamp;
            create unique index uk_modeling_model_implementation_dbt
                on modeling_model_implementation (tenant_id, project_key, dbt_unique_id)
                where dbt_unique_id is not null and import_reset_id is null;
            create or replace function modeling_implementation_input_payload_v2_valid(
                p_input_mode varchar,
                p_inputs jsonb,
                p_settings jsonb
            ) returns boolean language plpgsql immutable as $$
            begin
                if p_inputs is null or jsonb_typeof(p_inputs) <> 'array' or jsonb_array_length(p_inputs) = 0 then
                    return false;
                end if;
                if p_input_mode = 'GENERATED' then
                    return jsonb_array_length(p_inputs) = 1
                        and coalesce(p_inputs -> 0 ->> 'generatorType', '') in ('DBT', 'SCHEMA_ONLY', 'MANUAL_SQL');
                end if;
                if p_input_mode = 'UPSTREAM_MODEL' then
                    return coalesce(p_inputs -> 0 ->> 'modelSpecId', '') <> '';
                end if;
                return true;
            end;
            $$;
            alter table modeling_model_implementation add constraint ck_modeling_implementation_input_payload
                check (modeling_implementation_input_payload_v2_valid(input_mode, inputs_json, settings_json));

            alter table modeling_dbt_artifact
                add column revision int default 1,
                add column artifact_type text default 'SQL',
                add column path text,
                add column content text;

            alter table modeling_ods_target
                add column data_source_id uuid,
                add column database_name text,
                add column schema_name text,
                add column identifier text,
                add column object_id bigint,
                add column data_state text,
                add column confirmed_by text,
                add column confirmed_at timestamptz;
            """);

        // Run Liquibase changelog 20261122_01_modeling_ods_template.xml (creates template tables + updates ck_model_spec_v2_identity)
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var migration = new Liquibase(
                 "config/liquibase/changelog/20261122_01_modeling_ods_template.xml",
                 new ClassLoaderResourceAccessor(),
                 DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection))
             )) {
            migration.update(new Contexts(), new LabelExpression());
        }

        ObjectMapper mapper = new ObjectMapper();
        templateRepository = new OdsTemplateRepository(jdbc, mapper);
        OdsTemplateService templateService = new OdsTemplateService(templateRepository, mapper, TENANT);
        migrationService = new OdsTemplateMigrationService(jdbc, templateService, templateRepository, mapper, TENANT);
    }

    @Test
    void migrates1107OdsGraphWithoutBreakingFksAppendOnlyTriggersOrDownstreamHistoryAndAllowsSameNameReimport() {
        jdbc.update("insert into modeling_data_domain(id, tenant_id, code) values (?, ?, 'FIN')", domainId, TENANT);
        jdbc.update("insert into modeling_warehouse_plan(id, tenant_id, owner_department_id) values (?, ?, 'dept-fin')", planId, TENANT);

        // 1. Seed ODS model + DWD downstream model depending on ODS model
        jdbc.update(
            """
            insert into modeling_model_spec(
                id, tenant_id, plan_id, domain_id, status, model_type, layer, name, revision,
                description, tags, fields, depends_on
            ) values (
                ?, ?, ?, ?, 'PUBLISHED', 'SOURCE', 'ODS', 'ods_biz_budget', 2,
                '预算贴源表', '["finance"]'::jsonb,
                '[{"name":"budget_id","dataType":"varchar(64)","nullable":false,"primaryKey":true,"description":"预算主键"},{"name":"amount","dataType":"numeric(18,2)","nullable":true,"description":"金额"}]'::jsonb,
                '[]'::jsonb
            )
            """,
            odsModelId, TENANT, planId, domainId
        );
        jdbc.update(
            """
            insert into modeling_model_spec(
                id, tenant_id, plan_id, domain_id, status, model_type, layer, name, revision,
                description, depends_on
            ) values (
                ?, ?, ?, ?, 'PUBLISHED', 'DERIVED', 'DWD', 'dwd_biz_budget', 1,
                '预算明细表',
                jsonb_build_array(jsonb_build_object('modelSpecId', ?::text, 'revision', 2))
            )
            """,
            dwdModelId, TENANT, planId, domainId, odsModelId.toString()
        );
        jdbc.update(
            "insert into modeling_model_spec_revision(model_spec_id, tenant_id, revision, snapshot_json) values (?, ?, 2, '{}'::jsonb)",
            odsModelId, TENANT
        );
        jdbc.update(
            "insert into modeling_model_spec_revision(model_spec_id, tenant_id, revision, snapshot_json) values (?, ?, 1, '{}'::jsonb)",
            dwdModelId, TENANT
        );

        transaction.executeWithoutResult(tx -> {
            jdbc.update(
                """
                insert into modeling_model_implementation(
                    id, tenant_id, model_spec_id, implementation_revision, plan_id,
                    project_key, dbt_unique_id, status, input_mode, inputs_json, settings_json
                ) values (
                    ?, ?, ?, 1, ?, 'fin_pkg', 'model.fin_pkg.ods_biz_budget', 'ACTIVE', 'GENERATED',
                    '[{"generatorType":"SCHEMA_ONLY","config":{}}]'::jsonb,
                    '{"targetSchema":"public","targetPhysicalName":"ods_biz_budget"}'::jsonb
                )
                """,
                odsImplId, TENANT, odsModelId, planId
            );
            jdbc.update("insert into modeling_model_implementation_revision values (?, ?, 1)", TENANT, odsImplId);

            // Downstream DWD uses UPSTREAM_MODEL referencing ONLY the ODS model -> tests ck_modeling_implementation_input_payload!
            jdbc.update(
                """
                insert into modeling_model_implementation(
                    id, tenant_id, model_spec_id, implementation_revision, plan_id,
                    project_key, dbt_unique_id, status, input_mode, inputs_json, settings_json
                ) values (
                    ?, ?, ?, 1, ?, 'fin_pkg', 'model.fin_pkg.dwd_biz_budget', 'ACTIVE', 'UPSTREAM_MODEL',
                    jsonb_build_array(jsonb_build_object('modelSpecId', ?::text, 'alias', 'b')),
                    '{"targetSchema":"public","targetPhysicalName":"dwd_biz_budget","joins":[]}'::jsonb
                )
                """,
                dwdImplId, TENANT, dwdModelId, planId, odsModelId.toString()
            );
            jdbc.update("insert into modeling_model_implementation_revision values (?, ?, 1)", TENANT, dwdImplId);
        });

        // 2. Seed the exact 1107 FK chain + append-only rows that defeated physical deletion:
        // materialization_dispatch -> dbt_runtime_profile_lease -> pipeline_run -> release_candidate_entry
        jdbc.update("insert into modeling_model_release_candidate values (?, ?)", candidateId, TENANT);
        jdbc.update(
            "insert into modeling_model_release_candidate_entry values (?, ?, ?, ?, ?)",
            odsCandidateEntryId, TENANT, candidateId, odsModelId, odsImplId
        );
        jdbc.update(
            "insert into modeling_model_release_candidate_entry values (?, ?, ?, ?, ?)",
            dwdCandidateEntryId, TENANT, candidateId, dwdModelId, dwdImplId
        );
        jdbc.update(
            "insert into modeling_plan_execution_binding(id, tenant_id, dag_id) values (?, ?, 'dts_plan_fin')",
            bindingId, TENANT
        );
        jdbc.update(
            "insert into modeling_plan_execution_binding_entry values (?, ?, ?, ?, null, null)",
            TENANT, bindingId, odsModelId, odsImplId
        );
        jdbc.update(
            "insert into modeling_plan_execution_binding_entry values (?, ?, ?, ?, null, null)",
            TENANT, bindingId, dwdModelId, dwdImplId
        );
        jdbc.update(
            "insert into modeling_pipeline_run values (?, ?, ?, ?, ?, ?, 'SUCCEEDED', null)",
            odsRunId, TENANT, odsModelId, bindingId, odsCandidateEntryId, dispatchId
        );
        jdbc.update(
            "insert into modeling_pipeline_run values (?, ?, ?, ?, ?, ?, 'SUCCEEDED', null)",
            dwdRunId, TENANT, dwdModelId, bindingId, dwdCandidateEntryId, dispatchId
        );
        // Lease points to odsRunId while shared candidate dispatch points to lease!
        jdbc.update("insert into modeling_dbt_runtime_profile_lease values (?, ?)", leaseId, odsRunId);
        jdbc.update(
            "insert into modeling_materialization_dispatch values (?, ?, ?, ?, 'COMPLETED')",
            dispatchId, TENANT, candidateId, leaseId
        );
        jdbc.update("insert into modeling_materialization_source_pin values (?)", dispatchId);
        jdbc.update("insert into modeling_physical_relation_observation values (?, ?, ?, ?)", TENANT, odsModelId, bindingId, odsRunId);
        jdbc.update("insert into modeling_physical_relation_observation values (?, ?, ?, ?)", TENANT, dwdModelId, bindingId, dwdRunId);
        jdbc.update("insert into modeling_model_implementation_command_receipt values (?, ?)", TENANT, odsModelId);
        jdbc.update("insert into modeling_model_reclassification_command values (?, ?)", TENANT, odsModelId);
        jdbc.update("insert into modeling_model_release_candidate_command values (?, ?)", TENANT, candidateId);
        jdbc.update(
            "insert into modeling_dbt_artifact(tenant_id, model_spec_id, artifact_type, path, content) values (?, ?, 'SQL', 'models/dwd/dwd_biz_budget.sql', 'select * from {{ ref(''ods_biz_budget'') }}')",
            TENANT, dwdModelId
        );

        // 3. Seed ODS operational control tables & historical readiness confirmation
        jdbc.update(
            """
            insert into modeling_ods_target(
                id, tenant_id, model_spec_id, data_source_id, database_name, schema_name,
                identifier, object_id, data_state, confirmed_by, confirmed_at
            ) values (?, ?, ?, ?, 'biadmin', 'public', 'ods_biz_budget', 8801, 'READY_CONFIRMED', 'fin_owner', current_timestamp)
            """,
            odsTargetId, TENANT, odsModelId, dataSourceId
        );
        jdbc.update("insert into modeling_ods_ingestion_evidence values (?)", odsTargetId);
        jdbc.update("insert into modeling_ods_preparation(tenant_id, model_spec_id, state) values (?, ?, 'CONFIRMED')", TENANT, odsModelId);
        jdbc.update(
            "insert into modeling_ods_rebuild values (?, ?, ?, ?, 'COMPLETED')",
            odsRebuildId, TENANT, odsModelId, odsTargetId
        );
        jdbc.update("insert into modeling_ods_generation_fence values (?, ?, ?)", TENANT, odsModelId, odsRebuildId);
        jdbc.update("insert into modeling_build_wait values (?, ?)", TENANT, odsModelId);
        jdbc.update("insert into modeling_lineage_edge values (?, ?)", odsModelId, dwdModelId);
        jdbc.update("insert into modeling_model_definition_event values (?, ?, ?, ?, ?)", dwdPubId, TENANT, dwdModelId, dwdPubId, dwdPubId);
        jdbc.update("insert into modeling_model_definition_input values (?, ?, ?, ?, 2)", TENANT, dwdModelId, dwdPubId, odsModelId);

        // 4. Preview -> Execute -> Verify
        var preview = migrationService.preview(TENANT);
        assertThat(preview.canExecute()).isTrue();
        assertThat(preview.odsModelCount()).isEqualTo(1);
        assertThat(preview.confirmedHistoricalCount()).isEqualTo(1);

        var executeResult = transaction.execute(status -> migrationService.execute(TENANT, "upgrade-bot"));
        assertThat(executeResult).isNotNull();
        assertThat(executeResult.success()).isTrue();
        assertThat(executeResult.templatesCreated()).isEqualTo(1);
        assertThat(executeResult.readinessConfirmationsPreserved()).isEqualTo(1);
        assertThat(executeResult.odsModelsRetired()).isEqualTo(1);

        var verifyResult = migrationService.verify(TENANT);
        assertThat(verifyResult.passed()).as("verify findings: %s", verifyResult.findings()).isTrue();
        assertThat(verifyResult.remainingOdsModels()).isZero();
        assertThat(verifyResult.remainingOdsTargets()).isZero();
        assertThat(verifyResult.remainingOdsPreparations()).isZero();
        assertThat(verifyResult.remainingOdsRebuilds()).isZero();
        assertThat(verifyResult.danglingDownstreamRefs()).isZero();
        assertThat(verifyResult.migratedTemplateCount()).isEqualTo(1);
        assertThat(verifyResult.preservedReadinessConfirmations()).isEqualTo(1);

        // 5. Verify ODS model is retired in place while full run/release/observation history survives intact
        String odsStatus = jdbc.queryForObject("select status from modeling_model_spec where id = ?", String.class, odsModelId);
        UUID odsResetId = jdbc.queryForObject("select import_reset_id from modeling_model_spec where id = ?", UUID.class, odsModelId);
        assertThat(odsStatus).isEqualTo("RETIRED_TO_TEMPLATE");
        assertThat(odsResetId).isNotNull();
        assertThat(count("modeling_pipeline_run")).isEqualTo(2);
        assertThat(count("modeling_materialization_dispatch")).isEqualTo(1);
        assertThat(count("modeling_physical_relation_observation")).isEqualTo(2);
        assertThat(count("modeling_model_release_candidate_entry")).isEqualTo(2);
        assertThat(count("modeling_plan_execution_binding_entry")).isEqualTo(1); // DWD kept, ODS removed

        // 6. Verify template columns and readiness were persisted
        var migratedTemplate = templateRepository.findByCodeOrTableName(TENANT, "ods_biz_budget");
        assertThat(migratedTemplate).isPresent();
        assertThat(migratedTemplate.orElseThrow().view().columns()).hasSize(2);
        assertThat(migratedTemplate.orElseThrow().view().ownerDept()).isEqualTo("dept-fin");

        // 7. Verify same name and dbt_unique_id are released for re-import without unique constraint violation
        UUID reimportedId = UUID.randomUUID();
        UUID reimportedImplId = UUID.randomUUID();
        transaction.executeWithoutResult(tx -> {
            jdbc.update(
                "insert into modeling_model_spec(id, tenant_id, plan_id, domain_id, status, model_type, layer, name, revision) values (?, ?, ?, ?, 'DRAFT', 'DERIVED', 'DWD', 'ods_biz_budget', 1)",
                reimportedId, TENANT, planId, domainId
            );
            jdbc.update(
                """
                insert into modeling_model_implementation(
                    id, tenant_id, model_spec_id, implementation_revision, plan_id,
                    project_key, dbt_unique_id, status, input_mode, inputs_json
                ) values (?, ?, ?, 1, ?, 'fin_pkg', 'model.fin_pkg.ods_biz_budget', 'ACTIVE', 'GENERATED', '[{"generatorType":"DBT","config":{}}]'::jsonb)
                """,
                reimportedImplId, TENANT, reimportedId, planId
            );
            jdbc.update("insert into modeling_model_implementation_revision values (?, ?, 1)", TENANT, reimportedImplId);
        });

        // 8. Second idempotent execute() leaves DWD binding and all non-ODS records untouched
        var secondExecute = transaction.execute(status -> migrationService.execute(TENANT, "upgrade-bot"));
        assertThat(secondExecute).isNotNull();
        assertThat(secondExecute.success()).isTrue();
        assertThat(secondExecute.odsModelsRemoved()).isZero();
        assertThat(count("modeling_plan_execution_binding_entry")).isEqualTo(1);
    }

    private int count(String table) {
        Integer val = jdbc.queryForObject("select count(*) from " + table, Integer.class);
        return val == null ? 0 : val;
    }
}
