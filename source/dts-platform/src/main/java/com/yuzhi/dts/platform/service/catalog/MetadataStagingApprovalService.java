package com.yuzhi.dts.platform.service.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMetadataStagingRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class MetadataStagingApprovalService {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";

    private static final DateTimeFormatter BATCH_DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final CatalogMetadataStagingRepository stagingRepo;
    private final CatalogDatasetRepository datasetRepo;
    private final GovernanceProperties governanceProperties;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public MetadataStagingApprovalService(
        CatalogMetadataStagingRepository stagingRepo,
        CatalogDatasetRepository datasetRepo,
        GovernanceProperties governanceProperties,
        AuditService auditService,
        ObjectMapper objectMapper
    ) {
        this.stagingRepo = stagingRepo;
        this.datasetRepo = datasetRepo;
        this.governanceProperties = governanceProperties;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public boolean isApprovalRequired() {
        return governanceProperties == null || !governanceProperties.isRelaxed();
    }

    public CatalogMetadataStaging stage(
        String sourceType,
        String sourceId,
        UUID datasetId,
        String assetName,
        String actionType,
        Object diffSummary,
        Object payload,
        String submittedBy
    ) {
        String normalizedAction = normalizeAction(actionType);
        String normalizedSource = StringUtils.hasText(sourceType) ? sourceType.trim().toUpperCase(Locale.ROOT) : "MANUAL";
        String actor = StringUtils.hasText(submittedBy) ? submittedBy.trim() : "system";

        CatalogMetadataStaging batch = new CatalogMetadataStaging();
        batch.setId(UUID.randomUUID());
        batch.setBatchNo("META-" + BATCH_DATE.format(Instant.now()) + "-" + batch.getId().toString().substring(0, 8).toUpperCase(Locale.ROOT));
        batch.setSourceType(normalizedSource);
        batch.setSourceId(trimToNull(sourceId));
        batch.setDatasetId(datasetId);
        batch.setAssetName(trimToNull(assetName));
        batch.setActionType(normalizedAction);
        batch.setStatus(STATUS_PENDING);
        batch.setDiffSummaryJson(toJson(diffSummary));
        batch.setPayloadJson(toJson(payload));
        batch.setSubmittedBy(actor);
        batch.setSubmittedAt(Instant.now());

        CatalogMetadataStaging saved = stagingRepo.save(batch);
        auditService.auditAction(
            "CATALOG_METADATA_STAGE",
            AuditStage.SUCCESS,
            saved.getId().toString(),
            Map.of(
                "summary", "提交元数据变更待审批次：" + saved.getBatchNo(),
                "actionType", normalizedAction,
                "assetName", saved.getAssetName() != null ? saved.getAssetName() : ""
            )
        );
        return saved;
    }

    @Transactional(readOnly = true)
    public List<CatalogMetadataStaging> list(String status, String actionType, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        PageRequest page = PageRequest.of(0, safeLimit);
        String normStatus = trimToNull(status);
        String normAction = trimToNull(actionType);
        if (normStatus != null) {
            normStatus = normStatus.toUpperCase(Locale.ROOT);
        }
        if (normAction != null) {
            normAction = normAction.toUpperCase(Locale.ROOT);
        }
        if (normStatus != null && normAction != null) {
            return stagingRepo.findByStatusAndActionTypeOrderBySubmittedAtDesc(normStatus, normAction, page);
        }
        if (normStatus != null) {
            return stagingRepo.findByStatusOrderBySubmittedAtDesc(normStatus, page);
        }
        if (normAction != null) {
            return stagingRepo.findByActionTypeOrderBySubmittedAtDesc(normAction, page);
        }
        return stagingRepo.findAllByOrderBySubmittedAtDesc(page);
    }

    @Transactional(readOnly = true)
    public List<CatalogMetadataStaging> listPending(int limit) {
        return list(STATUS_PENDING, null, limit);
    }

    @Transactional(readOnly = true)
    public CatalogMetadataStaging get(UUID id) {
        return stagingRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "元数据审批批次不存在"));
    }

    public CatalogMetadataStaging approve(UUID id, String comment, String approver) {
        CatalogMetadataStaging batch = get(id);
        if (!STATUS_PENDING.equalsIgnoreCase(batch.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元数据审批批次已处理：" + batch.getStatus());
        }
        String actor = StringUtils.hasText(approver) ? approver.trim() : "system";
        if (isApprovalRequired() && actor.equalsIgnoreCase(batch.getSubmittedBy())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "生产合规模式下不允许提交人自审");
        }

        applyApprovedBatch(batch);

        batch.setStatus(STATUS_APPROVED);
        batch.setApprovedBy(actor);
        batch.setApprovedAt(Instant.now());
        batch.setApprovalComment(trimToNull(comment));
        CatalogMetadataStaging saved = stagingRepo.save(batch);

        auditService.auditAction(
            "CATALOG_METADATA_APPROVE",
            AuditStage.SUCCESS,
            saved.getId().toString(),
            Map.of(
                "summary", "审批通过元数据变更批次：" + saved.getBatchNo(),
                "actionType", saved.getActionType(),
                "approver", actor
            )
        );
        return saved;
    }

    public CatalogMetadataStaging reject(UUID id, String comment, String approver) {
        CatalogMetadataStaging batch = get(id);
        if (!STATUS_PENDING.equalsIgnoreCase(batch.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元数据审批批次已处理：" + batch.getStatus());
        }
        String actor = StringUtils.hasText(approver) ? approver.trim() : "system";
        if (isApprovalRequired() && actor.equalsIgnoreCase(batch.getSubmittedBy())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "生产合规模式下不允许提交人自审");
        }

        batch.setStatus(STATUS_REJECTED);
        batch.setApprovedBy(actor);
        batch.setApprovedAt(Instant.now());
        batch.setApprovalComment(trimToNull(comment));
        CatalogMetadataStaging saved = stagingRepo.save(batch);

        auditService.auditAction(
            "CATALOG_METADATA_REJECT",
            AuditStage.SUCCESS,
            saved.getId().toString(),
            Map.of(
                "summary", "驳回元数据变更批次：" + saved.getBatchNo(),
                "actionType", saved.getActionType(),
                "approver", actor
            )
        );
        return saved;
    }

    private void applyApprovedBatch(CatalogMetadataStaging batch) {
        String action = normalizeAction(batch.getActionType());
        if (batch.getDatasetId() == null) {
            return;
        }
        CatalogDataset dataset = datasetRepo.findById(batch.getDatasetId()).orElse(null);
        if (dataset == null) {
            return;
        }
        if ("PUBLISH".equals(action)) {
            dataset.setEnabled(Boolean.TRUE);
            datasetRepo.save(dataset);
            return;
        }
        if ("OFFLINE".equals(action)) {
            dataset.setEnabled(Boolean.FALSE);
            datasetRepo.save(dataset);
            return;
        }
        Map<String, Object> payload = parseJsonMap(batch.getPayloadJson());
        boolean changed = false;
        if (payload.containsKey("description") && payload.get("description") != null) {
            dataset.setDescription(String.valueOf(payload.get("description")).trim());
            changed = true;
        }
        if (payload.containsKey("owner") && payload.get("owner") != null) {
            dataset.setOwner(String.valueOf(payload.get("owner")).trim());
            changed = true;
        }
        if (payload.containsKey("classification") && payload.get("classification") != null) {
            dataset.setClassification(String.valueOf(payload.get("classification")).trim());
            changed = true;
        }
        if (payload.containsKey("enabled") && payload.get("enabled") instanceof Boolean b) {
            dataset.setEnabled(b);
            changed = true;
        }
        if (changed) {
            datasetRepo.save(dataset);
        }
    }

    private String normalizeAction(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "SYNC";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "PUBLISH", "OFFLINE", "SYNC", "UPDATE", "CREATE" -> upper;
            default -> "SYNC";
        };
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String s) {
            return s;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return String.valueOf(value);
        }
    }

    private Map<String, Object> parseJsonMap(String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
