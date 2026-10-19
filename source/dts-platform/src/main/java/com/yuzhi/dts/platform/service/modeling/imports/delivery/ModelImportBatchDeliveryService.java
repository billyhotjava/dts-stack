package com.yuzhi.dts.platform.service.modeling.imports.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.*;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Import batches group existing build attempts and per-model publication facts. */
@Service
@Transactional
public class ModelImportBatchDeliveryService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ModelReleaseCandidateApplicationService candidates;
    private final ModelReleaseCandidateRepository candidateRepository;
    private final ModelImportBatchPublicationScope scope;
    private final ModelSpecPlanWriteAccessPort plans;
    private final ModelSpecAccessService modelAccess;
    private final WarehousePlanActorProvider actors;
    private final ReleaseDutyResolver duties;
    private final CandidateGovernanceQualityEvidenceService quality;
    private final String tenant;

    public ModelImportBatchDeliveryService(JdbcTemplate jdbc, ObjectMapper mapper,
        ModelReleaseCandidateApplicationService candidates, ModelReleaseCandidateRepository candidateRepository,
        ModelImportBatchPublicationScope scope, ModelSpecPlanWriteAccessPort plans, ModelSpecAccessService modelAccess,
        WarehousePlanActorProvider actors, ReleaseDutyResolver duties, CandidateGovernanceQualityEvidenceService quality,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.jdbc = jdbc; this.mapper = mapper; this.candidates = candidates; this.candidateRepository = candidateRepository;
        this.scope = scope; this.plans = plans; this.modelAccess = modelAccess; this.actors = actors; this.duties = duties; this.quality = quality; this.tenant = tenant;
    }

    public record BatchRow(String uniqueId, String importStatus, String action, UUID modelSpecId, Integer importedRevision,
        Integer currentRevision, String name, String layer, UUID domainId, String classification, UUID candidateId,
        Integer candidateVersion, String candidateStatus, String buildStatus, String buildMessage,
        Integer builtRevision, Integer publishedRevision, Instant publishedAt, boolean excluded) {}
    public record ReviewRow(UUID modelSpecId, int submittedRevision, Integer currentRevision, String name, String layer,
        UUID domainId, String classification, boolean changed) {}
    public record BatchCandidate(UUID id, int version, String status, String environment, int modelCount,
        Set<UUID> excludedModelIds, List<DeliveryAction> allowedActions, List<ReviewRow> review, String submittedBy,
        String approvedBy, String qualityState) {}
    public record BatchView(UUID runId, UUID planId, List<BatchRow> rows, List<BatchCandidate> candidates, Instant observedAt) {}
    public record HistoryRow(UUID runId, String status, Instant createdAt, int modelCount) {}
    public record StartRequest(List<UUID> modelSpecIds, String environment, String planChecksum, Strategy strategy,
        String idempotencyKey, String reason) {}
    public record ActionRequest(int expectedVersion, String idempotencyKey, String reason, Set<UUID> excludedModelIds) {}

    @Transactional(readOnly = true)
    public List<HistoryRow> history(UUID planId) {
        requirePlan(planId);
        return jdbc.query("""
            select run.id, run.status, run.created_date,
                   (select count(distinct result.dbt_unique_id) from modeling_model_spec_import_apply_result result
                     where result.run_id = run.id) as model_count
              from modeling_model_spec_import_run run
             where run.tenant_id = ? and run.plan_id = ?
               and exists (select 1 from modeling_model_spec_import_apply_attempt attempt where attempt.run_id = run.id and attempt.tenant_id = run.tenant_id)
             order by run.created_date desc, run.id desc limit 50
            """, (row, index) -> new HistoryRow(row.getObject("id", UUID.class), row.getString("status"),
                row.getTimestamp("created_date").toInstant(), row.getInt("model_count")), tenant, planId);
    }

    @Transactional(readOnly = true)
    public BatchView get(UUID runId, String environment) {
        UUID planId = requireRun(runId);
        List<BatchRow> rows = rows(runId, environment);
        Set<UUID> ids = rows.stream().map(BatchRow::modelSpecId).filter(Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        Set<UUID> visible = modelAccess.capabilities(tenant, ids).keySet();
        // Neither inaccessible names nor their build/release history leave this boundary.
        rows = rows.stream().filter(row -> row.modelSpecId() == null || visible.contains(row.modelSpecId())).toList();
        String actor = actor();
        List<CandidateView> linkedCandidates = jdbc.query("""
            select id from modeling_model_release_candidate
             where tenant_id = ? and plan_id = ? and import_run_id = ?
               and (cast(? as varchar) is null or environment = ?) order by created_date desc, id desc limit 51
            """, (row, index) -> row.getObject("id", UUID.class), tenant, planId, runId, environment, environment).stream()
            .map(id -> candidates.get(tenant, actor, planId, id)).toList();
        if (linkedCandidates.size() > 50 || rows.size() > 5000) throw failure("MODEL_IMPORT_BATCH_READ_LIMIT",
            "批次历史超过单页查询范围，请缩小目标环境或联系管理员归档", Kind.UNPROCESSABLE);
        Set<UUID> candidateIds = linkedCandidates.stream().flatMap(candidate -> candidate.entries().stream())
            .map(EntryView::modelSpecId).collect(java.util.stream.Collectors.toSet());
        Set<UUID> visibleCandidateModels = modelAccess.capabilities(tenant, candidateIds).keySet();
        List<BatchCandidate> batches = linkedCandidates.stream()
            .filter(candidate -> candidate.entries().stream().allMatch(entry -> visibleCandidateModels.contains(entry.modelSpecId())))
            .map(candidate -> new BatchCandidate(candidate.id(), candidate.version(), candidate.status().name(),
                candidate.environment(), candidate.entries().size(), scope.excluded(candidate),
                candidates.allowedActionsForRead(tenant, actor, planId, candidate.id()), reviewRows(candidate),
                candidate.audit().submittedBy(), candidate.audit().approvedBy(), quality.evaluate(candidate).state().name())).toList();
        return new BatchView(runId, planId, rows, batches, Instant.now());
    }

    public CommandResult start(UUID runId, StartRequest request) {
        UUID planId = requireRun(runId);
        if (request == null || request.modelSpecIds() == null || request.modelSpecIds().isEmpty() ||
            request.modelSpecIds().size() > 500 || request.modelSpecIds().stream().anyMatch(Objects::isNull) ||
            request.modelSpecIds().stream().distinct().count() != request.modelSpecIds().size() || request.planChecksum() == null) {
            throw failure("MODEL_IMPORT_BUILD_SCOPE_INVALID", "请选择 1 至 500 个模型并确认依赖计划", Kind.BAD_REQUEST);
        }
        Set<UUID> imported = rows(runId, request.environment()).stream()
            .filter(row -> Set.of("CREATED", "UPDATED").contains(row.importStatus()))
            .map(BatchRow::modelSpecId).filter(Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        if (!imported.containsAll(request.modelSpecIds())) {
            throw failure("MODEL_IMPORT_BUILD_SCOPE_MISMATCH", "构建根模型必须来自本次成功导入的模型", Kind.CONFLICT);
        }
        String actor = actor();
        List<ScopeEntryCommand> entries = new ArrayList<>();
        for (UUID id : request.modelSpecIds()) entries.add(new ScopeEntryCommand(id, entries.size(), "MATERIALIZATION_ROOT"));
        CommandResult created = candidates.create(tenant, actor, planId,
            new CreateCandidateCommand(planId, request.environment(), entries, request.idempotencyKey(), request.reason()),
            request.planChecksum(), request.strategy() == null ? Strategy.WITH_MISSING_UPSTREAMS : request.strategy());
        CandidateView candidate = created.candidate();
        // Lock the existing header and attach before starting: failure rolls back the grouping and start together.
        List<UUID> linked = jdbc.query("""
            select import_run_id from modeling_model_release_candidate where tenant_id = ? and id = ? for update
            """, (row, index) -> row.getObject(1, UUID.class), tenant, candidate.id());
        UUID linkedRun = linked.isEmpty() ? null : linked.get(0);
        if (linkedRun != null && !runId.equals(linkedRun)) {
            throw failure("MODEL_IMPORT_BUILD_GROUP_CONFLICT", "该发布批已属于另一次导入", Kind.CONFLICT);
        }
        jdbc.update("update modeling_model_release_candidate set import_run_id = ? where tenant_id = ? and id = ?", runId, tenant, candidate.id());
        return candidates.lock(tenant, actor, planId, candidate.id(), candidate.version(),
            phaseKey(request.idempotencyKey(), "start"), request.reason());
    }

    public CommandResult action(UUID runId, UUID candidateId, String action, ActionRequest request) {
        UUID planId = requireRun(runId);
        String actor = actor();
        CandidateView candidate = candidates.get(tenant, actor, planId, candidateId);
        Boolean linked = jdbc.queryForObject("""
            select import_run_id = ? from modeling_model_release_candidate
             where tenant_id = ? and id = ? for update
            """, Boolean.class, runId, tenant, candidateId);
        if (!Boolean.TRUE.equals(linked)) throw failure("MODEL_IMPORT_BUILD_GROUP_MISMATCH", "发布批不属于本次导入", Kind.NOT_FOUND);
        if (request == null) throw failure("MODEL_IMPORT_BATCH_ACTION_REQUIRED", "请确认批次操作", Kind.BAD_REQUEST);
        new TransitionCommand(request.expectedVersion(), DeliveryStatus.REVIEW_PENDING, request.idempotencyKey(), request.reason());
        if (!"APPROVE".equals(action) && request.excludedModelIds() != null && !request.excludedModelIds().isEmpty()) {
            throw failure("MODEL_IMPORT_REVIEW_SELECTION_UNEXPECTED", "仅审核通过操作可以剔除模型", Kind.BAD_REQUEST);
        }
        return switch (action) {
            case "RETRY_BUILD" -> candidates.retry(tenant, actor, planId, candidateId, request.expectedVersion(), request.idempotencyKey(), request.reason());
            case "RUN_QUALITY" -> candidates.runQuality(tenant, actor, planId, candidateId, request.expectedVersion(), request.idempotencyKey(), request.reason());
            case "SUBMIT_REVIEW" -> candidates.submitReview(tenant, actor, planId, candidateId, request.expectedVersion(), request.idempotencyKey(), request.reason());
            case "APPROVE" -> approve(candidate, request, actor);
            case "REJECT" -> candidates.reject(tenant, actor, planId, candidateId, request.expectedVersion(), request.idempotencyKey(), request.reason());
            case "PUBLISH" -> candidates.publish(tenant, actor, planId, candidateId, request.expectedVersion(), request.idempotencyKey(), request.reason());
            case "RETRY_PUBLICATION" -> candidates.retryPublication(tenant, actor, planId, candidateId, request.expectedVersion(), request.idempotencyKey(), request.reason());
            case "CANCEL" -> candidates.cancel(tenant, actor, planId, candidateId, request.expectedVersion(), request.idempotencyKey(), request.reason());
            default -> throw failure("MODEL_IMPORT_BATCH_ACTION_INVALID", "不支持的批次操作", Kind.BAD_REQUEST);
        };
    }

    private CommandResult approve(CandidateView candidate, ActionRequest request, String actor) {
        if (request.excludedModelIds() != null && request.excludedModelIds().stream().anyMatch(Objects::isNull)) {
            throw failure("MODEL_IMPORT_REVIEW_SELECTION_INVALID", "审核范围包含无效模型", Kind.BAD_REQUEST);
        }
        Set<UUID> excluded = new TreeSet<>(request.excludedModelIds() == null ? Set.of() : request.excludedModelIds());
        Set<UUID> all = candidate.entries().stream().map(EntryView::modelSpecId).collect(java.util.stream.Collectors.toSet());
        if (excluded.size() > 500 || !all.containsAll(excluded)) throw failure("MODEL_IMPORT_REVIEW_SELECTION_INVALID", "剔除范围超出本发布批", Kind.BAD_REQUEST);
        String hash = sha256(request.expectedVersion() + "|" + request.idempotencyKey() + "|" + request.reason() + "|" + excluded);
        var receipt = candidateRepository.findCommandByIdempotencyKey(tenant, request.idempotencyKey()).orElse(null);
        if (receipt != null) {
            String storedHash = jdbc.queryForObject("select review_selection_hash from modeling_model_release_candidate where tenant_id = ? and id = ?",
                String.class, tenant, candidate.id());
            modelAccess.requireOperation(tenant, all, actor);
            if (receipt.candidateId().equals(candidate.id()) && receipt.toStatus() == DeliveryStatus.APPROVED &&
                actor.equals(receipt.actorId()) && hash.equals(storedHash) && duties.currentDuties().contains(DeliveryActorRole.RELEASE_REVIEWER)) {
                return new CommandResult(candidate, true, List.of());
            }
            throw failure("MODEL_IMPORT_REVIEW_IDEMPOTENCY_CONFLICT", "审核请求键已用于其他范围或操作", Kind.CONFLICT);
        }
        if (candidate.version() != request.expectedVersion() || candidate.status() != DeliveryStatus.REVIEW_PENDING) {
            throw failure("MODEL_IMPORT_REVIEW_VERSION_CONFLICT", "发布批状态已变化，请刷新后重试", Kind.CONFLICT);
        }
        // A changed model is removed from this approval, retaining its independent draft for resubmission.
        for (EntryView entry : candidate.entries()) {
            Boolean changed = jdbc.queryForObject("""
                select not exists(select 1 from modeling_model_spec where tenant_id = ? and id = ? and revision = ? and current_checksum = ?)
                """, Boolean.class, tenant, entry.modelSpecId(), entry.revision(), entry.checksum());
            if (Boolean.TRUE.equals(changed)) excluded.add(entry.modelSpecId());
        }
        if (excluded.size() == all.size()) throw failure("MODEL_IMPORT_REVIEW_SCOPE_EMPTY", "所有模型均已剔除，请驳回后重新提交", Kind.CONFLICT);
        scope.requireDependencyClosure(candidate, excluded);
        try {
            jdbc.update("""
                update modeling_model_release_candidate set review_excluded_model_ids = cast(? as jsonb), review_selection_hash = ?
                 where tenant_id = ? and id = ? and version = ? and status = 'REVIEW_PENDING'
                """, mapper.writeValueAsString(excluded), hash, tenant, candidate.id(), request.expectedVersion());
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalStateException(invalid); }
        // Existing service rechecks current reviewer duty, per-model access and submitter/reviewer separation.
        return candidates.approve(tenant, actor, candidate.planId(), candidate.id(), request.expectedVersion(), request.idempotencyKey(), request.reason());
    }

    private List<BatchRow> rows(UUID runId, String environment) {
        return jdbc.query("""
            with imported as (
                select distinct on (result.dbt_unique_id) result.*
                  from modeling_model_spec_import_apply_result result
                  join modeling_model_spec_import_apply_attempt attempt on attempt.id = result.attempt_id and attempt.tenant_id = ?
                 where result.run_id = ? and attempt.run_id = result.run_id
                 order by result.dbt_unique_id, result.created_date desc, result.id desc
            )
            select imported.dbt_unique_id, imported.status as import_status, imported.applied_action,
                   imported.model_spec_id, imported.model_revision as imported_revision, model.revision as current_revision,
                   snapshot.snapshot_json ->> 'name' as name, snapshot.snapshot_json ->> 'layer' as layer, model.domain_id,
                   pipeline.release_candidate_id, candidate.version as candidate_version, candidate.status as candidate_status,
                   pipeline.status as build_status, pipeline.message as build_message, pipeline.model_revision as built_revision,
                   publication.model_revision as published_revision, publication.created_date as published_at,
                   coalesce(candidate.review_excluded_model_ids @> jsonb_build_array(imported.model_spec_id::text), false) as excluded,
                   snapshot.snapshot_json::text as model_json
              from imported
              left join modeling_model_spec model on model.id = imported.model_spec_id and model.tenant_id = ?
              left join modeling_model_spec_revision snapshot on snapshot.tenant_id = model.tenant_id and snapshot.model_spec_id = model.id and snapshot.revision = model.revision and snapshot.contract_version = 2
              left join lateral (
                  select run.* from modeling_pipeline_run run
                   where run.tenant_id = ? and run.model_spec_id = imported.model_spec_id and run.run_purpose = 'RELEASE_BUILD'
                     and run.import_run_id = imported.run_id
                     and (cast(? as varchar) is null or run.environment = ?)
                   order by run.created_date desc, run.id desc limit 1
              ) pipeline on true
              left join modeling_model_release_candidate candidate on candidate.tenant_id = pipeline.tenant_id and candidate.id = pipeline.release_candidate_id
              left join lateral (
                  select event.model_revision, event.created_date from modeling_model_lifecycle_event event
                   where event.tenant_id = ? and event.model_spec_id = imported.model_spec_id
                     and event.event_type = 'RELEASE' and event.status = 'PUBLISHED'
                     and (cast(? as varchar) is null or event.details_json ->> 'environment' = ?)
                   order by event.created_date desc, event.id desc limit 1
              ) publication on true
             order by imported.seq, imported.dbt_unique_id limit 5001
            """, (row, index) -> new BatchRow(row.getString("dbt_unique_id"), row.getString("import_status"), row.getString("applied_action"),
                row.getObject("model_spec_id", UUID.class), (Integer) row.getObject("imported_revision"), (Integer) row.getObject("current_revision"),
                row.getString("name"), row.getString("layer"), row.getObject("domain_id", UUID.class), classification(row.getString("model_json")),
                row.getObject("release_candidate_id", UUID.class), (Integer) row.getObject("candidate_version"), row.getString("candidate_status"),
                row.getString("build_status"), row.getString("build_message"), (Integer) row.getObject("built_revision"),
                (Integer) row.getObject("published_revision"), row.getTimestamp("published_at") == null ? null : row.getTimestamp("published_at").toInstant(),
                row.getBoolean("excluded")), tenant, runId, tenant, tenant, environment, environment, tenant, environment, environment);
    }

    private List<ReviewRow> reviewRows(CandidateView candidate) {
        return jdbc.query("""
            select entry.model_spec_id, entry.revision as submitted_revision, model.revision as current_revision,
                   coalesce(snapshot.snapshot_json ->> 'name', entry.model_spec_id::text) as name,
                   snapshot.snapshot_json ->> 'layer' as layer, model.domain_id, snapshot.snapshot_json::text as model_json,
                   (model.id is null or model.revision <> entry.revision or model.current_checksum <> entry.checksum) as changed
              from modeling_model_release_candidate_entry entry
              left join modeling_model_spec model on model.tenant_id = entry.tenant_id and model.id = entry.model_spec_id
              left join modeling_model_spec_revision snapshot on snapshot.tenant_id = entry.tenant_id
                and snapshot.model_spec_id = entry.model_spec_id and snapshot.revision = entry.revision and snapshot.contract_version = 2
             where entry.tenant_id = ? and entry.candidate_id = ?
             order by entry.sort_order, entry.id
            """, (row, index) -> new ReviewRow(row.getObject("model_spec_id", UUID.class), row.getInt("submitted_revision"),
                (Integer) row.getObject("current_revision"), row.getString("name"), row.getString("layer"), row.getObject("domain_id", UUID.class),
                classification(row.getString("model_json")), row.getBoolean("changed")), tenant, candidate.id());
    }

    private String classification(String json) {
        if (json == null) return null;
        try {
            var root = mapper.readTree(json);
            com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel highest = null;
            for (String field : List.of("standardBindings", "fields")) {
                for (var binding : root.path(field)) {
                    var level = com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel.parse(binding.path("securityLevel").asText(null));
                    if (level != null && (highest == null || level.number() > highest.number())) highest = level;
                }
            }
            return highest == null ? null : highest.code();
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw failure("MODEL_IMPORT_BATCH_MODEL_INVALID", "模型快照无法读取，请刷新后重试", Kind.CONFLICT);
        }
    }

    private UUID requireRun(UUID runId) {
        UUID planId = jdbc.query("select plan_id from modeling_model_spec_import_run where tenant_id = ? and id = ?",
            (row, index) -> row.getObject(1, UUID.class), tenant, runId).stream().findFirst().orElseThrow(() ->
                failure("MODEL_IMPORT_RUN_NOT_FOUND", "导入批次不存在或不可用", Kind.NOT_FOUND));
        requirePlan(planId);
        return planId;
    }
    private void requirePlan(UUID planId) {
        if (planId == null || !plans.canReadPlan(tenant, planId) || !plans.canMaintain(tenant, planId, actor())) {
            throw failure("MODEL_IMPORT_RUN_NOT_FOUND", "导入批次不存在或不可用", Kind.NOT_FOUND);
        }
    }
    private String actor() {
        var actor = actors.currentActor();
        if (actor == null || actor.ownerId() == null || actor.ownerId().isBlank()) throw failure("MODEL_IMPORT_ACTOR_REQUIRED", "请重新登录", Kind.FORBIDDEN);
        return actor.ownerId();
    }
    private static String phaseKey(String key, String phase) { return UUID.nameUUIDFromBytes((key + "|" + phase).getBytes(StandardCharsets.UTF_8)).toString(); }
    private static String sha256(String value) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static ModelReleaseCandidateException failure(String code, String message, Kind kind) { return new ModelReleaseCandidateException(code, message, kind); }
}
