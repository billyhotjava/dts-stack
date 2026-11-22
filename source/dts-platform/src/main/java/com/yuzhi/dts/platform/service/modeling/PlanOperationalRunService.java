package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.OpenedRun;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.OperationalScope;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.PreparedDispatch;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedProjectException;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.ScopedCandidateProject;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Opens durable OPERATIONAL_RUN rows before crossing the Airflow boundary.
 *
 * <p>Manual runs are platform-first. Scheduled runs are Airflow-first and call the pairwise
 * internal endpoint to atomically open the same durable run before dbt starts.
 */
@Service
public class PlanOperationalRunService {

    @Autowired
    private ModelingExecutionAuthorization executionAuthorization;
    @Autowired
    private ModelRunPlanService runPlans;
    @Autowired
    private ModelRunPlanAdmission planAdmission;
    @Autowired
    private com.yuzhi.dts.platform.repository.modeling.ModelRunPlanRepository planDocuments;
    @Autowired
    private com.fasterxml.jackson.databind.ObjectMapper planJson;
    @Autowired(required = false)
    private com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository odsTemplates;
    private final PlanOperationalRunRepository runs;
    private final DbtScopedProjectService scopedProjects;
    private final ModelMaterializationSourceAvailabilityGuard sourceAvailability;
    private final ModelRuntimeSpecTokenCodec tokens;
    private final AirflowClient airflow;
    private final ModelMaterializationProperties properties;
    private final DbtConfigService dbtConfig;
    private final ModelSpecPlanWriteAccessPort planAccess;
    private final ReleaseDutyResolver duties;
    private final Clock clock;

    @Autowired
    public PlanOperationalRunService(
        PlanOperationalRunRepository runs,
        DbtScopedProjectService scopedProjects,
        ModelMaterializationSourceAvailabilityGuard sourceAvailability,
        ModelRuntimeSpecTokenCodec tokens,
        AirflowClient airflow,
        ModelMaterializationProperties properties,
        DbtConfigService dbtConfig,
        ModelSpecPlanWriteAccessPort planAccess,
        ReleaseDutyResolver duties
    ) {
        this(
            runs,
            scopedProjects,
            sourceAvailability,
            tokens,
            airflow,
            properties,
            dbtConfig,
            planAccess,
            duties,
            Clock.systemUTC()
        );
    }

