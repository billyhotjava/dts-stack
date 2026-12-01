package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository.PublishedModelBinding;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies;
import com.yuzhi.dts.platform.service.modeling.PlanningViewMember;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Operations owns deployment scopes, independent activation state, and automatic build-follow transitions. */
@Repository
public class PlanExecutionDeploymentRepository {
    private static final String VERIFIED_STRUCTURE_FROM = """
              from modeling_model_release_candidate c
              join modeling_model_release_candidate_entry e
                on e.tenant_id = c.tenant_id and e.candidate_id = c.id and e.status = c.status
              join modeling_model_spec s
                on s.tenant_id = e.tenant_id and s.id = e.model_spec_id and s.plan_id = c.plan_id
               and s.contract_version = 2 and s.import_reset_id is null
               and coalesce(s.status, '') not in ('ARCHIVED', 'RETIRED_TO_TEMPLATE')
               and not (s.model_type = 'SOURCE' and s.layer = 'ODS')
              join modeling_model_implementation implementation
                on implementation.tenant_id = c.tenant_id and implementation.plan_id = c.plan_id
               and implementation.model_spec_id = e.model_spec_id
               and implementation.id=e.implementation_id
               and (%s) is not true
              left join modeling_model_implementation_revision pinned
                on pinned.tenant_id=e.tenant_id and pinned.implementation_id=e.implementation_id
               and pinned.revision=e.implementation_revision and pinned.content_checksum=e.implementation_checksum
              join lateral (%s) latest on true
              join modeling_pipeline_run pr
                on pr.tenant_id = c.tenant_id and pr.id = latest.pipeline_run_id
              join lateral (%s) o on true
              left join lateral (
                  select a.content_checksum
                    from modeling_dbt_artifact a
                   where a.model_spec_id = e.model_spec_id and a.plan_id = c.plan_id
                     and a.revision = e.revision and a.model_checksum = e.checksum
                     and a.implementation_revision = e.implementation_revision
                     and a.dbt_unique_id = e.dbt_unique_id
                     and a.artifact_type = 'SQL' and a.status = 'COMPILED'
                   order by a.id desc limit 1
              ) sql_art on true
            """.formatted(ModelSpecRepository.SCHEMA_ONLY_IMPLEMENTATION_SQL, CandidatePublicationEvidenceRepository.INGESTION_RUN_EVIDENCE_SQL,
                CandidatePublicationEvidenceRepository.SCOPED_OBSERVATION_SQL.formatted(""));
    private static final String WRITE_BUILD = """
        build.actual_type='TABLE' and build.materialization in ('table','incremental')
        and build.pinned_materialization in ('table','incremental')
        """;
    private static final String VIEW_BUILD = """
        build.actual_type='VIEW' and build.materialization='view' and build.pinned_materialization='view'
        """;

    // Choose the latest *physical* build across both roles first. Filtering by role before DISTINCT
    // would revive an obsolete table when a view's draft is changed back to table without rebuilding it.
    private static String latestVerifiedBuilds(String scope) {
        return """
            select distinct on (e.model_spec_id)
                   e.id as entry_id, c.id as candidate_id, e.model_spec_id,
                   e.revision as model_revision, e.checksum as model_checksum,
                   implementation.id as implementation_id, e.implementation_revision, e.implementation_checksum,
                   e.dbt_unique_id, e.target_identifier, sql_art.content_checksum as artifact_checksum,
                   e.dependency_snapshot_checksum, lower(implementation.materialization) as materialization,
                   lower(pinned.materialization) as pinned_materialization, o.actual_type
            %s
             where %s and c.status not in ('DRAFT','BUILDING','BUILD_FAILED','STALE','CANCELLED','REJECTED','ROLLED_BACK')
             order by e.model_spec_id, o.observed_at desc nulls last, o.created_date desc, pr.created_date desc, pr.id desc
            """.formatted(VERIFIED_STRUCTURE_FROM,scope);
    }

    private static final String VERIFIED_PARTIAL_STRUCTURE = """
        header.status='STRUCTURE_FAILED' and header.origin='STRUCTURE_BUILD' and exists (
            select 1 from (%s) build where build.candidate_id=header.id and build.artifact_checksum is not null
              and ((%s) or (%s))
        )
        """.formatted(latestVerifiedBuilds("""
            c.tenant_id=header.tenant_id and c.plan_id=header.plan_id and c.environment=header.environment
            and c.execution_target_key=header.execution_target_key and e.model_spec_id=any(?::uuid[])
            """),WRITE_BUILD,VIEW_BUILD);

    private final JdbcTemplate jdbc;

    public PlanExecutionDeploymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<UUID> publishedTargets(String tenant, UUID plan, Collection<UUID> readableModelIds) {
        return jdbc.query("""
            select distinct on (header.environment, header.execution_target_key) header.id
              from modeling_model_release_candidate header
             where header.tenant_id = ? and header.plan_id = ?
               and (header.status in ('STRUCTURE_READY', 'PUBLISHED') or (%s))
             order by header.environment, header.execution_target_key, header.last_modified_date desc, header.id desc
            """.formatted(VERIFIED_PARTIAL_STRUCTURE), (row, n) -> row.getObject("id", UUID.class), tenant, plan,
            new SqlArrayValue("uuid", readableModelIds.toArray()));
    }

