package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.Workflow;
import com.fasterxml.jackson.core.JsonProcessingException;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class MetadataStagingApprovalService {

    @Autowired
    private AdminWorkflowConfigClient workflows;

    @Autowired
    private AccessChecker accessChecker;

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String LIFECYCLE_PENDING_APPROVAL = "PENDING_APPROVAL";
    public static final String LIFECYCLE_PUBLISHED = CatalogAssetLifecycleStatus.ACTIVE.name();
    public static final String LIFECYCLE_REJECTED = "REJECTED";

    private static final DateTimeFormatter BATCH_DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final CatalogMetadataStagingRepository stagingRepo;
    private final CatalogDatasetRepository datasetRepo;
    private final GovernanceProperties governanceProperties;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private ObjectProvider<CatalogMetadataSnapshotPublisher> snapshotPublishers;
    private CatalogMetamodelService metamodelService;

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

    @Autowired
    void setSnapshotPublishers(ObjectProvider<CatalogMetadataSnapshotPublisher> snapshotPublishers) {
        this.snapshotPublishers = snapshotPublishers;
    }

    @Autowired(required = false)
    void setMetamodelService(CatalogMetamodelService metamodelService) {
        this.metamodelService = metamodelService;
    }

    public static boolean isCapturedSourceType(String sourceType) {
        return StringUtils.hasText(sourceType) && sourceType.trim().toUpperCase(Locale.ROOT).endsWith("_SNAPSHOT");
    }

    public CatalogMetadataStaging stageSnapshot(
        String sourceType,
        String sourceId,
        String assetName,
        Object diffSummary,
        Object snapshot,
        String submittedBy
    ) {
        if (!isCapturedSourceType(sourceType)) {
            throw new IllegalArgumentException("未声明元数据快照来源");
        }
        String payload;
        try {
            payload = objectMapper.writeValueAsString(Map.of("snapshot", snapshot));
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("无法保存元数据采集快照", ex);
        }
        String normalizedSource = sourceType.trim().toUpperCase(Locale.ROOT);
        String normalizedSourceId = trimToNull(sourceId);
        stagingRepo.lockSnapshotSource(snapshotLockKey(normalizedSource, normalizedSourceId));
        return stagingRepo.findFirstBySourceTypeAndSourceIdAndStatusAndPayloadJson(
            normalizedSource, normalizedSourceId, STATUS_PENDING, payload
        ).orElseGet(() -> stage(normalizedSource, normalizedSourceId, null, assetName, "SYNC", diffSummary, payload, submittedBy));
    }

    @Transactional(readOnly = true)
    public Optional<CatalogMetadataStaging> findPendingSnapshot(String sourceType) {
        return stagingRepo.findFirstBySourceTypeAndStatusOrderBySubmittedAtDesc(
            sourceType.trim().toUpperCase(Locale.ROOT),
            STATUS_PENDING
        );
    }

    public boolean isApprovalRequired() {
        return governanceProperties == null || !governanceProperties.isRelaxed();
    }

    public CatalogMetadataStaging stageManual(
        String sourceType, String sourceId, UUID datasetId, String assetName, String actionType,
        Object diffSummary, Object payload, String submittedBy
    ) {
        Map<?, ?> fields;
        if (payload == null) {
            fields = Map.of();
        } else if (payload instanceof Map<?, ?> map) {
            fields = map;
        } else if (payload instanceof String json) {
            try {
                fields = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            } catch (JsonProcessingException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "元数据变更内容格式无效", ex);
            }
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "元数据变更内容格式无效");
        }
        if (isCapturedSourceType(sourceType) || fields == null || fields.containsKey("snapshot")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "采集快照只能由采集任务提交");
        }
        Set<UUID> ids = new LinkedHashSet<>(extractUuidList(fields.get("datasetIds")));
        ids.addAll(extractPendingUpdatesByDatasetId(fields.get("pendingUpdates")).keySet());
        if (datasetId != null) ids.add(datasetId);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要变更的数据集");
        for (UUID id : ids) {
            CatalogDataset dataset = datasetRepo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在"));
            if (!accessChecker.canPerform(dataset, AssetAction.UPDATE)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权修改所选数据集");
            }
        }
        return stage(sourceType, sourceId, datasetId, assetName, actionType, diffSummary, fields, submittedBy);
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
        validateStagedCustomAttributes(payload);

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
                "summary", "提交元数据变更批次：" + saved.getBatchNo(),
                "actionType", normalizedAction,
                "assetName", saved.getAssetName() != null ? saved.getAssetName() : ""
            )
        );
        if (workflows != null && workflows.automatic(Workflow.METADATA_CHANGE)) {
            return publish(saved, AdminWorkflowConfigClient.AUTO_REASON, AdminWorkflowConfigClient.SYSTEM);
        }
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
        CatalogMetadataStaging batch = stagingRepo.findForDecisionById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "元数据审批批次不存在"));
        if (!STATUS_PENDING.equalsIgnoreCase(batch.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元数据审批批次已处理：" + batch.getStatus());
        }
        String actor = StringUtils.hasText(approver) ? approver.trim() : "system";
        if (isApprovalRequired() && actor.equalsIgnoreCase(batch.getSubmittedBy())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "生产合规模式下不允许提交人自审");
        }

        if (workflows != null) workflows.requireReviewer(Workflow.METADATA_CHANGE);
        return publish(batch, comment, actor);
    }

    private CatalogMetadataStaging publish(CatalogMetadataStaging batch, String comment, String actor) {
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
        CatalogMetadataStaging batch = stagingRepo.findForDecisionById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "元数据审批批次不存在"));
        if (!STATUS_PENDING.equalsIgnoreCase(batch.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该元数据审批批次已处理：" + batch.getStatus());
        }
        String actor = StringUtils.hasText(approver) ? approver.trim() : "system";
        if (isApprovalRequired() && actor.equalsIgnoreCase(batch.getSubmittedBy())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "生产合规模式下不允许提交人自审");
        }

        if (workflows != null) workflows.requireReviewer(Workflow.METADATA_CHANGE);
        if (!isCapturedSourceType(batch.getSourceType())) {
            applyRejectedBatch(batch);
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
        Map<String, Object> payload = parseJsonMap(batch.getPayloadJson());

        if (isCapturedSourceType(batch.getSourceType())) {
            Object snapshot = payload.get("snapshot");
            if (snapshot == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "元数据审批批次未包含采集快照，请重新采集");
            }
            stagingRepo.lockSnapshotSource(snapshotLockKey(batch.getSourceType(), batch.getSourceId()));
            CatalogMetadataSnapshotPublisher publisher = snapshotPublishers.stream()
                .filter(candidate -> candidate.snapshotSourceType().equals(batch.getSourceType()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "当前无法发布该元数据采集来源"));
            publisher.publishMetadataSnapshot(batch, snapshot);
            return;
        }
        if ("SYNC".equals(action) || payload.containsKey("datasetIds") || payload.containsKey("pendingUpdates")) {
            applyApprovedSyncBatch(batch, payload);
            return;
        }
        if (batch.getDatasetId() == null) {
            return;
        }
        CatalogDataset dataset = datasetRepo.findById(batch.getDatasetId()).orElse(null);
        if (dataset == null) {
            return;
        }
        if ("PUBLISH".equals(action) || "CREATE".equals(action)) {
            dataset.setEnabled(Boolean.TRUE);
            if (!StringUtils.hasText(dataset.getLifecycleStatus()) || LIFECYCLE_PENDING_APPROVAL.equalsIgnoreCase(dataset.getLifecycleStatus())) {
                dataset.setLifecycleStatus(LIFECYCLE_PUBLISHED);
            }
            applyDatasetFieldChanges(dataset, payload);
            datasetRepo.save(dataset);
            applyStagedCustomAttributes(dataset.getId(), payload, batch.getSubmittedBy());
            return;
        }
        if ("OFFLINE".equals(action)) {
            dataset.setEnabled(Boolean.FALSE);
            datasetRepo.save(dataset);
            return;
        }
        if (applyDatasetFieldChanges(dataset, payload)) {
            datasetRepo.save(dataset);
        }
        applyStagedCustomAttributes(dataset.getId(), payload, batch.getSubmittedBy());
    }

    private String snapshotLockKey(String sourceType, String sourceId) {
        return "catalog-metadata:" + sourceType + ":" + sourceId;
    }

    private void applyApprovedSyncBatch(CatalogMetadataStaging batch, Map<String, Object> payload) {
        Map<UUID, Map<?, ?>> pendingUpdatesById = extractPendingUpdatesByDatasetId(payload.get("pendingUpdates"));
        List<UUID> datasetIds = extractUuidList(payload.get("datasetIds"));
        if (batch.getDatasetId() == null && datasetIds.isEmpty() && pendingUpdatesById.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "元数据审批批次未包含可发布变更，请重新采集");
        }
        Set<UUID> handled = new LinkedHashSet<>();

        for (UUID datasetId : datasetIds) {
            CatalogDataset dataset = datasetRepo.findById(datasetId).orElse(null);
            if (dataset == null) {
                continue;
            }
            dataset.setEnabled(Boolean.TRUE);
            String currentLifecycle = dataset.getLifecycleStatus();
            if (
                !StringUtils.hasText(currentLifecycle) ||
                LIFECYCLE_PENDING_APPROVAL.equalsIgnoreCase(currentLifecycle) ||
                "PENDING_REVIEW".equalsIgnoreCase(currentLifecycle) ||
                LIFECYCLE_REJECTED.equalsIgnoreCase(currentLifecycle)
            ) {
                dataset.setLifecycleStatus(LIFECYCLE_PUBLISHED);
            }
            Map<?, ?> updates = pendingUpdatesById.get(datasetId);
            if (updates != null) {
                applyDatasetFieldChanges(dataset, updates);
            }
            datasetRepo.save(dataset);
            handled.add(datasetId);
        }

        for (Map.Entry<UUID, Map<?, ?>> entry : pendingUpdatesById.entrySet()) {
            UUID datasetId = entry.getKey();
            if (handled.contains(datasetId)) {
                continue;
            }
            CatalogDataset dataset = datasetRepo.findById(datasetId).orElse(null);
            if (dataset == null) {
                continue;
            }
            if (applyDatasetFieldChanges(dataset, entry.getValue())) {
                datasetRepo.save(dataset);
            }
            handled.add(datasetId);
        }

        if (batch.getDatasetId() != null && !handled.contains(batch.getDatasetId())) {
            CatalogDataset dataset = datasetRepo.findById(batch.getDatasetId()).orElse(null);
            if (dataset != null) {
                dataset.setEnabled(Boolean.TRUE);
                if (!StringUtils.hasText(dataset.getLifecycleStatus()) || LIFECYCLE_PENDING_APPROVAL.equalsIgnoreCase(dataset.getLifecycleStatus())) {
                    dataset.setLifecycleStatus(LIFECYCLE_PUBLISHED);
                }
                applyDatasetFieldChanges(dataset, payload);
                datasetRepo.save(dataset);
            }
        }
    }

    private void applyRejectedBatch(CatalogMetadataStaging batch) {
        String action = normalizeAction(batch.getActionType());
        Map<String, Object> payload = parseJsonMap(batch.getPayloadJson());
        List<UUID> pendingIds = new ArrayList<>(extractUuidList(payload.get("datasetIds")));
        if ("CREATE".equals(action) && batch.getDatasetId() != null && !pendingIds.contains(batch.getDatasetId())) {
            pendingIds.add(batch.getDatasetId());
        }
        // Keep published datasets completely untouched; only hide and clear pending marker on newly discovered pending datasets.
        for (UUID datasetId : pendingIds) {
            CatalogDataset dataset = datasetRepo.findById(datasetId).orElse(null);
            if (
                dataset != null &&
                Boolean.FALSE.equals(dataset.getEnabled()) &&
                LIFECYCLE_PENDING_APPROVAL.equalsIgnoreCase(dataset.getLifecycleStatus())
            ) {
                dataset.setEnabled(Boolean.FALSE);
                dataset.setLifecycleStatus(LIFECYCLE_REJECTED);
                datasetRepo.save(dataset);
            }
        }
    }

    private boolean applyDatasetFieldChanges(CatalogDataset dataset, Map<?, ?> rawFields) {
        if (dataset == null || rawFields == null || rawFields.isEmpty()) {
            return false;
        }
        Map<?, ?> source = rawFields.get("changes") instanceof Map<?, ?> nested ? nested : rawFields;
        boolean changed = false;
        if (source.containsKey("name") && source.get("name") != null) {
            String v = trimToNull(String.valueOf(source.get("name")));
            if (v != null) {
                dataset.setName(v);
                changed = true;
            }
        }
        if (source.containsKey("description") && source.get("description") != null) {
            dataset.setDescription(String.valueOf(source.get("description")).trim());
            changed = true;
        }
        if (source.containsKey("owner") && source.get("owner") != null) {
            dataset.setOwner(String.valueOf(source.get("owner")).trim());
            changed = true;
        }
        if (source.containsKey("ownerDept") && source.get("ownerDept") != null) {
            dataset.setOwnerDept(String.valueOf(source.get("ownerDept")).trim());
            changed = true;
        }
        if (source.containsKey("classification") && source.get("classification") != null) {
            dataset.setClassification(String.valueOf(source.get("classification")).trim());
            changed = true;
        }
        if (source.containsKey("warehouseLayer") && source.get("warehouseLayer") != null) {
            dataset.setWarehouseLayer(String.valueOf(source.get("warehouseLayer")).trim());
            changed = true;
        }
        if (source.containsKey("tags") && source.get("tags") != null) {
            dataset.setTags(String.valueOf(source.get("tags")).trim());
            changed = true;
        }
        if (source.containsKey("lifecycleStatus") && source.get("lifecycleStatus") != null) {
            String lifecycle = trimToNull(String.valueOf(source.get("lifecycleStatus")));
            if (lifecycle != null) {
                dataset.setLifecycleStatus(lifecycle);
                changed = true;
            }
        }
        if (source.containsKey("enabled") && source.get("enabled") instanceof Boolean b) {
            dataset.setEnabled(b);
            changed = true;
        }
        return changed;
    }

    private List<UUID> extractUuidList(Object raw) {
        List<UUID> ids = new ArrayList<>();
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                UUID id = parseUuid(item);
                if (id != null && !ids.contains(id)) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }

    private Map<UUID, Map<?, ?>> extractPendingUpdatesByDatasetId(Object raw) {
        Map<UUID, Map<?, ?>> byId = new LinkedHashMap<>();
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                if (item instanceof Map<?, ?> map) {
                    UUID id = parseUuid(map.get("datasetId"));
                    if (id != null) {
                        byId.put(id, map);
                    }
                }
            }
        }
        return byId;
    }

    private UUID parseUuid(Object raw) {
        if (raw == null) return null;
        if (raw instanceof UUID u) return u;
        String text = trimToNull(String.valueOf(raw));
        if (text == null) return null;
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException ex) {
            return null;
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

    private void validateStagedCustomAttributes(Object rawPayload) {
        if (metamodelService == null || rawPayload == null) {
            return;
        }
        Map<?, ?> payloadMap = toMapOrNull(rawPayload);
        if (payloadMap == null) {
            return;
        }
        Map<String, Object> customAttrs = extractCustomAttributesMap(payloadMap);
        if (customAttrs == null) {
            return;
        }
        String typeCode = resolveCustomAttributeTypeCode(payloadMap);
        metamodelService.validateCustomAttributes(typeCode, customAttrs);
    }

    private void applyStagedCustomAttributes(UUID assetId, Map<?, ?> payloadMap, String actor) {
        if (metamodelService == null || assetId == null || payloadMap == null) {
            return;
        }
        Map<String, Object> customAttrs = extractCustomAttributesMap(payloadMap);
        if (customAttrs == null) {
            return;
        }
        String typeCode = resolveCustomAttributeTypeCode(payloadMap);
        metamodelService.saveAssetCustomAttributes(assetId, typeCode, customAttrs, actor);
    }

    private Map<?, ?> toMapOrNull(Object rawPayload) {
        if (rawPayload instanceof Map<?, ?> map) {
            return map;
        }
        if (rawPayload instanceof String json && StringUtils.hasText(json)) {
            Map<String, Object> parsed = parseJsonMap(json);
            return parsed.isEmpty() ? null : parsed;
        }
        return null;
    }

    private Map<String, Object> extractCustomAttributesMap(Map<?, ?> payloadMap) {
        Object candidate = payloadMap.get("customAttributes");
        if (candidate == null && payloadMap.get("changes") instanceof Map<?, ?> changes) {
            candidate = changes.get("customAttributes");
        }
        if (!(candidate instanceof Map<?, ?> rawMap)) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (entry.getKey() != null) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return result;
    }

    private String resolveCustomAttributeTypeCode(Map<?, ?> payloadMap) {
        Object raw = payloadMap.get("metamodelTypeCode");
        if (raw == null && payloadMap.get("changes") instanceof Map<?, ?> changes) {
            raw = changes.get("metamodelTypeCode");
            if (raw == null) {
                raw = changes.get("typeCode");
            }
        }
        if (raw == null) {
            raw = payloadMap.get("typeCode");
        }
        String text = raw != null ? trimToNull(String.valueOf(raw)) : null;
        return text != null ? text : CatalogMetamodelService.DEFAULT_ASSET_TYPE_CODE;
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