    PlanOperationalRunService(
        PlanOperationalRunRepository runs,
        DbtScopedProjectService scopedProjects,
        ModelMaterializationSourceAvailabilityGuard sourceAvailability,
        ModelRuntimeSpecTokenCodec tokens,
        AirflowClient airflow,
        ModelMaterializationProperties properties,
        DbtConfigService dbtConfig,
        ModelSpecPlanWriteAccessPort planAccess,
        ReleaseDutyResolver duties,
        Clock clock
    ) {
        this.runs = Objects.requireNonNull(runs, "runs is required");
        this.sourceAvailability = Objects.requireNonNull(sourceAvailability, "sourceAvailability is required");
        this.scopedProjects = Objects.requireNonNull(
            scopedProjects,
            "scopedProjects is required"
        );
        this.tokens = Objects.requireNonNull(tokens, "tokens is required");
        this.airflow = Objects.requireNonNull(
            airflow,
            "airflow is required"
        );
        this.properties = Objects.requireNonNull(
            properties,
            "properties is required"
        );
        this.dbtConfig = Objects.requireNonNull(
            dbtConfig,
            "dbtConfig is required"
        );
        this.planAccess = Objects.requireNonNull(
            planAccess,
            "planAccess is required"
        );
        this.duties = Objects.requireNonNull(duties, "duties is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
    }

    public PlanOperationalRunRepository.Control cancel(String tenant,String actor,UUID plan,UUID binding,UUID group) {
        requireOperator(tenant,actor,plan);
        planAccess.requireBindingOperation(tenant,plan,binding,actor);
        if (planDocuments.findByGroup(group).isEmpty()) throw failure("MODEL_RUN_PLAN_REQUIRED", "该历史运行不支持受控停止", Kind.CONFLICT);
        return runs.requestCancel(tenant,plan,binding,group,clock.instant());
    }

    public PlanOperationalRunRepository.Control recover(String tenant,String actor,UUID plan,UUID binding,UUID group,UUID request) {
        requireOperator(tenant,actor,plan);
        planAccess.requireBindingOperation(tenant,plan,binding,actor);
        if (request==null) throw failure("MODEL_RUN_RECOVERY_REQUEST_REQUIRED","请提供本次恢复确认的请求标识",Kind.INVALID);
        if (planDocuments.findByGroup(group).isEmpty()) throw failure("MODEL_RUN_PLAN_REQUIRED","该历史运行不支持受控恢复",Kind.CONFLICT);
        return runs.requestRecovery(tenant,plan,binding,group,request,clock.instant());
    }

    public OperationalRunView openPlanned(String tenant,String actor,UUID planId,UUID bindingId,String key,
        UUID runPlanId,String checksum) {
        requireOperator(tenant,actor,planId);
        required(key,"Idempotency-Key");
        var plan=runPlans.get(tenant,actor,planId,runPlanId);
        if(!bindingId.equals(plan.bindingId()) || !Objects.equals(checksum,plan.checksum())) {
            throw new ModelSpecException("MODEL_RUN_PLAN_STALE","运行计划与所选任务不一致",ModelSpecException.Kind.CONFLICT);
        }
        if(plan.consumedRunGroupId()==null) plan=runPlans.requireCurrent(tenant,actor,planId,runPlanId,checksum);
        Target target=currentTarget();
        Instant now=clock.instant();
        OpenedRun opened=planAdmission.consume(tenant,plan,target.targetName(),now);
        if(opened.replayed() && Set.of("SUBMITTED","COMPLETED","FAILED","CANCELLED").contains(opened.status())) {
            return view(opened,opened.status());
        }
        try(var identity=executionAuthorization.operational(opened)) {
            Prepared prepared=prepare(opened,target,false,now);
            submitManual(opened,prepared,now);
            return view(opened,"SUBMITTED");
        } catch(com.yuzhi.dts.platform.security.modeling.ModelingIdentityException failure) {
            runs.markUnknown(opened.pipelineRunGroupId(),failure.code(),now);
            throw failure;
        }
    }

    public ScheduledOpenView openScheduled(
        UUID bindingId,
        String dagRunId,
        Instant logicalDate,
        String deploymentChecksum
    ) {
        if (bindingId == null || logicalDate == null) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_REQUEST_INVALID",
                "Scheduled run identity is required",
                Kind.INVALID
            );
        }
        String tenantId = runs.tenantForBinding(bindingId);
        Target target = currentTarget();
        Instant now = clock.instant();
        OpenedRun opened = runs.open(
            tenantId,
            null,
            bindingId,
            required(dagRunId, "dagRunId"),
            "CRON",
            logicalDate,
            target.targetName(),
            required(
                deploymentChecksum,
                "deploymentChecksum"
            ),
            now
        );
        if (
            opened.replayed() &&
            Set.of("COMPLETED", "FAILED").contains(opened.status())
        ) {
            throw failure(
                "MODEL_OPERATIONAL_CRON_RUN_TERMINAL",
                "Scheduled DagRun already reached a terminal platform state",
                Kind.CONFLICT
            );
        }
        try (var identity = executionAuthorization.system(opened)) {
            var planned=runPlans.createScheduled(opened);
            planAdmission.consumeScheduled(tenantId,planned,opened.pipelineRunGroupId(),clock.instant());
            Prepared prepared = prepare(opened, target, true, now);
            return new ScheduledOpenView(
                opened.pipelineRunGroupId(),
                opened.bindingId(),
                opened.bindingVersion(),
                "OPERATIONAL_RUN",
                "CRON",
                prepared.token(),
                prepared.projectBundleChecksum()
            );
        } catch (RuntimeException failed) {
            runs.finalizeFailed(
                opened.pipelineRunGroupId(),
                "MODEL_OPERATIONAL_CRON_PREPARE_FAILED",
                now
            );
            throw failed;
        }
    }

    @Scheduled(
        fixedDelayString = "${dts.modeling.plan-run-reconcile-delay-ms:5000}"
    )
    public int reconcilePendingManualRuns() {
        int recovered = 0;
        for (int index = 0; index < 20; index++) {
            Optional<OpenedRun> claimed = runs.claimRecoverableManual(
                clock.instant()
            );
            if (claimed.isEmpty()) break;
            reconcileManual(claimed.orElseThrow());
            recovered++;
        }
        return recovered;
    }

    private void reconcileManual(OpenedRun opened) {
        Instant now = clock.instant();
        try (var identity = executionAuthorization.operational(opened)) {
            if (!"PENDING".equals(opened.status())) {
                Optional<Map<String, Object>> actual =
                    airflow.getDagRun(
                        opened.airflowDagId(),
                        opened.airflowRunId()
                    );
                if (actual.isPresent()) {
                    String state = String.valueOf(
                        actual.orElseThrow().get("state")
                    )
                        .trim()
                        .toLowerCase();
                    if (
                        Set.of(
                            "failed",
                            "upstream_failed"
                        ).contains(state)
                    ) {
                        runs.markUnknown(opened.pipelineRunGroupId(), "DBT_MANAGED_STOP_UNCONFIRMED", now);
                        return;
                    }
                    if ("success".equals(state) && "SUBMITTED".equals(opened.status())) {
                        runs.markUnknown(opened.pipelineRunGroupId(), "DBT_MANAGED_STOP_UNCONFIRMED", now);
                        return;
                    }
                    runs.markSubmitted(
                        opened.pipelineRunGroupId(),
                        now
                    );
                    return;
                }
                if ("SUBMITTED".equals(opened.status())) {
                    runs.markUnknown(
                        opened.pipelineRunGroupId(),
                        "MODEL_OPERATIONAL_AIRFLOW_RUN_MISSING",
                        now
                    );
                    return;
                }
            }
            Target target = currentTarget();
            Prepared prepared = prepare(
                opened,
                target,
                false,
                now
            );
            submitManual(opened, prepared, now);
        } catch (RuntimeException unavailable) {
            if (unavailable instanceof com.yuzhi.dts.platform.security.modeling.ModelingIdentityException identity) {
                runs.markUnknown(opened.pipelineRunGroupId(), identity.code(), now);
                return;
            }
            if (unavailable instanceof PlanExecutionException execution) {
                if ("MODEL_OPERATIONAL_AIRFLOW_SUBMISSION_UNKNOWN".equals(execution.code())) return;
                if (Set.of("MODEL_OPERATIONAL_SOURCE_SNAPSHOT_MISSING", "MODEL_OPERATIONAL_SOURCE_SNAPSHOT_MISMATCH", "MODEL_DEPLOYMENT_BUNDLE_REQUIRED")
                    .contains(execution.code())) {
                    runs.finalizeFailed(opened.pipelineRunGroupId(), execution.code(), now);
                    return;
                }
                runs.markUnknown(opened.pipelineRunGroupId(), execution.code(), now);
                return;
            }
            if (unavailable instanceof ScopedProjectException scoped) {
                runs.markUnknown(opened.pipelineRunGroupId(), scoped.code(), now);
                return;
            }
            if (unavailable instanceof ModelReleaseCandidateException source) {
                runs.markUnknown(opened.pipelineRunGroupId(), source.code(), now);
                return;
            }
            runs.markUnknown(opened.pipelineRunGroupId(), "MODEL_OPERATIONAL_DISPATCH_RECOVERY_FAILED", now);
        }
    }

    private Prepared prepare(
        OpenedRun opened,
        Target target,
        boolean airflowAlreadyOpened,
        Instant now
    ) {
        OperationalScope scope = runs.loadScope(
            opened.pipelineRunGroupId()
        );
        if (
            scope.deploymentChecksum() == null ||
            !scope.deploymentChecksum().matches("^[0-9a-f]{64}$")
        ) {
            throw failure(
                "MODEL_PLAN_DAG_DEPLOYMENT_STALE",
                "Operational run is not pinned to an active plan deployment",
                Kind.CONFLICT
            );
        }
        if (
            !target
                .executionTargetKey()
                .equals(scope.executionTargetKey())
        ) {
            runs.markUnknown(
                opened.pipelineRunGroupId(),
                "MODEL_EXECUTION_TARGET_UNAVAILABLE",
                now
            );
            throw failure(
                "MODEL_EXECUTION_TARGET_UNAVAILABLE",
                "Plan execution target is not the current server target",
                Kind.CONFLICT
            );
        }
        var plan=planDocuments.findByGroup(opened.pipelineRunGroupId()).orElseThrow(() ->
            failure("MODEL_RUN_PLAN_REQUIRED", "运行必须绑定已确认的运行计划", Kind.CONFLICT));
        var inputSnapshot = sourceAvailability.pinnedOperationalInputs(opened.pipelineRunGroupId());
        var pinnedSources = inputSnapshot.sources();
        var baseEntries=ModelRunSchemaArtifacts.forDataRun(scope.entries(),
            plan.request().mode()!=ModelRunPlanContract.Mode.TRIAL);
        var odsBridgeSchemasByTable = resolveOdsBridgeSchemasByTable(opened.tenantId(), scope.entries(), plan.upstreams());
        var allowedPhysicalOdsTables = odsBridgeSchemasByTable.entrySet().stream()
            .map(entry -> entry.getValue() + "." + entry.getKey())
            .toList();
        ModelingSqlReadSetGuard.requireArtifacts(baseEntries, pinnedSources, allowedPhysicalOdsTables);
        Optional<PreparedDispatch> existing = runs.findPrepared(
            opened.pipelineRunGroupId()
        );
        if (existing.isPresent()) {
            PreparedDispatch prepared = existing.orElseThrow();
            ModelRuntimeSpecTokenCodec.IssuedToken restored =
                tokens.restore(
                    prepared.groupId(),
                    prepared.runtimeTokenExpiresAt()
                );
            if (
                !restored.digest().equals(
                    prepared.runtimeTokenDigest()
                )
            ) {
                throw failure(
                    "MODEL_RUNTIME_SPEC_TOKEN_INVALID",
                    "Operational runtime token is unavailable",
                    Kind.CONFLICT
                );
            }
            if (!restored.expiresAt().isAfter(now)) {
                ModelRuntimeSpecTokenCodec.IssuedToken refreshed =
                    tokens.issue(opened.pipelineRunGroupId(), now);
                if (
                    !runs.refreshRuntimeToken(
                        opened.pipelineRunGroupId(),
                        refreshed.digest(),
                        refreshed.expiresAt(),
                        now
                    )
                ) {
                    throw failure(
                        "MODEL_RUNTIME_SPEC_TOKEN_REFRESH_CONFLICT",
                        "Operational runtime token could not be refreshed",
                        Kind.CONFLICT
                    );
                }
                return new Prepared(
                    prepared.projectBundleChecksum(),
                    refreshed.token()
                );
            }
            return new Prepared(
                prepared.projectBundleChecksum(),
                restored.token()
            );
        }
        String dependencyBundleChecksum = runs.deploymentBundleChecksum(opened.pipelineRunGroupId());
        ScopedCandidateProject project =
            scopedProjects.prepareCandidate(ImportedDbtSourceDefinitions.attach(
                PinnedDbtSourceArtifacts.attach(OperationalModelDependencies.attach(baseEntries, inputSnapshot.dependencies()), pinnedSources),
                pinnedSources,
                scopedProjects.sourceDefinitions(dependencyBundleChecksum)
            ), ModelReleaseCandidateContract.CandidateOrigin.BATCH_WORKBENCH, dependencyBundleChecksum);
        {
            var aliases=runPlans.aliases(opened.tenantId(),opened.planId(),plan);
            var overlay=ModelRunPlanArtifacts.attach(scope.entries(),plan,aliases,odsBridgeSchemasByTable,planJson,opened.tenantId(),opened.pipelineRunGroupId());
            overlay=ImportedDbtSourceDefinitions.attach(PinnedDbtSourceArtifacts.attach(overlay,pinnedSources),pinnedSources,
                scopedProjects.sourceDefinitions(dependencyBundleChecksum));
            project=scopedProjects.preparePlannedRun(project,overlay);
        }
        ModelRuntimeSpecTokenCodec.IssuedToken issued =
            tokens.issue(opened.pipelineRunGroupId(), now);
        if (
            !runs.attachPreparedRuntime(
                opened.pipelineRunGroupId(),
                project.bundleChecksum(),
                issued.digest(),
                issued.expiresAt(),
                airflowAlreadyOpened,
                now
            )
        ) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_PREPARE_CONFLICT",
                "Operational runtime could not be prepared",
                Kind.CONFLICT
            );
        }
        return new Prepared(
            project.bundleChecksum(),
            issued.token()
        );
    }

    private void submitManual(
        OpenedRun opened,
        Prepared prepared,
        Instant now
    ) {
        Map<String, Object> conf = Map.of(
            "pipelineRunGroupId",
            opened.pipelineRunGroupId().toString(),
            "bindingId",
            opened.bindingId().toString(),
            "bindingVersion",
            opened.bindingVersion(),
            "runPurpose",
            "OPERATIONAL_RUN",
            "triggerType",
            "MANUAL",
            "runtimeSpecToken",
            prepared.token(),
            "bundleChecksum",
            prepared.projectBundleChecksum()
        );
        try {
            if (
                airflow
                    .getDagRun(
                        opened.airflowDagId(),
                        opened.airflowRunId()
                    )
                    .isEmpty()
            ) {
                Optional<Map<String, Object>> response =
                    airflow.triggerDag(
                        opened.airflowDagId(),
                        Map.of(
                            "dag_run_id",
                            opened.airflowRunId(),
                            "conf",
                            conf
                        )
                    );
                if (response.isEmpty()) {
                    throw new IllegalStateException(
                        "Airflow did not accept the DagRun"
                    );
                }
            }
            runs.markSubmitted(opened.pipelineRunGroupId(), now);
        } catch (RuntimeException unavailable) {
            try {
                if (
                    airflow
                        .getDagRun(
                            opened.airflowDagId(),
                            opened.airflowRunId()
                        )
                        .isPresent()
                ) {
                    runs.markSubmitted(
                        opened.pipelineRunGroupId(),
                        now
                    );
                    return;
                }
            } catch (RuntimeException ignored) {
                // Keep UNKNOWN; the deterministic DagRun id is reconciled later.
            }
            runs.markUnknown(
                opened.pipelineRunGroupId(),
                "MODEL_OPERATIONAL_AIRFLOW_SUBMISSION_UNKNOWN",
                now
            );
            throw failure(
                "MODEL_OPERATIONAL_AIRFLOW_SUBMISSION_UNKNOWN",
                "Airflow submission outcome is unknown",
                Kind.UNAVAILABLE
            );
        }
    }

    private Target currentTarget() {
        String executionTargetKey = required(
            properties.getExecutionTargetKey(),
            "execution target key"
        );
        DbtConfigService.DbtWorkspaceConfig config;
        try {
            config = dbtConfig.loadRuntimeConfig();
        } catch (RuntimeException unavailable) {
            throw failure(
                "MODEL_EXECUTION_TARGET_UNAVAILABLE",
                "Server execution target is unavailable",
                Kind.UNAVAILABLE
            );
        }
        if (config == null) {
            throw failure(
                "MODEL_EXECUTION_TARGET_UNAVAILABLE",
                "Server execution target is unavailable",
                Kind.UNAVAILABLE
            );
        }
        return new Target(
            executionTargetKey,
            required(config.targetName(), "targetName")
        );
    }

    private void requireOperator(
        String tenantId,
        String actorId,
        UUID planId
    ) {
        Set<DeliveryActorRole> current = duties.currentDuties();
        if (
            current == null ||
            !current.contains(DeliveryActorRole.RELEASE_OPERATOR) ||
            planId == null ||
            !planAccess.canMaintain(
                required(tenantId, "tenantId"),
                planId,
                required(actorId, "actorId")
            )
        ) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_FORBIDDEN",
                "Release operator duty and plan access are required",
                Kind.FORBIDDEN
            );
        }
    }

    private static OperationalRunView view(
        OpenedRun opened,
        String status
    ) {
        return new OperationalRunView(
            opened.pipelineRunGroupId(),
            opened.bindingId(),
            opened.bindingVersion(),
            opened.triggerType(),
            opened.airflowDagId(),
            opened.airflowRunId(),
            status,
            opened.replayed()
        );
    }

    private static String required(String value, String name) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty() || text.length() > 256) {
            throw failure(
                "MODEL_OPERATIONAL_RUN_REQUEST_INVALID",
                name + " is required",
                Kind.INVALID
            );
        }
        return text;
    }

    private static PlanExecutionException failure(
        String code,
        String message,
        Kind kind
    ) {
        return new PlanExecutionException(code, message, kind);
    }

    private Map<String, String> resolveOdsBridgeSchemasByTable(
        String tenant,
        java.util.List<DbtScopedProjectService.CandidateArtifactEntry> entries,
        java.util.List<ModelRunPlanContract.UpstreamInput> upstreams
    ) {
        if (odsTemplates == null || entries == null || entries.isEmpty()) {
            return Map.of();
        }
        java.util.Set<String> internalOrUpstream = new java.util.LinkedHashSet<>();
        if (upstreams != null) {
            for (var upstream : upstreams) {
                String uid = upstream.pin().dbtUniqueId();
                int dot = uid.lastIndexOf('.');
                if (dot >= 0 && dot + 1 < uid.length()) {
                    internalOrUpstream.add(uid.substring(dot + 1).toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        java.util.Set<String> rawRefs = new java.util.LinkedHashSet<>();
        for (var entry : entries) {
            for (var artifact : entry.artifacts()) {
                if (!artifact.path().startsWith("models/") || !artifact.path().endsWith(".sql")) continue;
                if (OdsPhysicalReferenceBridge.isBridgePath(artifact.path())) continue;
                String name = artifact.path().substring(artifact.path().lastIndexOf('/') + 1, artifact.path().length() - 4);
                internalOrUpstream.add(name.toLowerCase(java.util.Locale.ROOT));
                rawRefs.addAll(OdsPhysicalTablePrecheckService.extractRefNames(artifact.content()));
            }
        }
        rawRefs.removeAll(internalOrUpstream);
        if (rawRefs.isEmpty()) {
            return Map.of();
        }
        var found = odsTemplates.findByTableNames(tenant, rawRefs);
        if (found == null || found.isEmpty()) {
            return Map.of();
        }
        String runtimeSchema = null;
        try {
            var cfg = dbtConfig.loadRuntimeConfig();
            if (cfg != null && cfg.schema() != null && !cfg.schema().isBlank()) {
                runtimeSchema = cfg.schema().trim().toLowerCase(java.util.Locale.ROOT);
            }
        } catch (RuntimeException ignored) {}
        java.util.LinkedHashMap<String, String> bridges = new java.util.LinkedHashMap<>();
        for (var template : found) {
            if (template == null || template.tableName() == null || template.tableName().isBlank()) continue;
            String schema = runtimeSchema != null
                ? runtimeSchema
                : (template.schemaName() != null && !template.schemaName().isBlank()
                    ? template.schemaName().trim().toLowerCase(java.util.Locale.ROOT)
                    : "public");
            bridges.put(template.tableName().trim().toLowerCase(java.util.Locale.ROOT), schema);
        }
        return Map.copyOf(bridges);
    }

    private record Target(String executionTargetKey, String targetName) {}

    private record Prepared(
        String projectBundleChecksum,
        String token
    ) {}

    public record OperationalRunView(
        UUID pipelineRunGroupId,
        UUID bindingId,
        int bindingVersion,
        String triggerType,
        String airflowDagId,
        String airflowRunId,
        String status,
        boolean replayed
    ) {}

    public record ScheduledOpenView(
        UUID pipelineRunGroupId,
        UUID bindingId,
        int bindingVersion,
        String runPurpose,
        String triggerType,
        String runtimeSpecToken,
        String bundleChecksum
    ) {}
}
