package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityException;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.OpenedRun;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ModelingExecutionAuthorization {
    private final JdbcTemplate jdbc;
    private final ModelingIdentityService identities;
    private final ModelSpecWriteAccessPort access;
    private final ModelingPermissionAudit audit;
    private final DbtScopedProjectService projects;
    public ModelingExecutionAuthorization(JdbcTemplate jdbc, ModelingIdentityService identities, ModelSpecPlanWriteAccessPort access,
        ModelingPermissionAudit audit, DbtScopedProjectService projects) {
        this.jdbc=jdbc; this.identities=identities; this.access=access; this.audit=audit; this.projects=projects;
    }
    public ModelingIdentityService.Scope candidate(String tenant, UUID candidate, int version, String eventStatus) {
        List<String> actors = jdbc.query("select actor_id from modeling_model_release_candidate_command where tenant_id=? and candidate_id=? and candidate_version=? and to_status=?", (rs,n) -> rs.getString(1), tenant, candidate, version, eventStatus);
        if (actors.size()!=1) throw denied("MODELING_EXECUTION_INITIATOR_MISSING");
        return actor(tenant, actors.getFirst(), jdbc.query("select model_spec_id from modeling_model_release_candidate_entry where tenant_id=? and candidate_id=? order by model_spec_id", (rs,n) -> rs.getObject(1,UUID.class), tenant,candidate));
    }
    public ModelingIdentityService.Scope actor(String tenant, String actor, Collection<UUID> models) {
        ModelingIdentityService.Scope identity = openActor(actor);
        try { access.requireOperation(tenant, models, actor); return identity; }
        catch (ModelSpecException failure) { identity.close(); audit.denied(actor,"MODELING_OPERATION_SCOPE_DENIED",null,"MODEL_EXECUTION_AUTHORIZATION_REVOKED"); throw denied("MODEL_EXECUTION_AUTHORIZATION_REVOKED"); }
        catch (RuntimeException failure) { identity.close(); throw failure; }
    }
    public ModelingIdentityService.Scope operational(OpenedRun run) {
        List<String> actors = jdbc.query("select initiator_id from modeling_operational_run_dispatch where tenant_id=? and id=? and binding_id=? and binding_version=? and scope_checksum=? and trigger_type='MANUAL'", (rs,n) -> rs.getString(1),run.tenantId(),run.pipelineRunGroupId(),run.bindingId(),run.bindingVersion(),run.scopeChecksum());
        if (actors.size()!=1 || actors.getFirst()==null) throw denied("MODELING_EXECUTION_INITIATOR_MISSING");
        ModelingIdentityService.Scope identity=openActor(actors.getFirst());
        try {
            var snapshot = requireBindingSnapshot(run);
            if (snapshot.modelIds().isEmpty()) throw denied("MODELING_EXECUTION_SCOPE_CHANGED");
            var modelIds = new LinkedHashSet<>(snapshot.modelIds());
            if (snapshot.archivedBundle() != null) {
                var project = projects.verifyCandidateProject(snapshot.archivedBundle());
                for (var view : PlanningViewMember.read(project)) modelIds.add(view.modelSpecId());
            }
            access.requireOperation(run.tenantId(),modelIds,actors.getFirst());
            return identity;
        } catch (ModelSpecException failure) { identity.close(); audit.denied(actors.getFirst(),"MODELING_OPERATION_SCOPE_DENIED",null,"MODEL_EXECUTION_AUTHORIZATION_REVOKED"); throw denied("MODEL_EXECUTION_AUTHORIZATION_REVOKED"); }
        catch (RuntimeException failure) { identity.close(); throw failure; }
    }
    ModelingIdentityService.Scope system(OpenedRun run) {
        if (!"CRON".equals(run.triggerType())) throw denied("MODELING_SYSTEM_SCOPE_INVALID");
        requireBindingSnapshot(run);
        return ModelingSystemExecution.open(run.tenantId(),run.planId());
    }
    private record BindingSnapshot(List<UUID> modelIds, String archivedBundle) {}

    private BindingSnapshot requireBindingSnapshot(OpenedRun run) {
        var snapshots=jdbc.query("""
            select case when binding.desired_scope_checksum=dispatch.scope_checksum then array(
                       select m.model_spec_id from modeling_execution_binding_member m
                       where m.tenant_id=dispatch.tenant_id and m.binding_id=dispatch.binding_id)
                   else array(
                       select e.model_spec_id from modeling_execution_binding_entry_archive e
                       where e.tenant_id=dispatch.tenant_id and e.binding_id=dispatch.binding_id
                         and e.scope_checksum=dispatch.scope_checksum and e.plan_id=binding.plan_id)
                   end as model_ids, archived.dependency_bundle_checksum
              from modeling_operational_run_dispatch dispatch
              join modeling_plan_execution_binding binding
                on binding.id=dispatch.binding_id and binding.tenant_id=dispatch.tenant_id
               and binding.execution_target_key=dispatch.execution_target_key
              left join modeling_execution_binding_scope_archive archived
                on binding.desired_scope_checksum<>dispatch.scope_checksum
               and archived.tenant_id=dispatch.tenant_id and archived.binding_id=dispatch.binding_id
               and archived.scope_checksum=dispatch.scope_checksum
             where dispatch.tenant_id=? and dispatch.id=? and dispatch.binding_id=?
               and dispatch.binding_version=? and dispatch.scope_checksum=? and binding.plan_id=?
               and ((binding.desired_scope_checksum=dispatch.scope_checksum and not exists
                    (select 1 from modeling_binding_view_import i where i.binding_id=binding.id))
                    or archived.dependency_bundle_checksum is not null)
               and binding.deployment_status='ACTIVE' and binding.deployed_checksum=binding.desired_deployment_checksum
            """, (rs,n) -> new BindingSnapshot(List.of((UUID[]) rs.getArray("model_ids").getArray()),
                rs.getString("dependency_bundle_checksum")),run.tenantId(),run.pipelineRunGroupId(),
            run.bindingId(),run.bindingVersion(),run.scopeChecksum(),run.planId());
        if (snapshots.size()!=1) throw denied("MODELING_EXECUTION_SCOPE_CHANGED");
        return snapshots.getFirst();
    }
    private ModelingIdentityService.Scope openActor(String actor) {
        try { return identities.openCurrentUser(actor); }
        catch (ModelingIdentityException failure) {
            if (failure.status() == 503) throw failure;
            audit.denied(actor,"MODELING_OPERATION_SCOPE_DENIED",null,"MODEL_EXECUTION_AUTHORIZATION_REVOKED");
            throw denied("MODEL_EXECUTION_AUTHORIZATION_REVOKED");
        }
    }
    private static ModelingIdentityException denied(String code) { return new ModelingIdentityException(403,code,"后台任务授权或执行范围已失效"); }
}
