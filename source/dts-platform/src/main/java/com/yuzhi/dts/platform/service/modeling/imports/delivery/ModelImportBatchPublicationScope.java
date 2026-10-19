package com.yuzhi.dts.platform.service.modeling.imports.delivery;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Review selection over immutable candidate entries, without changing the build scope or lifecycle. */
@Service
public class ModelImportBatchPublicationScope {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ModelSpecRepository models;
    private final ModelSpecSnapshotCodec codec;

    public ModelImportBatchPublicationScope(JdbcTemplate jdbc, ObjectMapper mapper, ModelSpecRepository models, ModelSpecSnapshotCodec codec) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.models = models;
        this.codec = codec;
    }

    public Set<UUID> excluded(CandidateView candidate) {
        String json = jdbc.query("""
            select review_excluded_model_ids::text from modeling_model_release_candidate
             where tenant_id = ? and id = ?
            """, (row, index) -> row.getString(1), candidate.tenantId(), candidate.id()).stream().findFirst().orElse("[]");
        try {
            return Set.copyOf(mapper.readValue(json, new TypeReference<List<UUID>>() {}));
        } catch (Exception invalid) {
            throw new ModelReleaseCandidateException("MODEL_IMPORT_REVIEW_SELECTION_INVALID",
                "发布批的审核范围无法读取，请重新提交审核", Kind.CONFLICT);
        }
    }

    public CandidateView selected(CandidateView candidate) {
        Set<UUID> excluded = excluded(candidate);
        if (excluded.isEmpty()) return candidate;
        List<EntryView> entries = candidate.entries().stream().filter(entry -> !excluded.contains(entry.modelSpecId())).toList();
        if (entries.isEmpty()) throw new ModelReleaseCandidateException("MODEL_IMPORT_REVIEW_SCOPE_EMPTY", "至少保留一个发布模型", Kind.CONFLICT);
        return new CandidateView(candidate.id(), candidate.tenantId(), candidate.planId(), candidate.environment(), candidate.status(),
            candidate.version(), candidate.idempotencyKey(), candidate.requestHash(), candidate.audit(), candidate.lastModifiedBy(),
            candidate.lastModifiedAt(), entries, candidate.origin(), candidate.executionTargetKey(), candidate.adapter(), candidate.profileKey(), candidate.targetName());
    }

    public boolean isBatch(CandidateView candidate) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select import_run_id is not null from modeling_model_release_candidate where tenant_id = ? and id = ?
            """, Boolean.class, candidate.tenantId(), candidate.id()));
    }

    public List<com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryAction> reviewActions(
        CandidateView candidate, List<com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryAction> actions) {
        return actions.stream().filter(action -> action != com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryAction.PUBLISH
            || reviewed(candidate)).toList();
    }

    private static boolean reviewed(CandidateView candidate) {
        return candidate.audit().hasApproval() &&
            Set.of(DeliveryStatus.APPROVED, DeliveryStatus.PUBLISHING, DeliveryStatus.PARTIAL, DeliveryStatus.PUBLISHED).contains(candidate.status());
    }

    public void requireReviewed(CandidateView candidate) {
        if (isBatch(candidate) && !reviewed(candidate)) {
            throw new ModelReleaseCandidateException("MODEL_IMPORT_BATCH_REVIEW_REQUIRED", "导入批次须完成独立审核后才能发布", Kind.CONFLICT);
        }
    }

    /** An excluded upstream cannot silently disappear from an accepted model's publication closure. */
    public void requireDependencyClosure(CandidateView candidate, Set<UUID> excluded) {
        for (EntryView entry : candidate.entries()) {
            if (excluded.contains(entry.modelSpecId())) continue;
            var stored = models.findCurrent(candidate.tenantId(), entry.modelSpecId()).orElseThrow(() ->
                new ModelReleaseCandidateException("MODEL_IMPORT_REVIEW_MODEL_MISSING", "审核模型已不可用", Kind.CONFLICT));
            var current = codec.readView(stored.currentSnapshot());
            if (current.revision() != entry.revision() || !current.checksum().equals(entry.checksum())) {
                throw new ModelReleaseCandidateException("MODEL_IMPORT_REVIEW_MODEL_CHANGED", "模型在提交后已修改，请剔除该模型后审核",
                    Kind.CONFLICT, Map.of("modelSpecId", entry.modelSpecId()));
            }
            var blocked = java.util.stream.Stream.concat(current.dependsOn().stream(), current.dimensionRefs().stream())
                .map(ref -> ref.modelSpecId()).filter(excluded::contains).distinct().toList();
            if (!blocked.isEmpty()) throw new ModelReleaseCandidateException("MODEL_IMPORT_REVIEW_DEPENDENCY_EXCLUDED",
                "保留模型依赖被剔除的上游，请一并剔除下游或保留上游", Kind.CONFLICT,
                Map.of("modelSpecId", entry.modelSpecId(), "dependencies", blocked));
        }
    }
}
