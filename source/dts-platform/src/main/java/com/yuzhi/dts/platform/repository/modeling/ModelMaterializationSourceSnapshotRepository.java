package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Pin;
import com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Relation;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Reads the immutable implementation-input snapshots used by a release materialization. */
@Repository
public class ModelMaterializationSourceSnapshotRepository {

    private static final String CURRENT_INPUTS_SELECT = """
        select c.tenant_id, c.plan_id, e.model_spec_id, e.revision as model_revision,
               e.checksum as model_checksum, r.input_mode, r.inputs_json::text as inputs_json,
               model_revision.snapshot_json -> 'sourceRefs' as source_refs_json,
               r.revision as implementation_revision, r.content_checksum as implementation_checksum, coalesce(e.dbt_unique_id,i.dbt_unique_id) as dbt_unique_id
          from modeling_model_release_candidate c
          join modeling_model_release_candidate_entry e
            on e.tenant_id = c.tenant_id and e.candidate_id = c.id and e.status = c.status
          left join modeling_model_spec_revision model_revision
            on model_revision.tenant_id = e.tenant_id
           and model_revision.model_spec_id = e.model_spec_id
           and model_revision.revision = e.revision
           and model_revision.content_checksum = e.checksum
           and model_revision.contract_version = 2
          left join modeling_model_implementation i
            on i.tenant_id = e.tenant_id and i.plan_id = e.plan_id
           and i.model_spec_id = e.model_spec_id and i.model_revision = e.revision
           and i.model_checksum = e.checksum and i.ownership = e.implementation_mode
           and i.status = 'ACTIVE'
          left join modeling_model_implementation_revision r
            on r.tenant_id = e.tenant_id and r.implementation_id = coalesce(e.implementation_id,i.id)
           and r.revision = coalesce(e.implementation_revision, i.implementation_revision)
           and r.content_checksum = coalesce(e.implementation_checksum, i.current_implementation_checksum)
           and r.ownership = e.implementation_mode
        """;

    private static final String LOCKED_INPUTS_SELECT = """
        select c.tenant_id, c.plan_id, e.model_spec_id, e.revision as model_revision,
               e.checksum as model_checksum, r.input_mode, r.inputs_json::text as inputs_json,
               model_revision.snapshot_json -> 'sourceRefs' as source_refs_json,
               r.revision as implementation_revision, r.content_checksum as implementation_checksum, e.dbt_unique_id
          from modeling_model_release_candidate c
          join modeling_model_release_candidate_entry e
            on e.tenant_id = c.tenant_id and e.candidate_id = c.id and e.status = c.status
          left join modeling_model_spec_revision model_revision
            on model_revision.tenant_id = e.tenant_id
           and model_revision.model_spec_id = e.model_spec_id
           and model_revision.revision = e.revision
           and model_revision.content_checksum = e.checksum
           and model_revision.contract_version = 2
          left join modeling_model_implementation_revision r
            on r.tenant_id = e.tenant_id
           and r.implementation_id = e.implementation_id
           and r.revision = e.implementation_revision
           and r.content_checksum = e.implementation_checksum
        """;

    private static final String OPERATIONAL_SCOPE_COUNT = """
        select count(*)
          from modeling_operational_run_dispatch dispatch
          join modeling_pipeline_run pipeline_run
            on pipeline_run.pipeline_run_group_id = dispatch.id
           and pipeline_run.run_purpose = 'OPERATIONAL_RUN'
         where dispatch.id = ?
        """;

