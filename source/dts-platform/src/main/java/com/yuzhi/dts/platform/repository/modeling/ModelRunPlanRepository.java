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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Immutable admission documents. Execution and its success facts remain in modeling_pipeline_run. */
@Repository
public class ModelRunPlanRepository {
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
        return new Scope(plan,binding,header.bindingVersion(),header.environment(),header.targetKey(),header.scopeChecksum(),
            header.deploymentChecksum(),header.bundleChecksum(),List.copyOf(entries),List.copyOf(roots));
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

    public View lock(String tenant,UUID plan,UUID id) {
        jdbc.queryForObject("select id from modeling_run_plan where tenant_id=? and plan_id=? and id=? for update",
            UUID.class,tenant,plan,id);
        return find(tenant,plan,id).orElseThrow();
    }

    public void save(String tenant, String actor, View value) {
        jdbc.update("""
            insert into modeling_run_plan(id,tenant_id,plan_id,binding_id,binding_version,checksum,document,created_by,created_at,expires_at)
            values(?,?,?,?,?,?,?::jsonb,?,?,?) on conflict(id) do nothing
            """, value.id(),tenant,value.planId(),value.bindingId(),value.bindingVersion(),value.checksum(),write(value),actor,
            java.sql.Timestamp.from(value.createdAt()),java.sql.Timestamp.from(value.expiresAt()));
    }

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
