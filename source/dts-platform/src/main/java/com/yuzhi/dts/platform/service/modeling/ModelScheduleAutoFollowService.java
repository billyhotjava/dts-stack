package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.DefinitionPublication;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.Deployment;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.DeploymentEntry;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.DeploymentTarget;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.LegacyPublication;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.PinnedArtifactRef;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.PlanningBinding;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.PublicationOrigin;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildBinding;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.StructureBuildPublication;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedProjectException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Automatically advances deployed plan execution bindings in the same environment when a model reaches a verified
 * physical build (including verified nodes in a partially failed structure batch), while archiving prior scopes so
 * in-flight operational runs finish on their original revision.
 */
@Service
public class ModelScheduleAutoFollowService {
    private static final Logger LOG = LoggerFactory.getLogger(ModelScheduleAutoFollowService.class);

    private final JdbcTemplate jdbc;
    private final ModelReleaseCandidateRepository candidates;
    private final PlanExecutionDeploymentRepository deployments;
    private final DbtScopedProjectService scopedProjects;
    private final GeneratedModelDependencyPins generatedDependencies;

    public ModelScheduleAutoFollowService(
        JdbcTemplate jdbc,
        ModelReleaseCandidateRepository candidates,
        PlanExecutionDeploymentRepository deployments,
        DbtScopedProjectService scopedProjects,
        GeneratedModelDependencyPins generatedDependencies
    ) {
        this.jdbc = jdbc;
        this.candidates = candidates;
        this.deployments = deployments;
        this.scopedProjects = scopedProjects;
        this.generatedDependencies = generatedDependencies;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int followVerifiedRunGroup(UUID runGroupId, String actorId, Instant now) {
        if (runGroupId == null) return 0;
        var built = jdbc.query("""
            select pr.release_candidate_entry_id, c.tenant_id, c.plan_id, c.environment, c.execution_target_key,
                   coalesce(c.last_modified_by,c.created_by) actor_id
              from modeling_pipeline_run pr join modeling_model_release_candidate c
                on c.tenant_id=pr.tenant_id and c.id=pr.release_candidate_id
             where pr.pipeline_run_group_id=? and pr.run_purpose='RELEASE_BUILD'
               and pr.status in ('DBT_SUCCEEDED','BUILT','PUBLISHED')
            """, (row, n) -> new BuildEvent(row.getObject(1, UUID.class), row.getString(2), row.getObject(3, UUID.class),
                row.getString(4), row.getString(5), row.getString(6)), runGroupId);
        if (built.isEmpty()) return 0;
        var event = built.getFirst();
        String tenant = event.tenant();
        UUID planId = event.planId();
        String environment = event.environment();
        String target = event.target();
        String effectiveActor = actorId == null || actorId.isBlank() ? event.actor() : actorId;
        if (effectiveActor == null || effectiveActor.isBlank()) effectiveActor = "system:structure-build";

        candidates.lockPlanForCandidate(tenant, planId);
        var entryIds = built.stream().map(BuildEvent::entryId).collect(Collectors.toSet());
        var verifiedWrites = deployments.loadVerifiedStructureScope(tenant, planId, environment, target).stream()
            .collect(Collectors.toMap(StructureBuildBinding::modelSpecId, row -> row));
        var writes = verifiedWrites.values().stream()
            .filter(row -> entryIds.contains(row.entryId())).collect(Collectors.toMap(StructureBuildBinding::modelSpecId, row -> row));
        var views = deployments.loadVerifiedViewScope(tenant, planId, environment, target);
        var changedIds = Stream.concat(writes.keySet().stream(), views.stream().filter(row -> entryIds.contains(row.entryId()))
            .map(StructureBuildBinding::modelSpecId)).toList();
        var bindings = loadMatchingBindingsForUpdate(tenant, planId, environment, target, changedIds);
        int switchedCount = 0;
        for (var task : bindings) {
            // After a failed switch, another member's build must also reconcile the previously missed update.
            if (switchBinding(task.binding(), task.hasFollowError() ? verifiedWrites : writes, views,
                task.hasFollowError(), effectiveActor, now)) switchedCount++;
        }
        return switchedCount;
    }

    private boolean switchBinding(
        BindingHeader binding,
        Map<UUID, StructureBuildBinding> verifiedByModel,
        List<StructureBuildBinding> verifiedViews,
        boolean hasFollowError,
        String actor,
        Instant now
    ) {
        List<SnapshotRow> currentRows = loadBindingSnapshotRows(binding.tenantId(), binding.planId(), binding.id());
        if (currentRows.isEmpty()) return false;

        var listedViews = deployments.bindingViews(binding.tenantId(), binding.id());
        var nextViews = PlanningViewMember.current(listedViews, verifiedViews);
        var writeIds = currentRows.stream().map(SnapshotRow::modelSpecId).collect(Collectors.toSet());
        if (nextViews.size() != listedViews.size() || verifiedViews.stream().anyMatch(view -> writeIds.contains(view.modelSpecId()))) {
            markViewConflict(binding, "任务中的表或视图已改变物化类型，或缺少已核验的视图结构，请重新同步或部署该任务");
            return false;
        }
        for (int index = 0; index < listedViews.size(); index++) {
            var current = listedViews.get(index);
            var next = nextViews.get(index);
            if (next.modelRevision() < current.modelRevision() || next.implementationRevision() < current.implementationRevision()) {
                markViewConflict(binding, "视图 " + current.name() + " 的已核验版本早于当前任务，请核对构建后重新同步或部署");
                return false;
            }
        }
        boolean viewsChanged = !nextViews.equals(listedViews);

        List<DeploymentEntry> updatedEntries = new ArrayList<>(currentRows.size());
        List<PinnedArtifactRef> pins = new ArrayList<>(currentRows.size());
        List<SwitchDelta> deltas = new ArrayList<>();

        for (SnapshotRow current : currentRows) {
            StructureBuildBinding next = verifiedByModel.get(current.modelSpecId());
            boolean changed = next != null && next.modelRevision() >= current.modelRevision()
                && next.implementationRevision() >= current.implementationRevision() && (
                    current.modelRevision() != next.modelRevision()
                    || !Objects.equals(current.modelChecksum(), next.modelChecksum())
                    || current.implementationRevision() != next.implementationRevision()
                    || !Objects.equals(current.implementationChecksum(), next.implementationChecksum())
                    || !"STRUCTURE_BUILD".equals(current.publicationKind())
                );
            if (changed) {
                if (currentRows.stream().anyMatch(other ->
                    !other.modelSpecId().equals(next.modelSpecId())
                    && other.targetIdentifier().equals(next.targetIdentifier()))) {
                    recordFollowError(binding, "MODEL_PLAN_AUTO_FOLLOW_FAILED", "MODEL_DEPLOYMENT_OUTPUT_CONFLICT");
                    LOG.warn("event=model_schedule_auto_follow_skipped_target_conflict binding={} target={}",
                        binding.id(), next.targetIdentifier());
                    return false;
                }
                updatedEntries.add(new DeploymentEntry(
                    next.modelSpecId(),
                    next.modelRevision(),
                    next.dbtUniqueId(),
                    next.targetIdentifier(),
                    next.artifactChecksum(),
                    next.dependencySnapshotChecksum(),
                    new StructureBuildPublication(
                        next.candidateId(),
                        next.modelChecksum(),
                        next.implementationId(),
                        next.implementationRevision(),
                        next.implementationChecksum()
                    )
                ));
                pins.add(new PinnedArtifactRef(
                    next.modelSpecId(),
                    next.modelRevision(),
                    next.modelChecksum(),
                    next.implementationRevision(),
                    next.implementationChecksum(),
                    next.dbtUniqueId()
                ));
                deltas.add(new SwitchDelta(
                    current.entryId(),
                    next.modelSpecId(),
                    current.modelRevision(),
                    next.modelRevision(),
                    current.implementationRevision(),
                    next.implementationRevision(),
                    next
                ));
            } else {
                updatedEntries.add(deployedEntry(current));
                pins.add(new PinnedArtifactRef(
                    current.modelSpecId(),
                    current.modelRevision(),
                    current.modelChecksum(),
                    current.implementationRevision(),
                    current.implementationChecksum(),
                    current.dbtUniqueId()
                ));
            }
        }

        if (deltas.isEmpty() && !viewsChanged && !hasFollowError) return false;
        if (runPreparing(binding)) {
            LOG.info("event=model_schedule_auto_follow_deferred_run_preparing binding={}", binding.id());
            return false;
        }

        long uniqueOutputs = Stream.concat(updatedEntries.stream().map(DeploymentEntry::targetIdentifier),
            nextViews.stream().map(PlanningViewMember::targetIdentifier)).distinct().count();
        if (uniqueOutputs != updatedEntries.size() + nextViews.size()) {
            markViewConflict(binding, "任务中的表和视图存在重名产出，请核对构建后重新同步或部署");
            return false;
        }
        updatedEntries.sort(Comparator.comparing(DeploymentEntry::modelSpecId));
        Map<UUID, UUID> candidateIds = new LinkedHashMap<>();
        for (var entry : updatedEntries) {
            if (entry.origin() instanceof StructureBuildPublication publication) {
                candidateIds.put(entry.modelSpecId(), publication.id());
            }
        }
        DbtScopedProjectService.ScopedCandidateProject project;
        try {
            var artifacts = deployments.artifactsForPins(binding.tenantId(), binding.planId(), pins);
            try (var execution = ModelingSystemExecution.open(binding.tenantId(), binding.planId())) {
                project = generatedDependencies.prepareDeployment(binding.tenantId(), binding.planId(), binding.environment(),
                    binding.executionTargetKey(), artifacts, candidateIds, deployments, scopedProjects,
                    nextViews);
            }
            scopedProjects.retainDeploymentProject(project.bundleChecksum());
        } catch (PlanExecutionException failure) {
            if ("MODEL_PLAN_VIEW_DEPENDENCY_STALE".equals(failure.code())) {
                markViewConflict(binding, failure.getMessage());
            } else {
                recordFollowError(binding, "MODEL_PLAN_AUTO_FOLLOW_FAILED", failure.code());
                LOG.warn("event=model_schedule_auto_follow_skipped binding={} code={}", binding.id(), failure.code(), failure);
            }
            return false;
        } catch (ScopedProjectException | ModelSpecException failure) {
            String reason = failure instanceof ScopedProjectException ? "MODEL_DEPLOYMENT_BUNDLE_UNAVAILABLE" : "MODEL_DEPLOYMENT_CONFIGURATION_INVALID";
            recordFollowError(binding, "MODEL_PLAN_AUTO_FOLLOW_FAILED", reason);
            LOG.warn("event=model_schedule_auto_follow_skipped binding={} reason={}", binding.id(), failure.getMessage(), failure);
            return false;
        }
        String newScopeChecksum = PlanExecutionDeploymentRepository.computeScopeChecksum(
            project.bundleChecksum(), updatedEntries);

        if (newScopeChecksum.equals(binding.desiredScopeChecksum())) {
            clearFollowError(binding);
            return false;
        }

        archiveCurrentScope(binding, currentRows, now);
        // Advance desired_scope_checksum before mutating entries so archive rows stay visible to writer triggers.
        jdbc.update("""
            update modeling_plan_execution_binding
               set dependency_bundle_checksum = ?,
                   desired_scope_checksum = ?,
                   last_modified_by = ?,
                   last_modified_date = ?
             where tenant_id = ? and id = ?
            """,
            project.bundleChecksum(),
            newScopeChecksum,
            actor,
            Timestamp.from(now),
            binding.tenantId(),
            binding.id()
        );

        for (SwitchDelta delta : deltas) {
            StructureBuildBinding next = delta.next();
            jdbc.update("""
                update modeling_plan_execution_binding_entry
                   set published_release_id = null,
                       definition_publication_id = null,
                       structure_candidate_id = ?,
                       model_revision = ?,
                       model_checksum = ?,
                       implementation_id = ?,
                       implementation_revision = ?,
                       implementation_checksum = ?,
                       dbt_unique_id = ?,
                       target_identifier = ?,
                       artifact_checksum = ?,
                       dependency_snapshot_checksum = ?
                 where tenant_id = ? and binding_id = ? and id = ?
                """,
                next.candidateId(),
                next.modelRevision(),
                next.modelChecksum(),
                next.implementationId(),
                next.implementationRevision(),
                next.implementationChecksum(),
                next.dbtUniqueId(),
                next.targetIdentifier(),
                next.artifactChecksum(),
                next.dependencySnapshotChecksum(),
                binding.tenantId(),
                binding.id(),
                delta.entryId()
            );

            jdbc.update("""
                insert into modeling_execution_binding_switch_log (
                    id, tenant_id, binding_id, model_spec_id,
                    from_model_revision, to_model_revision,
                    from_implementation_revision, to_implementation_revision,
                    from_scope_checksum, to_scope_checksum,
                    trigger_candidate_id, switched_by, switched_at
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                UUID.randomUUID(),
                binding.tenantId(),
                binding.id(),
                delta.modelSpecId(),
                delta.fromModelRevision(),
                delta.toModelRevision(),
                delta.fromImplementationRevision(),
                delta.toImplementationRevision(),
                binding.desiredScopeChecksum(),
                newScopeChecksum,
                next.candidateId(),
                actor,
                Timestamp.from(now)
            );
        }

        if (viewsChanged) deployments.replaceBindingViews(binding.tenantId(), binding.id(), nextViews);
        clearFollowError(binding);
        advanceCompatiblePolicy(binding, currentRows, newScopeChecksum, project.bundleChecksum());
        return true;
    }

    private void markViewConflict(BindingHeader binding, String reason) {
        recordFollowError(binding, "MODEL_PLAN_VIEW_DEPENDENCY_STALE", reason);
        LOG.warn("event=model_schedule_view_scope_requires_deployment binding={} reason={}", binding.id(), reason);
    }

    private void recordFollowError(BindingHeader binding, String code, String reason) {
        jdbc.update("""
            update modeling_plan_execution_binding
               set last_error_code=?, last_error_message=left(?,2048)
             where tenant_id=? and id=? and (last_error_code is null or last_error_code in
                   ('MODEL_PLAN_VIEW_DEPENDENCY_STALE','MODEL_PLAN_AUTO_FOLLOW_FAILED'))
            """, code, reason, binding.tenantId(), binding.id());
    }

    private void clearFollowError(BindingHeader binding) {
        jdbc.update("""
            update modeling_plan_execution_binding set last_error_code=null, last_error_message=null
             where tenant_id=? and id=? and last_error_code in ('MODEL_PLAN_VIEW_DEPENDENCY_STALE','MODEL_PLAN_AUTO_FOLLOW_FAILED')
            """, binding.tenantId(), binding.id());
    }

    /** The caller authorized all members and holds the plan lock. A consumed run keeps the previous scope. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Deployment syncPlanningScope(DeploymentTarget target, PlanningBinding expected, List<DeploymentEntry> entries,
        String bundle, String actor, Instant now) {
        var headers = jdbc.query("""
            select version, desired_scope_checksum, dependency_bundle_checksum, activation_required
              from modeling_plan_execution_binding
             where tenant_id=? and plan_id=? and environment=? and execution_target_key=? and id=?
               and deployment_status='ACTIVE' and desired_deployment_checksum=deployed_checksum
             for update
            """, (row, n) -> new PlanningScopeHeader(new BindingHeader(expected.id(), target.tenantId(), target.planId(),
                target.environment(), target.executionTargetKey(), row.getInt("version"), row.getString("desired_scope_checksum"),
                row.getString("dependency_bundle_checksum")), row.getBoolean("activation_required")), target.tenantId(),
            target.planId(), target.environment(), target.executionTargetKey(), expected.id());
        if (headers.isEmpty()) throw planningScopeChanged();
        var locked = headers.getFirst();
        BindingHeader binding = locked.binding();
        if (binding.version() != expected.version() || !binding.desiredScopeChecksum().equals(expected.scopeChecksum())
            || binding.dependencyBundleChecksum() == null) throw planningScopeChanged();

        String scope = PlanExecutionDeploymentRepository.computeScopeChecksum(bundle, entries);
        boolean changed = !scope.equals(binding.desiredScopeChecksum());
        if (!changed && expected.planningDefault()) {
            // Explicit sync has already rebuilt and verified this same scope, including its dependencies.
            clearFollowError(binding);
            return new Deployment(binding.id(), expected.jobRevision(), scope, false);
        }
        if (runPreparing(binding)) {
            throw new PlanExecutionException("MODEL_PLANNING_SYNC_RUN_PREPARING",
                "该任务正在准备运行，请稍后刷新并同步", PlanExecutionException.Kind.CONFLICT);
        }

        List<SnapshotRow> previous = List.of();
        Set<UUID> keepModelSpecIds = Set.of();
        boolean removedOrRenamed = false;
        if (changed) {
            previous = loadBindingSnapshotRows(binding.tenantId(), binding.planId(), binding.id());
            var selected = entries.stream().collect(java.util.stream.Collectors.toMap(DeploymentEntry::modelSpecId, entry -> entry));
            var previousIds = Stream.concat(previous.stream().map(SnapshotRow::modelSpecId),
                deployments.storedBindingViews(target.tenantId(), binding.id()).stream().map(PlanningViewMember::modelSpecId)).collect(Collectors.toSet());
            if (!previousIds.equals(Set.copyOf(expected.modelIds())) || previous.stream().anyMatch(row -> {
                var next = selected.get(row.modelSpecId());
                if (next == null) return !expected.planningDefault();
                return row.modelRevision() > next.modelRevision()
                    || row.implementationRevision() > ((StructureBuildPublication) next.origin()).implementationRevision();
            })) throw planningScopeChanged();
            removedOrRenamed = previous.stream().anyMatch(row -> {
                var next = selected.get(row.modelSpecId());
                return next == null || !row.targetIdentifier().equals(next.targetIdentifier());
            });
            keepModelSpecIds = selected.keySet();
            archiveCurrentScope(binding, previous, now);
        }
        // Advance desired_scope_checksum before mutating entries so archive rows stay visible to writer triggers.
        jdbc.update("""
            update modeling_plan_execution_binding
               set planning_default=true, version=version+1, dependency_bundle_checksum=?, desired_scope_checksum=?,
                   last_modified_by=?, last_modified_date=?
             where tenant_id=? and id=?
            """, bundle, scope, actor, Timestamp.from(now), binding.tenantId(), binding.id());
        if (changed) {
            deployments.removeScopeEntriesNotIn(target.tenantId(), binding.id(), keepModelSpecIds);
            deployments.writeScopeEntries(target.tenantId(), binding.id(), entries, now, true);
            if (!locked.activationRequired() && deployments.outputActivationBlocked(target.tenantId(), target.planId(), binding.id())) {
                throw new PlanExecutionException("MODEL_TASK_OUTPUT_VERSION_ACTIVE",
                    "同步范围的产出已有启用或运行中的任务，请先暂停该任务并等待运行结束", PlanExecutionException.Kind.CONFLICT);
            }
            if (!removedOrRenamed) {
                advanceCompatiblePolicy(binding, previous, scope, bundle);
            }
        }
        clearFollowError(binding);
        return new Deployment(binding.id(), expected.jobRevision(), scope, false);
    }

    /** Retirement holds the plan and binding locks acquired by modeling_delete_models. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void retireMembers(String tenant, List<UUID> ids, String actor, ModelRunPlanService plans) {
        var removed = Set.copyOf(ids);
        var bindings = jdbc.query("""
            select b.id,b.tenant_id,b.plan_id,b.environment,b.execution_target_key,b.version,
                   b.desired_scope_checksum,b.dependency_bundle_checksum
              from modeling_plan_execution_binding b
             where b.tenant_id=? and exists(select 1 from modeling_execution_binding_member m
               where m.binding_id=b.id and m.model_spec_id=any(?::uuid[]))
             order by b.id for update
            """, (row,n) -> new BindingHeader(row.getObject(1,UUID.class),row.getString(2),row.getObject(3,UUID.class),
                row.getString(4),row.getString(5),row.getInt(6),row.getString(7),row.getString(8)),
            tenant,new SqlArrayValue("uuid",ids.toArray()));
        for (var binding : bindings) {
            var previous = loadBindingSnapshotRows(tenant,binding.planId(),binding.id());
            if (previous.size() != deployments.bindingModelDescriptors(tenant,binding.planId(),binding.id()).size()) {
                throw planningScopeChanged();
            }
            var kept = previous.stream().filter(row -> !removed.contains(row.modelSpecId()))
                .sorted(Comparator.comparing(SnapshotRow::modelSpecId)).toList();
            var views = deployments.bindingViews(tenant,binding.id()).stream()
                .filter(view -> !removed.contains(view.modelSpecId())).toList();
            archiveCurrentScope(binding,previous,Instant.now());
            jdbc.update("delete from modeling_plan_execution_binding_entry where tenant_id=? and binding_id=? and model_spec_id=any(?::uuid[])",
                tenant,binding.id(),new SqlArrayValue("uuid",ids.toArray()));
            jdbc.update("delete from modeling_plan_execution_binding_view where tenant_id=? and binding_id=? and model_spec_id=any(?::uuid[])",
                tenant,binding.id(),new SqlArrayValue("uuid",ids.toArray()));
            if (kept.isEmpty() && views.isEmpty()) {
                jdbc.update("""
                    insert into modeling_deleted_plan_dag(tenant_id,binding_id,dag_id)
                    select tenant_id,id,dag_id from modeling_plan_execution_binding where tenant_id=? and id=?
                    on conflict(dag_id) do nothing
                    """,tenant,binding.id());
                jdbc.update("""
                    update modeling_plan_execution_binding set deployment_status='DISABLED',planning_default=false,
                       activation_required=true,airflow_paused=true,version=version+1,run_policy=null,
                       last_modified_by=?,last_modified_date=current_timestamp where tenant_id=? and id=?
                    """,actor,tenant,binding.id());
                continue;
            }
            var pins = kept.stream().map(row -> new PinnedArtifactRef(row.modelSpecId(),row.modelRevision(),
                row.modelChecksum(),row.implementationRevision(),row.implementationChecksum(),row.dbtUniqueId())).toList();
            var entries = kept.stream().map(ModelScheduleAutoFollowService::deployedEntry).toList();
            Map<UUID,UUID> candidatesByModel = new LinkedHashMap<>();
            for (var entry : entries) {
                if (entry.origin() instanceof StructureBuildPublication publication)
                    candidatesByModel.put(entry.modelSpecId(),publication.id());
            }
            String bundle;
            try (var execution = ModelingSystemExecution.open(tenant,binding.planId())) {
                var artifacts = deployments.artifactsForPins(tenant,binding.planId(),pins);
                bundle = generatedDependencies.prepareDeployment(tenant,binding.planId(),binding.environment(),
                    binding.executionTargetKey(),artifacts,candidatesByModel,deployments,scopedProjects,views).bundleChecksum();
                scopedProjects.retainDeploymentProject(bundle);
            }
            String scope = PlanExecutionDeploymentRepository.computeScopeChecksum(bundle,entries);
            jdbc.update("""
                update modeling_plan_execution_binding set desired_scope_checksum=?,dependency_bundle_checksum=?,
                       version=version+1,last_modified_by=?,last_modified_date=current_timestamp where tenant_id=? and id=?
                """,scope,bundle,actor,tenant,binding.id());
            plans.narrowRetiredSchedulePolicy(tenant,binding.planId(),binding.id(),binding.desiredScopeChecksum(),
                binding.dependencyBundleChecksum(),scope,bundle);
        }
    }

    private boolean runPreparing(BindingHeader binding) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from modeling_pipeline_run r
             where r.tenant_id=? and r.execution_binding_id=? and r.run_purpose='OPERATIONAL_RUN'
               and r.operational_active_claim_key is not null and not exists (
                 select 1 from modeling_run_plan p where p.tenant_id=r.tenant_id and p.binding_id=r.execution_binding_id
                   and p.consumed_run_group_id=r.pipeline_run_group_id))
            """, Boolean.class, binding.tenantId(), binding.id()));
    }

    private void advanceCompatiblePolicy(BindingHeader binding, List<SnapshotRow> previous, String nextScope, String nextBundle) {
        List<SnapshotRow> current = loadBindingSnapshotRows(binding.tenantId(), binding.planId(), binding.id());
        if (previous.stream().anyMatch(row -> row.modelFields() == null)
            || !previous.stream().map(ModelScheduleAutoFollowService::scheduleSemantics).toList()
                .equals(current.stream().map(ModelScheduleAutoFollowService::scheduleSemantics).toList())) return;
        String approvedPolicy = """
            tenant_id=? and id=? and plan_id=? and run_policy ->> 'scopeChecksum'=? and run_policy ->> 'bundleChecksum'=?
            and run_policy ->> 'environment'=? and run_policy ->> 'targetKey'=? and run_policy ->> 'mode'='INCREMENTAL'
            """;
        Object[] approval = {binding.tenantId(), binding.id(), binding.planId(), binding.desiredScopeChecksum(),
            binding.dependencyBundleChecksum(), binding.environment(), binding.executionTargetKey()};
        if (!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from modeling_plan_execution_binding where "
            + approvedPolicy + ")", Boolean.class, approval))) return;
        try {
            if (!scopedProjects.sameScheduledProject(binding.dependencyBundleChecksum(), previous.stream()
                .map(ModelScheduleAutoFollowService::artifactIdentity).toList(), nextBundle, current.stream()
                .map(ModelScheduleAutoFollowService::artifactIdentity).toList())) return;
        } catch (ScopedProjectException missingEvidence) {
            // This affects only schedule reapproval. The verified deployable model scope still advances.
            LOG.warn("event=model_schedule_policy_reapproval_required binding={} reason={}", binding.id(), missingEvidence.code());
            return;
        }
        List<Object> parameters = new ArrayList<>(List.of(nextScope, nextBundle));
        parameters.addAll(List.of(approval));
        jdbc.update("""
            update modeling_plan_execution_binding
               set run_policy=run_policy || jsonb_build_object('scopeChecksum', cast(? as text), 'bundleChecksum', cast(? as text))
             where
            """ + approvedPolicy, parameters.toArray());
    }

    private static ScheduleSemantics scheduleSemantics(SnapshotRow row) {
        return new ScheduleSemantics(row.modelSpecId(), row.ownership(), row.materialization(), row.inputMode(), row.inputsJson(),
            row.fieldMappingsJson(), row.settingsJson(), row.sourceRefsJson(), row.projectKey(), row.dbtUniqueId(),
            row.targetIdentifier(), row.artifactChecksum(), row.dependencySnapshotChecksum(), row.modelFields());
    }

    private static CandidateArtifactEntry artifactIdentity(SnapshotRow row) {
        return new CandidateArtifactEntry(row.modelSpecId(), row.modelRevision(), row.modelChecksum(), row.implementationRevision(),
            row.implementationChecksum(), row.dbtUniqueId(), List.of());
    }

    private static PlanExecutionException planningScopeChanged() {
        return new PlanExecutionException("MODEL_PLANNING_SYNC_CHANGED", "默认任务或固定产出已变化，请刷新预览后确认", PlanExecutionException.Kind.CONFLICT);
    }

    private static DeploymentEntry deployedEntry(SnapshotRow current) {
        PublicationOrigin origin = switch (current.publicationKind()) {
            case "LEGACY_RELEASE" -> new LegacyPublication(current.publicationId());
            case "DEFINITION_PUBLICATION" -> new DefinitionPublication(
                current.publicationId(), current.modelChecksum(), current.implementationId(),
                current.implementationRevision(), current.implementationChecksum());
            default -> new StructureBuildPublication(
                current.publicationId(), current.modelChecksum(), current.implementationId(),
                current.implementationRevision(), current.implementationChecksum());
        };
        return new DeploymentEntry(
            current.modelSpecId(),
            current.modelRevision(),
            current.dbtUniqueId(),
            current.targetIdentifier(),
            current.artifactChecksum(),
            current.dependencySnapshotChecksum(),
            origin
        );
    }

    /** Bindings whose scheduled runs build from a frozen deployment bundle. */
    public List<UUID> bindingsWithDeploymentBundles() {
        return jdbc.queryForList("""
            select id from modeling_plan_execution_binding
             where dependency_bundle_checksum is not null
             order by id
            """, UUID.class);
    }

    /**
     * Moves a binding whose frozen bundle predates this platform's dbt macros onto a regenerated bundle. Only the
     * platform macros change; the deployed models stay, and the prior scope is archived as an auto-follow switch does.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean refreshPlatformMacros(UUID bindingId, String actor, Instant now) {
        var owners = jdbc.query("""
            select tenant_id, plan_id from modeling_plan_execution_binding where id = ?
            """, (row, n) -> Map.entry(row.getString("tenant_id"), row.getObject("plan_id", UUID.class)), bindingId);
        if (owners.isEmpty()) return false;
        candidates.lockPlanForCandidate(owners.getFirst().getKey(), owners.getFirst().getValue());
        var headers = jdbc.query("""
            select b.id, b.tenant_id, b.plan_id, b.environment, b.execution_target_key,
                   b.version, b.desired_scope_checksum, b.dependency_bundle_checksum
              from modeling_plan_execution_binding b
             where b.id = ? and b.dependency_bundle_checksum is not null
             for update
            """, (row, n) -> new BindingHeader(
                row.getObject("id", UUID.class),
                row.getString("tenant_id"),
                row.getObject("plan_id", UUID.class),
                row.getString("environment"),
                row.getString("execution_target_key"),
                row.getInt("version"),
                row.getString("desired_scope_checksum"),
                row.getString("dependency_bundle_checksum")
            ), bindingId);
        if (headers.isEmpty()) return false;
        BindingHeader binding = headers.getFirst();
        if (!scopedProjects.deploymentBundleNeedsPlatformMacros(binding.dependencyBundleChecksum())) return false;
        if (runPreparing(binding)) {
            LOG.info("event=deployment_platform_macros_refresh_deferred_run_preparing binding={}", binding.id());
            return false;
        }
        List<SnapshotRow> rows = loadBindingSnapshotRows(binding.tenantId(), binding.planId(), binding.id());
        if (rows.isEmpty()) return false;
        List<DeploymentEntry> entries = new ArrayList<>(rows.stream().map(ModelScheduleAutoFollowService::deployedEntry).toList());
        entries.sort(Comparator.comparing(DeploymentEntry::modelSpecId));
        String bundle = scopedProjects.refreshDeploymentPlatformMacros(binding.dependencyBundleChecksum());
        String scope = PlanExecutionDeploymentRepository.computeScopeChecksum(bundle, entries);
        archiveCurrentScope(binding, rows, now);
        jdbc.update("""
            update modeling_plan_execution_binding
               set dependency_bundle_checksum = ?,
                   desired_scope_checksum = ?,
                   last_modified_by = ?,
                   last_modified_date = ?
             where tenant_id = ? and id = ?
            """,
            bundle,
            scope,
            actor,
            Timestamp.from(now),
            binding.tenantId(),
            binding.id()
        );
        // Keep a pending legacy membership import attached to the refreshed copy of the same project.
        jdbc.update("update modeling_binding_view_import set bundle_checksum=? where binding_id=? and bundle_checksum=?",
            bundle, binding.id(), binding.dependencyBundleChecksum());
        LOG.info("event=deployment_platform_macros_refreshed binding={} fromBundle={} toBundle={}",
            binding.id(), binding.dependencyBundleChecksum(), bundle);
        return true;
    }

    private void archiveCurrentScope(BindingHeader binding, List<SnapshotRow> rows, Instant now) {
        if (binding.dependencyBundleChecksum() == null) return;
        jdbc.update("""
            insert into modeling_execution_binding_scope_archive (
                id, tenant_id, binding_id, scope_checksum, dependency_bundle_checksum, binding_version, archived_at
            ) values (?, ?, ?, ?, ?, ?, ?)
            on conflict (tenant_id, binding_id, scope_checksum) do nothing
            """,
            UUID.randomUUID(),
            binding.tenantId(),
            binding.id(),
            binding.desiredScopeChecksum(),
            binding.dependencyBundleChecksum(),
            binding.version(),
            Timestamp.from(now)
        );
        for (SnapshotRow row : rows) {
            jdbc.update("""
                insert into modeling_execution_binding_entry_archive (
                    id, tenant_id, binding_id, scope_checksum, plan_id, environment, execution_target_key,
                    model_spec_id, model_revision, model_checksum, implementation_id, implementation_revision,
                    implementation_checksum, ownership, materialization, input_mode,
                    inputs_json, field_mappings_json, settings_json, source_refs_json,
                    project_key, dbt_unique_id, target_identifier, artifact_checksum,
                    dependency_snapshot_checksum, publication_id, publication_kind
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb),
                          cast(? as jsonb), cast(? as jsonb), ?, ?, ?, ?, ?, ?, ?)
                on conflict (tenant_id, binding_id, scope_checksum, model_spec_id) do nothing
                """,
                UUID.randomUUID(),
                binding.tenantId(),
                binding.id(),
                binding.desiredScopeChecksum(),
                binding.planId(),
                binding.environment(),
                binding.executionTargetKey(),
                row.modelSpecId(),
                row.modelRevision(),
                row.modelChecksum(),
                row.implementationId(),
                row.implementationRevision(),
                row.implementationChecksum(),
                row.ownership(),
                row.materialization(),
                row.inputMode(),
                row.inputsJson(),
                row.fieldMappingsJson(),
                row.settingsJson(),
                row.sourceRefsJson(),
                row.projectKey(),
                row.dbtUniqueId(),
                row.targetIdentifier(),
                row.artifactChecksum(),
                row.dependencySnapshotChecksum(),
                row.publicationId(),
                row.publicationKind()
            );
        }
    }

    private List<FollowTask> loadMatchingBindingsForUpdate(
        String tenant,
        UUID planId,
        String environment,
        String executionTargetKey,
        List<UUID> modelIds
    ) {
        if (modelIds.isEmpty()) return List.of();
        return jdbc.query("""
            select b.id, b.tenant_id, b.plan_id, b.environment, b.execution_target_key,
                   b.version, b.desired_scope_checksum, b.dependency_bundle_checksum,
                   b.last_error_code in ('MODEL_PLAN_VIEW_DEPENDENCY_STALE','MODEL_PLAN_AUTO_FOLLOW_FAILED') as has_follow_error
              from modeling_plan_execution_binding b
             where b.tenant_id = ? and b.plan_id = ? and b.environment = ? and b.execution_target_key = ?
               and not exists (select 1 from modeling_binding_view_import i where i.binding_id=b.id)
               and exists (
                   select 1 from modeling_execution_binding_member m
                    where m.tenant_id=b.tenant_id and m.binding_id=b.id and m.model_spec_id=any(?::uuid[])
               )
             order by b.id
             for update
            """, (row, n) -> new FollowTask(new BindingHeader(
                row.getObject("id", UUID.class),
                row.getString("tenant_id"),
                row.getObject("plan_id", UUID.class),
                row.getString("environment"),
                row.getString("execution_target_key"),
                row.getInt("version"),
                row.getString("desired_scope_checksum"),
                row.getString("dependency_bundle_checksum")
            ), row.getBoolean("has_follow_error")), tenant, planId, environment, executionTargetKey,
                new SqlArrayValue("uuid", modelIds.toArray()));
    }

    private List<SnapshotRow> loadBindingSnapshotRows(String tenant, UUID planId, UUID bindingId) {
        return jdbc.query("""
            select s.*, s.inputs_json::text as raw_inputs_json, s.field_mappings_json::text as raw_field_mappings_json,
                   s.settings_json::text as raw_settings_json, s.source_refs_json::text as raw_source_refs_json,
                   (select jsonb_agg(field - 'displayName' order by position) from jsonb_array_elements(
                       case when jsonb_typeof(r.snapshot_json -> 'fields')='array' then r.snapshot_json -> 'fields' end
                   ) with ordinality as f(field, position))::text as model_fields
              from modeling_execution_binding_entry_snapshot s
              left join modeling_model_spec_revision r on r.tenant_id=s.tenant_id and r.model_spec_id=s.model_spec_id
               and r.revision=s.model_revision and r.content_checksum=s.model_checksum and r.contract_version=2
             where s.tenant_id = ? and s.plan_id = ? and s.binding_id = ?
             order by s.model_spec_id
            """, (row, n) -> new SnapshotRow(
                row.getObject("entry_id", UUID.class),
                row.getObject("model_spec_id", UUID.class),
                row.getInt("model_revision"),
                row.getString("model_checksum"),
                row.getObject("implementation_id", UUID.class),
                row.getInt("implementation_revision"),
                row.getString("implementation_checksum"),
                row.getString("ownership"),
                row.getString("materialization"),
                row.getString("input_mode"),
                row.getString("raw_inputs_json"),
                row.getString("raw_field_mappings_json"),
                row.getString("raw_settings_json"),
                row.getString("raw_source_refs_json"),
                row.getString("project_key"),
                row.getString("dbt_unique_id"),
                row.getString("target_identifier"),
                row.getString("artifact_checksum"),
                row.getString("dependency_snapshot_checksum"),
                row.getObject("publication_id", UUID.class),
                row.getString("publication_kind"),
                row.getString("model_fields")
            ), tenant, planId, bindingId);
    }

    private record BuildEvent(UUID entryId, String tenant, UUID planId, String environment, String target, String actor) {}

    private record BindingHeader(
        UUID id,
        String tenantId,
        UUID planId,
        String environment,
        String executionTargetKey,
        int version,
        String desiredScopeChecksum,
        String dependencyBundleChecksum
    ) {}

    private record PlanningScopeHeader(BindingHeader binding, boolean activationRequired) {}
    private record FollowTask(BindingHeader binding, boolean hasFollowError) {}

    private record ScheduleSemantics(UUID modelSpecId, String ownership, String materialization, String inputMode,
        String inputsJson, String fieldMappingsJson, String settingsJson, String sourceRefsJson, String projectKey,
        String dbtUniqueId, String targetIdentifier, String artifactChecksum, String dependencySnapshotChecksum, String modelFields) {}

    private record SnapshotRow(
        UUID entryId,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        UUID implementationId,
        int implementationRevision,
        String implementationChecksum,
        String ownership,
        String materialization,
        String inputMode,
        String inputsJson,
        String fieldMappingsJson,
        String settingsJson,
        String sourceRefsJson,
        String projectKey,
        String dbtUniqueId,
        String targetIdentifier,
        String artifactChecksum,
        String dependencySnapshotChecksum,
        UUID publicationId,
        String publicationKind,
        String modelFields
    ) {}

    private record SwitchDelta(
        UUID entryId,
        UUID modelSpecId,
        int fromModelRevision,
        int toModelRevision,
        int fromImplementationRevision,
        int toImplementationRevision,
        StructureBuildBinding next
    ) {}
}
