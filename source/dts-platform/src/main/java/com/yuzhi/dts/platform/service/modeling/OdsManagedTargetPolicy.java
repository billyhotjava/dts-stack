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
    /**
     * relationInspected says the writer looked the table up in the target catalog; objectId is the table it found
     * (absent when no such table exists). Writers that do not inspect leave both out and keep the strict rule.
     */
    public record Target(@NotBlank @Size(max=128) String database,
        @NotBlank @Pattern(regexp="[A-Za-z_][A-Za-z0-9_]{0,62}") String schema,
        @NotBlank @Pattern(regexp="[A-Za-z_][A-Za-z0-9_]{0,62}") String table,
        Boolean relationInspected,
        @Positive Long objectId) {
        public Target(String database,String schema,String table) { this(database,schema,table,null,null); }
    }
    public record Request(UUID dataSourceId,@NotEmpty @Size(max=100) List<@NotNull @Valid Target> targets) {}
    public record Decision(boolean structureMutationAllowed) {}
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
            parameters.put("k"+i,Boolean.TRUE.equals(t.relationInspected()));parameters.put("o"+i,t.objectId());
            rows.add("(cast(:d"+i+" as text),cast(:s"+i+" as text),cast(:t"+i+" as text),cast(:k"+i+" as boolean),cast(:o"+i+" as bigint))");
        }
        // An archived model no longer protects a name once its table is gone. A registered table still protects it
        // while the same physical object is there; a table recreated under that name is a different object.
        Boolean managed=jdbc.queryForObject("""
            with requested(database_name,schema_name,identifier,inspected,object_id) as (values %s)
            select exists(select 1 from modeling_ods_target t
                join requested r on (r.database_name,r.schema_name,r.identifier)=(t.database_name,t.schema_name,t.identifier)
                left join modeling_model_spec m on m.id=t.model_spec_id and m.tenant_id=t.tenant_id
              where (cast(:source as uuid) is null or t.data_source_id=cast(:source as uuid))
                and (m.status is distinct from 'ARCHIVED' or not r.inspected or t.object_id=r.object_id))
            or (:legacy and exists(select 1 from modeling_physical_relation_observation o
                join requested r on (r.database_name,r.schema_name,r.identifier)=(o.database_name,o.schema_name,o.identifier)
                join modeling_model_release_candidate c on c.id=o.release_candidate_id and c.tenant_id=o.tenant_id
                join modeling_model_spec m on m.id=o.model_spec_id and m.tenant_id=o.tenant_id
              where c.execution_target_key=:execution and o.verified=true and o.relation_exists=true
                and m.model_type='SOURCE' and m.layer='ODS'
                and (m.status is distinct from 'ARCHIVED' or not r.inspected)))
            """.formatted(String.join(",",rows)),parameters,Boolean.class);
        return new Decision(!Boolean.TRUE.equals(managed));
    }
}
