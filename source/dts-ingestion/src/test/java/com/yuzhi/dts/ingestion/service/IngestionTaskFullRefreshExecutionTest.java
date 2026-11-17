package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO;
import com.yuzhi.dts.ingestion.service.etl.AddaxJobService;
import com.yuzhi.dts.ingestion.service.etl.AirflowAdapter;
import com.yuzhi.dts.ingestion.service.etl.AirflowDagService;
import com.yuzhi.dts.ingestion.service.etl.DagPreheatService;
import com.yuzhi.dts.ingestion.service.etl.CsvParseService;
import com.yuzhi.dts.ingestion.service.etl.ExcelParseService;
import com.yuzhi.dts.ingestion.service.etl.FileUploadService;
import com.yuzhi.dts.ingestion.service.etl.IncrementalSyncService;
import com.yuzhi.dts.ingestion.service.etl.IngestionRetryService;
import com.yuzhi.dts.ingestion.service.etl.TargetTableProvisioner;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorRegistry;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import com.yuzhi.dts.ingestion.service.mapper.IngestionExecutionMapper;
import com.yuzhi.dts.ingestion.service.mapper.IngestionTaskMapper;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class IngestionTaskFullRefreshExecutionTest {

    @Mock
    private IngestionTaskRepository taskRepository;

    @Mock
    private IngestionTaskRevisionRepository revisionRepository;

    @Mock
    private IngestionExecutionRepository executionRepository;

    @Mock
    private IngestionTaskMapper taskMapper;

    @Mock
    private IngestionExecutionMapper executionMapper;

    @Mock
    private AddaxJobService addaxJobService;

    @Mock
    private AirflowAdapter airflowAdapter;

    @Mock
    private com.yuzhi.dts.ingestion.service.etl.AirflowClient airflowClient;

    @Mock
    private AirflowDagService airflowDagService;

    @Mock
    private com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver sourceResolver;

    @Mock
    private TargetTableProvisioner targetTableProvisioner;

    @Mock
    private IncrementalSyncService incrementalSyncService;

    @Mock
    private AuditService auditService;

    @Mock
    private IngestionTaskChangeLogService changeLogService;

    @Mock
    private ExcelParseService excelParseService;

    @Mock
    private FileUploadService fileUploadService;

    @Mock
    private CsvParseService csvParseService;

    @Mock
    private IngestionRetryService retryService;

    @Mock
    private DagPreheatService dagPreheatService;

    @Mock
    private PlatformInfraClient platformInfraClient;

    @Mock
    private SourceConnectorRegistry sourceConnectorRegistry;

    @Mock
    private ApiIngestionExecutor apiIngestionExecutor;

    @Mock
    private IngestionClassificationSealGuard classificationSealGuard;

    @Mock
    private jakarta.persistence.EntityManager entityManager;

    @Mock
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private IngestionTaskService service;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        service = new IngestionTaskService(
            taskRepository,
            revisionRepository,
            executionRepository,
            taskMapper,
            executionMapper,
            addaxJobService,
            airflowAdapter,
            airflowClient,
            airflowDagService,
            sourceResolver,
            targetTableProvisioner,
            incrementalSyncService,
            auditService,
            changeLogService,
            excelParseService,
            fileUploadService,
            csvParseService,
            retryService,
            dagPreheatService,
            platformInfraClient,
            sourceConnectorRegistry,
            apiIngestionExecutor,
            classificationSealGuard,
            entityManager,
            transactionManager,
            Runnable::run
        );
        org.springframework.test.util.ReflectionTestUtils.setField(service, "atomicModelRefresh",
            mock(com.yuzhi.dts.ingestion.service.etl.AtomicModelRefreshService.class));
        var admission = mock(IngestionResourceAdmission.class);
        lenient().when(admission.submit(any(), any())).thenReturn(true);
        lenient().when(admission.dispatch(any())).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "resourceAdmission", admission);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "runtimeArtifacts",
            mock(com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeArtifactService.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "fileExecutionSources",
            mock(com.yuzhi.dts.ingestion.service.etl.FileExecutionSourceService.class));


        // Initialize transaction synchronization for unit tests (execute() registers a post-commit hook)
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        }

        // Make TransactionTemplate actually execute the callback (needed for async trigger phase)
        org.mockito.Mockito.lenient().when(transactionManager.getTransaction(any()))
            .thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());

        org.mockito.Mockito.lenient().when(taskRepository.findByIdForUpdate(any(Long.class)))
            .thenAnswer(inv -> taskRepository.findById(inv.getArgument(0)));

        org.mockito.Mockito.lenient().when(addaxJobService.createJobFromTask(any(), any(), any(), any(), any()))
            .thenAnswer(inv -> {
                IngestionTask runtime = inv.getArgument(0);
                if (runtime == null) return null; // Mockito matcher placeholders during a test-specific override.
                String path = taskRepository.findById(runtime.getId()).orElseThrow().getAddaxJobPath();
                return new AddaxJobService.AddaxJobResult(runtime.getName(), path, Map.of());
            });

        lenient().when(airflowDagService.managedDagsDirectory()).thenReturn(java.nio.file.Path.of("/task-dags"));
        org.mockito.Mockito.lenient().when(airflowAdapter.isEnabled()).thenReturn(true);
        org.mockito.Mockito.lenient().when(airflowAdapter.triggerIfRequested(any(), anyMap(), eq(true), anyString()))
            .thenAnswer(inv -> Map.of("status", "triggered", "payload", Map.of("dag_run_id", inv.getArgument(3))));
        when(taskRepository.save(any(IngestionTask.class))).thenAnswer(inv -> inv.getArgument(0));

        // Track saved executions so findById can return them in the async trigger phase
        java.util.Map<Long, IngestionExecution> savedExecutions = new java.util.concurrent.ConcurrentHashMap<>();
        java.util.Map<Long, com.fasterxml.jackson.databind.JsonNode> committedSnapshots = new java.util.concurrent.ConcurrentHashMap<>();
        when(executionRepository.save(any(IngestionExecution.class))).thenAnswer(inv -> {
            IngestionExecution execution = inv.getArgument(0);
            if (execution.getId() == null) {
                execution.setId(900L);
            }
            savedExecutions.put(execution.getId(), execution);
            if (execution.getIncrementalReadSnapshot() == null) committedSnapshots.remove(execution.getId());
            else committedSnapshots.put(execution.getId(), execution.getIncrementalReadSnapshot().deepCopy());
            return execution;
        });
        org.mockito.Mockito.lenient().when(executionRepository.saveAndFlush(any())).thenAnswer(inv ->
            executionRepository.save(inv.getArgument(0)));
        org.mockito.Mockito.lenient().when(executionRepository.findByIdForUpdate(any(Long.class))).thenAnswer(inv -> {
            IngestionExecution saved = savedExecutions.get((Long) inv.getArgument(0));
            if (saved == null) return Optional.empty();
            IngestionExecution reloaded = new IngestionExecution();
            org.springframework.beans.BeanUtils.copyProperties(saved, reloaded);
            reloaded.setIncrementalReadSnapshot(committedSnapshots.get(saved.getId()));
            return Optional.of(reloaded);
        });
        org.mockito.Mockito.lenient().when(executionRepository.findById(any(Long.class))).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return java.util.Optional.ofNullable(savedExecutions.get(id));
        });
    }

    @AfterEach
    void tearDown() {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void execute_fullRefreshNonFile_shouldProvisionAndRecordDroppedTables() throws Exception {
        IngestionTask task = baseTask(101L, "mysqlreader", "full_refresh");
        task.setAddaxJobPath(Files.createTempFile("addax-job", ".json").toString());

        when(taskRepository.findById(101L)).thenReturn(Optional.of(task));
        when(addaxJobService.listWriterTablesFromJob(task.getAddaxJobPath())).thenReturn(List.of("public.t1", "public.t2"));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(101L);

        // Phase 2 runs in afterCommit — simulate by invoking registered synchronizations
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(targetTableProvisioner).ensureTargetTables(eq(task), eq(null), any(IngestionExecution.class));

        ArgumentCaptor<IngestionExecution> captor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, org.mockito.Mockito.atLeast(2)).save(captor.capture());
        IngestionExecution latest = captor.getAllValues().get(captor.getAllValues().size() - 1);
        assertThat(latest.getReplaceMode()).isEqualTo("FULL_REPLACE");
        assertThat(latest.getDroppedTables()).isEqualTo("public.t1,public.t2");
    }

    @Test
    void execute_fullRefreshFile_shouldSkipTargetProvisioner() {
        IngestionTask task = baseTask(102L, "csv", "full_refresh");
        task.setAddaxJobPath(null);

        when(taskRepository.findById(102L)).thenReturn(Optional.of(task));
        when(fileUploadService.verifyManagedUpload(eq("file-102"), eq(fileChecksum()), any()))
            .thenReturn(new FileUploadService.ManagedUpload("file-102", "/tmp/file-102.csv", "/opt/addax/jobs/uploads/file-102.csv", fileChecksum()));
        when(addaxJobService.createJobFromTask(eq(task), eq(null), eq(null), any(Map.class), any(Map.class)))
            .thenReturn(new AddaxJobService.AddaxJobResult("job.json", "/tmp/file-job.json", Map.of()));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(102L);

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(targetTableProvisioner, never()).ensureTargetTables(any(), any(), any());
    }

    @Test
    void execute_createNewManagedFileLanding_shouldAuditDestructiveIntent() {
        IngestionTask task = baseTask(106L, "excel", "full_refresh");
        ObjectNode sourceConfig = (ObjectNode) task.getSourceConfig().deepCopy();
        sourceConfig.set("_fileColumns", objectMapper.valueToTree(List.of(
            Map.of("safeName", "order_no", "type", "string")
        )));
        sourceConfig.set("_fileLanding", objectMapper.valueToTree(Map.of(
            "version", 1,
            "landingMode", "create_new",
            "referenceTable", "public.ods_orders",
            "targetTable", "public.ods_orders",
            "recreateConfirmed", true
        )));
        task.setSourceConfig(sourceConfig);
        task.setAddaxJobPath(null);

        when(taskRepository.findByIdForUpdate(106L)).thenReturn(Optional.of(task));
        when(taskRepository.findById(106L)).thenReturn(Optional.of(task));
        when(fileUploadService.verifyManagedUpload(eq("file-106"), eq(fileChecksum()), any()))
            .thenReturn(new FileUploadService.ManagedUpload(
                "file-106",
                "/tmp/file-106.xlsx",
                "/opt/addax/jobs/uploads/file-106.xlsx",
                fileChecksum()
            ));
        when(addaxJobService.createJobFromTask(eq(task), eq(null), eq(null), any(Map.class), any(Map.class)))
            .thenReturn(new AddaxJobService.AddaxJobResult("job.json", "/tmp/file-job.json", Map.of()));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(106L);
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(targetTableProvisioner).ensureTargetTables(eq(task), eq(null), any(IngestionExecution.class));
        verify(auditService).auditAction(
            eq("INGESTION_TASK_EXECUTE"),
            any(),
            eq(task.getName()),
            org.mockito.ArgumentMatchers.argThat(meta ->
                "create_new".equals(meta.get("landingMode"))
                    && "public.ods_orders".equals(meta.get("targetTable"))
                    && Boolean.TRUE.equals(meta.get("destructive"))
            )
        );
    }

    @Test
    void execute_fileTaskWithInvalidFormula_shouldFailInAsyncPhase() throws Exception {
        IngestionTask task = baseTask(104L, "excel", "full_refresh");
        java.nio.file.Path file = Files.createTempFile("formula-invalid", ".xlsx");
        ObjectNode sourceConfig = (ObjectNode) task.getSourceConfig().deepCopy();
        sourceConfig.put("_filePath", file.toString());
        task.setSourceConfig(sourceConfig);

        when(taskRepository.findById(104L)).thenReturn(Optional.of(task));
        when(fileUploadService.verifyManagedUpload(eq("file-104"), eq(fileChecksum()), any()))
            .thenAnswer(call -> {
                call.<java.util.function.Consumer<byte[]>>getArgument(2).accept("x".getBytes(StandardCharsets.UTF_8));
                return new FileUploadService.ManagedUpload("file-104", file.toString(), "/opt/addax/jobs/uploads/file-104.xlsx", fileChecksum());
            });
        org.mockito.Mockito.doThrow(new IllegalArgumentException("Excel 公式预检失败：A2 公式无法解析 -> 1/0"))
            .when(excelParseService)
            .validateForExecution(any(byte[].class), org.mockito.ArgumentMatchers.nullable(String.class));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(104L);

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(addaxJobService, never()).createJobFromTask(any(), any(), any(), any(), any());
        verify(targetTableProvisioner, never()).ensureTargetTables(any(), any(), any());
        ArgumentCaptor<IngestionExecution> captor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, org.mockito.Mockito.atLeast(2)).save(captor.capture());
        boolean hasFailed = captor.getAllValues().stream()
            .anyMatch(e -> "failed".equals(e.getStatus())
                && e.getErrorMessage() != null
                && e.getErrorMessage().contains("公式预检失败"));
        assertThat(hasFailed).isTrue();
    }

    @Test
    void execute_fileTaskWithHostPathFormula_shouldUseVerifiedManagedPath() throws Exception {
        IngestionTask task = baseTask(105L, "excel", "full_refresh");
        java.nio.file.Path clientFile = Files.createTempFile("formula-client-host", ".xlsx");
        java.nio.file.Path managedFile = Files.createTempFile("formula-managed-host", ".xlsx");
        ObjectNode sourceConfig = (ObjectNode) task.getSourceConfig().deepCopy();
        sourceConfig.put("hostPath", clientFile.toString());
        task.setSourceConfig(sourceConfig);

        when(taskRepository.findById(105L)).thenReturn(Optional.of(task));
        when(fileUploadService.verifyManagedUpload(eq("file-105"), eq(fileChecksum()), any()))
            .thenAnswer(call -> {
                call.<java.util.function.Consumer<byte[]>>getArgument(2).accept("y".getBytes(StandardCharsets.UTF_8));
                return new FileUploadService.ManagedUpload("file-105", managedFile.toString(), "/opt/addax/jobs/uploads/file-105.xlsx", fileChecksum());
            });
        org.mockito.Mockito.doThrow(new IllegalArgumentException("Excel 公式预检失败：A2 公式无法解析 -> not_existing_named_range"))
            .when(excelParseService)
            .validateForExecution(any(byte[].class), org.mockito.ArgumentMatchers.nullable(String.class));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(105L);

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(fileUploadService, org.mockito.Mockito.atLeastOnce()).verifyManagedUpload(eq("file-105"), eq(fileChecksum()), any());
        verify(fileUploadService, never()).readPlainBytes(clientFile);
        verify(addaxJobService, never()).createJobFromTask(any(), any(), any(), any(), any());
        verify(targetTableProvisioner, never()).ensureTargetTables(any(), any(), any());
        ArgumentCaptor<IngestionExecution> captor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, org.mockito.Mockito.atLeast(2)).save(captor.capture());
        boolean hasFailed = captor.getAllValues().stream()
            .anyMatch(e -> "failed".equals(e.getStatus())
                && e.getErrorMessage() != null
                && e.getErrorMessage().contains("公式预检失败"));
        assertThat(hasFailed).isTrue();
    }

    @Test
    void execute_airflowEnabledWithInvalidContainerJobPath_shouldFailReadable() throws Exception {
        IngestionTask task = baseTask(103L, "mysqlreader", "full_refresh");
        task.setAirflowEnabled(true);
        task.setAirflowDagId("task_test");
        task.setAddaxJobPath(Files.createTempFile("addax-job", ".json").toString());

        when(taskRepository.findById(103L)).thenReturn(Optional.of(task));
        when(airflowAdapter.isEnabled()).thenReturn(true);
        when(addaxJobService.splitJobIntoPerTableFiles(any())).thenReturn(List.of());
        when(airflowDagService.createExecutionDag(any(), any())).thenReturn("task_test");
        when(addaxJobService.toContainerJobPath(any())).thenReturn(null);

        // Phase 1 succeeds (returns "preparing" execution)
        service.execute(103L);

        // Phase 2 runs in afterCommit — the error is handled async via markExecutionFailed
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        ArgumentCaptor<IngestionExecution> captor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, org.mockito.Mockito.atLeast(2)).save(captor.capture());
        boolean hasFailed = captor.getAllValues().stream()
            .anyMatch(e -> "failed".equals(e.getStatus())
                && e.getErrorMessage() != null
                && e.getErrorMessage().contains("Addax 作业路径无效"));
        assertThat(hasFailed).isTrue();
    }


    @Test
    void incrementalRangeIsCommittedBeforeTargetPreparationStarts() throws Exception {
        var task = baseTask(201L, "mysqlreader", "incremental");
        task.setAddaxJobPath(Files.createTempFile("incremental-job", ".json").toString());
        when(taskRepository.findById(201L)).thenReturn(Optional.of(task));
        org.mockito.Mockito.doAnswer(inv -> {
            IngestionExecution execution = inv.getArgument(2);
            execution.setIncrementalReadSnapshot(objectMapper.createObjectNode().put("schemaVersion", 1));
            return null;
        }).when(incrementalSyncService).prepareReadSnapshot(any(), any(), any());

        service.execute(201L);
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        var order = org.mockito.Mockito.inOrder(incrementalSyncService, executionRepository,
            transactionManager, targetTableProvisioner);
        order.verify(incrementalSyncService).prepareReadSnapshot(any(), any(), any());
        order.verify(executionRepository).saveAndFlush(any());
        order.verify(transactionManager).commit(any());
        order.verify(targetTableProvisioner).ensureTargetTables(any(), any(), any());
    }

    @Test
    void cancellationWhileCapturingTheRangeDoesNotGenerateOrTriggerAJob() throws Exception {
        var task = baseTask(202L, "mysqlreader", "incremental");
        when(taskRepository.findById(202L)).thenReturn(Optional.of(task));
        org.mockito.Mockito.doAnswer(inv -> {
            ((IngestionExecution) inv.getArgument(2)).setStatus("cancelled");
            return null;
        }).when(incrementalSyncService).prepareReadSnapshot(any(), any(), any());

        service.execute(202L);
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(executionRepository).saveAndFlush(org.mockito.ArgumentMatchers.argThat(run -> run.getPreparationClaimId() != null));
        verify(addaxJobService, never()).createJobFromTask(any(), any(), any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(targetTableProvisioner);
    }

    @Test
    void aRangeQueryFailureIsVisibleAndNeverStartsTargetPreparation() throws Exception {
        var task = baseTask(203L, "mysqlreader", "incremental");
        when(taskRepository.findById(203L)).thenReturn(Optional.of(task));
        org.mockito.Mockito.doThrow(new java.sql.SQLException("source unavailable"))
            .when(incrementalSyncService).prepareReadSnapshot(any(), any(), any());

        service.execute(203L);
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        var current = executionRepository.findById(900L).orElseThrow();
        assertThat(current.getStatus()).isEqualTo("failed");
        assertThat(current.getErrorMessage()).contains("source unavailable");
        verify(addaxJobService, never()).createJobFromTask(any(), any(), any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(targetTableProvisioner);
    }

    @Test
    void aRepeatedPreparationCannotOverwriteThePersistedRange() {
        var task = baseTask(204L, "mysqlreader", "incremental");
        when(taskRepository.findById(204L)).thenReturn(Optional.of(task));
        service.execute(204L);
        var current = executionRepository.findById(900L).orElseThrow();
        var original = objectMapper.createObjectNode().put("upperWatermark", "20");
        current.setIncrementalReadSnapshot(original);
        executionRepository.saveAndFlush(current);
        org.mockito.Mockito.clearInvocations(executionRepository);

        var laterPreparation = new IngestionExecution();
        laterPreparation.setIncrementalReadSnapshot(objectMapper.createObjectNode().put("upperWatermark", "100"));
        Boolean accepted = org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,
            "saveIncrementalReadSnapshot", 204L, 900L, laterPreparation);

        assertThat(accepted).isTrue();
        assertThat(current.getIncrementalReadSnapshot()).isEqualTo(original);
        verify(executionRepository, never()).saveAndFlush(any());
    }


    @Test
    void aRevokedProductionSealStopsRangeCaptureBeforeSourceAccess() throws Exception {
        var task = baseTask(205L, "mysqlreader", "incremental");
        when(taskRepository.findById(205L)).thenReturn(Optional.of(task));
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(inv -> {
            if (checks.incrementAndGet() > 1) throw new IllegalStateException("classification revoked");
            return null;
        }).when(classificationSealGuard).requireProductionSeal(any());

        service.execute(205L);
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(incrementalSyncService, never()).prepareReadSnapshot(any(), any(), any());
        verify(addaxJobService, never()).createJobFromTask(any(), any(), any(), any(), any());
        assertThat(executionRepository.findById(900L).orElseThrow().getStatus()).isEqualTo("failed");
    }

    @Test
    void theSelectedTableLineageIsSavedWithItsFrozenRange() {
        var task = baseTask(206L, "mysqlreader", "incremental");
        when(taskRepository.findById(206L)).thenReturn(Optional.of(task));
        service.execute(206L);
        var prepared = new IngestionExecution();
        prepared.setIncrementalReadSnapshot(objectMapper.createObjectNode().put("upperWatermark", "20"));
        prepared.setSourceTables(objectMapper.createArrayNode().add("selected_source"));
        prepared.setTargetTables(objectMapper.createArrayNode().add("selected_target"));
        prepared.setTargetDatasetId(java.util.UUID.randomUUID());

        Boolean accepted = org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,
            "saveIncrementalReadSnapshot", 206L, 900L, prepared);

        assertThat(accepted).isTrue();
        var stored = executionRepository.findById(900L).orElseThrow();
        assertThat(stored.getSourceTables()).isEqualTo(prepared.getSourceTables());
        assertThat(stored.getTargetTables()).isEqualTo(prepared.getTargetTables());
        assertThat(stored.getTargetDatasetId()).isEqualTo(prepared.getTargetDatasetId());
    }

    private IngestionTask baseTask(Long id, String sourceType, String syncMode) {
        IngestionTask task = new IngestionTask();
        task.setId(id);
        task.setName("task-" + id);
        task.setStatus("active");
        task.setSourceType(sourceType);
        task.setDestinationType("postgresqlwriter");
        task.setSyncMode(syncMode);
        task.setAirflowEnabled(true);
        task.setCreatedBy("tester");
        task.setLastModifiedBy("tester");

        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("host", "localhost");
        if (sourceType != null && List.of("excel", "csv", "txt", "excelreader", "txtfilereader").contains(sourceType.toLowerCase())) {
            String fileId = "file-" + id;
            sourceConfig.put("_fileId", fileId);
            ObjectNode seal = objectMapper.createObjectNode();
            seal.put("fileId", fileId);
            seal.put("fileSubjectKey", "ingestion-upload:" + fileId);
            seal.put("fileChecksum", fileChecksum());
            task.setClassificationSeal(seal);
        }
        task.setSourceConfig(sourceConfig);
        return task;
    }

    private String fileChecksum() {
        return "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    }
}
