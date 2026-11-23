package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository.Scope;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Budget;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.DateRange;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.InputFact;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Mode;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.SourceBatch;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class ModelRunPlanOdsInputTest {

    @TempDir
    Path project;

    @Test
    void exposesFrozenOdsRefAndExecutesWithTheSelectedBatch() throws Exception {
        String tenant = "default";
        String actor = "operator";
        UUID plan = UUID.randomUUID();
        UUID binding = UUID.randomUUID();
        UUID model = UUID.randomUUID();
        String checksum = "a".repeat(64);
        String ref = "ods_finance_budget";
        Path bridge = project.resolve(OdsPhysicalReferenceBridge.bridgePath(ref));
        Files.createDirectories(bridge.getParent());
        Files.writeString(bridge, OdsPhysicalReferenceBridge.renderSql("public", ref));

        var projects = mock(DbtScopedProjectService.class);
        when(projects.verifyCandidateProject(checksum)).thenReturn(project);
        var plans = mock(ModelRunPlanRepository.class);
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        var duties = mock(ReleaseDutyResolver.class);
        var facts = mock(ModelRunInputFactsClient.class);
        var estimator = mock(ModelRunPlanEstimator.class);
        var json = new ObjectMapper().findAndRegisterModules();
        when(access.canMaintain(tenant, plan, actor)).thenReturn(true);
        when(duties.currentDuties()).thenReturn(Set.of(DeliveryActorRole.RELEASE_OPERATOR));
        when(plans.scope(tenant, plan, binding)).thenReturn(
            new Scope(plan, binding, 1, "dev", "postgres-primary", checksum, checksum, checksum, List.of(), List.of()));
        var service = new ModelRunPlanService(plans, access, duties, mock(ModelSpecSourceValidationPort.class),
            facts, estimator, new ModelMaterializationProperties(), json);
        ReflectionTestUtils.setField(service, "scopedProjects", projects);

        var options = service.options(tenant, actor, plan, binding);
        assertThat(options.sources()).singleElement().satisfies(option ->
            assertThat(option.reference()).isEqualTo("public." + ref));
        var option = options.sources().getFirst();
        var fact = new InputFact(option.sourceBindingId(), option.resolvedVersion(), 60, 221, "batch-221", 29,
            "public", ref, UUID.randomUUID().toString(), null, Instant.EPOCH);
        var snapshot = new InputFact(option.sourceBindingId(), option.resolvedVersion(), 0, 0,
            "table-snapshot:v1:" + "e".repeat(32), 45, "public", ref, fact.dataSourceId(), null, Instant.EPOCH,
            ModelRunPlanContract.InputCoverage.UNSPECIFIED, 99L, ModelRunPlanContract.InputScope.TABLE_SNAPSHOT, "f".repeat(32));
        when(estimator.inspectTableSnapshot(eq(option.sourceBindingId()), eq(option.resolvedVersion()), eq("public." + ref), any()))
            .thenReturn(snapshot);
        assertThat(service.selectTableSnapshot(tenant, actor, plan, binding, option.sourceBindingId())).isEqualTo(snapshot);
        when(facts.latest(eq(option.sourceBindingId()), eq(option.resolvedVersion()), eq(60L), any())).thenReturn(fact);
        assertThat(service.selectBatch(tenant, actor, plan, binding, option.sourceBindingId(), 60)).isEqualTo(fact);
        when(facts.latest(eq(option.sourceBindingId()), eq(option.resolvedVersion()), eq(61L), any())).thenReturn(
            new InputFact(option.sourceBindingId(), option.resolvedVersion(), 61, 222, "batch-222", 29,
                "another_schema", ref, fact.dataSourceId(), null, Instant.EPOCH));
        assertThatThrownBy(() -> service.selectBatch(tenant, actor, plan, binding, option.sourceBindingId(), 61))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("落地表");

        var targetSources = mock(ModelExecutionTargetSourceFence.class);
        var dataSourceId = UUID.fromString(fact.dataSourceId());
        when(targetSources.targetDataSourceId()).thenReturn(Optional.of(dataSourceId));
        when(facts.committedBatches(eq(dataSourceId), eq("dev"), eq(List.of(
            new ModelRunInputFactsClient.BatchSource(option.sourceBindingId(), option.resolvedVersion(), option.reference())))))
            .thenReturn(Map.of(option.sourceBindingId(), List.of(fact)));
        ReflectionTestUtils.setField(service, "targetSources", targetSources);
        assertThat(service.optionsWithBatches(tenant, actor, plan, binding, List.of(), false).sources())
            .singleElement().satisfies(source -> assertThat(source.batches()).containsExactly(fact));

        var request = new Request(1, Mode.TRIAL,
            List.of(new SourceBatch(fact.sourceBindingId(), fact.resolvedVersion(), fact.taskId(), fact.batchId(), fact.executionId(), null)),
            new DateRange("event_date", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1)),
            new Budget(100, 100, BigDecimal.valueOf(100), 30, 1));
        var value = new View(UUID.randomUUID(), plan, binding, 1, "dev", "postgres-primary", null, checksum, checksum,
            checksum, checksum, request, List.of(fact), List.of(), List.of(), Instant.EPOCH, Instant.EPOCH.plusSeconds(300), null);
        var aliases = service.aliases(tenant, plan, value);
        assertThat(aliases.odsRefs()).containsOnlyKeys(ref);
        String sql = "select event_date from {{ ref('stg_fin__budget') }}";
        String stage = "{{ config(materialized='view') }}\nselect event_date from {{ ref('" + ref + "') }}";
        var entry = new CandidateArtifactEntry(model, 1, checksum, 1, checksum, "model.finance.budget",
            List.of(new CandidateArtifact("models/budget.sql", ModelRunPlanSqlCompiler.sha256(sql), sql, "MODEL", "table"),
                new CandidateArtifact("models/stg_fin__budget.sql", ModelRunPlanSqlCompiler.sha256(stage), stage, "STG", "view")));
        var artifacts = ModelRunPlanArtifacts.attach(List.of(entry), value, aliases.sources(), aliases.odsRefs(),
            json, tenant, UUID.randomUUID()).getFirst().artifacts();
        assertThat(artifacts).anySatisfy(file -> {
            assertThat(file.path()).isEqualTo(OdsPhysicalReferenceBridge.bridgePath(ref));
            assertThat(file.content()).contains("{{ ref('" + ModelRunPlanArtifacts.inputName(fact) + "') }}");
        }).anySatisfy(file -> {
            assertThat(file.path()).isEqualTo("models/stg_fin__budget.sql");
            assertThat(file.materialization()).isEqualTo("ephemeral");
            assertThat(file.content()).containsPattern("(?s)materialized='view'.*materialized='ephemeral'.*select");
        }).anySatisfy(file -> {
            assertThat(file.path()).startsWith(".dts-runtime/trial/");
            assertThat(file.content()).contains("batch-221");
        });
    }

    @Test
    void reportsIncrementalSupportFromDeployedMaterializationAndQueryShape() throws Exception {
        String tenant = "default";
        String actor = "operator";
        UUID plan = UUID.randomUUID();
        UUID binding = UUID.randomUUID();
        UUID model = UUID.randomUUID();
        String checksum = "b".repeat(64);
        String ref = "ods_finance_budget";
        Path bridge = project.resolve(OdsPhysicalReferenceBridge.bridgePath(ref));
        Files.createDirectories(bridge.getParent());
        Files.writeString(bridge, OdsPhysicalReferenceBridge.renderSql("public", ref));

        var projects = mock(DbtScopedProjectService.class);
        when(projects.verifyCandidateProject(checksum)).thenReturn(project);
        var plans = mock(ModelRunPlanRepository.class);
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        var duties = mock(ReleaseDutyResolver.class);
        var facts = mock(ModelRunInputFactsClient.class);
        var estimator = mock(ModelRunPlanEstimator.class);
        var json = new ObjectMapper().findAndRegisterModules();
        when(access.canMaintain(tenant, plan, actor)).thenReturn(true);
        when(duties.currentDuties()).thenReturn(Set.of(DeliveryActorRole.RELEASE_OPERATOR));
        var service = new ModelRunPlanService(plans, access, duties, mock(ModelSpecSourceValidationPort.class),
            facts, estimator, new ModelMaterializationProperties(), json);
        ReflectionTestUtils.setField(service, "scopedProjects", projects);

        String tableSql = "{{ config(materialized='table') }}\nselect id from {{ ref('" + ref + "') }}";
        var tableEntry = new CandidateArtifactEntry(model, 1, checksum, 1, checksum, "model.finance.budget_table",
            List.of(new CandidateArtifact("models/budget_table.sql", ModelRunPlanSqlCompiler.sha256(tableSql), tableSql, "MODEL", "table")));
        when(plans.scope(tenant, plan, binding)).thenReturn(
            new Scope(plan, binding, 1, "dev", "postgres-primary", checksum, checksum, checksum, List.of(tableEntry), List.of()));
        when(plans.fixedSettings(tenant, plan, binding)).thenReturn(
            List.of(new ModelRunPlanRepository.FixedSettings(model, "DBT_MANAGED", "{}")));

        var tableOptions = service.options(tenant, actor, plan, binding);
        assertThat(tableOptions.incrementalSupported()).isFalse();
        assertThat(tableOptions.incrementalDisabledReason()).contains("增量模型及唯一键");

        String aggIncSql = "{{ config(materialized='incremental', unique_key='id') }}\nselect id, count(*) as cnt from {{ ref('" + ref + "') }} group by id";
        var aggIncEntry = new CandidateArtifactEntry(model, 1, checksum, 1, checksum, "model.finance.budget_agg",
            List.of(new CandidateArtifact("models/budget_agg.sql", ModelRunPlanSqlCompiler.sha256(aggIncSql), aggIncSql, "MODEL", "incremental")));
        when(plans.scope(tenant, plan, binding)).thenReturn(
            new Scope(plan, binding, 1, "dev", "postgres-primary", checksum, checksum, checksum, List.of(aggIncEntry), List.of()));
        var aggIncOptions = service.options(tenant, actor, plan, binding);
        assertThat(aggIncOptions.incrementalSupported()).isFalse();
        assertThat(aggIncOptions.incrementalDisabledReason()).contains("含聚合或跨行窗口");

        String cleanIncSql = "{{ config(materialized='incremental', unique_key='id') }}\nselect id from {{ ref('" + ref + "') }}";
        var cleanIncEntry = new CandidateArtifactEntry(model, 1, checksum, 1, checksum, "model.finance.budget_inc",
            List.of(new CandidateArtifact("models/budget_inc.sql", ModelRunPlanSqlCompiler.sha256(cleanIncSql), cleanIncSql, "MODEL", "incremental")));
        when(plans.scope(tenant, plan, binding)).thenReturn(
            new Scope(plan, binding, 1, "dev", "postgres-primary", checksum, checksum, checksum, List.of(cleanIncEntry), List.of()));
        var cleanIncOptions = service.options(tenant, actor, plan, binding);
        assertThat(cleanIncOptions.incrementalSupported()).isTrue();
        assertThat(cleanIncOptions.incrementalDisabledReason()).isNull();

        var targetSources = mock(ModelExecutionTargetSourceFence.class);
        UUID dataSourceId = UUID.randomUUID();
        when(targetSources.targetDataSourceId()).thenReturn(Optional.of(dataSourceId));
        when(facts.committedBatches(eq(dataSourceId), eq("dev"), any())).thenReturn(Map.of());
        ReflectionTestUtils.setField(service, "targetSources", targetSources);
        when(plans.scope(tenant, plan, binding)).thenReturn(
            new Scope(plan, binding, 1, "dev", "postgres-primary", checksum, checksum, checksum, List.of(tableEntry), List.of()));
        var batchedOptions = service.optionsWithBatches(tenant, actor, plan, binding, List.of(), false);
        assertThat(batchedOptions.incrementalSupported()).isFalse();
        assertThat(batchedOptions.incrementalDisabledReason()).contains("增量模型及唯一键");
    }
}
