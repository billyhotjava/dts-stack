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
    public record Target(@NotBlank @Size(max=128) String database,
        @NotBlank @Pattern(regexp="[A-Za-z_][A-Za-z0-9_]{0,62}") String schema,
        @NotBlank @Pattern(regexp="[A-Za-z_][A-Za-z0-9_]{0,62}") String table) {}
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
        var tuples=new java.util.ArrayList<String>();
        for(int i=0;i<request.targets().size();i++) {
            var t=request.targets().get(i);
            parameters.put("d"+i,t.database());parameters.put("s"+i,t.schema());parameters.put("t"+i,t.table());
            tuples.add("(:d"+i+",:s"+i+",:t"+i+")");
        }
        String names=String.join(",",tuples);
        Boolean managed=jdbc.queryForObject("""
            select exists(select 1 from modeling_ods_target
              where (database_name,schema_name,identifier) in (%s)
                and (cast(:source as uuid) is null or data_source_id=cast(:source as uuid)))
            or (:legacy and exists(select 1 from modeling_physical_relation_observation o
                join modeling_model_release_candidate c on c.id=o.release_candidate_id and c.tenant_id=o.tenant_id
                join modeling_model_spec m on m.id=o.model_spec_id and m.tenant_id=o.tenant_id
              where (o.database_name,o.schema_name,o.identifier) in (%s)
                and c.execution_target_key=:execution and o.verified=true and o.relation_exists=true
                and m.model_type='SOURCE' and m.layer='ODS'))
            """.formatted(names,names),parameters,Boolean.class);
        return new Decision(!Boolean.TRUE.equals(managed));
    }
}
