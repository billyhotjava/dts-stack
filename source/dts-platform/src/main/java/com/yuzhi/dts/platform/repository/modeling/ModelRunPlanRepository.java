package com.yuzhi.dts.platform.repository.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Immutable admission documents. Execution and its success facts remain in modeling_pipeline_run. */
@Repository
public class ModelRunPlanRepository {
    private static final Logger LOG = LoggerFactory.getLogger(ModelRunPlanRepository.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public ModelRunPlanRepository(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }

    public record Scope(UUID planId, UUID bindingId, int bindingVersion, String environment, String targetKey,
                        String scopeChecksum, String deploymentChecksum, String bundleChecksum,
                        List<CandidateArtifactEntry> entries,
                        List<ModelMaterializationSourceSnapshotRepository.InputSnapshot> inputs) {}

    @Transactional(readOnly=true)
    public List<FixedSettings> fixedSettings(String tenant,UUID plan,UUID binding) {
        return jdbc.query("""
            select model_spec_id,ownership,settings_json::text from modeling_execution_binding_entry_snapshot
             where tenant_id=? and plan_id=? and binding_id=? order by model_spec_id
            """,(row,n) -> new FixedSettings(row.getObject(1,UUID.class),row.getString(2),row.getString(3)),tenant,plan,binding);
    }

    public record FixedSettings(UUID modelSpecId,String ownership,String settingsJson) {}

    @Transactional(readOnly = true,isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Scope scope(String tenant, UUID plan, UUID binding) {
        var headers = jdbc.query("""
            select id,plan_id,version,environment,execution_target_key,desired_scope_checksum,
                   desired_deployment_checksum,dependency_bundle_checksum
              from modeling_plan_execution_binding
             where tenant_id=? and plan_id=? and id=? and deployment_status='ACTIVE'
               and desired_deployment_checksum=deployed_checksum
            """, (r,n) -> new Scope(r.getObject("plan_id",UUID.class),r.getObject("id",UUID.class),r.getInt("version"),
                r.getString("environment"),r.getString("execution_target_key"),r.getString("desired_scope_checksum"),
                r.getString("desired_deployment_checksum"),r.getString("dependency_bundle_checksum"),List.of(),List.of()),
            tenant,plan,binding);
        if (headers.isEmpty()) throw conflict("加工任务未部署或已变化，请先核对任务版本");
        Scope header = headers.getFirst();
        var roots = jdbc.query("""
            select tenant_id,plan_id,model_spec_id,model_revision,model_checksum,input_mode,
                   inputs_json::text,source_refs_json,implementation_revision,implementation_checksum,dbt_unique_id
              from modeling_execution_binding_entry_snapshot
             where tenant_id=? and plan_id=? and binding_id=? and environment=? and execution_target_key=?
             order by model_spec_id limit 101
            """, (r,n) -> new ModelMaterializationSourceSnapshotRepository.InputSnapshot(r.getString("tenant_id"),
                r.getObject("plan_id",UUID.class),r.getObject("model_spec_id",UUID.class),r.getInt("model_revision"),
                r.getString("model_checksum"),r.getString("input_mode"),r.getString("inputs_json"),
                r.getString("source_refs_json"),r.getInt("implementation_revision"),r.getString("implementation_checksum"),
                r.getString("dbt_unique_id")), tenant,plan,binding,header.environment(),header.targetKey());
        if (roots.isEmpty() || roots.size()>100) throw conflict("单个运行计划必须包含1至100个模型");
        var rows = jdbc.query("""
            select e.model_spec_id,a.path,a.content_checksum,a.content,a.node_kind,a.materialization,
                   cfg.content as execution_settings
              from modeling_execution_binding_entry_snapshot e
              join modeling_dbt_artifact a on a.model_spec_id=e.model_spec_id and a.revision=e.model_revision
               and a.model_checksum=e.model_checksum and a.implementation_revision=e.implementation_revision
               and a.ownership=e.ownership
               and (a.status='COMPILED'
                    or (a.status='IMPORTED' and a.node_kind in ('STG','EPHEMERAL') and lower(a.path) like 'models/%.sql')
                    or (a.status='IMPORTED' and a.node_kind='SOURCE' and a.artifact_type='SCHEMA'
                        and position('models/_dts_import_sources/' in lower(a.path))=1))
               and (a.artifact_type in ('SQL','STG_SQL')
                    or (a.artifact_type='SCHEMA' and (lower(a.path) like '%.yml' or lower(a.path) like '%.yaml'
                        or (a.status='COMPILED' and a.node_kind='MODEL' and a.dbt_unique_id=e.dbt_unique_id
                            and lower(a.path) like 'models/%.sql#schema'))))
              left join modeling_dbt_artifact cfg on cfg.model_spec_id=a.model_spec_id and cfg.revision=a.revision
               and cfg.model_checksum=a.model_checksum and cfg.implementation_revision=a.implementation_revision
               and cfg.ownership=a.ownership and cfg.artifact_type='CONFIG' and cfg.status in ('COMPILED','IMPORTED')
               and (cfg.dbt_unique_id=a.dbt_unique_id or cfg.path='.dts/dbt-project-bundle.json')
             where e.tenant_id=? and e.plan_id=? and e.binding_id=? and e.environment=? and e.execution_target_key=?
             order by e.model_spec_id,a.path,a.id limit 5001
            """, (r,n) -> Map.entry(r.getObject("model_spec_id",UUID.class),new CandidateArtifact(r.getString("path"),
                r.getString("content_checksum"),r.getString("content"),r.getString("node_kind"),r.getString("materialization"),
                DbtArtifactExecutionSettings.read(r.getString("execution_settings"),r.getString("path")))),
            tenant,plan,binding,header.environment(),header.targetKey());
        if (rows.size()>5000) throw conflict("任务编译文件过多，请缩小运行范围");
        Map<UUID,Map<String,CandidateArtifact>> grouped = new LinkedHashMap<>();
        long bytes = 0;
        for (var row : rows) {
            var artifact = row.getValue();
            bytes += artifact.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (bytes>100*1024*1024) throw conflict("运行计划的编译文件超过容量限制");
            var old = grouped.computeIfAbsent(row.getKey(),ignored -> new LinkedHashMap<>()).putIfAbsent(artifact.path(),artifact);
            if (old != null && !old.equals(artifact)) throw conflict("同一模型存在冲突的编译文件");
        }
        List<CandidateArtifactEntry> entries = new ArrayList<>();
        for (var root : roots) {
            var artifacts = grouped.get(root.modelSpecId());
            if (artifacts==null || artifacts.isEmpty()) throw conflict("固定模型版本缺少编译结果");
            entries.add(new CandidateArtifactEntry(root.modelSpecId(),root.modelRevision(),root.modelChecksum(),
                root.implementationRevision(),root.implementationChecksum(),root.dbtUniqueId(),List.copyOf(artifacts.values())));
        }
        var resolved = ImportedDbtTechnicalDependencies.attach(jdbc, tenant, plan, List.copyOf(entries),
            ModelRunPlanRepository::conflict);
        return new Scope(plan,binding,header.bindingVersion(),header.environment(),header.targetKey(),header.scopeChecksum(),
            header.deploymentChecksum(),header.bundleChecksum(),resolved,List.copyOf(roots));
    }

    public record RecomputeEvidence(String environment, String targetKey, String bundleChecksum, List<RecomputeModel> models) {}

    public record RecomputeModel(UUID modelSpecId, String name, int modelRevision, String modelChecksum,
        int implementationRevision, String implementationChecksum, Instant lastSucceededAt, View lastPlan,
        boolean lastVersionMatches, boolean lastScopeMatches) {}

    /** Read the fixed deployment and its latest per-model data evidence without loading SQL artifacts. */
    @Transactional(readOnly = true)
    public RecomputeEvidence recomputeEvidence(String tenant, UUID plan, UUID binding) {
        return jdbc.query("""
            select b.environment, b.execution_target_key, b.dependency_bundle_checksum, e.model_spec_id,
                   coalesce(model.name, e.target_identifier) as model_name, current_pin.model_revision,
                   current_pin.model_checksum, current_pin.implementation_revision, current_pin.implementation_checksum,
                   case when rp.id is not null then coalesce(last_write.finished_date, last_write.last_modified_date) end as succeeded_at,
                   rp.id as run_plan_id, rp.document::text as plan_document,
                   rp.id is not null and current_pin.model_revision = last_write.model_revision
                       and current_pin.model_checksum = last_write.model_checksum
                       and current_pin.implementation_revision = last_write.implementation_revision
                       and current_pin.implementation_checksum = last_write.implementation_checksum
                       and current_pin.dbt_unique_id = historical_pin.dbt_unique_id
                       and current_pin.target_identifier = historical_pin.target_identifier as version_matches,
                   rp.id is not null and b.desired_scope_checksum = last_write.scope_checksum
                       and b.dependency_bundle_checksum = rp.document ->> 'bundleChecksum' as scope_matches
              from modeling_plan_execution_binding b
              left join modeling_plan_execution_binding_entry e on e.tenant_id = b.tenant_id and e.binding_id = b.id
              left join modeling_execution_binding_entry_snapshot current_pin
                on current_pin.tenant_id = e.tenant_id and current_pin.entry_id = e.id
               and current_pin.binding_id = b.id and current_pin.plan_id = b.plan_id
               and current_pin.environment = b.environment and current_pin.execution_target_key = b.execution_target_key
              left join modeling_model_spec model on model.tenant_id = e.tenant_id and model.id = e.model_spec_id
              left join lateral (
                   select p.* from modeling_pipeline_run p
                     join modeling_operational_run_dispatch d on d.tenant_id = p.tenant_id and d.id = p.pipeline_run_group_id
                      and d.binding_id = p.execution_binding_id and d.binding_version = p.binding_version
                      and d.scope_checksum = p.scope_checksum and d.target_name = p.target
                    where p.tenant_id = b.tenant_id and p.plan_id = b.plan_id and p.model_spec_id = e.model_spec_id
                      and p.execution_binding_id = b.id and p.environment = b.environment
                      and d.execution_target_key = b.execution_target_key and p.run_purpose = 'OPERATIONAL_RUN'
                      and p.status = 'SUCCEEDED'
                      and not exists (select 1 from modeling_run_plan trial
                           where trial.tenant_id = p.tenant_id and trial.plan_id = p.plan_id
                             and trial.consumed_run_group_id = p.pipeline_run_group_id
                             and trial.binding_id = p.execution_binding_id and trial.binding_version = p.binding_version
                             and trial.checksum = trial.document ->> 'checksum'
                             and trial.document -> 'request' ->> 'mode' = 'TRIAL')
                    order by coalesce(p.finished_date, p.last_modified_date) desc, p.id desc limit 1
              ) last_write on true
              left join modeling_execution_binding_dispatch_entry_snapshot historical_pin
                on historical_pin.tenant_id = b.tenant_id and historical_pin.binding_id = b.id
               and historical_pin.plan_id = b.plan_id and historical_pin.environment = b.environment
               and historical_pin.execution_target_key = b.execution_target_key and historical_pin.scope_checksum = last_write.scope_checksum
               and historical_pin.model_spec_id = e.model_spec_id and historical_pin.model_revision = last_write.model_revision
               and historical_pin.model_checksum = last_write.model_checksum
               and historical_pin.implementation_revision = last_write.implementation_revision
               and historical_pin.implementation_checksum = last_write.implementation_checksum
               and split_part(historical_pin.dbt_unique_id, '.', 3) = last_write.dbt_selector
              left join lateral (
                   select o.* from modeling_physical_relation_observation o
                    where o.tenant_id = b.tenant_id and o.pipeline_run_id = last_write.id
                    order by o.observation_attempt desc, o.created_date desc, o.id desc limit 1
              ) proof on proof.verified and proof.relation_exists and proof.metadata_checksum is not null
                        and proof.pipeline_run_group_id = last_write.pipeline_run_group_id
                        and proof.execution_binding_id = last_write.execution_binding_id and proof.binding_version = last_write.binding_version
                        and proof.model_spec_id = last_write.model_spec_id and proof.model_revision = last_write.model_revision
                        and proof.model_checksum = last_write.model_checksum and proof.implementation_revision = last_write.implementation_revision
                        and proof.implementation_checksum = last_write.implementation_checksum and proof.dbt_invocation_id = last_write.dbt_invocation_id
                        and proof.scoped_bundle_checksum = last_write.scoped_bundle_checksum and proof.run_purpose = last_write.run_purpose
                        and proof.identifier = historical_pin.target_identifier
              left join modeling_run_plan rp on current_pin.entry_id is not null and proof.id is not null
                        and rp.tenant_id = b.tenant_id and rp.plan_id = b.plan_id
                        and rp.binding_id = b.id and rp.binding_version = last_write.binding_version
                        and rp.consumed_run_group_id = last_write.pipeline_run_group_id
                        and rp.checksum = rp.document ->> 'checksum' and rp.id::text = rp.document ->> 'id'
                        and rp.plan_id::text = rp.document ->> 'planId' and rp.binding_id::text = rp.document ->> 'bindingId'
                        and rp.binding_version::text = rp.document ->> 'bindingVersion'
                        and last_write.scope_checksum = rp.document ->> 'scopeChecksum'
                        and b.environment = rp.document ->> 'environment' and b.execution_target_key = rp.document ->> 'targetKey'
                        and proof.database_name = rp.document #>> '{target,database}'
                        and proof.data_source_id::text = rp.document #>> '{target,dataSourceId}'
                        and rp.document -> 'request' ->> 'mode' in ('INITIALIZE', 'INCREMENTAL', 'BACKFILL')
             where b.tenant_id = ? and b.plan_id = ? and b.id = ? and b.deployment_status = 'ACTIVE'
               and b.desired_deployment_checksum = b.deployed_checksum
             order by e.model_spec_id limit 101
            """, rows -> {
                if (!rows.next()) throw new ModelSpecException("MODEL_RUN_RECOMPUTE_SCOPE_NOT_FOUND", "未找到已部署的加工任务",
                    ModelSpecException.Kind.NOT_FOUND);
                String bundleChecksum = rows.getString("dependency_bundle_checksum");
                String environment = rows.getString("environment");
                String targetKey = rows.getString("execution_target_key");
                List<RecomputeModel> models = new ArrayList<>();
                Map<UUID, Optional<View>> decodedPlans = new LinkedHashMap<>();
                do {
                    UUID model = rows.getObject("model_spec_id", UUID.class);
                    if (model == null) break;
                    UUID runPlan = rows.getObject("run_plan_id", UUID.class);
                    if (runPlan != null && !decodedPlans.containsKey(runPlan)) {
                        try {
                            decodedPlans.put(runPlan, Optional.of(json.readValue(rows.getString("plan_document"), View.class)));
                        } catch (JsonProcessingException invalid) {
                            LOG.warn("event=model_recompute_plan_document_invalid planId={} failureType={}", runPlan, invalid.getClass().getSimpleName());
                            decodedPlans.put(runPlan, Optional.empty());
                        }
                    }
                    View lastPlan = runPlan == null ? null : decodedPlans.get(runPlan).orElse(null);
                    var succeededAt = rows.getTimestamp("succeeded_at");
                    models.add(new RecomputeModel(model, rows.getString("model_name"), rows.getInt("model_revision"),
                        rows.getString("model_checksum"), rows.getInt("implementation_revision"), rows.getString("implementation_checksum"),
                        lastPlan == null || succeededAt == null ? null : succeededAt.toInstant(), lastPlan,
                        lastPlan != null && rows.getBoolean("version_matches"), lastPlan != null && rows.getBoolean("scope_matches")));
                } while (rows.next());
                if (models.isEmpty() || models.size() > 100) throw conflict("单个运行计划必须包含1至100个模型");
                return new RecomputeEvidence(environment, targetKey, bundleChecksum, List.copyOf(models));
            }, tenant, plan, binding);
    }

    public Optional<View> find(String tenant, UUID plan, UUID id) {
        return jdbc.query("select document::text,consumed_run_group_id from modeling_run_plan where tenant_id=? and plan_id=? and id=?",
            (r,n) -> {
                View value = read(r.getString(1));
                return new View(value.id(),value.planId(),value.bindingId(),value.bindingVersion(),value.environment(),
                    value.targetKey(),value.target(),value.scopeChecksum(),value.deploymentChecksum(),value.bundleChecksum(),value.checksum(),
                    value.request(),value.inputs(),value.upstreams(),value.estimates(),value.createdAt(),value.expiresAt(),r.getObject(2,UUID.class));
            },tenant,plan,id).stream().findFirst();
    }

    public void narrowSchedulePolicy(String tenant, UUID binding, String oldScope, String oldBundle,
        String nextScope, String nextBundle, java.util.Set<UUID> sources) {
        jdbc.update("""
            update modeling_plan_execution_binding b set run_policy=run_policy || jsonb_build_object(
                'scopeChecksum',?::text,'bundleChecksum',?::text,'sources',coalesce((
                    select jsonb_agg(item order by n) from jsonb_array_elements(b.run_policy->'sources')
                    with ordinality as s(item,n) where (item->>'sourceBindingId')::uuid=any(?::uuid[])
                ),'[]'::jsonb))
             where tenant_id=? and id=? and run_policy->>'scopeChecksum'=? and run_policy->>'bundleChecksum'=?
            """,nextScope,nextBundle,new org.springframework.jdbc.support.SqlArrayValue("uuid",sources.toArray()),
            tenant,binding,oldScope,oldBundle);
    }

    public record SourceTask(UUID sourceBindingId, long taskId, ModelRunPlanContract.DateRange range) {}
    public record Policy(String scopeChecksum,String bundleChecksum,String environment,String targetKey,
        ModelRunPlanContract.Mode mode,List<SourceTask> sources,ModelRunPlanContract.DateRange outputRange,
        ModelRunPlanContract.Budget budget,String replacementReason,ModelRunPlanContract.ChangeIntent changeIntent) {
        public Policy(String scopeChecksum,String bundleChecksum,String environment,String targetKey,
            ModelRunPlanContract.Mode mode,List<SourceTask> sources,ModelRunPlanContract.DateRange outputRange,
            ModelRunPlanContract.Budget budget,String replacementReason) {
            this(scopeChecksum,bundleChecksum,environment,targetKey,mode,sources,outputRange,budget,replacementReason,null);
        }
    }

    @Transactional
    public void savePolicy(String tenant, View plan) {
        var policy = new Policy(plan.scopeChecksum(),plan.bundleChecksum(),plan.environment(),plan.targetKey(),plan.request().mode(),
            plan.request().sources().stream().map(s -> new SourceTask(s.sourceBindingId(),s.ingestionTaskId(),s.range())).toList(),
            plan.request().outputRange(),plan.request().budget(),plan.request().replacementReason(),plan.request().changeIntent());
        int count=jdbc.update("""
            update modeling_plan_execution_binding set run_policy=?::jsonb,version=version+1,last_modified_date=?
            where tenant_id=? and id=? and plan_id=? and version=? and desired_scope_checksum=?
              and dependency_bundle_checksum=? and deployment_status='ACTIVE'
            """,write(policy),java.sql.Timestamp.from(java.time.Instant.now()),tenant,plan.bindingId(),plan.planId(),
            plan.bindingVersion(),plan.scopeChecksum(),plan.bundleChecksum());
        if(count!=1) throw new com.yuzhi.dts.platform.service.modeling.ModelSpecException("MODEL_RUN_POLICY_STALE",
            "任务版本已变化，请重新计划后保存定时配置",com.yuzhi.dts.platform.service.modeling.ModelSpecException.Kind.CONFLICT);
    }

    public Optional<Policy> policy(String tenant,UUID binding) {
        return jdbc.query("select run_policy::text from modeling_plan_execution_binding where tenant_id=? and id=? and run_policy is not null",
            (row,n) -> decodePolicy(row.getString(1)),tenant,binding).stream().findFirst();
    }
    private Policy decodePolicy(String value) {
        try { return json.readValue(value,Policy.class); }
        catch(com.fasterxml.jackson.core.JsonProcessingException failure) { throw new IllegalStateException("Invalid stored runtime policy",failure); }
    }

    public Optional<View> findByGroup(UUID group) {
        return jdbc.query("select document::text from modeling_run_plan where consumed_run_group_id=?",
            (r,n) -> read(r.getString(1)),group).stream().findFirst();
    }

    @Transactional
    public View lock(String tenant,UUID plan,UUID id) {
        jdbc.queryForObject("select id from modeling_run_plan where tenant_id=? and plan_id=? and id=? for update",
            UUID.class,tenant,plan,id);
        return find(tenant,plan,id).orElseThrow();
    }

    @Transactional
    public void save(String tenant, String actor, View value) {
        jdbc.update("""
            insert into modeling_run_plan(id,tenant_id,plan_id,binding_id,binding_version,checksum,document,created_by,created_at,expires_at)
            values(?,?,?,?,?,?,?::jsonb,?,?,?) on conflict(id) do nothing
            """, value.id(),tenant,value.planId(),value.bindingId(),value.bindingVersion(),value.checksum(),write(value),actor,
            java.sql.Timestamp.from(value.createdAt()),java.sql.Timestamp.from(value.expiresAt()));
    }

    @Transactional
    public boolean consume(String tenant, UUID id, String checksum, UUID group, Instant now) {
        return jdbc.update("""
            update modeling_run_plan set consumed_run_group_id=? where tenant_id=? and id=? and checksum=?
             and (consumed_run_group_id=? or (consumed_run_group_id is null and expires_at>?))
            """,group,tenant,id,checksum,group,java.sql.Timestamp.from(now))==1;
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("Unable to encode run plan",failure); }
    }
    private View read(String value) {
        try { return json.readValue(value,View.class); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("Invalid stored run plan",failure); }
    }
    private static ModelSpecException conflict(String message) {
        return new ModelSpecException("MODEL_RUN_PLAN_SCOPE_CHANGED",message,ModelSpecException.Kind.CONFLICT);
    }
}
