package com.yuzhi.dts.ingestion.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.ingestion.domain.IngestionAccessDefaultPolicy;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.domain.IngestionTaskRevision;
import com.yuzhi.dts.ingestion.repository.IngestionAccessDefaultPolicyRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import com.yuzhi.dts.ingestion.security.SecurityUtils;
import com.yuzhi.dts.ingestion.service.dto.IngestionAccessDefaultPolicyDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionEffectiveConfigDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionTaskDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionTaskRevisionDTO;
import com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService;
import com.yuzhi.dts.ingestion.service.security.IngestionSensitiveConfigSupport;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Additive control-plane seam for versioned access plans. Runtime engines continue
 * to consume {@link IngestionTask}; revisions only freeze the resolved contract
 * selected by admission and execution.
 */
@Service
@Transactional
public class IngestionAccessContractService {

    public static final String GLOBAL_POLICY_KEY = "GLOBAL";
    public static final String POLICY_ACTIVE = "ACTIVE";
    public static final String REVISION_DRAFT = "DRAFT";
    public static final String REVISION_ACTIVE = "ACTIVE";
    public static final String REVISION_SUPERSEDED = "SUPERSEDED";
    public static final String REVISION_LEGACY_UNSEALED = "LEGACY_UNSEALED";
    public static final String DAG_DEPLOYMENT_STAGED = "STAGED";
    public static final String DAG_DEPLOYMENT_RESTAGE_REQUIRED = "RESTAGE_REQUIRED";
    public static final String DAG_DEPLOYMENT_RECONCILIATION_REQUIRED = "RECONCILIATION_REQUIRED";
    public static final String DAG_DEPLOYMENT_ACTIVE = "ACTIVE";

    private final IngestionAccessDefaultPolicyRepository policyRepository;
    private final IngestionTaskRevisionRepository revisionRepository;
    private final IngestionTaskRepository taskRepository;
    private final ObjectMapper objectMapper;
    private final InfraSettingsCryptoService cryptoService;

    public IngestionAccessContractService(
        IngestionAccessDefaultPolicyRepository policyRepository,
        IngestionTaskRevisionRepository revisionRepository,
        IngestionTaskRepository taskRepository,
        ObjectMapper objectMapper,
        InfraSettingsCryptoService cryptoService
    ) {
        this.policyRepository = policyRepository;
        this.revisionRepository = revisionRepository;
        this.taskRepository = taskRepository;
        this.objectMapper = objectMapper;
        this.cryptoService = cryptoService;
    }

    @Transactional(readOnly = true)
    public IngestionAccessDefaultPolicyDTO getActiveDefaultPolicy() {
        return toPolicyDto(loadActivePolicy());
    }

    public IngestionTaskRevision recordDraftRevision(IngestionTask task, String qualityPolicyRef) {
        return recordDraftRevision(task, qualityPolicyRef, true);
    }

    public IngestionTaskRevision recordDraftRevision(
        IngestionTask task,
        String qualityPolicyRef,
        boolean inheritPreviousQualityPolicyRef
    ) {
        if (task == null || task.getId() == null) {
            throw new IllegalArgumentException("Persisted ingestion task is required before creating a revision");
        }
        List<IngestionTaskRevision> locked = revisionRepository.findAllByTaskIdForUpdate(task.getId());
        IngestionTaskRevision previous = locked.stream()
            .max(Comparator.comparing(IngestionTaskRevision::getRevisionNumber))
            .orElse(null);
        for (IngestionTaskRevision revision : locked) {
            if (REVISION_DRAFT.equals(revision.getState())) {
                revision.setState(REVISION_SUPERSEDED);
            }
        }
        if (!locked.isEmpty()) {
            revisionRepository.saveAll(locked);
        }

        IngestionAccessDefaultPolicy policy = loadActivePolicy();
        String sourceKind = resolveSourceKind(task.getSourceType(), task.getSourceConfig());
        JsonNode snapshot = buildTaskSnapshot(task, sourceKind);
        String resolvedQualityPolicyRef = resolveQualityPolicyRef(
            qualityPolicyRef,
            previous,
            inheritPreviousQualityPolicyRef
        );
        JsonNode effectiveConfig = withQualityPolicyRef(
            buildEffectiveConfig(policy.getDefaults(), sourceKind, snapshot),
            resolvedQualityPolicyRef
        );

        IngestionTaskRevision revision = new IngestionTaskRevision();
        // A draft candidate materialized from an encrypted revision is detached by
        // design. Persist the relationship through a managed reference while using
        // the candidate itself only as the snapshot source.
        revision.setTask(taskRepository.getReferenceById(task.getId()));
        revision.setRevisionNumber(locked.stream().map(IngestionTaskRevision::getRevisionNumber).max(Integer::compareTo).orElse(0) + 1);
        revision.setState(REVISION_DRAFT);
        revision.setSourceKind(sourceKind);
        revision.setTaskSnapshot(snapshot);
        revision.setEffectiveConfig(effectiveConfig);
        revision.setEffectiveConfigChecksum(checksum(effectiveConfig));
        revision.setDefaultPolicyVersion(policy.getVersion());
        revision.setDefaultPolicyChecksum(policy.getChecksum());
        revision.setClassificationSeal(
            task.getClassificationSeal() == null || task.getClassificationSeal().isNull()
                ? null
                : sanitize(task.getClassificationSeal())
        );
        revision.setFieldClassifications(snapshot.get("fieldClassifications"));
        captureRuntimeSnapshot(revision, task);
        revision.setQualityPolicyRef(resolvedQualityPolicyRef);
        revision.setTargetDatasetId(task.getTargetDatasetId());
        revision.setCreatedBy(currentOperator(task));
        revision.setCreatedAt(Instant.now());
        return revisionRepository.save(revision);
    }

    public IngestionTaskRevision activateDraftRevision(Long taskId) {
        if (taskId == null) {
            throw new IllegalArgumentException("Task id is required");
        }
        List<IngestionTaskRevision> locked = revisionRepository.findAllByTaskIdForUpdate(taskId);
        IngestionTaskRevision draft = locked.stream()
            .filter(revision -> REVISION_DRAFT.equals(revision.getState()))
            .max(Comparator.comparing(IngestionTaskRevision::getRevisionNumber))
            .orElseThrow(() -> new IllegalStateException("Task has no draft revision to admit: " + taskId));
        List<IngestionTaskRevision> superseded = new ArrayList<>();
        for (IngestionTaskRevision revision : locked) {
            if (REVISION_ACTIVE.equals(revision.getState()) && !revision.getId().equals(draft.getId())) {
                revision.setState(REVISION_SUPERSEDED);
                superseded.add(revision);
            }
        }
        // Flush the old ACTIVE state first. Otherwise PostgreSQL may evaluate the
        // partial unique index before Hibernate updates the previous active row.
        if (!superseded.isEmpty()) {
            revisionRepository.saveAll(superseded);
            revisionRepository.flush();
        }
        draft.setState(REVISION_ACTIVE);
        draft.setActivatedBy(SecurityUtils.getCurrentUserLogin().orElse("system"));
        draft.setActivatedAt(Instant.now());
        return revisionRepository.save(draft);
    }

