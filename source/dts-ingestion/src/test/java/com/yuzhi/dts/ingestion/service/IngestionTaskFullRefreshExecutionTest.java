package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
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
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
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
import java.util.UUID;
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
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private IngestionTaskService service;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        service = new IngestionTaskService(
            taskRepository,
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
            transactionManager,
            Runnable::run
        );

        // Initialize transaction synchronization for unit tests (execute() registers a post-commit hook)
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        }

        // Make TransactionTemplate actually execute the callback (needed for async trigger phase)
        org.mockito.Mockito.lenient().when(transactionManager.getTransaction(any()))
            .thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());

        when(airflowAdapter.isEnabled()).thenReturn(false);
        when(executionRepository.findFirstByTaskIdOrderByCreatedAtDesc(any(Long.class))).thenReturn(Optional.empty());
        when(taskRepository.save(any(IngestionTask.class))).thenAnswer(inv -> inv.getArgument(0));

        // Track saved executions so findById can return them in the async trigger phase
        java.util.Map<Long, IngestionExecution> savedExecutions = new java.util.concurrent.ConcurrentHashMap<>();
        when(executionRepository.save(any(IngestionExecution.class))).thenAnswer(inv -> {
            IngestionExecution execution = inv.getArgument(0);
            if (execution.getId() == null) {
                execution.setId(900L);
            }
            savedExecutions.put(execution.getId(), execution);
            return execution;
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
        ObjectNode destinationConfig = objectMapper.createObjectNode();
        destinationConfig.put("password", "writer-secret");
        task.setDestinationConfig(destinationConfig);

        when(taskRepository.findById(101L)).thenReturn(Optional.of(task));
        when(addaxJobService.needsJobRebuild(any())).thenReturn(false);
        when(addaxJobService.isJobConfigMalformed(any(java.nio.file.Path.class))).thenReturn(false);
        when(addaxJobService.listWriterTablesFromJob(task.getAddaxJobPath())).thenReturn(List.of("public.t1", "public.t2"));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(101L);

        // Phase 2 runs in afterCommit — simulate by invoking registered synchronizations
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(targetTableProvisioner).ensureTargetTables(eq(task), eq(null), any(IngestionExecution.class));
        verify(addaxJobService).resolveWriterColumnsIfNeeded(eq(task.getAddaxJobPath()), eq(destinationConfig));

        ArgumentCaptor<IngestionExecution> captor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, org.mockito.Mockito.atLeast(2)).save(captor.capture());
        IngestionExecution latest = captor.getAllValues().get(captor.getAllValues().size() - 1);
        assertThat(latest.getReplaceMode()).isEqualTo("FULL_REPLACE");
        assertThat(latest.getDroppedTables()).isEqualTo("public.t1,public.t2");
    }

    @Test
    void execute_fullRefreshFile_shouldSkipTargetProvisioner() {
        IngestionTask task = baseTask(102L, "excel", "full_refresh");
        task.setAddaxJobPath(null);

        when(taskRepository.findById(102L)).thenReturn(Optional.of(task));
        when(addaxJobService.createJobFromTask(eq(task), eq(null), eq(null), any(Map.class), any(Map.class)))
            .thenReturn(new AddaxJobService.AddaxJobResult("job.json", "/tmp/file-job.json", Map.of()));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(102L);

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(targetTableProvisioner, never()).ensureTargetTables(any(), any(), any());
    }

    @Test
    void execute_airflowJdbcTask_shouldProvisionTaskScopedCredentialVariables() throws Exception {
        UUID sourceId = UUID.fromString("00000000-0000-0000-0000-000000000104");
        IngestionTask task = baseTask(104L, "mysqlreader", "full_refresh");
        task.setSourceDataSourceId(sourceId);
        task.setAirflowEnabled(true);
        task.setAirflowDagId("task_mysql_manual");
        task.setAddaxJobPath(Files.createTempFile("addax-job", ".json").toString());
        ObjectNode destinationConfig = objectMapper.createObjectNode();
        destinationConfig.put("password", "writer-secret");
        task.setDestinationConfig(destinationConfig);

        PlatformInfraClient.DataSourceDetail detail = new PlatformInfraClient.DataSourceDetail(
            sourceId,
            "ptr_mysql",
            "mysql",
            "jdbc:mysql://mysql:3306/app",
            "root",
            null,
            null,
            Map.of(),
            Map.of("password", "reader-secret"),
            "active"
        );
        IngestionSourceResolver.ResolvedSource source = new IngestionSourceResolver.ResolvedSource(
            "mysqlreader",
            Map.of("password", "reader-secret"),
            detail
        );

        when(taskRepository.findById(104L)).thenReturn(Optional.of(task));
        when(airflowAdapter.isEnabled()).thenReturn(true);
        when(sourceResolver.resolve(eq(sourceId), any())).thenReturn(source);
        when(addaxJobService.createJobFromTask(eq(task), eq("mysqlreader"), eq(source.readerConfig()), any(Map.class), any(Map.class)))
            .thenReturn(new AddaxJobService.AddaxJobResult("job.json", task.getAddaxJobPath(), Map.of()));
        when(addaxJobService.listWriterTablesFromJob(task.getAddaxJobPath())).thenReturn(List.of("public.ods_orders"));
        when(addaxJobService.splitJobIntoPerTableFiles(task.getAddaxJobPath())).thenReturn(List.of());
        when(airflowDagService.readerPasswordVariableName(task)).thenReturn("DTS_ADDAX_READER_PASSWORD_TASK_104");
        when(airflowDagService.writerPasswordVariableName(task)).thenReturn("DTS_TARGET_DB_PASSWORD_TASK_104");
        when(airflowDagService.rebuildDagForTask(eq(task), any())).thenReturn("task_mysql_manual");
        when(addaxJobService.toContainerJobPath(task.getAddaxJobPath())).thenReturn("/opt/addax/jobs/task.json");
        when(airflowClient.upsertVariable(eq("DTS_ADDAX_READER_PASSWORD_TASK_104"), eq("reader-secret"), anyString()))
            .thenReturn(true);
        when(airflowClient.upsertVariable(eq("DTS_TARGET_DB_PASSWORD_TASK_104"), eq("writer-secret"), anyString()))
            .thenReturn(true);
        when(airflowAdapter.triggerIfRequested(any(), any(), eq(true)))
            .thenReturn(Map.of("status", "triggered", "dagRunId", "manual__104"));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(104L);

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(airflowClient).upsertVariable(eq("DTS_ADDAX_READER_PASSWORD_TASK_104"), eq("reader-secret"), anyString());
        verify(airflowClient).upsertVariable(eq("DTS_TARGET_DB_PASSWORD_TASK_104"), eq("writer-secret"), anyString());
        verify(airflowAdapter).triggerIfRequested(any(), any(), eq(true));
    }

    @Test
    void execute_fileTaskWithInvalidFormula_shouldFailInAsyncPhase() throws Exception {
        IngestionTask task = baseTask(105L, "excel", "full_refresh");
        java.nio.file.Path file = Files.createTempFile("formula-invalid", ".xlsx");
        ObjectNode sourceConfig = (ObjectNode) task.getSourceConfig().deepCopy();
        sourceConfig.put("_filePath", file.toString());
        task.setSourceConfig(sourceConfig);

        when(taskRepository.findById(105L)).thenReturn(Optional.of(task));
        when(fileUploadService.readPlainBytes(file)).thenReturn("x".getBytes(StandardCharsets.UTF_8));
        org.mockito.Mockito.doThrow(new IllegalArgumentException("Excel 公式预检失败：A2 公式无法解析 -> 1/0"))
            .when(excelParseService)
            .validateFormulaCells(any(byte[].class));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(105L);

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
    void execute_fileTaskWithHostPathFormula_shouldUseHostPath() throws Exception {
        IngestionTask task = baseTask(106L, "excel", "full_refresh");
        java.nio.file.Path file = Files.createTempFile("formula-invalid-host", ".xlsx");
        ObjectNode sourceConfig = (ObjectNode) task.getSourceConfig().deepCopy();
        sourceConfig.put("hostPath", file.toString());
        task.setSourceConfig(sourceConfig);

        when(taskRepository.findById(106L)).thenReturn(Optional.of(task));
        when(fileUploadService.readPlainBytes(file)).thenReturn("y".getBytes(StandardCharsets.UTF_8));
        org.mockito.Mockito.doThrow(new IllegalArgumentException("Excel 公式预检失败：A2 公式无法解析 -> not_existing_named_range"))
            .when(excelParseService)
            .validateFormulaCells(any(byte[].class));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        service.execute(106L);

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(fileUploadService).readPlainBytes(file);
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
        when(addaxJobService.needsJobRebuild(any())).thenReturn(false);
        when(addaxJobService.isJobConfigMalformed(any(java.nio.file.Path.class))).thenReturn(false);
        when(addaxJobService.splitJobIntoPerTableFiles(any())).thenReturn(List.of());
        when(airflowDagService.rebuildDagForTask(any(), any())).thenReturn("task_test");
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

    private IngestionTask baseTask(Long id, String sourceType, String syncMode) {
        IngestionTask task = new IngestionTask();
        task.setId(id);
        task.setName("task-" + id);
        task.setStatus("active");
        task.setSourceType(sourceType);
        task.setDestinationType("postgresqlwriter");
        task.setSyncMode(syncMode);
        task.setAirflowEnabled(false);
        task.setCreatedBy("tester");
        task.setLastModifiedBy("tester");

        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("host", "localhost");
        task.setSourceConfig(sourceConfig);
        return task;
    }
}
