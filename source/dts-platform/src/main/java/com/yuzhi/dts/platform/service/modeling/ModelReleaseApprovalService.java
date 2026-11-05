package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryActorRole;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.TransitionCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchPublicationScope;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Commits the approved model selection together with the approval decision. */
@Service
public class ModelReleaseApprovalService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ModelReleaseCandidateService commands;
    private final ModelReleaseCandidateRepository repository;
    private final ModelImportBatchPublicationScope scope;
    private final ModelSpecAccessService modelAccess;
    private final ReleaseDutyResolver duties;

    public ModelReleaseApprovalService(
        JdbcTemplate jdbc,
        ObjectMapper mapper,
        ModelReleaseCandidateService commands,
        ModelReleaseCandidateRepository repository,
        ModelImportBatchPublicationScope scope,
        ModelSpecAccessService modelAccess,
        ReleaseDutyResolver duties
    ) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.commands = commands;
        this.repository = repository;
        this.scope = scope;
        this.modelAccess = modelAccess;
        this.duties = duties;
    }

    @Transactional
    public CommandResult approve(
        String tenant,
        String actor,
        CandidateView candidate,
        int expectedVersion,
        String key,
        String reason,
        Set<UUID> excludedModelIds
    ) {
        TransitionCommand command = new TransitionCommand(expectedVersion, DeliveryStatus.APPROVED, key, reason);
        if (excludedModelIds != null && excludedModelIds.stream().anyMatch(Objects::isNull)) {
            throw failure("MODEL_IMPORT_REVIEW_SELECTION_INVALID", "审核范围包含无效模型", Kind.BAD_REQUEST);
        }
        Set<UUID> excluded = new TreeSet<>(excludedModelIds == null ? Set.of() : excludedModelIds);
        List<String> storedHashes = jdbc.query("""
            select review_selection_hash from modeling_model_release_candidate
             where tenant_id = ? and id = ? for update
            """, (row, index) -> row.getString(1), tenant, candidate.id());
        if (storedHashes.isEmpty()) throw failure("MODEL_RELEASE_CANDIDATE_NOT_FOUND", "发布单不存在", Kind.NOT_FOUND);
        CandidateView current = repository.find(tenant, candidate.id()).orElseThrow(() ->
            failure("MODEL_RELEASE_CANDIDATE_NOT_FOUND", "发布单不存在", Kind.NOT_FOUND));
        Set<UUID> all = current.entries().stream().map(EntryView::modelSpecId).collect(Collectors.toSet());
        modelAccess.requireOperation(tenant, all, actor);
        if (excluded.size() > 500 || !all.containsAll(excluded)) {
            throw failure("MODEL_IMPORT_REVIEW_SELECTION_INVALID", "剔除范围超出本发布单", Kind.BAD_REQUEST);
        }
        String hash = sha256(expectedVersion + "|" + key + "|" + reason + "|" + excluded);
        var receipt = repository.findCommandByIdempotencyKey(tenant, command.idempotencyKey()).orElse(null);
        if (receipt != null) {
            String storedHash = storedHashes.getFirst();
            // Pre-selection approvals have no hash and can only replay their original, complete model scope.
            boolean sameSelection = storedHash == null
                ? excluded.isEmpty() && scope.excluded(current).isEmpty()
                : hash.equals(storedHash);
            if (!receipt.candidateId().equals(current.id()) || receipt.toStatus() != DeliveryStatus.APPROVED ||
                !actor.equals(receipt.actorId()) || receipt.candidateVersion() != expectedVersion + 1 ||
                !command.reason().equals(receipt.reason()) || !sameSelection ||
                !duties.currentDuties().contains(DeliveryActorRole.RELEASE_REVIEWER)) {
                throw failure("MODEL_IMPORT_REVIEW_IDEMPOTENCY_CONFLICT", "审核请求键已用于其他范围或操作", Kind.CONFLICT);
            }
            // Keep the existing canonical command hash verification, including old requests without a selection record.
            commands.transition(tenant, actor, current.id(), command);
            return new CommandResult(current, true, List.of());
        }
        if (current.version() != expectedVersion || current.status() != DeliveryStatus.REVIEW_PENDING) {
            throw failure("MODEL_IMPORT_REVIEW_VERSION_CONFLICT", "发布单状态已变化，请刷新后重试", Kind.CONFLICT);
        }
        // A modified model keeps its draft and is omitted only from this approval.
        for (EntryView entry : current.entries()) {
            Boolean changed = jdbc.queryForObject("""
                select not exists(select 1 from modeling_model_spec
                    where tenant_id = ? and id = ? and revision = ? and current_checksum = ?)
                """, Boolean.class, tenant, entry.modelSpecId(), entry.revision(), entry.checksum());
            if (Boolean.TRUE.equals(changed)) excluded.add(entry.modelSpecId());
        }
        if (excluded.size() == all.size()) {
            throw failure("MODEL_IMPORT_REVIEW_SCOPE_EMPTY", "所有模型均已剔除，请取消后重新创建发布单", Kind.CONFLICT);
        }
        scope.requireDependencyClosure(current, excluded);
        String selection;
        try {
            selection = mapper.writeValueAsString(excluded);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("审核范围无法序列化", invalid);
        }
        int updated = jdbc.update("""
            update modeling_model_release_candidate
               set review_excluded_model_ids = cast(? as jsonb), review_selection_hash = ?
             where tenant_id = ? and id = ? and version = ? and status = 'REVIEW_PENDING'
            """, selection, hash, tenant, current.id(), expectedVersion);
        if (updated != 1) throw failure("MODEL_IMPORT_REVIEW_VERSION_CONFLICT", "发布单状态已变化，请刷新后重试", Kind.CONFLICT);
        return commands.transition(tenant, actor, current.id(), command);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static ModelReleaseCandidateException failure(String code, String message, Kind kind) {
        return new ModelReleaseCandidateException(code, message, kind);
    }
}