    /**
     * Seals and activates a new task revision when a model-bound destination automatically follows a newer verified
     * physical build on execution start, preserving any existing DAG paths, scheduling metadata, and unsubmitted drafts.
     */
    public IngestionTaskRevision recordAutoFollowedModelTargetRevision(IngestionTask task) {
        if (task == null || task.getId() == null) {
            throw new IllegalArgumentException("Persisted ingestion task is required");
        }
        List<IngestionTaskRevision> locked = revisionRepository.findAllByTaskIdForUpdate(task.getId());
        IngestionTaskRevision previousActive = locked.stream()
            .filter(item -> REVISION_ACTIVE.equals(item.getState()))
            .max(Comparator.comparing(IngestionTaskRevision::getRevisionNumber))
            .orElse(null);
        IngestionTaskRevision latestAny = locked.stream()
            .max(Comparator.comparing(IngestionTaskRevision::getRevisionNumber))
            .orElse(null);
        List<IngestionTaskRevision> superseded = new ArrayList<>();
        for (IngestionTaskRevision existing : locked) {
            if (REVISION_ACTIVE.equals(existing.getState())) {
                existing.setState(REVISION_SUPERSEDED);
                superseded.add(existing);
            }
        }
        if (!superseded.isEmpty()) {
            revisionRepository.saveAll(superseded);
            revisionRepository.flush();
        }

        IngestionAccessDefaultPolicy policy = loadActivePolicy();
        String sourceKind = resolveSourceKind(task.getSourceType(), task.getSourceConfig());
        JsonNode snapshot = buildTaskSnapshot(task, sourceKind);
        String resolvedQualityPolicyRef = resolveQualityPolicyRef(
            null,
            previousActive != null ? previousActive : latestAny,
            true
        );
        JsonNode effectiveConfig = withQualityPolicyRef(
            buildEffectiveConfig(policy.getDefaults(), sourceKind, snapshot),
            resolvedQualityPolicyRef
        );

        IngestionTaskRevision revision = new IngestionTaskRevision();
        revision.setTask(taskRepository.getReferenceById(task.getId()));
        revision.setRevisionNumber(locked.stream().map(IngestionTaskRevision::getRevisionNumber).max(Integer::compareTo).orElse(0) + 1);
        revision.setState(REVISION_ACTIVE);
        revision.setSourceKind(sourceKind);
        revision.setTaskSnapshot(snapshot);
        revision.setEffectiveConfig(effectiveConfig);
        revision.setEffectiveConfigChecksum(checksum(effectiveConfig));
        revision.setDefaultPolicyVersion(policy.getVersion());
        revision.setDefaultPolicyChecksum(policy.getChecksum());
        revision.setClassificationSeal(
            task.getClassificationSeal() == null || task.getClassificationSeal().isNull()
                ? null
                : sanitize(task.getClassificationSeal())
        );
        revision.setFieldClassifications(snapshot.get("fieldClassifications"));
        captureRuntimeSnapshot(revision, task);
        revision.setQualityPolicyRef(resolvedQualityPolicyRef);
        revision.setTargetDatasetId(task.getTargetDatasetId());
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        Instant now = Instant.now();
        revision.setCreatedBy(actor);
        revision.setCreatedAt(now);
        revision.setActivatedBy(actor);
        revision.setActivatedAt(now);
        if (previousActive != null) {
            revision.setStagedDagPath(previousActive.getStagedDagPath());
            revision.setPublishedDagPath(previousActive.getPublishedDagPath());
            revision.setPreviousAirflowDagId(previousActive.getPreviousAirflowDagId());
            revision.setRuntimeDispatchVersion(previousActive.getRuntimeDispatchVersion());
            if (StringUtils.hasText(previousActive.getPublishedDagPath())) {
                revision.setDagDeploymentStatus(DAG_DEPLOYMENT_RESTAGE_REQUIRED);
                revision.setDagDeploymentUpdatedAt(now);
            }
        }
        return revisionRepository.save(revision);
    }

    public IngestionTaskRevision bindActiveRevision(IngestionExecution execution, IngestionTask task) {
        IngestionTaskRevision revision = requireActiveRevision(task);
        execution.setTaskRevisionId(revision.getId());
        execution.setRevisionNumber(revision.getRevisionNumber());
        execution.setEffectiveConfigChecksum(revision.getEffectiveConfigChecksum());
        execution.setQualityPolicyRef(revision.getQualityPolicyRef());
        execution.setTargetDatasetId(resolveRevisionTargetDatasetId(revision));
        return revision;
    }

    public IngestionTaskRevision bindExactRevision(
        IngestionExecution execution,
        IngestionTask task,
        Long revisionId,
        String expectedChecksum
    ) {
        if (execution == null || task == null || task.getId() == null || revisionId == null || !StringUtils.hasText(expectedChecksum)) {
            throw new IllegalArgumentException("Exact execution revision id and checksum are required");
        }
        IngestionTaskRevision revision = revisionRepository.findById(revisionId)
            .orElseThrow(() -> new IllegalStateException("Execution revision not found: " + revisionId));
        if (revision.getTask() == null || !task.getId().equals(revision.getTask().getId())) {
            throw new IllegalStateException("Execution revision does not belong to task: " + task.getId());
        }
        if (!expectedChecksum.equals(revision.getEffectiveConfigChecksum())) {
            throw new IllegalStateException("Execution revision checksum mismatch: " + revisionId);
        }
        if (REVISION_LEGACY_UNSEALED.equals(revision.getState())
            || revision.getRuntimeSnapshot() == null
            || revision.getRuntimeSnapshotIv() == null
            || !StringUtils.hasText(revision.getRuntimeSnapshotKeyVersion())) {
            throw new IllegalStateException("Execution revision is not formally sealed: " + revisionId);
        }
        execution.setTaskRevisionId(revision.getId());
        execution.setRevisionNumber(revision.getRevisionNumber());
        execution.setEffectiveConfigChecksum(revision.getEffectiveConfigChecksum());
        execution.setQualityPolicyRef(revision.getQualityPolicyRef());
        execution.setTargetDatasetId(resolveRevisionTargetDatasetId(revision));
        return revision;
    }

