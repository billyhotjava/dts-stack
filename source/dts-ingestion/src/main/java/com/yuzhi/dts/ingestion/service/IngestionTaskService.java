package com.yuzhi.dts.ingestion.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.domain.IngestionTaskRevision;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.dto.IngestionIncrementalAuditDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionIncrementalAuditSummaryDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionGovernanceOverviewDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionExecutionObservabilityDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionIncrementalStateDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionTaskDTO;
import com.yuzhi.dts.ingestion.service.etl.AddaxJobService;
import com.yuzhi.dts.ingestion.service.etl.AirflowAdapter;
import com.yuzhi.dts.ingestion.service.etl.AirflowClient;
import com.yuzhi.dts.ingestion.service.etl.AirflowDagService;
import com.yuzhi.dts.ingestion.service.etl.DagPreheatService;
import com.yuzhi.dts.ingestion.service.etl.ExcelParseService;
import com.yuzhi.dts.ingestion.service.etl.CsvParseService;
import com.yuzhi.dts.ingestion.service.etl.FileLoadMode;
import com.yuzhi.dts.ingestion.service.etl.FileUploadService;
import com.yuzhi.dts.ingestion.service.etl.ResLandingService;
import com.yuzhi.dts.ingestion.service.etl.IncrementalReplayPolicy;
import com.yuzhi.dts.ingestion.service.etl.IncrementalSyncService;
import com.yuzhi.dts.ingestion.service.etl.ExecutionFailureClassifier;
import com.yuzhi.dts.ingestion.service.etl.IngestionExecutionLineageSnapshot;
import com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes;
import com.yuzhi.dts.ingestion.service.etl.api.ApiRequestReplayPolicy;
import com.yuzhi.dts.ingestion.service.etl.api.ApiSourceConfigNormalizer;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionResult;
import com.yuzhi.dts.ingestion.service.etl.rollback.RollbackRecoveryService;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnector;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorContext;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorRegistry;
import com.yuzhi.dts.ingestion.service.infra.InfraServiceSettingsRepository;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import com.yuzhi.dts.ingestion.service.mapper.IngestionExecutionMapper;
import com.yuzhi.dts.ingestion.service.mapper.IngestionTaskMapper;
import com.yuzhi.dts.ingestion.service.security.IngestionSensitiveConfigSupport;
import com.yuzhi.dts.common.audit.AuditStage;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.Executor;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 数据入湖任务服务
 * 提供任务的CRUD操作、执行和监控功能
 * 所有操作自动记录审计信息（通过AbstractAuditingEntity）
 */
@Service
@Transactional
public class IngestionTaskService {

    private static final Logger log = LoggerFactory.getLogger(IngestionTaskService.class);
    private static final ZoneId OBSERVABILITY_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter OBSERVABILITY_DAY_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final ZoneId GOVERNANCE_DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final List<String> IN_PROGRESS_STATUSES = List.of("running", "preparing", "queued", "cancel_requested");
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final String BULK_LOAD_MODE_PREFIX = "BULK_LOAD_";

    @Autowired
    private com.yuzhi.dts.ingestion.service.etl.AtomicModelRefreshService atomicModelRefresh;

    @Autowired
    private ResLandingService resLandingService;

    private final IngestionTaskRepository taskRepository;
    private final IngestionTaskRevisionRepository revisionRepository;
    private final IngestionExecutionRepository executionRepository;
    private final IngestionTaskMapper taskMapper;
    private final IngestionExecutionMapper executionMapper;
    private final AddaxJobService addaxJobService;
    private final AirflowAdapter airflowAdapter;
    private final AirflowClient airflowClient;
    private final AirflowDagService airflowDagService;
    private final com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver sourceResolver;
    private final com.yuzhi.dts.ingestion.service.etl.TargetTableProvisioner targetTableProvisioner;
    private final IncrementalSyncService incrementalSyncService;
    private final AuditService auditService;
    private final IngestionTaskChangeLogService changeLogService;
    private final ExcelParseService excelParseService;
    private final FileUploadService fileUploadService;
    private final CsvParseService csvParseService;
    private final com.yuzhi.dts.ingestion.service.etl.IngestionRetryService retryService;
    private final DagPreheatService dagPreheatService;
    private final PlatformInfraClient platformInfraClient;
    private final SourceConnectorRegistry sourceConnectorRegistry;
    private final ApiIngestionExecutor apiIngestionExecutor;
    private final IngestionClassificationSealGuard classificationSealGuard;
    private final EntityManager entityManager;
    private final TransactionTemplate txTemplate;
    private final Executor ingestionTaskExecutor;
    private IngestionAccessContractService accessContractService;
    private IngestionLineageDeliveryStore lineageDeliveryStore;
    private com.yuzhi.dts.ingestion.service.etl.ModelBindingRemovalPolicy modelBindingRemovalPolicy;
    private IngestionTaskSecretMigrationService secretMigrationService;
    private IngestionRequiresNewExecutor requiresNewExecutor;

    @Autowired
    private IngestionResourceAdmission resourceAdmission;

    @Autowired
    private com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver targetResolver;
    private long admissionAfterId;
    private long admissionThroughId;

    @Autowired
    private com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeArtifactService runtimeArtifacts;

    @Autowired
    private com.yuzhi.dts.ingestion.service.etl.FileExecutionSourceService fileExecutionSources;
    private RollbackRecoveryService rollbackRecoveryService;
    private JdbcMetadataService jdbcMetadataService;
    private com.yuzhi.dts.ingestion.service.etl.ManagedFileLandingGuard managedFileLandingGuard;
    private com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter odsTableWriter;
    private com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService kafkaIngestionService;

    @Autowired
    void setLineageDeliveryStore(IngestionLineageDeliveryStore lineageDeliveryStore) {
        this.lineageDeliveryStore = lineageDeliveryStore;
    }

    public IngestionTaskService(
        IngestionTaskRepository taskRepository,
        IngestionTaskRevisionRepository revisionRepository,
        IngestionExecutionRepository executionRepository,
        IngestionTaskMapper taskMapper,
        IngestionExecutionMapper executionMapper,
        AddaxJobService addaxJobService,
        AirflowAdapter airflowAdapter,
        AirflowClient airflowClient,
        AirflowDagService airflowDagService,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver sourceResolver,
        com.yuzhi.dts.ingestion.service.etl.TargetTableProvisioner targetTableProvisioner,
        IncrementalSyncService incrementalSyncService,
        AuditService auditService,
        IngestionTaskChangeLogService changeLogService,
        ExcelParseService excelParseService,
        FileUploadService fileUploadService,
        CsvParseService csvParseService,
        @org.springframework.context.annotation.Lazy com.yuzhi.dts.ingestion.service.etl.IngestionRetryService retryService,
        DagPreheatService dagPreheatService,
        PlatformInfraClient platformInfraClient,
        SourceConnectorRegistry sourceConnectorRegistry,
        ApiIngestionExecutor apiIngestionExecutor,
        IngestionClassificationSealGuard classificationSealGuard,
        EntityManager entityManager,
        PlatformTransactionManager transactionManager,
        @org.springframework.beans.factory.annotation.Qualifier("ingestionTaskExecutor") Executor ingestionTaskExecutor
    ) {
        this.taskRepository = taskRepository;
        this.revisionRepository = revisionRepository;
        this.executionRepository = executionRepository;
        this.taskMapper = taskMapper;
        this.executionMapper = executionMapper;
        this.addaxJobService = addaxJobService;
        this.airflowAdapter = airflowAdapter;
        this.airflowClient = airflowClient;
        this.airflowDagService = airflowDagService;
        this.sourceResolver = sourceResolver;
        this.targetTableProvisioner = targetTableProvisioner;
        this.incrementalSyncService = incrementalSyncService;
        this.auditService = auditService;
        this.changeLogService = changeLogService;
        this.excelParseService = excelParseService;
        this.fileUploadService = fileUploadService;
        this.csvParseService = csvParseService;
        this.retryService = retryService;
        this.dagPreheatService = dagPreheatService;
        this.platformInfraClient = platformInfraClient;
        this.sourceConnectorRegistry = sourceConnectorRegistry;
        this.apiIngestionExecutor = apiIngestionExecutor;
        this.classificationSealGuard = classificationSealGuard;
        this.entityManager = entityManager;
        this.txTemplate = new TransactionTemplate(transactionManager);
        this.ingestionTaskExecutor = ingestionTaskExecutor;
    }

    @Autowired
    void setModelBindingRemovalPolicy(com.yuzhi.dts.ingestion.service.etl.ModelBindingRemovalPolicy modelBindingRemovalPolicy) {
        this.modelBindingRemovalPolicy = modelBindingRemovalPolicy;
    }

    @Autowired
    void setAccessContractService(IngestionAccessContractService accessContractService) {
        this.accessContractService = accessContractService;
    }

    @Autowired
    void setSecretMigrationService(IngestionTaskSecretMigrationService secretMigrationService) {
        this.secretMigrationService = secretMigrationService;
    }

    @Autowired
    void setRequiresNewExecutor(IngestionRequiresNewExecutor requiresNewExecutor) {
        this.requiresNewExecutor = requiresNewExecutor;
    }

    @Autowired
    void setRollbackRecoveryService(RollbackRecoveryService rollbackRecoveryService) {
        this.rollbackRecoveryService = rollbackRecoveryService;
    }

    @Autowired
    void setJdbcMetadataService(JdbcMetadataService jdbcMetadataService) {
        this.jdbcMetadataService = jdbcMetadataService;
    }

    @Autowired
    void setManagedFileLandingGuard(com.yuzhi.dts.ingestion.service.etl.ManagedFileLandingGuard managedFileLandingGuard) {
        this.managedFileLandingGuard = managedFileLandingGuard;
    }

    @Autowired(required = false)
    void setOdsTableWriter(com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter odsTableWriter) {
        this.odsTableWriter = odsTableWriter;
    }

    @Autowired(required = false)
    void setKafkaIngestionService(com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService kafkaIngestionService) {
        this.kafkaIngestionService = kafkaIngestionService;
    }

    /**
     * 创建新任务
     * 审计信息会自动填充（createdBy, createdDate）
     */
    public IngestionTaskDTO create(IngestionTaskDTO dto) {
        return create(dto, null, false);
    }

    public IngestionTaskDTO create(IngestionTaskDTO dto, com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource resolvedSource) {
        return create(dto, resolvedSource, false);
    }

