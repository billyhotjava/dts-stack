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
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.InputSnapshot;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationAvailabilityPinRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogMaterializationSourceAvailabilityPort;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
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
        ReflectionTestUtils.setField(service, "deployments", mock(PlanExecutionDeploymentRepository.class));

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
    void partialPlanReadsAViewsSourceAndOnlyRequiresAReceiptForTheExternalTable() throws Exception {
        var hash = "e".repeat(64);
        UUID plan = UUID.randomUUID(), binding = UUID.randomUUID(), source = UUID.randomUUID();
        var writer = entry("summary","table","select * from {{ ref('detail') }} join {{ ref('history') }} using (id)",hash);
        var unrelated = entry("unrelated","table","select 1 as id",hash);
        var detail = entry("detail","view","select * from {{ source('public', 'events') }}",hash);
        var viewPin = new OperationalModelDependencies.Pin(detail.modelSpecId(),1,hash,1,hash,detail.dbtUniqueId());
        var tablePin = new OperationalModelDependencies.Pin(UUID.randomUUID(),1,hash,1,hash,"model.quality.history");
        var declared = new ObjectMapper().writeValueAsString(List.of(viewPin, tablePin).stream()
            .map(pin -> Map.of("modelSpecId",pin.modelSpecId(),"revision",pin.modelRevision(),"checksum",pin.modelChecksum(),
                "implementationRevision",pin.implementationRevision(),"implementationChecksum",pin.implementationChecksum(),
                "dbtUniqueId",pin.dbtUniqueId())).toList());
        var physical = new FrozenDbtView.Inputs("PHYSICAL_ASSET","[{\"sourceBindingId\":\""+source+"\",\"resolvedVersion\":\"v1\"}]","[]");
        FrozenDbtView.write(project,List.of(FrozenDbtView.from(viewPin,List.of(writer.modelSpecId()),detail,physical)));
        var root = new com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.InputSnapshot(
            "tenant",plan,writer.modelSpecId(),1,hash,"UPSTREAM_MODEL",declared,"[]",1,hash,writer.dbtUniqueId());
        var scope = new Scope(plan,binding,1,"dev","postgres-primary",hash,hash,hash,List.of(writer,unrelated),List.of(root));
        var service = new ModelRunPlanService(mock(ModelRunPlanRepository.class),mock(ModelSpecPlanWriteAccessPort.class),
            mock(ReleaseDutyResolver.class),mock(ModelSpecSourceValidationPort.class),mock(ModelRunInputFactsClient.class),
            mock(ModelRunPlanEstimator.class),new ModelMaterializationProperties(),new ObjectMapper());
        ReflectionTestUtils.setField(service,"viewAccess",mock(ModelingSourceScopeGuard.class));
        var full = service.withInputViews("tenant",scope,project);
        var selected = ModelRunSelection.resolve(full,List.of(writer.modelSpecId()),false,Set.of());
        List<OperationalModelDependencies.Pin> upstreams = ReflectionTestUtils.invokeMethod(service,"subsetUpstreams",full,selected,project);
        Map<UUID,String> required = ReflectionTestUtils.invokeMethod(service,"requiredSources",selected.scope(),Map.of());
        assertThat(upstreams).containsExactly(tablePin);
        assertThat(required).containsExactlyEntriesOf(Map.of(source,"v1"));
        assertThat(ModelRunSelection.resolve(full,List.of(unrelated.modelSpecId()),false,Set.of()).scope().inputs()).isEmpty();
    }

    @Test
    void onlyRejectsNewPlansThatConsumeTheChangedView() throws Exception {
        var checksum = "e".repeat(64);
        UUID binding = UUID.randomUUID();
        UUID plan = UUID.randomUUID();
        var writer = entry("summary", "table", "select * from {{ ref('detail') }}", checksum);
        var child = entry("board", "table", "select * from {{ ref('summary') }}", checksum);
        var grandchild = entry("annual", "table", "select * from {{ ref('board') }}", checksum);
        var independent = entry("unrelated", "table", "select 1 as amount", checksum);
        var view = entry("detail", "view", "select 2 as amount", checksum);
        var member = new PlanningViewMember(view.modelSpecId(), "detail", "detail", 1, checksum, 1, checksum, "artifact");
        var leaf = new PlanningViewMember(UUID.randomUUID(), "leaf", "leaf", 1, checksum, 1, checksum, "leaf-sql");
        var input = new OperationalModelDependencies.Pin(view.modelSpecId(), 1, checksum, 1, checksum, view.dbtUniqueId());
        FrozenDbtView.write(project, List.of(FrozenDbtView.from(input, List.of(writer.modelSpecId()), view)));

        var projects = mock(DbtScopedProjectService.class);
        when(projects.verifyCandidateProject(checksum)).thenReturn(project);
        var plans = mock(ModelRunPlanRepository.class);
        when(plans.scope("t", plan, binding)).thenReturn(new Scope(plan, binding, 1, "dev", "postgres-primary",
            checksum, checksum, checksum, List.of(writer, child, grandchild, independent), List.of()));
        var deployments = mock(PlanExecutionDeploymentRepository.class);
        when(deployments.bindingViews("t", binding)).thenReturn(List.of(member, leaf));
        var verified = new PlanExecutionDeploymentRepository.StructureBuildBinding(UUID.randomUUID(), UUID.randomUUID(), view.modelSpecId(),
            1, checksum, UUID.randomUUID(), 1, checksum, view.dbtUniqueId(), "detail", "artifact", "deps");
        when(deployments.loadVerifiedViewScope("t", plan, "dev", "postgres-primary")).thenReturn(List.of(verified));
        var access = mock(ModelSpecPlanWriteAccessPort.class);
        var duties = mock(ReleaseDutyResolver.class);
        when(access.canMaintain("t", plan, "operator")).thenReturn(true);
        when(duties.currentDuties()).thenReturn(Set.of(DeliveryActorRole.RELEASE_OPERATOR));
        var service = new ModelRunPlanService(plans, access, duties, mock(ModelSpecSourceValidationPort.class),
            mock(ModelRunInputFactsClient.class), mock(ModelRunPlanEstimator.class), new ModelMaterializationProperties(),
            new ObjectMapper().findAndRegisterModules());
        ReflectionTestUtils.setField(service, "scopedProjects", projects);
        ReflectionTestUtils.setField(service, "deployments", deployments);
        ReflectionTestUtils.setField(service, "viewAccess", mock(ModelingSourceScopeGuard.class));
        ReflectionTestUtils.setField(service, "upstreamData", mock(ModelUpstreamDataPlanner.class));

        var options = service.options("t", "operator", plan, binding, List.of(writer.modelSpecId()), false);
        assertThat(options.taskModelCount()).isEqualTo(6);
        assertThat(options.taskViews()).extracting(ModelRunPlanService.ModelOption::modelSpecId).containsExactly(view.modelSpecId(), leaf.modelSpecId());
        assertThat(options.inputViewIds()).containsExactly(view.modelSpecId());

        assertThat(service.options("t", "operator", plan, binding, List.of(grandchild.modelSpecId()), false).inputViewIds()).isEmpty();
        var downstream = service.options("t", "operator", plan, binding, List.of(writer.modelSpecId()), true);
        assertThat(downstream.models()).extracting(ModelRunPlanService.ModelOption::modelSpecId)
            .containsExactly(writer.modelSpecId(), child.modelSpecId(), grandchild.modelSpecId());
        assertThat(downstream.inputViewIds()).containsExactly(view.modelSpecId());

        var upgraded = new PlanExecutionDeploymentRepository.StructureBuildBinding(UUID.randomUUID(), UUID.randomUUID(), view.modelSpecId(),
            2, "new-model", verified.implementationId(), 2, "new-impl", view.dbtUniqueId(), "detail", "new-sql", "deps");
        when(deployments.loadVerifiedViewScope("t", plan, "dev", "postgres-primary")).thenReturn(List.of(upgraded));
        var all = new Request(1, Mode.INITIALIZE, List.of(), null, new Budget(100, 100, BigDecimal.TEN, 30, 1));
        assertThatThrownBy(() -> service.create("t", "operator", plan, binding, "all", all))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("detail");
        assertThatThrownBy(() -> service.options("t", "operator", plan, binding, List.of(writer.modelSpecId()), false))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("detail");
        assertThatThrownBy(() -> service.options("t", "operator", plan, binding, List.of(grandchild.modelSpecId()), false))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("上游表依赖已变更的视图");
        assertThatThrownBy(() -> service.options("t", "operator", plan, binding, List.of(writer.modelSpecId()), true))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("detail");
        assertThat(service.options("t", "operator", plan, binding, List.of(independent.modelSpecId()), false).inputViewIds()).isEmpty();

        // The plan was admitted before the rebuild. A new submission revalidates; a consumed plan keeps its pins.
        var now = Instant.now();
        var unsigned = new View(UUID.randomUUID(), plan, binding, 1, "dev", "postgres-primary", null, checksum, checksum, checksum, null,
            all, List.of(), List.of(), List.of(), now, now.plusSeconds(300), null);
        var json = new ObjectMapper().findAndRegisterModules();
        com.fasterxml.jackson.databind.node.ObjectNode document = json.valueToTree(unsigned);
        document.remove(List.of("checksum", "consumedRunGroupId"));
        String digest = com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum.compute(document);
        document.put("checksum", digest);
        when(plans.find("t", plan, unsigned.id())).thenReturn(Optional.of(json.treeToValue(document, View.class)));
        assertThatThrownBy(() -> service.requireCurrent("t", "operator", plan, unsigned.id(), digest))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("detail");
        UUID group = UUID.randomUUID();
        document.put("consumedRunGroupId", group.toString());
        when(plans.find("t", plan, unsigned.id())).thenReturn(Optional.of(json.treeToValue(document, View.class)));
        assertThat(service.requireCurrent("t", "operator", plan, unsigned.id(), digest).consumedRunGroupId()).isEqualTo(group);

        var switched = new PlanExecutionDeploymentRepository.StructureBuildBinding(UUID.randomUUID(), UUID.randomUUID(), independent.modelSpecId(),
            2, "new", UUID.randomUUID(), 2, "new", independent.dbtUniqueId(), "unrelated", "new", "deps");
        when(deployments.loadVerifiedViewScope("t", plan, "dev", "postgres-primary")).thenReturn(List.of(switched, verified));
        assertThatThrownBy(() -> service.options("t", "operator", plan, binding, List.of(independent.modelSpecId()), false))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("写入表已构建为视图");
        // The latest physical build was a view, but the draft was changed back to table without a new build.
        when(deployments.loadVerifiedViewScope("t", plan, "dev", "postgres-primary")).thenReturn(List.of(verified));
        when(deployments.structureWriterIds("t", binding)).thenReturn(Set.of(writer.modelSpecId()));
        assertThatThrownBy(() -> service.options("t", "operator", plan, binding))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("summary").hasMessageContaining("已核验的表结构");
        assertThatThrownBy(() -> service.options("t", "operator", plan, binding, List.of(grandchild.modelSpecId()), false))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("summary").hasMessageContaining("已核验的表结构");
        assertThat(service.options("t", "operator", plan, binding, List.of(independent.modelSpecId()), false).inputViewIds()).isEmpty();
        when(projects.verifyCandidateProject(checksum)).thenThrow(new DbtScopedProjectService.ScopedProjectException(
            "MATERIALIZATION_BUNDLE_MISSING", "missing"));
        assertThatThrownBy(() -> service.options("t", "operator", plan, binding))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("重新同步或部署")
            .hasCauseInstanceOf(DbtScopedProjectService.ScopedProjectException.class);
    }

    private static CandidateArtifactEntry entry(String selector, String materialization, String sql, String checksum) {
        var file = new CandidateArtifact("models/" + selector + ".sql", ModelRunPlanSqlCompiler.sha256(sql), sql, "MODEL", materialization);
        return new CandidateArtifactEntry(UUID.randomUUID(), 1, checksum, 1, checksum, "model.quality." + selector, List.of(file));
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
        ReflectionTestUtils.setField(service, "deployments", mock(PlanExecutionDeploymentRepository.class));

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

    @org.junit.jupiter.api.Nested
    class FixedGeneratedSources {
        private final String hash = "c".repeat(64);
        private final UUID plan = UUID.randomUUID(), binding = UUID.randomUUID(), group = UUID.randomUUID();
        private final UUID importedId = UUID.randomUUID(), directId = UUID.randomUUID();
        private final ModelMaterializationSourceSnapshotRepository snapshots = mock(ModelMaterializationSourceSnapshotRepository.class);
        private final ModelSpecSourceValidationPort catalog = mock(ModelSpecSourceValidationPort.class);
        private final ModelRunPlanService planner = new ModelRunPlanService(mock(ModelRunPlanRepository.class),
            mock(ModelSpecPlanWriteAccessPort.class), mock(ReleaseDutyResolver.class), catalog, mock(ModelRunInputFactsClient.class),
            mock(ModelRunPlanEstimator.class), new ModelMaterializationProperties(), new ObjectMapper());
        private final ModelMaterializationSourceAvailabilityGuard execution = new ModelMaterializationSourceAvailabilityGuard(
            snapshots, catalog, mock(CatalogMaterializationSourceAvailabilityPort.class),
            mock(ModelMaterializationAvailabilityPinRepository.class), new ObjectMapper());

        private final CandidateArtifactEntry direct = entry("detail", "table", "select * from {{ source('public','events') }}", hash);
        private final String generatedInputs = "[{\"generatorType\":\"SQL\"}]";

        @Test
        void fullAndPartialRunsUseTheSameActualSourcesAsTheirPlans() {
            var alias = new ImportedDbtSourceDefinitions.Definition("legacy", "labels", importedId);
            String yaml = ImportedDbtSourceDefinitions.storedContent(alias);
            var root = entry("labels", "table", "select * from {{ source('legacy','labels') }}", hash);
            var imported = new CandidateArtifactEntry(root.modelSpecId(), 1, hash, 1, hash, root.dbtUniqueId(), List.of(
                root.artifacts().getFirst(), new CandidateArtifact(ImportedDbtSourceDefinitions.path(alias),
                    ModelRunPlanSqlCompiler.sha256(yaml), yaml, "SOURCE", null)));
            String legacy = "{\"sourceBindingId\":\"invalid\"},{\"resolvedVersion\":\"stale\"},"
                + "{\"ref\":\"public.orphan\",\"sourceBindingId\":\"" + UUID.randomUUID() + "\",\"resolvedVersion\":\"old\"},";
            var importedRoot = snapshot(imported, "GENERATED", generatedInputs, "[" + legacy + pin(importedId, "v2") + "]");
            String unrelatedImport = "{\"ref\":\"public.labels\",\"sourceBindingId\":\"" + importedId + "\",\"resolvedVersion\":\"old\"}";
            var directRoot = snapshot(direct, "GENERATED", generatedInputs, "[" + legacy + unrelatedImport + "," + pin(directId, "v3") + "]");
            allow(importedId, "v2", "public.labels");
            allow(directId, "v3", "public.events");
            var full = scope(List.of(imported, direct), List.of(importedRoot, directRoot));
            for (var requested : List.of(List.<UUID>of(), List.of(direct.modelSpecId()))) {
                var selected = ModelRunSelection.resolve(full, requested, false, Set.of()).scope();
                var approved = planned(selected);
                assertThat(approved).isEqualTo(requested.isEmpty() ? Map.of(importedId, "v2", directId, "v3") : Map.of(directId, "v3"));
                assertThat(dispatched(selected, approved)).containsExactlyInAnyOrderElementsOf(approved.keySet());
            }
            var missingImport = scope(List.of(imported), List.of(snapshot(imported, "GENERATED", generatedInputs, "[]")));
            assertThatThrownBy(() -> planned(missingImport)).isInstanceOf(ModelSpecException.class).hasMessageContaining("导入来源");
            assertThatThrownBy(() -> dispatched(missingImport, Map.of(importedId, "v2")))
                .isInstanceOf(ModelReleaseCandidateException.class).hasMessageContaining("导入来源");
            assertThatThrownBy(() -> dispatched(full, Map.of(importedId, "v2", directId, "v1")))
                .isInstanceOf(ModelReleaseCandidateException.class).hasMessageContaining("已确认计划");
            when(catalog.isCurrentBindingForExecution("tenant", plan, directId, "v3")).thenReturn(false);
            assertThatThrownBy(() -> dispatched(full, Map.of(importedId, "v2", directId, "v3")))
                .isInstanceOf(ModelReleaseCandidateException.class);
        }

        @Test
        void directSqlReadsRequireAValidBindingAndVersionEvenWhenTheReferencesAreMissing() {
            String named = "{\"ref\":\"public.events\",\"sourceBindingId\":\"" + directId + "\"";
            for (String refs : List.of("[]", "[{}]", "[{\"sourceBindingId\":\"legacy\"}]", "[{\"ref\":\"public.events\"}]",
                "[" + named + "}]", "[{\"ref\":\"public.unrelated\",\"sourceBindingId\":\"" + directId + "\",\"resolvedVersion\":\"v1\"}]")) {
                var fixed = scope(List.of(direct), List.of(snapshot(direct, "GENERATED", generatedInputs, refs)));
                assertThatThrownBy(() -> planned(fixed)).isInstanceOf(ModelSpecException.class);
                assertThatThrownBy(() -> dispatched(fixed, Map.of(directId, "v1"))).isInstanceOf(ModelReleaseCandidateException.class);
            }
            allow(directId, "v1", "public.events");
            allow(directId, "v2", "public.events");
            var conflicting = scope(List.of(direct), List.of(snapshot(direct, "GENERATED", generatedInputs,
                "[" + pin(directId, "v1") + "," + pin(directId, "v2") + "]")));
            assertThatThrownBy(() -> planned(conflicting)).isInstanceOf(ModelSpecException.class).hasMessageContaining("冲突");
            assertThatThrownBy(() -> dispatched(conflicting, Map.of(directId, "v1"))).isInstanceOf(ModelReleaseCandidateException.class)
                .hasMessageContaining("conflicting");
            var badPhysical = scope(List.of(direct), List.of(snapshot(direct, "PHYSICAL_ASSET",
                "[{\"sourceBindingId\":\"legacy\",\"resolvedVersion\":\"v1\"}]", "[]")));
            assertThatThrownBy(() -> planned(badPhysical)).isInstanceOf(ModelSpecException.class).hasMessageContaining("标识");
            assertThatThrownBy(() -> dispatched(badPhysical, Map.of())).isInstanceOf(ModelReleaseCandidateException.class);
        }

        @Test
        void deployedOdsBridgeNeedsNoCatalogPinFromHistoricalMetadata() {
            var root = entry("summary", "table", "select * from {{ ref('ods_events') }}", hash);
            var withBridge = new CandidateArtifactEntry(root.modelSpecId(), 1, hash, 1, hash, root.dbtUniqueId(), List.of(
                root.artifacts().getFirst(), OdsPhysicalReferenceBridge.renderArtifact("public", "ods_events")));
            var fixed = scope(List.of(withBridge), List.of(snapshot(withBridge, "GENERATED", generatedInputs,
                "[{\"sourceBindingId\":\"legacy\"}," + pin(directId, "orphan") + "]")));
            assertThat(planned(fixed)).isEmpty();
            assertThat(dispatched(fixed, Map.of())).isEmpty();
            org.mockito.Mockito.verifyNoInteractions(catalog);
        }

        private String pin(UUID id, String version) {
            return "{\"sourceBindingId\":\"" + id + "\",\"resolvedVersion\":\"" + version + "\"}";
        }

        private void allow(UUID id, String version, String reference) {
            var source = Optional.of(new ModelSpecContract.SourceRef(ModelSpecContract.SourceKind.TABLE, reference,
                ModelSpecContract.Layer.ODS, ModelSpecContract.SourceRole.PRIMARY, null, null, null, 0, id, version));
            when(catalog.resolveCurrentBindingForCompiler("tenant", plan, id, version)).thenReturn(source);
            when(catalog.isCurrentBindingForExecution("tenant", plan, id, version)).thenReturn(true);
            when(catalog.resolveCurrentBindingForExecutionCompiler("tenant", plan, id, version)).thenReturn(source);
        }

        private InputSnapshot snapshot(CandidateArtifactEntry entry, String mode, String inputs, String refs) {
            return new InputSnapshot("tenant", plan, entry.modelSpecId(), 1, hash, mode, inputs, refs, 1, hash, entry.dbtUniqueId());
        }

        private Scope scope(List<CandidateArtifactEntry> entries, List<InputSnapshot> inputs) {
            return new Scope(plan, binding, 1, "dev", "postgres-primary", hash, hash, hash, entries, inputs);
        }

        private Map<UUID, String> planned(Scope scope) {
            return ReflectionTestUtils.invokeMethod(planner, "requiredSources", scope, Map.of());
        }

        private List<UUID> dispatched(Scope scope, Map<UUID, String> approved) {
            when(snapshots.findOperationalInputs(group)).thenReturn(scope.inputs());
            return execution.pinnedOperationalInputs(group, List.of(), List.of(), scope.entries(), approved).sources().stream()
                .map(ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition::sourceBindingId).toList();
        }
    }
}
