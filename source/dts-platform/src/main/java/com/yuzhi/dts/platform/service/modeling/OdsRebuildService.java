package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.OdsPreparationRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsRebuildRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsRebuildRepository.Job;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.service.audit.AuditService;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * One explicit command per durable phase; no remote wait is held inside a warehouse transaction.
 */
@Service
public class OdsRebuildService {
    @org.springframework.beans.factory.annotation.Value("${dts.modeling.ods-rebuild.enabled:false}")
    private boolean enabled;
    private final OdsPreparationService preparation;
    private final OdsPreparationRepository registry;
    private final OdsRebuildRepository jobs;
    private final OdsRebuildNativeExecutor nativeOps;
    private final OdsIngestionQuiescenceClient writers;
    private final ObjectMapper json;
    private final AuditService audit;

    public OdsRebuildService(
            OdsPreparationService preparation,
            OdsPreparationRepository registry,
            OdsRebuildRepository jobs,
            OdsRebuildNativeExecutor nativeOps,
            OdsIngestionQuiescenceClient writers,
            ObjectMapper json,
            AuditService audit) {
        this.preparation = preparation;
        this.registry = registry;
        this.jobs = jobs;
        this.nativeOps = nativeOps;
        this.writers = writers;
        this.json = json;
        this.audit = audit;
    }

    public record Preview(
            OdsPreparationService.Preparation target,
            long rows,
            String checksum,
            int affectedModels,
            OdsIngestionQuiescenceClient.Proof writers,
            List<String> blockers,
            List<String> notes) {}

    public record Start(
            UUID operationId,
            String fingerprint,
            String definitionChecksum,
            String snapshotChecksum,
            long snapshotRows,
            String confirmedTarget,
            boolean snapshotRecoveryAcknowledged) {}

    public record Command(
            String confirmedTarget,
            String fingerprint,
            String snapshotChecksum,
            boolean businessRangeConfirmed) {}

    public record View(
            UUID id,
            UUID modelSpecId,
            String state,
            String phase,
            String targetRelation,
            String fingerprint,
            String backupTable,
            long rows,
            String checksum,
            int affectedModels,
            String errorCode,
            Instant leaseUntil,
            Instant createdAt,
            List<String> notes) {}

    public Preview preview(String tenant, UUID model) {
        var p = authorized(tenant, model);
        List<String> blockers = new ArrayList<>();
        if(!enabled)blockers.add("ODS_REBUILD_DISABLED");
        OdsRebuildNativeExecutor.Plan snapshot = null;
        if (jobs.active(tenant, model)) blockers.add("ODS_REBUILD_ACTIVE");
        if (!p.managed() || p.objectId() == null)
            blockers.add("ODS_REBUILD_MANAGED_EXISTING_TABLE_REQUIRED");
        if (blockers.isEmpty()) {
            try {
                snapshot = nativeOps.inspect(p);
                if (snapshot.snapshot().rows() == 0 && !"READY_EMPTY".equals(p.dataState()))
                    blockers.add("ODS_EMPTY_DATA_EVIDENCE_REQUIRED");
            } catch (RuntimeException failure) {
                blockers.add(code(failure));
            }
        }
        var proof = writers.check(model);
        if (!proof.quiescent()) blockers.addAll(proof.blockers());
        int affected = jobs.impact(tenant, model).size();
        return new Preview(
                p,
                snapshot == null ? 0 : snapshot.snapshot().rows(),
                snapshot == null ? null : snapshot.snapshot().checksum(),
                affected,
                proof,
                List.copyOf(blockers),
                notes());
    }

    public List<View> list(String tenant, UUID model) {
        authorized(tenant, model);
        return jobs.list(tenant, model).stream().map(this::view).toList();
    }

