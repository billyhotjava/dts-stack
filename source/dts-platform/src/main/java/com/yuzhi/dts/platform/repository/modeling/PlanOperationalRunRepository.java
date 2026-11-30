package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists plan runs in modeling_pipeline_run and uses a separate outbox only for the Airflow
 * side effect. No second business run ledger is introduced.
 */
@Repository
public class PlanOperationalRunRepository {

    private final JdbcTemplate jdbcTemplate;

    public PlanOperationalRunRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public OpenedRun open(
        String tenantId,
        UUID planId,
        UUID bindingId,
        String dagRunId,
        String triggerType,
        Instant logicalDate,
        String targetName,
        String expectedDeploymentChecksum,
        Instant now
    ) {
        return open(tenantId, planId, bindingId, dagRunId, triggerType, logicalDate, targetName,
            expectedDeploymentChecksum, now, List.of());
    }

    @Transactional
    public OpenedRun open(
        String tenantId,
        UUID planId,
        UUID bindingId,
        String dagRunId,
        String triggerType,
        Instant logicalDate,
        String targetName,
        String expectedDeploymentChecksum,
        Instant now,
        List<UUID> selectedModelSpecIds
    ) {
        String tenant = required(tenantId, "tenantId");
        String trigger = required(triggerType, "triggerType");
        if (
            bindingId == null ||
            dagRunId == null ||
            targetName == null ||
            now == null ||
            !List.of("MANUAL", "CRON").contains(trigger) ||
            ("MANUAL".equals(trigger) && logicalDate != null) ||
            ("CRON".equals(trigger) && (logicalDate == null || !selectedModelSpecIds.isEmpty()))
        ) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_REQUEST_INVALID",
                "Operational run identity is invalid",
                Kind.INVALID
            );
        }
        BindingScope binding = lockBinding(
            tenant,
            planId,
            bindingId
        );
        if (
            "CRON".equals(trigger) &&
            (
                expectedDeploymentChecksum == null ||
                !expectedDeploymentChecksum.matches(
                    "^[0-9a-f]{64}$"
                ) ||
                !expectedDeploymentChecksum.equals(
                    binding.desiredDeploymentChecksum()
                ) ||
                !expectedDeploymentChecksum.equals(
                    binding.deployedChecksum()
                )
            )
        ) {
            throw failure(
                "MODEL_PLAN_DAG_DEPLOYMENT_STALE",
                "Scheduled DagRun belongs to a stale plan deployment",
                Kind.CONFLICT
            );
        }
        Optional<OpenedRun> replay = findOpened(
            tenant,
            bindingId,
            dagRunId
        );
        if (replay.isPresent()) return replay.orElseThrow().asReplay();
        if (binding.dependencyBundleChecksum() == null) {
            throw failure("MODEL_DEPLOYMENT_BUNDLE_REQUIRED",
                "该任务尚未固定依赖包，请重新部署已发布版本", Kind.CONFLICT);
        }
        if (binding.activationRequired() || !Boolean.FALSE.equals(binding.airflowPaused())) {
            throw failure("MODEL_PLAN_BINDING_PAUSED", "运行计划尚未启用或已暂停", Kind.CONFLICT);
        }
        if (hasActiveRun(tenant, bindingId) || hasOverlappingOutput(binding)) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_CONCURRENT",
                "相同目标表已有运行实例，请等待该实例结束后再提交",
                Kind.CONFLICT
            );
        }
        if (
            !"ACTIVE".equals(binding.deploymentStatus()) ||
            !binding
                .desiredDeploymentChecksum()
                .equals(binding.deployedChecksum())
        ) {
            throw failure(
                "MODEL_PLAN_BINDING_ACTIVE_REQUIRED",
                "Plan execution binding is not active",
                Kind.CONFLICT
            );
        }
        if (!operationalDagId(binding.id()).equals(binding.dagId())) {
            throw failure(
                "MODEL_PLAN_BINDING_OPERATIONAL_DAG_REQUIRED",
                "Plan execution binding must use its isolated operational DAG",
                Kind.CONFLICT
            );
        }
        List<ScopeEntry> entries = loadEntries(binding);
        if (entries.isEmpty()) {
            throw failure(
                "MODEL_PLAN_BINDING_SCOPE_EMPTY",
                "Plan execution binding has no published models",
                Kind.CONFLICT
            );
        }
        if (!selectedModelSpecIds.isEmpty()) {
            Set<UUID> selected = Set.copyOf(selectedModelSpecIds);
            entries = entries.stream().filter(entry -> selected.contains(entry.modelSpecId())).toList();
            if (entries.size() != selectedModelSpecIds.size()) {
                throw failure("MODEL_OPERATIONAL_RUN_SCOPE_CHANGED", "所选模型不完整或已超出任务部署范围", Kind.CONFLICT);
            }
        }
        UUID groupId = stableUuid(
            "plan-operational-run:" +
            tenant +
            ":" +
            bindingId +
            ":" +
            dagRunId
        );
        UUID invocationId = stableUuid(
            "plan-operational-invocation:" + groupId
        );
        String activeClaim = digest(
            "plan-operational-active:" + tenant + ":" + bindingId
        );
        for (int index = 0; index < entries.size(); index++) {
            ScopeEntry entry = entries.get(index);
            jdbcTemplate.update(
                    """
                    insert into modeling_pipeline_run (
                        id, tenant_id, model_spec_id, idempotency_key,
                        status, airflow_dag_id, airflow_run_id,
                        dbt_selector, target, started_date,
                        version, created_date, last_modified_date,
                        plan_id, model_revision, model_checksum, repair_path,
                        pipeline_run_group_id, implementation_revision,
                        implementation_checksum, environment, run_purpose,
                        attempt, artifact_bundle_checksum,
                        dbt_invocation_id, execution_binding_id,
                        binding_version, trigger_type, logical_date,
                        scope_checksum, operational_active_claim_key
                    ) values (
                        ?, ?, ?, ?, 'QUEUED', ?, ?, ?, ?, null,
                        1, ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, 'OPERATIONAL_RUN',
                        1, ?, ?, ?, ?, ?, ?, ?, ?
                    )
                    """,
                    stableUuid(
                        "plan-operational-row:" +
                        groupId +
                        ":" +
                        entry.modelSpecId()
                    ),
                    tenant,
                    entry.modelSpecId(),
                    "operational:" + groupId + ":" + entry.modelSpecId(),
                    binding.dagId(),
                    dagRunId,
                    selector(entry.dbtUniqueId()),
                    targetName.trim(),
                    Timestamp.from(now),
                    Timestamp.from(now),
                    binding.planId(),
                    entry.modelRevision(),
                    entry.modelChecksum(),
                    "/modeling/plans/" +
                    binding.planId() +
                    "/delivery?bindingId=" +
                    binding.id(),
                    groupId,
                    entry.implementationRevision(),
                    entry.implementationChecksum(),
                    binding.environment(),
                    binding.desiredScopeChecksum(),
                    invocationId,
                    binding.id(),
                    binding.version(),
                    trigger,
                    logicalDate == null
                        ? null
                        : Timestamp.from(logicalDate),
                    binding.desiredScopeChecksum(),
                    index == 0 ? activeClaim : null
            );
        }
        jdbcTemplate.update(
                """
                insert into modeling_operational_run_dispatch (
                    id, tenant_id, binding_id, binding_version,
                    trigger_type, logical_date, execution_target_key,
                    target_name, airflow_dag_id, airflow_run_id,
                    scope_checksum, initiator_id, status, dispatch_attempts,
                    next_attempt_at, created_at, last_modified_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    'PENDING', 0, ?, ?, ?
                )
                """,
                groupId,
                tenant,
                binding.id(),
                binding.version(),
                trigger,
                logicalDate == null
                    ? null
                    : Timestamp.from(logicalDate),
                binding.executionTargetKey(),
                targetName.trim(),
                binding.dagId(),
                dagRunId,
                binding.desiredScopeChecksum(),
                "MANUAL".equals(trigger) ? com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current().id() : null,
                Timestamp.from(now),
                Timestamp.from(now),
                Timestamp.from(now)
        );
        return new OpenedRun(
            groupId,
            tenant,
            binding.planId(),
            binding.id(),
            binding.version(),
            trigger,
            binding.dagId(),
            dagRunId,
            binding.desiredScopeChecksum(),
            null,
            "PENDING",
            false
        );
    }

    public String deploymentBundleChecksum(UUID groupId) {
        var checksums = jdbcTemplate.query("""
            select coalesce(
                     case when binding.desired_scope_checksum=dispatch.scope_checksum
                          then binding.dependency_bundle_checksum end,
                     sa.dependency_bundle_checksum
                   ) as dependency_bundle_checksum
              from modeling_operational_run_dispatch dispatch
              join modeling_plan_execution_binding binding
                on binding.id=dispatch.binding_id and binding.tenant_id=dispatch.tenant_id
               and binding.execution_target_key=dispatch.execution_target_key
              left join modeling_execution_binding_scope_archive sa
                on sa.tenant_id=dispatch.tenant_id and sa.binding_id=dispatch.binding_id
               and sa.scope_checksum=dispatch.scope_checksum
             where dispatch.id=?
               and (binding.desired_scope_checksum=dispatch.scope_checksum or sa.id is not null)
            """, (row,n) -> row.getString("dependency_bundle_checksum"), groupId);
        if (checksums.size()!=1 || checksums.getFirst()==null
            || !checksums.getFirst().matches("^[0-9a-f]{64}$")) {
            throw failure("MODEL_DEPLOYMENT_BUNDLE_REQUIRED",
                "该任务尚未固定依赖包，请重新部署已发布版本", Kind.CONFLICT);
        }
        return checksums.getFirst();
    }

    @Transactional(readOnly = true)
    public OperationalScope loadScope(UUID groupId) {
        List<ScopeArtifactRow> rows = jdbcTemplate.query(
            """
            select d.id as group_id, d.tenant_id, b.plan_id, d.binding_id,
                   d.binding_version, d.execution_target_key,
                   d.target_name, d.airflow_dag_id, d.airflow_run_id,
                   d.scope_checksum, b.desired_deployment_checksum,
                   d.project_bundle_checksum,
                   pr.id as pipeline_run_id, pr.model_spec_id,
                   pr.model_revision, pr.model_checksum,
                   pr.implementation_revision,
                   pr.implementation_checksum, pr.dbt_selector,
                   e.dbt_unique_id,
                   a.path, a.content_checksum, a.content,
                   a.node_kind, a.materialization, cfg.content as execution_settings
              from modeling_operational_run_dispatch d
              join modeling_plan_execution_binding b
                on b.id = d.binding_id
               and b.tenant_id = d.tenant_id
               and (b.desired_scope_checksum = d.scope_checksum
                    or exists(select 1 from modeling_execution_binding_scope_archive sa
                        where sa.tenant_id = d.tenant_id and sa.binding_id = d.binding_id
                          and sa.scope_checksum = d.scope_checksum))
               and b.execution_target_key = d.execution_target_key
              join modeling_pipeline_run pr
                on pr.tenant_id = d.tenant_id
               and pr.pipeline_run_group_id = d.id
               and pr.run_purpose = 'OPERATIONAL_RUN'
               and pr.execution_binding_id=d.binding_id and pr.binding_version=d.binding_version
               and pr.plan_id=b.plan_id and pr.environment=b.environment and pr.target=d.target_name
              join modeling_execution_binding_dispatch_entry_snapshot e
                on e.tenant_id=pr.tenant_id and e.binding_id=d.binding_id
               and e.scope_checksum=d.scope_checksum and e.model_spec_id=pr.model_spec_id
               and e.model_revision=pr.model_revision and e.model_checksum=pr.model_checksum
               and e.implementation_revision=pr.implementation_revision and e.implementation_checksum=pr.implementation_checksum
               and e.plan_id=pr.plan_id and e.environment=pr.environment and e.execution_target_key=d.execution_target_key
              join modeling_dbt_artifact a
                on a.model_spec_id = pr.model_spec_id
               and a.revision = pr.model_revision
               and a.model_checksum = pr.model_checksum
               and a.implementation_revision =
                   pr.implementation_revision
               and a.ownership = e.ownership
               and (
                    a.status = 'COMPILED'
                    or (
                        a.status = 'IMPORTED'
                        and a.node_kind in ('STG', 'EPHEMERAL')
                        and lower(a.path) like 'models/%.sql'
                    )
                    or (
                        a.status = 'IMPORTED'
                        and a.node_kind = 'SOURCE'
                        and a.artifact_type = 'SCHEMA'
                        and position('models/_dts_import_sources/' in lower(a.path)) = 1
                    )
               )
               and (
                    a.artifact_type in ('SQL', 'TEST', 'STG_SQL')
                    or (
                        a.artifact_type = 'SCHEMA'
                        and (
                            lower(a.path) like '%.yml'
                            or lower(a.path) like '%.yaml'
                            or (a.status = 'COMPILED' and a.node_kind = 'MODEL'
                                and a.dbt_unique_id = e.dbt_unique_id and lower(a.path) like 'models/%.sql#schema')
                        )
                    )
               )
              left join modeling_dbt_artifact cfg
                on cfg.model_spec_id = a.model_spec_id
               and cfg.revision = a.revision and cfg.model_checksum = a.model_checksum
               and cfg.implementation_revision = a.implementation_revision
               and cfg.ownership = a.ownership
               and (cfg.dbt_unique_id = a.dbt_unique_id or cfg.path = '.dts/dbt-project-bundle.json')
               and cfg.artifact_type = 'CONFIG' and cfg.status in ('COMPILED', 'IMPORTED')
             where d.id = ?
             order by pr.model_spec_id, a.artifact_key, a.id
            """,
            (row, rowNumber) ->
                new ScopeArtifactRow(
                    row.getObject("group_id", UUID.class),
                    row.getString("tenant_id"),
                    row.getObject("plan_id", UUID.class),
                    row.getObject("binding_id", UUID.class),
                    row.getInt("binding_version"),
                    row.getString("execution_target_key"),
                    row.getString("target_name"),
                    row.getString("airflow_dag_id"),
                    row.getString("airflow_run_id"),
                    row.getString("scope_checksum"),
                    row.getString("desired_deployment_checksum"),
                    row.getString("project_bundle_checksum"),
                    row.getObject("pipeline_run_id", UUID.class),
                    row.getObject("model_spec_id", UUID.class),
                    row.getInt("model_revision"),
                    row.getString("model_checksum"),
                    row.getInt("implementation_revision"),
                    row.getString("implementation_checksum"),
                    row.getString("dbt_selector"),
                    row.getString("dbt_unique_id"),
                    row.getString("path"),
                    row.getString("content_checksum"),
                    row.getString("content"),
                    row.getString("node_kind"),
                    row.getString("materialization"),
                    DbtArtifactExecutionSettings.read(row.getString("execution_settings"), row.getString("path"))
                ),
            groupId
        );
        if (rows.isEmpty()) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_NOT_FOUND",
                "Operational run scope does not exist",
                Kind.NOT_FOUND
            );
        }
        ScopeArtifactRow first = rows.getFirst();
        Map<UUID, List<ScopeArtifactRow>> grouped =
            new LinkedHashMap<>();
        rows.forEach(row ->
            grouped
                .computeIfAbsent(
                    row.modelSpecId(),
                    ignored -> new ArrayList<>()
                )
                .add(row)
        );
        requireCompleteOperationalScope(groupId, grouped.size());
        List<CandidateArtifactEntry> entries = grouped
            .values()
            .stream()
            .map(modelRows -> {
                ScopeArtifactRow model = modelRows.getFirst();
                return new CandidateArtifactEntry(
                    model.modelSpecId(),
                    model.modelRevision(),
                    model.modelChecksum(),
                    model.implementationRevision(),
                    model.implementationChecksum(),
                    model.dbtUniqueId(),
                    modelRows
                        .stream()
                        .map(row ->
                            new CandidateArtifact(
                                row.path(),
                                row.contentChecksum(),
                                row.content(),
                                row.nodeKind(),
                                row.materialization(),
                                row.executionSettings()
                            )
                        )
                        .toList()
                );
            })
            .toList();
        return new OperationalScope(
            first.groupId(),
            first.tenantId(),
            first.bindingId(),
            first.bindingVersion(),
            first.executionTargetKey(),
            first.targetName(),
            first.airflowDagId(),
            first.airflowRunId(),
            first.scopeChecksum(),
            first.deploymentChecksum(),
            first.projectBundleChecksum(),
            ImportedDbtTechnicalDependencies.attach(jdbcTemplate, first.tenantId(), first.planId(), entries,
                message -> failure("MODEL_OPERATIONAL_RUN_SCOPE_CHANGED", message, Kind.CONFLICT))
        );
    }

    @Transactional(readOnly = true)
    public String tenantForBinding(UUID bindingId) {
        if (bindingId == null) {
            throw new IllegalArgumentException("bindingId is required");
        }
        List<String> tenants = jdbcTemplate.query(
            """
            select tenant_id
              from modeling_plan_execution_binding
             where id = ?
            """,
            (row, rowNumber) -> row.getString("tenant_id"),
            bindingId
        );
        if (tenants.isEmpty()) {
            throw failure(
                "MODEL_PLAN_BINDING_NOT_FOUND",
                "Plan execution binding does not exist",
                Kind.NOT_FOUND
            );
        }
        return tenants.getFirst();
    }

    @Transactional(readOnly = true)
    public Optional<PreparedDispatch> findPrepared(UUID groupId) {
        return jdbcTemplate
            .query(
                """
                select id, project_bundle_checksum,
                       runtime_token_digest,
                       runtime_token_expires_at, status
                  from modeling_operational_run_dispatch
                 where id = ?
                   and project_bundle_checksum is not null
                   and runtime_token_digest is not null
                   and runtime_token_expires_at is not null
                """,
                (row, rowNumber) ->
                    new PreparedDispatch(
                        row.getObject("id", UUID.class),
                        row.getString("project_bundle_checksum"),
                        row.getString("runtime_token_digest"),
                        instant(
                            row.getTimestamp(
                                "runtime_token_expires_at"
                            )
                        ),
                        row.getString("status")
                    ),
                groupId
            )
            .stream()
            .findFirst();
    }

    @Transactional
    public Optional<OpenedRun> claimRecoverableManual(
        Instant now
    ) {
        Instant staleClaim = now.minusSeconds(30);
        Instant staleSubmission = now.minusSeconds(300);
        Instant nextAttempt = now.plusSeconds(30);
        List<UUID> claimed = jdbcTemplate.query(
            """
            with candidate as (
                select d.id
                  from modeling_operational_run_dispatch d
                 where d.trigger_type = 'MANUAL'
                   and exists (select 1 from modeling_run_plan rp where rp.consumed_run_group_id = d.id)
                   and d.cancel_requested_at is null
                   and d.recovery_request_id is null
                   and coalesce(d.last_error_code,'') not in ('DBT_MANAGED_STOP_UNCONFIRMED','MODEL_RUN_COMMIT_STATE_UNKNOWN')
                   and d.status in (
                       'PENDING', 'CLAIMED', 'SUBMITTED', 'UNKNOWN'
                   )
                   and (
                       d.status <> 'SUBMITTED'
                       or d.last_modified_at <= ?
                   )
                   and (
                       d.next_attempt_at is null
                       or d.next_attempt_at <= ?
                   )
                   and (
                       d.claimed_at is null
                       or d.claimed_at <= ?
                   )
                 order by d.next_attempt_at nulls first,
                          d.created_at, d.id
                 for update skip locked
                 limit 1
            )
            update modeling_operational_run_dispatch d
               set claimed_at = ?, next_attempt_at = ?,
                   dispatch_attempts = dispatch_attempts + 1,
                   last_modified_at = ?
              from candidate
             where d.id = candidate.id
            returning d.id
            """,
            (row, rowNumber) -> row.getObject("id", UUID.class),
            Timestamp.from(staleSubmission),
            Timestamp.from(now),
            Timestamp.from(staleClaim),
            Timestamp.from(now),
            Timestamp.from(nextAttempt),
            Timestamp.from(now)
        );
        if (claimed.isEmpty()) return Optional.empty();
        return findOpened(claimed.getFirst());
    }

    @Transactional
    public boolean attachPreparedRuntime(
        UUID groupId,
        String projectBundleChecksum,
        String tokenDigest,
        Instant expiresAt,
        boolean airflowAlreadyOpened,
        Instant now
    ) {
        String status = airflowAlreadyOpened ? "SUBMITTED" : "CLAIMED";
        int dispatch = jdbcTemplate.update(
            """
            update modeling_operational_run_dispatch
               set project_bundle_checksum = ?,
                   runtime_token_digest = ?,
                   runtime_token_expires_at = ?,
                   status = ?, claimed_at = ?,
                   dispatch_attempts = dispatch_attempts + 1,
                   last_modified_at = ?
             where id = ? and status in ('PENDING', 'UNKNOWN')
               and project_bundle_checksum is null
               and runtime_token_digest is null
            """,
            projectBundleChecksum,
            tokenDigest,
            Timestamp.from(expiresAt),
            status,
            Timestamp.from(now),
            Timestamp.from(now),
            groupId
        );
        if (dispatch != 1) return false;
        jdbcTemplate.update(
            """
            update modeling_pipeline_run
               set artifact_bundle_checksum = ?,
                   scoped_bundle_checksum = ?,
                   last_modified_date = ?
             where pipeline_run_group_id = ?
               and run_purpose = 'OPERATIONAL_RUN'
               and status = 'QUEUED'
            """,
            projectBundleChecksum,
            projectBundleChecksum,
            Timestamp.from(now),
            groupId
        );
        if (airflowAlreadyOpened) {
            jdbcTemplate.update(
                """
                update modeling_pipeline_run
                   set status = 'RUNNING',
                       started_date = coalesce(started_date, ?),
                       last_modified_date = ?
                 where pipeline_run_group_id = ?
                   and run_purpose = 'OPERATIONAL_RUN'
                   and status = 'QUEUED'
                """,
                Timestamp.from(now),
                Timestamp.from(now),
                groupId
            );
        }
        return true;
    }

    @Transactional
    public boolean refreshRuntimeToken(
        UUID groupId,
        String tokenDigest,
        Instant expiresAt,
        Instant now
    ) {
        return (
            jdbcTemplate.update(
                """
                update modeling_operational_run_dispatch
                   set runtime_token_digest = ?,
                       runtime_token_expires_at = ?,
                       last_modified_at = ?
                 where id = ?
                   and status in ('CLAIMED', 'UNKNOWN')
                   and runtime_consumed_at is null
                   and project_bundle_checksum is not null
                """,
                tokenDigest,
                Timestamp.from(expiresAt),
                Timestamp.from(now),
                groupId
            ) ==
            1
        );
    }

    @Transactional
    public boolean markSubmitted(UUID groupId, Instant now) {
        int updated = jdbcTemplate.update(
            """
            update modeling_operational_run_dispatch
               set status = 'SUBMITTED', last_error_code = null,
                   last_modified_at = ?
             where id = ? and status in ('CLAIMED', 'UNKNOWN')
            """,
            Timestamp.from(now),
            groupId
        );
        if (updated == 1) {
            jdbcTemplate.update(
                """
                update modeling_pipeline_run
                   set status = 'RUNNING',
                       started_date = coalesce(started_date, ?),
                       last_modified_date = ?
                 where pipeline_run_group_id = ?
                   and run_purpose = 'OPERATIONAL_RUN'
                   and status = 'QUEUED'
                """,
                Timestamp.from(now),
                Timestamp.from(now),
                groupId
            );
        }
        return updated == 1;
    }

    @Transactional
    public boolean markUnknown(
        UUID groupId,
        String errorCode,
        Instant now
    ) {
        int updated=jdbcTemplate.update(
                """
                update modeling_operational_run_dispatch
                   set status = 'UNKNOWN', last_error_code = ?,
                       next_attempt_at = ?, last_modified_at = ?
                 where id = ? and status in (
                     'PENDING', 'CLAIMED', 'SUBMITTED', 'UNKNOWN'
                 )
                """,
                required(errorCode, "errorCode"),
                Timestamp.from(now.plusSeconds(30)),
                Timestamp.from(now),
                groupId
            );
        if (updated==1 && List.of("DBT_MANAGED_STOP_UNCONFIRMED","MODEL_RUN_COMMIT_STATE_UNKNOWN").contains(errorCode)) {
            requestStopRecovery(groupId,stableUuid("model-stop-recovery:"+groupId),now,false);
        }
        return updated==1;
    }

    @Transactional
    public Optional<RuntimeRecord> lockRuntimeSpec(String tokenDigest) {
        return jdbcTemplate
            .query(
                """
                with locked_dispatch as (
                    select *
                      from modeling_operational_run_dispatch
                     where runtime_token_digest = ?
                       and status in (
                           'CLAIMED', 'SUBMITTED', 'UNKNOWN'
                       )
                     for update
                )
                select d.id, d.tenant_id, d.binding_id,
                       d.binding_version, d.execution_target_key,
                       d.target_name, d.airflow_dag_id,
                       d.airflow_run_id, d.project_bundle_checksum,
                       d.runtime_token_digest,
                       d.runtime_token_expires_at,
                       d.profile_lease_id, d.runtime_consumed_at,
                       b.environment,
                       string_agg(
                           pr.dbt_selector,
                           ' ' order by pr.model_spec_id
                       ) as selector,
                       (
                           array_agg(
                               pr.id order by pr.model_spec_id, pr.id
                           )
                       )[1] as pipeline_run_id
                  from locked_dispatch d
                  join modeling_plan_execution_binding b
                    on b.id = d.binding_id
                   and b.tenant_id = d.tenant_id
                  join modeling_pipeline_run pr
                    on pr.tenant_id = d.tenant_id
                   and pr.pipeline_run_group_id = d.id
                   and pr.run_purpose = 'OPERATIONAL_RUN'
                 group by
                       d.id, d.tenant_id, d.binding_id,
                       d.binding_version, d.execution_target_key,
                       d.target_name, d.airflow_dag_id,
                       d.airflow_run_id, d.project_bundle_checksum,
                       d.runtime_token_digest,
                       d.runtime_token_expires_at,
                       d.profile_lease_id, d.runtime_consumed_at,
                       b.environment
                """,
                (row, rowNumber) ->
                    new RuntimeRecord(
                        row.getObject("id", UUID.class),
                        row.getString("tenant_id"),
                        row.getObject("binding_id", UUID.class),
                        row.getInt("binding_version"),
                        row.getString("execution_target_key"),
                        row.getString("target_name"),
                        row.getString("airflow_dag_id"),
                        row.getString("airflow_run_id"),
                        row.getString("project_bundle_checksum"),
                        row.getString("runtime_token_digest"),
                        instant(
                            row.getTimestamp(
                                "runtime_token_expires_at"
                            )
                        ),
                        row.getObject("profile_lease_id", UUID.class),
                        instant(
                            row.getTimestamp("runtime_consumed_at")
                        ),
                        row.getString("environment"),
                        row.getString("selector"),
                        row.getObject("pipeline_run_id", UUID.class)
                    ),
                tokenDigest
            )
            .stream()
            .findFirst();
    }

    @Transactional(readOnly = true)
    public EvidenceScope loadEvidenceScope(UUID groupId) {
        List<EvidenceEntry> entries = jdbcTemplate.query(
            """
            select pr.id as pipeline_run_id, pr.model_spec_id,
                   pr.model_revision, pr.model_checksum,
                   pr.implementation_revision,
                   pr.implementation_checksum,
                   e.ownership as implementation_mode,
                   e.dbt_unique_id, e.target_identifier,
                   coalesce((
                       select string_agg(
                           field.value ->> 'name',
                           chr(31) order by field.ordinality
                       )
                         from jsonb_array_elements(
                             coalesce(
                                 sr.snapshot_json -> 'fields',
                                 '[]'::jsonb
                             )
                         ) with ordinality field(value, ordinality)
                   ), '') as expected_columns
              from modeling_pipeline_run pr
              join modeling_operational_run_dispatch d
                on d.tenant_id = pr.tenant_id
               and d.id = pr.pipeline_run_group_id
              join modeling_plan_execution_binding b
                on b.tenant_id = d.tenant_id
               and b.id = d.binding_id
               and (b.desired_scope_checksum = d.scope_checksum
                    or exists(select 1 from modeling_execution_binding_scope_archive sa
                        where sa.tenant_id = d.tenant_id and sa.binding_id = d.binding_id
                          and sa.scope_checksum = d.scope_checksum))
               and b.execution_target_key = d.execution_target_key
              join modeling_execution_binding_dispatch_entry_snapshot e
                on e.tenant_id=pr.tenant_id and e.binding_id=d.binding_id
               and e.scope_checksum=d.scope_checksum and e.model_spec_id=pr.model_spec_id
               and e.model_revision=pr.model_revision and e.model_checksum=pr.model_checksum
               and e.implementation_revision=pr.implementation_revision and e.implementation_checksum=pr.implementation_checksum
               and e.plan_id=pr.plan_id and e.environment=pr.environment and e.execution_target_key=d.execution_target_key
              join modeling_model_spec_revision sr
                on sr.tenant_id = pr.tenant_id
               and sr.model_spec_id = pr.model_spec_id
               and sr.revision = pr.model_revision
               and sr.content_checksum = pr.model_checksum
             where pr.pipeline_run_group_id = ?
               and pr.run_purpose = 'OPERATIONAL_RUN'
               and pr.execution_binding_id=d.binding_id and pr.binding_version=d.binding_version
               and pr.plan_id=b.plan_id and pr.environment=b.environment and pr.target=d.target_name
             order by pr.model_spec_id, pr.id
            """,
            (row, rowNumber) ->
                new EvidenceEntry(
                    row.getObject("pipeline_run_id", UUID.class),
                    row.getObject("model_spec_id", UUID.class),
                    row.getInt("model_revision"),
                    row.getString("model_checksum"),
                    row.getInt("implementation_revision"),
                    row.getString("implementation_checksum"),
                    row.getString("implementation_mode"),
                    row.getString("dbt_unique_id"),
                    row.getString("target_identifier"),
                    expectedColumns(row.getString("expected_columns"))
                ),
            groupId
        );
        if (entries.isEmpty()) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_NOT_FOUND",
                "Operational run evidence scope does not exist",
                Kind.NOT_FOUND
            );
        }
        requireCompleteOperationalScope(groupId, entries.size());
        List<EvidenceHeader> headers = jdbcTemplate.query(
            """
            select d.id, d.tenant_id, d.binding_id,
                   d.binding_version, d.execution_target_key,
                   d.project_bundle_checksum, d.profile_lease_id,
                   l.credential_version_ref
              from modeling_operational_run_dispatch d
              join modeling_dbt_runtime_profile_lease l
                on l.id = d.profile_lease_id
               and l.tenant_id = d.tenant_id
             where d.id = ?
               and d.status in (
                   'SUBMITTED', 'UNKNOWN', 'FAILED', 'COMPLETED'
               )
            """,
            (row, rowNumber) ->
                new EvidenceHeader(
                    row.getObject("id", UUID.class),
                    row.getString("tenant_id"),
                    row.getObject("binding_id", UUID.class),
                    row.getInt("binding_version"),
                    row.getString("execution_target_key"),
                    row.getString("project_bundle_checksum"),
                    row.getObject("profile_lease_id", UUID.class),
                    row.getString("credential_version_ref")
                ),
            groupId
        );
        if (headers.isEmpty()) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_RUNTIME_INCOMPLETE",
                "Operational run profile evidence is unavailable",
                Kind.CONFLICT
            );
        }
        EvidenceHeader header = headers.getFirst();
        return new EvidenceScope(
            header.groupId(),
            header.tenantId(),
            header.bindingId(),
            header.bindingVersion(),
            header.executionTargetKey(),
            header.projectBundleChecksum(),
            header.profileLeaseId(),
            header.credentialVersionRef(),
            entries
        );
    }

    @Transactional
    public boolean recordVerifiedNode(UUID group, UUID pipelineRun, UUID invocation, Instant now) {
        if (lockTerminalRun(group)) return false;
        return jdbcTemplate.update("""
            update modeling_pipeline_run set status='BUILT',dbt_invocation_id=?,
                started_date=coalesce(started_date,?),last_modified_date=?
            where pipeline_run_group_id=? and id=? and run_purpose='OPERATIONAL_RUN'
              and status in ('QUEUED','RUNNING','CANCEL_REQUESTED','DBT_SUCCEEDED','BUILT')
            """,invocation,Timestamp.from(now),Timestamp.from(now),group,pipelineRun)==1;
    }

    @Transactional
    public int markDbtSucceeded(
        UUID groupId,
        UUID invocationId,
        Instant now
    ) {
        return jdbcTemplate.update(
            """
            update modeling_pipeline_run
               set status = 'DBT_SUCCEEDED',
                   dbt_invocation_id = ?,
                   started_date = coalesce(started_date, ?),
                   last_modified_date = ?
             where pipeline_run_group_id = ?
               and run_purpose = 'OPERATIONAL_RUN'
               and status in ('RUNNING', 'QUEUED')
            """,
            invocationId,
            Timestamp.from(now),
            Timestamp.from(now),
            groupId
        );
    }

    @Transactional
    public int markRelationsVerified(UUID groupId, Instant now) {
        return jdbcTemplate.update(
            """
            update modeling_pipeline_run
               set status = 'BUILT', last_modified_date = ?
             where pipeline_run_group_id = ?
               and run_purpose = 'OPERATIONAL_RUN'
               and status = 'DBT_SUCCEEDED'
            """,
            Timestamp.from(now),
            groupId
        );
    }

    @Transactional
    public Control requestCancel(String tenant, UUID plan, UUID binding, UUID group, Instant now) {
        var states = jdbcTemplate.query("""
            select d.status from modeling_operational_run_dispatch d
            join modeling_plan_execution_binding b on b.id=d.binding_id and b.tenant_id=d.tenant_id
            where d.id=? and d.tenant_id=? and d.binding_id=? and b.plan_id=? for update of d
            """, (row, n) -> row.getString(1), group, tenant, binding, plan);
        if (states.isEmpty()) throw failure("MODEL_OPERATIONAL_RUN_NOT_FOUND", "运行实例不存在", Kind.NOT_FOUND);
        if (!List.of("COMPLETED", "FAILED", "BLOCKED").contains(states.getFirst())) {
            jdbcTemplate.update("""
                update modeling_operational_run_dispatch set cancel_requested_at=coalesce(cancel_requested_at,?),last_modified_at=? where id=?
                """, Timestamp.from(now), Timestamp.from(now), group);
            jdbcTemplate.update("""
                update modeling_pipeline_run set status='CANCEL_REQUESTED',last_modified_date=?
                where pipeline_run_group_id=? and run_purpose='OPERATIONAL_RUN' and status in ('QUEUED','RUNNING')
                """, Timestamp.from(now), group);
            Boolean notStarted = jdbcTemplate.queryForObject(
                "select profile_lease_id is null and runtime_consumed_at is null from modeling_operational_run_dispatch where id=?", Boolean.class, group);
            if (Boolean.TRUE.equals(notStarted)) finalizeCancelled(group, now);
            else requestStopRecovery(group,stableUuid("model-stop-recovery:"+group),now,false);
        }
        return control(group);
    }

    @Transactional(readOnly=true)
    public Control control(UUID group) {
        return jdbcTemplate.query("select cancel_requested_at is not null,status from modeling_operational_run_dispatch where id=?",
            (row,n) -> new Control(row.getBoolean(1),row.getString(2)),group).stream().findFirst()
            .orElseThrow(() -> failure("MODEL_OPERATIONAL_RUN_NOT_FOUND","运行实例不存在",Kind.NOT_FOUND));
    }

    public record Control(boolean cancelRequested, String dispatchStatus) {}

    @Transactional
    public int finalizeCancelled(UUID group, Instant now) {
        if (lockTerminalRun(group)) return 0;
        int count=jdbcTemplate.update("""
            update modeling_pipeline_run set status=case when status='BUILT' then 'SUCCEEDED' else 'CANCELLED' end,
                finished_date=?,message=case when status='BUILT' then null else 'MODEL_RUN_CANCELLED' end,
                operational_active_claim_key=null,operational_output_claim_key=null,last_modified_date=?
            where pipeline_run_group_id=? and run_purpose='OPERATIONAL_RUN'
                and status not in ('SUCCEEDED','FAILED','CANCELLED','TRIAL_SUCCEEDED','TRIAL_FAILED')
            """,Timestamp.from(now),Timestamp.from(now),group);
        jdbcTemplate.update("""
            update modeling_operational_run_dispatch set status='FAILED',last_error_code='MODEL_RUN_CANCELLED',last_modified_at=?
            where id=? and status not in ('COMPLETED','FAILED')
            """,Timestamp.from(now),group);
        return count;
    }

    @Transactional
    public int finalizeTrial(UUID groupId, boolean succeeded, String errorCode, Instant now) {
        if (lockTerminalRun(groupId)) return 0;
        Boolean trial = jdbcTemplate.queryForObject(
            "select exists(select 1 from modeling_run_plan where consumed_run_group_id=? and document->'request'->>'mode'='TRIAL')",
            Boolean.class, groupId);
        if (!Boolean.TRUE.equals(trial)) throw failure("MODEL_TRIAL_RUN_REQUIRED", "该实例不是只读试算", Kind.CONFLICT);
        int count = jdbcTemplate.update("""
            update modeling_pipeline_run
               set status=?, finished_date=?, message=?, operational_active_claim_key=null,
                   operational_output_claim_key=null,last_modified_date=?
             where pipeline_run_group_id=? and run_purpose='OPERATIONAL_RUN'
               and status not in ('TRIAL_SUCCEEDED','TRIAL_FAILED')
            """, succeeded ? "TRIAL_SUCCEEDED" : "TRIAL_FAILED", Timestamp.from(now), errorCode, Timestamp.from(now), groupId);
        jdbcTemplate.update("""
            update modeling_operational_run_dispatch set status=?,last_error_code=?,last_modified_at=? where id=?
            """, succeeded ? "COMPLETED" : "FAILED", errorCode, Timestamp.from(now), groupId);
        return count;
    }

    @Transactional
    public int finalizeSucceeded(UUID groupId, Instant now) {
        if (lockTerminalRun(groupId)) return 0;
        Integer expected = jdbcTemplate.queryForObject(
            """
            select count(*)
              from modeling_pipeline_run
             where pipeline_run_group_id = ?
               and run_purpose = 'OPERATIONAL_RUN'
            """,
            Integer.class,
            groupId
        );
        int updated = jdbcTemplate.update(
            """
            update modeling_pipeline_run
               set status = 'SUCCEEDED', finished_date = ?,
                   operational_active_claim_key = null,
                   operational_output_claim_key = null,
                   last_modified_date = ?
             where pipeline_run_group_id = ?
               and run_purpose = 'OPERATIONAL_RUN'
               and status = 'BUILT'
            """,
            Timestamp.from(now),
            Timestamp.from(now),
            groupId
        );
        if (expected == null || expected < 1 || updated != expected) {
            throw failure(
                "MODEL_DBT_FINALIZE_PRECONDITION_FAILED",
                "Operational run cannot be finalized as successful",
                Kind.CONFLICT
            );
        }
        jdbcTemplate.update(
            """
            update modeling_operational_run_dispatch
               set status = 'COMPLETED', last_error_code = null,
                   last_modified_at = ?
             where id = ? and status in ('SUBMITTED', 'UNKNOWN')
            """,
            Timestamp.from(now),
            groupId
        );
        return updated;
    }

    @Transactional
    public int finalizeFailed(
        UUID groupId,
        String errorCode,
        Instant now
    ) {
        if (lockTerminalRun(groupId)) return 0;
        int updated = jdbcTemplate.update(
            """
            update modeling_pipeline_run
               set status = case when status='BUILT' then 'SUCCEEDED' else 'FAILED' end, finished_date = ?,
                   message = case when status='BUILT' then null else ? end, operational_active_claim_key = null,
                   operational_output_claim_key = null,
                   last_modified_date = ?
             where pipeline_run_group_id = ?
               and run_purpose = 'OPERATIONAL_RUN'
               and status not in ('SUCCEEDED', 'FAILED', 'CANCELLED', 'TRIAL_SUCCEEDED', 'TRIAL_FAILED')
            """,
            Timestamp.from(now),
            required(errorCode, "errorCode"),
            Timestamp.from(now),
            groupId
        );
        jdbcTemplate.update(
            """
            update modeling_operational_run_dispatch
               set status = 'FAILED', last_error_code = ?,
                   last_modified_at = ?
             where id = ? and status <> 'COMPLETED'
            """,
            required(errorCode, "errorCode"),
            Timestamp.from(now),
            groupId
        );
        return updated;
    }

    /** A retry reports the committed outcome, even when its requested outcome differs. */
    @Transactional(readOnly = true)
    public Optional<RunCompletion> completion(UUID groupId) {
        return jdbcTemplate.query("""
            select d.status,d.last_error_code,count(pr.id) as model_count,
                   coalesce(bool_or(pr.status in ('TRIAL_SUCCEEDED','TRIAL_FAILED')),false) as trial
              from modeling_operational_run_dispatch d
              left join modeling_pipeline_run pr on pr.pipeline_run_group_id=d.id
               and pr.tenant_id=d.tenant_id and pr.run_purpose='OPERATIONAL_RUN'
             where d.id=? and d.status in ('COMPLETED','FAILED','BLOCKED')
             group by d.id,d.status,d.last_error_code
            """, (row,n) -> {
                String status;
                if ("MODEL_RUN_CANCELLED".equals(row.getString("last_error_code"))) status="CANCELLED";
                else if (row.getBoolean("trial")) status="COMPLETED".equals(row.getString("status")) ? "TRIAL_SUCCEEDED" : "TRIAL_FAILED";
                else status="COMPLETED".equals(row.getString("status")) ? "SUCCEEDED" : "FAILED";
                return new RunCompletion(status,row.getInt("model_count"));
            },groupId).stream().findFirst();
    }

    public record RunCompletion(String status,int modelCount) {}

    @Transactional
    public Control requestRecovery(String tenant,UUID plan,UUID binding,UUID group,UUID request,Instant now) {
        var eligible=jdbcTemplate.query("""
            select d.status,d.cancel_requested_at,d.profile_lease_id
              from modeling_operational_run_dispatch d
              join modeling_plan_execution_binding b on b.id=d.binding_id and b.tenant_id=d.tenant_id
             where d.id=? and d.tenant_id=? and d.binding_id=? and b.plan_id=? for update of d
            """,(row,n) -> new RecoveryEligibility(row.getString("status"),row.getTimestamp("cancel_requested_at")!=null,
                row.getObject("profile_lease_id",UUID.class)),group,tenant,binding,plan);
        if (eligible.isEmpty()) throw failure("MODEL_OPERATIONAL_RUN_NOT_FOUND","运行实例不存在",Kind.NOT_FOUND);
        var state=eligible.getFirst();
        if (List.of("COMPLETED","FAILED","BLOCKED").contains(state.status())) return control(group);
        if ((!"UNKNOWN".equals(state.status()) && !state.cancelRequested()) || state.leaseId()==null) {
            throw failure("MODEL_RUN_RECOVERY_NOT_READY","仅已请求停止或待核验且已取得运行身份的实例可恢复确认",Kind.CONFLICT);
        }
        requestStopRecovery(group,request,now,true);
        return control(group);
    }

    private record RecoveryEligibility(String status,boolean cancelRequested,UUID leaseId) {}

    @Transactional
    public void requestStopRecovery(UUID group,UUID requestId,Instant now,boolean explicit) {
        jdbcTemplate.update("""
            update modeling_operational_run_dispatch set
                recovery_request_id=case when ? then ? else coalesce(recovery_request_id,?) end,
                next_attempt_at=?,last_modified_at=?
             where id=? and status in ('SUBMITTED','UNKNOWN','CLAIMED') and profile_lease_id is not null
            """,explicit,requestId,requestId,Timestamp.from(now),Timestamp.from(now),group);
    }

    @Transactional
    public Optional<StopRecovery> claimStopRecovery(Instant now) {
        return jdbcTemplate.query("""
            with candidate as (
                select d.id from modeling_operational_run_dispatch d
                 where d.status in ('SUBMITTED','UNKNOWN','CLAIMED') and d.recovery_request_id is not null
                   and d.recovery_request_id is distinct from d.recovery_submitted_id
                   and d.profile_lease_id is not null and (d.next_attempt_at is null or d.next_attempt_at<=?)
                   and exists(select 1 from modeling_run_plan p where p.consumed_run_group_id=d.id)
                 order by d.next_attempt_at nulls first,d.created_at,d.id for update skip locked limit 1
            ) update modeling_operational_run_dispatch d set next_attempt_at=?,last_modified_at=?
                from candidate where d.id=candidate.id returning d.id,d.recovery_request_id
            """,(row,n) -> new StopRecovery(row.getObject("id",UUID.class),row.getObject("recovery_request_id",UUID.class)),
            Timestamp.from(now),Timestamp.from(now.plusSeconds(60)),Timestamp.from(now)).stream().findFirst();
    }

    @Transactional
    public void recoverySubmitted(UUID group,UUID request) {
        jdbcTemplate.update("update modeling_operational_run_dispatch set recovery_submitted_id=? where id=? and recovery_request_id=?",
            request,group,request);
    }

    @Transactional(readOnly=true)
    public boolean isRecoveryRequest(UUID group,UUID request) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
            "select exists(select 1 from modeling_operational_run_dispatch where id=? and recovery_request_id=?)",
            Boolean.class,group,request));
    }

    public record StopRecovery(UUID groupId,UUID requestId) {}

    @Transactional
    public boolean acceptEvidence(UUID groupId) {
        return !lockTerminalRun(groupId);
    }

    /** Freeze output ownership in the existing run rows, independently of mutable task entries. */
    @Transactional
    public void claimOutputs(UUID groupId,com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Target target) {
        if (lockTerminalRun(groupId)) return;
        var outputs=jdbcTemplate.query("""
            select pr.id,e.target_identifier,pr.operational_output_claim_key
              from modeling_pipeline_run pr
              join modeling_operational_run_dispatch d on d.id=pr.pipeline_run_group_id and d.tenant_id=pr.tenant_id
              join modeling_execution_binding_entry_snapshot e on e.binding_id=d.binding_id and e.tenant_id=pr.tenant_id
               and e.model_spec_id=pr.model_spec_id and e.model_revision=pr.model_revision and e.model_checksum=pr.model_checksum
               and e.implementation_revision=pr.implementation_revision and e.implementation_checksum=pr.implementation_checksum
             where d.id=? and pr.run_purpose='OPERATIONAL_RUN'
             order by e.target_identifier,pr.id
            """,(row,n) -> new OutputClaim(row.getObject("id",UUID.class),row.getString("target_identifier"),
                row.getString("operational_output_claim_key")),groupId);
        requireCompleteOperationalScope(groupId,outputs.size());
        for (var output:outputs) {
            // A datasource/database/table name is reserved across plans, tenants and environment labels.
            // Omitting schema is conservative: native dbt schema rules cannot evade the same-table claim.
            String key=digest("model-output-v1:"+target.dataSourceId()+":"+target.database()+":"+output.identifier());
            if (output.key()!=null && !output.key().equals(key)) {
                throw failure("MODEL_RUN_OUTPUT_TARGET_CHANGED","运行实例的固定产出目标已经变化",Kind.CONFLICT);
            }
            try {
                jdbcTemplate.update("update modeling_pipeline_run set operational_output_claim_key=? where id=?",
                    key,output.runId());
            } catch (DuplicateKeyException busy) {
                var translated=failure("MODEL_OPERATIONAL_RUN_CONCURRENT","相同目标表已有运行实例，请等待该实例结束后再提交",Kind.CONFLICT);
                translated.initCause(busy);
                throw translated;
            }
        }
    }

    private record OutputClaim(UUID runId,String identifier,String key) {}

    private boolean lockTerminalRun(UUID groupId) {
        var states=jdbcTemplate.query("select status from modeling_operational_run_dispatch where id=? for update",
            (row,n) -> row.getString(1),groupId);
        if (states.isEmpty()) throw failure("MODEL_OPERATIONAL_RUN_NOT_FOUND","运行实例不存在",Kind.NOT_FOUND);
        return List.of("COMPLETED","FAILED","BLOCKED").contains(states.getFirst());
    }

    @Transactional
    public boolean attachRuntimeLease(
        UUID groupId,
        UUID leaseId,
        Instant now
    ) {
        return (
            jdbcTemplate.update(
                """
                update modeling_operational_run_dispatch
                   set profile_lease_id = ?, runtime_consumed_at = ?,
                       last_modified_at = ?
                 where id = ?
                   and status in ('CLAIMED', 'SUBMITTED', 'UNKNOWN')
                   and profile_lease_id is null
                   and runtime_consumed_at is null
                """,
                leaseId,
                Timestamp.from(now),
                Timestamp.from(now),
                groupId
            ) ==
            1
        );
    }

    private BindingScope lockBinding(
        String tenantId,
        UUID planId,
        UUID bindingId
    ) {
        // Serialize only durable claim creation with deployment changes; no warehouse computation holds this lock.
        List<UUID> plans = jdbcTemplate.query("""
            select plan.id from modeling_warehouse_plan plan
              join modeling_plan_execution_binding binding
                on binding.plan_id=plan.id and binding.tenant_id=plan.tenant_id
             where binding.tenant_id=? and binding.id=?
               and (?::uuid is null or plan.id=?::uuid)
             for update of plan
            """, (row,n) -> row.getObject("id", UUID.class), tenantId, bindingId, planId, planId);
        if (plans.isEmpty()) throw failure("MODEL_PLAN_BINDING_NOT_FOUND",
            "Plan execution binding does not exist", Kind.NOT_FOUND);
        List<BindingScope> rows = jdbcTemplate.query(
            """
            select id, tenant_id, plan_id, environment,
                   execution_target_key, version, dag_id,
                   deployment_status, desired_scope_checksum,
                   desired_deployment_checksum, deployed_checksum, activation_required, airflow_paused, dependency_bundle_checksum
              from modeling_plan_execution_binding
             where tenant_id = ? and id = ?
               and (?::uuid is null or plan_id = ?::uuid)
             for update
            """,
            (row, rowNumber) ->
                new BindingScope(
                    row.getObject("id", UUID.class),
                    row.getString("tenant_id"),
                    row.getObject("plan_id", UUID.class),
                    row.getString("environment"),
                    row.getString("execution_target_key"),
                    row.getInt("version"),
                    row.getString("dag_id"),
                    row.getString("deployment_status"),
                    row.getString("desired_scope_checksum"),
                    row.getString("desired_deployment_checksum"),
                    row.getString("deployed_checksum"),
                    row.getBoolean("activation_required"),
                    row.getObject("airflow_paused", Boolean.class),
                    row.getString("dependency_bundle_checksum")
                ),
            tenantId,
            bindingId,
            planId,
            planId
        );
        if (rows.isEmpty()) {
            throw failure(
                "MODEL_PLAN_BINDING_NOT_FOUND",
                "Plan execution binding does not exist",
                Kind.NOT_FOUND
            );
        }
        return rows.getFirst();
    }

    private boolean hasOverlappingOutput(BindingScope binding) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
            select exists(
                select 1 from modeling_plan_execution_binding_entry requested
                  join modeling_plan_execution_binding_entry other
                    on other.tenant_id=requested.tenant_id
                   and other.target_identifier=requested.target_identifier
                  join modeling_plan_execution_binding prior
                    on prior.id=other.binding_id and prior.tenant_id=other.tenant_id
                   and prior.environment=? and prior.execution_target_key=?
                  join modeling_pipeline_run claim
                    on claim.tenant_id=prior.tenant_id and claim.execution_binding_id=prior.id
                   and claim.run_purpose='OPERATIONAL_RUN' and claim.operational_active_claim_key is not null
                 where requested.tenant_id=? and requested.binding_id=?
            )
            """, Boolean.class, binding.environment(), binding.executionTargetKey(),
            binding.tenantId(), binding.id()));
    }

    private void requireCompleteOperationalScope(UUID groupId, int actualSize) {
        Integer expectedSize = jdbcTemplate.queryForObject("""
            select count(*) from modeling_pipeline_run pr
              join modeling_operational_run_dispatch d
                on d.id=pr.pipeline_run_group_id and d.tenant_id=pr.tenant_id
             where d.id=? and pr.run_purpose='OPERATIONAL_RUN'
            """, Integer.class, groupId);
        if (expectedSize == null || expectedSize != actualSize) {
            throw failure("MODEL_OPERATIONAL_RUN_SCOPE_INCOMPLETE",
                "Pinned operational run scope is incomplete", Kind.CONFLICT);
        }
    }

    private static String operationalDagId(UUID bindingId) {
        return "dts_plan_" + bindingId.toString().replace("-", "");
    }

    private List<ScopeEntry> loadEntries(BindingScope binding) {
        List<ScopeEntry> entries = jdbcTemplate.query(
            """
            select e.model_spec_id,e.model_revision,e.model_checksum,e.implementation_revision,
                   e.implementation_checksum,e.dbt_unique_id
              from modeling_execution_binding_entry_snapshot e
              join modeling_model_spec s on s.tenant_id=e.tenant_id and s.id=e.model_spec_id
               and s.plan_id=?
             where e.tenant_id=? and e.binding_id=?
             order by e.model_spec_id
            """,
            (row, rowNumber) ->
                new ScopeEntry(
                    row.getObject("model_spec_id", UUID.class),
                    row.getInt("model_revision"),
                    row.getString("model_checksum"),
                    row.getInt("implementation_revision"),
                    row.getString("implementation_checksum"),
                    row.getString("dbt_unique_id")
                ),
            binding.planId(),
            binding.tenantId(),
            binding.id()
        );
        Integer expectedCount = jdbcTemplate.queryForObject(
            "select count(*) from modeling_plan_execution_binding_entry where tenant_id=? and binding_id=?",
            Integer.class, binding.tenantId(), binding.id());
        if (expectedCount == null || expectedCount != entries.size()) {
            throw failure("MODEL_PLAN_BINDING_SCOPE_INVALID", "Deployed scope is incomplete", Kind.CONFLICT);
        }
        if (
            entries
                .stream()
                .anyMatch(entry ->
                    entry.modelSpecId() == null ||
                    entry.modelRevision() < 1 ||
                    entry.modelChecksum() == null ||
                    !entry.modelChecksum().matches("^[0-9a-f]{64}$") ||
                    entry.implementationRevision() < 1 ||
                    entry.implementationChecksum() == null ||
                    !entry
                        .implementationChecksum()
                        .matches("^[0-9a-f]{64}$") ||
                    entry.dbtUniqueId() == null ||
                    entry.dbtUniqueId().isBlank()
                )
        ) {
            throw failure(
                "MODEL_PLAN_BINDING_SCOPE_INVALID",
                "Published plan scope is incomplete",
                Kind.CONFLICT
            );
        }
        return List.copyOf(entries);
    }

    private Optional<OpenedRun> findOpened(
        String tenantId,
        UUID bindingId,
        String dagRunId
    ) {
        return jdbcTemplate
            .query(
                """
                select d.id, d.tenant_id, b.plan_id, d.binding_id,
                       d.binding_version, d.trigger_type,
                       d.airflow_dag_id, d.airflow_run_id,
                       d.scope_checksum, d.project_bundle_checksum,
                       d.status
                  from modeling_operational_run_dispatch d
                  join modeling_plan_execution_binding b
                    on b.id = d.binding_id
                   and b.tenant_id = d.tenant_id
                 where d.tenant_id = ? and d.binding_id = ?
                   and d.airflow_run_id = ?
                """,
                (row, rowNumber) ->
                    new OpenedRun(
                        row.getObject("id", UUID.class),
                        row.getString("tenant_id"),
                        row.getObject("plan_id", UUID.class),
                        row.getObject("binding_id", UUID.class),
                        row.getInt("binding_version"),
                        row.getString("trigger_type"),
                        row.getString("airflow_dag_id"),
                        row.getString("airflow_run_id"),
                        row.getString("scope_checksum"),
                        row.getString("project_bundle_checksum"),
                        row.getString("status"),
                        false
                    ),
                tenantId,
                bindingId,
                dagRunId
            )
            .stream()
            .findFirst();
    }

    private Optional<OpenedRun> findOpened(UUID groupId) {
        return jdbcTemplate
            .query(
                """
                select d.id, d.tenant_id, b.plan_id, d.binding_id,
                       d.binding_version, d.trigger_type,
                       d.airflow_dag_id, d.airflow_run_id,
                       d.scope_checksum, d.project_bundle_checksum,
                       d.status
                  from modeling_operational_run_dispatch d
                  join modeling_plan_execution_binding b
                    on b.id = d.binding_id
                   and b.tenant_id = d.tenant_id
                 where d.id = ?
                """,
                (row, rowNumber) ->
                    new OpenedRun(
                        row.getObject("id", UUID.class),
                        row.getString("tenant_id"),
                        row.getObject("plan_id", UUID.class),
                        row.getObject("binding_id", UUID.class),
                        row.getInt("binding_version"),
                        row.getString("trigger_type"),
                        row.getString("airflow_dag_id"),
                        row.getString("airflow_run_id"),
                        row.getString("scope_checksum"),
                        row.getString("project_bundle_checksum"),
                        row.getString("status"),
                        true
                    ),
                groupId
            )
            .stream()
            .findFirst();
    }

    private boolean hasActiveRun(String tenantId, UUID bindingId) {
        Boolean active = jdbcTemplate.queryForObject(
            """
            select exists (
                select 1
                  from modeling_pipeline_run
                 where tenant_id = ?
                   and execution_binding_id = ?
                   and run_purpose = 'OPERATIONAL_RUN'
                   and operational_active_claim_key is not null
            )
            """,
            Boolean.class,
            tenantId,
            bindingId
        );
        return Boolean.TRUE.equals(active);
    }

    private static String selector(String dbtUniqueId) {
        String value = required(dbtUniqueId, "dbtUniqueId");
        int index = value.lastIndexOf('.');
        return index < 0 ? value : value.substring(index + 1);
    }

    private static UUID stableUuid(String value) {
        return UUID.nameUUIDFromBytes(
            value.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static String digest(String value) {
        try {
            return HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(value.getBytes(StandardCharsets.UTF_8))
                );
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String required(String value, String name) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return text;
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static List<String> expectedColumns(String value) {
        if (value == null || value.isBlank()) return List.of();
        List<String> columns = List.of(value.split("\u001f", -1));
        if (
            columns.size() > 1000 ||
            columns.stream().anyMatch(String::isBlank) ||
            columns.stream().distinct().count() != columns.size()
        ) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_SCOPE_INVALID",
                "Pinned model field contract is invalid",
                Kind.CONFLICT
            );
        }
        return columns;
    }

    private static PlanExecutionException failure(
        String code,
        String message,
        Kind kind
    ) {
        return new PlanExecutionException(code, message, kind);
    }

    private record BindingScope(
        UUID id,
        String tenantId,
        UUID planId,
        String environment,
        String executionTargetKey,
        int version,
        String dagId,
        String deploymentStatus,
        String desiredScopeChecksum,
        String desiredDeploymentChecksum,
        String deployedChecksum,
        boolean activationRequired,
        Boolean airflowPaused,
        String dependencyBundleChecksum
    ) {}

    private record ScopeEntry(
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum,
        String dbtUniqueId
    ) {}

    private record ScopeArtifactRow(
        UUID groupId,
        String tenantId,
        UUID planId,
        UUID bindingId,
        int bindingVersion,
        String executionTargetKey,
        String targetName,
        String airflowDagId,
        String airflowRunId,
        String scopeChecksum,
        String deploymentChecksum,
        String projectBundleChecksum,
        UUID pipelineRunId,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum,
        String dbtSelector,
        String dbtUniqueId,
        String path,
        String contentChecksum,
        String content,
        String nodeKind,
        String materialization,
        Map<String, Object> executionSettings
    ) {}

    public record OpenedRun(
        UUID pipelineRunGroupId,
        String tenantId,
        UUID planId,
        UUID bindingId,
        int bindingVersion,
        String triggerType,
        String airflowDagId,
        String airflowRunId,
        String scopeChecksum,
        String projectBundleChecksum,
        String status,
        boolean replayed
    ) {
        OpenedRun asReplay() {
            return new OpenedRun(
                pipelineRunGroupId,
                tenantId,
                planId,
                bindingId,
                bindingVersion,
                triggerType,
                airflowDagId,
                airflowRunId,
                scopeChecksum,
                projectBundleChecksum,
                status,
                true
            );
        }
    }

    public record OperationalScope(
        UUID pipelineRunGroupId,
        String tenantId,
        UUID bindingId,
        int bindingVersion,
        String executionTargetKey,
        String targetName,
        String airflowDagId,
        String airflowRunId,
        String scopeChecksum,
        String deploymentChecksum,
        String projectBundleChecksum,
        List<CandidateArtifactEntry> entries
    ) {}

    public record RuntimeRecord(
        UUID groupId,
        String tenantId,
        UUID bindingId,
        int bindingVersion,
        String executionTargetKey,
        String targetName,
        String airflowDagId,
        String airflowRunId,
        String projectBundleChecksum,
        String runtimeTokenDigest,
        Instant runtimeTokenExpiresAt,
        UUID profileLeaseId,
        Instant runtimeConsumedAt,
        String environment,
        String selector,
        UUID pipelineRunId
    ) {}

    public record PreparedDispatch(
        UUID groupId,
        String projectBundleChecksum,
        String runtimeTokenDigest,
        Instant runtimeTokenExpiresAt,
        String status
    ) {}

    private record EvidenceHeader(
        UUID groupId,
        String tenantId,
        UUID bindingId,
        int bindingVersion,
        String executionTargetKey,
        String projectBundleChecksum,
        UUID profileLeaseId,
        String credentialVersionRef
    ) {}

    public record EvidenceEntry(
        UUID pipelineRunId,
        UUID modelSpecId,
        int modelRevision,
        String modelChecksum,
        int implementationRevision,
        String implementationChecksum,
        String implementationMode,
        String dbtUniqueId,
        String targetIdentifier,
        List<String> expectedColumns
    ) {}

    public record EvidenceScope(
        UUID pipelineRunGroupId,
        String tenantId,
        UUID bindingId,
        int bindingVersion,
        String executionTargetKey,
        String projectBundleChecksum,
        UUID profileLeaseId,
        String credentialVersionRef,
        List<EvidenceEntry> entries
    ) {}
}