    public IngestionTaskRevision markDraftDagStaged(
        Long revisionId,
        String stagedDagPath,
        String publishedDagPath,
        String previousAirflowDagId
    ) {
        IngestionTaskRevision revision = requireRevision(revisionId);
        if (!REVISION_DRAFT.equals(revision.getState())) {
            throw new IllegalStateException("Only a draft revision can stage a DAG: " + revisionId);
        }
        revision.setStagedDagPath(stagedDagPath);
        revision.setPublishedDagPath(publishedDagPath);
        revision.setRuntimeDispatchVersion(1);
        revision.setPreviousAirflowDagId(previousAirflowDagId);
        revision.setDagDeploymentStatus(DAG_DEPLOYMENT_STAGED);
        revision.setDagDeploymentError(null);
        revision.setDagDeploymentUpdatedAt(Instant.now());
        return revisionRepository.save(revision);
    }

    public IngestionTaskRevision markDagDeployment(Long revisionId, String status, String error) {
        IngestionTaskRevision revision = requireRevision(revisionId);
        revision.setDagDeploymentStatus(status);
        revision.setDagDeploymentError(error);
        revision.setDagDeploymentUpdatedAt(Instant.now());
        return revisionRepository.save(revision);
    }

    @Transactional(readOnly = true)
    public IngestionTaskRevision getRevision(Long revisionId) {
        return requireRevision(revisionId);
    }

    @Transactional(readOnly = true)
    public List<IngestionTaskRevision> findTaskRevisionEntities(Long taskId) {
        return revisionRepository.findAllByTaskIdOrderByRevisionNumberDesc(taskId);
    }

    @Transactional(readOnly = true)
    public List<IngestionTaskRevision> findDagDeploymentsNeedingReconciliation() {
        return revisionRepository.findTop50ByDagDeploymentStatusInOrderByDagDeploymentUpdatedAtAsc(
            List.of(
                DAG_DEPLOYMENT_STAGED,
                DAG_DEPLOYMENT_RESTAGE_REQUIRED,
                DAG_DEPLOYMENT_RECONCILIATION_REQUIRED
            )
        );
    }

    @Transactional(readOnly = true)
    public java.util.Optional<IngestionTaskRevision> findLatestDraftRevision(Long taskId) {
        if (taskId == null) {
            return java.util.Optional.empty();
        }
        return revisionRepository.findFirstByTaskIdAndStateOrderByRevisionNumberDesc(taskId, REVISION_DRAFT);
    }

    @Transactional(readOnly = true)
    public IngestionTask materializeLatestDraft(IngestionTask activeTask) {
        if (activeTask == null || activeTask.getId() == null) {
            throw new IllegalArgumentException("Persisted ingestion task is required");
        }
        IngestionTaskRevision draft = findLatestDraftRevision(activeTask.getId())
            .orElseThrow(() -> new IllegalStateException("Task has no draft revision: " + activeTask.getId()));
        return materializeRuntimeTask(activeTask, draft);
    }

    /**
     * Rehydrates the exact plan bound to an execution. The compatibility task row
     * is used only for identity/audit fields; executable configuration comes from
     * the immutable revision selected when the execution was created.
     */
    @Transactional(readOnly = true)
    public IngestionTask materializeExecutionTask(IngestionTask persistedTask, Long revisionId) {
        if (persistedTask == null || persistedTask.getId() == null) {
            throw new IllegalArgumentException("Persisted ingestion task is required");
        }
        if (revisionId == null) {
            return copyTask(persistedTask);
        }
        IngestionTaskRevision revision = revisionRepository.findById(revisionId)
            .orElseThrow(() -> new IllegalStateException("Execution revision not found: " + revisionId));
        if (revision.getTask() == null || !persistedTask.getId().equals(revision.getTask().getId())) {
            throw new IllegalStateException("Execution revision does not belong to task: " + persistedTask.getId());
        }
        if (REVISION_LEGACY_UNSEALED.equals(revision.getState())
            || revision.getRuntimeSnapshot() == null
            || revision.getRuntimeSnapshotIv() == null) {
            throw new IllegalStateException("Execution revision is not formally sealed: " + revisionId);
        }
        return materializeRuntimeTask(persistedTask, revision);
    }

    /** Stores admission-generated, revision-scoped runtime artifact references before activation. */
    public IngestionTaskRevision refreshDraftRuntimeSnapshot(Long taskId, IngestionTask admittedPlan) {
        if (taskId == null || admittedPlan == null || !taskId.equals(admittedPlan.getId())) {
            throw new IllegalArgumentException("Draft task and admitted plan identity must match");
        }
        IngestionTaskRevision draft = revisionRepository.findAllByTaskIdForUpdate(taskId).stream()
            .filter(revision -> REVISION_DRAFT.equals(revision.getState()))
            .max(Comparator.comparing(IngestionTaskRevision::getRevisionNumber))
            .orElseThrow(() -> new IllegalStateException("Task has no draft revision: " + taskId));
        String sourceKind = StringUtils.hasText(draft.getSourceKind())
            ? draft.getSourceKind()
            : resolveSourceKind(admittedPlan.getSourceType(), admittedPlan.getSourceConfig());
        JsonNode taskSnapshot = buildTaskSnapshot(admittedPlan, sourceKind);
        ObjectNode effectiveConfig = objectMapper.createObjectNode();
        JsonNode existingDefaults = draft.getEffectiveConfig() == null
            ? objectMapper.createObjectNode()
            : draft.getEffectiveConfig().path("defaults");
        effectiveConfig.put("planSchemaVersion", "ingestion-plan-v1");
        effectiveConfig.set("defaults", sanitize(existingDefaults));
        effectiveConfig.set("task", canonicalPlanSnapshot(taskSnapshot));
        if (StringUtils.hasText(draft.getQualityPolicyRef())) {
            effectiveConfig.put("qualityPolicyRef", draft.getQualityPolicyRef());
        } else {
            effectiveConfig.putNull("qualityPolicyRef");
        }
        JsonNode canonicalEffectiveConfig = canonicalize(effectiveConfig);

        draft.setSourceKind(sourceKind);
        draft.setTaskSnapshot(taskSnapshot);
        draft.setTargetDatasetId(admittedPlan.getTargetDatasetId());
        draft.setEffectiveConfig(canonicalEffectiveConfig);
        draft.setEffectiveConfigChecksum(checksum(canonicalEffectiveConfig));
        draft.setClassificationSeal(
            admittedPlan.getClassificationSeal() == null || admittedPlan.getClassificationSeal().isNull()
                ? null
                : sanitize(admittedPlan.getClassificationSeal())
        );
        draft.setFieldClassifications(taskSnapshot.get("fieldClassifications"));
        captureRuntimeSnapshot(draft, admittedPlan);
        return revisionRepository.save(draft);
    }