    public View start(String tenant, UUID model, Start command) {
        var p = authorized(tenant, model);
        if(!enabled)throw problem("ODS_REBUILD_DISABLED");
        if (command == null || command.operationId() == null)
            throw problem("ODS_REBUILD_CONFIRMATION_REQUIRED");
        var previous =
                jobs.list(tenant, model).stream()
                        .filter(j -> j.operation().equals(command.operationId()))
                        .findFirst();
        if (previous.isPresent()) return view(previous.orElseThrow());
        if (!p.managed()
                || p.objectId() == null
                || !command.snapshotRecoveryAcknowledged()
                || !Objects.equals(command.confirmedTarget(), p.targetRelation())
                || !Objects.equals(command.fingerprint(), p.fingerprint())
                || !Objects.equals(command.definitionChecksum(), p.definitionChecksum()))
            throw problem("ODS_REBUILD_CONFIRMATION_STALE");
        requireWriters(model);
        var plan = nativeOps.inspect(p);
        if (plan.snapshot().rows() == 0 && !"READY_EMPTY".equals(p.dataState()))
            throw problem("ODS_EMPTY_DATA_EVIDENCE_REQUIRED");
        if (!Objects.equals(command.snapshotChecksum(), plan.snapshot().checksum())
                || command.snapshotRows() != plan.snapshot().rows())
            throw problem("ODS_REBUILD_SNAPSHOT_STALE");
        var target =
                registry.targets(
                                p.dataSourceId(),
                                p.databaseName(),
                                p.schemaName(),
                                List.of(p.tableName()))
                        .getFirst();
        var job =
                jobs.create(
                        tenant,
                        UUID.randomUUID(),
                        model,
                        target.id(),
                        command.operationId(),
                        ModelingIdentity.current().id(),
                        encode(plan),
                        jobs.impact(tenant, model),
                        p.executionTargetKey());
        record(job, "PLANNED");
        return view(job);
    }

    public View act(String tenant, UUID model, UUID id, String action, Command command) {
        var current = authorized(tenant, model);
        Job job = jobs.get(tenant, id);
        if (!model.equals(job.modelId())) throw problem("ODS_REBUILD_NOT_FOUND");
        var plan = decode(job.plan(), OdsRebuildNativeExecutor.Plan.class);
        var p = plan.preparation();
        if (command == null
                || !Objects.equals(command.confirmedTarget(), p.targetRelation())
                || !Objects.equals(command.snapshotChecksum(), plan.snapshot().checksum()))
            throw problem("ODS_REBUILD_CONFIRMATION_REQUIRED");
        if (!"ACTIVE".equals(job.state()))
            return view(job); // Idempotent terminal replay; cannot restart or blindly roll back.
        if (!Set.of("REBUILD", "REFILL", "COMPLETE", "RESTORE", "CANCEL").contains(action))
            throw problem("ODS_REBUILD_ACTION_INVALID");
        UUID lease = jobs.lease(id);
        try {
            requireWriters(model);
            if (!Objects.equals(current.definitionChecksum(), p.definitionChecksum())
                    && !Set.of("RESTORE", "CANCEL").contains(action))
                throw problem("ODS_REBUILD_MODEL_CHANGED");
            var result =
                    job.result() == null
                            ? null
                            : decode(job.result(), OdsRebuildNativeExecutor.Result.class);
            switch (action) {
                case "REBUILD" -> {
                    if (!"PLANNED".equals(job.phase())) break;
                    result = nativeOps.rebuild(id, plan);
                    // Invalidate before exposing this new physical generation through registry or
                    // downstream evidence.
                    jobs.phase(id, lease, "REBUILT", encode(result));
                    claim(tenant, model, p, result.newObjectId(), result.ingestionFingerprint());
                }
                case "REFILL" -> {
                    if (!Set.of("REBUILT", "REFILLED").contains(job.phase()))
                        throw problem("ODS_REBUILD_STRUCTURE_REQUIRED");
                    result = nativeOps.refill(id, plan, result);
                    jobs.phase(id, lease, "REFILLED", encode(result));
                    claim(tenant, model, p, result.newObjectId(), result.ingestionFingerprint());
                }
                case "COMPLETE" -> {
                    if (!"REFILLED".equals(job.phase()) || !command.businessRangeConfirmed())
                        throw problem("ODS_REBUILD_BUSINESS_CONFIRMATION_REQUIRED");
                    var actual = nativeOps.verify(id, plan, result);
                    if (!Objects.equals(command.fingerprint(), actual.fingerprint()))
                        throw problem("ODS_REBUILD_CONFIRMATION_STALE");
                    claim(tenant, model, p, actual.structure().objectId(), actual.ingestionFingerprint());
                    var target =
                            registry.targets(
                                            p.dataSourceId(),
                                            p.databaseName(),
                                            p.schemaName(),
                                            List.of(p.tableName()))
                                    .getFirst();
                    registry.confirmData(
                            target.id(), actual.ingestionFingerprint(), ModelingIdentity.current().id());
                    jobs.finish(id, lease, "COMPLETED", true);
                }
                case "RESTORE" -> {
                    var actual = nativeOps.restore(id, plan, result);
                    claim(tenant, model, p, actual.structure().objectId(), actual.ingestionFingerprint());
                    jobs.finish(id, lease, "RESTORED", true);
                }
                case "CANCEL" -> {
                    if (!"PLANNED".equals(job.phase()))
                        throw problem("ODS_REBUILD_RESTORE_REQUIRED");
                    nativeOps.requireOriginal(plan);
                    jobs.finish(id, lease, "CANCELLED", false);
                }
                default -> throw problem("ODS_REBUILD_ACTION_INVALID");
            }
            record(job, action);
            jobs.release(id, lease, null);
            return view(jobs.get(tenant, id));
        } catch (RuntimeException failure) {
            jobs.release(id, lease, code(failure));
            throw problem(code(failure));
        }
    }

