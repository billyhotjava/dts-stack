package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository.PublishedModelBinding;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Operations owns immutable deployment scopes and their independent activation state. */
@Repository
public class PlanExecutionDeploymentRepository {
    private final JdbcTemplate jdbc;

    public PlanExecutionDeploymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<UUID> publishedTargets(String tenant, UUID plan) {
        return jdbc.query("""
            select distinct on (environment, execution_target_key) id
              from modeling_model_release_candidate
             where tenant_id = ? and plan_id = ? and status = 'PUBLISHED'
             order by environment, execution_target_key, last_modified_date desc, id desc
            """, (row, n) -> row.getObject("id", UUID.class), tenant, plan);
    }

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

    public Optional<Deployment> replay(String tenant, UUID plan, UUID id, String actor, List<UUID> releaseIds) {
        var existing = jdbc.query("""
            select tenant_id, plan_id, created_by, job_revision, desired_scope_checksum
              from modeling_plan_execution_binding where id=?
            """, (row,n) -> new Replay(row.getString("tenant_id"), row.getObject("plan_id", UUID.class),
                row.getString("created_by"), row.getInt("job_revision"), row.getString("desired_scope_checksum")), id);
        if (existing.isEmpty()) return Optional.empty();
        Replay row = existing.getFirst();
        if (!tenant.equals(row.tenant()) || !plan.equals(row.plan()) || !actor.equals(row.actor())) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_ID_CONFLICT", "部署请求标识已被使用", Kind.CONFLICT);
        }
        var fixedIds = jdbc.query("""
            select published_release_id from modeling_plan_execution_binding_entry
             where tenant_id=? and binding_id=? order by published_release_id
            """, (record,n) -> record.getObject("published_release_id", UUID.class), tenant, id);
        if (!fixedIds.stream().sorted().toList().equals(releaseIds.stream().sorted().toList())) {
            throw new PlanExecutionException("MODEL_DEPLOYMENT_ID_CONFLICT", "部署请求标识对应的模型范围不一致", Kind.CONFLICT);
        }
        return Optional.of(new Deployment(id, row.revision(), row.checksum(), true));
    }

    /** The caller holds the plan write lock. A deployment id is an idempotency key, never an update key. */
    public Deployment createSnapshot(CandidateView candidate, List<PublishedModelBinding> selected,
        UUID deploymentId, String actor, Instant now, String dependencyBundleChecksum) {
        List<PublishedModelBinding> entries = selected.stream()
            .sorted(Comparator.comparing(PublishedModelBinding::modelSpecId)).toList();
        List<String> scopeParts = new ArrayList<>(List.of(dependencyBundleChecksum));
        for (PublishedModelBinding entry : entries) {
            scopeParts.addAll(List.of(entry.modelSpecId().toString(), entry.releaseId().toString(),
                Integer.toString(entry.modelRevision()), entry.dbtUniqueId(), entry.targetIdentifier(),
                entry.artifactChecksum(), entry.dependencySnapshotChecksum()));
        }
        String scopeChecksum = digest(scopeParts);
        String jobKey = digest(entries.stream().map(entry -> entry.modelSpecId().toString()).toList());
        Integer latest = jdbc.queryForObject("""
            select coalesce(max(job_revision),0) from modeling_plan_execution_binding
             where tenant_id=? and plan_id=? and environment=? and execution_target_key=? and job_key=?
            """, Integer.class, candidate.tenantId(), candidate.planId(), candidate.environment(),
            candidate.executionTargetKey(), jobKey);
        int jobRevision = Math.addExact(latest == null ? 0 : latest, 1);
        String dagId = "dts_plan_" + deploymentId.toString().replace("-", "");
        String deploymentChecksum = digest(List.of(candidate.tenantId(), candidate.planId().toString(),
            candidate.environment(), candidate.executionTargetKey(), "MANUAL_ONLY", dagId, scopeChecksum));
        jdbc.update("""
            insert into modeling_plan_execution_binding (
                id, tenant_id, plan_id, environment, execution_target_key, version,
                job_key, job_revision, dependency_bundle_checksum, schedule_mode, desired_scope_checksum, desired_deployment_checksum,
                dag_id, deployment_status, activation_required, airflow_paused,
                created_by, created_date, last_modified_by, last_modified_date
            ) values (?, ?, ?, ?, ?, 1, ?, ?, ?, 'MANUAL_ONLY', ?, ?, ?, 'DEPLOYING', true, true, ?, ?, ?, ?)
            """, deploymentId, candidate.tenantId(), candidate.planId(), candidate.environment(),
            candidate.executionTargetKey(), jobKey, jobRevision, dependencyBundleChecksum, scopeChecksum, deploymentChecksum, dagId,
            actor, Timestamp.from(now), actor, Timestamp.from(now));
        for (PublishedModelBinding entry : entries) {
            jdbc.update("""
                insert into modeling_plan_execution_binding_entry (
                    id, tenant_id, binding_id, model_spec_id, published_release_id,
                    model_revision, dbt_unique_id, target_identifier, artifact_checksum,
                    dependency_snapshot_checksum, created_date
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), candidate.tenantId(), deploymentId, entry.modelSpecId(), entry.releaseId(),
                entry.modelRevision(), entry.dbtUniqueId(), entry.targetIdentifier(), entry.artifactChecksum(),
                entry.dependencySnapshotChecksum(), Timestamp.from(now));
        }
        return new Deployment(deploymentId, jobRevision, scopeChecksum, false);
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
        return grouped.values().stream().map(group -> {
            DeploymentArtifact first = group.getFirst();
            return new CandidateArtifactEntry(first.modelId(), first.modelRevision(), first.modelChecksum(),
                first.implementationRevision(), first.implementationChecksum(), first.dbtUniqueId(),
                group.stream().map(DeploymentArtifact::artifact).toList());
        }).toList();
    }

    private record DeploymentArtifact(UUID modelId, int modelRevision, String modelChecksum,
        int implementationRevision, String implementationChecksum, String dbtUniqueId, CandidateArtifact artifact) {}
    public boolean enable(String tenant, Binding binding, String actor) {
        return jdbc.update("""
            update modeling_plan_execution_binding set activation_required=false, airflow_paused=false,
                   version=version+1, last_modified_by=?, last_modified_date=?
             where tenant_id=? and id=? and version=? and deployment_status='ACTIVE'
               and deployed_checksum=desired_deployment_checksum
            """, actor, Timestamp.from(Instant.now()), tenant, binding.id(), binding.version()) == 1;
    }

    public boolean pause(String tenant, Binding binding, String actor) {
        return jdbc.update("""
            update modeling_plan_execution_binding set activation_required=true, airflow_paused=true,
                   version=version+1, last_modified_by=?, last_modified_date=?
             where tenant_id=? and id=? and version=?
            """, actor, Timestamp.from(Instant.now()), tenant, binding.id(), binding.version()) == 1;
    }

    private static String digest(List<String> parts) {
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
    private record Replay(String tenant, UUID plan, String actor, int revision, String checksum) {}
    public record Binding(UUID id, int version, String environment, String target, String dagId, String status, boolean running) {}
}