    @Transactional(readOnly = true)
    public List<IngestionTaskRevisionDTO> getTaskRevisions(Long taskId) {
        requireTask(taskId);
        return revisionRepository.findAllByTaskIdOrderByRevisionNumberDesc(taskId).stream().map(this::toRevisionDto).toList();
    }

    @Transactional(readOnly = true)
    public IngestionEffectiveConfigDTO getEffectiveConfig(Long taskId) {
        IngestionTask task = requireTask(taskId);
        IngestionTaskRevision revision = findDetailRevisionOptional(taskId, task.getStatus())
            .orElseThrow(() -> new IllegalStateException("Task has no access revision: " + taskId));
        return toEffectiveConfigDto(taskId, revision);
    }

    @Transactional(readOnly = true)
    public java.util.Optional<UUID> findQualityDatasetId(Long taskId, String taskStatus) {
        return findDetailRevisionOptional(taskId, taskStatus)
            .map(IngestionTaskRevision::getQualityPolicyRef)
            .filter(StringUtils::hasText)
            .map(IngestionAccessContractService::parseQualityDatasetRef);
    }

    public static UUID parseQualityDatasetRef(String qualityPolicyRef) {
        if (!StringUtils.hasText(qualityPolicyRef) || !qualityPolicyRef.trim().startsWith("dataset:")) {
            throw new IllegalArgumentException("qualityPolicyRef must use dataset:<uuid> and reference official quality bindings");
        }
        String value = qualityPolicyRef.trim().substring("dataset:".length()).trim();
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("qualityPolicyRef contains an invalid dataset UUID", ex);
        }
    }

    @Transactional(readOnly = true)
    public IngestionTaskDTO enrichTaskDto(IngestionTaskDTO dto) {
        if (dto == null || dto.getId() == null) {
            return dto;
        }
        findDetailRevisionOptional(dto.getId(), dto.getStatus()).ifPresent(revision -> {
            applyTaskSnapshot(dto, revision);
            applyRevision(dto, revision);
        });
        return dto;
    }

    /**
     * Projects one explicit immutable revision state. The orchestration page uses
     * this for ACTIVE topology so an unpublished draft can never masquerade as
     * the currently executable plan.
     */
    @Transactional(readOnly = true)
    public IngestionTaskDTO enrichTaskDtoForRevisionState(IngestionTaskDTO dto, String revisionState) {
        if (dto == null || dto.getId() == null) {
            return dto;
        }
        String state = StringUtils.hasText(revisionState)
            ? revisionState.trim().toUpperCase(Locale.ROOT)
            : REVISION_DRAFT;
        if (!REVISION_DRAFT.equals(state) && !REVISION_ACTIVE.equals(state)) {
            throw new IllegalArgumentException("Unsupported ingestion revision view: " + revisionState);
        }
        java.util.Optional<IngestionTaskRevision> revision = REVISION_ACTIVE.equals(state)
            ? revisionRepository.findFirstByTaskIdAndStateOrderByRevisionNumberDesc(dto.getId(), REVISION_ACTIVE)
            : findDetailRevisionOptional(dto.getId(), dto.getStatus());
        IngestionTaskRevision selected = revision.orElseThrow(
            () -> new IllegalStateException("Task has no " + state + " revision: " + dto.getId())
        );
        applyTaskSnapshot(dto, selected);
        applyRevision(dto, selected);
        return dto;
    }

    @Transactional(readOnly = true)
    public Optional<JsonNode> findBulkLoadRevisionAccess(Long taskId, Long revisionId) {
        return revisionRepository.findById(revisionId)
            .filter(revision -> isVisibleAdmittedRevision(taskId, revision))
            .map(this::bulkLoadRevisionAccess);
    }

    private static boolean isVisibleAdmittedRevision(Long taskId, IngestionTaskRevision revision) {
        IngestionTask task = revision.getTask();
        return task != null && taskId.equals(task.getId()) && !"deleted".equalsIgnoreCase(task.getStatus())
            && (SecurityUtils.hasGlobalDataVisibility() || SecurityUtils.getCurrentUserDepartment().filter(dept -> dept.equals(task.getOwnerDept())).isPresent())
            && (REVISION_ACTIVE.equals(revision.getState()) || REVISION_SUPERSEDED.equals(revision.getState()))
            && revision.getActivatedAt() != null && revision.getRuntimeSnapshot() != null && revision.getRuntimeSnapshotIv() != null
            && revision.getTaskSnapshot() != null && revision.getTaskSnapshot().isObject()
            && StringUtils.hasText(revision.getEffectiveConfigChecksum());
    }

    private JsonNode bulkLoadRevisionAccess(IngestionTaskRevision revision) {
        JsonNode snapshot = revision.getTaskSnapshot();
        ObjectNode result = objectMapper.createObjectNode().put("id", revision.getTask().getId())
            .put("revisionId", revision.getId()).put("revisionState", revision.getState())
            .put("effectiveConfigChecksum", revision.getEffectiveConfigChecksum());
        put(result, "ownerDept", revision.getTask().getOwnerDept());
        put(result, "sourceKind", revision.getSourceKind());
        putUuid(result, snapshot, "sourceDataSourceId");

        JsonNode source = snapshot.path("sourceConfig");
        ObjectNode sourceAccess = result.putObject("sourceConfig");
        for (String key : List.of("sourceDataSourceId", "dataSourceId")) putUuid(sourceAccess, source, key);
        putClassificationAccess(sourceAccess, source.path("classificationSeal"));
        putClassificationAccess(result, revision.getClassificationSeal());

        JsonNode destination = snapshot.path("destinationConfig");
        ObjectNode destinationAccess = result.putObject("destinationConfig");
        for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) putUuid(destinationAccess, destination, key);
        return result;
    }

    private void putUuid(ObjectNode access, JsonNode snapshot, String key) {
        UUID id = uuid(snapshot, key, null);
        if (id != null) access.put(key, id.toString());
    }

    private void putClassificationAccess(ObjectNode access, JsonNode seal) {
        if (seal == null || !seal.isObject()) return;
        ObjectNode levels = access.putObject("classificationSeal");
        for (String key : List.of("effectiveLevel", "sourceFloor", "fileFloor")) {
            String value = text(seal, key, null);
            if (StringUtils.hasText(value)) levels.put(key, SecurityLevelCatalog.requireDataLevel(value).code());
        }
    }

    @Transactional(readOnly = true)
    public List<IngestionTaskDTO> enrichTaskDtos(List<IngestionTaskDTO> dtos) {
        if (dtos == null || dtos.isEmpty()) {
            return dtos;
        }
        List<Long> taskIds = dtos.stream().map(IngestionTaskDTO::getId).filter(java.util.Objects::nonNull).distinct().toList();
        Map<Long, List<IngestionTaskRevision>> byTask = new HashMap<>();
        revisionRepository.findAllByTaskIdInOrderByTaskIdAscRevisionNumberDesc(taskIds)
            .forEach(revision -> byTask.computeIfAbsent(revision.getTask().getId(), ignored -> new ArrayList<>()).add(revision));
        for (IngestionTaskDTO dto : dtos) {
            List<IngestionTaskRevision> revisions = byTask.get(dto.getId());
            if (revisions == null || revisions.isEmpty()) {
                continue;
            }
            selectPreferred(revisions, dto.getStatus()).ifPresent(revision -> {
                // An ACTIVE row remains the canonical list item while it has a draft
                // edit. A genuinely draft task, however, must display its latest
                // snapshot instead of the stale compatibility row.
                if (!"active".equalsIgnoreCase(dto.getStatus())) {
                    applyTaskSnapshot(dto, revision);
                }
                applyRevision(dto, revision);
            });
        }
        return dtos;
    }

    public static String resolveSourceKind(String sourceType, JsonNode sourceConfig) {
        String normalized = sourceType == null ? "" : sourceType.trim().toLowerCase(Locale.ROOT);
        String readerType = sourceConfig == null ? "" : sourceConfig.path("readerType").asText("").trim().toLowerCase(Locale.ROOT);
        String value = normalized + " " + readerType;
        if (value.contains("http") || value.contains("api") || value.contains("rest")) {
            return "api";
        }
        if (
            value.contains("file") ||
            value.contains("excel") ||
            value.contains("csv") ||
            value.contains("txt") ||
            value.contains("jsonreader") ||
            value.contains("logreader") ||
            "json".equals(normalized) ||
            "log".equals(normalized) ||
            "json".equals(readerType) ||
            "log".equals(readerType)
        ) {
            return "file";
        }
        if (com.yuzhi.dts.ingestion.service.etl.mq.KafkaSourceConnector.isKafkaSourceType(normalized)
            || com.yuzhi.dts.ingestion.service.etl.mq.KafkaSourceConnector.isKafkaSourceType(readerType)) {
            return "kafka";
        }
        return "database";
    }

    @Transactional(readOnly = true)
    public IngestionTaskRevision requireActiveRevision(IngestionTask task) {
        if (task == null || task.getId() == null) {
            throw new IllegalArgumentException("Persisted ingestion task is required");
        }
        return revisionRepository.findFirstByTaskIdAndStateOrderByRevisionNumberDesc(task.getId(), REVISION_ACTIVE)
            .orElseThrow(() -> new IllegalStateException("INGESTION_ACTIVE_REVISION_REQUIRED：任务缺少已准入修订，请重新准入"));
    }

    private IngestionTask requireTask(Long taskId) {
        return taskRepository.findById(taskId).orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));
    }

    private IngestionTaskRevision requireRevision(Long revisionId) {
        if (revisionId == null) {
            throw new IllegalArgumentException("Revision id is required");
        }
        return revisionRepository.findById(revisionId)
            .orElseThrow(() -> new IllegalArgumentException("Revision not found: " + revisionId));
    }

    private java.util.Optional<IngestionTaskRevision> findDetailRevisionOptional(Long taskId, String taskStatus) {
        java.util.Optional<IngestionTaskRevision> draft = revisionRepository.findFirstByTaskIdAndStateOrderByRevisionNumberDesc(
            taskId,
            REVISION_DRAFT
        );
        return draft.isPresent() ? draft : findPreferredRevisionOptional(taskId, taskStatus);
    }

    private java.util.Optional<IngestionTaskRevision> findPreferredRevisionOptional(Long taskId, String taskStatus) {
        if ("active".equalsIgnoreCase(taskStatus)) {
            java.util.Optional<IngestionTaskRevision> active = revisionRepository.findFirstByTaskIdAndStateOrderByRevisionNumberDesc(
                taskId,
                REVISION_ACTIVE
            );
            if (active.isPresent()) {
                return active;
            }
        }
        java.util.Optional<IngestionTaskRevision> draft = revisionRepository.findFirstByTaskIdAndStateOrderByRevisionNumberDesc(
            taskId,
            REVISION_DRAFT
        );
        return draft.isPresent() ? draft : revisionRepository.findFirstByTaskIdOrderByRevisionNumberDesc(taskId);
    }

    private java.util.Optional<IngestionTaskRevision> selectPreferred(List<IngestionTaskRevision> revisions, String taskStatus) {
        if ("active".equalsIgnoreCase(taskStatus)) {
            java.util.Optional<IngestionTaskRevision> active = revisions.stream()
                .filter(revision -> REVISION_ACTIVE.equals(revision.getState()))
                .max(Comparator.comparing(IngestionTaskRevision::getRevisionNumber));
            if (active.isPresent()) {
                return active;
            }
        }
        java.util.Optional<IngestionTaskRevision> draft = revisions.stream()
            .filter(revision -> REVISION_DRAFT.equals(revision.getState()))
            .max(Comparator.comparing(IngestionTaskRevision::getRevisionNumber));
        return draft.isPresent() ? draft : revisions.stream().max(Comparator.comparing(IngestionTaskRevision::getRevisionNumber));
    }

    private IngestionAccessDefaultPolicy loadActivePolicy() {
        return policyRepository.findFirstByPolicyKeyAndStatusOrderByVersionDesc(GLOBAL_POLICY_KEY, POLICY_ACTIVE)
            .orElseThrow(() -> new IllegalStateException("Active GLOBAL ingestion access default policy is not configured"));
    }

    private JsonNode buildTaskSnapshot(IngestionTask task, String sourceKind) {
        ObjectNode snapshot = objectMapper.createObjectNode();
        put(snapshot, "name", task.getName());
        put(snapshot, "description", task.getDescription());
        put(snapshot, "sourceKind", sourceKind);
        put(snapshot, "sourceType", task.getSourceType());
        put(snapshot, "sourceDataSourceId", task.getSourceDataSourceId() == null ? null : task.getSourceDataSourceId().toString());
        set(snapshot, "sourceConfig", task.getSourceConfig());
        put(snapshot, "destinationType", task.getDestinationType());
        set(snapshot, "destinationConfig", task.getDestinationConfig());
        put(snapshot, "targetDatasetId", task.getTargetDatasetId() == null ? null : task.getTargetDatasetId().toString());
        put(snapshot, "syncMode", task.getSyncMode());
        put(snapshot, "syncSchedule", task.getSyncSchedule());
        set(snapshot, "tableMapping", task.getTableMapping());
        set(snapshot, "syncConfig", task.getSyncConfig());
        set(snapshot, "graphDsl", task.getGraphDsl());
        set(snapshot, "classificationSeal", task.getClassificationSeal());
        set(snapshot, "fieldClassifications", task.getFieldClassifications());
        set(snapshot, "addaxConfig", task.getAddaxConfig());
        snapshot.put("airflowEnabled", Boolean.TRUE.equals(task.getAirflowEnabled()));
        snapshot.put("qualityPreCheckEnabled", Boolean.TRUE.equals(task.getQualityPreCheckEnabled()));
        put(snapshot, "stagingTableName", task.getStagingTableName());
        put(snapshot, "preCheckStatus", task.getPreCheckStatus());
        return sanitize(snapshot);
    }

    private void captureRuntimeSnapshot(IngestionTaskRevision revision, IngestionTask task) {
        try {
            byte[] plain = objectMapper.writeValueAsBytes(buildRuntimeTaskSnapshot(task));
            byte[] iv = cryptoService.randomIv();
            revision.setRuntimeSnapshot(cryptoService.encryptStrict(plain, iv));
            revision.setRuntimeSnapshotIv(iv);
            revision.setRuntimeSnapshotKeyVersion(cryptoService.currentKeyVersion());
        } catch (JsonProcessingException | GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to encrypt ingestion task revision runtime snapshot", ex);
        }
    }

    private ObjectNode buildRuntimeTaskSnapshot(IngestionTask task) {
        ObjectNode snapshot = objectMapper.createObjectNode();
        put(snapshot, "name", task.getName());
        put(snapshot, "description", task.getDescription());
        put(snapshot, "sourceType", task.getSourceType());
        put(snapshot, "sourceDataSourceId", task.getSourceDataSourceId() == null ? null : task.getSourceDataSourceId().toString());
        setRaw(snapshot, "sourceConfig", task.getSourceConfig());
        put(snapshot, "destinationType", task.getDestinationType());
        setRaw(snapshot, "destinationConfig", task.getDestinationConfig());
        put(snapshot, "targetDatasetId", task.getTargetDatasetId() == null ? null : task.getTargetDatasetId().toString());
        put(snapshot, "syncMode", task.getSyncMode());
        put(snapshot, "syncSchedule", task.getSyncSchedule());
        setRaw(snapshot, "tableMapping", task.getTableMapping());
        setRaw(snapshot, "syncConfig", task.getSyncConfig());
        setRaw(snapshot, "graphDsl", task.getGraphDsl());
        setRaw(snapshot, "classificationSeal", task.getClassificationSeal());
        setRaw(snapshot, "fieldClassifications", task.getFieldClassifications());
        setRaw(snapshot, "addaxConfig", task.getAddaxConfig());
        put(snapshot, "addaxJobPath", task.getAddaxJobPath());
        if (task.getAirflowEnabled() != null) {
            snapshot.put("airflowEnabled", task.getAirflowEnabled());
        }
        put(snapshot, "status", task.getStatus());
        put(snapshot, "airflowDagId", task.getAirflowDagId());
        if (task.getQualityPreCheckEnabled() != null) {
            snapshot.put("qualityPreCheckEnabled", task.getQualityPreCheckEnabled());
        }
        put(snapshot, "stagingTableName", task.getStagingTableName());
        put(snapshot, "preCheckStatus", task.getPreCheckStatus());
        return snapshot;
    }

    private IngestionTask materializeRuntimeTask(IngestionTask persistedTask, IngestionTaskRevision revision) {
        if (revision.getRuntimeSnapshot() == null || revision.getRuntimeSnapshotIv() == null) {
            // Liquibase cannot encrypt historical rows because the application key is not
            // available inside SQL. A migrated draft still matches the persisted task row.
            return copyTask(persistedTask);
        }
        try {
            byte[] plain = cryptoService.decryptStrict(revision.getRuntimeSnapshot(), revision.getRuntimeSnapshotIv());
            JsonNode snapshot = objectMapper.readTree(plain);
            if (snapshot == null || !snapshot.isObject()) {
                throw new IllegalStateException("Ingestion task revision runtime snapshot is invalid");
            }
            return taskFromSnapshot(persistedTask, snapshot, revision);
        } catch (IOException | GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to decrypt ingestion task revision runtime snapshot", ex);
        }
    }

    private IngestionTask taskFromSnapshot(IngestionTask persistedTask, JsonNode snapshot, IngestionTaskRevision revision) {
        IngestionTask task = new IngestionTask();
        task.setId(persistedTask.getId());
        task.setName(text(snapshot, "name", persistedTask.getName()));
        task.setDescription(text(snapshot, "description", persistedTask.getDescription()));
        task.setSourceType(text(snapshot, "sourceType", persistedTask.getSourceType()));
        task.setSourceDataSourceId(uuid(snapshot, "sourceDataSourceId", persistedTask.getSourceDataSourceId()));
        task.setSourceConfig(json(snapshot, "sourceConfig", persistedTask.getSourceConfig()));
        task.setDestinationType(text(snapshot, "destinationType", persistedTask.getDestinationType()));
        task.setDestinationConfig(json(snapshot, "destinationConfig", persistedTask.getDestinationConfig()));
        task.setTargetDatasetId(
            uuid(snapshot, "targetDatasetId", resolveRevisionTargetDatasetId(revision))
        );
        task.setSyncMode(text(snapshot, "syncMode", persistedTask.getSyncMode()));
        task.setSyncSchedule(text(snapshot, "syncSchedule", persistedTask.getSyncSchedule()));
        task.setTableMapping(json(snapshot, "tableMapping", persistedTask.getTableMapping()));
        task.setSyncConfig(json(snapshot, "syncConfig", persistedTask.getSyncConfig()));
        task.setGraphDsl(json(snapshot, "graphDsl", persistedTask.getGraphDsl()));
        task.setClassificationSeal(json(snapshot, "classificationSeal", revision.getClassificationSeal()));
        task.setFieldClassifications(json(snapshot, "fieldClassifications", revision.getFieldClassifications()));
        task.setAddaxConfig(json(snapshot, "addaxConfig", persistedTask.getAddaxConfig()));
        task.setAddaxJobPath(text(snapshot, "addaxJobPath", persistedTask.getAddaxJobPath()));
        task.setAirflowEnabled(bool(snapshot, "airflowEnabled", persistedTask.getAirflowEnabled()));
        task.setAirflowDagId(text(snapshot, "airflowDagId", persistedTask.getAirflowDagId()));
        task.setStatus(REVISION_DRAFT.equals(revision.getState()) ? "draft" : "active");
        task.setQualityPreCheckEnabled(bool(snapshot, "qualityPreCheckEnabled", persistedTask.getQualityPreCheckEnabled()));
        task.setStagingTableName(text(snapshot, "stagingTableName", persistedTask.getStagingTableName()));
        task.setPreCheckStatus(text(snapshot, "preCheckStatus", persistedTask.getPreCheckStatus()));
        return task;
    }

    private IngestionTask copyTask(IngestionTask source) {
        return taskFromSnapshot(source, buildRuntimeTaskSnapshot(source), newLegacyRevision(source));
    }

    private IngestionTaskRevision newLegacyRevision(IngestionTask task) {
        IngestionTaskRevision revision = new IngestionTaskRevision();
        revision.setState("draft".equalsIgnoreCase(task.getStatus()) ? REVISION_DRAFT : REVISION_ACTIVE);
        revision.setClassificationSeal(task.getClassificationSeal());
        revision.setFieldClassifications(task.getFieldClassifications());
        revision.setTargetDatasetId(task.getTargetDatasetId());
        return revision;
    }

    private JsonNode buildEffectiveConfig(JsonNode policyDefaults, String sourceKind, JsonNode snapshot) {
        ObjectNode selectedDefaults = objectMapper.createObjectNode();
        if (policyDefaults != null && policyDefaults.isObject()) {
            merge(selectedDefaults, policyDefaults.path("common"));
            merge(selectedDefaults, policyDefaults.path(sourceKind));
        }
        ObjectNode effective = objectMapper.createObjectNode();
        effective.put("planSchemaVersion", "ingestion-plan-v1");
        effective.set("defaults", sanitize(selectedDefaults));
        effective.set("task", canonicalPlanSnapshot(snapshot));
        return canonicalize(effective);
    }

    private JsonNode canonicalPlanSnapshot(JsonNode snapshot) {
        if (snapshot == null || !snapshot.isObject()) {
            return objectMapper.createObjectNode();
        }
        ObjectNode plan = ((ObjectNode) sanitize(snapshot)).deepCopy();
        // graphDsl is retained only for legacy export. It has no executor or
        // admission semantics and therefore must not alter plan identity.
        plan.remove("graphDsl");
        return canonicalize(plan);
    }

    private JsonNode withQualityPolicyRef(JsonNode effectiveConfig, String qualityPolicyRef) {
        ObjectNode result = effectiveConfig != null && effectiveConfig.isObject()
            ? ((ObjectNode) effectiveConfig).deepCopy()
            : objectMapper.createObjectNode();
        if (StringUtils.hasText(qualityPolicyRef)) {
            result.put("qualityPolicyRef", qualityPolicyRef);
        } else {
            result.putNull("qualityPolicyRef");
        }
        return canonicalize(result);
    }

    private void merge(ObjectNode target, JsonNode overlay) {
        if (overlay == null || !overlay.isObject()) {
            return;
        }
        overlay.fields().forEachRemaining(entry -> {
            JsonNode current = target.get(entry.getKey());
            if (current != null && current.isObject() && entry.getValue().isObject()) {
                merge((ObjectNode) current, entry.getValue());
            } else {
                target.set(entry.getKey(), entry.getValue().deepCopy());
            }
        });
    }

    private JsonNode sanitize(JsonNode node) {
        return IngestionSensitiveConfigSupport.sanitize(node);
    }

    private JsonNode canonicalize(JsonNode node) {
        if (node == null || node.isNull()) {
            return objectMapper.nullNode();
        }
        if (node.isObject()) {
            ObjectNode sorted = objectMapper.createObjectNode();
            Map<String, JsonNode> fields = new java.util.TreeMap<>();
            node.fields().forEachRemaining(entry -> fields.put(entry.getKey(), entry.getValue()));
            fields.forEach((key, value) -> sorted.set(key, canonicalize(value)));
            return sorted;
        }
        if (node.isArray()) {
            ArrayNode array = objectMapper.createArrayNode();
            node.forEach(item -> array.add(canonicalize(item)));
            return array;
        }
        return node.deepCopy();
    }

    private String checksum(JsonNode value) {
        try {
            byte[] serialized = objectMapper.writeValueAsBytes(canonicalize(value));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(serialized));
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Failed to calculate ingestion access config checksum", ex);
        }
    }

    private String resolveQualityPolicyRef(
        String requested,
        IngestionTaskRevision previous,
        boolean inheritPreviousQualityPolicyRef
    ) {
        if (StringUtils.hasText(requested)) {
            String trimmed = requested.trim();
            if (trimmed.length() > 200) {
                throw new IllegalArgumentException("qualityPolicyRef exceeds 200 characters");
            }
            parseQualityDatasetRef(trimmed);
            return trimmed;
        }
        return previous == null || !inheritPreviousQualityPolicyRef ? null : previous.getQualityPolicyRef();
    }

    private UUID resolveRevisionTargetDatasetId(IngestionTaskRevision revision) {
        JsonNode snapshot = revision.getTaskSnapshot();
        // Full task snapshots record the explicit destination; older revision columns could be copied from qualityPolicyRef.
        UUID fallback = snapshot != null && snapshot.has("sourceKind") ? null : revision.getTargetDatasetId();
        return uuid(snapshot, "targetDatasetId", fallback);
    }

    private String currentOperator(IngestionTask task) {
        return SecurityUtils.getCurrentUserLogin()
            .filter(StringUtils::hasText)
            .orElseGet(() -> StringUtils.hasText(task.getLastModifiedBy()) ? task.getLastModifiedBy() : "system");
    }

    private IngestionAccessDefaultPolicyDTO toPolicyDto(IngestionAccessDefaultPolicy policy) {
        return new IngestionAccessDefaultPolicyDTO(
            policy.getPolicyKey(),
            policy.getVersion(),
            policy.getStatus(),
            sanitize(policy.getDefaults()),
            policy.getChecksum(),
            policy.getActivatedAt()
        );
    }

    private IngestionTaskRevisionDTO toRevisionDto(IngestionTaskRevision revision) {
        return new IngestionTaskRevisionDTO(
            revision.getRevisionNumber(),
            revision.getState(),
            revision.getSourceKind(),
            revision.getEffectiveConfigChecksum(),
            revision.getDefaultPolicyVersion(),
            revision.getDefaultPolicyChecksum(),
            revision.getQualityPolicyRef(),
            revision.getCreatedBy(),
            revision.getCreatedAt(),
            revision.getActivatedBy(),
            revision.getActivatedAt(),
            revision.getDagDeploymentStatus(),
            revision.getDagDeploymentError(),
            revision.getDagDeploymentUpdatedAt()
        );
    }

    private IngestionEffectiveConfigDTO toEffectiveConfigDto(Long taskId, IngestionTaskRevision revision) {
        return new IngestionEffectiveConfigDTO(
            taskId,
            revision.getRevisionNumber(),
            revision.getState(),
            revision.getSourceKind(),
            sanitize(revision.getEffectiveConfig()),
            revision.getEffectiveConfigChecksum(),
            revision.getDefaultPolicyVersion(),
            revision.getDefaultPolicyChecksum(),
            revision.getQualityPolicyRef()
        );
    }

    private void applyRevision(IngestionTaskDTO dto, IngestionTaskRevision revision) {
        dto.setRevisionId(revision.getId());
        dto.setRevisionNumber(revision.getRevisionNumber());
        dto.setRevisionState(revision.getState());
        dto.setEffectiveConfig(sanitize(revision.getEffectiveConfig()));
        dto.setEffectiveConfigChecksum(revision.getEffectiveConfigChecksum());
        dto.setDefaultPolicyVersion(revision.getDefaultPolicyVersion());
        dto.setDefaultPolicyChecksum(revision.getDefaultPolicyChecksum());
        dto.setQualityPolicyRef(revision.getQualityPolicyRef());
        dto.setTargetDatasetId(resolveRevisionTargetDatasetId(revision));
    }

    private void applyTaskSnapshot(IngestionTaskDTO dto, IngestionTaskRevision revision) {
        JsonNode snapshot = revision.getTaskSnapshot();
        if (snapshot == null || !snapshot.isObject()) {
            return;
        }
        dto.setName(text(snapshot, "name", dto.getName()));
        dto.setDescription(text(snapshot, "description", dto.getDescription()));
        dto.setSourceType(text(snapshot, "sourceType", dto.getSourceType()));
        dto.setSourceDataSourceId(uuid(snapshot, "sourceDataSourceId", dto.getSourceDataSourceId()));
        dto.setSourceConfig(json(snapshot, "sourceConfig", dto.getSourceConfig()));
        dto.setDestinationType(text(snapshot, "destinationType", dto.getDestinationType()));
        dto.setDestinationConfig(json(snapshot, "destinationConfig", dto.getDestinationConfig()));
        dto.setTargetDatasetId(uuid(snapshot, "targetDatasetId", dto.getTargetDatasetId()));
        dto.setSyncMode(text(snapshot, "syncMode", dto.getSyncMode()));
        dto.setSyncSchedule(text(snapshot, "syncSchedule", dto.getSyncSchedule()));
        dto.setTableMapping(json(snapshot, "tableMapping", dto.getTableMapping()));
        dto.setSyncConfig(json(snapshot, "syncConfig", dto.getSyncConfig()));
        dto.setGraphDsl(json(snapshot, "graphDsl", dto.getGraphDsl()));
        dto.setAddaxConfig(json(snapshot, "addaxConfig", dto.getAddaxConfig()));
        dto.setAirflowEnabled(bool(snapshot, "airflowEnabled", dto.getAirflowEnabled()));
        dto.setQualityPreCheckEnabled(bool(snapshot, "qualityPreCheckEnabled", dto.getQualityPreCheckEnabled()));
        dto.setStagingTableName(text(snapshot, "stagingTableName", dto.getStagingTableName()));
        dto.setPreCheckStatus(text(snapshot, "preCheckStatus", dto.getPreCheckStatus()));
        dto.setClassificationSeal(copy(revision.getClassificationSeal()));
        dto.setFieldClassifications(copy(revision.getFieldClassifications()));
    }

    private void put(ObjectNode target, String key, String value) {
        if (StringUtils.hasText(value)) {
            target.put(key, value);
        }
    }

    private void set(ObjectNode target, String key, JsonNode value) {
        if (value != null && !value.isNull()) {
            ObjectNode field = objectMapper.createObjectNode();
            field.set(key, value);
            JsonNode sanitized = sanitize(field).get(key);
            if (sanitized != null) {
                target.set(key, sanitized);
            }
        }
    }

    private void setRaw(ObjectNode target, String key, JsonNode value) {
        if (value != null && !value.isNull()) {
            target.set(key, value.deepCopy());
        }
    }

    private String text(JsonNode snapshot, String key, String fallback) {
        JsonNode value = snapshot == null ? null : snapshot.get(key);
        return value == null || value.isNull() ? fallback : value.asText();
    }

    private Boolean bool(JsonNode snapshot, String key, Boolean fallback) {
        JsonNode value = snapshot == null ? null : snapshot.get(key);
        if (value == null || value.isNull()) {
            return fallback;
        }
        return value.asBoolean();
    }

    private UUID uuid(JsonNode snapshot, String key, UUID fallback) {
        String value = text(snapshot, key, null);
        if (!StringUtils.hasText(value)) {
            return fallback;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Ingestion task revision contains an invalid " + key, ex);
        }
    }

    private JsonNode json(JsonNode snapshot, String key, JsonNode fallback) {
        JsonNode value = snapshot == null ? null : snapshot.get(key);
        return value == null || value.isNull() ? copy(fallback) : value.deepCopy();
    }

    private JsonNode copy(JsonNode value) {
        return value == null || value.isNull() ? null : value.deepCopy();
    }
}