    private OdsPreparationService.Preparation authorized(String tenant, UUID model) {
        if (!ModelingIdentity.institute(ModelingIdentity.current()))
            throw new ModelReleaseCandidateException(
                    "ODS_REBUILD_FORBIDDEN",
                    "重建和恢复需数仓管理范围授权",
                    ModelReleaseCandidateException.Kind.FORBIDDEN);
        return preparation.inspectForUser(tenant, model);
    }

    private void requireWriters(UUID model) {
        var proof = writers.check(model);
        if (!proof.quiescent()) throw problem("ODS_REBUILD_WRITERS_NOT_QUIESCENT");
    }

    private void claim(
            String tenant,
            UUID model,
            OdsPreparationService.Preparation p,
            long oid,
            String fingerprint) {
        if (!registry.claim(
                tenant,
                model,
                p.dataSourceId(),
                p.executionTargetKey(),
                p.databaseName(),
                p.schemaName(),
                p.tableName(),
                oid,
                fingerprint,
                ModelingIdentity.current().id(),
                "EXISTING_UNVERIFIED")) throw problem("ODS_TARGET_ALREADY_OWNED");
    }

    private View view(Job job) {
        var plan = decode(job.plan(), OdsRebuildNativeExecutor.Plan.class);
        var result =
                job.result() == null
                        ? null
                        : decode(job.result(), OdsRebuildNativeExecutor.Result.class);
        return new View(
                job.id(),
                job.modelId(),
                job.state(),
                job.phase(),
                plan.preparation().targetRelation(),
                result == null ? plan.preparation().fingerprint() : result.fingerprint(),
                result == null ? null : result.backup(),
                plan.snapshot().rows(),
                plan.snapshot().checksum(),
                jobs.impact(job.tenant(), job.modelId()).size(),
                job.error(),
                job.leaseUntil(),
                job.createdAt(),
                notes());
    }

    private static List<String> notes() {
        return List.of(
                "恢复点为重建前ODS表的完整快照，保留原id；回填不重拉上游，也不重置文件、API游标或数据库增量位点。",
                "自动来源重放尚未取得全量范围及历史保留证明时不开放；不能以来源已连通代替完整回补能力。",
                "完成后先重新检查并构建该贴源表，再刷新原接入任务的目标绑定；确认位点衔接后恢复原任务，最后按依赖顺序重新构建下游。",
                "恢复表保留用于核对；完成并恢复写入后不开放覆盖式回滚。单表限5万行、256MiB，复杂依赖需专项迁移。");
    }

    private void record(Job job, String phase) {
        audit.recordAs(
                ModelingIdentity.current().id(),
                "ODS_REBUILD_COMMAND",
                "modeling",
                "MODEL",
                job.modelId().toString(),
                "SUCCESS",
                Map.of("jobId", job.id(), "phase", phase),
                Map.of());
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception failure) {
            throw new IllegalStateException("ODS_REBUILD_ENCODING_FAILED", failure);
        }
    }

    private <T> T decode(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (Exception failure) {
            throw new IllegalStateException("ODS_REBUILD_CHECKPOINT_INVALID", failure);
        }
    }

    private static String code(RuntimeException failure) {
        String message =
                failure instanceof ModelReleaseCandidateException typed
                        ? typed.code()
                        : failure.getMessage();
        return message != null && message.matches("ODS_[A-Z0-9_]{1,100}")
                ? message
                : "ODS_REBUILD_OPERATION_FAILED";
    }

    private static ModelReleaseCandidateException problem(String code) {
        return new ModelReleaseCandidateException(
                code,
                "重建操作尚未完成。请核对停写、恢复点、模型和当前阶段后继续原作业。",
                ModelReleaseCandidateException.Kind.CONFLICT);
    }
}
