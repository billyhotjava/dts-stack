package com.yuzhi.dts.platform.service.modeling;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;

/** Internal deny-only policy: an unbound writer cannot change a canonical model's target. */
@Service
public class OdsManagedTargetPolicy {
    private final NamedParameterJdbcTemplate jdbc;
    private final DbtConfigService config;
    private final ModelMaterializationProperties properties;
    public OdsManagedTargetPolicy(JdbcTemplate jdbc,DbtConfigService config,ModelMaterializationProperties properties) {
        this.jdbc=new NamedParameterJdbcTemplate(jdbc);this.config=config;this.properties=properties;
    }
    /** Older writers may still send relationInspected/objectId; they are ignored. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Target(@NotBlank @Size(max=128) String database,
        @NotBlank @Pattern(regexp="[A-Za-z_][A-Za-z0-9_]{0,62}") String schema,
        @NotBlank @Pattern(regexp="[A-Za-z_][A-Za-z0-9_]{0,62}") String table) {}
    public record Request(UUID dataSourceId,@NotEmpty @Size(max=100) List<@NotNull @Valid Target> targets, Long taskId) {
        public Request(UUID dataSourceId,List<Target> targets) {this(dataSourceId,targets,null);}
    }
    public record Decision(boolean structureMutationAllowed, Long compatibleWriteObjectId) {}
    public Decision inspect(Request request) {
        if(request==null || request.targets()==null || request.targets().isEmpty() || request.targets().size()>100)
            throw new IllegalArgumentException("ODS_TARGET_IDENTITY_REQUIRED");
        // One bounded query, without returning model IDs, ownership or another department's details.
        var parameters=new java.util.HashMap<String,Object>();
        parameters.put("source",request.dataSourceId());parameters.put("execution",properties.getExecutionTargetKey());
        UUID runtimeSource=config.loadRuntimeConfig().targetDataSourceId();
        parameters.put("legacy",request.dataSourceId()==null || request.dataSourceId().equals(runtimeSource));
        var rows=new java.util.ArrayList<String>();
        for(int i=0;i<request.targets().size();i++) {
            var t=request.targets().get(i);
            parameters.put("d"+i,t.database());parameters.put("s"+i,t.schema());parameters.put("t"+i,t.table());
            rows.add("(cast(:d"+i+" as text),cast(:s"+i+" as text),cast(:t"+i+" as text))");
        }
        // A live owner or an active rebuild protects the target; otherwise a deleted model holds nothing.
        Boolean managed=jdbc.queryForObject("""
            with requested(database_name,schema_name,identifier) as (values %s)
            select exists(select 1 from modeling_ods_target t
                join requested r on (r.database_name,r.schema_name,r.identifier)=(t.database_name,t.schema_name,t.identifier)
              where (cast(:source as uuid) is null or t.data_source_id=cast(:source as uuid))
                and (not %s or exists(select 1 from modeling_ods_rebuild j
                    where j.target_id=t.id and j.state='ACTIVE')))
            or (:legacy and exists(select 1 from modeling_physical_relation_observation o
                join requested r on (r.database_name,r.schema_name,r.identifier)=(o.database_name,o.schema_name,o.identifier)
                join modeling_model_release_candidate c on c.id=o.release_candidate_id and c.tenant_id=o.tenant_id
                join modeling_model_spec m on m.id=o.model_spec_id and m.tenant_id=o.tenant_id
              where c.execution_target_key=:execution and o.verified=true and o.relation_exists=true
                and m.model_type='SOURCE' and m.layer='ODS'
                and not exists (select 1 from modeling_ods_preparation a where a.tenant_id=o.tenant_id
                     and a.candidate_id=c.id and a.model_spec_id=o.model_spec_id and a.state='SUCCEEDED'
                     and a.expected_json->'review'->>'decision'='OBSERVE')))
            """.formatted(String.join(",",rows),
                com.yuzhi.dts.platform.repository.modeling.OdsPreparationRepository.ownerDeleted("t")),parameters,Boolean.class);
        Long objectId = null;
        if (Boolean.TRUE.equals(managed) && request.dataSourceId()!=null && request.taskId()!=null && request.targets().size()==1) {
            parameters.put("task",request.taskId().toString());
            objectId = jdbc.queryForObject("""
                select max(t.object_id) from modeling_ods_target t
                 where t.data_source_id=cast(:source as uuid) and t.execution_target_key=:execution
                   and (t.database_name,t.schema_name,t.identifier)=(:d0,:s0,:t0)
                   and not exists(select 1 from modeling_ods_rebuild j where j.target_id=t.id and j.state='ACTIVE')
                   and exists(select 1 from modeling_ods_preparation a where a.tenant_id=t.tenant_id
                       and a.model_spec_id=t.model_spec_id and a.state='SUCCEEDED'
                       and a.original_object_id=t.object_id and a.expected_json->>'effectiveVersion'=t.physical_version::text
                       and a.expected_json->>'dataSourceId'=t.data_source_id::text
                       and a.expected_json->>'databaseName'=t.database_name and a.expected_json->>'schemaName'=t.schema_name
                       and a.expected_json->>'tableName'=t.identifier
                       and jsonb_exists(a.expected_json->'existingSourceTaskIds',:task))
                """,parameters,Long.class);
        }
        return new Decision(!Boolean.TRUE.equals(managed),objectId);
    }
}