    private static final String OPERATIONAL_INPUTS_SELECT = """
        select pipeline_run.tenant_id, pipeline_run.plan_id,
               pipeline_run.model_spec_id,
               pipeline_run.model_revision,
               pipeline_run.model_checksum,
               binding_entry.input_mode,
               binding_entry.inputs_json::text as inputs_json,
               binding_entry.source_refs_json,
               pipeline_run.implementation_revision, pipeline_run.implementation_checksum, binding_entry.dbt_unique_id
          from modeling_operational_run_dispatch dispatch
          join modeling_plan_execution_binding binding
            on binding.id = dispatch.binding_id
           and binding.tenant_id = dispatch.tenant_id
           and binding.execution_target_key = dispatch.execution_target_key
           and (binding.desired_scope_checksum = dispatch.scope_checksum
                or exists(select 1 from modeling_execution_binding_scope_archive sa
                    where sa.tenant_id = dispatch.tenant_id and sa.binding_id = dispatch.binding_id
                      and sa.scope_checksum = dispatch.scope_checksum))
          join modeling_pipeline_run pipeline_run
            on pipeline_run.pipeline_run_group_id = dispatch.id
           and pipeline_run.run_purpose = 'OPERATIONAL_RUN'
           and pipeline_run.tenant_id = dispatch.tenant_id
           and pipeline_run.execution_binding_id = dispatch.binding_id
           and pipeline_run.binding_version = dispatch.binding_version
           and pipeline_run.plan_id = binding.plan_id
           and pipeline_run.environment = binding.environment
           and pipeline_run.target = dispatch.target_name
          join modeling_execution_binding_dispatch_entry_snapshot binding_entry
            on binding_entry.tenant_id=pipeline_run.tenant_id and binding_entry.binding_id=dispatch.binding_id
           and binding_entry.scope_checksum=dispatch.scope_checksum and binding_entry.model_spec_id=pipeline_run.model_spec_id
           and binding_entry.model_revision=pipeline_run.model_revision and binding_entry.model_checksum=pipeline_run.model_checksum
           and binding_entry.implementation_revision=pipeline_run.implementation_revision
           and binding_entry.implementation_checksum=pipeline_run.implementation_checksum
           and binding_entry.plan_id=pipeline_run.plan_id and binding_entry.environment=pipeline_run.environment
           and binding_entry.execution_target_key=dispatch.execution_target_key
        """;

    private final JdbcTemplate jdbcTemplate;

    public ModelMaterializationSourceSnapshotRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<InputSnapshot> findCandidateInputs(String tenantId, UUID candidateId, int candidateVersion) {
        return jdbcTemplate.query(
            CURRENT_INPUTS_SELECT + " where c.tenant_id = ? and c.id = ? and c.version = ? order by e.sort_order, e.id",
            ModelMaterializationSourceSnapshotRepository::map,
            tenantId,
            candidateId,
            candidateVersion
        );
    }

    public List<InputSnapshot> findDispatchInputs(UUID dispatchId) {
        // candidate_version is the dispatch creation CAS. The Candidate head advances while the
        // entry's implementation identity remains the immutable snapshot for this materialization.
        return jdbcTemplate.query(
            LOCKED_INPUTS_SELECT +
                " join modeling_materialization_dispatch d " +
                "on d.tenant_id = c.tenant_id and d.candidate_id = c.id " +
                "where d.id = ? order by e.sort_order, e.id",
            ModelMaterializationSourceSnapshotRepository::map,
            dispatchId
        );
    }

    /**
     * Returns every operational-run root only when each pipeline row still proves the exact
     * published implementation and source snapshot captured when the run was opened.
     */
    public List<InputSnapshot> findOperationalInputs(UUID groupId) {
        if (groupId == null) throw new IllegalArgumentException("groupId is required");
        Integer expectedScope = jdbcTemplate.queryForObject(
            OPERATIONAL_SCOPE_COUNT,
            Integer.class,
            groupId
        );
        if (expectedScope == null || expectedScope < 1) {
            throw operationalInputMissing();
        }
        List<InputSnapshot> snapshots = jdbcTemplate.query(
            OPERATIONAL_INPUTS_SELECT + " where dispatch.id = ? order by pipeline_run.model_spec_id, pipeline_run.id",
            ModelMaterializationSourceSnapshotRepository::map,
            groupId
        );
        if (snapshots.size() != expectedScope) {
            throw operationalInputMismatch();
        }
        return snapshots;
    }