    public boolean hasVerifiedPartialStructure(String tenant, UUID plan, UUID candidate, Collection<UUID> readableModelIds) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (
                select 1 from modeling_model_release_candidate header
                where header.tenant_id = ? and header.plan_id = ? and header.id = ? and (%s)
            )
            """.formatted(VERIFIED_PARTIAL_STRUCTURE), Boolean.class, tenant, plan, candidate,
            new SqlArrayValue("uuid", readableModelIds.toArray())));
    }

    public record StructureBuildBinding(
        UUID entryId,
        UUID candidateId,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        UUID implementationId,
        int implementationRevision,
        String implementationChecksum,
        String dbtUniqueId,
        String targetIdentifier,
        String artifactChecksum,
        String dependencySnapshotChecksum
    ) {}

    /** Latest verified physical build per calculable (non-ODS) model in this plan, environment, and execution target. */
    public List<StructureBuildBinding> loadVerifiedStructureScope(
        String tenant,
        UUID plan,
        String environment,
        String executionTargetKey
    ) {
        return verifiedBuilds(tenant, plan, environment, executionTargetKey, WRITE_BUILD);
    }

    public List<StructureBuildBinding> loadVerifiedViewScope(String tenant, UUID plan, String environment, String target) {
        return verifiedBuilds(tenant, plan, environment, target, VIEW_BUILD);
    }

    /** Of the given models, those still in the plan: not deleted, archived, retired to a template or reset by an import. */
    public java.util.Set<UUID> liveModels(String tenant, UUID plan, Collection<UUID> modelIds) {
        if (modelIds.isEmpty()) return java.util.Set.of();
        return java.util.Set.copyOf(jdbc.queryForList("""
            select s.id from modeling_model_spec s
             where s.tenant_id = ? and s.plan_id = ? and s.id = any(?)
               and s.import_reset_id is null and coalesce(s.status, '') not in ('ARCHIVED', 'RETIRED_TO_TEMPLATE')
            """, UUID.class, tenant, plan, new SqlArrayValue("uuid", modelIds.toArray())));
    }

    private List<StructureBuildBinding> verifiedBuilds(String tenant, UUID plan, String environment, String executionTargetKey,
        String role) {
        String latest = latestVerifiedBuilds("c.tenant_id=? and c.plan_id=? and c.environment=? and c.execution_target_key=?");
        return jdbc.query("select * from (" + latest + ") build where build.artifact_checksum is not null and "
            + role + " order by build.model_spec_id", (row, n) -> new StructureBuildBinding(
                row.getObject("entry_id", UUID.class),
                row.getObject("candidate_id", UUID.class),
                row.getObject("model_spec_id", UUID.class),
                row.getInt("model_revision"),
                row.getString("model_checksum"),
                row.getObject("implementation_id", UUID.class),
                row.getInt("implementation_revision"),
                row.getString("implementation_checksum"),
                row.getString("dbt_unique_id"),
                row.getString("target_identifier"),
                row.getString("artifact_checksum"),
                row.getString("dependency_snapshot_checksum")
            ), tenant, plan, environment, executionTargetKey);
    }

    @Transactional
    public List<Binding> bindings(String tenant, UUID plan, boolean lock) {
        return jdbc.query("""
            select b.id, b.version, b.environment, b.execution_target_key, b.dag_id, b.deployment_status,
                   exists(select 1 from modeling_pipeline_run r where r.tenant_id=b.tenant_id
                     and r.execution_binding_id=b.id and r.run_purpose='OPERATIONAL_RUN'
                     and r.operational_active_claim_key is not null) as running
              from modeling_plan_execution_binding b where tenant_id=? and plan_id=? order by b.id
            """ + (lock ? " for update" : ""), (row,n) -> new Binding(row.getObject("id", UUID.class),
                row.getInt("version"), row.getString("environment"), row.getString("execution_target_key"),
                row.getString("dag_id"), row.getString("deployment_status"), row.getBoolean("running")), tenant, plan);
    }

    public java.util.Set<UUID> structureWriterIds(String tenant, UUID bindingId) {
        return java.util.Set.copyOf(jdbc.queryForList("""
            select model_spec_id from modeling_plan_execution_binding_entry
             where tenant_id=? and binding_id=? and structure_candidate_id is not null
            """, UUID.class,tenant,bindingId));
    }

    public List<PlanningViewMember> bindingViews(String tenant, UUID bindingId) {
        requireImportedViewScope(jdbc, tenant, null, bindingId);
        return storedBindingViews(tenant, bindingId);
    }

    public static void requireImportedViewScope(JdbcTemplate jdbc, String tenant, UUID plan, UUID bindingId) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (select 1 from modeling_binding_view_import i join modeling_plan_execution_binding b
                on b.id=i.binding_id where b.tenant_id=? and b.plan_id=coalesce(?::uuid,b.plan_id) and b.id=?)
            """, Boolean.class, tenant, plan, bindingId))) {
            throw new ModelSpecException("MODEL_PLAN_BINDING_SCOPE_INCOMPLETE",
                "历史任务的视图范围待恢复，请重新同步默认任务或重新部署后再使用该任务。", ModelSpecException.Kind.CONFLICT);
        }
    }

    /** The old members requiring operator access when explicit synchronization recovers a pending binding. */
    public Optional<List<UUID>> pendingResyncMembers(String tenant, UUID plan, UUID bindingId) {
        return jdbc.query("""
            select array(
                select e.model_spec_id from modeling_execution_binding_member e where e.binding_id=b.id and e.tenant_id=b.tenant_id
                union select v.model_spec_id from modeling_pending_binding_view_candidate v where v.binding_id=b.id
                order by model_spec_id
            ) from modeling_plan_execution_binding b join modeling_binding_view_import i on i.binding_id=b.id
            where b.tenant_id=? and b.plan_id=? and b.id=?
            """, (row,n) -> List.of((UUID[]) row.getArray(1).getArray()), tenant, plan, bindingId).stream().findFirst();
    }

    /** Explicit synchronization replaces the entire scope and may recover a task still awaiting import. */
    public List<PlanningViewMember> storedBindingViews(String tenant, UUID bindingId) {
        return jdbc.query("""
            select model_spec_id,name,target_identifier,model_revision,model_checksum,
                   implementation_revision,implementation_checksum,artifact_checksum
              from modeling_plan_execution_binding_view
             where tenant_id=? and binding_id=? order by model_spec_id
            """, (row,n) -> new PlanningViewMember(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
                row.getInt(4), row.getString(5), row.getInt(6), row.getString(7), row.getString(8)), tenant, bindingId);
    }

    @Transactional
    public void replaceBindingViews(String tenant, UUID bindingId, List<PlanningViewMember> views) {
        jdbc.update("delete from modeling_plan_execution_binding_view where tenant_id=? and binding_id=?", tenant, bindingId);
        for (var view : views) {
            int inserted = jdbc.update("""
                insert into modeling_plan_execution_binding_view(tenant_id,binding_id,model_spec_id,name,target_identifier,
                    model_revision,model_checksum,implementation_revision,implementation_checksum,artifact_checksum)
                select b.tenant_id,b.id,s.id,?,?,?,?,?,?,?
                  from modeling_plan_execution_binding b
                  join modeling_model_spec s on s.tenant_id=b.tenant_id and s.plan_id=b.plan_id and s.id=?
                 where b.tenant_id=? and b.id=? and not exists (select 1 from modeling_plan_execution_binding_entry e
                    where e.binding_id=b.id and e.model_spec_id=s.id)
                """, view.name(), view.targetIdentifier(), view.modelRevision(), view.modelChecksum(), view.implementationRevision(),
                view.implementationChecksum(), view.artifactChecksum(), view.modelSpecId(), tenant, bindingId);
            if (inserted != 1) throw new PlanExecutionException("MODEL_PLAN_DEPLOY_CONFLICT",
                "视图成员不在当前规划或已是写入目标，请刷新任务范围", Kind.CONFLICT);
        }
        jdbc.update("""
            delete from modeling_binding_view_import i using modeling_plan_execution_binding b
             where b.tenant_id=? and b.id=? and i.binding_id=b.id
            """, tenant, bindingId);
    }

    public record PendingViewImport(String tenant, UUID planId, UUID bindingId, String bundleChecksum) {}

    /** Historical release facts identify the view revision even if its draft now has a different materialization. */
    public List<PlanningViewMember> publishedViewMembers(String tenant, UUID plan,List<UUID> releaseIds) {
        return jdbc.query("""
            select s.id,s.name,event.details_json ->> 'targetIdentifier',event.model_revision,event.model_checksum,
                   r.revision,r.content_checksum,event.details_json ->> 'artifactChecksum'
              from modeling_model_lifecycle_event event
              join modeling_model_spec s on s.tenant_id=event.tenant_id and s.id=event.model_spec_id
              join modeling_model_implementation i on i.tenant_id=s.tenant_id and i.model_spec_id=s.id and i.plan_id=s.plan_id
              join modeling_model_implementation_revision r on r.tenant_id=i.tenant_id and r.implementation_id=i.id
               and r.revision::text=event.details_json ->> 'implementationRevision'
               and r.content_checksum=event.details_json ->> 'implementationChecksum'
             where s.tenant_id=? and s.plan_id=? and event.id=any(?::uuid[]) and event.status='PUBLISHED'
               and event.event_type='RELEASE' and lower(r.materialization)='view' order by s.id
            """, (row,n) -> new PlanningViewMember(row.getObject(1,UUID.class),row.getString(2),row.getString(3),
                row.getInt(4),row.getString(5),row.getInt(6),row.getString(7),row.getString(8)),tenant,plan,
            new SqlArrayValue("uuid",releaseIds.toArray()));
    }

    public List<PendingViewImport> pendingViewImports() {
        return jdbc.query("""
            select b.tenant_id,b.plan_id,b.id,i.bundle_checksum from modeling_binding_view_import i
              join modeling_plan_execution_binding b on b.id=i.binding_id and i.bundle_checksum=b.dependency_bundle_checksum
             order by b.id
            """, (row,n) -> new PendingViewImport(row.getString(1),row.getObject(2,UUID.class),
                row.getObject(3,UUID.class),row.getString(4)));
    }

    @Transactional
    public void recordPendingViewModels(PendingViewImport item, List<PlanningViewMember> views) {
        jdbc.update("""
            update modeling_binding_view_import set model_ids=? where binding_id=? and bundle_checksum=?
            """, new SqlArrayValue("uuid", views.stream().map(PlanningViewMember::modelSpecId).toArray()),
            item.bindingId(), item.bundleChecksum());
    }

    @Transactional
    public void importBindingViews(PendingViewImport item, List<PlanningViewMember> manifest) {
        var pending = jdbc.queryForList("""
            select b.id from modeling_plan_execution_binding b join modeling_binding_view_import i on i.binding_id=b.id
             where b.tenant_id=? and b.plan_id=? and b.id=? and b.dependency_bundle_checksum=? and i.bundle_checksum=?
             for update of b,i
            """, UUID.class,item.tenant(),item.planId(),item.bindingId(),item.bundleChecksum(),item.bundleChecksum());
        if (pending.isEmpty()) return;
        var live = liveModels(item.tenant(), item.planId(), manifest.stream().map(PlanningViewMember::modelSpecId).toList());
        replaceBindingViews(item.tenant(), item.bindingId(), manifest.stream().filter(view -> live.contains(view.modelSpecId())).toList());
    }

    public List<PlanningBinding> planningBindings(DeploymentTarget target) {
        return jdbc.query("""
            select b.id, b.version, b.job_revision, b.desired_scope_checksum, b.dependency_bundle_checksum, b.planning_default,
                   b.deployment_status='ACTIVE' and b.desired_deployment_checksum=b.deployed_checksum
                   and b.dependency_bundle_checksum is not null and e.model_count>0
                   and e.model_count=s.snapshot_count and (b.planning_default or not exists
                       (select 1 from modeling_binding_view_import i where i.binding_id=b.id)) as adoptable,
                   array(select m.model_spec_id from modeling_execution_binding_member m
                       where m.tenant_id=b.tenant_id and m.binding_id=b.id order by m.model_spec_id) as model_ids,
                   array(select w.model_spec_id from modeling_plan_execution_binding_entry w
                       where w.tenant_id=b.tenant_id and w.binding_id=b.id order by w.model_spec_id) as write_model_ids
              from modeling_plan_execution_binding b
              cross join lateral (
                select count(*) as model_count
                  from modeling_plan_execution_binding_entry e where e.tenant_id=b.tenant_id and e.binding_id=b.id
              ) e
              cross join lateral (
                select count(*) as snapshot_count from modeling_execution_binding_entry_snapshot s
                 where s.tenant_id=b.tenant_id and s.binding_id=b.id
              ) s
             where b.tenant_id=? and b.plan_id=? and b.environment=? and b.execution_target_key=?
               and (b.planning_default is true or b.deployment_status='ACTIVE')
             order by b.id
            """, (row, n) -> {
                var ids = row.getArray("model_ids");
                List<UUID> modelIds = ids == null ? List.of() : List.of((UUID[]) ids.getArray());
                var writes = row.getArray("write_model_ids");
                List<UUID> writeModelIds = writes == null ? List.of() : List.of((UUID[]) writes.getArray());
                return new PlanningBinding(row.getObject("id", UUID.class), row.getInt("version"),
                    row.getInt("job_revision"), row.getString("desired_scope_checksum"), row.getBoolean("planning_default"),
                    row.getBoolean("adoptable"), modelIds, writeModelIds, row.getString("dependency_bundle_checksum"));
            }, target.tenantId(), target.planId(), target.environment(), target.executionTargetKey());
    }

    public Optional<Deployment> replayPlanningSync(DeploymentTarget target, UUID requestId, String actor, String checksum) {
        return jdbc.query("""
            select tenant_id, plan_id, actor_id, request_checksum, binding_id, job_revision, scope_checksum
              from modeling_planning_default_sync_request where request_id=?
            """, (row, n) -> {
                if (!target.tenantId().equals(row.getString("tenant_id")) || !target.planId().equals(row.getObject("plan_id", UUID.class))
                    || !actor.equals(row.getString("actor_id")) || !checksum.equals(row.getString("request_checksum"))) {
                    throw planningRequestConflict();
                }
                return new Deployment(row.getObject("binding_id", UUID.class), row.getInt("job_revision"),
                    row.getString("scope_checksum"), true);
            }, requestId).stream().findFirst();
    }

    @Transactional
    public void recordPlanningSync(DeploymentTarget target, UUID requestId, String actor, String checksum, Deployment result) {
        if (jdbc.update("""
            insert into modeling_planning_default_sync_request
                (request_id, tenant_id, plan_id, actor_id, request_checksum, binding_id, job_revision, scope_checksum)
            values (?,?,?,?,?,?,?,?) on conflict (request_id) do nothing
            """, requestId, target.tenantId(), target.planId(), actor, checksum, result.bindingId(),
            result.jobRevision(), result.scopeChecksum()) != 1) throw planningRequestConflict();
    }

    @Transactional
    public void markPlanningDefault(DeploymentTarget target, UUID bindingId) {
        jdbc.update("""
            update modeling_plan_execution_binding set planning_default=true
             where tenant_id=? and plan_id=? and environment=? and execution_target_key=? and id=?
            """, target.tenantId(), target.planId(), target.environment(), target.executionTargetKey(), bindingId);
    }

    private static PlanExecutionException planningRequestConflict() {
        return new PlanExecutionException("MODEL_PLANNING_SYNC_REQUEST_CONFLICT", "同步请求标识已被使用", Kind.CONFLICT);
    }

    public Optional<Deployment> replay(String tenant, UUID plan, UUID id, String actor, List<UUID> releaseIds) {
        var existing = jdbc.query("""
            select tenant_id, plan_id, created_by, job_revision, desired_scope_checksum, deployment_request_checksum
              from modeling_plan_execution_binding where id=?
            """, (row,n) -> new RequestReplay(row.getString("tenant_id"), row.getObject("plan_id", UUID.class),
                row.getString("created_by"), row.getInt("job_revision"), row.getString("desired_scope_checksum"),
                row.getString("deployment_request_checksum")), id);
        if (existing.isEmpty()) return Optional.empty();
        RequestReplay row = existing.getFirst();
        if (!tenant.equals(row.tenant()) || !plan.equals(row.plan()) || !actor.equals(row.actor())) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_ID_CONFLICT", "部署请求标识已被使用", Kind.CONFLICT);
        }
        String expectedRequestChecksum = digest(releaseIds.stream().map(UUID::toString).sorted().toList());
        if (row.requestChecksum() != null) {
            if (!expectedRequestChecksum.equals(row.requestChecksum())) {
                throw new PlanExecutionException("MODEL_DEPLOYMENT_ID_CONFLICT", "部署请求标识对应的模型范围不一致", Kind.CONFLICT);
            }
            return Optional.of(new Deployment(id, row.revision(), row.scopeChecksum(), true));
        }
        var fixedIds = jdbc.query("""
            select published_release_id from modeling_plan_execution_binding_entry
             where tenant_id=? and binding_id=? and published_release_id is not null order by published_release_id
            """, (record,n) -> record.getObject("published_release_id", UUID.class), tenant, id);
        if (!fixedIds.stream().sorted().toList().equals(releaseIds.stream().sorted().toList())) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_ID_CONFLICT", "部署请求标识对应的模型范围不一致", Kind.CONFLICT);
        }
        return Optional.of(new Deployment(id, row.revision(), row.scopeChecksum(), true));
    }

    /** The caller holds the plan write lock. A deployment id is an idempotency key, never an update key. */
    @Transactional
    public Deployment createSnapshot(CandidateView candidate, List<PublishedModelBinding> selected,
        UUID deploymentId, String actor, Instant now, String dependencyBundleChecksum) {
        return createSnapshot(candidate, selected, selected.stream().map(PublishedModelBinding::releaseId).toList(),
            deploymentId, actor, now, dependencyBundleChecksum);
    }

    @Transactional
    public Deployment createSnapshot(CandidateView candidate, List<PublishedModelBinding> selected, List<UUID> requestedReleaseIds,
        UUID deploymentId, String actor, Instant now, String dependencyBundleChecksum) {
        List<DeploymentEntry> entries = selected.stream().map(entry -> new DeploymentEntry(
            entry.modelSpecId(), entry.modelRevision(), entry.dbtUniqueId(), entry.targetIdentifier(),
            entry.artifactChecksum(), entry.dependencySnapshotChecksum(), new LegacyPublication(entry.releaseId()))).toList();
        return createSnapshot(new DeploymentTarget(candidate.tenantId(), candidate.planId(), candidate.environment(),
            candidate.executionTargetKey()), entries, deploymentId, actor, now, dependencyBundleChecksum,
            digest(requestedReleaseIds.stream().map(UUID::toString).sorted().toList()));
    }

    @Transactional
    public Deployment createStructureSnapshot(CandidateView candidate, List<StructureBuildBinding> selected,
        List<UUID> requestedEntryIds, UUID deploymentId, String actor, Instant now, String dependencyBundleChecksum) {
        List<DeploymentEntry> entries = selected.stream().map(PlanExecutionDeploymentRepository::structureEntry).toList();
        String requestChecksum = digest(requestedEntryIds.stream().map(UUID::toString).sorted().toList());
        return createSnapshot(new DeploymentTarget(candidate.tenantId(), candidate.planId(), candidate.environment(),
            candidate.executionTargetKey()), entries, deploymentId, actor, now, dependencyBundleChecksum, requestChecksum);
    }

    public static DeploymentEntry structureEntry(StructureBuildBinding entry) {
        return new DeploymentEntry(
            entry.modelSpecId(), entry.modelRevision(), entry.dbtUniqueId(), entry.targetIdentifier(),
            entry.artifactChecksum(), entry.dependencySnapshotChecksum(),
            new StructureBuildPublication(entry.candidateId(), entry.modelChecksum(), entry.implementationId(),
                entry.implementationRevision(), entry.implementationChecksum()));
    }

    /** The caller holds the plan and selected model locks; publication and implementation pins are immutable. */
    @Transactional
    public Deployment createSnapshot(DeploymentTarget target, List<DeploymentEntry> selected, UUID deploymentId,
        String actor, Instant now, String dependencyBundleChecksum, String requestChecksum) {
        List<DeploymentEntry> entries = selected.stream().sorted(Comparator.comparing(DeploymentEntry::modelSpecId)).toList();
        String scopeChecksum = computeScopeChecksum(dependencyBundleChecksum, entries);
        String jobKey = digest(entries.stream().map(entry -> entry.modelSpecId().toString()).toList());
        Integer latest = jdbc.queryForObject("""
            select coalesce(max(job_revision),0) from modeling_plan_execution_binding
             where tenant_id=? and plan_id=? and environment=? and execution_target_key=? and job_key=?
            """, Integer.class, target.tenantId(), target.planId(), target.environment(), target.executionTargetKey(), jobKey);
        int jobRevision = Math.addExact(latest == null ? 0 : latest, 1);
        String dagId = "dts_plan_" + deploymentId.toString().replace("-", "");
        String deploymentChecksum = digest(List.of(target.tenantId(), target.planId().toString(), target.environment(),
            target.executionTargetKey(), "MANUAL_ONLY", dagId, scopeChecksum));
        jdbc.update("""
            insert into modeling_plan_execution_binding (
                id,tenant_id,plan_id,environment,execution_target_key,version,job_key,job_revision,
                dependency_bundle_checksum,deployment_request_checksum,schedule_mode,desired_scope_checksum,
                desired_deployment_checksum,dag_id,deployment_status,activation_required,airflow_paused,
                created_by,created_date,last_modified_by,last_modified_date
            ) values(?,?,?,?,?,1,?,?,?,?,'MANUAL_ONLY',?,?,?,'DEPLOYING',true,true,?,?,?,?)
            """, deploymentId,target.tenantId(),target.planId(),target.environment(),target.executionTargetKey(),
            jobKey,jobRevision,dependencyBundleChecksum,requestChecksum,scopeChecksum,deploymentChecksum,dagId,
            actor,Timestamp.from(now),actor,Timestamp.from(now));
        writeScopeEntries(target.tenantId(), deploymentId, entries, now, false);
        return new Deployment(deploymentId,jobRevision,scopeChecksum,false);
    }

    /** Existing entry IDs remain stable under an explicit scope sync. */
    @Transactional
    public void removeScopeEntriesNotIn(String tenant, UUID bindingId, Collection<UUID> keepModelSpecIds) {
        if (keepModelSpecIds == null || keepModelSpecIds.isEmpty()) return;
        jdbc.update("""
            delete from modeling_plan_execution_binding_entry
             where tenant_id=? and binding_id=? and not (model_spec_id = any (?::uuid[]))
            """, tenant, bindingId, new SqlArrayValue("uuid", keepModelSpecIds.toArray()));
    }

    public Map<UUID, BindingModelInfo> bindingModelDescriptors(String tenant, UUID planId, UUID bindingId) {
        Map<UUID, BindingModelInfo> result = new LinkedHashMap<>();
        jdbc.query("""
            select e.model_spec_id,
                   coalesce(s.name, rev.snapshot_json ->> 'name', e.target_identifier) as model_name,
                   e.target_identifier
              from modeling_plan_execution_binding_entry e
              join modeling_plan_execution_binding b on b.tenant_id=e.tenant_id and b.id=e.binding_id
              left join modeling_model_spec s on s.tenant_id=e.tenant_id and s.id=e.model_spec_id
              left join modeling_model_spec_revision rev
                on rev.tenant_id=e.tenant_id and rev.model_spec_id=e.model_spec_id
               and rev.revision=e.model_revision and rev.contract_version=2
             where e.tenant_id=? and b.plan_id=? and e.binding_id=?
             order by e.model_spec_id
            """, (row, n) -> {
            UUID modelId = row.getObject("model_spec_id", UUID.class);
            result.put(modelId, new BindingModelInfo(modelId, row.getString("model_name"), row.getString("target_identifier")));
            return null;
        }, tenant, planId, bindingId);
        return Map.copyOf(result);
    }

    @Transactional
    public void writeScopeEntries(String tenant, UUID bindingId, List<DeploymentEntry> entries, Instant now, boolean updateExisting) {
        String update = updateExisting ? """
            on conflict (binding_id, model_spec_id) do update set
                published_release_id=excluded.published_release_id, model_revision=excluded.model_revision,
                dbt_unique_id=excluded.dbt_unique_id, target_identifier=excluded.target_identifier,
                artifact_checksum=excluded.artifact_checksum, dependency_snapshot_checksum=excluded.dependency_snapshot_checksum,
                definition_publication_id=excluded.definition_publication_id, structure_candidate_id=excluded.structure_candidate_id,
                model_checksum=excluded.model_checksum, implementation_id=excluded.implementation_id,
                implementation_revision=excluded.implementation_revision, implementation_checksum=excluded.implementation_checksum
            """ : "";
        for (DeploymentEntry entry : entries) {
            DefinitionPublication definition = entry.origin() instanceof DefinitionPublication value ? value : null;
            StructureBuildPublication structure = entry.origin() instanceof StructureBuildPublication value ? value : null;
            String modelChecksum = definition != null ? definition.modelChecksum()
                : structure != null ? structure.modelChecksum() : null;
            UUID implementationId = definition != null ? definition.implementationId()
                : structure != null ? structure.implementationId() : null;
            Integer implementationRevision = definition != null ? Integer.valueOf(definition.implementationRevision())
                : structure != null ? Integer.valueOf(structure.implementationRevision()) : null;
            String implementationChecksum = definition != null ? definition.implementationChecksum()
                : structure != null ? structure.implementationChecksum() : null;
            jdbc.update("""
                insert into modeling_plan_execution_binding_entry (
                    id,tenant_id,binding_id,model_spec_id,published_release_id,model_revision,dbt_unique_id,
                    target_identifier,artifact_checksum,dependency_snapshot_checksum,created_date,
                    definition_publication_id,structure_candidate_id,model_checksum,implementation_id,
                    implementation_revision,implementation_checksum
                ) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """ + update,UUID.randomUUID(),tenant,bindingId,entry.modelSpecId(),
                entry.origin() instanceof LegacyPublication legacy ? legacy.id() : null,
                entry.modelRevision(),entry.dbtUniqueId(),entry.targetIdentifier(),entry.artifactChecksum(),
                entry.dependencySnapshotChecksum(),Timestamp.from(now),
                definition == null ? null : definition.id(),
                structure == null ? null : structure.id(),
                modelChecksum, implementationId, implementationRevision, implementationChecksum);
        }
    }

    public static String computeScopeChecksum(String dependencyBundleChecksum, List<DeploymentEntry> sortedEntries) {
        List<String> scopeParts = new ArrayList<>(List.of(dependencyBundleChecksum));
        for (DeploymentEntry entry : sortedEntries) {
            scopeParts.addAll(List.of(entry.modelSpecId().toString(), entry.origin().kind(), entry.origin().id().toString(),
                Integer.toString(entry.modelRevision()), entry.dbtUniqueId(), entry.targetIdentifier(),
                entry.artifactChecksum(), entry.dependencySnapshotChecksum()));
            if (entry.origin() instanceof DefinitionPublication definition) {
                scopeParts.addAll(List.of(definition.modelChecksum(), definition.implementationId().toString(),
                    Integer.toString(definition.implementationRevision()), definition.implementationChecksum()));
            } else if (entry.origin() instanceof StructureBuildPublication structure) {
                scopeParts.addAll(List.of(structure.modelChecksum(), structure.implementationId().toString(),
                    Integer.toString(structure.implementationRevision()), structure.implementationChecksum()));
            }
        }
        return digest(scopeParts);
    }

    public Optional<Deployment> replayRequest(String tenant, UUID plan, UUID id, String actor, String requestChecksum) {
        var existing = jdbc.query("""
            select tenant_id,plan_id,created_by,job_revision,desired_scope_checksum,deployment_request_checksum
              from modeling_plan_execution_binding where id=?
            """, (row,n) -> new RequestReplay(row.getString("tenant_id"),row.getObject("plan_id",UUID.class),
                row.getString("created_by"),row.getInt("job_revision"),row.getString("desired_scope_checksum"),
                row.getString("deployment_request_checksum")),id);
        if (existing.isEmpty()) return Optional.empty();
        var row = existing.getFirst();
        if (!tenant.equals(row.tenant()) || !plan.equals(row.plan()) || !actor.equals(row.actor())
            || !Objects.equals(requestChecksum, row.requestChecksum())) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_ID_CONFLICT","部署请求标识对应的固定范围不一致",Kind.CONFLICT);
        }
        return Optional.of(new Deployment(id,row.revision(),row.scopeChecksum(),true));
    }

    public record DeploymentTarget(String tenantId, UUID planId, String environment, String executionTargetKey) {}
    public record DeploymentEntry(UUID modelSpecId,int modelRevision,String dbtUniqueId,String targetIdentifier,
        String artifactChecksum,String dependencySnapshotChecksum,PublicationOrigin origin) {}
    public sealed interface PublicationOrigin permits LegacyPublication, DefinitionPublication, StructureBuildPublication {
        UUID id();
        String kind();
    }
    public record LegacyPublication(UUID id) implements PublicationOrigin {
        public String kind() { return "LEGACY_RELEASE"; }
    }
    public record DefinitionPublication(UUID id,String modelChecksum,UUID implementationId,
        int implementationRevision,String implementationChecksum) implements PublicationOrigin {
        public String kind() { return "DEFINITION_PUBLICATION"; }
    }
    public record StructureBuildPublication(UUID id,String modelChecksum,UUID implementationId,
        int implementationRevision,String implementationChecksum) implements PublicationOrigin {
        public String kind() { return "STRUCTURE_BUILD"; }
    }
    private record RequestReplay(String tenant,UUID plan,String actor,int revision,String scopeChecksum,String requestChecksum) {}

    public record PinnedArtifactRef(
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum,
        String dbtUniqueId
    ) {}


    /** Only an observed dbt view at the exact requested revision may supply SQL to another output. */
    public Map<OperationalModelDependencies.Pin, UUID> verifiedInputViews(String tenant, UUID plan,
        String environment, String target, String requestedPins) {
        var matches = new LinkedHashMap<OperationalModelDependencies.Pin, UUID>();
        jdbc.query("""
            select distinct on (e.model_spec_id) e.model_spec_id, e.revision, e.checksum,
                e.implementation_revision, e.implementation_checksum, e.dbt_unique_id, c.id as candidate_id
            from jsonb_to_recordset(?::jsonb) p("modelSpecId" uuid, "modelRevision" int, "modelChecksum" text,
                "implementationRevision" int, "implementationChecksum" text, "dbtUniqueId" text)
            join modeling_model_release_candidate_entry e on e.model_spec_id=p."modelSpecId"
                and (e.revision,e.checksum,e.implementation_revision,e.implementation_checksum,e.dbt_unique_id)
                  =(p."modelRevision",p."modelChecksum",p."implementationRevision",p."implementationChecksum",p."dbtUniqueId")
            join modeling_model_release_candidate c on c.tenant_id=e.tenant_id and c.id=e.candidate_id and c.status=e.status
            join modeling_model_spec spec on spec.tenant_id=c.tenant_id and spec.plan_id=c.plan_id and spec.id=e.model_spec_id
                and spec.contract_version=2 and spec.import_reset_id is null and spec.status not in ('ARCHIVED','RETIRED_TO_TEMPLATE')
            join modeling_model_implementation i on i.tenant_id=c.tenant_id and i.plan_id=c.plan_id and i.id=e.implementation_id
                and i.model_spec_id=e.model_spec_id
            join modeling_model_implementation_revision r on r.tenant_id=i.tenant_id and r.implementation_id=i.id
                and r.revision=e.implementation_revision and r.content_checksum=e.implementation_checksum
                and r.ownership in ('DBT_MANAGED','DESIGNER_GENERATED') and lower(r.materialization)='view'
                and (r.input_mode in ('PHYSICAL_ASSET','UPSTREAM_MODEL') or (r.input_mode='GENERATED'
                    and r.inputs_json->0->>'generatorType'='DBT'
                    and (r.inputs_json->0->'config'->>'buildMode') is distinct from 'SCHEMA_ONLY'))
            join lateral (%s) latest on true
            join modeling_pipeline_run pr on pr.tenant_id=c.tenant_id and pr.id=latest.pipeline_run_id
            join lateral (%s) observation on true
            where c.tenant_id=? and c.plan_id=? and c.environment=? and c.execution_target_key=?
                and ((c.origin='STRUCTURE_BUILD' and c.status in ('STRUCTURE_READY','STRUCTURE_FAILED')) or c.status='PUBLISHED')
                and not exists (
                    select 1 from modeling_dbt_artifact source
                    where source.plan_id=c.plan_id and source.model_spec_id=e.model_spec_id and source.revision=e.revision
                        and source.model_checksum=e.checksum and source.implementation_revision=e.implementation_revision
                        and source.ownership=r.ownership and source.node_kind='SOURCE' and source.artifact_type='SCHEMA'
                        and source.status in ('COMPILED','IMPORTED')
                        and position('models/_dts_import_sources/' in lower(source.path)) <> 1
                )
            order by e.model_spec_id, observation.observed_at desc, c.id
            """.formatted(CandidatePublicationEvidenceRepository.INGESTION_RUN_EVIDENCE_SQL,
                CandidatePublicationEvidenceRepository.SCOPED_OBSERVATION_SQL.formatted("and observation.actual_type='VIEW'")),
            row -> {
                var pin = new OperationalModelDependencies.Pin(row.getObject(1, UUID.class), row.getInt(2), row.getString(3),
                    row.getInt(4), row.getString(5), row.getString(6));
                matches.put(pin, row.getObject(7, UUID.class));
            }, requestedPins, tenant, plan, environment, target);
        return matches;
    }

    /** Reads compiled dbt artifacts for exact (modelRevision, modelChecksum, implementationRevision, implementationChecksum) pins. */
    public List<CandidateArtifactEntry> artifactsForPins(String tenant, UUID plan, List<PinnedArtifactRef> selected) {
        if (selected.isEmpty()) return List.of();
        Map<UUID, List<DeploymentArtifact>> grouped = new LinkedHashMap<>();
        for (PinnedArtifactRef ref : selected) {
            List<DeploymentArtifact> rows = jdbc.query("""
                select definition.model_spec_id, definition.revision as model_revision, definition.content_checksum as model_checksum,
                       revision.revision as implementation_revision, revision.content_checksum as implementation_checksum,
                       ? as dbt_unique_id,
                       a.path, a.content_checksum, a.content, a.node_kind, a.materialization,
                       cfg.content as execution_settings
                  from modeling_model_spec_revision definition
                  join modeling_model_implementation implementation
                    on implementation.tenant_id = definition.tenant_id and implementation.plan_id = ?
                   and implementation.model_spec_id = definition.model_spec_id
                  join modeling_model_implementation_revision revision
                    on revision.tenant_id = implementation.tenant_id and revision.implementation_id = implementation.id
                   and revision.revision = ? and revision.content_checksum = ?
                  join modeling_dbt_artifact a
                    on a.model_spec_id = definition.model_spec_id and a.revision = definition.revision
                   and a.model_checksum = definition.content_checksum and a.implementation_revision = revision.revision
                   and a.ownership = revision.ownership
                   and (a.status = 'COMPILED'
                        or (a.status = 'IMPORTED' and a.node_kind in ('STG','EPHEMERAL') and lower(a.path) like 'models/%.sql')
                        or (a.status = 'IMPORTED' and a.node_kind = 'SOURCE' and a.artifact_type = 'SCHEMA'
                            and position('models/_dts_import_sources/' in lower(a.path)) = 1))
                   and (a.artifact_type in ('SQL','TEST','STG_SQL')
                        or (a.artifact_type = 'SCHEMA' and (lower(a.path) like '%.yml' or lower(a.path) like '%.yaml')))
                  left join modeling_dbt_artifact cfg
                    on cfg.model_spec_id = a.model_spec_id and cfg.revision = a.revision
                   and cfg.model_checksum = a.model_checksum and cfg.implementation_revision = a.implementation_revision
                   and cfg.ownership = a.ownership and (cfg.dbt_unique_id = a.dbt_unique_id or cfg.path = '.dts/dbt-project-bundle.json')
                   and cfg.artifact_type = 'CONFIG' and cfg.status in ('COMPILED','IMPORTED')
                 where definition.tenant_id = ? and definition.model_spec_id = ?
                   and definition.revision = ? and definition.content_checksum = ? and definition.contract_version = 2
                 order by a.artifact_key, a.id
                """, (row, n) -> new DeploymentArtifact(
                    row.getObject("model_spec_id", UUID.class),
                    row.getInt("model_revision"),
                    row.getString("model_checksum"),
                    row.getInt("implementation_revision"),
                    row.getString("implementation_checksum"),
                    row.getString("dbt_unique_id"),
                    new CandidateArtifact(
                        row.getString("path"),
                        row.getString("content_checksum"),
                        row.getString("content"),
                        row.getString("node_kind"),
                        row.getString("materialization"),
                        DbtArtifactExecutionSettings.read(row.getString("execution_settings"), row.getString("path"))
                    )
                ),
                ref.dbtUniqueId(), plan, ref.implementationRevision(), ref.implementationChecksum(),
                tenant, ref.modelSpecId(), ref.modelRevision(), ref.modelChecksum());
            if (rows.isEmpty()) {
                throw new PlanExecutionException("MODEL_DEPLOYMENT_ARTIFACTS_INCOMPLETE",
                    "所选构建版本的加工产物不完整，请重新编译后部署", Kind.CONFLICT);
            }
            grouped.put(ref.modelSpecId(), rows);
        }
        return deploymentArtifacts(tenant, plan, grouped);
    }

    /** Reads only the released implementation revisions selected for this deployment. */
    public List<CandidateArtifactEntry> artifacts(CandidateView candidate, List<PublishedModelBinding> selected) {
        String placeholders = String.join(",", java.util.Collections.nCopies(selected.size(), "?"));
        List<Object> parameters = new ArrayList<>(List.of(candidate.tenantId(), candidate.planId(),
            candidate.environment(), candidate.executionTargetKey()));
        parameters.addAll(selected.stream().map(PublishedModelBinding::releaseId).toList());
        List<DeploymentArtifact> rows = jdbc.query("""
            select event.model_spec_id, event.model_revision, event.model_checksum,
                   revision.revision as implementation_revision, revision.content_checksum as implementation_checksum,
                   event.details_json ->> 'dbtUniqueId' as dbt_unique_id,
                   a.path, a.content_checksum, a.content, a.node_kind, a.materialization,
                   cfg.content as execution_settings
              from modeling_model_lifecycle_event event
              join modeling_model_spec_revision definition
                on definition.tenant_id=event.tenant_id and definition.model_spec_id=event.model_spec_id
               and definition.revision=event.model_revision and definition.content_checksum=event.model_checksum
               and definition.contract_version=2
              join modeling_model_implementation implementation
                on implementation.tenant_id=event.tenant_id and implementation.plan_id=event.plan_id
               and implementation.model_spec_id=event.model_spec_id
              join modeling_model_implementation_revision revision
                on revision.tenant_id=implementation.tenant_id and revision.implementation_id=implementation.id
               and revision.revision::text=event.details_json ->> 'implementationRevision'
               and revision.content_checksum=event.details_json ->> 'implementationChecksum'
              join modeling_dbt_artifact a
                on a.model_spec_id=event.model_spec_id and a.revision=event.model_revision
               and a.model_checksum=event.model_checksum and a.implementation_revision=revision.revision
               and a.ownership=revision.ownership
               and (a.status='COMPILED'
                    or (a.status='IMPORTED' and a.node_kind in ('STG','EPHEMERAL') and lower(a.path) like 'models/%.sql')
                    or (a.status='IMPORTED' and a.node_kind='SOURCE' and a.artifact_type='SCHEMA'
                        and position('models/_dts_import_sources/' in lower(a.path))=1))
               and (a.artifact_type in ('SQL','TEST','STG_SQL')
                    or (a.artifact_type='SCHEMA' and (lower(a.path) like '%.yml' or lower(a.path) like '%.yaml')))
              left join modeling_dbt_artifact cfg
                on cfg.model_spec_id=a.model_spec_id and cfg.revision=a.revision
               and cfg.model_checksum=a.model_checksum and cfg.implementation_revision=a.implementation_revision
               and cfg.ownership=a.ownership and (cfg.dbt_unique_id=a.dbt_unique_id or cfg.path='.dts/dbt-project-bundle.json')
               and cfg.artifact_type='CONFIG' and cfg.status in ('COMPILED','IMPORTED')
             where event.tenant_id=? and event.plan_id=? and event.event_type='RELEASE' and event.status='PUBLISHED'
               and event.details_json ->> 'environment'=? and event.details_json ->> 'executionTargetKey'=?
               and event.id in (
            """ + placeholders + ") order by event.model_spec_id, a.artifact_key, a.id",
            (row,n) -> new DeploymentArtifact(row.getObject("model_spec_id", UUID.class),
                row.getInt("model_revision"), row.getString("model_checksum"), row.getInt("implementation_revision"),
                row.getString("implementation_checksum"), row.getString("dbt_unique_id"),
                new CandidateArtifact(row.getString("path"), row.getString("content_checksum"), row.getString("content"),
                    row.getString("node_kind"), row.getString("materialization"),
                    DbtArtifactExecutionSettings.read(row.getString("execution_settings"), row.getString("path")))),
            parameters.toArray());
        Map<UUID, List<DeploymentArtifact>> grouped = new LinkedHashMap<>();
        rows.forEach(row -> grouped.computeIfAbsent(row.modelId(), ignored -> new ArrayList<>()).add(row));
        if (grouped.size() != selected.size()) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_ARTIFACTS_INCOMPLETE",
                "所选发布版本的加工产物不完整，请重新编译后部署", Kind.CONFLICT);
        }
        return deploymentArtifacts(candidate.tenantId(), candidate.planId(), grouped);
    }

    private List<CandidateArtifactEntry> deploymentArtifacts(String tenant, UUID plan, Map<UUID, List<DeploymentArtifact>> grouped) {
        var entries = grouped.values().stream().map(group -> {
            DeploymentArtifact first = group.getFirst();
            return new CandidateArtifactEntry(first.modelId(), first.modelRevision(), first.modelChecksum(),
                first.implementationRevision(), first.implementationChecksum(), first.dbtUniqueId(),
                group.stream().map(DeploymentArtifact::artifact).toList());
        }).toList();
        return ImportedDbtTechnicalDependencies.attach(jdbc, tenant, plan, entries,
            message -> new PlanExecutionException("MODEL_DEPLOYMENT_ARTIFACTS_INCOMPLETE", message, Kind.CONFLICT));
    }

    private record DeploymentArtifact(UUID modelId, int modelRevision, String modelChecksum,
        int implementationRevision, String implementationChecksum, String dbtUniqueId, CandidateArtifact artifact) {}
    static final String OUTPUT_ACTIVATION_BLOCKED = """
        exists(select 1 from modeling_plan_execution_binding_entry requested
          join modeling_plan_execution_binding_entry other
            on other.tenant_id=requested.tenant_id and other.target_identifier=requested.target_identifier
          join modeling_plan_execution_binding prior on prior.id=other.binding_id and prior.tenant_id=other.tenant_id
           and prior.plan_id=b.plan_id and prior.environment=b.environment and prior.execution_target_key=b.execution_target_key
         where requested.tenant_id=b.tenant_id and requested.binding_id=b.id and prior.id<>b.id
           and (prior.activation_required=false or exists(select 1 from modeling_pipeline_run claim
               where claim.tenant_id=prior.tenant_id and claim.execution_binding_id=prior.id
                 and claim.run_purpose='OPERATIONAL_RUN' and claim.operational_active_claim_key is not null)))
        """;

    public boolean outputActivationBlocked(String tenant,UUID plan,UUID bindingId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select " + OUTPUT_ACTIVATION_BLOCKED +
            " from modeling_plan_execution_binding b where b.tenant_id=? and b.plan_id=? and b.id=?",
            Boolean.class,tenant,plan,bindingId));
    }

    public List<FixedScopeEntry> fixedScope(String tenant,UUID plan,UUID bindingId) {
        Integer expected=jdbc.queryForObject("""
            select count(entry.id) from modeling_plan_execution_binding binding
              join modeling_plan_execution_binding_entry entry on entry.binding_id=binding.id and entry.tenant_id=binding.tenant_id
             where binding.tenant_id=? and binding.plan_id=? and binding.id=?
            """,Integer.class,tenant,plan,bindingId);
        if (expected==null || expected==0) throw new PlanExecutionException("MODEL_PLAN_BINDING_NOT_FOUND",
            "任务不存在或没有固定模型范围",Kind.NOT_FOUND);
        var rows=jdbc.query("""
            select entry.model_spec_id,definition.snapshot_json ->> 'name' as model_name,
                   entry.model_revision,entry.model_checksum,entry.implementation_id,entry.implementation_revision,
                   entry.implementation_checksum,entry.dbt_unique_id,entry.target_identifier,
                   entry.publication_kind,entry.publication_id
              from modeling_execution_binding_entry_snapshot entry
              join modeling_model_spec_revision definition on definition.tenant_id=entry.tenant_id
               and definition.model_spec_id=entry.model_spec_id and definition.revision=entry.model_revision
               and definition.content_checksum=entry.model_checksum and definition.contract_version=2
             where entry.tenant_id=? and entry.plan_id=? and entry.binding_id=? order by entry.model_spec_id
            """,(row,n) -> new FixedScopeEntry(row.getObject("model_spec_id",UUID.class),row.getString("model_name"),
                row.getInt("model_revision"),row.getString("model_checksum"),row.getObject("implementation_id",UUID.class),
                row.getInt("implementation_revision"),row.getString("implementation_checksum"),row.getString("dbt_unique_id"),
                row.getString("target_identifier"),row.getString("publication_kind"),row.getObject("publication_id",UUID.class),false),
            tenant,plan,bindingId);
        if (rows.size()!=expected) throw new PlanExecutionException("MODEL_PLAN_BINDING_SCOPE_INCOMPLETE",
            "固定任务范围的版本引用不完整，请核对部署记录",Kind.CONFLICT);
        for (var member : bindingViews(tenant,bindingId)) {
            rows.add(new FixedScopeEntry(member.modelSpecId(),member.name(),member.modelRevision(),member.modelChecksum(),null,
                member.implementationRevision(),member.implementationChecksum(),null,member.targetIdentifier(),"VIEW",null,true));
        }
        return List.copyOf(rows);
    }

    public record FixedScopeEntry(UUID modelSpecId,String modelName,int modelRevision,String modelChecksum,
        UUID implementationId,int implementationRevision,String implementationChecksum,String dbtUniqueId,
        String targetIdentifier,String publicationKind,UUID publicationId,boolean view) {}

    @Transactional
    public boolean enable(String tenant, Binding binding, String actor) {
        return jdbc.update("""
            update modeling_plan_execution_binding set activation_required=false, airflow_paused=false,
                   version=version+1, last_modified_by=?, last_modified_date=?
             where tenant_id=? and id=? and version=? and deployment_status='ACTIVE'
               and deployed_checksum=desired_deployment_checksum
            """, actor, Timestamp.from(Instant.now()), tenant, binding.id(), binding.version()) == 1;
    }

    @Transactional
    public boolean pause(String tenant, Binding binding, String actor) {
        return jdbc.update("""
            update modeling_plan_execution_binding set activation_required=true, airflow_paused=true,
                   version=version+1, last_modified_by=?, last_modified_date=?
             where tenant_id=? and id=? and version=?
            """, actor, Timestamp.from(Instant.now()), tenant, binding.id(), binding.version()) == 1;
    }

    public static String digest(List<String> parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                digest.update(part.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public record Deployment(UUID bindingId, int jobRevision, String scopeChecksum, boolean replayed) {}
    public record BindingModelInfo(UUID modelSpecId, String name, String targetIdentifier) {}
    public record PlanningBinding(UUID id, int version, int jobRevision, String scopeChecksum, boolean planningDefault,
        boolean adoptable, List<UUID> modelIds, List<UUID> writeModelIds, String bundleChecksum) {
        public PlanningBinding(UUID id, int version, int jobRevision, String scopeChecksum, boolean planningDefault,
            boolean adoptable, List<UUID> modelIds, String bundleChecksum) {
            this(id, version, jobRevision, scopeChecksum, planningDefault, adoptable, modelIds, modelIds, bundleChecksum);
        }

        public PlanningBinding(UUID id, int version, int jobRevision, String scopeChecksum, boolean planningDefault,
            boolean adoptable, List<UUID> modelIds) {
            this(id, version, jobRevision, scopeChecksum, planningDefault, adoptable, modelIds, modelIds, null);
        }
    }
    public record Binding(UUID id, int version, String environment, String target, String dagId, String status, boolean running) {}
}
