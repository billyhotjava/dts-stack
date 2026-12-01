package com.yuzhi.dts.platform.repository.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.DateRange;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Bounded projections of existing ledgers; no second model, deployment or run registry. */
@Repository
public class ModelModuleFactsRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ModelModuleFactsRepository(JdbcTemplate platformJdbc, ObjectMapper json) {
        this.jdbc = new JdbcTemplate(java.util.Objects.requireNonNull(platformJdbc.getDataSource()));
        this.jdbc.setQueryTimeout(5);
        this.json = json;
    }

    public List<ScopeOption> scopes(String tenant, UUID model) {
        List<ScopeOption> result = jdbc.query("""
            select distinct environment, execution_target_key from (
                select p.environment, c.execution_target_key
                  from modeling_pipeline_run p join modeling_model_release_candidate c
                    on c.tenant_id=p.tenant_id and c.id=p.release_candidate_id
                 where p.tenant_id=? and p.model_spec_id=? and p.run_purpose='RELEASE_BUILD'
                union
                select b.environment, b.execution_target_key from modeling_execution_binding_member e
                  join modeling_plan_execution_binding b on b.tenant_id=e.tenant_id and b.id=e.binding_id
                 where e.tenant_id=? and e.model_spec_id=?
            ) available where environment is not null and execution_target_key is not null
            order by environment, execution_target_key limit 101
            """, (row, n) -> new ScopeOption(row.getString(1), row.getString(2)), tenant, model, tenant, model);
        if (result.size() > 100) throw new ModelSpecException("MODEL_FACT_SCOPE_WINDOW_EXCEEDED",
            "该模型的环境和目标超过100组，请按具体环境与执行目标查询", ModelSpecException.Kind.UNPROCESSABLE);
        return result;
    }

    public Optional<Definition> definition(String tenant, Scope scope) {
        return jdbc.query("""
            select publication.id, publication.created_at, withdrawal.created_at as withdrawn_at
              from modeling_model_definition_event publication
              left join modeling_model_definition_event withdrawal
                on withdrawal.tenant_id=publication.tenant_id and withdrawal.model_spec_id=publication.model_spec_id
               and withdrawal.publication_id=publication.id and withdrawal.action='WITHDRAW'
             where publication.tenant_id=? and publication.model_spec_id=? and publication.model_revision=?
               and publication.model_checksum=? and publication.action='PUBLISH'
             order by publication.event_order desc limit 1
            """, (row, n) -> new Definition(row.getObject("id", UUID.class), row.getTimestamp("withdrawn_at") != null,
                instant(row, "created_at"), instant(row, "withdrawn_at")), tenant, scope.model().modelSpecId(),
            scope.model().revision(), scope.model().checksum()).stream().findFirst();
    }

    public record RetainedJob(UUID modelSpecId,UUID bindingId,int bindingVersion,int jobRevision,
        String scopeChecksum,String deploymentChecksum,String deployedChecksum,String deploymentStatus,Boolean paused) {}

    /** Original task revisions are retained as rollback references; this query never switches or pauses a task. */
    public Map<UUID,List<RetainedJob>> retainedJobs(String tenant,UUID plan,String environment,String target,java.util.Collection<UUID> models) {
        if (models.isEmpty()) return Map.of();
        if (models.size()>100) throw new IllegalArgumentException("At most 100 models can be planned");
        List<Object> arguments=new ArrayList<>(List.of(tenant,plan,environment,target)); arguments.addAll(models);
        var rows=jdbc.query("""
            select e.model_spec_id,b.id,b.version,b.job_revision,b.desired_scope_checksum,b.desired_deployment_checksum,
                   b.deployed_checksum,b.deployment_status,b.airflow_paused
              from modeling_execution_binding_member e join modeling_plan_execution_binding b
                on b.tenant_id=e.tenant_id and b.id=e.binding_id
             where e.tenant_id=? and b.plan_id=? and b.environment=? and b.execution_target_key=?
               and e.model_spec_id in (%s) order by e.model_spec_id,b.id limit 1001
            """.formatted(String.join(",",java.util.Collections.nCopies(models.size(),"?"))),
            (row,n) -> new RetainedJob(row.getObject("model_spec_id",UUID.class),row.getObject("id",UUID.class),row.getInt("version"),
                row.getInt("job_revision"),row.getString("desired_scope_checksum"),row.getString("desired_deployment_checksum"),
                row.getString("deployed_checksum"),row.getString("deployment_status"),(Boolean)row.getObject("airflow_paused")),arguments.toArray());
        if (rows.size()>1000) throw new ModelSpecException("MODEL_STRUCTURE_JOB_WINDOW_EXCEEDED",
            "关联任务修订超过1000条，请缩小本次结构计划范围",ModelSpecException.Kind.UNPROCESSABLE);
        return rows.stream().collect(java.util.stream.Collectors.groupingBy(RetainedJob::modelSpecId));
    }

    public Optional<Implementation> implementation(String tenant, Scope scope) {
        return jdbc.query("""
            select i.id, r.revision, r.content_checksum, r.ownership, r.materialization, r.created_date
              from modeling_model_implementation i
              join modeling_model_implementation_revision r on r.tenant_id=i.tenant_id and r.implementation_id=i.id
             where i.tenant_id=? and i.model_spec_id=? and i.model_revision=? and i.model_checksum=?
             order by r.created_date desc, r.id desc limit 1
            """, (row, n) -> new Implementation(new ImplementationRef(row.getObject("id", UUID.class),
                row.getInt("revision"), row.getString("content_checksum"), row.getString("ownership")),
                row.getString("materialization"), instant(row, "created_date")), tenant, scope.model().modelSpecId(),
            scope.model().revision(), scope.model().checksum()).stream().findFirst();
    }

    /** Select newest physical evidence first; a different version is evidence of replacement, not a reason to find an older match. */
    public Optional<Structure> structure(String tenant, Scope scope) {
        return structure(tenant, scope, false, null, null);
    }

    public Optional<Structure> currentOutput(String tenant, Scope scope) {
        return structure(tenant, scope, true, null, null);
    }

    /** Hold the model head through the catalog transaction. Both observations and rebuild fences
     * reference this row by FK, so their inserts cannot commit between validation and registration. */
    @Transactional
    public void lockOutputModels(String tenant, List<UUID> modelIds) {
        if (modelIds.isEmpty()) return;
        var parameters = new ArrayList<Object>();
        parameters.add(tenant);
        parameters.addAll(modelIds);
        String ids = String.join(",", java.util.Collections.nCopies(modelIds.size(), "?"));
        jdbc.query("select id from modeling_model_spec where tenant_id=? and id in (" + ids + ") order by id for update",
            (row, index) -> row.getObject(1, UUID.class), parameters.toArray());
        jdbc.query("select id from modeling_model_implementation where tenant_id=? and model_spec_id in (" + ids
            + ") and status='ACTIVE' order by id for share",
            (row, index) -> row.getObject(1, UUID.class), parameters.toArray());
    }

    /** Publication follows its pinned definition. Physical discovery also requires the active model and processing head. */
    public Optional<PhysicalTarget> registrationTarget(String tenant, Scope scope, boolean currentHead,
        CandidatePublicationEvidenceRepository.PublicationEntryEvidence receipt, UUID observationId) {
        var pinned = structure(tenant, scope, currentHead, receipt, observationId)
            .filter(s -> s.verified() && s.relationExists() && s.matchesRequestedDefinition())
            .map(Structure::physicalTarget).filter(t -> t.objectId() != null);
        if (currentHead || pinned.isEmpty()) return pinned;
        // A later run of the same published implementation may refresh data in the same object.
        // Its success cannot supply an identity missing from the original publication receipt.
        PhysicalTarget published = pinned.orElseThrow();
        return structure(tenant, scope).filter(s -> s.verified() && s.relationExists() && s.matchesRequestedDefinition()
                && s.implementation() != null && s.implementation().revision() == receipt.implementationRevision()
                && receipt.implementationChecksum().equals(s.implementation().checksum()))
            .map(Structure::physicalTarget).filter(published::equals);
    }

    private Optional<Structure> structure(String tenant, Scope scope, boolean currentHead,
        CandidatePublicationEvidenceRepository.PublicationEntryEvidence receipt, UUID observationId) {
        var parameters = new ArrayList<Object>(List.of(tenant, scope.model().modelSpecId(), scope.environment(),
            scope.executionTargetKey(), scope.executionTargetKey()));
        String pipelineFilter = "";
        if (!currentHead && receipt != null) {
            pipelineFilter = " and o.pipeline_run_id=? ";
            parameters.add(receipt.pipelineRunId());
        }
        parameters.add(scope.executionTargetKey());
        String headCondition = currentHead ? """
            and exists(select 1 from modeling_model_spec m join modeling_model_implementation i
                        on i.tenant_id=m.tenant_id and i.model_spec_id=m.id and i.status='ACTIVE'
                       where m.tenant_id=latest.tenant_id and m.id=latest.model_spec_id
                         and m.revision=latest.model_revision and m.current_checksum=latest.model_checksum
                         and i.model_revision=m.revision and i.model_checksum=m.current_checksum
                         and i.implementation_revision=latest.implementation_revision
                         and i.current_implementation_checksum=latest.implementation_checksum)
            """ : "";
        String receiptCondition = "";
        if (receipt != null) {
            // These immutable fields are present in already queued publication payloads as well.
            receiptCondition = """
                and latest.pipeline_run_group_id=? and latest.pipeline_run_id=? and latest.dbt_invocation_id=?
                and latest.implementation_revision=? and latest.implementation_checksum=?
                and latest.metadata_checksum=? and latest.observed_at=? and latest.adapter=?
                and latest.database_name=? and latest.schema_name=? and latest.identifier=?
                and latest.actual_type=?
                """;
            java.util.Collections.addAll(parameters, receipt.pipelineRunGroupId(), receipt.pipelineRunId(), receipt.dbtInvocationId(),
                receipt.implementationRevision(), receipt.implementationChecksum(), receipt.metadataChecksum(),
                Timestamp.from(receipt.observedAt()), receipt.adapter(), receipt.databaseName(), receipt.schemaName(),
                receipt.identifier(), receipt.relationType().name());
        }
        if (observationId != null) {
            receiptCondition += " and latest.id=?";
            parameters.add(observationId);
        }
        return jdbc.query("""
            select latest.* from (
            select o.*, null::uuid as implementation_id, confirmation.id as confirmation_id,
                   coalesce(o.data_source_id,(confirmation.details_json #>> '{target,dataSourceId}')::uuid) as resolved_source_id,
                   coalesce(o.object_id,(confirmation.details_json #>> '{target,objectId}')::bigint) as resolved_object_id
              from modeling_physical_relation_observation o
              join modeling_pipeline_run p on p.tenant_id=o.tenant_id and p.id=o.pipeline_run_id
               and p.pipeline_run_group_id=o.pipeline_run_group_id and p.model_spec_id=o.model_spec_id
               and p.model_revision=o.model_revision and p.model_checksum=o.model_checksum
               and p.implementation_revision=o.implementation_revision and p.implementation_checksum=o.implementation_checksum
               and p.dbt_invocation_id=o.dbt_invocation_id and p.scoped_bundle_checksum=o.scoped_bundle_checksum
               and p.run_purpose=o.run_purpose
              left join modeling_model_release_candidate c on c.tenant_id=o.tenant_id and c.id=o.release_candidate_id
              left join modeling_operational_run_dispatch d on d.tenant_id=o.tenant_id and d.id=o.pipeline_run_group_id
              left join lateral (
                select e.id,e.details_json from modeling_model_lifecycle_event e
                 where e.tenant_id=o.tenant_id and e.model_spec_id=o.model_spec_id
                   and e.event_type='STRUCTURE_CONFIRMATION' and e.status='CONFIRMED'
                   and e.external_ref=o.id::text and o.verified and o.relation_exists
                   and e.details_json ->> 'environment'=p.environment
                   and e.details_json ->> 'executionTargetKey'=coalesce(c.execution_target_key,d.execution_target_key)
                   and e.details_json #>> '{target,databaseName}'=o.database_name
                   and e.details_json #>> '{target,schemaName}'=o.schema_name
                   and e.details_json #>> '{target,identifier}'=o.identifier
                   and (o.data_source_id is null or o.data_source_id=(e.details_json #>> '{target,dataSourceId}')::uuid)
                   and (o.object_id is null or o.object_id=(e.details_json #>> '{target,objectId}')::bigint)
                 order by e.created_date desc,e.id desc limit 1
              ) confirmation on true
             where o.tenant_id=? and o.model_spec_id=? and p.environment=?
               and ((o.run_purpose='RELEASE_BUILD' and c.execution_target_key=?)
                 or (o.run_purpose='OPERATIONAL_RUN' and d.execution_target_key=?))
            %s
             order by o.observed_at desc, o.created_date desc, o.id desc limit 1
            ) latest
            where not exists(select 1 from modeling_ods_generation_fence f
                              where f.tenant_id=latest.tenant_id and f.model_spec_id=latest.model_spec_id
                                and f.execution_target_key=? and (f.suspended or latest.created_date<=f.invalidated_before
                                     or latest.observed_at<=f.invalidated_before))
            """.formatted(pipelineFilter) + headCondition + receiptCondition, (row, n) -> {
                ModelRef model = model(row);
                return new Structure(row.getObject("id", UUID.class), row.getObject("release_candidate_id", UUID.class),
                    row.getObject("pipeline_run_group_id", UUID.class), model, implementation(row),
                    PhysicalTarget.observed(tenant, scope.environment(), row.getString("adapter"),
                        row.getObject("resolved_source_id", UUID.class), row.getString("database_name"),
                        row.getString("schema_name"), row.getString("identifier"), (Long) row.getObject("resolved_object_id")),
                    row.getString("actual_type"), row.getBoolean("relation_exists"), row.getBoolean("verified"),
                    scope.model().equals(model), row.getString("columns_checksum"), row.getString("error_code"),
                    instant(row, "observed_at"),row.getObject("confirmation_id",UUID.class));
            }, parameters.toArray()).stream().findFirst();
    }

    public JobPage jobs(String tenant, Scope scope, UUID before, int limit) {
        List<Object> arguments = runArguments(tenant, scope);
        String cursor = before == null ? "" : " and b.id<?";
        if (before != null) arguments.add(before);
        arguments.add(limit + 1);
        List<Job> rows = jdbc.query("""
            select b.id, b.version, b.job_revision, b.deployment_status, b.desired_deployment_checksum,
                   b.deployed_checksum, b.airflow_paused, b.last_modified_date,
                   e.model_spec_id, e.model_revision, case when e.member_role='VIEW' then e.model_checksum else s.model_checksum end as model_checksum,
                   case when e.member_role='VIEW' then e.implementation_revision else s.implementation_revision end as implementation_revision,
                   case when e.member_role='VIEW' then e.implementation_checksum else s.implementation_checksum end as implementation_checksum, s.ownership, s.implementation_id
              from modeling_execution_binding_member e
              join modeling_plan_execution_binding b on b.tenant_id=e.tenant_id and b.id=e.binding_id
              left join modeling_execution_binding_entry_snapshot s on s.tenant_id=e.tenant_id and s.entry_id=e.entry_id
             where e.tenant_id=? and e.model_spec_id=? and e.model_revision=? and (case when e.member_role='VIEW' then e.model_checksum else s.model_checksum end=? or case when e.member_role='VIEW' then e.model_checksum else s.model_checksum end is null)
               and b.environment=? and b.execution_target_key=?
            """ + cursor + " order by b.id desc limit ?", (row, n) -> new Job(row.getObject("id", UUID.class), row.getInt("version"), row.getInt("job_revision"),
                model(row), implementation(row), row.getString("deployment_status"), row.getString("desired_deployment_checksum"),
                row.getString("deployed_checksum"), (Boolean) row.getObject("airflow_paused"),
                row.getString("model_checksum") == null ? ReferenceStatus.UNKNOWN : ReferenceStatus.KNOWN,
                row.getString("model_checksum") == null ? "MODEL_JOB_SNAPSHOT_UNAVAILABLE" : null, instant(row, "last_modified_date")),
            arguments.toArray());
        List<Job> page = rows.stream().limit(limit).toList();
        return new JobPage(page, rows.size() > limit ? page.getLast().bindingId() : null);
    }

    private static final String RUN_FROM = """
         from modeling_pipeline_run p
         join modeling_operational_run_dispatch d on d.tenant_id=p.tenant_id and d.id=p.pipeline_run_group_id
          and d.binding_id=p.execution_binding_id and d.binding_version=p.binding_version
         left join modeling_run_plan rp on rp.tenant_id=p.tenant_id and rp.consumed_run_group_id=p.pipeline_run_group_id
        where p.tenant_id=? and p.model_spec_id=? and p.model_revision=? and p.model_checksum=?
          and p.environment=? and d.execution_target_key=? and p.run_purpose='OPERATIONAL_RUN'
        """;
    private static final String RUN_SELECT = """
        select p.*, null::uuid as implementation_id, d.last_error_code as dispatch_error_code,
               rp.id as run_plan_id, rp.checksum as run_plan_checksum,
               rp.document -> 'request' ->> 'mode' as run_mode,
               coalesce((rp.document -> 'request' ->> 'completeRangeReplacementConfirmed')::boolean,false) as complete_range_confirmed,
               rp.document -> 'request' -> 'outputRange' as output_range
        """;

    public RunPage runs(String tenant, Scope scope, UUID before, int limit) {
        List<Object> args = runArguments(tenant, scope);
        String cursor = "";
        if (before != null) {
            List<Instant> found = jdbc.query("select p.created_date " + RUN_FROM + " and p.id=?",
                (row, n) -> instant(row, "created_date"), append(args, before));
            if (found.isEmpty()) throw new ModelSpecException("MODEL_FACT_CURSOR_INVALID", "运行游标不属于指定模型版本和目标",
                ModelSpecException.Kind.BAD_REQUEST);
            cursor = " and (p.created_date,p.id)<(?,?)";
            args.add(Timestamp.from(found.getFirst())); args.add(before);
        }
        args.add(limit + 1);
        List<Run> rows = jdbc.query(RUN_SELECT + RUN_FROM + cursor + " order by p.created_date desc,p.id desc limit ?",
            (row, n) -> run(row, scope), args.toArray());
        List<Run> page = rows.stream().limit(limit).toList();
        return new RunPage(page, rows.size() > limit ? page.getLast().pipelineRunId() : null);
    }

    private static final String COMMITTED_RUN = """
              and p.status='SUCCEEDED'
              and coalesce(rp.document -> 'request' ->> 'mode','')<>'TRIAL'
              and exists(select 1 from modeling_physical_relation_observation o
                   where o.tenant_id=p.tenant_id and o.pipeline_run_id=p.id and o.pipeline_run_group_id=p.pipeline_run_group_id
                     and o.model_revision=p.model_revision and o.model_checksum=p.model_checksum
                     and o.implementation_revision=p.implementation_revision and o.implementation_checksum=p.implementation_checksum
                     and o.dbt_invocation_id=p.dbt_invocation_id and o.scoped_bundle_checksum=p.scoped_bundle_checksum
                     and o.run_purpose=p.run_purpose and o.verified and o.relation_exists)
        """;

    public record CurrentRuns(Run latestAttempt, Run lastCommitted) {}

    /** One bounded batch for the authorized page window, pinned to the current implementation and requested target. */
    public Map<UUID, CurrentRuns> currentRuns(String tenant, String environment, String target, List<ModelRef> models) {
        return currentRuns(tenant, environment, target, models, Map.of());
    }

    public Map<UUID, CurrentRuns> currentRuns(String tenant, String environment, String target, List<ModelRef> models,
        Map<UUID, ModelProgressObservationRepository.Deployment> deployments) {
        if (models.isEmpty() || target == null || target.isBlank()) return Map.of();
        if (models.size() > 100) throw new IllegalArgumentException("At most 100 models per progress window");
        String values = String.join(",", java.util.Collections.nCopies(models.size(), "(?::uuid,?::integer,?::text,?::integer,?::text)"));
        List<Object> args = new ArrayList<>();
        for (ModelRef model : models) {
            var deployed = deployments.get(model.modelSpecId());
            args.add(model.modelSpecId());
            args.add(deployed == null ? model.revision() : deployed.revision());
            args.add(deployed == null ? model.checksum() : deployed.checksum());
            args.add(deployed == null ? null : deployed.implementationRevision());
            args.add(deployed == null ? null : deployed.implementationChecksum());
        }
        String from = RUN_FROM.replace("p.model_spec_id=? and p.model_revision=? and p.model_checksum=?",
            "p.model_spec_id=requested.id and p.model_revision=requested.revision and p.model_checksum=requested.checksum")
            + " and rp.id is not null and ((p.implementation_revision=requested.impl_revision and p.implementation_checksum=requested.impl_checksum)"
            + " or (requested.impl_revision is null and exists (select 1 from modeling_model_implementation i"
            + " where i.tenant_id=p.tenant_id and i.model_spec_id=p.model_spec_id and i.model_revision=p.model_revision"
            + " and i.model_checksum=p.model_checksum and i.status='ACTIVE'"
            + " and i.implementation_revision=p.implementation_revision and i.current_implementation_checksum=p.implementation_checksum))) ";
        String sql = "with requested(id,revision,checksum,impl_revision,impl_checksum) as (values " + values + ") select found.* from requested"
            + " cross join lateral ((" + RUN_SELECT.replace("select p.*", "select false as committed, p.*") + from
            + " order by p.created_date desc,p.id desc limit 1) union all ("
            + RUN_SELECT.replace("select p.*", "select true as committed, p.*") + from + COMMITTED_RUN
            + " order by p.last_modified_date desc,p.id desc limit 1)) found";
        for (int branch=0; branch<2; branch++) { args.add(tenant); args.add(environment); args.add(target); }
        Map<UUID, CurrentRuns> result = new java.util.LinkedHashMap<>();
        jdbc.query(sql, row -> {
            ModelRef model = model(row);
            Run value = run(row, new Scope(model, environment, target, null));
            CurrentRuns prior = result.getOrDefault(model.modelSpecId(), new CurrentRuns(null, null));
            result.put(model.modelSpecId(), row.getBoolean("committed")
                ? new CurrentRuns(prior.latestAttempt(), value) : new CurrentRuns(value, prior.lastCommitted()));
        }, args.toArray());
        return Map.copyOf(result);
    }

    /** Failed attempts never replace the latest successful commit receipt. A receipt does not promise current warehouse contents. */
    public Optional<Run> lastCommittedRun(String tenant, Scope scope) {
        return jdbc.query(RUN_SELECT + RUN_FROM + COMMITTED_RUN + """
            order by p.last_modified_date desc,p.id desc limit 1
            """, (row, n) -> run(row, scope), runArguments(tenant, scope).toArray()).stream().findFirst();
    }

    private Run run(ResultSet row, Scope scope) throws SQLException {
        DateRange range = range(row.getString("output_range"));
        String mode = row.getString("run_mode");
        return new Run(row.getObject("id", UUID.class), row.getObject("pipeline_run_group_id", UUID.class),
            row.getObject("execution_binding_id", UUID.class), row.getInt("binding_version"), model(row),
            implementation(row), row.getObject("dbt_invocation_id", UUID.class), row.getObject("run_plan_id", UUID.class),
            row.getString("run_plan_checksum"), row.getString("status"), mode, range,
            ModelModuleFactsContract.coverage(mode, range, scope.requestedRange()), "UNKNOWN", row.getBoolean("complete_range_confirmed"), row.getString("dispatch_error_code"),
            instant(row, "created_date"), instant(row, "last_modified_date"));
    }

    private DateRange range(String value) {
        if (value == null || "null".equals(value)) return null;
        try {
            return json.readValue(value, DateRange.class);
        } catch (JsonProcessingException invalid) {
            throw new org.springframework.dao.DataRetrievalFailureException("Stored model run range is invalid", invalid);
        }
    }
    private static List<Object> runArguments(String tenant, Scope scope) {
        return new ArrayList<>(List.of(tenant, scope.model().modelSpecId(), scope.model().revision(), scope.model().checksum(),
            scope.environment(), scope.executionTargetKey()));
    }
    private static Object[] append(List<Object> arguments, Object value) {
        List<Object> copy = new ArrayList<>(arguments); copy.add(value); return copy.toArray();
    }
    private static ModelRef model(ResultSet row) throws SQLException {
        if (row.getString("model_checksum") == null) return null;
        return new ModelRef(row.getObject("model_spec_id", UUID.class), row.getInt("model_revision"), row.getString("model_checksum"));
    }
    private static ImplementationRef implementation(ResultSet row) throws SQLException {
        if (row.getString("implementation_checksum") == null) return null;
        return new ImplementationRef(row.getObject("implementation_id", UUID.class), row.getInt("implementation_revision"),
            row.getString("implementation_checksum"), null);
    }
    private static Instant instant(ResultSet row, String field) throws SQLException {
        Timestamp value = row.getTimestamp(field); return value == null ? null : value.toInstant();
    }
}