    /** One bounded query; newest physical evidence wins before checking the requested version. */
    public List<Relation> findOperationalDependencyRelations(UUID groupId, List<UUID> modelIds) {
        return findDependencyRelations("""
            select d.tenant_id,b.environment,d.execution_target_key from modeling_operational_run_dispatch d
            join modeling_plan_execution_binding b on b.tenant_id=d.tenant_id and b.id=d.binding_id
             and (b.desired_scope_checksum=d.scope_checksum
                  or exists(select 1 from modeling_execution_binding_scope_archive sa
                      where sa.tenant_id=d.tenant_id and sa.binding_id=d.binding_id and sa.scope_checksum=d.scope_checksum))
             and b.execution_target_key=d.execution_target_key where d.id=?
            """,List.of(groupId),modelIds);
    }

    public List<Relation> findBindingDependencyRelations(String tenant,UUID binding,List<UUID> modelIds) {
        return findDependencyRelations("""
            select tenant_id,environment,execution_target_key from modeling_plan_execution_binding
            where tenant_id=? and id=? and deployment_status='ACTIVE' and deployed_checksum=desired_deployment_checksum
            """,List.of(tenant,binding),modelIds);
    }

    public List<Relation> findPreviewDependencyRelations(String tenant,String environment,String target,List<UUID> modelIds) {
        return findDependencyRelations("select ?::varchar as tenant_id,?::varchar as environment,?::varchar as execution_target_key",
            List.of(tenant,environment,target),modelIds);
    }

