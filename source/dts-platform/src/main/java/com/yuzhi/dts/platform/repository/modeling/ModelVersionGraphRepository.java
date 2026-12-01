package com.yuzhi.dts.platform.repository.modeling;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Graph projection over fixed task entries or a selected run's own rows; never joins a historical run to today's task scope. */
@Repository
public class ModelVersionGraphRepository {
    public record Binding(UUID id,int version,int jobRevision,String environment,String targetKey,String status,
        String desiredChecksum,String deployedChecksum) {}
    public record RunChoice(UUID id,int bindingVersion,String status,Instant observedAt) {}
    public record RunContext(String mode,String rangeJson,String planChecksum,int bindingVersion,String environment,String targetKey) {}
    public record Row(UUID modelId,int revision,String checksum,Integer implementationRevision,String implementationChecksum,
        String inputMode,String inputsJson,String dbtUniqueId,String targetIdentifier,String status,UUID invocationId,
        String bundleChecksum,boolean artifactMetadataVerified,Instant observedAt) {}
    private final JdbcTemplate jdbc;
    public ModelVersionGraphRepository(JdbcTemplate platformJdbc) {
        jdbc=new JdbcTemplate(Objects.requireNonNull(platformJdbc.getDataSource())); jdbc.setQueryTimeout(5);
    }
    public List<Binding> bindings(String tenant,UUID plan) {
        return jdbc.query("""
            select id,version,job_revision,environment,execution_target_key,deployment_status,desired_deployment_checksum,deployed_checksum
              from modeling_plan_execution_binding where tenant_id=? and plan_id=? order by id limit 101
            """,(row,n)->new Binding(row.getObject("id",UUID.class),row.getInt("version"),row.getInt("job_revision"),row.getString("environment"),
            row.getString("execution_target_key"),row.getString("deployment_status"),row.getString("desired_deployment_checksum"),row.getString("deployed_checksum")),tenant,plan);
    }
    public Optional<Binding> binding(String tenant,UUID plan,UUID binding) {
        return jdbc.query("""
            select id,version,job_revision,environment,execution_target_key,deployment_status,desired_deployment_checksum,deployed_checksum
              from modeling_plan_execution_binding where tenant_id=? and plan_id=? and id=?
            """,(row,n)->new Binding(row.getObject("id",UUID.class),row.getInt("version"),row.getInt("job_revision"),row.getString("environment"),
            row.getString("execution_target_key"),row.getString("deployment_status"),row.getString("desired_deployment_checksum"),row.getString("deployed_checksum")),tenant,plan,binding).stream().findFirst();
    }
    public List<RunChoice> runs(String tenant,UUID binding) {
        return jdbc.query("""
            select id,binding_version,status,last_modified_at from modeling_operational_run_dispatch
             where tenant_id=? and binding_id=? order by created_at desc,id desc limit 20
            """,(row,n)->new RunChoice(row.getObject("id",UUID.class),row.getInt("binding_version"),row.getString("status"),row.getTimestamp("last_modified_at").toInstant()),tenant,binding);
    }
    public boolean runExists(String tenant,UUID binding,UUID group) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from modeling_operational_run_dispatch where tenant_id=? and binding_id=? and id=?)",Boolean.class,tenant,binding,group));
    }
    public Optional<RunContext> runContext(String tenant,UUID binding,UUID group) {
        var result=jdbc.query("""
            select distinct rp.document -> 'request' ->> 'mode' as mode,(rp.document -> 'request' -> 'outputRange')::text as range_json,rp.checksum,
                   d.binding_version,p.environment,d.execution_target_key
              from modeling_operational_run_dispatch d left join modeling_run_plan rp on rp.tenant_id=d.tenant_id and rp.consumed_run_group_id=d.id
              left join modeling_pipeline_run p on p.tenant_id=d.tenant_id and p.pipeline_run_group_id=d.id
               and p.execution_binding_id=d.binding_id and p.binding_version=d.binding_version and p.run_purpose='OPERATIONAL_RUN'
             where d.tenant_id=? and d.binding_id=? and d.id=? limit 2
            """,(row,n)->new RunContext(row.getString("mode"),row.getString("range_json"),row.getString("checksum"),row.getInt("binding_version"),
            row.getString("environment"),row.getString("execution_target_key")),tenant,binding,group);
        if (result.size()>1) throw new IllegalStateException("Run graph has inconsistent frozen environments");
        return result.stream().findFirst();
    }
    public List<Row> deployment(String tenant,UUID binding) {
        return jdbc.query("""
            select e.model_spec_id,e.model_revision,case when e.member_role='VIEW' then e.model_checksum else s.model_checksum end as model_checksum,
                   case when e.member_role='VIEW' then e.implementation_revision else s.implementation_revision end as implementation_revision,
                   case when e.member_role='VIEW' then e.implementation_checksum else s.implementation_checksum end as implementation_checksum,
                   s.input_mode,s.inputs_json::text,e.dbt_unique_id,e.target_identifier,b.deployment_status as node_status,
                   null::uuid as invocation_id,b.dependency_bundle_checksum as bundle_checksum,false as metadata_verified,b.last_modified_date as observed_at
              from modeling_execution_binding_member e join modeling_plan_execution_binding b on b.tenant_id=e.tenant_id and b.id=e.binding_id
              left join modeling_execution_binding_entry_snapshot s on s.tenant_id=e.tenant_id and s.entry_id=e.entry_id
             where e.tenant_id=? and e.binding_id=? order by e.model_spec_id limit 501
            """,this::row,tenant,binding);
    }
    public List<Row> run(String tenant,UUID binding,UUID group) {
        return jdbc.query("""
            select p.model_spec_id,p.model_revision,p.model_checksum,p.implementation_revision,p.implementation_checksum,
                   r.input_mode,r.inputs_json::text,p.dbt_selector as dbt_unique_id,
                   observation.identifier as target_identifier,p.status as node_status,p.dbt_invocation_id as invocation_id,
                   p.scoped_bundle_checksum as bundle_checksum,coalesce(observation.verified and observation.relation_exists,false) as metadata_verified,p.last_modified_date as observed_at
              from modeling_pipeline_run p join modeling_operational_run_dispatch d
                on d.tenant_id=p.tenant_id and d.id=p.pipeline_run_group_id and d.binding_id=p.execution_binding_id and d.binding_version=p.binding_version
              left join modeling_model_implementation i on i.tenant_id=p.tenant_id and i.model_spec_id=p.model_spec_id and i.plan_id=p.plan_id
              left join modeling_model_implementation_revision r on r.tenant_id=p.tenant_id and r.implementation_id=i.id
                and r.revision=p.implementation_revision and r.content_checksum=p.implementation_checksum
              left join lateral (
                select o.identifier,o.verified,o.relation_exists from modeling_physical_relation_observation o
                 where o.tenant_id=p.tenant_id and o.pipeline_run_id=p.id and o.pipeline_run_group_id=p.pipeline_run_group_id
                   and o.model_spec_id=p.model_spec_id and o.model_revision=p.model_revision and o.model_checksum=p.model_checksum
                   and o.implementation_revision=p.implementation_revision and o.implementation_checksum=p.implementation_checksum
                   and o.dbt_invocation_id=p.dbt_invocation_id and o.scoped_bundle_checksum=p.scoped_bundle_checksum and o.run_purpose=p.run_purpose
                 order by o.observed_at desc,o.created_date desc,o.id desc limit 1
              ) observation on true
             where p.tenant_id=? and d.binding_id=? and d.id=? and p.run_purpose='OPERATIONAL_RUN'
             order by p.model_spec_id limit 501
            """,this::row,tenant,binding,group);
    }
    private Row row(java.sql.ResultSet row,int number) throws java.sql.SQLException {
        return new Row(row.getObject("model_spec_id",UUID.class),row.getInt("model_revision"),row.getString("model_checksum"),
            (Integer)row.getObject("implementation_revision"),row.getString("implementation_checksum"),row.getString("input_mode"),row.getString("inputs_json"),
            row.getString("dbt_unique_id"),row.getString("target_identifier"),row.getString("node_status"),row.getObject("invocation_id",UUID.class),
            row.getString("bundle_checksum"),row.getBoolean("metadata_verified"),row.getTimestamp("observed_at").toInstant());
    }
}
