package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.platform.repository.modeling.ModelPipelineRunRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelPipelineRunRepository.ApprovedLoad;
import com.yuzhi.dts.platform.repository.modeling.ModelPipelineRunRepository.Run;
import com.yuzhi.dts.platform.repository.modeling.ModelPipelineRunRepository.StageProgress;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityException;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.service.development.ScriptStudioService;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.modeling.ModelPipelineDataStageExecutor.UpstreamDataset;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.OrchestrationPlan;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.OrchestrationStage;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.StageKind;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.TargetSqlArtifact;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipelineOrchestrationService.BulkLoadStagePlan;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipelineOrchestrationService.ExecutionResult;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipelineOrchestrationService.ScriptStageExecution;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipelineOrchestrationService.StageExecutionResult;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipelineOrchestrationService.TargetWrite;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ModelPipelineRunService {
    private static final Logger LOG = LoggerFactory.getLogger(ModelPipelineRunService.class);
    private static final Duration MAX_RUN_TIME = Duration.ofHours(24);
    private static final Duration CHECK_DELAY = Duration.ofSeconds(3);
    private static final int MAX_DATABASE_REPLAYS = 3;
    private static final Set<String> TERMINAL = Set.of("SUCCESS", "PREVIEWED", "FAILED", "SKIPPED");
    private static final Set<String> FAILED_EXECUTION = Set.of("FAILED", "CANCELLED", "CANCELED", "SKIPPED");
    private static final String[] BULK_LOAD_TRIGGER_AUTHORITIES = Stream.of(
        AuthoritiesConstants.INFRA_MAINTAINERS,
        AuthoritiesConstants.MODEL_AUTHORS,
        AuthoritiesConstants.MODEL_MAINTAINERS,
        AuthoritiesConstants.MODEL_RELEASE_OPERATORS,
        AuthoritiesConstants.MODEL_RELEASE_DUTIES
    ).flatMap(Arrays::stream).collect(Collectors.toCollection(LinkedHashSet::new)).toArray(String[]::new);

    private final ModelPipelineRunRepository runs;
    private final ModelSpecApplicationService models;
    private final ModelSpecAccessService modelAccess;
    private final ModelingIdentityService identities;
    private final CurrentUserDeptResolver departments;
    private final ClassificationUtils classifications;
    private final ModelPipelineDataStageExecutor data;
    private final ModelTransformPipelineOrchestrationService orchestrator;
    private final ScriptStudioService scripts;
    private final IngestionServiceClient ingestion;
    private final IngestionAccessDecisionService ingestionAccess;
    private final TransactionTemplate transaction;

    public ModelPipelineRunService(
        ModelPipelineRunRepository runs, ModelSpecApplicationService models, ModelSpecAccessService modelAccess,
        ModelingIdentityService identities, CurrentUserDeptResolver departments, ClassificationUtils classifications,
        ModelPipelineDataStageExecutor data,
        ModelTransformPipelineOrchestrationService orchestrator, ScriptStudioService scripts, IngestionServiceClient ingestion,
        IngestionAccessDecisionService ingestionAccess, PlatformTransactionManager transactions
    ) {
        this.runs = runs;
        this.models = models;
        this.modelAccess = modelAccess;
        this.identities = identities;
        this.departments = departments;
        this.classifications = classifications;
        this.data = data;
        this.orchestrator = orchestrator;
        this.scripts = scripts;
        this.ingestion = ingestion;
        this.ingestionAccess = ingestionAccess;
        this.transaction = new TransactionTemplate(transactions);
    }

    public ExecutionResult submit(
        String tenant, UUID modelId, int modelRevision, String modelChecksum, String actor, String requestedDept,
        OrchestrationPlan plan, Integer maxPreviewRows
    ) {
        modelAccess.requireOperation(tenant, List.of(modelId), actor);
        var current = models.get(tenant, modelId);
        if (current.revision() != modelRevision || !Objects.equals(current.checksum(), modelChecksum)) {
            throw new ModelSpecException("MODEL_SPEC_REVISION_CONFLICT", "模型设计版本已变化，请重新核对", ModelSpecException.Kind.CONFLICT);
        }
        String department = departments.resolveEffectiveActiveDept(requestedDept);
        // Forwarded ingestion identity uses the current user's authoritative department in background jobs.
        if (plan.stages().stream().anyMatch(stage -> stage.stageKind() == StageKind.BULK_LOAD_REF)
            && !Objects.equals(department, departments.resolveEffectiveActiveDept(null))) {
            throw new ModelSpecException("BULK_LOAD_DEPARTMENT_MISMATCH", "包含批量加载的编排须在账号所属部门提交", ModelSpecException.Kind.FORBIDDEN);
        }
        Instant now = Instant.now();
        var target = plan.targetArtifacts().isEmpty() ? null : data.pinTarget();
        Run run = new Run(UUID.randomUUID(), tenant, modelId, modelRevision, modelChecksum, actor, department,
            ModelTransformPipelineOrchestrationService.resolveMaxPreviewRows(maxPreviewRows), target, plan,
            Map.of(), "PENDING", null, 0, 0, now.plus(MAX_RUN_TIME));
        runs.insert(run, now);
        return view(run);
    }

    public Run find(String tenant, UUID modelId, String actor, UUID id) {
        return runs.find(tenant, modelId, actor, id).orElseThrow(() ->
            new ModelSpecException("MODEL_PIPELINE_RUN_NOT_FOUND", "编排运行不存在或不可见", ModelSpecException.Kind.NOT_FOUND));
    }

    public ExecutionResult view(Run run) {
        List<StageExecutionResult> stages = run.plan().stages().stream().map(stage -> {
            StageProgress progress = run.stages().get(stage.stageId());
            if (progress != null && (TERMINAL.contains(progress.result().status()) || !"FAILED".equals(run.status()))) {
                return progress.result();
            }
            return "FAILED".equals(run.status())
                ? failure(stage, "SKIPPED", "编排已结束，本阶段未完成", run.failureCode())
                : result(stage, "PENDING", "等待上游或执行器", null, null, null, null, List.of());
        }).toList();
        return new ExecutionResult(run.plan().schemaVersion(), false, run.status(), run.plan(), stages, run.id(), run.failureCode());
    }

    @Scheduled(fixedDelayString = "${dts.modeling.pipeline-resume-delay-ms:3000}")
    public void resumeDueRuns() {
        for (UUID id : runs.selectDue(Instant.now(), 8)) {
            AtomicReference<Run> claimed = new AtomicReference<>();
            try {
                transaction.executeWithoutResult(ignored -> runs.lockDue(id, Instant.now()).ifPresent(run -> {
                    claimed.set(run);
                    advance(run);
                }));
            } catch (ModelingIdentityException ex) {
                if (claimed.get() != null) {
                    Run run = claimed.get();
                    boolean temporary = ex.status() == 503;
                    runs.checkpoint(run, run.stages(), temporary ? "WAITING" : "FAILED", temporary ? null : ex.code(), Instant.now().plus(CHECK_DELAY));
                }
            } catch (ModelSpecException ex) {
                if (claimed.get() != null) end(claimed.get(), ex.code());
            } catch (RuntimeException ex) {
                LOG.error("event=model_pipeline_step_failed runId={} errorType={}", id, ex.getClass().getSimpleName());
                if (claimed.get() != null) {
                    Run run = claimed.get();
                    // External writes reuse their original receipt key. Script submissions share the checkpoint transaction.
                    if (run.failureAttempts() < MAX_DATABASE_REPLAYS && retryableDatabaseFailure(ex)) {
                        runs.defer(run, Instant.now().plus(CHECK_DELAY));
                    } else {
                        end(run, "MODEL_PIPELINE_EXECUTION_UNCONFIRMED");
                    }
                }
            }
        }
    }

    private static boolean retryableDatabaseFailure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && (state.startsWith("08") || "40001".equals(state) || "40P01".equals(state))) {
                    return true;
                }
            }
        }
        return false;
    }

    private void end(Run run, String failureCode) {
        runs.checkpoint(run, run.stages(), "FAILED", failureCode, Instant.now());
    }

    private void advance(Run run) {
        if (!Instant.now().isBefore(run.deadline())) {
            end(run, "MODEL_PIPELINE_TIMED_OUT");
            return;
        }
        identities.asCurrentUser(run.actor(), () -> {
            modelAccess.requireOperation(run.tenant(), List.of(run.modelId()), run.actor());
            var model = models.get(run.tenant(), run.modelId());
            if (model.revision() != run.modelRevision() || !Objects.equals(model.checksum(), run.modelChecksum())) {
                end(run, "MODEL_SPEC_REVISION_CONFLICT");
            } else if (!Objects.equals(departments.resolveEffectiveActiveDept(run.department()), run.department())) {
                end(run, "MODEL_PIPELINE_DEPARTMENT_CHANGED");
            } else {
                advanceStages(run);
            }
            return null;
        });
    }

    private void advanceStages(Run run) {
        Map<String, StageProgress> stages = new LinkedHashMap<>(run.stages());
        List<OrchestrationStage> ordered = run.plan().stages();
        Set<String> targetIds = run.plan().targetArtifacts().stream().map(TargetSqlArtifact::targetNodeId).collect(Collectors.toSet());

        for (OrchestrationStage stage : ordered) {
            if (!terminal(stages.get(stage.stageId())) && stage.upstreamStageIds().stream().anyMatch(id -> failed(stages.get(id)))) {
                stages.put(stage.stageId(), progress(failure(stage, "SKIPPED", "上游阶段未成功，本阶段未执行", "UPSTREAM_STAGE_FAILED")));
            }
        }

        List<OrchestrationStage> targets = ordered.stream().filter(stage -> targetIds.contains(stage.stageId())).toList();
        if (!targets.isEmpty() && targets.stream().noneMatch(stage -> terminal(stages.get(stage.stageId())))
            && targets.stream().allMatch(stage -> ready(stage, stages))) {
            writeTargets(run, stages, targets);
        } else {
            OrchestrationStage next = ordered.stream().filter(stage -> !targetIds.contains(stage.stageId()))
                .filter(stage -> ready(stage, stages) && !terminal(stages.get(stage.stageId())))
                .min(Comparator.comparing(stage -> stages.containsKey(stage.stageId()) ? stages.get(stage.stageId()).checkedAt() : Instant.MIN))
                .orElse(null);
            if (next != null) {
                stages.put(next.stageId(), executeStage(run, next, stages).checkedNow());
            } else if (targets.stream().anyMatch(stage -> failed(stages.get(stage.stageId())))) {
                for (OrchestrationStage target : targets) {
                    if (!terminal(stages.get(target.stageId()))) {
                        stages.put(target.stageId(), progress(failure(target, "SKIPPED", "目标组有阶段失败，未写入目标",
                            "TARGET_GROUP_DEPENDENCY_FAILED")));
                    }
                }
            } else if (ordered.stream().anyMatch(stage -> !terminal(stages.get(stage.stageId())))) {
                runs.checkpoint(run, stages, "FAILED", "MODEL_PIPELINE_DEPENDENCY_UNAVAILABLE", Instant.now());
                return;
            }
        }

        boolean completed = ordered.stream().allMatch(stage -> terminal(stages.get(stage.stageId())));
        boolean failed = completed && stages.values().stream().anyMatch(ModelPipelineRunService::failed);
        String status = completed ? (failed ? "FAILED" : "SUCCESS") : "WAITING";
        runs.checkpoint(run, stages, status, failed ? "MODEL_PIPELINE_STAGE_FAILED" : null, Instant.now().plus(CHECK_DELAY));
    }

    private void writeTargets(Run run, Map<String, StageProgress> stages, List<OrchestrationStage> targets) {
        if (targets.stream().anyMatch(target -> !hasDataInputs(target, stages, true))) {
            for (OrchestrationStage target : targets) {
                stages.put(target.stageId(), progress(failure(target, "FAILED", "上游未提供可读取的已提交数据批次，目标组未写入",
                    "MODEL_PIPELINE_UPSTREAM_OUTPUT_UNAVAILABLE")));
            }
            return;
        }
        try {
            Map<String, UpstreamDataset> upstream = new LinkedHashMap<>();
            for (OrchestrationStage target : targets) {
                upstream.putAll(dataInputs(target, stages));
            }
            var writes = data.materialize(run.id(), "all-targets", run.tenant(), run.modelId(), run.targetBinding(),
                run.plan().targetArtifacts(), upstream, run.department());
            for (OrchestrationStage target : targets) {
                var write = writes.stream().filter(item -> item.stageId().equals(target.stageId())).findFirst().orElseThrow();
                var completed = result(target, "SUCCESS", "数据已写入目标表", null, null, null, null,
                    List.of(new TargetWrite(write.datasetId(), write.rowsWritten())));
                stages.put(target.stageId(), new StageProgress(completed, new UpstreamDataset(write.datasetId(), null), null));
            }
        } catch (IllegalArgumentException | ResponseStatusException ex) {
            for (OrchestrationStage target : targets) {
                stages.put(target.stageId(), progress(failure(target, "FAILED", "目标组未能写入，请核对数据来源、目标和写入授权",
                    "MODEL_PIPELINE_TARGET_WRITE_REJECTED")));
            }
        }
    }

    private StageProgress executeStage(Run run, OrchestrationStage stage, Map<String, StageProgress> stages) {
        StageProgress previous = stages.get(stage.stageId());
        try {
            return switch (stage.stageKind()) {
                case SQL_MODEL -> {
                    if (!hasDataInputs(stage, stages, false)) {
                        yield progress(failure(stage, "FAILED", "上游未提供可读取的已提交数据批次", "MODEL_PIPELINE_UPSTREAM_OUTPUT_UNAVAILABLE"));
                    }
                    int rows = data.preview(run.tenant(), run.modelId(), stage, dataInputs(stage, stages),
                        run.department(), run.previewLimit()).rows().size();
                    yield progress(result(stage, "PREVIEWED", "受控查询预览完成", null, rows, null, null, List.of()));
                }
                case SCRIPT_REF -> executeScript(run, stage, previous);
                case BULK_LOAD_REF -> executeBulk(run, stage, previous);
            };
        } catch (IllegalArgumentException | ResponseStatusException ex) {
            return progress(failure(stage, "FAILED", "阶段未能执行，请核对来源、版本与权限", "MODEL_PIPELINE_STAGE_REJECTED"));
        }
    }

    private StageProgress executeScript(Run run, OrchestrationStage stage, StageProgress previous) {
        if (previous == null) {
            var started = orchestrator.executeScriptStage(stage, false, run.department(),
                () -> SecurityUtils.getCurrentUserLogin().orElseThrow());
            if ("DISPATCHED".equals(started.status())) {
                return progress(result(stage, "WAITING", "脚本已提交，等待其运行结束", null, null,
                    started.scriptExecution(), null, List.of()));
            }
            return "FAILED".equals(started.status())
                ? progress(result(stage, "FAILED", "脚本无法提交，请核对脚本版本、权限和执行器", "SCRIPT_SUBMISSION_FAILED",
                    null, started.scriptExecution(), null, List.of()))
                : progress(started);
        }
        var ref = previous.result().scriptExecution();
        var status = scripts.getRun(ref.runId(), run.department());
        String childStatus = normalize(status.status());
        var receipt = new ScriptStageExecution(ref.scriptId(), ref.versionNo(), ref.scriptType(), ref.timeoutSeconds(),
            ref.runId(), ref.executionId(), childStatus, status.isolationMode(), status.exitCode());
        String resultStatus = "SUCCESS".equals(childStatus) ? "SUCCESS" : FAILED_EXECUTION.contains(childStatus) ? "FAILED" : "WAITING";
        return progress(result(stage, resultStatus, "脚本运行状态已更新", "FAILED".equals(resultStatus) ? "SCRIPT_EXECUTION_FAILED" : null,
            null, receipt, null, List.of()));
    }

    private StageProgress executeBulk(Run run, OrchestrationStage stage, StageProgress previous) {
        if (!SecurityUtils.hasCurrentUserAnyOfAuthorities(BULK_LOAD_TRIGGER_AUTHORITIES)) {
            return progress(failure(stage, "FAILED", "当前用户无权运行批量加载任务", "BULK_LOAD_ACCESS_DENIED"));
        }
        var ref = stage.bulkLoadRef();
        long taskId = Long.parseLong(ref.ingestionTaskId());
        if (previous == null || previous.approvedLoad() == null) {
            ApiResponse<Map<String, Object>> active = ingestion.getActiveBulkLoadTask(taskId);
            if (transientFailure(active)) return progress(result(stage, "WAITING", "等待接入任务配置", null, null, null, null, List.of()));
            return prepareBulk(stage, active);
        }
        ApprovedLoad approved = previous.approvedLoad();
        var current = ingestion.getBulkLoadTaskRevision(taskId, approved.revisionId());
        if (transientFailure(current)) return previous;
        if (!successful(current) || current.getData() == null || !approved.checksum().equals(current.getData().get("effectiveConfigChecksum"))
            || !Long.toString(approved.revisionId()).equals(String.valueOf(current.getData().get("revisionId")))) {
            return progress(failure(stage, "FAILED", "无法核对已批准的接入任务版本", "BULK_LOAD_REVISION_UNAVAILABLE"));
        }
        requireBulkAccess(current.getData());
        BulkLoadStagePlan receipt = previous.result().bulkLoadPlan();
        if (receipt == null || receipt.runId() == null) {
            Map<String, String> request = Map.of("expectedRevisionId", Long.toString(approved.revisionId()),
                "expectedChecksum", approved.checksum(), "targetSchema", ref.targetSchema(), "targetTable", ref.targetTable(), "loadMode", ref.loadMode());
            var response = ingestion.executeCheckedBulkLoad(taskId, request, run.id() + ":" + stage.stageId());
            if (transientFailure(response)) return previous;
            if (!successful(response) || response.getData() == null || !(response.getData().get("id") instanceof Number id)) {
                return progress(failure(stage, "FAILED", "接入任务没有接受批量加载请求", "BULK_LOAD_SUBMISSION_REJECTED"));
            }
            return bulkProgress(stage, approved, id.longValue(), normalize(response.getData().get("status")), "WAITING", null, null);
        }
        var response = ingestion.getExecution(taskId, receipt.runId());
        if (transientFailure(response)) return previous;
        Map<String, Object> execution = response.getData();
        if (!successful(response) || execution == null || !approved.checksum().equals(execution.get("effectiveConfigChecksum"))
            || !Long.toString(approved.revisionId()).equals(String.valueOf(execution.get("taskRevisionId")))) {
            return progress(failure(stage, "FAILED", "采集执行记录与已核对的任务版本不一致", "BULK_LOAD_RECEIPT_MISMATCH"));
        }
        String status = normalize(execution.get("status"));
        if (FAILED_EXECUTION.contains(status)) {
            return bulkProgress(stage, approved, receipt.runId(), status, "FAILED", null, "BULK_LOAD_EXECUTION_FAILED");
        }
        if (!"SUCCESS".equals(status)) {
            return bulkProgress(stage, approved, receipt.runId(), status, "WAITING", null, null);
        }
        UpstreamDataset output = data.resolveCommittedIngestionOutput(taskId, receipt.runId(), approved.revisionId(), execution,
            ref.targetSchema(), ref.targetTable()).orElse(null);
        return bulkProgress(stage, approved, receipt.runId(), status, "SUCCESS", output, null);
    }

    private StageProgress prepareBulk(OrchestrationStage stage, ApiResponse<Map<String, Object>> active) {
        if (!successful(active) || active.getData() == null || !(active.getData().get("effectiveConfigChecksum") instanceof String checksum)
            || checksum.isBlank()) {
            return progress(failure(stage, "FAILED", "接入任务必须具有已生效的准入版本", "BULK_LOAD_REVISION_MISSING"));
        }
        requireBulkAccess(active.getData());
        var approved = new ApprovedLoad(Long.parseLong(String.valueOf(active.getData().get("revisionId"))), checksum);
        return bulkProgress(stage, approved, null, "PENDING", "WAITING", null, null);
    }

    private void requireBulkAccess(Map<String, Object> task) {
        ingestionAccess.requireTaskPayloadAccess(ingestionAccess.canonicalizeTaskPayloadIdentifiers(task), true);
        var seal = task.get("classificationSeal");
        DataSecurityLevel required = seal instanceof Map<?, ?> rights ? DataSecurityLevel.parse(rights.get("effectiveLevel")) : null;
        DataSecurityLevel clearance = classifications.getCurrentUserExplicitMaxLevel().map(DataSecurityLevel::parse).orElse(null);
        if (required == null || clearance == null || required.number() > clearance.number()) {
            throw new IllegalArgumentException("无法核对用户对指定接入修订的密级访问权限");
        }
    }

    private static StageProgress bulkProgress(OrchestrationStage stage, ApprovedLoad approved, Long id, String childStatus,
                                              String status, UpstreamDataset output, String error) {
        var ref = stage.bulkLoadRef();
        var plan = new BulkLoadStagePlan(ref.ingestionTaskId(), ref.targetSchema(), ref.targetTable(), ref.loadMode(),
            ref.targetSchema() + "." + ref.targetTable(), id != null, id, childStatus);
        return new StageProgress(result(stage, status, "批量加载阶段状态已更新", error, null, null, plan, List.of()), output, approved);
    }

    private static boolean ready(OrchestrationStage stage, Map<String, StageProgress> states) {
        return stage.upstreamStageIds().stream().allMatch(id -> terminal(states.get(id)) && !failed(states.get(id)));
    }

    private static boolean hasDataInputs(OrchestrationStage stage, Map<String, StageProgress> states, boolean targetStage) {
        if (targetStage && (stage.sql() == null || stage.sql().isBlank())) {
            return false;
        }
        return stage.upstreamStageIds().stream()
            .filter(id -> referencesStageInput(stage.sql(), id))
            .allMatch(id -> {
                StageProgress upstream = states.get(id);
                return upstream != null && upstream.output() != null;
            });
    }

    private static boolean referencesStageInput(String sql, String stageId) {
        if (sql == null || sql.isBlank() || stageId == null || stageId.isBlank()) {
            return false;
        }
        String token = "dts_stage_" + stageId;
        Pattern pattern = Pattern.compile("(?i)(?:\"" + Pattern.quote(token) + "\"|\\b" + Pattern.quote(token) + "\\b)");
        return pattern.matcher(sql).find();
    }

    private static Map<String, UpstreamDataset> dataInputs(OrchestrationStage stage, Map<String, StageProgress> states) {
        Map<String, UpstreamDataset> result = new LinkedHashMap<>();
        for (String id : stage.upstreamStageIds()) {
            StageProgress upstream = states.get(id);
            if (upstream != null && upstream.output() != null) {
                result.put(id, upstream.output());
            }
        }
        return result;
    }

    private static boolean terminal(StageProgress progress) {
        return progress != null && TERMINAL.contains(progress.result().status());
    }

    private static boolean failed(StageProgress progress) {
        return progress != null && FAILED_EXECUTION.contains(progress.result().status());
    }

    private static boolean successful(ApiResponse<?> response) {
        return response.getStatus() >= 200 && response.getStatus() < 300;
    }

    private static boolean transientFailure(ApiResponse<?> response) {
        return response.getStatus() == 429 || response.getStatus() >= 500;
    }

    private static String normalize(Object status) {
        return status == null ? "PENDING" : String.valueOf(status).strip().toUpperCase(Locale.ROOT);
    }

    private static StageProgress progress(StageExecutionResult result) {
        return new StageProgress(result, null, null);
    }

    private static StageExecutionResult failure(OrchestrationStage stage, String status, String summary, String code) {
        return result(stage, status, summary, code, null, null, null, List.of());
    }

    private static StageExecutionResult result(OrchestrationStage stage, String status, String summary, String error, Integer rows,
                                                ScriptStageExecution script, BulkLoadStagePlan bulk, List<TargetWrite> writes) {
        return new StageExecutionResult(stage.stageId(), stage.stageKind(), stage.upstreamStageIds(), status, summary, stage.sql(),
            stage.outputFields(), stage.branchKey(), rows, List.of(), script, bulk, error, writes);
    }
}