    private List<Relation> findDependencyRelations(String runtime,List<Object> parameters,List<UUID> modelIds) {
        if (modelIds.isEmpty()) return List.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(modelIds.size(), "?"));
        String sql = """
            with runtime as (%s), ranked as (
                select o.model_spec_id, o.model_revision, o.model_checksum,
                       o.implementation_revision, o.implementation_checksum,
                       coalesce(ce.dbt_unique_id, be.dbt_unique_id) as dbt_unique_id,
                       runtime.execution_target_key, o.adapter, o.database_name, o.schema_name, o.identifier, o.actual_type,
                       case when confirmed.id is null then o.pipeline_run_group_id end as data_run_group_id,
                       coalesce(confirmed.confirmed_at,o.observed_at) as data_observed_at,confirmed.physical_version,
                       confirmed.schema_fingerprint,confirmed.object_id as confirmed_oid,
                       (o.verified and o.relation_exists and exists (
                           select 1 from modeling_model_implementation i
                           join modeling_model_implementation_revision r on r.tenant_id=i.tenant_id
                            and r.implementation_id=i.id and r.revision=o.implementation_revision
                            and r.content_checksum=o.implementation_checksum
                           join modeling_model_spec_revision definition on definition.tenant_id=i.tenant_id
                            and definition.model_spec_id=i.model_spec_id and definition.revision=o.model_revision
                            and definition.content_checksum=o.model_checksum and definition.contract_version=2
                            where i.tenant_id=o.tenant_id and i.model_spec_id=o.model_spec_id
                       ) and ((o.run_purpose='RELEASE_BUILD' and c.origin not in ('STRUCTURE_BUILD','SCHEMA_ONLY_INTENT')
                                and d.status='COMPLETED' and p.status in ('BUILT','SUCCEEDED'))
                           or (confirmed.id is not null and d.status='COMPLETED' and p.status in ('BUILT','SUCCEEDED'))
                           or (o.run_purpose='OPERATIONAL_RUN' and od.status in ('COMPLETED','FAILED') and p.status='SUCCEEDED'))
                         and not exists (
                           select 1 from modeling_ods_generation_fence f where f.tenant_id=o.tenant_id
                            and f.model_spec_id=o.model_spec_id and f.execution_target_key=runtime.execution_target_key
                            and (f.suspended or o.created_date<=f.invalidated_before)
                       )) as available,
                       row_number() over (partition by o.model_spec_id
                           order by o.observed_at desc, o.created_date desc, o.id desc) as rank
                  from runtime
                  join modeling_physical_relation_observation o on o.tenant_id=runtime.tenant_id
                  join modeling_pipeline_run p on p.tenant_id=o.tenant_id and p.id=o.pipeline_run_id
                   and p.pipeline_run_group_id=o.pipeline_run_group_id and p.run_purpose=o.run_purpose
                   and p.model_spec_id=o.model_spec_id and p.model_revision=o.model_revision
                   and p.model_checksum=o.model_checksum and p.implementation_revision=o.implementation_revision
                   and p.implementation_checksum=o.implementation_checksum
                  left join modeling_model_release_candidate c on c.tenant_id=o.tenant_id and c.id=o.release_candidate_id
                  left join modeling_materialization_dispatch d on d.tenant_id=o.tenant_id and d.id=o.pipeline_run_group_id
                   and d.candidate_id=c.id
                  left join modeling_model_release_candidate_entry ce on ce.tenant_id=o.tenant_id and ce.candidate_id=c.id
                   and ce.model_spec_id=o.model_spec_id and ce.revision=o.model_revision and ce.checksum=o.model_checksum
                   and ce.implementation_revision=o.implementation_revision and ce.implementation_checksum=o.implementation_checksum
                  left join modeling_ods_target confirmed on confirmed.tenant_id=o.tenant_id and confirmed.model_spec_id=o.model_spec_id
                   and confirmed.data_source_id=o.data_source_id and confirmed.execution_target_key=runtime.execution_target_key
                   and (confirmed.database_name,confirmed.schema_name,confirmed.identifier,confirmed.object_id)
                     =(o.database_name,o.schema_name,o.identifier,o.object_id)
                   and confirmed.data_state='READY_CONFIRMED' and confirmed.confirmed_at is not null
                   and c.origin='STRUCTURE_BUILD' and o.run_purpose='RELEASE_BUILD'
                   and not exists (select 1 from modeling_ods_rebuild j where j.target_id=confirmed.id and j.state='ACTIVE')
                  left join modeling_operational_run_dispatch od on od.tenant_id=o.tenant_id and od.id=o.pipeline_run_group_id
                   and od.binding_id=p.execution_binding_id and od.binding_version=p.binding_version
                  left join modeling_plan_execution_binding b on b.tenant_id=od.tenant_id and b.id=od.binding_id
                  left join modeling_execution_binding_entry_snapshot be on be.tenant_id=o.tenant_id and be.binding_id=b.id
                   and be.model_spec_id=o.model_spec_id and be.model_revision=o.model_revision and be.model_checksum=o.model_checksum
                   and be.implementation_revision=o.implementation_revision and be.implementation_checksum=o.implementation_checksum
                 where o.model_spec_id in (%s)
                   and ((o.run_purpose='RELEASE_BUILD' and c.environment=runtime.environment
                         and c.execution_target_key=runtime.execution_target_key)
                     or (o.run_purpose='OPERATIONAL_RUN' and b.environment=runtime.environment
                         and od.execution_target_key=runtime.execution_target_key))
            ) select * from ranked where rank=1 order by model_spec_id
            """.formatted(runtime,placeholders);
        List<Object> arguments = new java.util.ArrayList<>();
        arguments.addAll(parameters);
        arguments.addAll(modelIds);
        return jdbcTemplate.query(sql, (row, number) -> new Relation(
            new Pin(row.getObject("model_spec_id", UUID.class), row.getInt("model_revision"), row.getString("model_checksum"),
                row.getInt("implementation_revision"), row.getString("implementation_checksum"), row.getString("dbt_unique_id")),
            row.getString("execution_target_key"), row.getString("adapter"), row.getString("database_name"),
            row.getString("schema_name"), row.getString("identifier"), row.getBoolean("available"),
            row.getObject("data_run_group_id",UUID.class),java.util.Optional.ofNullable(row.getTimestamp("data_observed_at"))
                .map(java.sql.Timestamp::toInstant).orElse(null),row.getObject("physical_version")==null ? null :
                new com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.ConfirmedTable(row.getObject("physical_version",UUID.class),
                    row.getLong("confirmed_oid"),row.getString("schema_fingerprint"),null),row.getString("actual_type")), arguments.toArray());
    }

    /** Resolves a published upstream receipt at all six pins, even after its editor head has advanced. */
    public List<InputSnapshot> findPublishedInput(String tenantId, UUID modelSpecId, int modelRevision,
        String modelChecksum, int implementationRevision, String implementationChecksum, String dbtUniqueId) {
        return jdbcTemplate.query(
            """
            select distinct event.tenant_id, event.plan_id, event.model_spec_id, event.model_revision,
                   event.model_checksum, r.input_mode, r.inputs_json::text as inputs_json,
                   model_revision.snapshot_json -> 'sourceRefs' as source_refs_json,
                   r.revision as implementation_revision, r.content_checksum as implementation_checksum,
                   event.details_json ->> 'dbtUniqueId' as dbt_unique_id
              from modeling_model_lifecycle_event event
              join modeling_model_spec_revision model_revision
                on model_revision.tenant_id=event.tenant_id and model_revision.model_spec_id=event.model_spec_id
               and model_revision.revision=event.model_revision and model_revision.content_checksum=event.model_checksum
               and model_revision.contract_version=2
              join modeling_model_implementation i on i.tenant_id=event.tenant_id
               and i.model_spec_id=event.model_spec_id and i.plan_id=event.plan_id
              join modeling_model_implementation_revision r on r.tenant_id=i.tenant_id and r.implementation_id=i.id
               and r.revision=? and r.content_checksum=?
             where event.tenant_id=? and event.model_spec_id=? and event.model_revision=? and event.model_checksum=?
               and event.event_type='RELEASE' and event.status='PUBLISHED'
               and event.details_json ->> 'implementationRevision'=r.revision::text
               and event.details_json ->> 'implementationChecksum'=r.content_checksum
               and event.details_json ->> 'dbtUniqueId'=?
             limit 2
            """, ModelMaterializationSourceSnapshotRepository::map, implementationRevision, implementationChecksum,
            tenantId, modelSpecId, modelRevision, modelChecksum, dbtUniqueId);
    }

    public java.util.Optional<SourceBindingDescriptor> findSourceBindingDescriptor(
        String tenantId,
        UUID planId,
        UUID sourceBindingId,
        String resolvedVersion
    ) {
        return jdbcTemplate
            .query(
                """
                select id, source_type, source_id, locator_json::text as locator_json,
                       source_version
                  from modeling_warehouse_plan_source
                 where tenant_id = ? and plan_id = ? and id = ?
                   and confirmation_status = 'CONFIRMED'
                   and source_version = ?
                """,
                (row, rowNumber) ->
                    new SourceBindingDescriptor(
                        row.getObject("id", UUID.class),
                        row.getString("source_type"),
                        row.getString("source_id"),
                        row.getString("locator_json"),
                        row.getString("source_version")
                    ),
                tenantId,
                planId,
                sourceBindingId,
                resolvedVersion
            )
            .stream()
            .findFirst();
    }

    private static InputSnapshot map(java.sql.ResultSet row, int rowNumber) throws java.sql.SQLException {
        return new InputSnapshot(
            row.getString("tenant_id"),
            row.getObject("plan_id", UUID.class),
            row.getObject("model_spec_id", UUID.class),
            row.getInt("model_revision"),
            row.getString("model_checksum"),
            row.getString("input_mode"),
            row.getString("inputs_json"),
            row.getString("source_refs_json"),
            row.getInt("implementation_revision"),
            row.getString("implementation_checksum"),
            row.getString("dbt_unique_id")
        );
    }

    private static PlanExecutionException operationalInputMissing() {
        return new PlanExecutionException(
            "MODEL_OPERATIONAL_SOURCE_SNAPSHOT_MISSING",
            "Operational materialization inputs are missing",
            Kind.CONFLICT
        );
    }

    private static PlanExecutionException operationalInputMismatch() {
        return new PlanExecutionException(
            "MODEL_OPERATIONAL_SOURCE_SNAPSHOT_MISMATCH",
            "Operational materialization inputs cannot prove their published snapshot",
            Kind.CONFLICT
        );
    }

    public record InputSnapshot(
        String tenantId,
        UUID planId,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        String inputMode,
        String inputsJson,
        String sourceRefsJson,
        int implementationRevision,
        String implementationChecksum,
        String dbtUniqueId
    ) {}

    public record SourceBindingDescriptor(
        UUID sourceBindingId,
        String sourceType,
        String sourceId,
        String locatorJson,
        String resolvedVersion
    ) {}
}