    public IngestionTaskDTO create(
        IngestionTaskDTO dto,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource resolvedSource,
        boolean skipJob
    ) {
        assertNoRawTaskSecrets(dto);
        if (hasModelTarget(dto.getDestinationConfig())) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "INGESTION_MODEL_TARGET_DEPRECATED：新建任务不再支持绑定模型表（modelTarget），请直接填写目标表名或改用 ODS 模板（odsTemplateRef）"
            );
        }
        log.info("Creating new ingestion task: {} (skipJob={})", dto.getName(), skipJob);

        if (!isFileSourceType(dto.getSourceType()) && dto.getSourceDataSourceId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "来源数据源不能为空，请先选择数据源");
        }

        IngestionTask task = taskMapper.toEntity(dto);
        if (!StringUtils.hasText(task.getOwnerDept())) {
            com.yuzhi.dts.ingestion.security.SecurityUtils.getCurrentUserDepartment().ifPresent(task::setOwnerDept);
        }
        assertTargetsNotSystemOrInternal(task);
        if (isFileSourceType(task.getSourceType()) && task.getQualityPreCheckEnabled() == null) {
            task.setQualityPreCheckEnabled(true);
        }
        task.setStatus(normalizeInitialStatus(dto.getStatus()));
        task.setAddaxJobPath(null);
        task.setAirflowDagId(null);
        try {
            com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource source =
                resolveSource(task, resolvedSource);
            if (source != null && StringUtils.hasText(source.readerType())) {
                task.setSourceType(source.readerType());
            }
        } catch (Exception ex) {
            log.warn("Draft saved without runtime artifact generation; source resolution failed: {}", ex.getMessage());
        }
        if (managedFileLandingGuard != null) {
            managedFileLandingGuard.validate(task, null);
        }

        IngestionTask savedTask = taskRepository.save(task);
        if (secretMigrationService != null) {
            taskRepository.flush();
            secretMigrationService.markNewTaskClean(savedTask.getId());
        }
        boolean res = ResLandingService.isRes(savedTask);
        if (res) {
            if (!skipJob || !isFileSourceType(savedTask.getSourceType()) || !"draft".equals(savedTask.getStatus())) {
                throw new IllegalStateException("RES_DRAFT_REQUIRED: RES 文件须通过手动入库登记");
            }
            classificationSealGuard.requireProductionSeal(savedTask);
            resLandingService.register(savedTask);
            // Registration verifies the encrypted upload and freezes the model, case and coverage.
            savedTask.setStatus("active");
        }
        recordTaskRevision(savedTask, dto.getQualityPolicyRef(), res, false);

        log.info("Created ingestion task with ID: {} by user: {}", savedTask.getId(), savedTask.getCreatedBy());

        try {
            changeLogService.recordTaskCreate(savedTask);
        } catch (Exception ex) {
            log.warn("Failed to record change log for task create: {}", savedTask.getId(), ex);
        }

        // 记录审计
        auditService.auditAction(
            "INGESTION_TASK_CREATE",
            AuditStage.SUCCESS,
            savedTask.getName(),
            Map.of("taskId", savedTask.getId(), "operator", savedTask.getCreatedBy())
        );

        return enrichTaskDto(taskMapper.toDto(savedTask));
    }

    /**
     * Atomically promotes a draft task into the executable state after validating
     * the immutable classification evidence. Active tasks accept idempotent replay.
     */
    public IngestionTaskDTO admit(Long id, JsonNode classificationSeal, JsonNode fieldClassifications) {
        IngestionTask task = taskRepository.findByIdForUpdate(id)
            .orElseThrow(() -> new IllegalArgumentException("Task not found: " + id));
        requireSecretMigrationReady(task.getId());
        if (!statusEquals(task.getStatus(), "draft") && !statusEquals(task.getStatus(), "active")) {
            throw new IllegalStateException("Task is not in admissible status: " + task.getStatus());
        }
        boolean wasActive = statusEquals(task.getStatus(), "active");
        boolean hasDraftRevision = accessContractService != null
            && accessContractService.findLatestDraftRevision(task.getId()).isPresent();
        if (wasActive && !hasDraftRevision) {
            if (!java.util.Objects.equals(task.getClassificationSeal(), classificationSeal)
                || !java.util.Objects.equals(task.getFieldClassifications(), fieldClassifications)) {
                throw new IllegalStateException("Task is already active with different classification evidence");
            }
            classificationSealGuard.requireProductionSeal(task);
            return enrichTaskDto(taskMapper.toDto(task));
        }

        IngestionTask draft = hasDraftRevision
            ? accessContractService.materializeLatestDraft(task)
            : task;
        boolean unclassifiedNonFileDraft = !isFileSourceType(draft.getSourceType())
            && (classificationSeal == null || classificationSeal.isNull() || classificationSeal.isEmpty())
            && (fieldClassifications == null || fieldClassifications.isNull() || fieldClassifications.isEmpty());
        if (unclassifiedNonFileDraft) {
            draft.setClassificationSeal(null);
            draft.setFieldClassifications(null);
        }
        if (!java.util.Objects.equals(draft.getClassificationSeal(), classificationSeal)
            || !java.util.Objects.equals(draft.getFieldClassifications(), fieldClassifications)) {
            throw new IllegalStateException(
                "CLASSIFICATION_SEAL_STALE: draft classification evidence changed; refresh before admission"
            );
        }

        IngestionTask validationCandidate = classificationValidationCandidate(
            draft,
            classificationSeal,
            fieldClassifications
        );
        classificationSealGuard.requireProductionSeal(validationCandidate);
        verifyManagedFileTask(draft);

        IngestionTaskRevision draftRevision = null;
        if (accessContractService != null) {
            // File verification canonicalizes managed paths. Freeze that canonical
            // candidate before activation so execution metadata and checksum describe
            // exactly the plan copied into the ACTIVE compatibility row.
            if (isFileSourceType(draft.getSourceType()) || !hasDraftRevision) {
                draftRevision = accessContractService.recordDraftRevision(draft, null, true);
            } else {
                Long admissionTaskId = task.getId();
                draftRevision = accessContractService.findLatestDraftRevision(admissionTaskId)
                    .orElseThrow(() -> new IllegalStateException("Task has no draft revision: " + admissionTaskId));
            }
        }

        AdmissionArtifacts artifacts = stageAdmissionArtifacts(draft, draftRevision);
        boolean lifecycleRegistered = false;
        try {
            if (accessContractService != null) {
                accessContractService.refreshDraftRuntimeSnapshot(task.getId(), artifacts.task());
            }
            if (artifacts.stagedDag() != null) {
                if (draftRevision == null || accessContractService == null) {
                    throw new IllegalStateException("Airflow admission requires a persisted draft revision");
                }
                accessContractService.markDraftDagStaged(
                    draftRevision.getId(),
                    artifacts.stagedDag().stagedPath().toString(),
                    artifacts.stagedDag().finalPath().toString(),
                    artifacts.previousAirflowDagId()
                );
                lifecycleRegistered = registerAdmissionArtifactLifecycle(artifacts);
                if (!lifecycleRegistered) {
                    reconcileAdmissionDagDeployment(draftRevision.getId());
                }
                return enrichTaskDto(taskMapper.toDto(artifacts.task()));
            }

            applyPlanSnapshot(task, artifacts.task());
            task.setClassificationSeal(classificationSeal);
            task.setFieldClassifications(fieldClassifications);
            task.setStatus("active");
            task = taskRepository.save(task);
            if (accessContractService != null) {
                accessContractService.activateDraftRevision(task.getId());
            }
        } catch (RuntimeException ex) {
            if (!lifecycleRegistered) {
                discardAdmissionAttemptArtifacts(artifacts);
            }
            throw ex;
        }
        return enrichTaskDto(taskMapper.toDto(task));
    }

    /**
     * 更新任务
     * 审计信息会自动更新（lastModifiedBy, lastModifiedDate）
     */
    public IngestionTaskDTO update(Long id, IngestionTaskDTO dto) {
        return updateInternal(id, dto, null);
    }

    /**
     * Typed design-page update. The explicit quality switch is kept outside the
     * shared task DTO so omitting a field cannot accidentally inherit or clear a
     * post-ingestion quality binding.
     */
    public IngestionTaskDTO updateDesign(Long id, IngestionTaskDTO dto, boolean postIngestionQualityEnabled) {
        if (!postIngestionQualityEnabled) {
            dto.setQualityPolicyRef(null);
        }
        return updateInternal(id, dto, postIngestionQualityEnabled);
    }

    private IngestionTaskDTO updateInternal(Long id, IngestionTaskDTO dto, Boolean qualityEnabledOverride) {
        assertNoRawTaskSecrets(dto);
        log.info("Updating ingestion task ID: {}", id);

        return taskRepository.findByIdForUpdate(id)
            .map(existingTask -> {
                requireSecretMigrationReady(existingTask.getId());
                boolean activeOrPaused = statusEquals(existingTask.getStatus(), "active")
                    || statusEquals(existingTask.getStatus(), "paused");
                IngestionTask basePlan = activeOrPaused
                    && accessContractService != null
                    && accessContractService.findLatestDraftRevision(existingTask.getId()).isPresent()
                        ? accessContractService.materializeLatestDraft(existingTask)
                        : snapshot(existingTask);
                IngestionTask candidate = snapshot(basePlan);
                taskMapper.partialUpdate(candidate, dto);
                if (hasModelTarget(candidate.getDestinationConfig())) {
                    JsonNode previousTarget = basePlan.getDestinationConfig() == null ? null : basePlan.getDestinationConfig().get("modelTarget");
                    JsonNode proposedTarget = candidate.getDestinationConfig().get("modelTarget");
                    if (previousTarget == null || !previousTarget.isObject() || !java.util.Objects.equals(previousTarget, proposedTarget)) {
                        throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "INGESTION_MODEL_TARGET_DEPRECATED：编辑保存禁止新增或更改模型表绑定（modelTarget），请改为普通目标表配置或使用 odsTemplateRef"
                        );
                    }
                }
                assertTargetsNotSystemOrInternal(candidate);
                preserveAbsentManagedSecrets(basePlan, candidate, dto);
                if (dto.getSyncConfig() != null) {
                    candidate.setSyncConfig(dto.getSyncConfig());
                }
                candidate.setId(existingTask.getId());

                if (!isFileSourceType(candidate.getSourceType()) && candidate.getSourceDataSourceId() == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "来源数据源不能为空，请先选择数据源");
                }

                boolean planChanged = planConfigChanged(basePlan, candidate)
                    || qualityEnabledOverride != null
                    || StringUtils.hasText(dto.getQualityPolicyRef());
                if (planChanged && (ResLandingService.isRes(basePlan) || ResLandingService.isRes(candidate))) {
                    throw new IllegalStateException("RES_PLAN_IMMUTABLE: 已确认的 RES 文件和入库目标不能修改");
                }
                if (managedFileLandingGuard != null && (planChanged || !activeOrPaused)) {
                    managedFileLandingGuard.validate(candidate, existingTask.getId());
                }
                String requestedStatus = StringUtils.hasText(dto.getStatus()) ? dto.getStatus().trim().toLowerCase(java.util.Locale.ROOT) : null;

                if (activeOrPaused && planChanged) {
                    if (requestedStatus != null
                        && !statusEquals(requestedStatus, existingTask.getStatus())
                        && !statusEquals(requestedStatus, "draft")) {
                        throw new IllegalStateException("State transition cannot be combined with ingestion plan changes");
                    }
                    if (accessContractService == null) {
                        throw new IllegalStateException("Versioned ingestion access contract is required for active task edits");
                    }
                    return saveDraftRevisionForActiveTask(existingTask, dto, qualityEnabledOverride);
                }

                if (activeOrPaused && statusEquals(requestedStatus, "draft")) {
                    if (accessContractService == null) {
                        throw new IllegalStateException("Versioned ingestion access contract is required for active task edits");
                    }
                    return saveDraftRevisionForActiveTask(existingTask, dto, qualityEnabledOverride);
                }

                if (activeOrPaused && requestedStatus != null && !statusEquals(requestedStatus, existingTask.getStatus())) {
                    return transitionOperationalState(existingTask, requestedStatus);
                }

                if (activeOrPaused) {
                    return enrichTaskDto(taskMapper.toDto(existingTask));
                }

                if (statusEquals(requestedStatus, "active") || statusEquals(requestedStatus, "paused")) {
                    throw new IllegalStateException("Task must enter active status through /admit");
                }
                IngestionTask before = snapshot(existingTask);
                boolean sourceChanged = sourceIdentityChanged(before, candidate);
                if (classificationSealSubjectChanged(before, candidate)
                    && java.util.Objects.equals(before.getClassificationSeal(), candidate.getClassificationSeal())) {
                    candidate.setClassificationSeal(null);
                    candidate.setFieldClassifications(null);
                }
                if (sourceChanged && isFileSourceType(candidate.getSourceType())) {
                    candidate.setStagingTableName(null);
                    candidate.setPreCheckStatus(null);
                }
                candidate.setStatus("draft");
                candidate.setAddaxJobPath(null);
                candidate.setAirflowDagId(null);
                applyPlanSnapshot(existingTask, candidate);
                existingTask.setStatus("draft");
                IngestionTask updatedTask = taskRepository.save(existingTask);
                recordTaskRevision(
                    updatedTask,
                    dto.getQualityPolicyRef(),
                    false,
                    qualityEnabledOverride == null && !sourceChanged
                );
                log.info("Updated ingestion task ID: {} by user: {}", id, updatedTask.getLastModifiedBy());

                try {
                    changeLogService.recordTaskUpdate(before, updatedTask);
                } catch (Exception ex) {
                    log.warn("Failed to record change log for task update: {}", id, ex);
                }

                return enrichTaskDto(taskMapper.toDto(updatedTask));
            })
            .orElseThrow(() -> new IllegalArgumentException("Task not found: " + id));
    }

    /**
     * 获取任务详情
     */
    @Transactional(readOnly = true)
    public Optional<IngestionTaskDTO> findOne(Long id) {
        log.debug("Request to get IngestionTask : {}", id);
        return taskRepository.findById(id)
            .map(taskMapper::toDto)
            .map(this::enrichTaskDto);
    }

    @Transactional(readOnly = true)
    public List<IngestionIncrementalStateDTO> getIncrementalStates(Long taskId) {
        if (taskId == null || !taskRepository.existsById(taskId)) {
            throw new IllegalArgumentException("Task not found: " + taskId);
        }
        return incrementalSyncService.listCheckpointStates(taskId);
    }

    @Transactional(readOnly = true)
    public List<IngestionIncrementalAuditDTO> getIncrementalAudits(Long taskId, Long executionId) {
        if (taskId == null || !taskRepository.existsById(taskId)) {
            throw new IllegalArgumentException("Task not found: " + taskId);
        }
        return incrementalSyncService.listCheckpointAudits(taskId, executionId);
    }

    @Transactional(readOnly = true)
    public Page<IngestionIncrementalAuditDTO> getIncrementalAuditsPage(
        Long taskId,
        Long executionId,
        Collection<Long> executionIds,
        Instant from,
        Instant to,
        Pageable pageable,
        String tableName,
        String status
    ) {
        if (taskId == null || !taskRepository.existsById(taskId)) {
            throw new IllegalArgumentException("Task not found: " + taskId);
        }
        return incrementalSyncService.listCheckpointAuditsPage(taskId, executionId, executionIds, from, to, pageable, tableName, status);
    }

    @Transactional(readOnly = true)
    public IngestionIncrementalAuditSummaryDTO getIncrementalAuditsSummary(
        Long taskId,
        Long executionId,
        Collection<Long> executionIds,
        Instant from,
        Instant to,
        String tableName,
        String status
    ) {
        if (taskId == null || !taskRepository.existsById(taskId)) {
            throw new IllegalArgumentException("Task not found: " + taskId);
        }
        return incrementalSyncService.summarizeCheckpointAudits(taskId, executionId, executionIds, from, to, tableName, status);
    }

    /**
     * 获取任务列表
     */
    @Transactional(readOnly = true)
    public Page<IngestionTaskDTO> findAll(String status, Pageable pageable) {
        log.debug("Request to get all IngestionTasks with status: {}", status);
        if (status != null && !status.isEmpty()) {
            Page<IngestionTaskDTO> page = taskRepository.findByStatus(status, pageable).map(taskMapper::toDto);
            enrichTaskDtos(page.getContent());
            return page;
        }
        Page<IngestionTaskDTO> page = taskRepository.findAll(pageable).map(taskMapper::toDto);
        enrichTaskDtos(page.getContent());
        return page;
    }

    /**
     * 根据源数据源ID查询任务列表
     */
    @Transactional(readOnly = true)
    public List<IngestionTaskDTO> findBySourceDataSourceId(java.util.UUID sourceDataSourceId, boolean includeDeleted) {
        if (sourceDataSourceId == null) {
            return List.of();
        }
        List<IngestionTask> tasks = taskRepository.findBySourceDataSourceId(sourceDataSourceId);
        if (!includeDeleted) {
            tasks = tasks.stream()
                .filter(task -> !"deleted".equalsIgnoreCase(task.getStatus()))
                .toList();
        }
        List<IngestionTaskDTO> result = new ArrayList<>(tasks.stream().map(taskMapper::toDto).toList());
        enrichTaskDtos(result);
        return result;
    }

    /**
     * 逻辑删除任务。
     * 保留任务、执行历史、变更记录和增量检查点，仅停止调度并清理可再生运行制品。
     */
    public IngestionTaskDTO delete(Long id) {
        log.info("Request to delete IngestionTask : {}", id);
        IngestionTask task = taskRepository.findByIdForUpdate(id)
            .orElseThrow(() -> new IllegalArgumentException("Task not found: " + id));

        if (!"deleted".equalsIgnoreCase(task.getStatus())) {
            if (executionRepository.countByTaskIdAndStatusesIgnoreCase(id, IN_PROGRESS_STATUSES) > 0) {
                throw new IllegalStateException("任务正在执行，无法删除；请等待执行结束后重试");
            }

            if (ResLandingService.isRes(task)) resLandingService.cancel(id);
            task.setStatus("deleted");
            task.setAirflowEnabled(false);
            taskRepository.save(task);
            log.info("Soft-deleted ingestion task ID: {} by user: {}", id, task.getLastModifiedBy());
        }

        return taskMapper.toDto(task);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RuntimeArtifactCleanupResult cleanupRetiredTaskArtifacts(Long id) {
        IngestionTask task;
        try {
            task = taskRepository.findById(id)
                .orElseThrow(() -> new IllegalStateException("Task not found after retirement: " + id));
            if (!"deleted".equalsIgnoreCase(task.getStatus())) {
                throw new IllegalStateException("Task is not retired: " + id);
            }
        } catch (RuntimeException ex) {
            RuntimeArtifactCleanupResult result = new RuntimeArtifactCleanupResult(
                false,
                false,
                true,
                ex.getClass().getSimpleName(),
                ex.getClass().getSimpleName()
            );
            auditRuntimeArtifactCleanup(id, result);
            return result;
        }
        return cleanupRetiredTaskArtifacts(task);
    }

    private RuntimeArtifactCleanupResult cleanupRetiredTaskArtifacts(IngestionTask task) {
        boolean addaxCleaned = true;
        boolean airflowCleaned = true;
        String addaxErrorType = null;
        String airflowErrorType = null;

        try {
            addaxJobService.deleteJobIfExists(task.getAddaxJobPath());
        } catch (Exception ex) {
            addaxCleaned = false;
            addaxErrorType = ex.getClass().getSimpleName();
            log.warn("Failed to delete Addax job for task {}: {}", task.getId(), ex.getMessage());
        }
        try {
            airflowDagService.deleteDagForTask(task);
        } catch (Exception ex) {
            airflowCleaned = false;
            airflowErrorType = ex.getClass().getSimpleName();
            log.warn("Failed to delete Airflow DAG for task {}: {}", task.getId(), ex.getMessage());
        }
        RuntimeArtifactCleanupResult result = new RuntimeArtifactCleanupResult(
            addaxCleaned,
            airflowCleaned,
            !addaxCleaned || !airflowCleaned,
            addaxErrorType,
            airflowErrorType
        );
        auditRuntimeArtifactCleanup(task.getId(), result);
        return result;
    }

    private void auditRuntimeArtifactCleanup(Long taskId, RuntimeArtifactCleanupResult result) {
        Map<String, Object> auditMeta = new LinkedHashMap<>();
        auditMeta.put("taskId", taskId);
        auditMeta.put("addaxCleaned", result.addaxCleaned());
        auditMeta.put("airflowCleaned", result.airflowCleaned());
        auditMeta.put("retryable", result.retryable());
        if (result.addaxErrorType() != null) {
            auditMeta.put("addaxErrorType", result.addaxErrorType());
        }
        if (result.airflowErrorType() != null) {
            auditMeta.put("airflowErrorType", result.airflowErrorType());
        }
        auditMeta.put("summary", result.retryable() ? "接入任务运行制品清理未完成，可再次删除进行补偿" : "接入任务运行制品清理完成");
        auditService.auditAction(
            "INGESTION_TASK_RUNTIME_ARTIFACT_CLEANUP",
            result.retryable() ? AuditStage.FAIL : AuditStage.SUCCESS,
            String.valueOf(taskId),
            Map.copyOf(auditMeta)
        );
    }

    public record RuntimeArtifactCleanupResult(
        boolean addaxCleaned,
        boolean airflowCleaned,
        boolean retryable,
        String addaxErrorType,
        String airflowErrorType
    ) {}

    /**
     * 执行任务
     * 创建执行记录并触发Addax任务
     */
    public IngestionExecutionDTO execute(Long taskId) {
        return execute(taskId, "MANUAL", null);
    }

    public IngestionExecutionDTO executeCheckedBulkLoad(Long taskId, BulkLoadExpectation expectation, String batchId) {
        BulkLoadExpectation.requireValid(expectation);
        return execute(taskId, "MANUAL", null, batchId, false, null, null, expectation);
    }

    @Transactional(readOnly = true)
    public void validateCheckedBulkLoad(Long taskId, BulkLoadExpectation expectation) {
        BulkLoadExpectation.requireValid(expectation);
        IngestionTask task = taskRepository.findById(taskId)
            .orElseThrow(() -> new IllegalArgumentException("INGESTION_BATCH_TASK_NOT_FOUND: 接入任务不存在"));
        requireSecretMigrationReady(taskId);
        requireActiveProductionTask(task);
        var revision = requireBulkLoadRevision(task, expectation);
        requireMatchingBulkLoad(accessContractService.materializeExecutionTask(task, revision.getId()), expectation);
    }

    @Transactional(readOnly = true)
    public void requireMatchingBulkLoadExecution(IngestionExecution execution, BulkLoadExpectation expectation) {
        if (!Objects.equals(expectation.expectedRevisionId(), execution.getTaskRevisionId())
            || !Objects.equals(expectation.expectedChecksum(), execution.getEffectiveConfigChecksum())
            || !Objects.equals(expectation.executionMode(), execution.getReplaceMode())) {
            throw bulkLoadKeyConflict();
        }
        var task = accessContractService.materializeExecutionTask(execution.getTask(), execution.getTaskRevisionId());
        var targets = targetResolver.resolveTaskTargets(task);
        if (targets.size() != 1 || !matchesTarget(targets.getFirst(), expectation)) {
            throw bulkLoadKeyConflict();
        }
    }

    public record BulkLoadExpectation(Long expectedRevisionId, String expectedChecksum, String targetSchema, String targetTable, String loadMode) {
        private static final Set<String> MODES = Set.of("FULL", "INCREMENTAL", "APPEND", "UPSERT");

        static void requireValid(BulkLoadExpectation expectation) {
            if (expectation == null || expectation.expectedRevisionId() == null || expectation.expectedRevisionId() <= 0
                || !StringUtils.hasText(expectation.expectedChecksum())
                || !validIdentifier(expectation.targetSchema()) || !validIdentifier(expectation.targetTable())
                || expectation.loadMode() == null || !MODES.contains(expectation.loadMode())) {
                throw new IllegalArgumentException("INGESTION_BATCH_REQUEST_INVALID: 批量加载须提供接入任务版本、目标表和加载策略");
            }
        }

        private static boolean validIdentifier(String value) {
            return value != null && value.matches("[A-Za-z_][A-Za-z0-9_]{0,62}");
        }

        private String executionMode() {
            return BULK_LOAD_MODE_PREFIX + loadMode;
        }
    }

    public IngestionExecutionDTO executeWithBatchId(Long taskId, String batchId) {
        return execute(taskId, "MANUAL", null, batchId, false, null);
    }

    public IngestionExecutionDTO backfill(Long taskId, Instant windowStart, Instant windowEnd, String column) {
        return execute(taskId, "BACKFILL_RANGE", new BackfillWindow(column, windowStart, windowEnd));
    }

    public IngestionExecutionDTO executeInternalApi(
        Long taskId,
        String batchId,
        String triggerMode,
        Instant windowStart,
        Instant windowEnd,
        String column
    ) {
        String mode = normalizeTriggerMode(triggerMode);
        BackfillWindow backfillWindow = null;
        if ("BACKFILL_RANGE".equalsIgnoreCase(mode)
            || windowStart != null
            || windowEnd != null
            || StringUtils.hasText(column)) {
            if (windowStart == null || windowEnd == null) {
                throw new IllegalArgumentException("backfillWindowStart and backfillWindowEnd are required for API backfill");
            }
            mode = "BACKFILL_RANGE";
            backfillWindow = new BackfillWindow(column, windowStart, windowEnd);
        }
        return execute(taskId, mode, backfillWindow, batchId, true, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public IngestionExecutionDTO executeInternalApiForRevision(
        Long taskId,
        String batchId,
        String triggerMode,
        Instant windowStart,
        Instant windowEnd,
        String column,
        Long revisionId,
        String configChecksum,
        String airflowDagId,
        String airflowRunId
    ) {
        return executeRevisionSubmission(taskId, batchId, triggerMode, windowStart, windowEnd, column,
            revisionId, configChecksum, airflowDagId, airflowRunId, true);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public IngestionExecutionDTO submitScheduledExecution(Long taskId, String batchId, String triggerMode,
        Instant windowStart, Instant windowEnd, String column, Long revisionId, String configChecksum,
        String airflowDagId, String airflowRunId) {
        return executeRevisionSubmission(taskId, batchId, triggerMode, windowStart, windowEnd, column,
            revisionId, configChecksum, airflowDagId, airflowRunId, false);
    }

    private IngestionExecutionDTO executeRevisionSubmission(Long taskId, String batchId, String triggerMode,
        Instant windowStart, Instant windowEnd, String column, Long revisionId, String configChecksum,
        String airflowDagId, String airflowRunId, boolean apiOnly) {
        String mode = StringUtils.hasText(triggerMode) ? normalizeTriggerMode(triggerMode) : "SCHEDULED";
        BackfillWindow backfillWindow = null;
        if ("BACKFILL_RANGE".equalsIgnoreCase(mode)
            || windowStart != null
            || windowEnd != null
            || StringUtils.hasText(column)) {
            if (windowStart == null || windowEnd == null) {
                throw new IllegalArgumentException("backfillWindowStart and backfillWindowEnd are required for API backfill");
            }
            mode = "BACKFILL_RANGE";
            backfillWindow = new BackfillWindow(column, windowStart, windowEnd);
        }
        ExactRevisionContext exactRevision = new ExactRevisionContext(revisionId, configChecksum, airflowDagId, airflowRunId);
        validateExactRevisionContext(exactRevision);
        String resolvedMode = mode;
        BackfillWindow resolvedBackfillWindow = backfillWindow;
        try {
            return inRequiresNewTransaction(() -> {
                Optional<IngestionExecution> existing = executionRepository.findFirstByTaskIdAndAirflowDagIdAndExecutionId(
                    taskId,
                    airflowDagId,
                    airflowRunId
                );
                if (existing.isPresent()) {
                    return toExactExistingExecution(existing.orElseThrow(), exactRevision);
                }
                return execute(taskId, resolvedMode, resolvedBackfillWindow, batchId, apiOnly, exactRevision);
            });
        } catch (DataIntegrityViolationException duplicate) {
            return inRequiresNewTransaction(() -> executionRepository
                .findFirstByTaskIdAndAirflowDagIdAndExecutionId(taskId, airflowDagId, airflowRunId)
                .map(existing -> toExactExistingExecution(existing, exactRevision))
                .orElseThrow(() -> duplicate));
        }
    }

    public IngestionTaskDTO validateAsyncExecutionRequest(Long taskId) {
        return taskMapper.toDto(loadExecutableTask(taskId));
    }

    public void validateAsyncRetryRequest(Long taskId, Long executionId, String retryMode) {
        ValidatedRetryRequest validated = validateRetryRequest(taskId, executionId, retryMode);
        validateRetryEligibility(validated);
        loadExecutableTask(taskId);
    }

    private IngestionExecutionDTO execute(Long taskId, String triggerMode) {
        return execute(taskId, triggerMode, null);
    }

    private IngestionExecutionDTO execute(Long taskId, String triggerMode, BackfillWindow backfillWindow) {
        return execute(taskId, triggerMode, backfillWindow, null, false, null);
    }

    private IngestionExecutionDTO execute(
        Long taskId,
        String triggerMode,
        BackfillWindow backfillWindow,
        String requestedBatchId,
        boolean apiOnly,
        ExactRevisionContext exactRevision
    ) {
        return execute(taskId, triggerMode, backfillWindow, requestedBatchId, apiOnly, exactRevision, null);
    }

    private IngestionExecutionDTO execute(
        Long taskId,
        String triggerMode,
        BackfillWindow backfillWindow,
        String requestedBatchId,
        boolean apiOnly,
        ExactRevisionContext exactRevision,
        RetryLineage retryLineage
    ) {
        return execute(taskId, triggerMode, backfillWindow, requestedBatchId, apiOnly, exactRevision, retryLineage, null);
    }

    private IngestionExecutionDTO execute(
        Long taskId,
        String triggerMode,
        BackfillWindow backfillWindow,
        String requestedBatchId,
        boolean apiOnly,
        ExactRevisionContext exactRevision,
        RetryLineage retryLineage,
        BulkLoadExpectation bulkLoad
    ) {
        log.info("Executing ingestion task ID: {}", taskId);

        boolean manual = "MANUAL".equals(triggerMode) && !apiOnly && exactRevision == null && bulkLoad == null && retryLineage == null;
        IngestionTask canonicalTask = loadExecutableTask(taskId, manual);
        IngestionTask task = exactRevision == null ? canonicalTask : materializeExactRevisionTask(canonicalTask, exactRevision);
        boolean autoFollowedModelTarget = bulkLoad == null && autoFollowModelTargetIfNeeded(canonicalTask, task);
        if (autoFollowedModelTarget && exactRevision != null && accessContractService != null) {
            IngestionTaskRevision activeRev = accessContractService.requireActiveRevision(canonicalTask);
            task = accessContractService.materializeExecutionTask(canonicalTask, activeRev.getId());
        }
        IngestionTaskRevision checkedRevision = null;
        if (bulkLoad != null) {
            checkedRevision = requireBulkLoadRevision(canonicalTask, bulkLoad);
            task = accessContractService.materializeExecutionTask(canonicalTask, checkedRevision.getId());
            requireMatchingBulkLoad(task, bulkLoad);
        }
        if (ResLandingService.isRes(task)) {
            if (retryLineage != null) {
                if (!"FAILED_ONLY".equals(triggerMode) || executionRepository.existsLaterAttempt(taskId, retryLineage.parentExecutionId())) {
                    throw new IllegalStateException("RES 仅允许重试最近一次失败执行");
                }
                resLandingService.prepareRetry(task, retryLineage.parentExecutionId());
            } else if (executionRepository.findFirstByTaskIdOrderByCreatedAtDesc(taskId).isPresent()) {
                throw new IllegalStateException("RES 已有执行记录，请核对原执行结果或重试失败项");
            }
            resLandingService.requireAccepted(taskId);
        }
        if (apiOnly && !isApiSourceTask(task)) {
            throw new IllegalArgumentException("Internal API ingestion endpoint only supports API source tasks: " + taskId);
        }
        if (!isApiSourceTask(task) && !isDirectStructuredFileTask(task) && !isKafkaTask(task) && !isAirflowEnabled(task))
            throw new IllegalStateException("INGESTION_EXECUTOR_REQUIRED：数据库和文件采集需要启用调度编排；仅手动执行时请选择手动触发策略");
        BackfillWindow resolvedBackfill = null;
        if (backfillWindow != null) {
            String resolvedColumn = incrementalSyncService.validateBackfillWindow(
                task,
                backfillWindow.column(),
                backfillWindow.windowStart(),
                backfillWindow.windowEnd()
            );
            resolvedBackfill = new BackfillWindow(resolvedColumn, backfillWindow.windowStart(), backfillWindow.windowEnd());
        }

        IngestionExecution execution = new IngestionExecution();
        execution.setTask(canonicalTask);
        execution.setStatus("preparing");
        execution.setPreparationClaimRequired(true);
        execution.setCreatedAt(Instant.now());
        execution.setReplaceMode(bulkLoad == null ? resolveReplaceMode(task, triggerMode) : bulkLoad.executionMode());
        execution.setTriggerMode(normalizeTriggerMode(triggerMode));
        if (retryLineage != null) {
            execution.setParentExecutionId(retryLineage.parentExecutionId());
            execution.setRetryCount(retryLineage.retryCount());
            execution.setMaxRetries(retryLineage.maxRetries());
        }
        if (resolvedBackfill != null) {
            execution.setBackfillColumn(resolvedBackfill.column());
            execution.setBackfillWindowStart(resolvedBackfill.windowStart());
            execution.setBackfillWindowEnd(resolvedBackfill.windowEnd());
        }
        execution.setBatchId(resolveBatchId(taskId, requestedBatchId));
        // The Airflow parent is submission identity, not the writer runtime (and may have a 250-character run id).
        execution.setExecutionId("preparing-" + UUID.randomUUID().toString().substring(0, 8));
        if (exactRevision != null) {
            execution.setAirflowDagId(exactRevision.airflowDagId());
            execution.setSubmissionDagId(exactRevision.airflowDagId());
            execution.setSubmissionRunId(exactRevision.airflowRunId());
        }
        IngestionExecutionLineageSnapshot.apply(execution, task);
        execution.setFileSourceSnapshot(fileExecutionSources.freeze(task));
        if (accessContractService != null) {
            if (checkedRevision != null) {
                accessContractService.bindExactRevision(execution, canonicalTask, checkedRevision.getId(), bulkLoad.expectedChecksum());
            } else if (exactRevision == null || autoFollowedModelTarget) {
                accessContractService.bindActiveRevision(execution, canonicalTask);
            } else {
                accessContractService.bindExactRevision(
                    execution,
                    canonicalTask,
                    exactRevision.revisionId(),
                    exactRevision.configChecksum()
                );
            }
        }
        execution = exactRevision == null && retryLineage == null && checkedRevision == null
            ? executionRepository.save(execution)
            : executionRepository.saveAndFlush(execution);
        boolean admitted = resourceAdmission.submit(execution, task);
        if (admitted) resourceAdmission.dispatch(execution);

        canonicalTask.setLastExecutionStatus("preparing");
        taskRepository.save(canonicalTask);

        // Phase 2 (asynchronous): job generation, DAG wait, Airflow trigger
        // Must run AFTER transaction commits so the execution record is visible to the new thread.
        final Long executionId = execution.getId();
        final Long finalTaskId = taskId;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                if (admitted) dispatchPreparation(finalTaskId, executionId);
            }
        });

        log.info("Execution {} for task {} submitted to background trigger phase", execution.getId(), taskId);
        return executionMapper.toDto(execution);
    }

    private void requireMatchingBulkLoad(IngestionTask task, BulkLoadExpectation expectation) {
        var targets = targetResolver.resolveTaskTargets(task);
        if (targets.size() != 1 || !matchesTarget(targets.getFirst(), expectation)) {
            throw new IllegalStateException("INGESTION_BATCH_TARGET_MISMATCH: 批量加载目标表与接入任务准入配置不一致，当前仅支持单一装载目标");
        }
        if (targets.getFirst().dataSourceUuid() == null) {
            throw new IllegalStateException("INGESTION_BATCH_TARGET_UNBOUND: 批量加载须绑定可追踪的目标数据源");
        }
        if (isApiSourceTask(task)) {
            var context = buildSourceConnectorContext(task, resolveSource(task, null));
            requireApiBulkLoadPlan(task, buildApiIngestionPlan(context), expectation.loadMode());
            return;
        }
        String mode = expectation.loadMode();
        boolean isFile = isFileSourceType(task.getSourceType()) || isDirectStructuredFileTask(task);
        boolean matches = !isKafkaTask(task) && (isFile ? supportsFileBulkLoad(task, mode) : supportsJdbcBulkLoad(task, mode));
        if (!matches) throw new IllegalStateException("INGESTION_BATCH_MODE_MISMATCH: 批量加载策略与接入任务的实际执行配置不一致");
    }

    private IngestionTaskRevision requireBulkLoadRevision(IngestionTask task, BulkLoadExpectation expectation) {
        IngestionTaskRevision revision = accessContractService.requireActiveRevision(task);
        if (!expectation.expectedRevisionId().equals(revision.getId())
            || !expectation.expectedChecksum().equals(revision.getEffectiveConfigChecksum())) {
            throw new IllegalStateException("INGESTION_BATCH_REVISION_CHANGED: 接入任务配置已变更，请重新核对并执行");
        }
        return revision;
    }

    private static boolean matchesTarget(IngestionTargetResolver.ResolvedTarget target, BulkLoadExpectation expectation) {
        return expectation.targetSchema().equals(target.effectiveSchema()) && expectation.targetTable().equals(target.tableName());
    }

    private static IllegalStateException bulkLoadKeyConflict() {
        return new IllegalStateException("INGESTION_BATCH_IDEMPOTENCY_CONFLICT: 同一提交标识已用于不同的任务版本、目标或加载策略");
    }

    private boolean supportsFileBulkLoad(IngestionTask task, String mode) {
        boolean direct = isDirectStructuredFileTask(task);
        JsonNode source = task.getSourceConfig();
        if ((!direct && !isAirflowEnabled(task)) || !hasManagedFileLanding(task)
            || !StringUtils.hasText(sourceConfigText(source, "_fileId", "fileId"))
            || !"full_refresh".equalsIgnoreCase(task.getSyncMode())) return false;
        FileLoadMode fileMode = FileLoadMode.of(source);
        return ("FULL".equals(mode) && fileMode == FileLoadMode.REPLACE)
            || ("APPEND".equals(mode) && fileMode == FileLoadMode.APPEND
                && (direct || StringUtils.hasText(source.path("_fileHash").asText())));
    }

    private boolean supportsJdbcBulkLoad(IngestionTask task, String mode) {
        JsonNode job = task.getAddaxConfig();
        JsonNode target = task.getDestinationConfig();
        if (!isAirflowEnabled(task) || (job != null && !job.isNull() && (!job.isObject() || !job.isEmpty()))
            || (target != null && (hasWriterSql(target.path("preSql")) || hasWriterSql(target.path("postSql"))))) return false;
        String writer = task.getDestinationType();
        boolean postgres = !StringUtils.hasText(writer) || "postgresqlwriter".equalsIgnoreCase(writer) || "postgresql".equalsIgnoreCase(writer);
        if ("FULL".equals(mode)) return postgres && "full_refresh".equalsIgnoreCase(task.getSyncMode());
        JsonNode syncConfig = task.getSyncConfig();
        if (!"incremental".equalsIgnoreCase(task.getSyncMode()) || syncConfig == null
            || !StringUtils.hasText(syncConfig.path("incrementalColumn").asText())) return false;
        var replay = IncrementalReplayPolicy.of(task);
        boolean append = IncrementalReplayPolicy.isStrictAppend(task)
            && (target == null || "insert".equalsIgnoreCase(target.path("writeMode").asText("insert")));
        return switch (mode) {
            case "INCREMENTAL" -> append || (postgres && replay != null);
            case "UPSERT" -> postgres && replay != null;
            case "APPEND" -> append;
            default -> false;
        };
    }

    private static boolean hasWriterSql(JsonNode sql) {
        return !sql.isMissingNode() && !sql.isNull() && (sql.isTextual() ? StringUtils.hasText(sql.asText()) : !sql.isEmpty());
    }

    /**
     * Phase 2 runs after the request commits. Preparation and external I/O run without
     * a metadata transaction; TransactionTemplate persists the claim, launch identity
     * and final observation in separate transactions.
     */
    private void executeAirflowTriggerPhase(Long taskId, Long executionId) {
        TriggerPreparationWork claimed = txTemplate.execute(tx -> claimTriggerPreparation(taskId, executionId, null));
        if (claimed == null) return;
        GovernancePolicy policy = resolveGovernancePolicy(claimed.task());
        try {
        ApiExecutionWork apiWork = txTemplate.execute(status -> loadApiExecutionWork(taskId, executionId));
        if (apiWork != null) {
            executeApiTriggerPhase(apiWork);
            return;
        }
        if (isDirectStructuredFileTask(claimed.task())) {
            executeDirectFileTriggerPhase(taskId, executionId, claimed);
            return;
        }
        if (isKafkaTask(claimed.task())) {
            executeKafkaTriggerPhase(taskId, executionId, claimed);
            return;
        }
        JdbcIncrementalWork initial = txTemplate.execute(status -> loadJdbcIncrementalWork(taskId, executionId));
        final JdbcIncrementalWork prepared;
        if (initial == null) {
            prepared = null;
        } else {
            try {
                requireActiveProductionTask(initial.task());
                restrictFailedRetryScope(initial.task(), initial.execution());
                var source = resolveSource(initial.task(), null);
                incrementalSyncService.prepareReadSnapshot(initial.task(), source, initial.execution());
                Boolean saved = txTemplate.execute(status -> saveIncrementalReadSnapshot(taskId, executionId,
                    initial.execution()));
                if (!Boolean.TRUE.equals(saved)) return;
                prepared = new JdbcIncrementalWork(initial.task(), initial.execution(), source);
            } catch (Exception failure) {
                log.error("Incremental preparation failed task={} execution={}", taskId, executionId, failure);
                txTemplate.executeWithoutResult(status -> executionRepository.findById(executionId).ifPresent(execution -> {
                    if (statusEquals(execution.getStatus(), "preparing")) {
                        markExecutionFailed(execution, execution.getTask(), extractFailureMessage(failure));
                    }
                }));
                return;
            }
        }
        doExecuteAirflowTriggerPhase(taskId, executionId, policy, prepared,
            prepared == null ? claimed : new TriggerPreparationWork(prepared.task(), prepared.execution()));
        } finally {
            completeCancelledPreparation(executionId, claimed.execution().getPreparationClaimId(), claimed.task());
        }
    }

    private void dispatchPreparation(Long taskId, Long executionId) {
        try {
            ingestionTaskExecutor.execute(() -> {
                try {
                    executeAirflowTriggerPhase(taskId, executionId);
                } catch (RuntimeException failure) {
                    txTemplate.executeWithoutResult(tx -> executionRepository.findByIdForUpdate(executionId).ifPresent(current -> {
                        if (statusEquals(current.getStatus(), "preparing") && current.getRuntimeControlSnapshot() == null
                            && current.getStartTime() == null)
                            markExecutionFailed(current, current.getTask(), extractFailureMessage(failure));
                    }));
                    log.error("event=execution_preparation_failed task={} execution={}", taskId, executionId, failure);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException overloaded) {
            inRequiresNewTransaction(() -> {
                executionRepository.findByIdForUpdate(executionId).ifPresent(resourceAdmission::dispatchRejected);
                return null;
            });
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(scheduler = "ingestionAdmissionScheduler",
        fixedDelayString = "${dts.ingestion.admission.dispatch-interval-ms:1000}")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void dispatchWaitingExecutions() {
        if (admissionAfterId >= admissionThroughId) {
            admissionAfterId = 0;
            admissionThroughId = executionRepository.findMaxPreparingExecutionId();
        }
        var candidates = txTemplate.execute(tx -> executionRepository.findAwaitingAdmission(
            Instant.now().minusSeconds(10).toString(), admissionAfterId, admissionThroughId, PageRequest.of(0, 50)).stream()
            .map(IngestionExecution::getId).toList());
        if (candidates.isEmpty()) { admissionAfterId = admissionThroughId; return; }
        for (Long executionId : candidates) {
            admissionAfterId = executionId;
            try {
                Long taskId = txTemplate.execute(tx -> {
                    var current = executionRepository.findByIdForUpdate(executionId).orElse(null);
                    if (current == null || !resourceAdmission.dispatch(current)) return null;
                    return current.getTask().getId();
                });
                if (taskId != null) dispatchPreparation(taskId, executionId);
            } catch (RuntimeException failure) {
                // The failed reservation transaction has ended. Other queued executions still get a turn.
                log.warn("event=ingestion_admission_dispatch_failed execution={} error_type={}",
                    executionId, failure.getClass().getSimpleName());
            }
        }
    }

    private void executeDirectFileTriggerPhase(Long taskId, Long executionId, TriggerPreparationWork work) {
        IngestionTask runtimeTask = work.task();
        UUID claimId = work.execution().getPreparationClaimId();
        try {
            IngestionExecution runningExecution = txTemplate.execute(status -> claimDirectFileExecution(taskId, executionId, claimId));
            if (runningExecution == null) {
                return;
            }
            if (ResLandingService.isRes(runtimeTask)) {
                int count = resLandingService.execute(runtimeTask, executionId);
                completeDirectFile(runtimeTask, taskId, executionId, "res", count, count, 0);
                return;
            }
            if (odsTableWriter == null) {
                throw new IllegalStateException("ODS 写入服务未就绪");
            }
            if (runtimeTask.getClassificationSeal() != null && runtimeTask.getClassificationSeal().hasNonNull("fileId")) {
                verifyManagedFileTask(runtimeTask, true);
            }
            JsonNode sourceConfig = runtimeTask.getSourceConfig();
            String fileId = sourceConfigText(sourceConfig, "_fileId", "fileId");
            if (!StringUtils.hasText(fileId)) {
                throw new IllegalStateException("MANAGED_FILE_ID_REQUIRED: 文件任务缺少 _fileId");
            }
            String logTemplate = sourceConfigText(sourceConfig, "_logTemplate", "logTemplate");
            String logRegex = sourceConfigText(sourceConfig, "_logRegex", "logRegex");
            String targetTable = resolveDirectFileTargetTable(runtimeTask);
            if (!StringUtils.hasText(targetTable)) {
                throw new IllegalStateException("目标 ODS 表名不能为空");
            }
            UUID targetDataSourceId = resolveDirectFileTargetDataSourceId(runtimeTask);

            FileUploadService.ParsedFileRows parsed = fileUploadService.parseAllRowsById(
                fileId,
                null,
                null,
                logTemplate,
                logRegex
            );
            if (parsed.columns() == null || parsed.columns().isEmpty()) {
                throw new IllegalArgumentException("文件未解析出有效字段，无法落地 ODS");
            }

            JsonNode landingNode = sourceConfig == null ? null : sourceConfig.path("_fileLanding");
            String loadMode = landingNode != null && landingNode.isObject()
                ? landingNode.path("loadMode").asText("replace").trim()
                : "replace";
            String landingMode = landingNode != null && landingNode.isObject()
                ? landingNode.path("landingMode").asText("create_new").trim()
                : "create_new";
            String scopeCode = landingNode != null && landingNode.isObject()
                ? landingNode.path("scopeCode").asText("").trim()
                : "";
            String periodCode = landingNode != null && landingNode.isObject()
                ? landingNode.path("periodCode").asText("").trim()
                : "";
            boolean replaceScopeMode = "replace_scope".equalsIgnoreCase(loadMode);
            boolean appendMode = "append".equalsIgnoreCase(loadMode);
            if (replaceScopeMode && !StringUtils.hasText(scopeCode)) {
                throw new IllegalArgumentException("FILE_SCOPE_CODE_REQUIRED: replace_scope 模式缺少 scopeCode");
            }
            boolean includeScopeColumn = replaceScopeMode || StringUtils.hasText(scopeCode);
            boolean includePeriodColumn = StringUtils.hasText(periodCode);

            JsonNode configuredColumns = sourceConfig == null ? null : sourceConfig.get("_fileColumns");
            boolean alignConfigured = configuredColumns != null
                && configuredColumns.isArray()
                && configuredColumns.size() == parsed.columns().size();

            Set<String> used = new java.util.LinkedHashSet<>(Set.of(
                "_dts_source_file",
                "_dts_file_hash",
                "_dts_row_number",
                "_dts_import_time",
                "_dts_batch_id",
                "_dts_task_id"
            ));
            if (includeScopeColumn) {
                used.add("_dts_scope_code");
            }
            if (includePeriodColumn) {
                used.add("_dts_period_code");
            }
            List<com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef> cols = new ArrayList<>();
            for (int i = 0; i < parsed.columns().size(); i++) {
                com.yuzhi.dts.ingestion.service.dto.ColumnInfo parsedCol = parsed.columns().get(i);
                String rawName = parsedCol.name();
                String preferredType = parsedCol.inferredType();
                if (alignConfigured) {
                    JsonNode cfgCol = configuredColumns.get(i);
                    String cfgName = cfgCol == null ? null : cfgCol.path("name").asText(null);
                    if (StringUtils.hasText(cfgName)) {
                        rawName = cfgName.trim();
                    }
                    String cfgType = cfgCol == null ? null : cfgCol.path("type").asText(null);
                    if (StringUtils.hasText(cfgType)
                        && !"string".equalsIgnoreCase(cfgType.trim())
                        && !"text".equalsIgnoreCase(cfgType.trim())
                        && !"varchar".equalsIgnoreCase(cfgType.trim())) {
                        preferredType = cfgType.trim();
                    }
                }
                String safeName = odsTableWriter.sanitizeColumnName(rawName, i, used);
                String sqlType = odsTableWriter.resolveSafeColumnSqlType(preferredType, parsed.rows(), i);
                cols.add(new com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef(safeName, sqlType));
            }
            cols.add(new com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef("_dts_source_file", "VARCHAR(500)"));
            cols.add(new com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef("_dts_file_hash", "VARCHAR(128)"));
            cols.add(new com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef("_dts_row_number", "INTEGER"));
            cols.add(new com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef("_dts_import_time", "TIMESTAMPTZ"));
            cols.add(new com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef("_dts_batch_id", "VARCHAR(128)"));
            cols.add(new com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef("_dts_task_id", "VARCHAR(64)"));
            if (includeScopeColumn) {
                cols.add(new com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef("_dts_scope_code", "VARCHAR(128)"));
            }
            if (includePeriodColumn) {
                cols.add(new com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ColumnDef("_dts_period_code", "VARCHAR(128)"));
            }

            Instant importTime = Instant.now();
            int bizCount = parsed.columns().size();
            List<List<Object>> landRows = new ArrayList<>(parsed.rows().size());
            int rowNo = 0;
            for (List<String> srcRow : parsed.rows()) {
                rowNo++;
                List<Object> row = new ArrayList<>(cols.size());
                for (int i = 0; i < bizCount; i++) {
                    row.add(srcRow != null && i < srcRow.size() ? srcRow.get(i) : null);
                }
                row.add(parsed.originalName());
                row.add(parsed.fileHash());
                row.add(rowNo);
                row.add(importTime);
                row.add(runningExecution.getBatchId());
                row.add(String.valueOf(taskId));
                if (includeScopeColumn) {
                    row.add(scopeCode);
                }
                if (includePeriodColumn) {
                    row.add(periodCode);
                }
                landRows.add(row);
            }

            boolean truncateAll = !appendMode && !replaceScopeMode && "recreate_existing".equalsIgnoreCase(landingMode);
            Map<String, Object> preDeleteFilter = new LinkedHashMap<>();
            if (replaceScopeMode) {
                preDeleteFilter.put("_dts_task_id", String.valueOf(taskId));
                preDeleteFilter.put("_dts_scope_code", scopeCode);
                if (StringUtils.hasText(periodCode)) {
                    preDeleteFilter.put("_dts_period_code", periodCode);
                }
            } else if (appendMode) {
                if (StringUtils.hasText(parsed.fileHash())) {
                    preDeleteFilter.put("_dts_file_hash", parsed.fileHash());
                    preDeleteFilter.put("_dts_task_id", String.valueOf(taskId));
                }
            } else if (!truncateAll) {
                preDeleteFilter.put("_dts_task_id", String.valueOf(taskId));
            }

            long written = odsTableWriter.writeRows(
                targetDataSourceId,
                targetTable,
                cols,
                landRows,
                truncateAll,
                preDeleteFilter,
                List.of(),
                com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter.ConflictMode.NONE
            );

            completeDirectFile(runtimeTask, taskId, executionId, parsed.fileType(), parsed.rows().size(), written, parsed.errorCount());
        } catch (Exception ex) {
            String failureMessage = extractFailureMessage(ex);
            log.error("Direct structured file execution failed task={} execution={}: {}", taskId, executionId, failureMessage, ex);
            txTemplate.executeWithoutResult(status -> executionRepository.findByIdForUpdate(executionId).ifPresent(current -> {
                if (statusEquals(current.getStatus(), "preparing") || statusEquals(current.getStatus(), "running")) {
                    markExecutionFailed(current, runtimeTask, failureMessage);
                }
            }));
        }
    }

    private void completeDirectFile(IngestionTask runtimeTask, Long taskId, Long executionId, String fileType,
                                    long rowsRead, long written, long rowsFailed) {
        IngestionExecution completed = txTemplate.execute(status ->
            finalizeDirectFileExecutionSuccess(taskId, executionId, rowsRead, written, rowsFailed)
        );
        if (completed != null) {
            if (rollbackRecoveryService != null) {
                rollbackRecoveryService.recordSuccessfulRevalidation(runtimeTask, completed);
            }
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("taskId", taskId);
            meta.put("executionId", executionId);
            meta.put("batchId", completed.getBatchId());
            meta.put("operator", resolveOperator(runtimeTask));
            meta.put("fileType", fileType);
            meta.put("rowsWritten", written);
            appendManagedFileLandingAuditMeta(runtimeTask, meta);
            auditService.auditAction("INGESTION_TASK_EXECUTE", AuditStage.SUCCESS, runtimeTask.getName(), meta);
            log.info(
                "Completed direct {} file execution {} for task {}: rowsRead={}, rowsWritten={}, rowsFailed={}",
                fileType,
                completed.getExecutionId(),
                taskId,
                rowsRead,
                written,
                rowsFailed
            );
        }
    }

    private IngestionExecution claimDirectFileExecution(Long taskId, Long executionId, UUID claimId) {
        IngestionExecution execution = executionRepository.findByIdForUpdate(executionId).orElse(null);
        if (execution == null
            || !statusEquals(execution.getStatus(), "preparing")
            || !java.util.Objects.equals(claimId, execution.getPreparationClaimId())) {
            return null;
        }
        IngestionTask canonicalTask = taskRepository.findById(taskId)
            .orElseThrow(() -> new IllegalStateException("文件接入任务不存在: " + taskId));
        requireActiveProductionTask(canonicalTask);
        boolean latestAttempt = !executionRepository.existsLaterAttempt(taskId, executionId);
        execution.setExecutionId("file-" + UUID.randomUUID().toString().substring(0, 8));
        execution.setStatus("running");
        execution.setStartTime(Instant.now());
        executionRepository.save(execution);
        if (latestAttempt) {
            canonicalTask.setLastExecutedAt(execution.getStartTime());
            canonicalTask.setLastExecutionStatus("running");
            taskRepository.save(canonicalTask);
        }
        return execution;
    }

    public List<ResLandingService.BatchItem> resBatch(UUID batch, String actor) {
        return resLandingService.batch(batch, actor);
    }

    public ResLandingService.CheckResult reconcileRes(long taskId, long executionId) {
        var task = taskRepository.findByIdForUpdate(taskId).orElseThrow();
        var execution = executionRepository.findByIdForUpdate(executionId).orElseThrow();
        if (!ResLandingService.isRes(task) || !task.getId().equals(execution.getTask().getId())
            || executionRepository.existsLaterAttempt(taskId, executionId) || statusEquals(task.getStatus(), "deleted")) {
            throw new IllegalStateException("请核对 RES 任务及最新执行编号");
        }
        boolean failed = statusEquals(execution.getStatus(), "failed") || statusEquals(execution.getStatus(), "error");
        if (!failed && !statusEquals(execution.getStatus(), "success")
            && !(statusEquals(execution.getStatus(), "running") && execution.getStartTime() != null
                && execution.getStartTime().isBefore(Instant.now().minusSeconds(300)))) {
            return new ResLandingService.CheckResult("VERIFYING", 0);
        }
        var result = resLandingService.reconcile(task, executionId, failed);
        if ("VERIFIED".equals(result.state()) && !statusEquals(execution.getStatus(), "success")) {
            finalizeDirectFileExecutionSuccess(taskId, executionId, result.rows(), result.rows(), 0);
        }
        return result;
    }

    private IngestionExecution finalizeDirectFileExecutionSuccess(
        Long taskId,
        Long executionId,
        long rowsRead,
        long rowsWritten,
        long rowsFailed
    ) {
        IngestionExecution execution = executionRepository.findByIdForUpdate(executionId).orElse(null);
        if (execution == null) {
            return null;
        }
        if (statusEquals(execution.getStatus(), "success")) {
            return execution;
        }
        IngestionTask canonicalTask = taskRepository.findById(taskId).orElse(null);
        if (execution.getFileSourceSnapshot() instanceof com.fasterxml.jackson.databind.node.ObjectNode source
            && "res".equals(source.path("fileType").asText())) {
            source.put("version", 1).put("contractVersion", 1).put("positionVerified", true)
                .put("rowNumberKind", "RES_PHYSICAL_LINE").put("parserVersion", "RES-01");
            source.remove("reason");
        }
        execution.setStatus("success");
        execution.setEndTime(Instant.now());
        execution.setRowsRead(rowsRead);
        execution.setRowsWritten(rowsWritten);
        execution.setRowsFailed(rowsFailed);
        execution.setErrorMessage(null);
        execution.setFailureCategory(null);
        execution.setFailureAdvice(null);
        execution.setNextRetryAt(null);
        markPostIngestionQualityPending(execution);
        executionRepository.save(execution);
        if (lineageDeliveryStore != null) {
            lineageDeliveryStore.enqueue(execution);
        }
        if (canonicalTask != null && !executionRepository.existsLaterAttempt(taskId, executionId)) {
            canonicalTask.setLastExecutedAt(execution.getEndTime());
            canonicalTask.setLastExecutionStatus("success");
            taskRepository.save(canonicalTask);
        }
        return execution;
    }

    boolean isDirectStructuredFileTask(IngestionTask task) {
        if (task == null) {
            return false;
        }
        JsonNode sourceConfig = task.getSourceConfig();
        boolean hasManagedFile = sourceConfig != null && sourceConfig.hasNonNull("_fileId");
        if (!hasManagedFile && !isFileSourceType(task.getSourceType())) {
            return false;
        }
        String resolved = normalizeUploadedFileType(resolveUploadedFileType(task));
        return "json".equals(resolved) || "log".equals(resolved) || "res".equals(resolved);
    }

    private String resolveDirectFileTargetTable(IngestionTask task) {
        if (task == null) {
            return null;
        }
        JsonNode sourceConfig = task.getSourceConfig();
        if (sourceConfig != null) {
            String fromLanding = sourceConfig.path("_fileLanding").path("targetTable").asText(null);
            if (StringUtils.hasText(fromLanding)) {
                return fromLanding.trim();
            }
        }
        JsonNode mappings = task.getTableMapping();
        if (mappings != null && mappings.isArray() && !mappings.isEmpty()) {
            String fromMapping = mappings.get(0).path("target").asText(null);
            if (StringUtils.hasText(fromMapping)) {
                return fromMapping.trim();
            }
        }
        JsonNode destinationConfig = task.getDestinationConfig();
        if (destinationConfig != null) {
            JsonNode tableNode = destinationConfig.get("table");
            if (tableNode != null && tableNode.isArray() && !tableNode.isEmpty()) {
                String fromDest = tableNode.get(0).asText(null);
                if (StringUtils.hasText(fromDest)) {
                    return fromDest.trim();
                }
            } else if (tableNode != null && tableNode.isTextual() && StringUtils.hasText(tableNode.asText())) {
                return tableNode.asText().trim();
            }
        }
        return null;
    }

    private UUID resolveDirectFileTargetDataSourceId(IngestionTask task) {
        if (task == null || task.getDestinationConfig() == null) {
            return null;
        }
        JsonNode dest = task.getDestinationConfig();
        for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
            String raw = dest.path(key).asText(null);
            if (StringUtils.hasText(raw)) {
                try {
                    return UUID.fromString(raw.trim());
                } catch (IllegalArgumentException ignored) {
                    // Ignore malformed candidate and fall through.
                }
            }
        }
        return null;
    }

    private void executeKafkaTriggerPhase(Long taskId, Long executionId, TriggerPreparationWork work) {
        IngestionTask runtimeTask = work.task();
        UUID claimId = work.execution().getPreparationClaimId();
        try {
            IngestionExecution runningExecution = txTemplate.execute(status -> claimKafkaExecution(taskId, executionId, claimId));
            if (runningExecution == null) {
                return;
            }
            if (kafkaIngestionService == null) {
                throw new IllegalStateException("Kafka 采集服务未就绪");
            }
            com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService.KafkaPullRequest pullRequest =
                buildKafkaPullRequest(taskId, runtimeTask);
            com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService.KafkaPullResult pullResult =
                kafkaIngestionService.pullBatch(pullRequest);
            if (pullResult == null) {
                throw new IllegalStateException("Kafka 微批拉取未返回结果");
            }
            if (!pullResult.success()) {
                String failureMessage = StringUtils.hasText(pullResult.errorSummary())
                    ? pullResult.errorSummary().trim()
                    : "Kafka 微批拉取失败" + (StringUtils.hasText(pullResult.errorCode()) ? " (" + pullResult.errorCode() + ")" : "");
                txTemplate.executeWithoutResult(status -> executionRepository.findByIdForUpdate(executionId).ifPresent(current -> {
                    if (statusEquals(current.getStatus(), "preparing") || statusEquals(current.getStatus(), "running")) {
                        current.setRowsRead(pullResult.fetchedRows());
                        current.setRowsWritten(pullResult.writtenRows());
                        current.setRowsFailed((long) pullResult.errorRows());
                        markExecutionFailed(current, runtimeTask, failureMessage);
                    }
                }));
                Map<String, Object> failMeta = new LinkedHashMap<>();
                failMeta.put("taskId", taskId);
                failMeta.put("executionId", executionId);
                failMeta.put("batchId", runningExecution.getBatchId());
                failMeta.put("operator", resolveOperator(runtimeTask));
                if (StringUtils.hasText(pullResult.topic())) {
                    failMeta.put("topic", pullResult.topic());
                }
                if (StringUtils.hasText(pullResult.targetTable())) {
                    failMeta.put("targetTable", pullResult.targetTable());
                }
                failMeta.put("error", failureMessage);
                auditService.auditAction("INGESTION_TASK_EXECUTE", AuditStage.FAIL, runtimeTask.getName(), failMeta);
                return;
            }

            long rowsRead = pullResult.fetchedRows();
            long rowsWritten = pullResult.writtenRows();
            long rowsFailed = pullResult.errorRows();
            IngestionExecution completed = txTemplate.execute(status ->
                finalizeDirectFileExecutionSuccess(taskId, executionId, rowsRead, rowsWritten, rowsFailed)
            );
            if (completed != null) {
                if (rollbackRecoveryService != null) {
                    rollbackRecoveryService.recordSuccessfulRevalidation(runtimeTask, completed);
                }
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("taskId", taskId);
                meta.put("executionId", executionId);
                meta.put("batchId", completed.getBatchId());
                meta.put("operator", resolveOperator(runtimeTask));
                if (StringUtils.hasText(pullResult.topic())) {
                    meta.put("topic", pullResult.topic());
                }
                if (StringUtils.hasText(pullResult.targetTable())) {
                    meta.put("targetTable", pullResult.targetTable());
                }
                meta.put("rowsRead", rowsRead);
                meta.put("rowsWritten", rowsWritten);
                meta.put("rowsFailed", rowsFailed);
                auditService.auditAction("INGESTION_TASK_EXECUTE", AuditStage.SUCCESS, runtimeTask.getName(), meta);
                log.info(
                    "Completed Kafka micro-batch execution {} for task {}: topic={}, targetTable={}, rowsRead={}, rowsWritten={}, rowsFailed={}",
                    completed.getExecutionId(),
                    taskId,
                    pullResult.topic(),
                    pullResult.targetTable(),
                    rowsRead,
                    rowsWritten,
                    rowsFailed
                );
            }
        } catch (Exception ex) {
            String failureMessage = extractFailureMessage(ex);
            log.error("Kafka micro-batch execution failed task={} execution={}: {}", taskId, executionId, failureMessage, ex);
            txTemplate.executeWithoutResult(status -> executionRepository.findByIdForUpdate(executionId).ifPresent(current -> {
                if (statusEquals(current.getStatus(), "preparing") || statusEquals(current.getStatus(), "running")) {
                    markExecutionFailed(current, runtimeTask, failureMessage);
                }
            }));
        }
    }

    private IngestionExecution claimKafkaExecution(Long taskId, Long executionId, UUID claimId) {
        IngestionExecution execution = executionRepository.findByIdForUpdate(executionId).orElse(null);
        if (execution == null
            || !statusEquals(execution.getStatus(), "preparing")
            || !java.util.Objects.equals(claimId, execution.getPreparationClaimId())) {
            return null;
        }
        IngestionTask canonicalTask = taskRepository.findById(taskId)
            .orElseThrow(() -> new IllegalStateException("Kafka 接入任务不存在: " + taskId));
        requireActiveProductionTask(canonicalTask);
        boolean latestAttempt = !executionRepository.existsLaterAttempt(taskId, executionId);
        execution.setExecutionId("kafka-" + UUID.randomUUID().toString().substring(0, 8));
        execution.setStatus("running");
        execution.setStartTime(Instant.now());
        executionRepository.save(execution);
        if (latestAttempt) {
            canonicalTask.setLastExecutedAt(execution.getStartTime());
            canonicalTask.setLastExecutionStatus("running");
            taskRepository.save(canonicalTask);
        }
        return execution;
    }

    private com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService.KafkaPullRequest buildKafkaPullRequest(
        Long taskId,
        IngestionTask task
    ) {
        JsonNode sourceConfig = task.getSourceConfig();
        String topic = sourceConfigText(sourceConfig, "topic", "topicName");
        if (!StringUtils.hasText(topic)) {
            JsonNode mappings = task.getTableMapping();
            if (mappings != null && mappings.isArray() && !mappings.isEmpty()) {
                String fromMapping = mappings.get(0).path("source").asText(null);
                if (StringUtils.hasText(fromMapping)) {
                    topic = fromMapping.trim();
                }
            }
        }
        String targetTable = sourceConfigText(sourceConfig, "targetTable", "odsTable");
        if (!StringUtils.hasText(targetTable)) {
            targetTable = resolveDirectFileTargetTable(task);
        }
        Integer maxBatchSize = resolveInteger(sourceConfigText(sourceConfig, "maxBatchSize"));
        Integer pollTimeoutMs = resolveInteger(sourceConfigText(sourceConfig, "pollTimeoutMs", "timeoutMs"));
        String dataFormat = sourceConfigText(sourceConfig, "dataFormat", "format");
        List<String> primaryKeyColumns = extractKafkaPrimaryKeyColumns(sourceConfig);

        com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService.KafkaConnectionConfig connection =
            new com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService.KafkaConnectionConfig(
                task.getSourceDataSourceId(),
                sourceConfigText(sourceConfig, "bootstrapServers", "bootstrap_servers", "brokers"),
                topic,
                sourceConfigText(sourceConfig, "consumerGroup", "groupId"),
                sourceConfigText(sourceConfig, "securityProtocol"),
                sourceConfigText(sourceConfig, "saslMechanism"),
                sourceConfigText(sourceConfig, "saslUsername"),
                null,
                sourceConfigText(sourceConfig, "autoOffsetReset"),
                pollTimeoutMs,
                sourceConfigText(sourceConfig, "sslTruststoreLocation", "ssl.truststore.location"),
                null,
                sourceConfigText(sourceConfig, "sslKeystoreLocation", "ssl.keystore.location"),
                null,
                null,
                sourceConfigText(sourceConfig, "sslEndpointIdentificationAlgorithm", "ssl.endpoint.identification.algorithm")
            );
        return new com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService.KafkaPullRequest(
            taskId,
            connection,
            targetTable,
            resolveDirectFileTargetDataSourceId(task),
            maxBatchSize,
            pollTimeoutMs,
            dataFormat,
            primaryKeyColumns
        );
    }

    private List<String> extractKafkaPrimaryKeyColumns(JsonNode sourceConfig) {
        if (sourceConfig == null || !sourceConfig.isObject()) {
            return List.of();
        }
        JsonNode node = sourceConfig.get("primaryKeyColumns");
        if (node == null || node.isNull()) {
            node = sourceConfig.get("primaryKey");
        }
        if (node == null || node.isNull()) {
            return List.of();
        }
        List<String> keys = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (item != null && !item.isNull()) {
                    String text = item.asText("").trim();
                    if (StringUtils.hasText(text)) {
                        keys.add(text);
                    }
                }
            }
        } else if (node.isTextual()) {
            for (String part : node.asText("").split("[,;，\\n]+")) {
                String trimmed = part.trim();
                if (StringUtils.hasText(trimmed)) {
                    keys.add(trimmed);
                }
            }
        }
        return keys;
    }

    boolean isKafkaTask(IngestionTask task) {
        if (task == null) {
            return false;
        }
        if (com.yuzhi.dts.ingestion.service.etl.mq.KafkaSourceConnector.isKafkaSourceType(task.getSourceType())) {
            return true;
        }
        String syncMode = task.getSyncMode();
        if (StringUtils.hasText(syncMode) && "kafka_stream".equalsIgnoreCase(syncMode.trim())) {
            return true;
        }
        JsonNode srcCfg = task.getSourceConfig();
        if (srcCfg != null && srcCfg.isObject()) {
            String connectorType = sourceConfigText(srcCfg, "connectorType", "sourceCategory");
            if (com.yuzhi.dts.ingestion.service.etl.mq.KafkaSourceConnector.isKafkaSourceType(connectorType)) {
                return true;
            }
        }
        return false;
    }

    private ApiExecutionWork loadApiExecutionWork(Long taskId, Long executionId) {
        IngestionExecution execution = executionRepository.findById(executionId).orElse(null);
        IngestionTask canonicalTask = taskRepository.findById(taskId).orElse(null);
        if (execution == null || canonicalTask == null) {
            return null;
        }
        IngestionTask runtime = materializeApiRuntimeTask(canonicalTask, execution);
        return isApiSourceTask(runtime)
            ? new ApiExecutionWork(runtime, copyApiExecution(execution))
            : null;
    }

    private void executeApiTriggerPhase(ApiExecutionWork initialWork) {
        Long taskId = initialWork.task().getId();
        Long executionId = initialWork.execution().getId();
        IngestionTask runtimeTask = initialWork.task();
        IngestionExecution attemptedExecution = null;
        boolean executionSucceeded = false;
        boolean targetCommitted = false;
        try {
            ApiExecutionWork claimed = txTemplate.execute(status -> claimApiExecution(taskId, executionId));
            if (claimed == null) {
                throw new IllegalStateException("API execution claim returned no result");
            }
            runtimeTask = claimed.task();
            IngestionExecution runtimeExecution = claimed.execution();
            attemptedExecution = runtimeExecution;
            com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource source = resolveSource(runtimeTask, null);
            ApiIngestionResult result = runApiIngestionPlan(runtimeTask, runtimeExecution, source);
            targetCommitted = true;

            IngestionTask completedTask = runtimeTask;
            IngestionExecution completedExecution = txTemplate.execute(status ->
                finalizeApiExecutionSuccess(taskId, executionId, runtimeExecution, result)
            );
            if (completedExecution == null) {
                throw new IllegalStateException("API execution finalizer returned no result");
            }
            executionSucceeded = true;
            if (rollbackRecoveryService != null) {
                rollbackRecoveryService.recordSuccessfulRevalidation(completedTask, completedExecution);
            }
            auditApiExecution(completedTask, completedExecution, true, null);
            log.info("Completed API execution {} for task ID: {}", completedExecution.getExecutionId(), taskId);
        } catch (Exception ex) {
            String failureMessage = extractFailureMessage(ex);
            String integrationFailure = integrationFailureMessage(ex);
            if (executionSucceeded) {
                if (integrationFailure != null) {
                    log.warn("[api-execution] post-success hook failed for task {}: {}", taskId, failureMessage);
                } else {
                    log.warn("[api-execution] post-success hook failed for task {}: {}", taskId, failureMessage, ex);
                }
                return;
            }
            if (targetCommitted || hasUnconfirmedApiCommit(ex)) {
                txTemplate.executeWithoutResult(status -> markApiCommitPending(taskId, executionId));
                log.warn("event=api_commit_pending task={} execution={} error_type={}",
                    taskId, executionId, ex.getClass().getSimpleName());
                return;
            }
            IngestionTask failedTask = runtimeTask;
            String replayKey = attemptedExecution == null ? null : ApiRequestReplayPolicy.recordedKey(attemptedExecution.getRuntimeControlSnapshot());
            IngestionExecution failedExecution = txTemplate.execute(status ->
                finalizeApiExecutionFailure(taskId, executionId, failedTask, failureMessage, replayKey)
            );
            if (failedExecution != null && !statusEquals(failedExecution.getStatus(), "cancel_requested")
                && !statusEquals(failedExecution.getStatus(), "cancelled")) {
                auditApiExecution(failedTask, failedExecution, false, failureMessage);
            }
            if (integrationFailure != null) {
                log.error("[api-execution] failed for task {}: {}", taskId, failureMessage);
            } else {
                log.error("[api-execution] failed for task {}: {}", taskId, failureMessage, ex);
            }
        }
    }

    private ApiExecutionWork claimApiExecution(Long taskId, Long executionId) {
        IngestionExecution execution = entityManager.find(
            IngestionExecution.class,
            executionId,
            LockModeType.PESSIMISTIC_WRITE
        );
        if (execution == null) {
            throw new IllegalStateException("API execution not found: " + executionId);
        }
        IngestionTask canonicalTask = taskRepository.findById(taskId)
            .orElseThrow(() -> new IllegalStateException("API ingestion task not found: " + taskId));
        entityManager.refresh(canonicalTask, LockModeType.PESSIMISTIC_WRITE);
        requireActiveProductionTask(canonicalTask);
        boolean latestAttempt = !executionRepository.existsLaterAttempt(taskId, executionId);
        if (!statusEquals(execution.getStatus(), "preparing")) {
            throw new IllegalStateException("API execution is not claimable: " + execution.getStatus());
        }
        IngestionTask runtime = materializeApiRuntimeTask(canonicalTask, execution);
        if (!isApiSourceTask(runtime)) {
            throw new IllegalStateException("Execution revision is not an API ingestion task");
        }
        execution.setExecutionId("api-" + UUID.randomUUID().toString().substring(0, 8));
        execution.setRuntimeControlSnapshot(OBJECT_MAPPER.createObjectNode().put("apiCommitReceiptVersion", 1));
        if (execution.getPreparationClaimId() == null) execution.setPreparationClaimId(UUID.randomUUID());
        execution.setStatus("running");
        execution.setStartTime(Instant.now());
        executionRepository.save(execution);
        if (latestAttempt) {
            canonicalTask.setLastExecutedAt(execution.getStartTime());
            canonicalTask.setLastExecutionStatus("running");
            taskRepository.save(canonicalTask);
        }
        return new ApiExecutionWork(runtime, copyApiExecution(execution));
    }

    private IngestionTask materializeApiRuntimeTask(IngestionTask canonicalTask, IngestionExecution execution) {
        if (accessContractService == null) {
            return canonicalTask;
        }
        IngestionTask runtime = accessContractService.materializeExecutionTask(
            canonicalTask,
            execution.getTaskRevisionId()
        );
        return runtime == null ? canonicalTask : runtime;
    }

    private record JdbcIncrementalWork(IngestionTask task, IngestionExecution execution,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource source) {}

    private JdbcIncrementalWork loadJdbcIncrementalWork(Long taskId, Long executionId) {
        var execution = executionRepository.findById(executionId).orElse(null);
        var canonical = taskRepository.findById(taskId).orElse(null);
        if (execution == null || canonical == null || !statusEquals(execution.getStatus(), "preparing") ||
            isBackfillExecution(execution)) return null;
        var task = accessContractService == null ? snapshot(canonical)
            : accessContractService.materializeExecutionTask(canonical, execution.getTaskRevisionId());
        return "incremental".equalsIgnoreCase(task.getSyncMode())
            ? new JdbcIncrementalWork(task, execution, null) : null;
    }

    private boolean saveIncrementalReadSnapshot(Long taskId, Long executionId, IngestionExecution prepared) {
        var execution = executionRepository.findByIdForUpdate(executionId).orElse(null);
        if (execution == null || !statusEquals(execution.getStatus(), "preparing")) return false;
        var task = taskRepository.findById(taskId).orElseThrow(() -> new IllegalStateException("任务不存在"));
        requireActiveProductionTask(task);
        if (execution.getIncrementalReadSnapshot() != null) return true;
        execution.setIncrementalReadSnapshot(prepared.getIncrementalReadSnapshot());
        execution.setSourceTables(prepared.getSourceTables());
        execution.setTargetTables(prepared.getTargetTables());
        execution.setTargetDatasetId(prepared.getTargetDatasetId());
        executionRepository.saveAndFlush(execution);
        return true;
    }

    private record TriggerPreparationWork(IngestionTask task, IngestionExecution execution) {}

    private TriggerPreparationWork claimTriggerPreparation(Long taskId, Long executionId, JdbcIncrementalWork prepared) {
        IngestionExecution execution = executionRepository.findByIdForUpdate(executionId).orElse(null);
        if (execution == null || !statusEquals(execution.getStatus(), "preparing") || execution.getPreparationClaimId() != null) {
            return null;
        }
        if (execution.getAdmissionSnapshot() != null && !resourceAdmission.dispatch(execution)) return null;
        IngestionTask canonical = taskRepository.findById(taskId).orElseThrow(() -> new IllegalStateException("任务不存在"));
        requireActiveProductionTask(canonical);
        IngestionTask task = prepared != null ? prepared.task() : accessContractService == null
            ? snapshot(canonical) : accessContractService.materializeExecutionTask(canonical, execution.getTaskRevisionId());
        execution.setPreparationClaimId(UUID.randomUUID());
        execution.setPreparationClaimedAt(Instant.now());
        executionRepository.saveAndFlush(execution);
        return new TriggerPreparationWork(task, execution);
    }

    @Autowired
    private com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeControl runtimeControl;

    private void doExecuteAirflowTriggerPhase(
        Long taskId, Long executionId, GovernancePolicy policy, JdbcIncrementalWork prepared,
        TriggerPreparationWork work
    ) {
        IngestionExecution execution = work.execution();
        IngestionTask task = work.task();
        UUID claimId = execution.getPreparationClaimId();
        boolean triggerAttempted = false;
        String runId = "ingestion_execution_" + executionId;
        try {
            final Map<String, Object> conf;
            try {
                requireActiveProductionTask(task);
                if (!isAirflowEnabled(task))
                    throw new IllegalStateException("INGESTION_EXECUTOR_REQUIRED：采集执行器未启用，本次作业未启动");
                if (prepared == null) restrictFailedRetryScope(task, execution);
                if (!isTriggerPreparationActive(executionId, claimId)) return;
                verifyManagedFileTask(task, true);
                var source = prepared == null ? resolveSource(task, null) : prepared.source();
                Map<String, Object> readerOverrides = isBackfillExecution(execution)
                    ? incrementalSyncService.buildBackfillReaderRuntimeOverrides(task, source, execution.getBackfillColumn(),
                        execution.getBackfillWindowStart(), execution.getBackfillWindowEnd())
                    : incrementalSyncService.buildReaderRuntimeOverrides(task, source, execution);
                boolean managedFileCandidate = atomicModelRefresh.managedFileCandidate(task);
                boolean sharedDbCandidate = !managedFileCandidate && atomicModelRefresh.sharedDatabaseCandidate(task);
                if (managedFileCandidate || sharedDbCandidate) {
                    targetTableProvisioner.ensureTargetTables(task, source == null ? null : source.readerConfig(), execution);
                    if (atomicModelRefresh.managedFileBinding(execution) != null
                        || !atomicModelRefresh.sharedDatabaseBindings(execution).isEmpty()) {
                        Boolean bound = txTemplate.execute(status -> savePreparedFileTarget(execution));
                        if (!Boolean.TRUE.equals(bound)) {
                            completeCancelledPreparation(executionId, claimId, task);
                            return;
                        }
                    }
                }
                task = prepareExecutionAddaxJob(task, source, readerOverrides, buildExecutionRuntimeContext(task, execution), execution);
                boolean hasStagedTarget = atomicModelRefresh.managedFileBinding(execution) != null
                    || !atomicModelRefresh.sharedDatabaseBindings(execution).isEmpty();
                execution.setDroppedTables(!hasStagedTarget ? resolveDroppedTables(task) : null);
                if (!isTriggerPreparationActive(executionId, claimId)) return;
                if (!managedFileCandidate && !sharedDbCandidate && (!isFileSourceType(task.getSourceType()) || hasManagedFileLanding(task)
                    || com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.isBound(task))) {
                    targetTableProvisioner.ensureTargetTables(task, source == null ? null : source.readerConfig(), execution);
                }
                if (atomicModelRefresh.requiresCommitRecovery(task, execution)) atomicModelRefresh.prepare(task, execution);
                addaxJobService.resolveWriterColumnsIfNeeded(task.getAddaxJobPath(), task, execution);
                captureExecutionArtifacts(execution, List.of(new com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeArtifactService.Artifact(
                    "job", java.nio.file.Path.of(task.getAddaxJobPath()))));
                if (!isTriggerPreparationActive(executionId, claimId)) return;
                if (!isAirflowEnabled(task))
                    throw new IllegalStateException("INGESTION_EXECUTOR_REQUIRED：采集执行器已停用，本次作业未提交执行");
                task = prepareExecutionDag(task, execution);
                conf = buildAirflowExecutionConf(task, execution, policy);
                execution.setRuntimeControlSnapshot(airflowDagService.runtimeControlSnapshot(task, runId));
                if (execution.getRuntimeControlSnapshot() instanceof com.fasterxml.jackson.databind.node.ObjectNode snapshot)
                    snapshot.put("requiresCommitRecovery", atomicModelRefresh.requiresCommitRecovery(task, execution));
                final IngestionTask intentTask = task;
                Boolean saved = txTemplate.execute(status -> saveTriggerIntent(intentTask, execution, runId));
                if (!Boolean.TRUE.equals(saved)) return;
                if (execution.getRuntimeControlSnapshot() != null) {
                    runtimeControl.publish(execution.getRuntimeControlSnapshot());
                    conf.put("dts_stop_protocol", 1);
                }
                if (!isTriggerPreparationActive(executionId, claimId)) return;
            } catch (Exception failure) {
                log.error("event=execution_preparation_failed execution={}", executionId, failure);
                failTriggerPreparation(executionId, claimId, task, extractFailureMessage(failure));
                return;
            }
            final IngestionTask launchTask = task;
            triggerAttempted = true;
            Map<String, Object> result;
            try {
                result = airflowAdapter.triggerIfRequested(
                    new AirflowAdapter.AirflowRequest(true, launchTask.getAirflowDagId(), null, null, null), conf, true, runId
                );
            } catch (RuntimeException failure) {
                recordUnconfirmedTrigger(executionId, claimId, extractFailureMessage(failure));
                return;
            }
            String resultStatus = result == null ? null : toText(result.get("status"));
            if (!"triggered".equalsIgnoreCase(resultStatus)) {
                if ("failed".equalsIgnoreCase(resultStatus)) {
                    triggerAttempted = false; // A definite rejection confirms that this request launched no run.
                    String detail = toText(result.get("message"));
                    failTriggerPreparation(executionId, claimId, launchTask,
                        "Airflow 触发失败" + (StringUtils.hasText(detail) ? "：" + detail : ""));
                } else {
                    recordUnconfirmedTrigger(executionId, claimId, result == null ? null : toText(result.get("message")));
                }
                return;
            }
            IngestionExecution started = txTemplate.execute(status -> saveTriggerRunning(execution));
            if (started == null) return;
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("taskId", taskId);
            meta.put("executionId", executionId);
            meta.put("batchId", started.getBatchId());
            meta.put("operator", resolveOperator(launchTask));
            appendManagedFileLandingAuditMeta(launchTask, meta);
            auditService.auditAction("INGESTION_TASK_EXECUTE", AuditStage.SUCCESS, launchTask.getName(), meta);
            log.info("event=execution_trigger_confirmed execution={} runtime={} status={}", executionId, started.getExecutionId(), started.getStatus());
        } finally {
            if (!triggerAttempted) completeCancelledPreparation(executionId, claimId, task);
        }
    }

    private boolean isTriggerPreparationActive(Long executionId, UUID claimId) {
        return Boolean.TRUE.equals(txTemplate.execute(status -> executionRepository.findByIdForUpdate(executionId)
            .map(current -> {
                if (!statusEquals(current.getStatus(), "preparing")
                    || !java.util.Objects.equals(claimId, current.getPreparationClaimId())) return false;
                requireActiveProductionTask(current.getTask());
                return true;
            }).orElse(false)));
    }

    private Map<String, Object> buildAirflowExecutionConf(IngestionTask task, IngestionExecution execution, GovernancePolicy policy) {
        String jobPath = addaxJobService.toContainerJobPath(task.getAddaxJobPath());
        if (!StringUtils.hasText(jobPath)) throw new IllegalStateException("Addax 作业路径无效，请先重建作业");
        Map<String, Object> conf = new LinkedHashMap<>();
        conf.put("job_path", jobPath);
        conf.put("task_id", task.getId());
        conf.put("task_name", StringUtils.hasText(task.getName()) ? task.getName() : "task-" + task.getId());
        conf.put("batch_id", execution.getBatchId());
        conf.put("ingestion_execution_id", execution.getId());
        if (StringUtils.hasText(policy.priority())) conf.put("priority", policy.priority());
        if (StringUtils.hasText(policy.rejectPolicy())) conf.put("reject_policy", policy.rejectPolicy());
        if (StringUtils.hasText(policy.projectKey())) conf.put("project_key", policy.projectKey());
        if (isBackfillExecution(execution)) {
            conf.put("backfill_column", execution.getBackfillColumn());
            conf.put("backfill_window_start", execution.getBackfillWindowStart().toString());
            conf.put("backfill_window_end", execution.getBackfillWindowEnd().toString());
        }
        return conf;
    }

    private boolean hasModelTarget(JsonNode destinationConfig) {
        return destinationConfig != null
            && destinationConfig.hasNonNull("modelTarget")
            && destinationConfig.get("modelTarget").isObject()
            && !destinationConfig.get("modelTarget").isEmpty();
    }

    private void assertTargetsNotSystemOrInternal(IngestionTask task) {
        if (task == null) {
            return;
        }
        var resolver = new com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver();
        for (var target : resolver.resolveTaskTargets(task)) {
            if (com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver.isForbiddenSystemOrInternal(
                target.effectiveSchema(), target.tableName()
            )) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver.forbiddenSystemOrInternalReason(
                        target.effectiveSchema(), target.tableName()
                    )
                );
            }
        }
    }

    private boolean savePreparedFileTarget(IngestionExecution prepared) {
        var current = executionRepository.findByIdForUpdate(prepared.getId()).orElseThrow();
        if (!statusEquals(current.getStatus(), "preparing")
            || !java.util.Objects.equals(current.getPreparationClaimId(), prepared.getPreparationClaimId())) return false;
        JsonNode frozen = atomicModelRefresh.managedFileBinding(current);
        JsonNode proposed = atomicModelRefresh.managedFileBinding(prepared);
        if (frozen != null && !frozen.equals(proposed)) throw new IllegalStateException("FILE_TARGET_BINDING_ALREADY_FROZEN");
        List<JsonNode> frozenDb = atomicModelRefresh.sharedDatabaseBindings(current);
        List<JsonNode> proposedDb = atomicModelRefresh.sharedDatabaseBindings(prepared);
        if (!frozenDb.isEmpty() && !frozenDb.equals(proposedDb)) throw new IllegalStateException("DB_SHARED_TARGET_BINDING_ALREADY_FROZEN");
        current.setTargetTables(prepared.getTargetTables().deepCopy());
        executionRepository.saveAndFlush(current);
        return true;
    }

    private boolean saveTriggerIntent(IngestionTask task, IngestionExecution prepared, String runId) {
        IngestionExecution current = executionRepository.findByIdForUpdate(prepared.getId()).orElseThrow();
        if (!statusEquals(current.getStatus(), "preparing")
            || !java.util.Objects.equals(current.getPreparationClaimId(), prepared.getPreparationClaimId())) return false;
        requireActiveProductionTask(current.getTask());
        current.setAirflowDagId(task.getAirflowDagId());
        current.setExecutionId(runId);
        current.setRuntimeControlSnapshot(prepared.getRuntimeControlSnapshot());
        current.setStartTime(Instant.now());
        current.setDroppedTables(prepared.getDroppedTables());
        current.setSourceTables(prepared.getSourceTables());
        current.setTargetTables(prepared.getTargetTables());
        current.setTargetDatasetId(prepared.getTargetDatasetId());
        executionRepository.saveAndFlush(current);
        return true;
    }

    private IngestionExecution saveTriggerRunning(IngestionExecution prepared) {
        IngestionExecution current = executionRepository.findByIdForUpdate(prepared.getId()).orElseThrow();
        if (!java.util.Objects.equals(current.getPreparationClaimId(), prepared.getPreparationClaimId())) return null;
        if (!statusEquals(current.getStatus(), "preparing") && !statusEquals(current.getStatus(), "cancel_requested")) return null;
        boolean latestAttempt = !executionRepository.existsLaterAttempt(current.getTask().getId(), current.getId());
        if (!statusEquals(current.getStatus(), "cancel_requested")) current.setStatus("running");
        if (current.getStartTime() == null) current.setStartTime(Instant.now());
        executionRepository.save(current);
        IngestionTask canonical = current.getTask();
        if (latestAttempt) {
            canonical.setLastExecutedAt(current.getStartTime());
            canonical.setLastExecutionStatus(current.getStatus());
            taskRepository.save(canonical);
        }
        return current;
    }

    private void failTriggerPreparation(Long executionId, UUID claimId, IngestionTask runtimeTask, String message) {
        txTemplate.executeWithoutResult(status -> {
            IngestionExecution current = executionRepository.findByIdForUpdate(executionId).orElse(null);
            if (current == null || !statusEquals(current.getStatus(), "preparing")
                || !java.util.Objects.equals(claimId, current.getPreparationClaimId())) return;
            markExecutionFailed(current, runtimeTask == null ? current.getTask() : runtimeTask, message);
            cleanUnlaunchedFileStageAfterCommit(runtimeTask, current);
        });
    }

    private void recordUnconfirmedTrigger(Long executionId, UUID claimId, String detail) {
        log.warn("event=execution_trigger_unconfirmed execution={} detail={}", executionId, detail);
        txTemplate.executeWithoutResult(status -> {
            IngestionExecution current = executionRepository.findByIdForUpdate(executionId).orElseThrow();
            if (!statusEquals(current.getStatus(), "preparing")
                || !java.util.Objects.equals(claimId, current.getPreparationClaimId())) return;
            current.setErrorMessage("AIRFLOW_TRIGGER_UNCONFIRMED：触发结果尚未确认，已保留运行标识供后台核实");
            executionRepository.save(current);
        });
    }

    private void completeCancelledPreparation(Long executionId, UUID claimId, IngestionTask runtimeTask) {
        txTemplate.executeWithoutResult(status -> {
            IngestionExecution current = executionRepository.findByIdForUpdate(executionId).orElse(null);
            if (current == null || !statusEquals(current.getStatus(), "cancel_requested")
                || !java.util.Objects.equals(claimId, current.getPreparationClaimId())) return;
            // Exiting preparation is proof only before a launch identity/API worker has been published.
            // Once published, the stop/target-commit observers own the terminal result.
            if (current.getRuntimeControlSnapshot() != null || current.getStartTime() != null) return;
            current.setStatus("cancelled");
            current.setEndTime(Instant.now());
            current.setErrorMessage(null);
            executionRepository.save(current);
            if (!executionRepository.existsLaterAttempt(current.getTask().getId(), current.getId())) {
                current.getTask().setLastExecutionStatus("cancelled");
                taskRepository.save(current.getTask());
            }
            cleanUnlaunchedFileStageAfterCommit(runtimeTask, current);
        });
    }

    private void cleanUnlaunchedFileStageAfterCommit(IngestionTask runtimeTask, IngestionExecution execution) {
        if (atomicModelRefresh.managedFileBinding(execution) == null) return;
        Long executionId = execution.getId();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    atomicModelRefresh.cleanup(runtimeTask, executionId);
                } catch (Exception failure) {
                    // The terminal result is committed. Leave the identifiable stage for investigation.
                    log.warn("event=model_refresh_stage_cleanup_failed execution={} cause={}",
                        executionId, failure.getClass().getSimpleName());
                }
            }
        });
    }

    private void restrictFailedRetryScope(IngestionTask task, IngestionExecution execution) {
        if (!"FAILED_ONLY".equals(execution.getTriggerMode()) || execution.getParentExecutionId() == null) return;
        IngestionExecution parent = executionRepository.findById(execution.getParentExecutionId())
            .orElseThrow(() -> new IllegalStateException("失败重试的原执行记录不存在"));
        JsonNode mappings = task.getTableMapping();
        if (mappings == null || !mappings.isArray() || mappings.isEmpty() ||
            !StringUtils.hasText(parent.getAirflowDagId()) || !StringUtils.hasText(parent.getExecutionId())) {
            throw new IllegalStateException("缺少原执行的表级结果，无法确定失败范围，请选择整批重跑");
        }
        List<Map<String, Object>> instances = airflowClient.listTaskInstances(parent.getAirflowDagId(), parent.getExecutionId())
            .orElseThrow(() -> new IllegalStateException("暂时无法读取原执行的表级结果，请稍后重试"));
        Set<String> failed = new java.util.LinkedHashSet<>();
        for (Map<String, Object> instance : instances) {
            String state = toText(instance.get("state"));
            if (state != null && Set.of("failed", "error", "upstream_failed").contains(state.toLowerCase(java.util.Locale.ROOT))) {
                String id = toText(instance.get("task_id"));
                if (StringUtils.hasText(id)) failed.add(id);
            }
        }
        List<String> targets = addaxJobService.resolveMappedTargetTables(task);
        if (targets.size() != mappings.size()) {
            throw new IllegalStateException("目标表与映射数量不一致，请选择整批重跑");
        }
        if (targets.stream().map(table -> airflowDagService.taskIdsForTables(List.of(table)).get(0)).distinct().count() != targets.size()) {
            throw new IllegalStateException("目标表对应的执行节点名称存在歧义，请选择整批重跑");
        }
        List<String> ids = airflowDagService.taskIdsForTables(targets);
        List<Integer> selected = new ArrayList<>();
        Set<String> matched = new java.util.LinkedHashSet<>();
        for (int i = 0; i < ids.size(); i++) {
            if (failed.contains(ids.get(i))) { selected.add(i); matched.add(ids.get(i)); }
        }
        if (selected.isEmpty() || !matched.containsAll(failed.stream().filter(id -> id.startsWith("addax_")).toList())) {
            throw new IllegalStateException("原失败节点无法匹配当前表映射，请选择整批重跑");
        }
        addaxJobService.restrictRuntimeTables(task, selected);
        IngestionExecutionLineageSnapshot.apply(execution, task);
        log.info("Failed-only retry execution={} parent={} selectedTables={} totalTables={}",
            execution.getId(), parent.getId(), selected.size(), mappings.size());
    }

    private void markExecutionFailed(IngestionExecution execution, IngestionTask task, String failureMessage) {
        IngestionTask canonicalTask = execution != null && execution.getTask() != null
            ? execution.getTask()
            : task;
        boolean latestAttempt = canonicalTask != null
            && !executionRepository.existsLaterAttempt(canonicalTask.getId(), execution.getId());
        String failureCategory = ExecutionFailureClassifier.classify(failureMessage);
        String failureAdvice = ExecutionFailureClassifier.advice(failureCategory);

        execution.setStatus("failed");
        execution.setEndTime(Instant.now());
        execution.setErrorMessage(failureMessage);
        execution.setFailureCategory(failureCategory);
        execution.setFailureAdvice(failureAdvice);
        if (task != null) {
            IngestionExecutionLineageSnapshot.applyIfMissing(execution, task);
        }
        retryService.scheduleRetryIfEligible(execution);
        executionRepository.save(execution);

        if (canonicalTask != null) {
            if (latestAttempt) {
                canonicalTask.setLastExecutionStatus("failed");
                taskRepository.save(canonicalTask);
            }

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("taskId", canonicalTask.getId());
            meta.put("executionId", execution.getId());
            meta.put("batchId", execution.getBatchId());
            meta.put("failureCategory", failureCategory);
            meta.put("failureAdvice", failureAdvice);
            if (StringUtils.hasText(failureMessage)) meta.put("error", failureMessage);
            appendManagedFileLandingAuditMeta(task != null ? task : canonicalTask, meta);
            auditService.auditAction("INGESTION_TASK_EXECUTE", AuditStage.FAIL, canonicalTask.getName(), meta);
        }
    }

    private boolean hasManagedFileLanding(IngestionTask task) {
        JsonNode sourceConfig = task == null ? null : task.getSourceConfig();
        return sourceConfig != null && sourceConfig.path("_fileLanding").isObject();
    }

    private void appendManagedFileLandingAuditMeta(IngestionTask task, Map<String, Object> auditMeta) {
        if (auditMeta == null || !hasManagedFileLanding(task)) {
            return;
        }
        if (com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.isBound(task)) {
            JsonNode target = task.getDestinationConfig().path("modelTarget");
            auditMeta.put("landingMode", "append_existing_model");
            auditMeta.put("targetTable", target.path("schemaName").asText() + "." + target.path("tableName").asText());
            auditMeta.put("destructive", false);
            return;
        }
        JsonNode landing = task.getSourceConfig().path("_fileLanding");
        String landingMode = landing.path("landingMode").asText(null);
        String targetTable = landing.path("targetTable").asText(null);
        if (StringUtils.hasText(landingMode)) {
            auditMeta.put("landingMode", landingMode);
        }
        if (StringUtils.hasText(targetTable)) {
            auditMeta.put("targetTable", targetTable);
        }
        if ("recreate_existing".equals(landingMode) || "create_new".equals(landingMode)) {
            auditMeta.put("destructive", true);
        }
    }

    private ApiIngestionResult runApiIngestionPlan(
        IngestionTask task,
        IngestionExecution execution,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource source
    ) {
        ExecutionPlan plan = buildApiIngestionPlan(buildSourceConnectorContext(task, source));
        String mode = execution.getReplaceMode();
        if (mode != null && mode.startsWith(BULK_LOAD_MODE_PREFIX)) {
            requireApiBulkLoadPlan(task, plan, mode.substring(BULK_LOAD_MODE_PREFIX.length()));
        }
        String replayKey = ApiRequestReplayPolicy.planKey(plan);
        if ("FAILED_ONLY".equals(execution.getTriggerMode())) {
            String previousKey = execution.getParentExecutionId() == null ? null
                : executionRepository.findById(execution.getParentExecutionId())
                    .map(parent -> ApiRequestReplayPolicy.recordedKey(parent.getRuntimeControlSnapshot())).orElse(null);
            if (replayKey == null || !replayKey.equals(previousKey)) {
                throw new IllegalStateException("无法确认 API 请求可按原配置安全重试，请核对后选择整批重跑");
            }
        }
        if (replayKey != null && execution.getRuntimeControlSnapshot() instanceof com.fasterxml.jackson.databind.node.ObjectNode snapshot) {
            snapshot.put(ApiRequestReplayPolicy.SNAPSHOT_FIELD, replayKey);
        }
        ApiIngestionResult result = apiIngestionExecutor.execute(plan, task, execution);
        if (result == null) {
            throw new IllegalStateException("API 入湖执行未返回结果");
        }
        if (!result.success()) {
            String message = StringUtils.hasText(result.errorMessage()) ? result.errorMessage() : "API 入湖执行失败";
            throw new IllegalStateException(message);
        }
        return result;
    }

    private ExecutionPlan buildApiIngestionPlan(SourceConnectorContext context) {
        SourceConnector connector = sourceConnectorRegistry.find(context)
            .orElseThrow(() -> new IllegalStateException("未找到 API 数据源连接器: " + context.sourceType()));
        return connector.buildExecutionPlan(context);
    }

    private void requireApiBulkLoadPlan(IngestionTask task, ExecutionPlan plan, String mode) {
        JsonNode source = OBJECT_MAPPER.valueToTree(plan.payload().get("sourceConfig"));
        var targets = targetResolver.resolveTargets(task.getSourceType(), source, task.getDestinationConfig(), task.getTableMapping(), null);
        if (!targets.equals(targetResolver.resolveTaskTargets(task))) {
            throw new IllegalStateException("INGESTION_BATCH_TARGET_MISMATCH: API 实际写入目标与接入任务准入配置不一致");
        }
        apiIngestionExecutor.requireBulkLoadMode(plan, task, mode);
    }

    private IngestionExecution finalizeApiExecutionSuccess(
        Long taskId,
        Long executionId,
        IngestionExecution runtimeExecution,
        ApiIngestionResult result
    ) {
        IngestionExecution execution = executionRepository.findByIdForUpdate(executionId)
            .orElseThrow(() -> new IllegalStateException("API execution not found during finalization: " + executionId));
        if (statusEquals(execution.getStatus(), "success")) return copyApiExecution(execution);
        IngestionTask canonicalTask = taskRepository.findById(taskId)
            .orElseThrow(() -> new IllegalStateException("API task not found during finalization: " + taskId));
        entityManager.refresh(canonicalTask, LockModeType.PESSIMISTIC_WRITE);
        execution.setStatus("success");
        execution.setEndTime(Instant.now());
        execution.setRowsRead(result.rowsRead());
        execution.setRowsWritten(result.rowsWritten());
        execution.setRowsFailed(0L);
        execution.setErrorMessage(null);
        execution.setFailureCategory(null);
        execution.setFailureAdvice(null);
        execution.setNextRetryAt(null);
        execution.setSourceTables(runtimeExecution.getSourceTables());
        execution.setTargetTables(runtimeExecution.getTargetTables());
        markPostIngestionQualityPending(execution);
        executionRepository.save(execution);
        lineageDeliveryStore.enqueue(execution);
        if (isLatestApiAttempt(taskId, executionId)) {
            canonicalTask.setLastExecutedAt(execution.getEndTime());
            canonicalTask.setLastExecutionStatus("success");
            taskRepository.save(canonicalTask);
        }
        return copyApiExecution(execution);
    }

    private void markPostIngestionQualityPending(IngestionExecution execution) {
        if (
            StringUtils.hasText(execution.getQualityPolicyRef()) &&
            !StringUtils.hasText(execution.getQualityWorkflowId()) &&
            !StringUtils.hasText(execution.getQualityWorkflowStatus())
        ) {
            execution.setQualityWorkflowStatus("PENDING");
            execution.setQualityWorkflowNextRetryAt(Instant.now());
        }
    }

    private IngestionExecution finalizeApiExecutionFailure(
        Long taskId,
        Long executionId,
        IngestionTask runtimeTask,
        String failureMessage,
        String replayKey
    ) {
        IngestionExecution execution = executionRepository.findByIdForUpdate(executionId).orElse(null);
        if (execution == null) {
            return null;
        }
        if (statusEquals(execution.getStatus(), "success") || statusEquals(execution.getStatus(), "cancelled") || statusEquals(execution.getStatus(), "cancel_requested")) {
            return copyApiExecution(execution);
        }
        IngestionTask canonicalTask = taskRepository.findById(taskId).orElse(null);
        if (canonicalTask != null) {
            entityManager.refresh(canonicalTask, LockModeType.PESSIMISTIC_WRITE);
        }
        String failureCategory = ExecutionFailureClassifier.classify(failureMessage);
        execution.setStatus("failed");
        execution.setEndTime(Instant.now());
        execution.setErrorMessage(failureMessage);
        execution.setFailureCategory(failureCategory);
        execution.setFailureAdvice(ExecutionFailureClassifier.advice(failureCategory));
        if (runtimeTask != null) {
            IngestionExecutionLineageSnapshot.applyIfMissing(execution, runtimeTask);
        }
        if (replayKey != null && execution.getRuntimeControlSnapshot() instanceof com.fasterxml.jackson.databind.node.ObjectNode snapshot) {
            snapshot.put(ApiRequestReplayPolicy.SNAPSHOT_FIELD, replayKey);
        }
        retryService.scheduleRetryIfEligible(execution);
        executionRepository.save(execution);
        if (canonicalTask != null && isLatestApiAttempt(taskId, executionId)) {
            canonicalTask.setLastExecutionStatus("failed");
            taskRepository.save(canonicalTask);
        }
        return copyApiExecution(execution);
    }

    private boolean hasUnconfirmedApiCommit(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof com.yuzhi.dts.ingestion.service.etl.api.ApiCommitUnconfirmedException) return true;
        return false;
    }

    private void markApiCommitPending(Long taskId, Long executionId) {
        var current = executionRepository.findByIdForUpdate(executionId).orElse(null);
        if (current == null || !taskId.equals(current.getTask().getId())) return;
        if (!statusEquals(current.getStatus(), "running") && !statusEquals(current.getStatus(), "cancel_requested")) return;
        current.setFailureCategory("API_COMMIT_PENDING");
        current.setErrorMessage("API原批次提交结果待回执确认，请勿重复运行");
        current.setFailureAdvice("系统将核对原目标批次回执，确认前保留执行占用");
        current.setNextRetryAt(null);
        executionRepository.save(current);
    }

    /** No HTTP collection is replayed: reconcile the frozen original execution against its target receipt. */
    public void recoverNativeApiCommit(Long executionId) throws Exception {
        ApiExecutionWork work = txTemplate.execute(status -> {
            var execution = executionRepository.findById(executionId).orElse(null);
            if (execution == null || !StringUtils.hasText(execution.getExecutionId())
                || !execution.getExecutionId().startsWith("api-")
                || (!statusEquals(execution.getStatus(), "running") && !statusEquals(execution.getStatus(), "cancel_requested"))) return null;
            if (execution.getRuntimeControlSnapshot() == null
                || execution.getRuntimeControlSnapshot().path("apiCommitReceiptVersion").asInt() != 1) {
                log.warn("event=api_receipt_protocol_unavailable execution={}", executionId);
                return null; // Legacy runs have no receipt obligation; absence is not proof of no commit.
            }
            if (accessContractService == null || execution.getTaskRevisionId() == null
                || !StringUtils.hasText(execution.getEffectiveConfigChecksum()))
                throw new IllegalStateException("API_RECOVERY_ORIGINAL_REVISION_REQUIRED");
            return loadApiExecutionWork(execution.getTask().getId(), executionId);
        });
        if (work == null) return;
        var observation = apiIngestionExecutor.observeCommit(work.task(), work.execution());
        if (observation.state() == com.yuzhi.dts.ingestion.service.etl.api.ApiRawLandingService.CommitState.UNKNOWN) return;
        if (observation.state() == com.yuzhi.dts.ingestion.service.etl.api.ApiRawLandingService.CommitState.COMMITTED) {
            IngestionExecution completed = txTemplate.execute(status -> finalizeApiExecutionSuccess(
                work.task().getId(), executionId, work.execution(), observation.result()));
            if (completed != null && rollbackRecoveryService != null)
                rollbackRecoveryService.recordSuccessfulRevalidation(work.task(), completed);
            log.info("event=api_commit_recovered task={} execution={} rows={}",
                work.task().getId(), executionId, observation.result().rowsWritten());
        } else if (statusEquals(work.execution().getStatus(), "cancel_requested")
            || "API_COMMIT_PENDING".equals(work.execution().getFailureCategory())) {
            txTemplate.executeWithoutResult(status -> finishUncommittedApiExecution(work.task().getId(), executionId));
        }
    }

    private void finishUncommittedApiExecution(Long taskId, Long executionId) {
        var current = executionRepository.findByIdForUpdate(executionId).orElse(null);
        if (current == null || !taskId.equals(current.getTask().getId())) return;
        boolean cancelled = statusEquals(current.getStatus(), "cancel_requested");
        if (!cancelled && !(statusEquals(current.getStatus(), "running")
            && "API_COMMIT_PENDING".equals(current.getFailureCategory()))) return;
        var task = current.getTask();
        entityManager.refresh(task, LockModeType.PESSIMISTIC_WRITE);
        current.setStatus(cancelled ? "cancelled" : "failed");
        current.setEndTime(Instant.now());
        current.setRowsWritten(0L);
        current.setNextRetryAt(null);
        current.setErrorMessage(cancelled ? null : "原API批次已确认未提交，请核查目标连接后重新执行");
        current.setFailureCategory(cancelled ? null : "API_COMMIT_NOT_APPLIED");
        current.setFailureAdvice(cancelled ? null : "原批次无提交回执且写入会话已释放，可人工重试原配置");
        executionRepository.save(current);
        if (isLatestApiAttempt(taskId, executionId)) {
            task.setLastExecutionStatus(current.getStatus());
            taskRepository.save(task);
        }
    }

    private boolean isLatestApiAttempt(Long taskId, Long executionId) {
        var latest = executionRepository.findLatestFactAttempt(taskId, null, org.springframework.data.domain.PageRequest.of(0, 1));
        return !latest.isEmpty() && executionId.equals(latest.getFirst().getId());
    }

    private IngestionExecution copyApiExecution(IngestionExecution source) {
        IngestionExecution copy = new IngestionExecution();
        copy.setId(source.getId());
        copy.setVersion(source.getVersion());
        copy.setExecutionId(source.getExecutionId());
        copy.setSubmissionDagId(source.getSubmissionDagId());
        copy.setSubmissionRunId(source.getSubmissionRunId());
        copy.setTaskRevisionId(source.getTaskRevisionId());
        copy.setPreparationClaimId(source.getPreparationClaimId());
        copy.setPreparationClaimRequired(source.getPreparationClaimRequired());
        copy.setPreparationClaimedAt(source.getPreparationClaimedAt());
        copy.setFileSourceSnapshot(copyJsonNode(source.getFileSourceSnapshot()));
        copy.setRuntimeControlSnapshot(source.getRuntimeControlSnapshot() == null ? null : source.getRuntimeControlSnapshot().deepCopy());
        copy.setRevisionNumber(source.getRevisionNumber());
        copy.setEffectiveConfigChecksum(source.getEffectiveConfigChecksum());
        copy.setQualityPolicyRef(source.getQualityPolicyRef());
        copy.setTargetDatasetId(source.getTargetDatasetId());
        copy.setQualityRunId(source.getQualityRunId());
        copy.setQualityWorkflowId(source.getQualityWorkflowId());
        copy.setQualityWorkflowStatus(source.getQualityWorkflowStatus());
        copy.setQualityWorkflowAttemptCount(source.getQualityWorkflowAttemptCount());
        copy.setQualityWorkflowNextRetryAt(source.getQualityWorkflowNextRetryAt());
        copy.setQualityWorkflowError(source.getQualityWorkflowError());
        copy.setAirflowDagId(source.getAirflowDagId());
        copy.setBatchId(source.getBatchId());
        copy.setStatus(source.getStatus());
        copy.setStartTime(source.getStartTime());
        copy.setEndTime(source.getEndTime());
        copy.setRowsRead(source.getRowsRead());
        copy.setRowsWritten(source.getRowsWritten());
        copy.setRowsFailed(source.getRowsFailed());
        copy.setErrorMessage(source.getErrorMessage());
        copy.setFailureCategory(source.getFailureCategory());
        copy.setFailureAdvice(source.getFailureAdvice());
        copy.setTriggerMode(source.getTriggerMode());
        copy.setReplaceMode(source.getReplaceMode());
        copy.setBackfillColumn(source.getBackfillColumn());
        copy.setBackfillWindowStart(source.getBackfillWindowStart());
        copy.setBackfillWindowEnd(source.getBackfillWindowEnd());
        copy.setSourceTables(source.getSourceTables() == null ? null : source.getSourceTables().deepCopy());
        copy.setTargetTables(source.getTargetTables() == null ? null : source.getTargetTables().deepCopy());
        copy.setRetryCount(source.getRetryCount());
        copy.setMaxRetries(source.getMaxRetries());
        copy.setNextRetryAt(source.getNextRetryAt());
        copy.setRetryExhausted(source.isRetryExhausted());
        copy.setParentExecutionId(source.getParentExecutionId());
        copy.setCreatedAt(source.getCreatedAt());
        return copy;
    }

    private void auditApiExecution(
        IngestionTask task,
        IngestionExecution execution,
        boolean success,
        String failureMessage
    ) {
        if (task == null || execution == null) {
            return;
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("taskId", task.getId());
        meta.put("executionId", execution.getId());
        meta.put("batchId", execution.getBatchId());
        meta.put("operator", resolveOperator(task));
        meta.put("engine", "api-http");
        if (StringUtils.hasText(failureMessage)) {
            meta.put("error", failureMessage);
        }
        auditService.auditAction(
            "INGESTION_TASK_EXECUTE",
            success ? AuditStage.SUCCESS : AuditStage.FAIL,
            task.getName(),
            meta
        );
    }

    private record ApiExecutionWork(IngestionTask task, IngestionExecution execution) {}

    private SourceConnectorContext buildSourceConnectorContext(
        IngestionTask task,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource source
    ) {
        return new SourceConnectorContext(
            task.getId(),
            task.getName(),
            task.getSourceDataSourceId(),
            task.getSourceType(),
            mergedApiSourceConfig(task, source),
            task.getSyncMode(),
            jsonObjectMap(task.getSyncConfig(), "syncConfig"),
            List.of()
        );
    }

    private Map<String, Object> mergedApiSourceConfig(
        IngestionTask task,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource source
    ) {
        Map<String, Object> managedConfig = source == null || source.readerConfig() == null
            ? Map.of()
            : source.readerConfig();
        JsonNode taskConfig = task.getSourceConfig();
        if (task.getSourceDataSourceId() != null) {
            taskConfig = stripRawSecrets(taskConfig);
        }
        Map<String, Object> taskMap = new LinkedHashMap<>(jsonObjectMap(taskConfig, "sourceConfig"));
        if (task.getSourceDataSourceId() != null && !managedConfig.isEmpty()) {
            // Managed connection is the single source of truth for connection-owned config
            // (baseUrl, auth, defaultHeaders, requestPolicy/allowHttp, rateLimit, tls, secrets).
            // Strip any stale connection snapshot from historical task rows before overlaying
            // live managed config so connection edits take effect immediately.
            taskMap = ApiSourceConfigNormalizer.stripConnectionOwnedConfig(taskMap);
        }
        Map<String, Object> merged = new LinkedHashMap<>(taskMap);
        managedConfig.forEach((key, value) -> {
            if ("resources".equals(key) && (merged.containsKey("resources") || merged.containsKey("resource"))) {
                return;
            }
            merged.put(key, value);
        });
        overlayManagedSecrets(merged, managedConfig);
        return merged;
    }

    @SuppressWarnings("unchecked")
    private void overlayManagedSecrets(Map<String, Object> target, Map<String, Object> managed) {
        for (Map.Entry<String, Object> entry : managed.entrySet()) {
            Object managedValue = entry.getValue();
            JsonNode managedNode = OBJECT_MAPPER.valueToTree(managedValue);
            if (IngestionSensitiveConfigSupport.isRawSecretKeyName(entry.getKey())
                || IngestionSensitiveConfigSupport.containsRawSecrets(managedNode)) {
                target.put(entry.getKey(), managedValue);
                continue;
            }
            if (managedValue instanceof Map<?, ?> managedNested) {
                Object targetValue = target.get(entry.getKey());
                Map<String, Object> targetNested = targetValue instanceof Map<?, ?> existing
                    ? new LinkedHashMap<>((Map<String, Object>) existing)
                    : new LinkedHashMap<>();
                overlayManagedSecrets(targetNested, (Map<String, Object>) managedNested);
                target.put(entry.getKey(), targetNested);
            }
        }
    }

    private Map<String, Object> jsonObjectMap(JsonNode node, String fieldName) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return Map.of();
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException(fieldName + " 必须是 JSON 对象");
        }
        Map<String, Object> value = OBJECT_MAPPER.convertValue(node, MAP_TYPE);
        return value == null ? Map.of() : value;
    }

    private String generateBatchId(Long taskId) {
        String taskPart = taskId == null ? "task" : "task-" + taskId;
        return "batch-" + taskPart + "-" + UUID.randomUUID().toString().replace("-", "");
    }

    private String resolveBatchId(Long taskId, String requestedBatchId) {
        String normalized = toText(requestedBatchId);
        if (StringUtils.hasText(normalized)) {
            return truncateText(normalized, 128);
        }
        return generateBatchId(taskId);
    }

    private Map<String, Object> buildExecutionRuntimeContext(IngestionTask task, IngestionExecution execution) {
        Map<String, Object> context = new java.util.LinkedHashMap<>();
        if (execution != null && StringUtils.hasText(execution.getBatchId())) {
            context.put("batchId", execution.getBatchId());
        }
        if (execution != null && execution.getId() != null) {
            context.put("executionId", execution.getId().toString());
        }
        if (task != null && task.getId() != null) {
            context.put("taskId", task.getId().toString());
        }
        JsonNode fileBinding = atomicModelRefresh.managedFileBinding(execution);
        if (fileBinding != null) context.put("fileWriteBinding", OBJECT_MAPPER.convertValue(fileBinding,
            new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {}));
        List<JsonNode> dbBindings = atomicModelRefresh.sharedDatabaseBindings(execution);
        if (!dbBindings.isEmpty()) {
            context.put("dbWriteBinding", OBJECT_MAPPER.convertValue(dbBindings,
                new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() {}));
        }
        if (isBackfillExecution(execution)) {
            context.put("backfillColumn", execution.getBackfillColumn());
            context.put("backfillWindowStart", execution.getBackfillWindowStart().toString());
            context.put("backfillWindowEnd", execution.getBackfillWindowEnd().toString());
        }
        return context;
    }


    @Async("ingestionTaskExecutor")
    public CompletableFuture<Void> executeAsync(Long taskId) {
        try {
            execute(taskId);
            return CompletableFuture.completedFuture(null);
        } catch (Exception ex) {
            log.error("Async execution failed for task {}", taskId, ex);
            return CompletableFuture.failedFuture(ex);
        }
    }

    @Async("ingestionTaskExecutor")
    public CompletableFuture<Void> retryExecutionAsync(Long taskId, Long executionId, String retryMode) {
        try {
            retryExecution(taskId, executionId, retryMode);
            return CompletableFuture.completedFuture(null);
        } catch (Exception ex) {
            log.error("Async retry failed for task {} execution {}: {}", taskId, executionId, ex.getMessage(), ex);
            return CompletableFuture.failedFuture(ex);
        }
    }

    @Async("ingestionTaskExecutor")
    public CompletableFuture<Void> backfillAsync(Long taskId, Instant windowStart, Instant windowEnd, String column) {
        try {
            backfill(taskId, windowStart, windowEnd, column);
            return CompletableFuture.completedFuture(null);
        } catch (Exception ex) {
            log.error("Async backfill failed for task {}: {}", taskId, ex.getMessage(), ex);
            return CompletableFuture.failedFuture(ex);
        }
    }

    public IngestionExecutionDTO retryExecution(Long taskId, Long executionId, String retryMode) {
        ValidatedRetryRequest validated = validateRetryRequest(taskId, executionId, retryMode);
        Optional<IngestionExecution> existingRetry = executionRepository.findFirstByParentExecutionId(executionId);
        if (existingRetry.isPresent()) {
            requireSameRetryMode(existingRetry.orElseThrow(), validated.mode());
            return executionMapper.toDto(existingRetry.orElseThrow());
        }
        validateRetryEligibility(validated);
        IngestionTask task = loadExecutableTask(taskId);
        // The task row is now locked. Re-check after acquiring that lock so two
        // concurrent browser commands cannot both create a child execution.
        existingRetry = executionRepository.findFirstByParentExecutionId(executionId);
        if (existingRetry.isPresent()) {
            requireSameRetryMode(existingRetry.orElseThrow(), validated.mode());
            return executionMapper.toDto(existingRetry.orElseThrow());
        }
        IngestionExecution execution = validated.execution();
        String mode = validated.mode();
        if ("FAILED_ONLY".equals(mode)
            && !java.util.Objects.equals(execution.getTaskRevisionId(), accessContractService.requireActiveRevision(task).getId())) {
            throw new IllegalStateException("INGESTION_RETRY_REVISION_CHANGED：接入配置版本已变化，请明确选择按当前配置整批重跑");
        }
        String previousStatus = toText(execution.getStatus());
        String previousError = toText(execution.getErrorMessage());
        String previousCategory = StringUtils.hasText(execution.getFailureCategory())
            ? execution.getFailureCategory()
            : (StringUtils.hasText(previousError)
                ? com.yuzhi.dts.ingestion.service.etl.ExecutionFailureClassifier.classify(previousError)
                : null);
        String previousAdvice = StringUtils.hasText(execution.getFailureAdvice())
            ? execution.getFailureAdvice()
            : (StringUtils.hasText(previousCategory)
                ? com.yuzhi.dts.ingestion.service.etl.ExecutionFailureClassifier.advice(previousCategory)
                : null);
        Map<String, Object> retryMeta = new java.util.LinkedHashMap<>();
        retryMeta.put("taskId", taskId);
        retryMeta.put("executionId", executionId);
        retryMeta.put("retryMode", mode);
        retryMeta.put("previousStatus", previousStatus == null ? "unknown" : previousStatus);
        if (StringUtils.hasText(previousCategory)) {
            retryMeta.put("previousFailureCategory", previousCategory);
            retryMeta.put("previousFailureAdvice", previousAdvice);
        }
        auditService.auditAction(
            "INGESTION_TASK_RETRY",
            AuditStage.SUCCESS,
            task.getName(),
            retryMeta
        );
        RetryLineage retryLineage = new RetryLineage(
            executionId,
            Math.max(0, execution.getRetryCount()) + 1,
            Math.max(execution.getMaxRetries(), Math.max(0, execution.getRetryCount()) + 1)
        );
        return execute(taskId, mode, null, null, false, null, retryLineage);
    }

    private record RetryLineage(Long parentExecutionId, int retryCount, int maxRetries) {}

    private void requireSameRetryMode(IngestionExecution existing, String mode) {
        if (!mode.equals(existing.getTriggerMode()))
            throw new IllegalStateException("RETRY_MODE_CONFLICT：原执行已按另一种方式重试，请在该次重试记录上继续操作");
    }

    private IngestionTask loadExecutableTask(Long taskId) {
        return loadExecutableTask(taskId, false);
    }

    private IngestionTask loadExecutableTask(Long taskId, boolean manual) {
        IngestionTask task = taskRepository.findByIdForUpdate(taskId)
            .orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));

        requireSecretMigrationReady(taskId);
        // Old RES registrations already have an immutable draft. Only explicit execution may activate it.
        if (manual && statusEquals(task.getStatus(), "draft") && ResLandingService.isRes(task)) {
            resLandingService.requireAccepted(taskId);
            verifyManagedFileTask(task);
            task.setStatus("active");
            accessContractService.activateDraftRevision(taskId);
        }
        requireActiveProductionTask(task);
        GovernancePolicy policy = resolveGovernancePolicy(task);
        if (!isWithinExecutionWindow(policy)) {
            throw new IllegalStateException("不在允许执行窗口内，当前策略窗口: " + policy.windowDisplay());
        }
        long activeExecutions = executionRepository.countByTaskIdAndStatusesIgnoreCase(taskId, IN_PROGRESS_STATUSES);
        if (activeExecutions >= policy.maxConcurrentRuns() && !"QUEUE".equalsIgnoreCase(policy.rejectPolicy())) {
            throw new IllegalStateException("任务并发已达上限(" + policy.maxConcurrentRuns() + ")，请等待已有执行完成");
        }
        return task;
    }

    private String normalizeInitialStatus(String status) {
        if (!StringUtils.hasText(status) || statusEquals(status, "draft") || statusEquals(status, "active")) {
            return "draft";
        }
        throw new IllegalArgumentException("Unsupported initial task status: " + status);
    }

    private boolean statusEquals(String status, String expected) {
        return StringUtils.hasText(status) && expected.equalsIgnoreCase(status.trim());
    }

    private void requireActiveProductionTask(IngestionTask task) {
        if (!statusEquals(task.getStatus(), "active")) {
            throw new IllegalStateException("Task is not in executable status: " + task.getStatus());
        }
        classificationSealGuard.requireProductionSeal(task);
    }

    private void verifyManagedFileTask(IngestionTask task) {
        verifyManagedFileTask(task, false);
    }

    private void verifyManagedFileTask(IngestionTask task, boolean inspectContents) {
        if (task == null || !isFileSourceType(task.getSourceType())) {
            return;
        }
        JsonNode sourceConfig = task.getSourceConfig();
        String fileId = sourceConfig == null ? null : sourceConfig.path("_fileId").asText(null);
        if (!StringUtils.hasText(fileId)) {
            throw new IllegalStateException("MANAGED_FILE_ID_REQUIRED: 文件任务缺少 _fileId");
        }
        JsonNode seal = task.getClassificationSeal();
        String sealedFileId = seal == null ? null : seal.path("fileId").asText(null);
        String sealedFileSubjectKey = seal == null ? null : seal.path("fileSubjectKey").asText(null);
        if (
            !fileId.equals(sealedFileId)
                || !("ingestion-upload:" + fileId).equals(sealedFileSubjectKey)
        ) {
            throw new IllegalStateException(
                "FILE_UPLOAD_EVIDENCE_MISMATCH: 文件任务引用与密级封存不一致"
            );
        }
        String fileChecksum = seal == null ? null : seal.path("fileChecksum").asText(null);
        if (!StringUtils.hasText(fileChecksum)) {
            throw new IllegalStateException("FILE_CHECKSUM_REQUIRED: 文件封存缺少 fileChecksum");
        }
        FileUploadService.ManagedUpload verified = fileUploadService.verifyManagedUpload(
            fileId,
            fileChecksum,
            plain -> { if (inspectContents) validateUploadedFileContents(task, plain); }
        );
        com.fasterxml.jackson.databind.node.ObjectNode canonicalConfig =
            sourceConfig != null && sourceConfig.isObject()
                ? ((com.fasterxml.jackson.databind.node.ObjectNode) sourceConfig).deepCopy()
                : OBJECT_MAPPER.createObjectNode();
        canonicalConfig.remove(List.of("hostPath", "filePath", "path", "containerPath"));
        if (verified.hostPath().toLowerCase(java.util.Locale.ROOT).endsWith(".res.enc") && !ResLandingService.isRes(task)) {
            throw new IllegalStateException("RES_PLAN_REQUIRED: 请通过设计仿真 RES 确认入库");
        }
        canonicalConfig.put("_fileId", verified.fileId());
        canonicalConfig.put("_filePath", verified.hostPath());
        canonicalConfig.put("_containerPath", verified.containerPath());
        canonicalConfig.put("_fileHash", verified.fileHash());
        canonicalConfig.put("_encrypted", true);
        task.setSourceConfig(canonicalConfig);
    }

    private JsonNode copyJsonNode(JsonNode value) {
        return value == null ? null : value.deepCopy();
    }

    private IngestionTask classificationValidationCandidate(
        IngestionTask source,
        JsonNode classificationSeal,
        JsonNode fieldClassifications
    ) {
        IngestionTask candidate = new IngestionTask();
        candidate.setId(source.getId());
        candidate.setName(source.getName());
        candidate.setSourceType(source.getSourceType());
        candidate.setSourceDataSourceId(source.getSourceDataSourceId());
        candidate.setStatus(source.getStatus());
        candidate.setClassificationSeal(classificationSeal);
        candidate.setFieldClassifications(fieldClassifications);
        return candidate;
    }

    private ValidatedRetryRequest validateRetryRequest(Long taskId, Long executionId, String retryMode) {
        if (taskId == null || executionId == null) {
            throw new IllegalArgumentException("taskId and executionId are required");
        }
        IngestionTask task = taskRepository.findById(taskId)
            .orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));
        IngestionExecution execution = executionRepository.findById(executionId)
            .orElseThrow(() -> new IllegalArgumentException("Execution not found: " + executionId));
        if (execution.getTask() == null || !taskId.equals(execution.getTask().getId())) {
            throw new IllegalArgumentException("Execution does not belong to task: " + taskId);
        }
        String mode = StringUtils.hasText(retryMode) ? retryMode.trim().toUpperCase(java.util.Locale.ROOT) : "FAILED_ONLY";
        if (!"FAILED_ONLY".equals(mode) && !"FULL_RERUN".equals(mode)) {
            throw new IllegalArgumentException("Unsupported retry mode: " + retryMode);
        }
        return new ValidatedRetryRequest(task, execution, mode);
    }

    private void validateRetryEligibility(ValidatedRetryRequest validated) {
        if (!"FAILED_ONLY".equals(validated.mode())) {
            return;
        }
        String previousStatus = toText(validated.execution().getStatus());
        boolean canRetry = "failed".equalsIgnoreCase(previousStatus) || "error".equalsIgnoreCase(previousStatus);
        if (!canRetry) {
            throw new IllegalStateException("仅失败执行可使用 FAILED_ONLY 重试模式");
        }
        if (isApiSourceTask(validated.task()) &&
            !StringUtils.hasText(ApiRequestReplayPolicy.recordedKey(validated.execution().getRuntimeControlSnapshot()))) {
            throw new IllegalStateException("原执行缺少 API 安全重试依据，请核对后选择整批重跑");
        }
    }

    private record ValidatedRetryRequest(IngestionTask task, IngestionExecution execution, String mode) {}

    private String normalizeTriggerMode(String triggerMode) {
        String mode = toText(triggerMode);
        if (!StringUtils.hasText(mode)) {
            return "MANUAL";
        }
        String upper = mode.toUpperCase(java.util.Locale.ROOT);
        if ("FAILED_ONLY".equals(upper) || "FULL_RERUN".equals(upper) || "MANUAL".equals(upper)
            || "SCHEDULED".equals(upper) || "BACKFILL_RANGE".equals(upper)) {
            return upper;
        }
        return "MANUAL";
    }


    private String resolveReplaceMode(IngestionTask task, String triggerMode) {
        if (task == null) {
            return null;
        }
        if ("BACKFILL_RANGE".equalsIgnoreCase(triggerMode)) {
            return "BACKFILL_RANGE";
        }
        return "full_refresh".equalsIgnoreCase(task.getSyncMode()) ? "FULL_REPLACE" : "INCREMENTAL_OR_APPEND";
    }

    private boolean isBackfillExecution(IngestionExecution execution) {
        return execution != null
            && "BACKFILL_RANGE".equalsIgnoreCase(execution.getTriggerMode())
            && execution.getBackfillWindowStart() != null
            && execution.getBackfillWindowEnd() != null;
    }

    private record BackfillWindow(String column, Instant windowStart, Instant windowEnd) {}

    private record ExactRevisionContext(Long revisionId, String configChecksum, String airflowDagId, String airflowRunId) {}

    private void validateExactRevisionContext(ExactRevisionContext context) {
        if (context == null
            || context.revisionId() == null
            || !StringUtils.hasText(context.configChecksum())
            || !StringUtils.hasText(context.airflowDagId())
            || !StringUtils.hasText(context.airflowRunId())) {
            throw new IllegalArgumentException("revisionId, configChecksum, airflowDagId and airflowRunId are required together");
        }
        if (context.revisionId() <= 0 || context.configChecksum().length() > 64
            || context.airflowDagId().length() > 250 || context.airflowRunId().length() > 250)
            throw new IllegalArgumentException("SUBMISSION_IDENTITY_INVALID：接入版本或调度运行标识超出允许范围");
    }

    private IngestionTask materializeExactRevisionTask(IngestionTask canonicalTask, ExactRevisionContext context) {
        validateExactRevisionContext(context);
        if (accessContractService == null) {
            throw new IllegalStateException("Ingestion access contract service is required for scheduled execution");
        }
        IngestionTask runtimeTask = accessContractService.materializeExecutionTask(canonicalTask, context.revisionId());
        if (!context.airflowDagId().equals(runtimeTask.getAirflowDagId())) {
            throw new IllegalStateException(
                "Scheduled execution DAG does not match revision " + context.revisionId() + ": " + context.airflowDagId()
            );
        }
        return runtimeTask;
    }

    private IngestionExecutionDTO toExactExistingExecution(IngestionExecution execution, ExactRevisionContext context) {
        boolean exactMatch = context.revisionId().equals(execution.getTaskRevisionId())
            && context.configChecksum().equals(execution.getEffectiveConfigChecksum());
        boolean autoFollowedMatch = execution.getTaskRevisionId() != null
            && execution.getTaskRevisionId() > context.revisionId()
            && context.airflowDagId().equals(execution.getSubmissionDagId())
            && context.airflowRunId().equals(execution.getSubmissionRunId());
        if (!exactMatch && !autoFollowedMatch) {
            throw new IllegalStateException("Airflow run is already bound to a different ingestion revision");
        }
        return executionMapper.toDto(execution);
    }

    /**
     * Pull-based auto-follow on execution start (Sprint 109 04 §4.1): resolves the latest verified physical build
     * target for a bound ODS model, verifies configured field mappings remain compatible, seals a new task revision
     * for this execution (leaving in-flight revisions untouched), and records a change-log audit entry.
     */
    boolean autoFollowModelTargetIfNeeded(IngestionTask canonicalTask, IngestionTask runtimeTask) {
        if (platformInfraClient == null || canonicalTask == null || runtimeTask == null) return false;
        if (!com.yuzhi.dts.ingestion.service.etl.ModelTargetGuard.isBound(runtimeTask)) return false;
        JsonNode currentTarget = runtimeTask.getDestinationConfig().path("modelTarget");
        if (!currentTarget.isObject() || !currentTarget.hasNonNull("objectId") || !currentTarget.hasNonNull("physicalVersion")) {
            return false;
        }
        JsonNode latestTarget = platformInfraClient.resolveCurrentModelIngestionTarget(currentTarget);
        if (latestTarget == null || !latestTarget.isObject() || latestTarget.equals(currentTarget)) {
            return false;
        }
        verifyConfiguredMappingsCompatibleWithTarget(runtimeTask, latestTarget);

        com.fasterxml.jackson.databind.node.ObjectNode updatedCanonicalDest =
            canonicalTask.getDestinationConfig() != null && canonicalTask.getDestinationConfig().isObject()
                ? ((com.fasterxml.jackson.databind.node.ObjectNode) canonicalTask.getDestinationConfig()).deepCopy()
                : OBJECT_MAPPER.createObjectNode();
        updatedCanonicalDest.set("modelTarget", latestTarget.deepCopy());
        canonicalTask.setDestinationConfig(updatedCanonicalDest);
        taskRepository.save(canonicalTask);

        if (runtimeTask != canonicalTask) {
            com.fasterxml.jackson.databind.node.ObjectNode updatedRuntimeDest =
                runtimeTask.getDestinationConfig() != null && runtimeTask.getDestinationConfig().isObject()
                    ? ((com.fasterxml.jackson.databind.node.ObjectNode) runtimeTask.getDestinationConfig()).deepCopy()
                    : OBJECT_MAPPER.createObjectNode();
            updatedRuntimeDest.set("modelTarget", latestTarget.deepCopy());
            runtimeTask.setDestinationConfig(updatedRuntimeDest);
        }

        if (accessContractService != null) {
            accessContractService.recordAutoFollowedModelTargetRevision(canonicalTask);
        }

        if (changeLogService != null) {
            try {
                com.yuzhi.dts.ingestion.service.dto.IngestionTaskChangeLogDTO audit =
                    new com.yuzhi.dts.ingestion.service.dto.IngestionTaskChangeLogDTO();
                audit.setTaskId(canonicalTask.getId());
                audit.setTaskName(canonicalTask.getName());
                audit.setObjType(IngestionTaskChangeLogService.OBJ_TYPE_INGEST_JOB);
                audit.setChangeType("MODEL_TARGET_AUTO_FOLLOW");
                audit.setStatus(IngestionTaskChangeLogService.STATUS_DONE);
                audit.setRiskLevel("LOW");
                int fromRev = currentTarget.path("modelRevision").asInt(0);
                int toRev = latestTarget.path("modelRevision").asInt(0);
                audit.setSummary("自动跟随模型构建版本 r" + fromRev + " -> r" + toRev);
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("modelSpecId", latestTarget.path("modelSpecId").asText(""));
                detail.put("environment", latestTarget.path("environment").asText(""));
                detail.put("fromModelRevision", fromRev);
                detail.put("toModelRevision", toRev);
                detail.put("fromCandidateId", currentTarget.path("candidateId").asText(""));
                detail.put("toCandidateId", latestTarget.path("candidateId").asText(""));
                detail.put("fromPhysicalVersion", currentTarget.path("physicalVersion").asText(""));
                detail.put("toPhysicalVersion", latestTarget.path("physicalVersion").asText(""));
                detail.put("operator", com.yuzhi.dts.ingestion.security.SecurityUtils.getCurrentUserLogin().orElse("system"));
                audit.setDetail(OBJECT_MAPPER.writeValueAsString(detail));
                changeLogService.createManualLog(audit);
            } catch (Exception auditEx) {
                log.warn("Failed to record modelTarget auto-follow change log for task {}: {}",
                    canonicalTask.getId(), auditEx.getMessage());
            }
        }
        return true;
    }

    private void verifyConfiguredMappingsCompatibleWithTarget(IngestionTask task, JsonNode latestTarget) {
        JsonNode declaredColumns = latestTarget.path("columns");
        if (!declaredColumns.isArray() || declaredColumns.isEmpty()) return;
        Map<String, Boolean> targetNullableByLower = new LinkedHashMap<>();
        for (JsonNode col : declaredColumns) {
            String name = col.path("name").asText("").trim();
            if (!name.isEmpty()) {
                targetNullableByLower.put(name.toLowerCase(java.util.Locale.ROOT), col.path("nullable").asBoolean(true));
            }
        }
        Set<String> mappedTargetsLower = new java.util.LinkedHashSet<>();
        JsonNode mappings = task.getDestinationConfig() == null ? null : task.getDestinationConfig().path("fieldMappings");
        if (mappings != null && mappings.isArray() && !mappings.isEmpty()) {
            for (JsonNode mapping : mappings) {
                String targetCol = mapping.path("targetField").asText(mapping.path("targetColumn").asText(mapping.path("target").asText(""))).trim();
                if (!targetCol.isEmpty()) {
                    String lower = targetCol.toLowerCase(java.util.Locale.ROOT);
                    if (!targetNullableByLower.containsKey(lower)) {
                        throw new IllegalStateException("MODEL_INGESTION_FIELD_MISMATCH：目标表最新构建已移除字段 " + targetCol + "，请调整任务字段映射后再执行");
                    }
                    mappedTargetsLower.add(lower);
                }
            }
            for (var entry : targetNullableByLower.entrySet()) {
                if (!entry.getValue() && !mappedTargetsLower.contains(entry.getKey())) {
                    throw new IllegalStateException("MODEL_INGESTION_REQUIRED_FIELD_MISSING：目标表最新构建包含未映射必填字段 " + entry.getKey() + "，请补充字段映射后再执行");
                }
            }
        }
    }

    private String resolveDroppedTables(IngestionTask task) {
        if (task == null) {
            return null;
        }
        if (!"full_refresh".equalsIgnoreCase(task.getSyncMode())) {
            return null;
        }
        if (!StringUtils.hasText(task.getAddaxJobPath())) {
            return null;
        }
        List<String> tables = addaxJobService.listWriterTablesFromJob(task.getAddaxJobPath());
        if (tables == null || tables.isEmpty()) {
            return null;
        }
        return String.join(",", tables);
    }

    private IngestionTask prepareExecutionAddaxJob(
        IngestionTask task,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource resolvedSource,
        Map<String, Object> runtimeReaderOverrides,
        Map<String, Object> runtimeContext,
        IngestionExecution execution
    ) {
        if (task == null || isApiSourceTask(task)) {
            if (task != null) {
                task.setAddaxJobPath(null);
            }
            return task;
        }
        String originalName = task.getName();
        String executionKey = execution == null || execution.getId() == null
            ? UUID.randomUUID().toString().substring(0, 8)
            : execution.getId().toString();
        task.setName((StringUtils.hasText(originalName) ? originalName : "ingestion") + "-execution-" + executionKey);
        try {
            AddaxJobService.AddaxJobResult jobResult = resolvedSource == null
                ? addaxJobService.createJobFromTask(task, null, null, runtimeReaderOverrides, runtimeContext)
                : addaxJobService.createJobFromTask(
                    task,
                    resolvedSource.readerType(),
                    resolvedSource.readerConfig(),
                    runtimeReaderOverrides,
                    runtimeContext
                );
            if (resolvedSource != null && StringUtils.hasText(resolvedSource.readerType())) {
                task.setSourceType(resolvedSource.readerType());
            }
            task.setAddaxJobPath(jobResult.jobPath());
            JsonNode fileSource = fileExecutionSources.capture(task, jobResult.jobConfig());
            if (fileSource != null) {
                execution.setFileSourceSnapshot(fileSource);
                txTemplate.executeWithoutResult(tx -> {
                    var current = executionRepository.findByIdForUpdate(execution.getId()).orElseThrow();
                    if (!java.util.Objects.equals(current.getPreparationClaimId(), execution.getPreparationClaimId()))
                        throw new IllegalStateException("FILE_SOURCE_OWNER_CHANGED");
                    current.setFileSourceSnapshot(fileSource.deepCopy());
                });
            }
            captureExecutionArtifacts(execution, List.of(new com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeArtifactService.Artifact(
                "job", java.nio.file.Path.of(jobResult.jobPath()))));
            return task;
        } finally {
            task.setName(originalName);
        }
    }

    private IngestionTask prepareExecutionDag(IngestionTask task, IngestionExecution execution) {
        List<AddaxJobService.PerTableJob> perTableJobs = addaxJobService.splitJobIntoPerTableFiles(task.getAddaxJobPath());
        captureExecutionArtifacts(execution, perTableJobs.stream()
            .map(job -> new com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeArtifactService.Artifact(
                "job", java.nio.file.Path.of(job.hostJobPath()))).toList());
        String revisionPart = execution.getRevisionNumber() == null ? "unsealed" : execution.getRevisionNumber().toString();
        task.setAirflowDagId(
            "ingestion_revision_" + revisionPart + "_execution_" + execution.getId()
        );
        String originalSchedule = task.getSyncSchedule();
        task.setSyncSchedule(null);
        try {
            String dagId = airflowDagService.createExecutionDag(task, perTableJobs);
            if (!StringUtils.hasText(dagId)) {
                throw new IllegalStateException("Execution DAG generation failed");
            }
            task.setAirflowDagId(dagId);
            captureExecutionArtifacts(execution, List.of(new com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeArtifactService.Artifact(
                "dag", airflowDagService.managedDagsDirectory().resolve(dagId + ".py"))));
            return task;
        } finally {
            task.setSyncSchedule(originalSchedule);
        }
    }

    private void captureExecutionArtifacts(IngestionExecution execution,
        List<com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeArtifactService.Artifact> files) {
        try {
            runtimeArtifacts.capture(execution.getId(), execution.getPreparationClaimId(), files);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("RUNTIME_ARTIFACT_CAPTURE_FAILED", failure);
        }
    }

    private String resolveOperator(IngestionTask task) {
        if (task == null) {
            return "system";
        }
        if (StringUtils.hasText(task.getLastModifiedBy())) {
            return task.getLastModifiedBy();
        }
        if (StringUtils.hasText(task.getCreatedBy())) {
            return task.getCreatedBy();
        }
        return "system";
    }

    private String toText(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return StringUtils.hasText(text) ? text : null;
    }

    private String integrationFailureMessage(Throwable throwable) {
        Throwable cursor = throwable;
        int hops = 0;
        while (cursor != null && hops < 8) {
            if (cursor instanceof InfraServiceSettingsRepository.SettingsReadException ||
                cursor instanceof AirflowClient.DagAccessException) {
                return cursor.getMessage();
            }
            cursor = cursor.getCause();
            hops++;
        }
        return null;
    }

    private String extractFailureMessage(Throwable throwable) {
        if (throwable == null) {
            return "Unknown error";
        }
        String integrationFailure = integrationFailureMessage(throwable);
        if (integrationFailure != null) {
            return integrationFailure;
        }
        java.util.LinkedHashSet<String> parts = new java.util.LinkedHashSet<>();
        Throwable cursor = throwable;
        int hops = 0;
        while (cursor != null && hops < 8) {
            String message = sanitizeErrorText(cursor.getMessage());
            if (StringUtils.hasText(message)) {
                parts.add(message);
            }
            cursor = cursor.getCause();
            hops++;
        }
        if (parts.isEmpty()) {
            return throwable.getClass().getSimpleName();
        }
        return truncateText(String.join(" | ", parts), 3000);
    }

    private String sanitizeErrorText(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String normalized = value
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replaceAll("\\s+", " ")
            .trim();
        return StringUtils.hasText(normalized) ? normalized : null;
    }

    private String truncateText(String value, int maxLen) {
        if (!StringUtils.hasText(value) || maxLen <= 0 || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen - 3) + "...";
    }

    private Instant parseAirflowInstant(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        if (!StringUtils.hasText(text)) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (Exception ex) {
            return null;
        }
    }

    private String extractDagRunId(Map<String, Object> airflowResult) {
        if (airflowResult == null) {
            return null;
        }
        Object payload = airflowResult.get("payload");
        if (!(payload instanceof Map<?, ?> payloadMap)) {
            return null;
        }
        Object dagRunId =
            firstNonBlank(payloadMap.get("dag_run_id"), payloadMap.get("dagRunId"), payloadMap.get("run_id"), payloadMap.get("runId"));
        return dagRunId == null ? null : dagRunId.toString().trim();
    }

    private Object firstNonBlank(Object... values) {
        if (values == null) {
            return null;
        }
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            String text = value.toString().trim();
            if (StringUtils.hasText(text)) {
                return value;
            }
        }
        return null;
    }

    /**
     * 获取任务的执行历史
     */
    @Transactional(readOnly = true)
    public Page<IngestionExecutionDTO> getExecutions(Long taskId, Pageable pageable) {
        return getExecutions(taskId, pageable, null, null, null);
    }

    @Transactional(readOnly = true)
    public Page<IngestionExecutionDTO> getExecutions(Long taskId, Pageable pageable, String status, String failureCategory) {
        return getExecutions(taskId, pageable, status, failureCategory, null);
    }

    @Transactional(readOnly = true)
    public Page<IngestionExecutionDTO> getExecutions(
        Long taskId,
        Pageable pageable,
        String status,
        String failureCategory,
        Integer revisionNumber
    ) {
        if (revisionNumber != null && revisionNumber <= 0) {
            throw new IllegalArgumentException("revisionNumber must be positive");
        }
        log.debug(
            "Request to get executions for task: {} status={} failureCategory={} revisionNumber={}",
            taskId,
            status,
            failureCategory,
            revisionNumber
        );
        return queryExecutions(taskId, pageable, status, failureCategory, revisionNumber).map(executionMapper::toDto);
    }

    private Page<IngestionExecution> queryExecutions(
        Long taskId,
        Pageable pageable,
        String status,
        String failureCategory,
        Integer revisionNumber
    ) {
        if (pageable.isPaged() && pageable.getSort().getOrderFor("id")==null) {
            Sort order=pageable.getSort().isSorted() ? pageable.getSort() : Sort.by(Sort.Direction.DESC,"createdAt");
            pageable=PageRequest.of(pageable.getPageNumber(),pageable.getPageSize(),order.and(Sort.by(Sort.Direction.DESC,"id")));
        }
        String normalizedStatus = toText(status);
        List<String> normalizedFailureCategories = parseFailureCategories(failureCategory);
        if (revisionNumber != null) {
            if (!StringUtils.hasText(normalizedStatus) && normalizedFailureCategories.isEmpty()) {
                return executionRepository.findByTaskIdAndRevisionNumber(taskId, revisionNumber, pageable);
            }
            boolean filterFailureCategories = !normalizedFailureCategories.isEmpty();
            List<String> queryFailureCategories = filterFailureCategories
                ? normalizedFailureCategories
                : List.of("__NO_FAILURE_CATEGORY_FILTER__");
            return executionRepository.findByTaskIdAndRevisionNumberWithFilters(
                taskId,
                revisionNumber,
                StringUtils.hasText(normalizedStatus) ? normalizedStatus : null,
                queryFailureCategories,
                filterFailureCategories,
                pageable
            );
        }
        if (StringUtils.hasText(normalizedStatus) && normalizedFailureCategories.size() > 1) {
            return executionRepository.findByTaskIdAndStatusIgnoreCaseAndFailureCategoriesIgnoreCase(
                taskId,
                normalizedStatus,
                normalizedFailureCategories,
                pageable
            );
        }
        if (StringUtils.hasText(normalizedStatus) && normalizedFailureCategories.size() == 1) {
            return executionRepository.findByTaskIdAndStatusIgnoreCaseAndFailureCategoryIgnoreCase(
                taskId,
                normalizedStatus,
                normalizedFailureCategories.get(0),
                pageable
            );
        }
        if (StringUtils.hasText(normalizedStatus)) {
            return executionRepository.findByTaskIdAndStatusIgnoreCase(taskId, normalizedStatus, pageable);
        }
        if (normalizedFailureCategories.size() > 1) {
            return executionRepository.findByTaskIdAndFailureCategoriesIgnoreCase(taskId, normalizedFailureCategories, pageable);
        }
        if (normalizedFailureCategories.size() == 1) {
            return executionRepository.findByTaskIdAndFailureCategoryIgnoreCase(taskId, normalizedFailureCategories.get(0), pageable);
        }
        return executionRepository.findByTaskId(taskId, pageable);
    }

    private List<String> parseFailureCategories(String value) {
        String normalized = toText(value);
        if (!StringUtils.hasText(normalized)) {
            return List.of();
        }
        List<String> categories = new ArrayList<>();
        for (String part : normalized.split("[,;|\\s]+")) {
            String item = toText(part);
            if (!StringUtils.hasText(item)) {
                continue;
            }
            String upper = item.toUpperCase(java.util.Locale.ROOT);
            if (!categories.contains(upper)) {
                categories.add(upper);
            }
        }
        return categories;
    }

    @Transactional(readOnly = true)
    public IngestionExecutionObservabilityDTO getExecutionObservability(
        Long taskId,
        String sourceType,
        UUID sourceDataSourceId,
        Instant from,
        Instant to,
        Integer days,
        Integer timeoutMinutes
    ) {
        int safeDays = days == null ? 7 : Math.max(1, Math.min(days, 90));
        int safeTimeoutMinutes = timeoutMinutes == null ? 10 : Math.max(1, Math.min(timeoutMinutes, 24 * 60));
        Instant windowEnd = to == null ? Instant.now() : to;
        Instant windowStart = from == null ? windowEnd.minus(Duration.ofDays(safeDays)) : from;
        if (windowStart.isAfter(windowEnd)) {
            throw new IllegalArgumentException("windowStart cannot be after windowEnd");
        }

        String normalizedSourceType = toText(sourceType);
        List<IngestionExecution> executions = taskId == null
            ? executionRepository.findByCreatedAtBetweenOrderByCreatedAtAsc(windowStart, windowEnd)
            : executionRepository.findByTaskIdAndCreatedAtBetweenOrderByCreatedAtAsc(taskId, windowStart, windowEnd);

        if (StringUtils.hasText(normalizedSourceType) || sourceDataSourceId != null) {
            List<IngestionExecution> filtered = new ArrayList<>();
            for (IngestionExecution execution : executions) {
                IngestionTask task = execution == null ? null : execution.getTask();
                if (task == null) {
                    continue;
                }
                if (StringUtils.hasText(normalizedSourceType)) {
                    String current = toText(task.getSourceType());
                    if (!normalizedSourceType.equalsIgnoreCase(current)) {
                        continue;
                    }
                }
                if (sourceDataSourceId != null && !sourceDataSourceId.equals(task.getSourceDataSourceId())) {
                    continue;
                }
                filtered.add(execution);
            }
            executions = filtered;
        }

        IngestionExecutionObservabilityDTO dto = new IngestionExecutionObservabilityDTO();
        dto.setTaskId(taskId);
        dto.setSourceType(normalizedSourceType);
        dto.setSourceDataSourceId(sourceDataSourceId);
        dto.setWindowStart(windowStart);
        dto.setWindowEnd(windowEnd);
        dto.setWindowDays(safeDays);
        dto.setTimeoutMinutes(safeTimeoutMinutes);

        Map<String, TrendAccumulator> trendMap = new LinkedHashMap<>();
        Map<String, Long> failureMap = new HashMap<>();
        Map<Long, Instant> pendingFailureMap = new HashMap<>();
        long total = 0L;
        long success = 0L;
        long failed = 0L;
        long running = 0L;
        long terminal = 0L;
        long timeout = 0L;
        long durationCount = 0L;
        long durationSecondsSum = 0L;
        long mttrCount = 0L;
        long mttrSecondsSum = 0L;
        long timeoutThresholdSeconds = safeTimeoutMinutes * 60L;

        for (IngestionExecution execution : executions) {
            if (execution == null) {
                continue;
            }
            total += 1;
            String status = normalizeStatus(execution.getStatus());
            boolean isSuccess = "success".equals(status);
            boolean isFailed = "failed".equals(status) || "error".equals(status);
            boolean isTerminal = isSuccess || isFailed;

            if (isSuccess) {
                success += 1;
            } else if (isFailed) {
                failed += 1;
            } else {
                running += 1;
            }
            if (isTerminal) {
                terminal += 1;
            }

            Long durationSeconds = durationSeconds(execution.getStartTime(), execution.getEndTime());
            if (isTerminal && durationSeconds != null) {
                durationCount += 1;
                durationSecondsSum += durationSeconds;
                if (durationSeconds > timeoutThresholdSeconds) {
                    timeout += 1;
                }
            }

            Instant point = executionPoint(execution);
            TrendAccumulator trend = trendMap.computeIfAbsent(toDay(point), key -> new TrendAccumulator());
            trend.total += 1;
            if (isSuccess) {
                trend.success += 1;
            } else if (isFailed) {
                trend.failed += 1;
            }
            if (isTerminal && durationSeconds != null && durationSeconds > timeoutThresholdSeconds) {
                trend.timeout += 1;
            }

            Long key = execution.getTask() != null ? execution.getTask().getId() : null;
            if (key == null) {
                key = -1L;
            }
            if (isFailed) {
                pendingFailureMap.putIfAbsent(key, point);
                String category = toText(execution.getFailureCategory());
                if (!StringUtils.hasText(category)) {
                    category = ExecutionFailureClassifier.classify(execution.getErrorMessage());
                }
                String normalizedCategory = StringUtils.hasText(category) ? category.toUpperCase() : ExecutionFailureClassifier.CATEGORY_RUNTIME;
                failureMap.put(normalizedCategory, failureMap.getOrDefault(normalizedCategory, 0L) + 1L);
            } else if (isSuccess) {
                Instant failureAt = pendingFailureMap.get(key);
                if (failureAt != null) {
                    long recover = Duration.between(failureAt, point).getSeconds();
                    if (recover >= 0) {
                        mttrCount += 1;
                        mttrSecondsSum += recover;
                    }
                    pendingFailureMap.remove(key);
                }
            }
        }

        dto.setTotal(total);
        dto.setSuccess(success);
        dto.setFailed(failed);
        dto.setRunning(running);
        dto.setTerminal(terminal);
        dto.setTimeout(timeout);
        dto.setSuccessRate(rate(success, terminal));
        dto.setTimeoutRate(rate(timeout, terminal));
        dto.setAvgDurationSeconds(durationCount == 0 ? null : round2((double) durationSecondsSum / durationCount));
        dto.setMttrSeconds(mttrCount == 0 ? null : round2((double) mttrSecondsSum / mttrCount));

        List<IngestionExecutionObservabilityDTO.FailureTopItem> topItems = failureMap.entrySet().stream()
            .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
            .limit(5)
            .map(entry -> new IngestionExecutionObservabilityDTO.FailureTopItem(entry.getKey(), entry.getValue()))
            .toList();
        dto.setFailureTop(topItems);

        List<IngestionExecutionObservabilityDTO.TrendItem> trendItems = trendMap.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(entry -> new IngestionExecutionObservabilityDTO.TrendItem(
                entry.getKey(),
                entry.getValue().total,
                entry.getValue().success,
                entry.getValue().failed,
                entry.getValue().timeout
            ))
            .toList();
        dto.setTrend(trendItems);

        return dto;
    }

    @Transactional(readOnly = true)
    public IngestionGovernanceOverviewDTO getGovernanceOverview(Integer hours) {
        int safeHours = hours == null ? 24 : Math.max(1, Math.min(hours, 7 * 24));
        Instant now = Instant.now();
        Instant from = now.minus(Duration.ofHours(safeHours));
        List<IngestionExecution> inProgress = executionRepository.findByStatusesIgnoreCase(List.of("running", "preparing"));
        List<IngestionExecution> recent = executionRepository.findByCreatedAtBetweenOrderByCreatedAtAsc(from, now);

        IngestionGovernanceOverviewDTO dto = new IngestionGovernanceOverviewDTO();
        dto.setGeneratedAt(now);
        long running = inProgress.stream().filter(e -> "running".equalsIgnoreCase(toText(e.getStatus()))).count();
        long preparing = inProgress.stream().filter(e -> "preparing".equalsIgnoreCase(toText(e.getStatus()))).count();
        dto.setRunning(running);
        dto.setPreparing(preparing);
        dto.setQueueLength(preparing);
        long queueWaitCount = 0L;
        long queueWaitSumSeconds = 0L;
        long queueWaitMaxSeconds = 0L;
        for (IngestionExecution execution : inProgress) {
            if (execution == null || !"preparing".equalsIgnoreCase(toText(execution.getStatus()))) {
                continue;
            }
            Instant queuedAt = execution.getStartTime() != null ? execution.getStartTime() : execution.getCreatedAt();
            if (queuedAt == null) {
                continue;
            }
            long waitSeconds = Math.max(0L, Duration.between(queuedAt, now).getSeconds());
            queueWaitCount += 1;
            queueWaitSumSeconds += waitSeconds;
            queueWaitMaxSeconds = Math.max(queueWaitMaxSeconds, waitSeconds);
        }
        dto.setAvgQueueWaitSeconds(queueWaitCount == 0 ? null : round2((double) queueWaitSumSeconds / queueWaitCount));
        dto.setMaxQueueWaitSeconds(queueWaitCount == 0 ? null : round2((double) queueWaitMaxSeconds));

        long blocked = 0L;
        long durationCount = 0L;
        long durationTotal = 0L;
        Map<String, SourceLoadAccumulator> sourceLoads = new LinkedHashMap<>();
        Map<String, ProjectLoadAccumulator> projectLoads = new LinkedHashMap<>();
        for (IngestionExecution execution : recent) {
            if (execution == null) {
                continue;
            }
            String error = toText(execution.getErrorMessage());
            if (StringUtils.hasText(error) && (error.contains("并发已达上限") || error.contains("执行窗口"))) {
                blocked += 1;
            }
            Long seconds = durationSeconds(execution.getStartTime(), execution.getEndTime());
            if (seconds != null && ("success".equalsIgnoreCase(toText(execution.getStatus())) || "failed".equalsIgnoreCase(toText(execution.getStatus())))) {
                durationCount += 1;
                durationTotal += seconds;
            }
        }
        dto.setBlockedByPolicy(blocked);
        dto.setAvgExecutionSeconds(durationCount == 0 ? null : round2((double) durationTotal / durationCount));

        for (IngestionExecution execution : inProgress) {
            if (execution == null || execution.getTask() == null) {
                continue;
            }
            IngestionTask task = execution.getTask();
            String key = (task.getSourceDataSourceId() == null ? "none" : task.getSourceDataSourceId().toString())
                + "|"
                + toText(task.getSourceType());
            SourceLoadAccumulator acc = sourceLoads.computeIfAbsent(
                key,
                k -> new SourceLoadAccumulator(task.getSourceDataSourceId(), toText(task.getSourceType()))
            );
            String projectKey = resolveProjectKey(task);
            ProjectLoadAccumulator projectAcc = projectLoads.computeIfAbsent(
                StringUtils.hasText(projectKey) ? projectKey : "default",
                k -> new ProjectLoadAccumulator(StringUtils.hasText(projectKey) ? projectKey : "default")
            );
            if ("running".equalsIgnoreCase(toText(execution.getStatus()))) {
                acc.running += 1;
                projectAcc.running += 1;
            } else if ("preparing".equalsIgnoreCase(toText(execution.getStatus()))) {
                acc.preparing += 1;
                projectAcc.preparing += 1;
            }
        }
        List<IngestionGovernanceOverviewDTO.SourceLoadItem> loads = sourceLoads.values().stream()
            .sorted((a, b) -> Long.compare((b.running + b.preparing), (a.running + a.preparing)))
            .map(acc -> new IngestionGovernanceOverviewDTO.SourceLoadItem(acc.sourceDataSourceId, acc.sourceType, acc.running, acc.preparing))
            .toList();
        dto.setSourceLoads(loads);
        List<IngestionGovernanceOverviewDTO.ProjectLoadItem> projectItems = projectLoads.values().stream()
            .sorted((a, b) -> Long.compare((b.running + b.preparing), (a.running + a.preparing)))
            .map(acc -> new IngestionGovernanceOverviewDTO.ProjectLoadItem(acc.projectKey, acc.running, acc.preparing))
            .toList();
        dto.setProjectLoads(projectItems);
        return dto;
    }

    private String normalizeStatus(String value) {
        String normalized = toText(value);
        return StringUtils.hasText(normalized) ? normalized.toLowerCase() : "";
    }

    private Long durationSeconds(Instant start, Instant end) {
        if (start == null || end == null) {
            return null;
        }
        long seconds = Duration.between(start, end).getSeconds();
        return seconds < 0 ? null : seconds;
    }

    private Instant executionPoint(IngestionExecution execution) {
        if (execution == null) {
            return Instant.now();
        }
        if (execution.getEndTime() != null) {
            return execution.getEndTime();
        }
        if (execution.getStartTime() != null) {
            return execution.getStartTime();
        }
        if (execution.getCreatedAt() != null) {
            return execution.getCreatedAt();
        }
        return Instant.now();
    }

    private String toDay(Instant point) {
        Instant safePoint = point == null ? Instant.now() : point;
        LocalDate day = safePoint.atZone(OBSERVABILITY_ZONE).toLocalDate();
        return OBSERVABILITY_DAY_FORMATTER.format(day);
    }

    private Double rate(long numerator, long denominator) {
        if (denominator <= 0) {
            return 0D;
        }
        return round2((numerator * 100.0D) / denominator);
    }

    private Double round2(double value) {
        return Math.round(value * 100.0D) / 100.0D;
    }

    private static final class TrendAccumulator {
        private long total;
        private long success;
        private long failed;
        private long timeout;
    }

    private GovernancePolicy resolveGovernancePolicy(IngestionTask task) {
        int maxConcurrentRuns = 1;
        int sourceConcurrencyLimit = 0;
        int projectConcurrencyLimit = 0;
        String projectKey = resolveProjectKey(task);
        String priority = "MEDIUM";
        String rejectPolicy = "REJECT";
        LocalTime windowStart = null;
        LocalTime windowEnd = null;
        ZoneId zone = GOVERNANCE_DEFAULT_ZONE;

        JsonNode syncConfig = task == null ? null : task.getSyncConfig();
        JsonNode governance = syncConfig == null ? null : syncConfig.path("governance");
        if (governance != null && !governance.isMissingNode() && !governance.isNull()) {
            maxConcurrentRuns = positiveOrDefault(governance.path("maxConcurrentRuns"), 1);
            sourceConcurrencyLimit = nonNegativeOrDefault(governance.path("sourceConcurrencyLimit"), 0);
            projectConcurrencyLimit = nonNegativeOrDefault(governance.path("projectConcurrencyLimit"), 0);
            String rawProjectKey = toText(governance.path("projectKey").asText(null));
            if (StringUtils.hasText(rawProjectKey)) {
                projectKey = rawProjectKey;
            }
            String rawPriority = toText(governance.path("priority").asText(null));
            if (StringUtils.hasText(rawPriority)) {
                priority = rawPriority.toUpperCase();
            }
            String rawReject = toText(governance.path("rejectPolicy").asText(null));
            if (StringUtils.hasText(rawReject)) {
                rejectPolicy = rawReject.toUpperCase();
            }
            String rawWindowStart = toText(governance.path("windowStart").asText(null));
            String rawWindowEnd = toText(governance.path("windowEnd").asText(null));
            if (StringUtils.hasText(rawWindowStart) && StringUtils.hasText(rawWindowEnd)) {
                windowStart = parseLocalTime(rawWindowStart);
                windowEnd = parseLocalTime(rawWindowEnd);
            }
            String rawZone = toText(governance.path("windowTimezone").asText(null));
            if (StringUtils.hasText(rawZone)) {
                try {
                    zone = ZoneId.of(rawZone);
                } catch (Exception ex) {
                    zone = GOVERNANCE_DEFAULT_ZONE;
                }
            }
        }
        if (task != null && task.getSyncConfig() != null
            && "bounded_replay".equals(task.getSyncConfig().path("incrementalPolicy").path("strategy").asText()))
            maxConcurrentRuns = 1; // One ordered replay writer per task, including cancellation drain.
        return new GovernancePolicy(
            maxConcurrentRuns,
            sourceConcurrencyLimit,
            projectConcurrencyLimit,
            projectKey,
            priority,
            rejectPolicy,
            windowStart,
            windowEnd,
            zone
        );
    }

    private String resolveProjectKey(IngestionTask task) {
        if (task == null) {
            return "default";
        }
        JsonNode syncConfig = task.getSyncConfig();
        JsonNode governance = syncConfig == null ? null : syncConfig.path("governance");
        if (governance != null && !governance.isMissingNode() && !governance.isNull()) {
            String configured = toText(governance.path("projectKey").asText(null));
            if (StringUtils.hasText(configured)) {
                return configured;
            }
        }
        return "default";
    }

    private boolean isWithinExecutionWindow(GovernancePolicy policy) {
        if (policy == null || policy.windowStart() == null || policy.windowEnd() == null) {
            return true;
        }
        LocalTime now = LocalTime.now(policy.zone());
        LocalTime start = policy.windowStart();
        LocalTime end = policy.windowEnd();
        if (start.equals(end)) {
            return true;
        }
        if (start.isBefore(end)) {
            return !now.isBefore(start) && now.isBefore(end);
        }
        return !now.isBefore(start) || now.isBefore(end);
    }

    private long countInProgressByTask(Long taskId) {
        return countInProgressByTask(taskId, null, null);
    }

    private long countInProgressByTask(Long taskId, Long excludeExecutionId, List<IngestionExecution> inProgressExecutions) {
        if (taskId == null) {
            return 0L;
        }
        List<IngestionExecution> rows = inProgressExecutions == null ? listInProgressExecutions() : inProgressExecutions;
        return rows.stream()
            .filter(execution -> execution != null && execution.getTask() != null)
            .filter(execution -> taskId.equals(execution.getTask().getId()))
            .filter(execution -> excludeExecutionId == null || !excludeExecutionId.equals(execution.getId()))
            .count();
    }

    private long countInProgressBySource(UUID sourceDataSourceId) {
        return countInProgressBySource(sourceDataSourceId, null, null);
    }

    private long countInProgressBySource(
        UUID sourceDataSourceId,
        Long excludeExecutionId,
        List<IngestionExecution> inProgressExecutions
    ) {
        if (sourceDataSourceId == null) {
            return 0L;
        }
        List<IngestionExecution> rows = inProgressExecutions == null ? listInProgressExecutions() : inProgressExecutions;
        return rows.stream()
            .filter(execution -> execution != null && execution.getTask() != null)
            .filter(execution -> sourceDataSourceId.equals(execution.getTask().getSourceDataSourceId()))
            .filter(execution -> excludeExecutionId == null || !excludeExecutionId.equals(execution.getId()))
            .count();
    }

    private long countInProgressByProject(String projectKey) {
        return countInProgressByProject(projectKey, null, null);
    }

    private long countInProgressByProject(
        String projectKey,
        Long excludeExecutionId,
        List<IngestionExecution> inProgressExecutions
    ) {
        if (!StringUtils.hasText(projectKey)) {
            return 0L;
        }
        List<IngestionExecution> rows = inProgressExecutions == null ? listInProgressExecutions() : inProgressExecutions;
        return rows.stream()
            .filter(execution -> execution != null && execution.getTask() != null)
            .filter(execution -> projectKey.equalsIgnoreCase(resolveProjectKey(execution.getTask())))
            .filter(execution -> excludeExecutionId == null || !excludeExecutionId.equals(execution.getId()))
            .count();
    }

    private List<IngestionExecution> listInProgressExecutions() {
        return executionRepository.findByStatusesIgnoreCase(IN_PROGRESS_STATUSES);
    }

    private int positiveOrDefault(JsonNode node, int defaultValue) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return defaultValue;
        }
        int value = node.asInt(defaultValue);
        return value > 0 ? value : defaultValue;
    }

    private int nonNegativeOrDefault(JsonNode node, int defaultValue) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return defaultValue;
        }
        int value = node.asInt(defaultValue);
        return value >= 0 ? value : defaultValue;
    }

    private LocalTime parseLocalTime(String value) {
        try {
            return LocalTime.parse(value);
        } catch (Exception ex) {
            return null;
        }
    }

    private record GovernancePolicy(
        int maxConcurrentRuns,
        int sourceConcurrencyLimit,
        int projectConcurrencyLimit,
        String projectKey,
        String priority,
        String rejectPolicy,
        LocalTime windowStart,
        LocalTime windowEnd,
        ZoneId zone
    ) {
        String windowDisplay() {
            if (windowStart == null || windowEnd == null) {
                return "N/A";
            }
            return windowStart + " - " + windowEnd + " (" + zone + ")";
        }
    }

    private static final class SourceLoadAccumulator {
        private final UUID sourceDataSourceId;
        private final String sourceType;
        private long running;
        private long preparing;

        private SourceLoadAccumulator(UUID sourceDataSourceId, String sourceType) {
            this.sourceDataSourceId = sourceDataSourceId;
            this.sourceType = sourceType;
        }
    }

    private static final class ProjectLoadAccumulator {
        private final String projectKey;
        private long running;
        private long preparing;

        private ProjectLoadAccumulator(String projectKey) {
            this.projectKey = projectKey;
        }
    }

    /**
     * 获取最新的执行记录
     */
    @Transactional(readOnly = true)
    public Optional<IngestionExecutionDTO> getLatestExecution(Long taskId) {
        return executionRepository.findFirstByTaskIdOrderByCreatedAtDesc(taskId).map(executionMapper::toDto);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> fetchExecutionLog(Long taskId, Long executionId, Integer tryNumber, String keyword, String scope) {
        IngestionTask task = taskRepository.findById(taskId)
            .orElseThrow(() -> new IllegalArgumentException("Task not found: " + taskId));
        IngestionExecution execution = executionRepository.findById(executionId)
            .orElseThrow(() -> new IllegalArgumentException("Execution not found: " + executionId));
        if (execution.getTask() == null || !taskId.equals(execution.getTask().getId())) {
            throw new IllegalArgumentException("Execution does not belong to task: " + taskId);
        }
        if (!isAirflowEnabled(task)) {
            return Map.of(
                "taskId", taskId,
                "executionId", executionId,
                "message", "Airflow 未启用，暂无日志"
            );
        }
        String dagId = airflowDagService.resolveDagIdForTask(task);
        String preferredTaskId = airflowDagService.resolveTaskIdForTask(task);
        String dagRunId = execution.getExecutionId();
        int resolvedTry = tryNumber == null ? 1 : Math.max(1, tryNumber);
        if (!StringUtils.hasText(dagRunId) || !StringUtils.hasText(dagId)) {
            return Map.of(
                "taskId", taskId,
                "executionId", executionId,
                "dagId", dagId,
                "dagRunId", dagRunId,
                "taskInstanceId", preferredTaskId,
                "tryNumber", resolvedTry,
                "message", "缺少 Airflow 执行信息，无法获取日志"
            );
        }
        List<String> candidates = resolveTaskLogCandidates(dagId, dagRunId, preferredTaskId);
        Map<String, Integer> tryHints = resolveTaskTryHints(dagId, dagRunId);
        Map<String, String> taskStates = resolveTaskStates(dagId, dagRunId);
        boolean aggregateAll = "all".equalsIgnoreCase(toText(scope));
        String selectedTaskId = StringUtils.hasText(preferredTaskId) ? preferredTaskId : null;
        int selectedTry = resolvedTry;
        String log = "";
        if (aggregateAll) {
            StringBuilder merged = new StringBuilder();
            for (String candidate : candidates) {
                if (!StringUtils.hasText(candidate)) {
                    continue;
                }
                List<Integer> tryCandidates = resolveTryCandidates(tryNumber, tryHints.get(candidate));
                for (Integer candidateTry : tryCandidates) {
                    int safeTry = candidateTry == null ? resolvedTry : Math.max(1, candidateTry);
                    String fetched = airflowClient.getTaskLog(dagId, dagRunId, candidate, safeTry).orElse("");
                    if (!StringUtils.hasText(fetched)) {
                        continue;
                    }
                    if (!StringUtils.hasText(selectedTaskId)) {
                        selectedTaskId = candidate;
                        selectedTry = safeTry;
                    }
                    merged
                        .append("===== TASK ")
                        .append(candidate)
                        .append(" (try ")
                        .append(safeTry)
                        .append(")")
                        .append(taskStates.containsKey(candidate) ? " state=" + taskStates.get(candidate) : "")
                        .append(" =====\n")
                        .append(fetched)
                        .append("\n\n");
                    break;
                }
            }
            log = merged.toString();
        } else {
            outer:
            for (String candidate : candidates) {
                if (!StringUtils.hasText(candidate)) {
                    continue;
                }
                List<Integer> tryCandidates = resolveTryCandidates(tryNumber, tryHints.get(candidate));
                for (Integer candidateTry : tryCandidates) {
                    int safeTry = candidateTry == null ? resolvedTry : Math.max(1, candidateTry);
                    String fetched = airflowClient.getTaskLog(dagId, dagRunId, candidate, safeTry).orElse("");
                    if (StringUtils.hasText(fetched)) {
                        selectedTaskId = candidate;
                        selectedTry = safeTry;
                        log = fetched;
                        break outer;
                    }
                }
            }
        }

        String filteredLog = filterLogByKeyword(log, keyword);
        String errorMessage = execution.getErrorMessage();
        String failureCategory = StringUtils.hasText(execution.getFailureCategory()) ? execution.getFailureCategory() : null;
        String failureAdvice = StringUtils.hasText(execution.getFailureAdvice()) ? execution.getFailureAdvice() : null;
        if (!StringUtils.hasText(failureCategory) && StringUtils.hasText(errorMessage)) {
            failureCategory = com.yuzhi.dts.ingestion.service.etl.ExecutionFailureClassifier.classify(errorMessage);
        }
        if (!StringUtils.hasText(failureAdvice) && StringUtils.hasText(failureCategory)) {
            failureAdvice = com.yuzhi.dts.ingestion.service.etl.ExecutionFailureClassifier.advice(failureCategory);
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("taskId", taskId);
        result.put("executionId", executionId);
        result.put("dagId", dagId);
        result.put("dagRunId", dagRunId);
        result.put("taskInstanceId", selectedTaskId);
        result.put("tryNumber", selectedTry);
        result.put("taskTryHints", tryHints);
        result.put("taskStates", taskStates);
        result.put("taskInstanceCandidates", candidates);
        result.put("scope", aggregateAll ? "all" : "single");
        result.put("keyword", toText(keyword));
        result.put("log", filteredLog);
        if (StringUtils.hasText(errorMessage)) {
            result.put("errorMessage", errorMessage);
        }
        if (StringUtils.hasText(failureCategory)) {
            result.put("failureCategory", failureCategory);
            result.put("failureAdvice", failureAdvice);
        }
        if (!StringUtils.hasText(filteredLog)) {
            result.put("message", StringUtils.hasText(log) ? "关键字过滤后无匹配日志" : "日志为空或未就绪");
        }
        return result;
    }

    private boolean isAirflowEnabled(IngestionTask task) {
        if (task == null) {
            return false;
        }
        if (!airflowAdapter.isEnabled()) {
            return false;
        }
        Boolean enabled = task.getAirflowEnabled();
        return enabled == null || Boolean.TRUE.equals(enabled);
    }

    private AdmissionArtifacts stageAdmissionArtifacts(IngestionTask draft, IngestionTaskRevision revision) {
        IngestionTask admittedPlan = snapshot(draft);
        admittedPlan.setStatus("active");
        admittedPlan.setAddaxJobPath(null);
        admittedPlan.setAirflowDagId(null);

        if (isDirectStructuredFileTask(admittedPlan) || isKafkaTask(admittedPlan)) {
            return new AdmissionArtifacts(
                admittedPlan,
                List.of(),
                null,
                draft.getAirflowDagId(),
                revision == null ? null : revision.getId()
            );
        }

        // A manual full-refresh plan without an existing DAG has no scheduler workload
        // to stage. Its Addax job and DAG are generated only after an execution record
        // exists, so full_refresh can bind the real execution ID and keep target
        // replacement non-destructive.
        String admissionSchedule = admittedPlan.getSyncSchedule();
        boolean manualSchedule = !StringUtils.hasText(admissionSchedule)
            || "manual".equalsIgnoreCase(admissionSchedule.trim())
            || "none".equalsIgnoreCase(admissionSchedule.trim());
        if (!isApiSourceTask(admittedPlan)
            && "full_refresh".equalsIgnoreCase(admittedPlan.getSyncMode())
            && manualSchedule
            && !StringUtils.hasText(draft.getAirflowDagId())) {
            return new AdmissionArtifacts(
                admittedPlan,
                List.of(),
                null,
                draft.getAirflowDagId(),
                revision == null ? null : revision.getId()
            );
        }

        String revisionKey = revision == null || revision.getId() == null
            ? "task_" + admittedPlan.getId() + "_" + UUID.randomUUID().toString().substring(0, 8)
            : "revision_" + revision.getId();
        List<String> generatedJobPaths = new ArrayList<>();
        AirflowDagService.StagedDag stagedDag = null;
        try {
            if (!isApiSourceTask(admittedPlan)) {
                com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource source =
                    resolveSource(admittedPlan, null);
                String originalName = admittedPlan.getName();
                admittedPlan.setName(
                    (StringUtils.hasText(originalName) ? originalName : "ingestion") + "-" + revisionKey
                );
                AddaxJobService.AddaxJobResult jobResult;
                try {
                    jobResult = source == null
                        ? addaxJobService.createJobFromTask(admittedPlan)
                        : addaxJobService.createJobFromTask(admittedPlan, source.readerType(), source.readerConfig());
                } finally {
                    admittedPlan.setName(originalName);
                }
                if (source != null && StringUtils.hasText(source.readerType())) {
                    admittedPlan.setSourceType(source.readerType());
                }
                admittedPlan.setAddaxJobPath(jobResult.jobPath());
                generatedJobPaths.add(jobResult.jobPath());
            }

            if (isAirflowEnabled(admittedPlan)) {
                admittedPlan.setAirflowDagId("ingestion_" + revisionKey);
                List<AddaxJobService.PerTableJob> perTableJobs = isApiSourceTask(admittedPlan)
                    ? List.of()
                    : addaxJobService.splitJobIntoPerTableFiles(admittedPlan.getAddaxJobPath());
                perTableJobs.stream()
                    .map(AddaxJobService.PerTableJob::hostJobPath)
                    .filter(StringUtils::hasText)
                    .forEach(generatedJobPaths::add);
                stagedDag = airflowDagService.stageDagForTask(
                    admittedPlan,
                    perTableJobs,
                    revision == null ? null : revision.getId(),
                    revision == null ? null : revision.getEffectiveConfigChecksum()
                );
                admittedPlan.setAirflowDagId(stagedDag.dagId());
            }
            return new AdmissionArtifacts(
                admittedPlan,
                List.copyOf(new java.util.LinkedHashSet<>(generatedJobPaths)),
                stagedDag,
                draft.getAirflowDagId(),
                revision == null ? null : revision.getId()
            );
        } catch (RuntimeException ex) {
            AdmissionArtifacts partial = new AdmissionArtifacts(
                admittedPlan,
                List.copyOf(new java.util.LinkedHashSet<>(generatedJobPaths)),
                stagedDag,
                draft.getAirflowDagId(),
                revision == null ? null : revision.getId()
            );
            discardAdmissionAttemptArtifacts(partial);
            throw ex;
        }
    }

    private boolean registerAdmissionArtifactLifecycle(AdmissionArtifacts artifacts) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return false;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                if (artifacts.revisionId() != null) {
                    reconcileAdmissionDagDeployment(artifacts.revisionId());
                }
            }

            @Override
            public void afterCompletion(int status) {
                boolean rolledBack = status != TransactionSynchronization.STATUS_COMMITTED;
                if (rolledBack) {
                    discardAdmissionAttemptArtifacts(artifacts);
                }
            }
        });
        return true;
    }

    private void discardAdmissionAttemptArtifacts(AdmissionArtifacts artifacts) {
        if (artifacts == null) {
            return;
        }
        for (String path : artifacts.generatedJobPaths()) {
            addaxJobService.deleteJobIfExists(path);
        }
        // The final path is revision-scoped and may already belong to a concurrent
        // admission winner. Outer transaction rollback owns only this attempt's
        // staged file. A published DAG may be removed only by the separately
        // transacted, revision-locked activation compensation below.
        airflowDagService.discardStagedDag(artifacts.stagedDag(), false);
    }

    private record AdmissionArtifacts(
        IngestionTask task,
        List<String> generatedJobPaths,
        AirflowDagService.StagedDag stagedDag,
        String previousAirflowDagId,
        Long revisionId
    ) {}

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void reconcileAdmissionDagDeployments() {
        if (accessContractService == null) {
            return;
        }
        for (IngestionTaskRevision revision : accessContractService.findDagDeploymentsNeedingReconciliation()) {
            try {
                reconcileAdmissionDagDeployment(revision.getId());
            } catch (RuntimeException ex) {
                log.error("Admission DAG reconciliation failed for revision {}: {}", revision.getId(), ex.getMessage(), ex);
            }
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void reconcileAdmissionDagDeployment(Long revisionId) {
        if (accessContractService == null) {
            throw new IllegalStateException("Access contract service is unavailable");
        }
        AtomicReference<AirflowDagService.StagedDag> stagedDagRef = new AtomicReference<>();
        AdmissionDagDeployment deployment;
        try {
            deployment = inRequiresNewTransaction(() -> {
                Long taskId = revisionRepository.findTaskIdById(revisionId)
                    .orElseThrow(() -> new IllegalStateException("Ingestion task revision not found: " + revisionId));
                IngestionTask canonical = taskRepository.findByIdForUpdate(taskId)
                    .orElseThrow(() -> new IllegalStateException("Admission task not found: " + taskId));
                IngestionTaskRevision revision = lockAdmissionRevision(revisionId);
                if (revision.getTask() == null || !taskId.equals(revision.getTask().getId())) {
                    throw new IllegalStateException("Admission revision task changed while acquiring locks: " + revisionId);
                }
                IngestionTask runtime = accessContractService.materializeExecutionTask(canonical, revisionId);
                AirflowDagService.StagedDag stagedDag = stagedDagFromRevision(revision, runtime);
                stagedDagRef.set(stagedDag);

                if (IngestionAccessContractService.REVISION_DRAFT.equals(revision.getState())) {
                    try {
                        if (!Files.exists(stagedDag.finalPath())) {
                            if (!Files.exists(stagedDag.stagedPath())) {
                                stagedDag = restageAdmissionDag(runtime, revision);
                                stagedDagRef.set(stagedDag);
                            }
                            String publishedDagId = airflowDagService.publishStagedDag(stagedDag);
                            if (!java.util.Objects.equals(runtime.getAirflowDagId(), publishedDagId)) {
                                throw new IllegalStateException("Published DAG identity does not match admitted revision");
                            }
                        }
                    } catch (RuntimeException publishError) {
                        throw new AdmissionDagPhaseException("PUBLISH", publishError);
                    }

                    try {
                        applyPlanSnapshot(canonical, runtime);
                        canonical.setStatus("active");
                        taskRepository.save(canonical);
                        accessContractService.activateDraftRevision(taskId);
                        accessContractService.markDagDeployment(
                            revisionId,
                            IngestionAccessContractService.DAG_DEPLOYMENT_RECONCILIATION_REQUIRED,
                            null
                        );
                    } catch (RuntimeException activationError) {
                        throw new AdmissionDagPhaseException("ACTIVATION", activationError);
                    }
                } else if (!IngestionAccessContractService.REVISION_ACTIVE.equals(revision.getState())) {
                    throw new IllegalStateException(
                        "Admission revision is not deployable: " + revisionId + " state=" + revision.getState()
                    );
                }
                return new AdmissionDagDeployment(revision, runtime);
            });
        } catch (AdmissionDagPhaseException phaseError) {
            if ("PUBLISH".equals(phaseError.phase())) {
                markDagReconciliationFailure(revisionId, "DAG_PUBLISH_FAILED: " + phaseError.getCause().getMessage());
            } else {
                compensateFailedAdmissionActivation(revisionId, stagedDagRef.get(), phaseError);
            }
            throw phaseError.unwrap();
        }
        if (deployment == null) {
            throw new IllegalStateException("Admission DAG reconciliation transaction returned no result");
        }
        IngestionTaskRevision revision = deployment.revision();
        IngestionTask runtime = deployment.runtime();

        try {
            if (StringUtils.hasText(revision.getPreviousAirflowDagId())
                && !revision.getPreviousAirflowDagId().equals(runtime.getAirflowDagId())) {
                airflowDagService.retireDagStrict(revision.getPreviousAirflowDagId(), runtime);
            }
            airflowDagService.setDagPausedStrict(runtime.getAirflowDagId(), false);
            inRequiresNewTransactionWithoutResult(() -> accessContractService.markDagDeployment(
                    revisionId,
                    IngestionAccessContractService.DAG_DEPLOYMENT_ACTIVE,
                    null
                ));
        } catch (RuntimeException ex) {
            markDagReconciliationFailure(revisionId, "DAG_CUTOVER_FAILED: " + ex.getMessage());
            throw ex;
        }
    }

    private void compensateFailedAdmissionActivation(
        Long revisionId,
        AirflowDagService.StagedDag stagedDag,
        AdmissionDagPhaseException activationError
    ) {
        try {
            inRequiresNewTransactionWithoutResult(() -> {
                IngestionTaskRevision current = lockAdmissionRevision(revisionId);
                if (IngestionAccessContractService.REVISION_ACTIVE.equals(current.getState())) {
                    return;
                }
                if (IngestionAccessContractService.REVISION_DRAFT.equals(current.getState()) && stagedDag != null) {
                    airflowDagService.discardStagedDagStrict(stagedDag, true);
                }
                accessContractService.markDagDeployment(
                    revisionId,
                    IngestionAccessContractService.DAG_DEPLOYMENT_RESTAGE_REQUIRED,
                    "DAG_ACTIVATION_FAILED: " + activationError.getCause().getMessage()
                );
            });
        } catch (RuntimeException compensationError) {
            markDagReconciliationFailure(
                revisionId,
                "DAG_ACTIVATION_FAILED: " + activationError.getCause().getMessage()
                    + "; DAG_COMPENSATION_FAILED: " + compensationError.getMessage()
            );
            activationError.addSuppressed(compensationError);
        }
    }

    private record AdmissionDagDeployment(IngestionTaskRevision revision, IngestionTask runtime) {}

    private IngestionTaskRevision lockAdmissionRevision(Long revisionId) {
        IngestionTaskRevision revision = entityManager.find(
            IngestionTaskRevision.class,
            revisionId,
            LockModeType.PESSIMISTIC_WRITE
        );
        if (revision == null) {
            throw new IllegalStateException("Ingestion task revision not found: " + revisionId);
        }
        return revision;
    }

    private static final class AdmissionDagPhaseException extends RuntimeException {
        private final String phase;

        private AdmissionDagPhaseException(String phase, RuntimeException cause) {
            super(cause.getMessage(), cause);
            this.phase = phase;
        }

        private String phase() {
            return phase;
        }

        private RuntimeException unwrap() {
            RuntimeException cause = (RuntimeException) getCause();
            for (Throwable suppressed : getSuppressed()) {
                cause.addSuppressed(suppressed);
            }
            return cause;
        }
    }

    private AirflowDagService.StagedDag restageAdmissionDag(IngestionTask runtime, IngestionTaskRevision revision) {
        List<AddaxJobService.PerTableJob> perTableJobs = isApiSourceTask(runtime)
            ? List.of()
            : addaxJobService.splitJobIntoPerTableFiles(runtime.getAddaxJobPath());
        AirflowDagService.StagedDag staged = airflowDagService.stageDagForTask(
            runtime,
            perTableJobs,
            revision.getId(),
            revision.getEffectiveConfigChecksum()
        );
        accessContractService.markDraftDagStaged(
            revision.getId(),
            staged.stagedPath().toString(),
            staged.finalPath().toString(),
            revision.getPreviousAirflowDagId()
        );
        return staged;
    }

    private AirflowDagService.StagedDag stagedDagFromRevision(IngestionTaskRevision revision, IngestionTask runtime) {
        if (!StringUtils.hasText(revision.getStagedDagPath()) || !StringUtils.hasText(revision.getPublishedDagPath())) {
            throw new IllegalStateException("Revision has no staged DAG paths: " + revision.getId());
        }
        return new AirflowDagService.StagedDag(
            runtime.getAirflowDagId(),
            Path.of(revision.getStagedDagPath()),
            Path.of(revision.getPublishedDagPath())
        );
    }

    private void markDagReconciliationFailure(Long revisionId, String error) {
        inRequiresNewTransactionWithoutResult(() -> accessContractService.markDagDeployment(
                revisionId,
                IngestionAccessContractService.DAG_DEPLOYMENT_RECONCILIATION_REQUIRED,
                truncateText(error, 4000)
            ));
    }

    private boolean planConfigChanged(IngestionTask before, IngestionTask current) {
        return executionConfigChanged(before, current)
            || !java.util.Objects.equals(before.getName(), current.getName())
            || !java.util.Objects.equals(before.getDescription(), current.getDescription())
            || !java.util.Objects.equals(before.getClassificationSeal(), current.getClassificationSeal())
            || !java.util.Objects.equals(before.getFieldClassifications(), current.getFieldClassifications());
    }

    public IngestionTaskDTO setSchedulePaused(Long taskId, boolean paused) {
        IngestionTask task = taskRepository.findByIdForUpdate(taskId)
            .orElseThrow(() -> new IllegalArgumentException("任务不存在: " + taskId));
        requireSecretMigrationReady(taskId);
        if (!statusEquals(task.getStatus(), "active") && !statusEquals(task.getStatus(), "paused")) {
            throw new IllegalStateException("TASK_SCHEDULE_STATE_INVALID");
        }
        if (!StringUtils.hasText(task.getAirflowDagId())) throw new IllegalStateException("TASK_SCHEDULE_DAG_MISSING");
        String requestedStatus = paused ? "paused" : "active";
        if (statusEquals(task.getStatus(), requestedStatus)) {
            if (!paused) requireResumableSchedule(task);
            return enrichTaskDto(taskMapper.toDto(task));
        }
        return transitionOperationalState(task, requestedStatus);
    }

    private void requireResumableSchedule(IngestionTask task) {
        IngestionTaskRevision revision = accessContractService.requireActiveRevision(task);
        if (!Integer.valueOf(1).equals(revision.getRuntimeDispatchVersion())
            || !StringUtils.hasText(revision.getPublishedDagPath())
            || !Files.isRegularFile(Path.of(revision.getPublishedDagPath()), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("INGESTION_SCHEDULE_READMISSION_REQUIRED：调度版本尚未迁移或文件缺失，请重新准入后启用");
        }
    }

    private IngestionTaskDTO transitionOperationalState(IngestionTask task, String requestedStatus) {
        if (statusEquals(task.getStatus(), "active") && statusEquals(requestedStatus, "paused")) {
            if (StringUtils.hasText(task.getAirflowDagId())) {
                airflowDagService.setDagPausedStrict(task.getAirflowDagId(), true);
            }
            task.setStatus("paused");
            IngestionTask saved = taskRepository.save(task);
            return enrichTaskDto(taskMapper.toDto(saved));
        }
        if (statusEquals(task.getStatus(), "paused") && statusEquals(requestedStatus, "active")) {
            classificationSealGuard.requireProductionSeal(task);
            if (StringUtils.hasText(task.getAirflowDagId())) {
                requireResumableSchedule(task);
                airflowDagService.setDagPausedStrict(task.getAirflowDagId(), false);
            }
            task.setStatus("active");
            IngestionTask saved = taskRepository.save(task);
            return enrichTaskDto(taskMapper.toDto(saved));
        }
        throw new IllegalStateException(
            "Unsupported operational state transition: " + task.getStatus() + " -> " + requestedStatus
        );
    }

    private IngestionTaskDTO saveDraftRevisionForActiveTask(
        IngestionTask activeTask,
        IngestionTaskDTO dto,
        Boolean qualityEnabledOverride
    ) {
        assertNoRawTaskSecrets(dto);
        IngestionTask draft = accessContractService.findLatestDraftRevision(activeTask.getId()).isPresent()
            ? accessContractService.materializeLatestDraft(activeTask)
            : snapshot(activeTask);
        draft.setSourceConfig(stripRawSecrets(draft.getSourceConfig()));
        draft.setDestinationConfig(stripRawSecrets(draft.getDestinationConfig()));
        draft.setAddaxConfig(stripRawSecrets(draft.getAddaxConfig()));
        IngestionTask beforeDraft = snapshot(draft);
        JsonNode previousClassificationSeal = copyJsonNode(draft.getClassificationSeal());

        taskMapper.partialUpdate(draft, dto);
        preserveAbsentManagedSecrets(beforeDraft, draft, dto);
        if (dto.getSyncConfig() != null) {
            draft.setSyncConfig(dto.getSyncConfig());
        }
        // Runtime artifact ids are owned by admission, never by the edit payload.
        draft.setAirflowDagId(activeTask.getAirflowDagId());
        draft.setStatus("draft");

        boolean sourceChanged = sourceIdentityChanged(beforeDraft, draft);
        if (classificationSealSubjectChanged(beforeDraft, draft)
            && java.util.Objects.equals(previousClassificationSeal, draft.getClassificationSeal())) {
            draft.setClassificationSeal(null);
            draft.setFieldClassifications(null);
        }
        if (sourceChanged && isFileSourceType(draft.getSourceType())) {
            // A newly uploaded file invalidates staging and every previous result.
            draft.setStagingTableName(null);
            draft.setPreCheckStatus(null);
        }
        if (isFileSourceType(draft.getSourceType()) && draft.getQualityPreCheckEnabled() == null) {
            draft.setQualityPreCheckEnabled(true);
        }

        accessContractService.recordDraftRevision(
            draft,
            dto.getQualityPolicyRef(),
            qualityEnabledOverride == null && !sourceChanged
        );

        try {
            changeLogService.recordTaskUpdate(beforeDraft, draft);
        } catch (Exception ex) {
            log.warn("Failed to record draft change log for active task: {}", activeTask.getId(), ex);
        }
        log.info("Saved draft revision for active ingestion task ID: {}", activeTask.getId());
        return enrichTaskDto(taskMapper.toDto(draft));
    }

    private void preserveAbsentManagedSecrets(IngestionTask managed, IngestionTask target, IngestionTaskDTO incoming) {
        if (target == null) {
            return;
        }
        // Managed credentials are resolved at runtime from platform secure_props.
        // Never inherit an omitted credential from the compatibility task row or
        // from an encrypted historical revision.
        target.setSourceConfig(stripRawSecrets(target.getSourceConfig()));
        target.setDestinationConfig(stripRawSecrets(target.getDestinationConfig()));
        target.setAddaxConfig(stripRawSecrets(target.getAddaxConfig()));
    }

    private void assertNoRawTaskSecrets(IngestionTaskDTO dto) {
        if (dto == null) {
            throw new IllegalArgumentException("ingestion task is required");
        }
        JsonNode fieldClassifications = OBJECT_MAPPER.createObjectNode()
            .set("fieldClassifications", dto.getFieldClassifications());
        if (IngestionSensitiveConfigSupport.containsRawSecrets(dto.getSourceConfig())
            || IngestionSensitiveConfigSupport.containsRawSecrets(dto.getDestinationConfig())
            || IngestionSensitiveConfigSupport.containsRawSecrets(dto.getAddaxConfig())
            || IngestionSensitiveConfigSupport.containsRawSecrets(fieldClassifications)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INGESTION_RAW_CREDENTIALS_FORBIDDEN");
        }
    }

    private JsonNode stripRawSecrets(JsonNode config) {
        if (config == null || config.isNull()) {
            return null;
        }
        return IngestionSensitiveConfigSupport.stripRawSecrets(config);
    }

    private void requireSecretMigrationReady(Long taskId) {
        if (secretMigrationService != null) {
            secretMigrationService.requireTaskReady(taskId);
        }
    }

    private <T> T inRequiresNewTransaction(Supplier<T> work) {
        return requiresNewExecutor == null ? work.get() : requiresNewExecutor.execute(work);
    }

    private void inRequiresNewTransactionWithoutResult(Runnable work) {
        if (requiresNewExecutor == null) {
            work.run();
            return;
        }
        requiresNewExecutor.executeWithoutResult(work);
    }

    private void applyPlanSnapshot(IngestionTask target, IngestionTask source) {
        target.setName(source.getName());
        target.setDescription(source.getDescription());
        target.setSourceType(source.getSourceType());
        target.setSourceDataSourceId(source.getSourceDataSourceId());
        target.setSourceConfig(copyJsonNode(source.getSourceConfig()));
        target.setDestinationType(source.getDestinationType());
        target.setDestinationConfig(copyJsonNode(source.getDestinationConfig()));
        target.setTargetDatasetId(source.getTargetDatasetId());
        target.setSyncMode(source.getSyncMode());
        target.setSyncSchedule(source.getSyncSchedule());
        target.setTableMapping(copyJsonNode(source.getTableMapping()));
        target.setSyncConfig(copyJsonNode(source.getSyncConfig()));
        target.setGraphDsl(copyJsonNode(source.getGraphDsl()));
        target.setClassificationSeal(copyJsonNode(source.getClassificationSeal()));
        target.setFieldClassifications(copyJsonNode(source.getFieldClassifications()));
        target.setAddaxConfig(copyJsonNode(source.getAddaxConfig()));
        target.setAddaxJobPath(source.getAddaxJobPath());
        target.setAirflowEnabled(source.getAirflowEnabled());
        target.setAirflowDagId(source.getAirflowDagId());
        target.setQualityPreCheckEnabled(source.getQualityPreCheckEnabled());
        target.setStagingTableName(source.getStagingTableName());
        target.setPreCheckStatus(source.getPreCheckStatus());
    }

    private IngestionTask snapshot(IngestionTask task) {
        if (task == null) {
            return null;
        }
        IngestionTask snap = new IngestionTask();
        snap.setId(task.getId());
        snap.setName(task.getName());
        snap.setDescription(task.getDescription());
        snap.setSourceType(task.getSourceType());
        snap.setSourceConfig(copyJsonNode(task.getSourceConfig()));
        snap.setSourceDataSourceId(task.getSourceDataSourceId());
        snap.setDestinationType(task.getDestinationType());
        snap.setDestinationConfig(copyJsonNode(task.getDestinationConfig()));
        snap.setTargetDatasetId(task.getTargetDatasetId());
        snap.setSyncMode(task.getSyncMode());
        snap.setSyncSchedule(task.getSyncSchedule());
        snap.setTableMapping(copyJsonNode(task.getTableMapping()));
        snap.setSyncConfig(copyJsonNode(task.getSyncConfig()));
        snap.setGraphDsl(copyJsonNode(task.getGraphDsl()));
        snap.setClassificationSeal(copyJsonNode(task.getClassificationSeal()));
        snap.setFieldClassifications(copyJsonNode(task.getFieldClassifications()));
        snap.setAddaxConfig(copyJsonNode(task.getAddaxConfig()));
        snap.setAirflowEnabled(task.getAirflowEnabled());
        snap.setAirflowDagId(task.getAirflowDagId());
        snap.setQualityPreCheckEnabled(task.getQualityPreCheckEnabled());
        snap.setStagingTableName(task.getStagingTableName());
        snap.setPreCheckStatus(task.getPreCheckStatus());
        snap.setStatus(task.getStatus());
        return snap;
    }

    private boolean executionConfigChanged(IngestionTask before, IngestionTask current) {
        return !java.util.Objects.equals(before.getSourceType(), current.getSourceType())
            || !java.util.Objects.equals(before.getSourceDataSourceId(), current.getSourceDataSourceId())
            || !java.util.Objects.equals(before.getSourceConfig(), current.getSourceConfig())
            || !java.util.Objects.equals(before.getDestinationType(), current.getDestinationType())
            || !java.util.Objects.equals(before.getDestinationConfig(), current.getDestinationConfig())
            || !java.util.Objects.equals(before.getTargetDatasetId(), current.getTargetDatasetId())
            || !java.util.Objects.equals(before.getSyncMode(), current.getSyncMode())
            || !java.util.Objects.equals(before.getSyncSchedule(), current.getSyncSchedule())
            || !java.util.Objects.equals(before.getTableMapping(), current.getTableMapping())
            || !java.util.Objects.equals(before.getSyncConfig(), current.getSyncConfig())
            || !java.util.Objects.equals(before.getGraphDsl(), current.getGraphDsl())
            || !java.util.Objects.equals(before.getAddaxConfig(), current.getAddaxConfig())
            || !java.util.Objects.equals(before.getAirflowEnabled(), current.getAirflowEnabled())
            || !java.util.Objects.equals(before.getAirflowDagId(), current.getAirflowDagId())
            || !java.util.Objects.equals(before.getQualityPreCheckEnabled(), current.getQualityPreCheckEnabled())
            || !java.util.Objects.equals(before.getStagingTableName(), current.getStagingTableName())
            || !java.util.Objects.equals(before.getPreCheckStatus(), current.getPreCheckStatus());
    }

    private void validateUploadedFileContents(IngestionTask task, byte[] plain) {
        String fileType = normalizeUploadedFileType(resolveUploadedFileType(task));
        int expected = resolveExpectedFileColumnCount(task.getSourceConfig());
        int actual;
        if (isCsvLikeExtension(fileType)) {
            actual = resolveUploadedFileColumnCount(fileType, plain, resolveSourceSheetSelector(task.getSourceConfig()));
        } else if ("json".equals(fileType) || "log".equals(fileType)) {
            String logTemplate = sourceConfigText(task.getSourceConfig(), "_logTemplate", "logTemplate");
            String logRegex = sourceConfigText(task.getSourceConfig(), "_logRegex", "logRegex");
            actual = fileUploadService.parseHeadersForUploadedBytes(fileType, plain, null, logTemplate, logRegex).size();
        } else {
            actual = excelParseService.validateForExecution(plain, resolveSourceSheetSelector(task.getSourceConfig()));
        }
        if (expected > 0 && actual != expected) {
            throw new IllegalArgumentException("入湖文件列数与配置不一致：配置 " + expected + " 列，实际 " + actual + " 列");
        }
    }

    private int resolveUploadedFileColumnCount(String fileType, byte[] plain, String sheetSelector) {
        String normalized = normalizeUploadedFileType(fileType);
        if (isCsvLikeExtension(normalized)) {
            try {
                return csvParseService.parseHeaders(new ByteArrayInputStream(plain)).size();
            } catch (Exception ex) {
                throw new IllegalArgumentException("CSV 入湖文件解析失败：" + ex.getMessage(), ex);
            }
        }
        if (isExcelLikeType(normalized)) {
            try {
                return fileUploadService.parseExcelHeaders(plain, sheetSelector).size();
            } catch (Exception ex) {
                throw new IllegalArgumentException("Excel 入湖文件解析失败：" + ex.getMessage(), ex);
            }
        }
        return -1;
    }

    private int resolveExpectedFileColumnCount(JsonNode sourceConfig) {
        if (sourceConfig == null) {
            return -1;
        }
        JsonNode fileColumnsNode = sourceConfig.path("_fileColumns");
        if (!fileColumnsNode.isArray()) {
            return -1;
        }
        return fileColumnsNode.size();
    }

    private String resolveUploadedFilePath(JsonNode sourceConfig) {
        if (sourceConfig == null) {
            return null;
        }
        for (String key : List.of("hostPath", "_filePath", "filePath", "path", "_containerPath", "containerPath")) {
            String value = sourceConfig.path(key).asText(null);
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String resolveUploadedFileType(IngestionTask task) {
        String sourceType = StringUtils.hasText(task.getSourceType()) ? task.getSourceType().toLowerCase(java.util.Locale.ROOT) : null;
        JsonNode sourceConfig = task.getSourceConfig();
        if (sourceConfig != null) {
            String configured = sourceConfig.path("_fileType").asText(null);
            if (StringUtils.hasText(configured)) {
                return normalizeUploadedFileType(configured);
            }
            configured = sourceConfig.path("fileType").asText(null);
            if (StringUtils.hasText(configured)) {
                return normalizeUploadedFileType(configured);
            }
            String originalName = sourceConfigText(sourceConfig, "_originalName", "originalName");
            if (StringUtils.hasText(originalName)) {
                String fromOriginal = extractFileTypeFromPath(originalName);
                if ("json".equals(fromOriginal) || "jsonl".equals(fromOriginal) || "ndjson".equals(fromOriginal)) {
                    return "json";
                }
                if ("log".equals(fromOriginal)) {
                    return "log";
                }
                if ("xlsx".equals(fromOriginal) || "xls".equals(fromOriginal)) {
                    return "excel";
                }
                if ("csv".equals(fromOriginal)) {
                    return "csv";
                }
            }
        }
        if ("json".equals(sourceType) || "jsonfilereader".equals(sourceType) || "jsonreader".equals(sourceType)) {
            return "json";
        }
        if ("log".equals(sourceType) || "logfilereader".equals(sourceType) || "logreader".equals(sourceType)) {
            return "log";
        }
        if ("txtfilereader".equals(sourceType) || "csv".equals(sourceType) || "txt".equals(sourceType)) {
            return "csv";
        }
        String filePath = resolveUploadedFilePath(sourceConfig);
        if (!StringUtils.hasText(filePath)) {
            return "csv".equals(sourceType) || "txt".equals(sourceType) ? "csv" : sourceType;
        }
        String extension = extractFileTypeFromPath(filePath);
        if (!StringUtils.hasText(extension)) {
            return "csv".equals(sourceType) || "txt".equals(sourceType) ? "csv" : sourceType;
        }
        if ("txt".equals(sourceType) || "txtfilereader".equals(sourceType)) {
            if (isCsvLikeExtension(extension)) {
                return "csv";
            }
        }
        return normalizeUploadedFileType(extension);
    }

    private String resolveSourceSheetSelector(JsonNode sourceConfig) {
        if (sourceConfig == null) {
            return null;
        }
        for (String key : List.of("_sheetName", "sheetName", "_sourceSheet", "sourceSheet", "sheet")) {
            String sheet = sourceConfig.path(key).asText(null);
            if (StringUtils.hasText(sheet)) {
                return sheet.trim();
            }
        }

        JsonNode sheetIndex = sourceConfig.path("_sheetIndex");
        if (sheetIndex.isMissingNode() || sheetIndex.isNull()) {
            sheetIndex = sourceConfig.path("sheetIndex");
        }
        if (sheetIndex.isInt()) {
            return String.valueOf(sheetIndex.intValue());
        }
        if (sheetIndex.isTextual() && StringUtils.hasText(sheetIndex.asText())) {
            return sheetIndex.asText().trim();
        }
        return null;
    }

    private boolean isCsvLikeExtension(String extension) {
        return "csv".equalsIgnoreCase(extension)
            || "tsv".equalsIgnoreCase(extension)
            || "txt".equalsIgnoreCase(extension)
            || "text".equalsIgnoreCase(extension);
    }

    private boolean isExcelLikeType(String type) {
        return "excel".equalsIgnoreCase(type)
            || "excelreader".equalsIgnoreCase(type)
            || "xls".equalsIgnoreCase(type)
            || "xlsx".equalsIgnoreCase(type);
    }

    private String normalizeUploadedFileType(String fileType) {
        if (!StringUtils.hasText(fileType)) {
            return "";
        }
        String normalized = stripEncryptionSuffix(fileType.trim().toLowerCase(java.util.Locale.ROOT));
        if ("txtfilereader".equals(normalized) || "txt".equals(normalized)) {
            return "csv";
        }
        if ("excelreader".equals(normalized)) {
            return "excel";
        }
        if ("jsonl".equals(normalized) || "ndjson".equals(normalized) || "jsonreader".equals(normalized) || "jsonfilereader".equals(normalized)) {
            return "json";
        }
        if ("log".equals(normalized) || "logreader".equals(normalized) || "logfilereader".equals(normalized)) {
            return "log";
        }
        if (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }

    private String extractFileTypeFromPath(String filePath) {
        if (!StringUtils.hasText(filePath)) {
            return "";
        }
        String safeName = stripEncryptionSuffix(filePath.trim());
        int dot = safeName.lastIndexOf('.');
        if (dot < 0 || dot >= safeName.length() - 1) {
            return "";
        }
        return safeName.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
    }

    private String stripEncryptionSuffix(String value) {
        if (!StringUtils.hasText(value)) {
            return value;
        }
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".enc") ? lower.substring(0, lower.length() - 4) : value;
    }

    private com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource resolveSource(
        IngestionTask task,
        com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource provided
    ) {
        if (provided != null) {
            return provided;
        }
        if (task == null || task.getSourceDataSourceId() == null) {
            return null;
        }
        // File sources have no dataSourceId-based connection
        if (isFileSourceType(task.getSourceType())) {
            return null;
        }
        List<String> sourceTables = resolveExplicitSourceTables(task);
        if (sourceTables.isEmpty() && !hasSourceQuerySql(task.getSourceConfig())) {
            sourceTables = discoverAllSourceTables(task);
        }
        return sourceResolver.resolve(task.getSourceDataSourceId(), sourceTables);
    }

    private List<String> resolveExplicitSourceTables(IngestionTask task) {
        if (task == null) {
            return List.of();
        }
        java.util.LinkedHashSet<String> tables = new java.util.LinkedHashSet<>();
        JsonNode mappings = task.getTableMapping();
        if (mappings != null && mappings.isArray()) {
            for (JsonNode mapping : mappings) {
                addSourceTable(tables, mapping == null ? null : mapping.get("source"));
            }
        }
        JsonNode sourceConfig = task.getSourceConfig();
        if (sourceConfig != null && sourceConfig.isObject()) {
            addSourceTable(tables, sourceConfig.get("table"));
            addSourceTable(tables, sourceConfig.get("tables"));
            JsonNode connection = sourceConfig.get("connection");
            if (connection != null && connection.isObject()) {
                addSourceTable(tables, connection.get("table"));
                addSourceTable(tables, connection.get("tables"));
            } else if (connection != null && connection.isArray()) {
                for (JsonNode entry : connection) {
                    if (entry != null && entry.isObject()) {
                        addSourceTable(tables, entry.get("table"));
                        addSourceTable(tables, entry.get("tables"));
                    }
                }
            }
        }
        return List.copyOf(tables);
    }

    private void addSourceTable(java.util.Set<String> tables, JsonNode value) {
        if (tables == null || value == null || value.isNull() || value.isMissingNode()) {
            return;
        }
        if (value.isArray()) {
            for (JsonNode item : value) {
                addSourceTable(tables, item);
            }
            return;
        }
        String table = value.asText("").trim();
        if (StringUtils.hasText(table) && !table.contains("${table}")) {
            tables.add(table);
        }
    }

    private boolean hasSourceQuerySql(JsonNode sourceConfig) {
        if (sourceConfig == null || !sourceConfig.isObject()) {
            return false;
        }
        if (hasNonEmptyJsonValue(sourceConfig.get("querySql"))) {
            return true;
        }
        JsonNode connection = sourceConfig.get("connection");
        if (connection != null && connection.isObject()) {
            return hasNonEmptyJsonValue(connection.get("querySql"));
        }
        if (connection != null && connection.isArray()) {
            for (JsonNode entry : connection) {
                if (entry != null && entry.isObject() && hasNonEmptyJsonValue(entry.get("querySql"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasNonEmptyJsonValue(JsonNode value) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return false;
        }
        if (value.isArray()) {
            for (JsonNode item : value) {
                if (hasNonEmptyJsonValue(item)) {
                    return true;
                }
            }
            return false;
        }
        return StringUtils.hasText(value.asText(""));
    }

    private List<String> discoverAllSourceTables(IngestionTask task) {
        if (jdbcMetadataService == null || task == null || task.getSourceDataSourceId() == null) {
            return List.of();
        }
        JdbcMetadataService.JdbcConnectionInfo info = sourceResolver.resolveJdbcInfo(task.getSourceDataSourceId());
        if (info == null || !StringUtils.hasText(info.jdbcUrl())) {
            return List.of();
        }
        String schema = sourceConfigText(task.getSourceConfig(), "schema", "schemaPattern", "database", "catalog");
        String tablePattern = sourceConfigText(task.getSourceConfig(), "tablePattern");
        List<JdbcMetadataService.TableMeta> discovered = jdbcMetadataService.listTables(info, schema, tablePattern, 0);
        java.util.LinkedHashSet<String> tables = new java.util.LinkedHashSet<>();
        for (JdbcMetadataService.TableMeta table : discovered) {
            if (table == null || !StringUtils.hasText(table.name())) {
                continue;
            }
            String tableName = table.name().trim();
            if (StringUtils.hasText(table.schema())) {
                tableName = table.schema().trim() + "." + tableName;
            }
            tables.add(tableName);
        }
        if (tables.isEmpty()) {
            throw new IllegalStateException("全部表接入未发现可用源表，请检查数据库/Schema 与表筛选条件");
        }
        log.info("Resolved all-table ingestion task {} to {} source table(s)", task.getId(), tables.size());
        return List.copyOf(tables);
    }

    private String sourceConfigText(JsonNode sourceConfig, String... keys) {
        if (sourceConfig == null || !sourceConfig.isObject() || keys == null) {
            return null;
        }
        for (String key : keys) {
            JsonNode value = sourceConfig.get(key);
            if (value == null || value.isNull() || value.isMissingNode()) {
                continue;
            }
            String text = value.asText("").trim();
            if (StringUtils.hasText(text)) {
                return text;
            }
        }
        return null;
    }

    private boolean isFileSourceType(String sourceType) {
        if (!org.springframework.util.StringUtils.hasText(sourceType)) return false;
        String lower = sourceType.toLowerCase(java.util.Locale.ROOT);
        return "excel".equals(lower)
            || "csv".equals(lower)
            || "json".equals(lower)
            || "log".equals(lower)
            || "txt".equals(lower)
            || "file".equals(lower)
            || "excelreader".equals(lower)
            || "txtfilereader".equals(lower)
            || "jsonfilereader".equals(lower)
            || "logfilereader".equals(lower)
            || "jsonreader".equals(lower)
            || "logreader".equals(lower);
    }

    private boolean isApiSourceTask(IngestionTask task) {
        return task != null && ApiConnectorTypes.isApiSourceType(task.getSourceType());
    }

    private Map<String, Integer> resolveTaskTryHints(String dagId, String dagRunId) {
        Map<String, Integer> hints = new java.util.LinkedHashMap<>();
        List<Map<String, Object>> instances = airflowClient.listTaskInstances(dagId, dagRunId).orElse(List.of());
        for (Map<String, Object> instance : instances) {
            if (instance == null || instance.isEmpty()) {
                continue;
            }
            String taskId = toText(instance.get("task_id"));
            if (!StringUtils.hasText(taskId)) {
                taskId = toText(instance.get("taskId"));
            }
            if (!StringUtils.hasText(taskId)) {
                continue;
            }
            Integer tryNumber = resolveInteger(instance.get("try_number"));
            if (tryNumber == null) {
                tryNumber = resolveInteger(instance.get("tryNumber"));
            }
            if (tryNumber == null) {
                tryNumber = resolveInteger(instance.get("try"));
            }
            if (tryNumber == null || tryNumber <= 0) {
                continue;
            }
            String normalizedTaskId = taskId.trim();
            hints.merge(normalizedTaskId, tryNumber, Integer::max);
        }
        return hints;
    }

    private List<Integer> resolveTryCandidates(Integer requestedTry, Integer hintTry) {
        java.util.LinkedHashSet<Integer> ordered = new java.util.LinkedHashSet<>();
        Integer safeHintTry = hintTry == null ? null : Math.max(1, hintTry);
        if (requestedTry != null) {
            ordered.add(Math.max(1, requestedTry));
            if (safeHintTry != null) {
                ordered.add(safeHintTry);
            }
        } else {
            if (safeHintTry != null) {
                ordered.add(safeHintTry);
                int fallbackCount = 0;
                for (int cursor = safeHintTry - 1; cursor >= 1 && fallbackCount < 2; cursor--) {
                    ordered.add(cursor);
                    fallbackCount++;
                }
            }
            ordered.add(1);
        }
        return new java.util.ArrayList<>(ordered);
    }

    private Integer resolveInteger(Object value) {
        if (value == null) {
            return null;
        }
        try {
            if (value instanceof Number number) {
                return number.intValue();
            }
            String text = value.toString().trim();
            if (!StringUtils.hasText(text)) {
                return null;
            }
            return Integer.parseInt(text);
        } catch (Exception ex) {
            return null;
        }
    }

    private List<String> resolveTaskLogCandidates(String dagId, String dagRunId, String preferredTaskId) {
        java.util.LinkedHashSet<String> ordered = new java.util.LinkedHashSet<>();
        List<Map<String, Object>> instances = airflowClient.listTaskInstances(dagId, dagRunId).orElse(List.of());
        java.util.LinkedHashSet<String> addaxTasks = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> otherTasks = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> discovered = new java.util.LinkedHashSet<>();
        for (Map<String, Object> instance : instances) {
            if (instance == null || instance.isEmpty()) {
                continue;
            }
            String taskId = toText(instance.get("task_id"));
            if (!StringUtils.hasText(taskId)) {
                taskId = toText(instance.get("taskId"));
            }
            if (!StringUtils.hasText(taskId)) {
                continue;
            }
            String normalized = taskId.trim();
            discovered.add(normalized);
            if (normalized.startsWith("addax_")) {
                addaxTasks.add(normalized);
            } else {
                otherTasks.add(normalized);
            }
        }
        if (StringUtils.hasText(preferredTaskId)) {
            String preferred = preferredTaskId.trim();
            if (discovered.isEmpty() || discovered.contains(preferred)) {
                ordered.add(preferred);
            }
        }
        ordered.addAll(addaxTasks);
        ordered.addAll(otherTasks);
        return new java.util.ArrayList<>(ordered);
    }

    private Map<String, String> resolveTaskStates(String dagId, String dagRunId) {
        Map<String, String> states = new java.util.LinkedHashMap<>();
        List<Map<String, Object>> instances = airflowClient.listTaskInstances(dagId, dagRunId).orElse(List.of());
        for (Map<String, Object> instance : instances) {
            if (instance == null || instance.isEmpty()) {
                continue;
            }
            String taskId = toText(instance.get("task_id"));
            if (!StringUtils.hasText(taskId)) {
                taskId = toText(instance.get("taskId"));
            }
            if (!StringUtils.hasText(taskId)) {
                continue;
            }
            String state = toText(instance.get("state"));
            states.put(taskId.trim(), state);
        }
        return states;
    }

    private String filterLogByKeyword(String log, String keyword) {
        if (!StringUtils.hasText(log)) {
            return "";
        }
        String normalizedKeyword = toText(keyword);
        if (!StringUtils.hasText(normalizedKeyword)) {
            return log;
        }
        String needle = normalizedKeyword.toLowerCase(java.util.Locale.ROOT);
        String[] lines = log.split("\r?\n");
        StringBuilder filtered = new StringBuilder();
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            if (line.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                filtered.append(line).append("\n");
            }
        }
        return filtered.toString();
    }

    private boolean sourceIdentityChanged(IngestionTask before, IngestionTask after) {
        if (before == null || after == null) {
            return false;
        }
        return !java.util.Objects.equals(before.getSourceDataSourceId(), after.getSourceDataSourceId())
            || !java.util.Objects.equals(before.getSourceType(), after.getSourceType())
            || !java.util.Objects.equals(classificationSourceIdentity(before), classificationSourceIdentity(after));
    }

    private boolean classificationSealSubjectChanged(IngestionTask before, IngestionTask after) {
        if (!sourceIdentityChanged(before, after)) {
            return false;
        }
        if (!java.util.Objects.equals(before.getSourceDataSourceId(), after.getSourceDataSourceId())
            || !java.util.Objects.equals(before.getSourceType(), after.getSourceType())) {
            return true;
        }
        if (!isFileSourceType(after.getSourceType()) && after.getSourceDataSourceId() != null) {
            // Managed non-file tasks seal classification on the managed data source
            // ("data-source:<sourceDataSourceId>"), not on request/query options in
            // sourceConfig (such as bodyTemplate, recordPath, pagination, or table filters).
            JsonNode seal = after.getClassificationSeal();
            if (seal != null && seal.isObject()) {
                String expectedSubjectKey = "data-source:" + after.getSourceDataSourceId();
                String subjectKey = seal.path("subjectKey").asText("").trim();
                return !expectedSubjectKey.equals(subjectKey);
            }
            return false;
        }
        return true;
    }

    private JsonNode classificationSourceIdentity(IngestionTask task) {
        JsonNode config = task.getSourceConfig();
        if (isFileSourceType(task.getSourceType()) && config != null && config.isObject()
            && config.hasNonNull("_fileId") && config.hasNonNull("_fileHash")) {
            // Managed file identity is sealed by id/hash; runtime paths are resolved
            // by the server and landing settings describe the destination only.
            com.fasterxml.jackson.databind.node.ObjectNode identity = config.deepCopy();
            identity.remove(java.util.List.of("_filePath", "_containerPath", "_fileLanding", "_autoId"));
            JsonNode columns = identity.get("_fileColumns");
            if (columns != null && columns.isArray()) {
                for (JsonNode column : columns) {
                    if (column.isObject()) {
                        // Destination types and labels do not change the sealed file
                        // or field identity; names and read settings still do.
                        ((com.fasterxml.jackson.databind.node.ObjectNode) column)
                            .remove(java.util.List.of("type", "length", "label", "description", "_odsMatched"));
                    }
                }
            }
            return identity;
        }
        return config;
    }

    private void recordTaskRevision(
        IngestionTask task,
        String qualityPolicyRef,
        boolean activateImmediately,
        boolean inheritPreviousQualityPolicyRef
    ) {
        if (accessContractService == null) {
            return;
        }
        accessContractService.recordDraftRevision(task, qualityPolicyRef, inheritPreviousQualityPolicyRef);
        if (activateImmediately) {
            accessContractService.activateDraftRevision(task.getId());
        }
    }

    private IngestionTaskDTO enrichTaskDto(IngestionTaskDTO dto) {
        return accessContractService == null ? dto : accessContractService.enrichTaskDto(dto);
    }

    private void enrichTaskDtos(List<IngestionTaskDTO> dtos) {
        if (accessContractService != null) {
            accessContractService.enrichTaskDtos(dtos);
        }
    }

}
