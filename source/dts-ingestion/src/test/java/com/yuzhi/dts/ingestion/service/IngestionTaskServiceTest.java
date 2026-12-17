package com.yuzhi.dts.ingestion.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.domain.IngestionTaskRevision;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO;
import com.yuzhi.dts.ingestion.service.dto.IngestionTaskDTO;
import com.yuzhi.dts.ingestion.service.etl.AddaxJobService;
import com.yuzhi.dts.ingestion.service.etl.AirflowAdapter;
import com.yuzhi.dts.ingestion.service.etl.AirflowDagService;
import com.yuzhi.dts.ingestion.service.etl.AtomicModelRefreshService;
import com.yuzhi.dts.ingestion.service.etl.DagPreheatService;
import com.yuzhi.dts.ingestion.service.etl.ExcelParseService;
import com.yuzhi.dts.ingestion.service.etl.ExecutionFailureClassifier;
import com.yuzhi.dts.ingestion.service.etl.CsvParseService;
import com.yuzhi.dts.ingestion.service.etl.FileUploadService;
import com.yuzhi.dts.ingestion.service.etl.TargetTableProvisioner;
import com.yuzhi.dts.ingestion.service.etl.IncrementalSyncService;
import com.yuzhi.dts.ingestion.service.etl.IngestionRetryService;
import com.yuzhi.dts.ingestion.service.etl.JdbcMetadataService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionResult;
import com.yuzhi.dts.ingestion.service.etl.api.ApiHttpException;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnector;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorContext;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorRegistry;
import com.yuzhi.dts.ingestion.service.mapper.IngestionExecutionMapper;
import com.yuzhi.dts.ingestion.service.mapper.IngestionTaskMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Collections;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 单元测试：IngestionTaskService
 * 测试任务CRUD、执行和监控功能
 */
@ExtendWith(MockitoExtension.class)
class IngestionTaskServiceTest {

    private static final UUID TEST_SOURCE_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");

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
    private JdbcMetadataService jdbcMetadataService;

    @Mock
    private IngestionAccessContractService accessContractService;

    @Mock
    private IngestionTaskSecretMigrationService secretMigrationService;

    @Mock
    private IngestionRequiresNewExecutor requiresNewExecutor;

    @Mock
    private jakarta.persistence.EntityManager entityManager;

    @Mock
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private final IngestionLineageDeliveryStore lineageDeliveryStore = mock(IngestionLineageDeliveryStore.class);
    private IngestionTaskService ingestionTaskService;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setup() {
        objectMapper = new ObjectMapper();
        ingestionTaskService = new IngestionTaskService(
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
        lenient().when(airflowDagService.managedDagsDirectory()).thenReturn(java.nio.file.Path.of("/task-dags"));
        lenient().when(airflowAdapter.isEnabled()).thenReturn(true);
        lenient().when(airflowAdapter.triggerIfRequested(any(), anyMap(), eq(true), anyString()))
            .thenAnswer(inv -> Map.of("status", "triggered", "payload", Map.of("dag_run_id", inv.getArgument(3))));
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "atomicModelRefresh",
            mock(com.yuzhi.dts.ingestion.service.etl.AtomicModelRefreshService.class));
        var admission = mock(IngestionResourceAdmission.class);
        lenient().when(admission.submit(any(), any())).thenReturn(true);
        lenient().when(admission.dispatch(any())).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "resourceAdmission", admission);
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "runtimeArtifacts",
            mock(com.yuzhi.dts.ingestion.service.etl.IngestionRuntimeArtifactService.class));
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "fileExecutionSources",
            mock(com.yuzhi.dts.ingestion.service.etl.FileExecutionSourceService.class));

        ingestionTaskService.setLineageDeliveryStore(lineageDeliveryStore);
        ingestionTaskService.setSecretMigrationService(secretMigrationService);
        ingestionTaskService.setRequiresNewExecutor(requiresNewExecutor);
        ingestionTaskService.setJdbcMetadataService(jdbcMetadataService);
        lenient().when(requiresNewExecutor.execute(any())).thenAnswer(invocation ->
            invocation.<java.util.function.Supplier<?>>getArgument(0).get()
        );
        lenient().doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(requiresNewExecutor).executeWithoutResult(any(Runnable.class));
        lenient().when(taskRepository.findByIdForUpdate(any(Long.class))).thenAnswer(invocation ->
            taskRepository.findById(invocation.getArgument(0))
        );

        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        }

        // Make TransactionTemplate actually execute the callback (needed for async trigger phase)
        org.mockito.Mockito.lenient().when(transactionManager.getTransaction(any()))
            .thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());

        lenient().when(taskRepository.save(any(IngestionTask.class))).thenAnswer(inv -> {
            IngestionTask saved = inv.getArgument(0);
            if (saved.getId() == null) saved.setId(1L);
            return saved;
        });
        lenient().when(addaxJobService.createJobFromTask(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            IngestionTask runtime = inv.getArgument(0);
            if (runtime == null) return null; // Mockito matcher placeholders during an override.
            String path = taskRepository.findById(runtime.getId()).map(IngestionTask::getAddaxJobPath).orElse(null);
            return new AddaxJobService.AddaxJobResult(runtime.getName(), path, Map.of());
        });

        // Track saved executions so findById returns them in the async trigger phase
        java.util.Map<Long, IngestionExecution> savedExecutions = new java.util.concurrent.ConcurrentHashMap<>();
        org.mockito.Mockito.lenient().when(executionRepository.save(any(IngestionExecution.class))).thenAnswer(inv -> {
            IngestionExecution execution = inv.getArgument(0);
            if (execution.getId() == null) {
                execution.setId(System.nanoTime());
            }
            savedExecutions.put(execution.getId(), execution);
            return execution;
        });
        org.mockito.Mockito.lenient().when(executionRepository.saveAndFlush(any(IngestionExecution.class))).thenAnswer(inv -> {
            IngestionExecution execution = inv.getArgument(0);
            if (execution.getId() == null) {
                execution.setId(System.nanoTime());
            }
            savedExecutions.put(execution.getId(), execution);
            return execution;
        });
        org.mockito.Mockito.lenient().when(executionRepository.findById(any(Long.class))).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return Optional.ofNullable(savedExecutions.get(id));
        });
        org.mockito.Mockito.lenient().when(executionRepository.findByIdForUpdate(any(Long.class))).thenAnswer(inv ->
            executionRepository.findById(inv.getArgument(0)));
        org.mockito.Mockito.lenient().when(entityManager.find(
            eq(IngestionExecution.class),
            any(Long.class),
            eq(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        )).thenAnswer(inv -> savedExecutions.get(inv.<Long>getArgument(1)));
        org.mockito.Mockito.lenient().when(platformInfraClient.syncIngestionExecutionLineage(any(), any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void shouldCreateTaskSuccessfully() {
        // Given
        IngestionTaskDTO dto = createTestTaskDTO();
        IngestionTask entity = createTestTaskEntity();
        IngestionTask savedEntity = createTestTaskEntity();
        savedEntity.setId(1L);
        savedEntity.setCreatedBy("admin");

        when(taskMapper.toEntity(dto)).thenReturn(entity);
        when(taskRepository.save(entity)).thenReturn(savedEntity);
        when(taskMapper.toDto(savedEntity)).thenReturn(dto);

        // When
        IngestionTaskDTO result = ingestionTaskService.create(dto);

        // Then
        assertThat(result).isNotNull();
        verifyNoInteractions(addaxJobService, airflowDagService, dagPreheatService);
        verify(taskRepository).save(entity);

        // Verify audit
        verify(auditService).auditAction(
            eq("INGESTION_TASK_CREATE"),
            eq(AuditStage.SUCCESS),
            anyString(),
            any(Map.class)
        );
        assertThat(entity.getStatus()).isEqualTo("draft");
        verify(secretMigrationService).markNewTaskClean(1L);
    }

    @Test
    void createAndUpdateShouldRejectRawCredentialsBeforePersistence() {
        IngestionTaskDTO create = createTestTaskDTO();
        create.setSourceConfig(objectMapper.createObjectNode().put("password", "raw-secret"));

        assertThatThrownBy(() -> ingestionTaskService.create(create))
            .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class, exception -> {
                assertThat(exception.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST);
                assertThat(exception.getReason()).isEqualTo("INGESTION_RAW_CREDENTIALS_FORBIDDEN");
            });
        verify(taskRepository, never()).save(any());

        IngestionTaskDTO update = createTestTaskDTO();
        update.setId(9L);
        update.setDestinationConfig(objectMapper.createObjectNode().put("clientSecret", "raw-secret"));
        assertThatThrownBy(() -> ingestionTaskService.update(9L, update))
            .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class, exception -> {
                assertThat(exception.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST);
                assertThat(exception.getReason()).isEqualTo("INGESTION_RAW_CREDENTIALS_FORBIDDEN");
            });
        verify(taskRepository, never()).findByIdForUpdate(9L);

        IngestionTaskDTO classifiedCreate = createTestTaskDTO();
        classifiedCreate.setFieldClassifications(objectMapper.createObjectNode().put("authorization_date", "opaque-secret"));
        assertThatThrownBy(() -> ingestionTaskService.create(classifiedCreate))
            .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class, exception -> {
                assertThat(exception.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST);
                assertThat(exception.getReason()).isEqualTo("INGESTION_RAW_CREDENTIALS_FORBIDDEN");
            });
        verify(taskRepository, never()).save(any());

        IngestionTaskDTO classifiedUpdate = createTestTaskDTO();
        classifiedUpdate.setId(19L);
        classifiedUpdate.setFieldClassifications(objectMapper.createObjectNode().put("authorization_date", "opaque-secret"));
        assertThatThrownBy(() -> ingestionTaskService.update(19L, classifiedUpdate))
            .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class, exception -> {
                assertThat(exception.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST);
                assertThat(exception.getReason()).isEqualTo("INGESTION_RAW_CREDENTIALS_FORBIDDEN");
            });
        verify(taskRepository, never()).findByIdForUpdate(19L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void managedApiCredentialsShouldOverrideLegacyTaskSecretsAtRuntime() throws Exception {
        IngestionTask task = createTestTaskEntity();
        task.setSourceType("httpreader");
        task.setSourceDataSourceId(TEST_SOURCE_ID);
        task.setSourceConfig(objectMapper.readTree("""
            {"resource":{"path":"/orders"},"secrets":{"token":"legacy-task-token"}}
            """));
        var resolved = new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource(
            "httpreader",
            Map.of("baseUrl", "https://managed.example", "secrets", Map.of("token", "managed-runtime-token")),
            null
        );
        Method method = IngestionTaskService.class.getDeclaredMethod(
            "mergedApiSourceConfig",
            IngestionTask.class,
            com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource.class
        );
        method.setAccessible(true);

        Map<String, Object> merged = (Map<String, Object>) method.invoke(ingestionTaskService, task, resolved);

        assertThat(merged.get("baseUrl")).isEqualTo("https://managed.example");
        assertThat(merged.toString()).contains("managed-runtime-token").doesNotContain("legacy-task-token");
        assertThat(merged).containsKey("resource");
    }

    @Test
    @SuppressWarnings("unchecked")
    void managedApiConnectionEditsShouldOverrideStaleTaskConnectionSnapshot() throws Exception {
        IngestionTask task = createTestTaskEntity();
        task.setSourceType("httpreader");
        task.setSourceDataSourceId(TEST_SOURCE_ID);
        task.setSourceConfig(objectMapper.readTree("""
            {
              "baseUrl": "http://old-host/api",
              "authProvider": "apiKey",
              "auth": {"provider": "apiKey", "name": "old-key"},
              "requestPolicy": {"allowHttp": false},
              "defaultHeaders": {"X-Old": "stale"},
              "props": {"baseUrl": "http://old-host/api", "requestPolicy": {"allowHttp": false}},
              "resource": {"resourceId": "cost_center", "path": "/query/s10_fin_cost_center", "method": "GET"}
            }
            """));
        var resolved = new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource(
            "httpreader",
            Map.of(
                "readerType", "httpreader",
                "connectorType", "api",
                "baseUrl", "http://10.20.0.150/api",
                "authProvider", "bearerToken",
                "auth", Map.of("provider", "bearerToken", "tokenRef", "token"),
                "requestPolicy", Map.of("allowHttp", true),
                "secrets", Map.of("token", "fresh-token")
            ),
            null
        );
        Method method = IngestionTaskService.class.getDeclaredMethod(
            "mergedApiSourceConfig",
            IngestionTask.class,
            com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource.class
        );
        method.setAccessible(true);

        Map<String, Object> merged = (Map<String, Object>) method.invoke(ingestionTaskService, task, resolved);

        assertThat(merged.get("baseUrl")).isEqualTo("http://10.20.0.150/api");
        assertThat(merged.get("authProvider")).isEqualTo("bearerToken");
        assertThat((Map<String, Object>) merged.get("requestPolicy")).containsEntry("allowHttp", true);
        assertThat(merged).doesNotContainKey("defaultHeaders");
        assertThat((Map<String, Object>) merged.get("resource")).containsEntry("path", "/query/s10_fin_cost_center");
    }

    @Test
    void databaseAllSelectionShouldDiscoverTablesBeforeResolvingRuntimeSource() throws Exception {
        IngestionTask task = createTestTaskEntity();
        task.setSourceDataSourceId(TEST_SOURCE_ID);
        task.setSourceConfig(objectMapper.readTree("""
            {"readerType":"mysqlreader","column":["*"]}
            """));
        task.setTableMapping(objectMapper.createArrayNode());
        JdbcMetadataService.JdbcConnectionInfo connectionInfo = new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:mysql://mysql.example:3306/test_db",
            "managed-user",
            "managed-password",
            "com.mysql.cj.jdbc.Driver",
            null,
            Map.of()
        );
        var expected = new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource(
            "mysqlreader",
            Map.of("table", List.of("test_db.customer", "test_db.orders")),
            null
        );
        when(sourceResolver.resolveJdbcInfo(TEST_SOURCE_ID)).thenReturn(connectionInfo);
        when(jdbcMetadataService.listTables(connectionInfo, null, null, 0)).thenReturn(
            List.of(
                new JdbcMetadataService.TableMeta("test_db", "customer", "TABLE"),
                new JdbcMetadataService.TableMeta("test_db", "orders", "TABLE")
            )
        );
        when(sourceResolver.resolve(TEST_SOURCE_ID, List.of("test_db.customer", "test_db.orders"))).thenReturn(expected);

        Method method = IngestionTaskService.class.getDeclaredMethod(
            "resolveSource",
            IngestionTask.class,
            com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource.class
        );
        method.setAccessible(true);

        assertThat(method.invoke(ingestionTaskService, task, null)).isSameAs(expected);
        verify(sourceResolver).resolve(TEST_SOURCE_ID, List.of("test_db.customer", "test_db.orders"));
    }

    @Test
    void databaseQuerySqlShouldNotTriggerAllTableDiscovery() throws Exception {
        IngestionTask task = createTestTaskEntity();
        task.setSourceDataSourceId(TEST_SOURCE_ID);
        task.setSourceConfig(objectMapper.readTree("""
            {"readerType":"mysqlreader","querySql":["SELECT 1"]}
            """));
        var expected = new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource(
            "mysqlreader",
            Map.of("querySql", List.of("SELECT 1")),
            null
        );
        when(sourceResolver.resolve(TEST_SOURCE_ID, List.of())).thenReturn(expected);

        Method method = IngestionTaskService.class.getDeclaredMethod(
            "resolveSource",
            IngestionTask.class,
            com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource.class
        );
        method.setAccessible(true);

        assertThat(method.invoke(ingestionTaskService, task, null)).isSameAs(expected);
        verifyNoInteractions(jdbcMetadataService);
    }

    @Test
    void createMustNormalizeRequestedActiveStatusToDraft() {
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setStatus("active");
        IngestionTask entity = createTestTaskEntity();
        when(taskMapper.toEntity(dto)).thenReturn(entity);
        ingestionTaskService.create(dto);
        assertThat(entity.getStatus()).isEqualTo("draft");
        verify(taskRepository).save(entity);
        verifyNoInteractions(classificationSealGuard, addaxJobService, airflowDagService);
    }

    @Test
    void registeredResTaskIsImmediatelyExecutableWithoutCreatingAJob() {
        var landing = mock(com.yuzhi.dts.ingestion.service.etl.ResLandingService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "resLandingService", landing);
        ingestionTaskService.setAccessContractService(accessContractService);
        var entity = createTestTaskEntity();
        entity.setSourceDataSourceId(null);
        entity.setSourceType("txtfilereader");
        entity.setAirflowEnabled(false);
        entity.setSourceConfig(objectMapper.createObjectNode().put("_fileType", "res").put("_fileId", "upload"));
        var dto = createTestTaskDTO();
        dto.setSourceType("txtfilereader");
        dto.setSourceDataSourceId(null);
        dto.setSourceConfig(entity.getSourceConfig());
        when(taskMapper.toEntity(dto)).thenReturn(entity);
        ingestionTaskService.create(dto, null, true);
        assertThat(entity.getStatus()).isEqualTo("active");
        var order = org.mockito.Mockito.inOrder(classificationSealGuard, landing, accessContractService);
        order.verify(classificationSealGuard).requireProductionSeal(entity);
        order.verify(landing).register(entity);
        order.verify(accessContractService).recordDraftRevision(entity, dto.getQualityPolicyRef(), false);
        order.verify(accessContractService).activateDraftRevision(entity.getId());
        verifyNoInteractions(addaxJobService, airflowDagService);
    }

    @Test
    void explicitExecutionOfPreviouslyRegisteredResDraftReusesItsRevision() {
        var landing = mock(com.yuzhi.dts.ingestion.service.etl.ResLandingService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "resLandingService", landing);
        ingestionTaskService.setAccessContractService(accessContractService);
        var task = createTestTaskEntity();
        task.setId(3L);
        task.setAirflowEnabled(false);
        task.setSourceDataSourceId(null);
        task.setSourceType("txtfilereader");
        task.setSyncSchedule("manual");
        String hash = "b".repeat(64);
        task.setSourceConfig(objectMapper.createObjectNode().put("_fileType", "res").put("_fileId", "upload").put("_fileHash", hash));
        task.setClassificationSeal(createValidClassificationSeal().put("fileSubjectKey", "ingestion-upload:upload")
            .put("fileId", "upload").put("fileChecksum", hash));
        when(taskRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(task));
        when(fileUploadService.verifyManagedUpload(eq("upload"), eq(hash), any()))
            .thenReturn(new FileUploadService.ManagedUpload("upload", "/tmp/test.res.enc", "/uploads/test.res.enc", hash));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());
        ingestionTaskService.executeWithBatchId(3L, "res-3-upload");
        assertThat(task.getStatus()).isEqualTo("active");
        verify(classificationSealGuard).requireProductionSeal(task);
        verify(accessContractService).activateDraftRevision(3L);
        verify(accessContractService).bindActiveRevision(any(), eq(task));
        verify(landing, never()).register(any());
        verify(executionRepository).save(any(IngestionExecution.class));
    }

    @Test
    void createManagedFileDraftMustDeferRuntimeSideEffects() {
        String fileHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        ObjectNode seal = createValidClassificationSeal();
        seal.put("fileId", "file-001");
        seal.put("fileSubjectKey", "ingestion-upload:file-001");
        seal.put("fileChecksum", fileHash);
        ObjectNode sourceConfig = objectMapper.createObjectNode().put("_fileId", "file-001");
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setStatus("active");
        dto.setSourceType("csv");
        dto.setSourceDataSourceId(null);
        dto.setSourceConfig(sourceConfig);
        dto.setClassificationSeal(seal);
        dto.setFieldClassifications(objectMapper.createObjectNode());
        IngestionTask entity = createTestTaskEntity();
        entity.setSourceType("csv");
        entity.setSourceDataSourceId(null);
        entity.setSourceConfig(sourceConfig);
        entity.setClassificationSeal(seal);
        entity.setFieldClassifications(objectMapper.createObjectNode());

        when(taskMapper.toEntity(dto)).thenReturn(entity);
        ingestionTaskService.create(dto);
        assertThat(entity.getStatus()).isEqualTo("draft");
        verify(taskRepository).save(entity);
        verifyNoInteractions(fileUploadService, classificationSealGuard, addaxJobService, airflowDagService, dagPreheatService);
    }

    @Test
    void create_shouldNotPreheatDraftWithProvidedDagId() {
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setStatus("draft");
        dto.setAirflowDagId("provided-draft-dag");
        IngestionTask entity = createTestTaskEntity();
        entity.setId(1L);
        entity.setCreatedBy("admin");
        entity.setAirflowDagId("provided-draft-dag");

        when(taskMapper.toEntity(dto)).thenReturn(entity);
        when(taskRepository.save(entity)).thenReturn(entity);
        when(taskMapper.toDto(entity)).thenReturn(dto);

        ingestionTaskService.create(dto, null, true);

        verify(dagPreheatService, never()).preheatDag(anyString());
        verify(airflowDagService, never()).createExecutionDag(any(), anyList());
    }

    @Test
    void shouldHandleCreateTaskFailure() {
        IngestionTaskDTO dto = createTestTaskDTO();
        IngestionTask entity = createTestTaskEntity();
        when(taskMapper.toEntity(dto)).thenReturn(entity);
        when(taskRepository.save(entity)).thenThrow(new IllegalStateException("metadata persistence failed"));
        assertThatThrownBy(() -> ingestionTaskService.create(dto)).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("metadata persistence failed");
        verifyNoInteractions(addaxJobService, airflowDagService);
        verify(auditService, never()).auditAction(eq("INGESTION_TASK_CREATE"), eq(AuditStage.SUCCESS), anyString(), anyMap());
    }

    @Test
    void shouldFindTaskById() {
        // Given
        Long taskId = 1L;
        IngestionTask entity = createTestTaskEntity();
        entity.setId(taskId);
        IngestionTaskDTO dto = createTestTaskDTO();

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(entity));
        when(taskMapper.toDto(entity)).thenReturn(dto);

        // When
        Optional<IngestionTaskDTO> result = ingestionTaskService.findOne(taskId);

        // Then
        assertThat(result).isPresent();
        verify(taskRepository).findById(taskId);
    }

    @Test
    void shouldFindAllTasks() {
        // Given
        String status = "active";
        Pageable pageable = PageRequest.of(0, 20);
        List<IngestionTask> tasks = List.of(createTestTaskEntity());
        Page<IngestionTask> page = new PageImpl<>(tasks, pageable, 1);

        when(taskRepository.findByStatus(status, pageable)).thenReturn(page);
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(createTestTaskDTO());

        // When
        Page<IngestionTaskDTO> result = ingestionTaskService.findAll(status, pageable);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getContent()).hasSize(1);
        verify(taskRepository).findByStatus(status, pageable);
    }

    @Test
    void rejectsNewModelTargetOnCreateWhileAllowingLegacyBindingRemovalOnUpdate() {
        IngestionTaskDTO newBoundDto = createTestTaskDTO();
        var newDest = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        newDest.putObject("modelTarget").put("modelSpecId", "m-1");
        newBoundDto.setDestinationConfig(newDest);
        assertThatThrownBy(() -> ingestionTaskService.create(newBoundDto))
            .hasMessageContaining("INGESTION_MODEL_TARGET_DEPRECATED");

        Long taskId = 42L;
        IngestionTask bound = createTestTaskEntity();
        bound.setId(taskId);
        bound.setSourceDataSourceId(TEST_SOURCE_ID);
        var destination = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        destination.putObject("modelTarget").put("modelId", "m-1");
        bound.setDestinationConfig(destination);
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setId(taskId);
        doAnswer(invocation -> {
            invocation.<IngestionTask>getArgument(0).setDestinationConfig(
                new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("table", "ods_new_table"));
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(dto));
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(bound));
        when(taskRepository.save(any(IngestionTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(dto);

        assertThat(ingestionTaskService.update(taskId, dto)).isNotNull();
        verify(taskRepository).save(argThat(task -> !task.getDestinationConfig().has("modelTarget")));
    }

    @Test
    void rejectsAddingOrMutatingModelTargetOnUpdateWhilePreservingUnchangedLegacyBinding() {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();

        // 1. Adding modelTarget to an existing unbound task must be rejected
        Long unboundTaskId = 43L;
        IngestionTask unbound = createTestTaskEntity();
        unbound.setId(unboundTaskId);
        unbound.setSourceDataSourceId(TEST_SOURCE_ID);
        unbound.setDestinationConfig(mapper.createObjectNode().put("table", "ods_plain"));
        IngestionTaskDTO addBindingDto = createTestTaskDTO();
        addBindingDto.setId(unboundTaskId);
        doAnswer(invocation -> {
            var dest = mapper.createObjectNode();
            dest.putObject("modelTarget").put("modelSpecId", "m-new");
            invocation.<IngestionTask>getArgument(0).setDestinationConfig(dest);
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(addBindingDto));
        when(taskRepository.findByIdForUpdate(unboundTaskId)).thenReturn(Optional.of(unbound));

        assertThatThrownBy(() -> ingestionTaskService.update(unboundTaskId, addBindingDto))
            .hasMessageContaining("INGESTION_MODEL_TARGET_DEPRECATED");

        // 2. Changing an existing legacy modelTarget to a different model must be rejected
        Long legacyTaskId = 44L;
        IngestionTask legacy = createTestTaskEntity();
        legacy.setId(legacyTaskId);
        legacy.setSourceDataSourceId(TEST_SOURCE_ID);
        var legacyDest = mapper.createObjectNode();
        legacyDest.putObject("modelTarget").put("modelSpecId", "m-legacy");
        legacy.setDestinationConfig(legacyDest);
        IngestionTaskDTO mutateBindingDto = createTestTaskDTO();
        mutateBindingDto.setId(legacyTaskId);
        doAnswer(invocation -> {
            var dest = mapper.createObjectNode();
            dest.putObject("modelTarget").put("modelSpecId", "m-other");
            invocation.<IngestionTask>getArgument(0).setDestinationConfig(dest);
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(mutateBindingDto));
        when(taskRepository.findByIdForUpdate(legacyTaskId)).thenReturn(Optional.of(legacy));

        assertThatThrownBy(() -> ingestionTaskService.update(legacyTaskId, mutateBindingDto))
            .hasMessageContaining("INGESTION_MODEL_TARGET_DEPRECATED");

        // 3. Keeping an unchanged legacy modelTarget on a non-binding edit remains allowed for transition compatibility
        IngestionTaskDTO keepLegacyDto = createTestTaskDTO();
        keepLegacyDto.setId(legacyTaskId);
        keepLegacyDto.setDescription("updated description only");
        doAnswer(invocation -> {
            invocation.<IngestionTask>getArgument(0).setDescription("updated description only");
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(keepLegacyDto));
        when(taskRepository.save(any(IngestionTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(keepLegacyDto);

        assertThat(ingestionTaskService.update(legacyTaskId, keepLegacyDto)).isNotNull();
        verify(taskRepository).save(argThat(task ->
            task.getDestinationConfig() != null
                && "m-legacy".equals(task.getDestinationConfig().path("modelTarget").path("modelSpecId").asText())
        ));
    }

    @Test
    void shouldUpdateTask() {
        // Given
        Long taskId = 1L;
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setId(taskId);
        IngestionTask existingTask = createTestTaskEntity();
        existingTask.setId(taskId);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(existingTask));
        when(taskRepository.save(existingTask)).thenReturn(existingTask);
        when(taskMapper.toDto(existingTask)).thenReturn(dto);

        // When
        IngestionTaskDTO result = ingestionTaskService.update(taskId, dto);

        // Then
        assertThat(result).isNotNull();
        verify(taskMapper).partialUpdate(existingTask, dto);
        verify(taskRepository).save(existingTask);
    }

    @Test
    void updateActiveDraftShouldNotCopyManagedSecretIntoDraftTaskSnapshot() {
        Long taskId = 2L;
        IngestionTask active = createTestTaskEntity();
        active.setId(taskId);
        active.setStatus("active");
        active.setSourceDataSourceId(TEST_SOURCE_ID);
        active.setSourceConfig(objectMapper.createObjectNode()
            .put("endpoint", "https://api.example.test")
            .set("auth", objectMapper.createObjectNode().put("clientSecret", "managed-secret").put("clientId", "old")));
        IngestionTaskDTO incoming = createTestTaskDTO();
        incoming.setId(taskId);
        incoming.setStatus("draft");
        incoming.setSourceConfig(objectMapper.createObjectNode()
            .put("endpoint", "https://api.example.test/v2")
            .set("auth", objectMapper.createObjectNode().put("clientId", "new")));

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(active));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.empty());
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            IngestionTaskDTO patchDto = invocation.getArgument(1);
            target.setSourceConfig(patchDto.getSourceConfig());
            target.setStatus(patchDto.getStatus());
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(incoming));
        when(accessContractService.recordDraftRevision(any(IngestionTask.class), isNull(), anyBoolean()))
            .thenAnswer(invocation -> new IngestionTaskRevision());
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(incoming);
        when(accessContractService.enrichTaskDto(incoming)).thenReturn(incoming);

        ingestionTaskService.update(taskId, incoming);

        ArgumentCaptor<IngestionTask> draft = ArgumentCaptor.forClass(IngestionTask.class);
        verify(accessContractService).recordDraftRevision(draft.capture(), isNull(), anyBoolean());
        assertThat(draft.getValue().getSourceConfig().path("auth").has("clientSecret")).isFalse();
        assertThat(draft.getValue().getSourceConfig().path("auth").path("clientId").asText()).isEqualTo("new");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = { "target", "file", "fields", "metadata", "renamed", "length" })
    void managedFileDraftPreservesSealOnlyWhenSourceEvidenceIsUnchanged(String change) {
        IngestionTask active = createTestTaskEntity();
        active.setId(2L);
        active.setStatus("active");
        active.setSourceType("txtfilereader");
        active.setSourceDataSourceId(null);
        var source = objectMapper.createObjectNode().put("_fileId", "file-1").put("_fileHash", "hash-1")
            .put("_filePath", "/managed/file-1").put("_containerPath", "/container/file-1");
        source.set("_fileLanding", objectMapper.createObjectNode().put("targetTable", "old_target"));
        var columns = objectMapper.createArrayNode();
        columns.addObject().put("name", "record_id");
        source.set("_fileColumns", columns);
        active.setSourceConfig(source);
        active.setClassificationSeal(createValidClassificationSeal());
        active.setFieldClassifications(objectMapper.createObjectNode().put("record_id", "INTERNAL"));
        var updated = source.deepCopy();
        updated.remove(java.util.List.of("_filePath", "_containerPath"));
        updated.set("_fileLanding", objectMapper.createObjectNode().put("targetTable", "model_target"));
        if ("file".equals(change)) updated.put("_fileHash", "hash-2");
        if ("fields".equals(change)) updated.set("_fileColumns", objectMapper.createArrayNode());
        if ("metadata".equals(change)) ((ObjectNode) updated.path("_fileColumns").get(0))
            .put("type", "varchar").put("label", "QA label").put("description", "Target description").put("_odsMatched", true);
        if ("renamed".equals(change)) ((ObjectNode) updated.path("_fileColumns").get(0)).put("name", "different_id");
        if ("length".equals(change)) ((ObjectNode) source.path("_fileColumns").get(0)).put("length", 500);
        IngestionTaskDTO incoming = createTestTaskDTO();
        incoming.setId(2L);
        incoming.setStatus("draft");
        incoming.setSourceConfig(updated);
        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(active));
        when(accessContractService.findLatestDraftRevision(2L)).thenReturn(Optional.empty());
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            target.setSourceConfig(updated);
            target.setStatus("draft");
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(incoming));
        when(accessContractService.recordDraftRevision(any(IngestionTask.class), isNull(), anyBoolean()))
            .thenReturn(new IngestionTaskRevision());
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(incoming);
        when(accessContractService.enrichTaskDto(incoming)).thenReturn(incoming);

        ingestionTaskService.update(2L, incoming);

        ArgumentCaptor<IngestionTask> draft = ArgumentCaptor.forClass(IngestionTask.class);
        verify(accessContractService).recordDraftRevision(draft.capture(), isNull(), anyBoolean());
        if ("target".equals(change) || "metadata".equals(change) || "length".equals(change)) {
            assertThat(draft.getValue().getClassificationSeal()).isEqualTo(active.getClassificationSeal());
            assertThat(draft.getValue().getFieldClassifications()).isEqualTo(active.getFieldClassifications());
        } else {
            assertThat(draft.getValue().getClassificationSeal()).isNull();
            assertThat(draft.getValue().getFieldClassifications()).isNull();
        }
    }

    @Test
    void activeManagedApiEditShouldPreserveSameSourceClassificationSealWhenOnlySourceConfigChanges() {
        Long taskId = 63L;
        ObjectNode seal = createValidClassificationSeal();
        IngestionTask active = createTestTaskEntity();
        active.setId(taskId);
        active.setStatus("active");
        active.setSourceType("httpreader");
        active.setSourceDataSourceId(TEST_SOURCE_ID);
        active.setSourceConfig(objectMapper.createObjectNode().put("method", "POST").put("recordPath", "data.datas"));
        active.setClassificationSeal(seal);

        ObjectNode updatedSourceConfig = objectMapper.createObjectNode()
            .put("method", "POST")
            .put("recordPath", "data.datas")
            .put("bodyTemplate", "{}");
        IngestionTaskDTO incoming = createTestTaskDTO();
        incoming.setId(taskId);
        incoming.setStatus("draft");
        incoming.setSourceType("httpreader");
        incoming.setSourceDataSourceId(TEST_SOURCE_ID);
        incoming.setSourceConfig(updatedSourceConfig);
        incoming.setClassificationSeal(seal.deepCopy());

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(active));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.empty());
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            target.setSourceType(incoming.getSourceType());
            target.setSourceDataSourceId(incoming.getSourceDataSourceId());
            target.setSourceConfig(incoming.getSourceConfig());
            target.setClassificationSeal(incoming.getClassificationSeal());
            target.setStatus("draft");
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(incoming));
        when(accessContractService.recordDraftRevision(any(IngestionTask.class), isNull(), anyBoolean()))
            .thenReturn(new IngestionTaskRevision());
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(incoming);
        when(accessContractService.enrichTaskDto(incoming)).thenReturn(incoming);

        ingestionTaskService.update(taskId, incoming);

        ArgumentCaptor<IngestionTask> draft = ArgumentCaptor.forClass(IngestionTask.class);
        verify(accessContractService).recordDraftRevision(draft.capture(), isNull(), eq(false));
        assertThat(draft.getValue().getClassificationSeal()).isEqualTo(seal);
        assertThat(draft.getValue().getSourceConfig().path("bodyTemplate").asText()).isEqualTo("{}");
    }

    @Test
    void activeManagedApiEditShouldClearStaleClassificationSealWhenDataSourceChanges() {
        Long taskId = 64L;
        ObjectNode oldSeal = createValidClassificationSeal();
        UUID nextSourceId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        IngestionTask active = createTestTaskEntity();
        active.setId(taskId);
        active.setStatus("active");
        active.setSourceType("httpreader");
        active.setSourceDataSourceId(TEST_SOURCE_ID);
        active.setSourceConfig(objectMapper.createObjectNode().put("method", "POST"));
        active.setClassificationSeal(oldSeal);
        active.setFieldClassifications(objectMapper.createObjectNode().put("code", "INTERNAL"));

        IngestionTaskDTO incoming = createTestTaskDTO();
        incoming.setId(taskId);
        incoming.setStatus("draft");
        incoming.setSourceType("httpreader");
        incoming.setSourceDataSourceId(nextSourceId);
        incoming.setSourceConfig(objectMapper.createObjectNode().put("method", "POST").put("bodyTemplate", "{}"));
        incoming.setClassificationSeal(oldSeal.deepCopy());

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(active));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.empty());
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            target.setSourceDataSourceId(incoming.getSourceDataSourceId());
            target.setSourceConfig(incoming.getSourceConfig());
            target.setClassificationSeal(incoming.getClassificationSeal());
            target.setStatus("draft");
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(incoming));
        when(accessContractService.recordDraftRevision(any(IngestionTask.class), isNull(), anyBoolean()))
            .thenReturn(new IngestionTaskRevision());
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(incoming);
        when(accessContractService.enrichTaskDto(incoming)).thenReturn(incoming);

        ingestionTaskService.update(taskId, incoming);

        ArgumentCaptor<IngestionTask> draft = ArgumentCaptor.forClass(IngestionTask.class);
        verify(accessContractService).recordDraftRevision(draft.capture(), isNull(), eq(false));
        assertThat(draft.getValue().getClassificationSeal()).isNull();
        assertThat(draft.getValue().getFieldClassifications()).isNull();
    }

    @Test
    void draftManagedApiEditShouldPreserveSameSourceClassificationSealWhenOnlySourceConfigChanges() {
        Long taskId = 65L;
        ObjectNode seal = createValidClassificationSeal();
        IngestionTask draftEntity = createTestTaskEntity();
        draftEntity.setId(taskId);
        draftEntity.setStatus("draft");
        draftEntity.setSourceType("httpreader");
        draftEntity.setSourceDataSourceId(TEST_SOURCE_ID);
        draftEntity.setSourceConfig(objectMapper.createObjectNode().put("method", "POST"));
        draftEntity.setClassificationSeal(seal);

        IngestionTaskDTO incoming = createTestTaskDTO();
        incoming.setId(taskId);
        incoming.setStatus("draft");
        incoming.setSourceType("httpreader");
        incoming.setSourceDataSourceId(TEST_SOURCE_ID);
        incoming.setSourceConfig(objectMapper.createObjectNode().put("method", "POST").put("bodyTemplate", "{}"));
        incoming.setClassificationSeal(seal.deepCopy());

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(draftEntity));
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            target.setSourceConfig(incoming.getSourceConfig());
            target.setClassificationSeal(incoming.getClassificationSeal());
            target.setStatus("draft");
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(incoming));
        when(taskRepository.save(any(IngestionTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(incoming);

        ingestionTaskService.update(taskId, incoming);

        assertThat(draftEntity.getClassificationSeal()).isEqualTo(seal);
        assertThat(draftEntity.getSourceConfig().path("bodyTemplate").asText()).isEqualTo("{}");
    }

    @Test
    void activeManagedApiEditShouldClearForeignSubjectClassificationSealWhenSourceConfigChanges() {
        Long taskId = 66L;
        ObjectNode foreignSeal = createValidClassificationSeal();
        foreignSeal.put("subjectKey", "data-source:99999999-9999-9999-9999-999999999999");
        IngestionTask active = createTestTaskEntity();
        active.setId(taskId);
        active.setStatus("active");
        active.setSourceType("httpreader");
        active.setSourceDataSourceId(TEST_SOURCE_ID);
        active.setSourceConfig(objectMapper.createObjectNode().put("method", "POST"));
        active.setClassificationSeal(foreignSeal);

        IngestionTaskDTO incoming = createTestTaskDTO();
        incoming.setId(taskId);
        incoming.setStatus("draft");
        incoming.setSourceType("httpreader");
        incoming.setSourceDataSourceId(TEST_SOURCE_ID);
        incoming.setSourceConfig(objectMapper.createObjectNode().put("method", "POST").put("bodyTemplate", "{}"));
        incoming.setClassificationSeal(foreignSeal.deepCopy());

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(active));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.empty());
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            target.setSourceConfig(incoming.getSourceConfig());
            target.setClassificationSeal(incoming.getClassificationSeal());
            target.setStatus("draft");
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(incoming));
        when(accessContractService.recordDraftRevision(any(IngestionTask.class), isNull(), anyBoolean()))
            .thenReturn(new IngestionTaskRevision());
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(incoming);
        when(accessContractService.enrichTaskDto(incoming)).thenReturn(incoming);

        ingestionTaskService.update(taskId, incoming);

        ArgumentCaptor<IngestionTask> draft = ArgumentCaptor.forClass(IngestionTask.class);
        verify(accessContractService).recordDraftRevision(draft.capture(), isNull(), eq(false));
        assertThat(draft.getValue().getClassificationSeal()).isNull();
    }

    @Test
    void update_shouldRejectDraftToActiveBypass() {
        Long taskId = 1L;
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setId(taskId);
        dto.setStatus("active");
        IngestionTask existingTask = createTestTaskEntity();
        existingTask.setId(taskId);
        existingTask.setStatus("draft");

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(existingTask));

        assertThatThrownBy(() -> ingestionTaskService.update(taskId, dto))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("admit");

        assertThat(existingTask.getStatus()).isEqualTo("draft");
        verify(taskRepository, never()).save(existingTask);
    }

    @Test
    void updateActiveSealEditsRequireTheVersionedAccessContract() {
        Long taskId = 1L;
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setId(taskId);
        dto.setStatus("active");
        IngestionTask existingTask = createTestTaskEntity();
        existingTask.setId(taskId);
        existingTask.setStatus("active");
        existingTask.setClassificationSeal(createValidClassificationSeal());

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(existingTask));
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            target.setClassificationSeal(null);
            return null;
        }).when(taskMapper).partialUpdate(existingTask, dto);
        assertThatThrownBy(() -> ingestionTaskService.update(taskId, dto))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Versioned ingestion access contract is required");

        verify(classificationSealGuard, never()).requireProductionSeal(existingTask);
        verifyNoInteractions(addaxJobService);
        verify(taskRepository, never()).save(existingTask);
    }

    @Test
    void updateActiveEvidenceEditsRequireTheVersionedAccessContract() {
        Long taskId = 1L;
        ObjectNode existingSeal = createValidClassificationSeal();
        ObjectNode existingFields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        ObjectNode replacementSeal = existingSeal.deepCopy().put("sealId", "replacement-seal");
        ObjectNode replacementFields = objectMapper.createObjectNode().put("customer_id", "CONFIDENTIAL");
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setId(taskId);
        dto.setStatus("active");
        dto.setClassificationSeal(replacementSeal);
        dto.setFieldClassifications(replacementFields);
        IngestionTask existingTask = createTestTaskEntity();
        existingTask.setId(taskId);
        existingTask.setStatus("active");
        existingTask.setClassificationSeal(existingSeal);
        existingTask.setFieldClassifications(existingFields);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(existingTask));
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            IngestionTaskDTO update = invocation.getArgument(1);
            target.setStatus(update.getStatus());
            target.setClassificationSeal(update.getClassificationSeal());
            target.setFieldClassifications(update.getFieldClassifications());
            return null;
        }).when(taskMapper).partialUpdate(existingTask, dto);

        assertThatThrownBy(() -> ingestionTaskService.update(taskId, dto))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Versioned ingestion access contract is required");

        verify(classificationSealGuard, never()).requireProductionSeal(existingTask);
        verifyNoInteractions(addaxJobService);
        verify(taskRepository, never()).save(existingTask);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "sourceConfig",
        "sourceDataSourceId",
        "destinationConfig",
        "destinationType",
        "tableMapping",
        "addaxConfig",
        "syncMode",
        "syncConfig",
        "sourceType",
        "syncSchedule",
        "graphDsl",
        "airflowEnabled",
        "airflowDagId",
        "qualityPreCheckEnabled",
        "stagingTableName",
        "preCheckStatus"
    })
    void updateActiveRuntimeEditsRequireTheVersionedAccessContract(String changedField) {
        Long taskId = 1L;
        ObjectNode seal = createValidClassificationSeal();
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setAirflowEnabled(false);
        task.setStatus("active");
        task.setSourceDataSourceId(TEST_SOURCE_ID);
        task.setClassificationSeal(seal);
        task.setFieldClassifications(fields);
        task.setDestinationConfig(objectMapper.createObjectNode().put("host", "old-target"));
        task.setTableMapping(objectMapper.createArrayNode().addObject().put("source", "old").put("target", "old"));
        task.setAddaxConfig(objectMapper.createObjectNode().put("speed", 1));

        IngestionTaskDTO dto = new IngestionTaskDTO();
        dto.setId(taskId);
        dto.setName(task.getName());
        dto.setStatus("active");
        dto.setSourceType(task.getSourceType());
        dto.setSourceDataSourceId(TEST_SOURCE_ID);
        dto.setClassificationSeal(seal);
        dto.setFieldClassifications(fields);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            target.setStatus("active");
            target.setClassificationSeal(seal);
            target.setFieldClassifications(fields);
            switch (changedField) {
                case "sourceConfig" -> target.setSourceConfig(objectMapper.createObjectNode().put("host", "new-source"));
                case "sourceDataSourceId" -> target.setSourceDataSourceId(UUID.randomUUID());
                case "destinationConfig" -> target.setDestinationConfig(objectMapper.createObjectNode().put("host", "new-target"));
                case "destinationType" -> target.setDestinationType("mysqlwriter");
                case "tableMapping" -> target.setTableMapping(
                    objectMapper.createArrayNode().addObject().put("source", "new").put("target", "new")
                );
                case "addaxConfig" -> target.setAddaxConfig(objectMapper.createObjectNode().put("speed", 2));
                case "syncMode" -> target.setSyncMode("incremental");
                case "syncConfig" -> target.setSyncConfig(objectMapper.createObjectNode().put("cursor", "updated_at"));
                case "sourceType" -> target.setSourceType("postgresqlreader");
                case "syncSchedule" -> target.setSyncSchedule("0 */5 * * * ?");
                case "graphDsl" -> target.setGraphDsl(objectMapper.createObjectNode().put("node", "changed"));
                case "airflowEnabled" -> target.setAirflowEnabled(true);
                case "airflowDagId" -> target.setAirflowDagId("forged-active-dag");
                case "qualityPreCheckEnabled" -> target.setQualityPreCheckEnabled(true);
                case "stagingTableName" -> target.setStagingTableName("stg_changed");
                case "preCheckStatus" -> target.setPreCheckStatus("PASSED");
                default -> throw new IllegalArgumentException("Unsupported test field: " + changedField);
            }
            return null;
        }).when(taskMapper).partialUpdate(task, dto);

        assertThatThrownBy(() -> ingestionTaskService.update(taskId, dto))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Versioned ingestion access contract is required");

        verifyNoInteractions(addaxJobService, airflowDagService, dagPreheatService);
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void updateEvidenceInANewDraftMustPreserveTheActiveRuntime() {
        Long taskId = 1L;
        ObjectNode existingSeal = createValidClassificationSeal();
        ObjectNode replacementSeal = existingSeal.deepCopy().put("sealId", "replacement-seal");
        ObjectNode replacementFields = objectMapper.createObjectNode().put("customer_id", "CONFIDENTIAL");
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setId(taskId);
        dto.setStatus("draft");
        dto.setClassificationSeal(replacementSeal);
        dto.setFieldClassifications(replacementFields);
        ObjectNode replacementSourceConfig = objectMapper.createObjectNode().put("host", "draft-host");
        dto.setSourceConfig(replacementSourceConfig);
        IngestionTask existingTask = createTestTaskEntity();
        existingTask.setId(taskId);
        existingTask.setStatus("active");
        existingTask.setClassificationSeal(existingSeal);
        existingTask.setFieldClassifications(objectMapper.createObjectNode().put("customer_id", "INTERNAL"));
        existingTask.setAirflowEnabled(true);
        existingTask.setAirflowDagId("active-task-dag");

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(existingTask));
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            IngestionTaskDTO update = invocation.getArgument(1);
            target.setStatus(update.getStatus());
            target.setClassificationSeal(update.getClassificationSeal());
            target.setFieldClassifications(update.getFieldClassifications());
            target.setSourceConfig(update.getSourceConfig());
            target.setAirflowDagId("");
            return null;
        }).when(taskMapper).partialUpdate(existingTask, dto);
        ingestionTaskService.setAccessContractService(accessContractService);
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.empty());
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(dto);
        when(accessContractService.enrichTaskDto(dto)).thenReturn(dto);
        IngestionTaskDTO result = ingestionTaskService.update(taskId, dto);
        assertThat(result).isSameAs(dto);
        assertThat(existingTask.getStatus()).isEqualTo("active");
        assertThat(existingTask.getClassificationSeal()).isEqualTo(existingSeal);
        assertThat(existingTask.getAirflowDagId()).isEqualTo("active-task-dag");
        ArgumentCaptor<IngestionTask> drafts = ArgumentCaptor.forClass(IngestionTask.class);
        verify(accessContractService).recordDraftRevision(drafts.capture(), isNull(), anyBoolean());
        assertThat(drafts.getValue()).isNotSameAs(existingTask);
        assertThat(drafts.getValue().getStatus()).isEqualTo("draft");
        assertThat(drafts.getValue().getSourceConfig()).isEqualTo(replacementSourceConfig);
        verifyNoInteractions(addaxJobService, airflowDagService, dagPreheatService);
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void activeEditShouldSaveDraftRevisionWithoutMutatingActiveRuntimeRow() {
        Long taskId = 61L;
        ObjectNode activeSeal = createValidClassificationSeal();
        ObjectNode draftSeal = activeSeal.deepCopy().put("sealId", "draft-seal");
        IngestionTask active = createTestTaskEntity();
        active.setId(taskId);
        active.setStatus("active");
        active.setSourceDataSourceId(TEST_SOURCE_ID);
        active.setSourceConfig(objectMapper.createObjectNode().put("schema", "active_schema"));
        active.setClassificationSeal(activeSeal);
        active.setFieldClassifications(objectMapper.createObjectNode().put("customer_id", "INTERNAL"));

        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setId(taskId);
        dto.setStatus("draft");
        dto.setSourceDataSourceId(TEST_SOURCE_ID);
        dto.setSourceConfig(objectMapper.createObjectNode().put("schema", "draft_schema"));
        dto.setClassificationSeal(draftSeal);
        dto.setFieldClassifications(objectMapper.createObjectNode().put("customer_id", "CONFIDENTIAL"));

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(active));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.empty());
        doAnswer(invocation -> {
            IngestionTask target = invocation.getArgument(0);
            target.setSourceConfig(dto.getSourceConfig());
            target.setClassificationSeal(dto.getClassificationSeal());
            target.setFieldClassifications(dto.getFieldClassifications());
            target.setStatus("draft");
            return null;
        }).when(taskMapper).partialUpdate(any(IngestionTask.class), eq(dto));
        when(taskMapper.toDto(any(IngestionTask.class))).thenAnswer(invocation -> {
            IngestionTask task = invocation.getArgument(0);
            IngestionTaskDTO result = new IngestionTaskDTO();
            result.setId(task.getId());
            result.setStatus(task.getStatus());
            result.setSourceConfig(task.getSourceConfig());
            return result;
        });
        when(accessContractService.enrichTaskDto(any(IngestionTaskDTO.class))).thenAnswer(invocation -> invocation.getArgument(0));

        IngestionTaskDTO result = ingestionTaskService.update(taskId, dto);

        ArgumentCaptor<IngestionTask> draftCaptor = ArgumentCaptor.forClass(IngestionTask.class);
        verify(accessContractService).recordDraftRevision(draftCaptor.capture(), isNull(), eq(false));
        IngestionTask savedDraft = draftCaptor.getValue();
        assertThat(result.getStatus()).isEqualTo("draft");
        assertThat(savedDraft).isNotSameAs(active);
        assertThat(savedDraft.getSourceConfig().path("schema").asText()).isEqualTo("draft_schema");
        assertThat(active.getStatus()).isEqualTo("active");
        assertThat(active.getSourceConfig().path("schema").asText()).isEqualTo("active_schema");
        verify(taskRepository, never()).save(any(IngestionTask.class));
        verifyNoInteractions(addaxJobService, airflowDagService, dagPreheatService);
    }

    @Test
    void admitActiveTaskShouldApplyLatestDraftThenActivateIt() {
        Long taskId = 62L;
        ObjectNode seal = createValidClassificationSeal();
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        IngestionTask active = createTestTaskEntity();
        active.setId(taskId);
        active.setName("active-name");
        active.setStatus("active");
        active.setAddaxJobPath(null);
        active.setClassificationSeal(seal);
        active.setFieldClassifications(fields);
        IngestionTask draft = createTestTaskEntity();
        draft.setId(taskId);
        draft.setName("draft-name");
        draft.setStatus("draft");
        draft.setSourceType("httpreader");
        draft.setSourceDataSourceId(TEST_SOURCE_ID);
        draft.setClassificationSeal(seal);
        draft.setFieldClassifications(fields);
        draft.setAirflowEnabled(false);
        IngestionTaskRevision revision = new IngestionTaskRevision();
        revision.setId(620L);
        revision.setRevisionNumber(2);
        revision.setState("DRAFT");

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(active));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.of(revision));
        when(accessContractService.materializeLatestDraft(active)).thenReturn(draft);
        when(taskRepository.save(active)).thenReturn(active);
        when(taskMapper.toDto(active)).thenAnswer(invocation -> {
            IngestionTaskDTO result = new IngestionTaskDTO();
            result.setId(taskId);
            result.setName(active.getName());
            result.setStatus(active.getStatus());
            return result;
        });
        when(accessContractService.enrichTaskDto(any(IngestionTaskDTO.class))).thenAnswer(invocation -> invocation.getArgument(0));

        IngestionTaskDTO result = ingestionTaskService.admit(taskId, seal, fields);

        assertThat(result.getStatus()).isEqualTo("active");
        assertThat(active.getName()).isEqualTo("draft-name");
        assertThat(active.getSourceType()).isEqualTo("httpreader");
        verify(accessContractService).activateDraftRevision(taskId);
        verify(accessContractService, never()).recordDraftRevision(any(), any(), anyBoolean());
        verify(taskRepository).save(active);
        verifyNoInteractions(addaxJobService, airflowDagService, dagPreheatService);
    }

    @Test
    void admit_shouldAtomicallyActivateDraftWithValidSeal() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        ObjectNode seal = createValidClassificationSeal();
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        task.setClassificationSeal(seal);
        task.setFieldClassifications(fields);
        IngestionTaskDTO admitted = createTestTaskDTO();
        admitted.setId(taskId);
        admitted.setStatus("active");
        admitted.setClassificationSeal(seal);
        admitted.setFieldClassifications(fields);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        when(taskRepository.save(task)).thenReturn(task);
        when(taskMapper.toDto(task)).thenReturn(admitted);

        IngestionTaskDTO result = ingestionTaskService.admit(taskId, seal, fields);

        assertThat(result.getStatus()).isEqualTo("active");
        assertThat(task.getStatus()).isEqualTo("active");
        assertThat(task.getClassificationSeal()).isEqualTo(seal);
        assertThat(task.getFieldClassifications()).isEqualTo(fields);
        ArgumentCaptor<IngestionTask> validationCaptor = ArgumentCaptor.forClass(IngestionTask.class);
        verify(classificationSealGuard).requireProductionSeal(validationCaptor.capture());
        IngestionTask validationCandidate = validationCaptor.getValue();
        assertThat(validationCandidate).isNotSameAs(task);
        assertThat(validationCandidate.getClassificationSeal()).isEqualTo(seal);
        assertThat(validationCandidate.getFieldClassifications()).isEqualTo(fields);
        verify(taskRepository).save(task);
    }

    @Test
    void admit_shouldActivateUnclassifiedDraftWithoutInventingClassificationEvidence() {
        Long taskId = 2L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        task.setAirflowEnabled(false);
        IngestionTaskDTO admitted = createTestTaskDTO();
        admitted.setId(taskId);
        admitted.setStatus("active");

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        when(taskRepository.save(task)).thenReturn(task);
        when(taskMapper.toDto(task)).thenReturn(admitted);

        IngestionTaskDTO result = ingestionTaskService.admit(taskId, null, null);

        assertThat(result.getStatus()).isEqualTo("active");
        assertThat(task.getClassificationSeal()).isNull();
        assertThat(task.getFieldClassifications()).isNull();
        verify(classificationSealGuard).requireProductionSeal(any(IngestionTask.class));
        verify(taskRepository).save(task);
    }

    @Test
    void admitManualFullRefreshShouldNotGenerateExecutionScopedArtifactsBeforeExecutionExists() {
        Long taskId = 22L;
        IngestionTask active = createTestTaskEntity();
        active.setId(taskId);
        active.setStatus("active");
        IngestionTask draft = createTestTaskEntity();
        draft.setId(taskId);
        draft.setStatus("draft");
        draft.setSyncSchedule("");
        draft.setAirflowEnabled(true);
        ObjectNode seal = createValidClassificationSeal();
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        draft.setClassificationSeal(seal);
        draft.setFieldClassifications(fields);
        IngestionTaskRevision revision = new IngestionTaskRevision();
        revision.setId(220L);
        revision.setRevisionNumber(2);
        revision.setState("DRAFT");
        IngestionTaskDTO admitted = createTestTaskDTO();
        admitted.setId(taskId);
        admitted.setStatus("active");

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(active));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.of(revision));
        when(accessContractService.materializeLatestDraft(active)).thenReturn(draft);
        when(taskRepository.save(active)).thenReturn(active);
        when(taskMapper.toDto(active)).thenReturn(admitted);
        when(accessContractService.enrichTaskDto(admitted)).thenReturn(admitted);

        IngestionTaskDTO result = ingestionTaskService.admit(taskId, seal, fields);

        assertThat(result.getStatus()).isEqualTo("active");
        assertThat(active.getStatus()).isEqualTo("active");
        assertThat(active.getAddaxJobPath()).isNull();
        assertThat(active.getAirflowDagId()).isNull();
        verify(accessContractService).refreshDraftRuntimeSnapshot(eq(taskId), argThat(candidate ->
            !org.springframework.util.StringUtils.hasText(candidate.getSyncSchedule())
                && "full_refresh".equals(candidate.getSyncMode())
        ));
        verify(accessContractService).activateDraftRevision(taskId);
        verifyNoInteractions(addaxJobService, airflowDagService, dagPreheatService);
        verify(taskRepository).save(active);
    }

    @Test
    void admit_shouldClearLegacyClassificationEvidenceForAnUnclassifiedNonFileDraft() {
        Long taskId = 3L;
        IngestionTask active = createTestTaskEntity();
        active.setId(taskId);
        active.setStatus("active");
        IngestionTask draft = createTestTaskEntity();
        draft.setId(taskId);
        draft.setStatus("draft");
        draft.setSourceType("httpreader");
        draft.setSourceDataSourceId(TEST_SOURCE_ID);
        draft.setAirflowEnabled(false);
        draft.setClassificationSeal(createValidClassificationSeal());
        draft.setFieldClassifications(objectMapper.createObjectNode().put("customer_id", "SECRET"));
        IngestionTaskRevision revision = new IngestionTaskRevision();
        revision.setId(3L);
        revision.setRevisionNumber(1);
        revision.setState("DRAFT");
        IngestionTaskDTO admitted = createTestTaskDTO();
        admitted.setId(taskId);
        admitted.setStatus("active");

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(active));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.of(revision));
        when(accessContractService.materializeLatestDraft(active)).thenReturn(draft);
        when(taskRepository.save(active)).thenReturn(active);
        when(taskMapper.toDto(active)).thenReturn(admitted);
        when(accessContractService.enrichTaskDto(admitted)).thenReturn(admitted);

        IngestionTaskDTO result = ingestionTaskService.admit(taskId, null, null);

        assertThat(result.getStatus()).isEqualTo("active");
        assertThat(active.getClassificationSeal()).isNull();
        assertThat(active.getFieldClassifications()).isNull();
        verify(classificationSealGuard).requireProductionSeal(argThat(candidate ->
            candidate.getClassificationSeal() == null && candidate.getFieldClassifications() == null
        ));
        verify(accessContractService).refreshDraftRuntimeSnapshot(eq(taskId), argThat(candidate ->
            candidate.getClassificationSeal() == null && candidate.getFieldClassifications() == null
        ));
        verify(accessContractService).activateDraftRevision(taskId);
    }

    @Test
    void admit_shouldStagePausedRevisionDagAndDeferCutoverUntilCommit() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        task.setAirflowEnabled(true);
        task.setSyncSchedule("");
        task.setAirflowDagId("ingestion_previous_scheduled");
        ObjectNode seal = createValidClassificationSeal();
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        task.setClassificationSeal(seal);
        task.setFieldClassifications(fields);
        IngestionTaskDTO admitted = createTestTaskDTO();
        admitted.setId(taskId);
        admitted.setStatus("active");
        admitted.setAirflowDagId("ingestion_revision_101_task_1_revision_101");
        IngestionTaskRevision revision = new IngestionTaskRevision();
        revision.setId(101L);
        revision.setRevisionNumber(1);
        revision.setState("DRAFT");
        revision.setEffectiveConfigChecksum("checksum-r1");
        AirflowDagService.StagedDag staged = new AirflowDagService.StagedDag(
            "ingestion_revision_101_task_1_revision_101",
            java.nio.file.Path.of("/tmp/admit-r1.staged"),
            java.nio.file.Path.of("/tmp/admit-r1.py")
        );

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.empty());
        when(accessContractService.recordDraftRevision(any(IngestionTask.class), isNull(), eq(true))).thenReturn(revision);
        when(addaxJobService.createJobFromTask(any(IngestionTask.class))).thenReturn(
            new AddaxJobService.AddaxJobResult("job.json", "/tmp/job.json", Map.of())
        );
        when(airflowAdapter.isEnabled()).thenReturn(true);
        when(addaxJobService.splitJobIntoPerTableFiles("/tmp/job.json")).thenReturn(List.of());
        when(airflowDagService.stageDagForTask(any(IngestionTask.class), eq(List.of()), eq(101L), eq("checksum-r1")))
            .thenReturn(staged);
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(admitted);
        when(accessContractService.enrichTaskDto(admitted)).thenReturn(admitted);

        IngestionTaskDTO result = ingestionTaskService.admit(taskId, seal, fields);

        assertThat(result.getAirflowDagId()).isEqualTo("ingestion_revision_101_task_1_revision_101");
        assertThat(task.getStatus()).isEqualTo("draft");
        verify(accessContractService).refreshDraftRuntimeSnapshot(eq(taskId), any(IngestionTask.class));
        verify(accessContractService).markDraftDagStaged(
            101L,
            staged.stagedPath().toString(),
            staged.finalPath().toString(),
            task.getAirflowDagId()
        );
        verify(airflowDagService, never()).publishStagedDag(any());
        verify(airflowDagService, never()).setDagPausedStrict(anyString(), anyBoolean());
        verify(accessContractService, never()).activateDraftRevision(anyLong());
        verifyNoInteractions(dagPreheatService);
    }

    @Test
    void admit_outerRollbackMustNotDeleteConcurrentWinnerFinalDag() throws Exception {
        Long taskId = 1L;
        java.nio.file.Path stagedPath = java.nio.file.Files.createTempFile("admit-race-", ".staged");
        java.nio.file.Path finalPath = stagedPath.resolveSibling(stagedPath.getFileName() + ".py");
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        task.setAirflowEnabled(true);
        task.setSyncSchedule("cron:0 0 * * *");
        ObjectNode seal = createValidClassificationSeal();
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        task.setClassificationSeal(seal);
        task.setFieldClassifications(fields);
        IngestionTaskRevision revision = new IngestionTaskRevision();
        revision.setId(102L);
        revision.setRevisionNumber(1);
        revision.setState("DRAFT");
        revision.setEffectiveConfigChecksum("checksum-race");
        AirflowDagService.StagedDag staged = new AirflowDagService.StagedDag(
            "ingestion_revision_102_task_1_revision_102",
            stagedPath,
            finalPath
        );
        IngestionTaskDTO admitted = createTestTaskDTO();
        admitted.setId(taskId);
        admitted.setStatus("active");
        admitted.setAirflowDagId(staged.dagId());

        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        when(accessContractService.findLatestDraftRevision(taskId)).thenReturn(Optional.empty());
        when(accessContractService.recordDraftRevision(any(IngestionTask.class), isNull(), eq(true))).thenReturn(revision);
        when(addaxJobService.createJobFromTask(any(IngestionTask.class))).thenReturn(
            new AddaxJobService.AddaxJobResult("job.json", "/tmp/job-race.json", Map.of())
        );
        when(airflowAdapter.isEnabled()).thenReturn(true);
        when(addaxJobService.splitJobIntoPerTableFiles("/tmp/job-race.json")).thenReturn(List.of());
        when(airflowDagService.stageDagForTask(any(IngestionTask.class), eq(List.of()), eq(102L), eq("checksum-race")))
            .thenReturn(staged);
        when(taskMapper.toDto(any(IngestionTask.class))).thenReturn(admitted);
        when(accessContractService.enrichTaskDto(admitted)).thenReturn(admitted);
        doAnswer(invocation -> {
            AirflowDagService.StagedDag discarded = invocation.getArgument(0);
            boolean includePublishedDag = invocation.getArgument(1);
            java.nio.file.Files.deleteIfExists(discarded.stagedPath());
            if (includePublishedDag) {
                java.nio.file.Files.deleteIfExists(discarded.finalPath());
            }
            return null;
        }).when(airflowDagService).discardStagedDag(eq(staged), anyBoolean());

        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            ingestionTaskService.admit(taskId, seal, fields);
            org.springframework.transaction.support.TransactionSynchronization synchronization =
                org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
                    .getLast();
            java.util.concurrent.CountDownLatch winnerPublished = new java.util.concurrent.CountDownLatch(1);

            java.util.concurrent.Future<?> winner = executor.submit(() -> {
                try {
                    java.nio.file.Files.writeString(finalPath, "winner-final-dag");
                    winnerPublished.countDown();
                } catch (java.io.IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            });
            java.util.concurrent.Future<?> rollback = executor.submit(() -> {
                try {
                    if (!winnerPublished.await(2, java.util.concurrent.TimeUnit.SECONDS)) {
                        throw new AssertionError("concurrent winner did not publish DAG");
                    }
                    synchronization.afterCompletion(
                        org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK
                    );
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ex);
                }
            });

            winner.get(2, java.util.concurrent.TimeUnit.SECONDS);
            rollback.get(2, java.util.concurrent.TimeUnit.SECONDS);

            assertThat(java.nio.file.Files.exists(stagedPath)).isFalse();
            assertThat(java.nio.file.Files.readString(finalPath)).isEqualTo("winner-final-dag");
            verify(airflowDagService).discardStagedDag(staged, false);
            verify(airflowDagService, never()).discardStagedDag(staged, true);
            verify(airflowDagService, never()).discardStagedDagStrict(any(), eq(true));
        } finally {
            executor.shutdownNow();
            java.nio.file.Files.deleteIfExists(stagedPath);
            java.nio.file.Files.deleteIfExists(finalPath);
        }
    }

    @Test
    void reconcileAdmission_shouldKeepOldPlanActiveAndExposePublishFailure() throws Exception {
        Long taskId = 1L;
        java.nio.file.Path stagedPath = java.nio.file.Files.createTempFile("admit-r2-", ".staged");
        java.nio.file.Path finalPath = stagedPath.resolveSibling(stagedPath.getFileName() + ".py");
        IngestionTask canonical = createTestTaskEntity();
        canonical.setId(taskId);
        canonical.setStatus("active");
        canonical.setAirflowDagId("orders_revision_1");
        IngestionTask runtime = createTestTaskEntity();
        runtime.setId(taskId);
        runtime.setStatus("active");
        runtime.setAirflowDagId("orders_revision_2");
        IngestionTaskRevision revision = revision(2L, canonical, "DRAFT", stagedPath, finalPath, "orders_revision_1");

        ingestionTaskService.setAccessContractService(accessContractService);
        when(revisionRepository.findTaskIdById(2L)).thenReturn(Optional.of(taskId));
        when(entityManager.find(IngestionTaskRevision.class, 2L, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE))
            .thenReturn(revision);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(canonical));
        when(accessContractService.materializeExecutionTask(canonical, 2L)).thenReturn(runtime);
        when(airflowDagService.publishStagedDag(any())).thenThrow(new IllegalStateException("publish unavailable"));

        assertThatThrownBy(() -> ingestionTaskService.reconcileAdmissionDagDeployment(2L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("publish unavailable");

        assertThat(canonical.getAirflowDagId()).isEqualTo("orders_revision_1");
        verify(accessContractService).markDagDeployment(
            eq(2L),
            eq(IngestionAccessContractService.DAG_DEPLOYMENT_RECONCILIATION_REQUIRED),
            contains("DAG_PUBLISH_FAILED")
        );
        verify(accessContractService, never()).activateDraftRevision(anyLong());
        verify(airflowDagService, never()).setDagPausedStrict(anyString(), anyBoolean());
    }

    @Test
    void reconcileAdmission_shouldExposeFailedActivationCompensation() throws Exception {
        Long taskId = 1L;
        java.nio.file.Path stagedPath = java.nio.file.Files.createTempFile("admit-r2-", ".staged");
        java.nio.file.Path finalPath = stagedPath.resolveSibling(stagedPath.getFileName() + ".py");
        IngestionTask canonical = createTestTaskEntity();
        canonical.setId(taskId);
        canonical.setStatus("active");
        canonical.setAirflowDagId("orders_revision_1");
        IngestionTask runtime = createTestTaskEntity();
        runtime.setId(taskId);
        runtime.setStatus("active");
        runtime.setAirflowDagId("orders_revision_2");
        IngestionTaskRevision revision = revision(2L, canonical, "DRAFT", stagedPath, finalPath, "orders_revision_1");

        ingestionTaskService.setAccessContractService(accessContractService);
        when(revisionRepository.findTaskIdById(2L)).thenReturn(Optional.of(taskId));
        when(entityManager.find(IngestionTaskRevision.class, 2L, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE))
            .thenReturn(revision);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(canonical));
        when(taskRepository.save(canonical)).thenReturn(canonical);
        when(accessContractService.materializeExecutionTask(canonical, 2L)).thenReturn(runtime);
        when(airflowDagService.publishStagedDag(any())).thenReturn("orders_revision_2");
        when(accessContractService.activateDraftRevision(taskId)).thenThrow(new IllegalStateException("activation failed"));
        doThrow(new IllegalStateException("compensation failed"))
            .when(airflowDagService).discardStagedDagStrict(any(), eq(true));

        assertThatThrownBy(() -> ingestionTaskService.reconcileAdmissionDagDeployment(2L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("activation failed");

        verify(accessContractService).markDagDeployment(
            eq(2L),
            eq(IngestionAccessContractService.DAG_DEPLOYMENT_RECONCILIATION_REQUIRED),
            argThat(error -> error.contains("DAG_ACTIVATION_FAILED") && error.contains("DAG_COMPENSATION_FAILED"))
        );
    }

    @Test
    void reconcileAdmission_shouldNeverDeleteFinalDagWhenAnotherAttemptActivatedRevision() throws Exception {
        Long taskId = 1L;
        java.nio.file.Path stagedPath = java.nio.file.Files.createTempFile("admit-r2-", ".staged");
        java.nio.file.Path finalPath = stagedPath.resolveSibling(stagedPath.getFileName() + ".py");
        IngestionTask canonical = createTestTaskEntity();
        canonical.setId(taskId);
        canonical.setStatus("active");
        IngestionTask runtime = createTestTaskEntity();
        runtime.setId(taskId);
        runtime.setStatus("active");
        runtime.setAirflowDagId("orders_revision_2");
        IngestionTaskRevision draft = revision(2L, canonical, "DRAFT", stagedPath, finalPath, "orders_revision_1");
        IngestionTaskRevision active = revision(2L, canonical, "ACTIVE", stagedPath, finalPath, "orders_revision_1");

        ingestionTaskService.setAccessContractService(accessContractService);
        when(revisionRepository.findTaskIdById(2L)).thenReturn(Optional.of(taskId));
        when(entityManager.find(IngestionTaskRevision.class, 2L, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE))
            .thenReturn(draft, active);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(canonical));
        when(taskRepository.save(canonical)).thenReturn(canonical);
        when(accessContractService.materializeExecutionTask(canonical, 2L)).thenReturn(runtime);
        when(airflowDagService.publishStagedDag(any())).thenReturn("orders_revision_2");
        when(accessContractService.activateDraftRevision(taskId)).thenThrow(new IllegalStateException("lost admission race"));

        assertThatThrownBy(() -> ingestionTaskService.reconcileAdmissionDagDeployment(2L))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lost admission race");

        verify(airflowDagService, never()).discardStagedDagStrict(any(), anyBoolean());
    }

    @Test
    void reconcileAdmission_shouldPauseOldDagBeforeSchedulingOnlyNewDag() {
        Long taskId = 1L;
        IngestionTask canonical = createTestTaskEntity();
        canonical.setId(taskId);
        canonical.setStatus("active");
        IngestionTask runtime = createTestTaskEntity();
        runtime.setId(taskId);
        runtime.setStatus("active");
        runtime.setAirflowDagId("orders_revision_13");
        IngestionTaskRevision revision = revision(
            13L,
            canonical,
            "ACTIVE",
            java.nio.file.Path.of("/tmp/orders-r13.staged"),
            java.nio.file.Path.of("/tmp/orders-r13.py"),
            "orders_revision_12"
        );

        ingestionTaskService.setAccessContractService(accessContractService);
        when(revisionRepository.findTaskIdById(13L)).thenReturn(Optional.of(taskId));
        when(entityManager.find(IngestionTaskRevision.class, 13L, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE))
            .thenReturn(revision);
        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(canonical));
        when(accessContractService.materializeExecutionTask(canonical, 13L)).thenReturn(runtime);

        ingestionTaskService.reconcileAdmissionDagDeployment(13L);

        InOrder locks = inOrder(revisionRepository, taskRepository, entityManager);
        locks.verify(revisionRepository).findTaskIdById(13L);
        locks.verify(taskRepository).findByIdForUpdate(taskId);
        locks.verify(entityManager).find(
            IngestionTaskRevision.class,
            13L,
            jakarta.persistence.LockModeType.PESSIMISTIC_WRITE
        );
        InOrder cutover = inOrder(airflowDagService, accessContractService);
        cutover.verify(airflowDagService).retireDagStrict("orders_revision_12", runtime);
        cutover.verify(airflowDagService).setDagPausedStrict("orders_revision_13", false);
        cutover.verify(accessContractService).markDagDeployment(
            13L,
            IngestionAccessContractService.DAG_DEPLOYMENT_ACTIVE,
            null
        );
    }

    @Test
    void admitManualFullRefreshFileShouldVerifyManagedUploadWithoutGeneratingExecutionScopedArtifacts() {
        Long taskId = 1L;
        String fileHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        ObjectNode seal = createValidClassificationSeal();
        seal.put("fileId", "file-001");
        seal.put("fileSubjectKey", "ingestion-upload:file-001");
        seal.put("fileChecksum", fileHash);
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("_fileId", "file-001");
        sourceConfig.put("_filePath", "/tmp/client-controlled.csv.enc");
        sourceConfig.put("_containerPath", "/tmp/client-controlled.csv.enc");
        sourceConfig.put("hostPath", "/tmp/client-controlled-host.csv.enc");
        sourceConfig.put("filePath", "/tmp/client-controlled-file.csv.enc");
        sourceConfig.put("path", "/tmp/client-controlled-path.csv.enc");
        sourceConfig.put("containerPath", "/tmp/client-controlled-container.csv.enc");
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        task.setSourceType("csv");
        task.setSourceDataSourceId(null);
        task.setSourceConfig(sourceConfig);
        task.setSyncSchedule("manual");
        task.setAirflowEnabled(true);
        task.setClassificationSeal(seal);
        task.setFieldClassifications(fields);
        task.setQualityPreCheckEnabled(true);
        task.setPreCheckStatus("FAILED");
        IngestionTaskDTO admitted = createTestTaskDTO();
        admitted.setId(taskId);
        admitted.setStatus("active");

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        when(fileUploadService.verifyManagedUpload(eq("file-001"), eq(fileHash), any())).thenReturn(
            new FileUploadService.ManagedUpload(
                "file-001",
                "/srv/addax/uploads/file-001.csv.enc",
                "/opt/addax/jobs/uploads/file-001.csv.enc",
                fileHash
            )
        );
        when(taskRepository.save(task)).thenReturn(task);
        when(taskMapper.toDto(task)).thenReturn(admitted);

        IngestionTaskDTO result = ingestionTaskService.admit(taskId, seal, fields);

        assertThat(result.getStatus()).isEqualTo("active");
        assertThat(task.getStatus()).isEqualTo("active");
        assertThat(task.getSourceConfig().path("_filePath").asText())
            .isEqualTo("/srv/addax/uploads/file-001.csv.enc");
        assertThat(task.getSourceConfig().path("_containerPath").asText())
            .isEqualTo("/opt/addax/jobs/uploads/file-001.csv.enc");
        assertThat(task.getSourceConfig().path("_fileHash").asText()).isEqualTo(fileHash);
        assertThat(task.getSourceConfig().path("_encrypted").asBoolean()).isTrue();
        assertThat(task.getSourceConfig().has("hostPath")).isFalse();
        assertThat(task.getSourceConfig().has("filePath")).isFalse();
        assertThat(task.getSourceConfig().has("path")).isFalse();
        assertThat(task.getSourceConfig().has("containerPath")).isFalse();
        verify(fileUploadService).verifyManagedUpload(eq("file-001"), eq(fileHash), any());
        verifyNoInteractions(addaxJobService, airflowDagService, dagPreheatService);
    }

    @Test
    void admit_shouldRejectFileTaskWithoutManagedFileIdBeforeSavingOrGeneratingJob() {
        Long taskId = 1L;
        ObjectNode seal = createValidClassificationSeal();
        seal.put("fileId", "file-001");
        seal.put("fileSubjectKey", "ingestion-upload:file-001");
        seal.put("fileChecksum", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        task.setSourceType("csv");
        task.setSourceDataSourceId(null);
        task.setClassificationSeal(seal);
        task.setFieldClassifications(fields);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));

        assertThatThrownBy(() -> ingestionTaskService.admit(taskId, seal, fields))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("_fileId");

        assertThat(task.getStatus()).isEqualTo("draft");
        verifyNoInteractions(fileUploadService, addaxJobService, airflowDagService, dagPreheatService);
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void admit_shouldRejectWhenManagedFileIdDoesNotMatchSealedFileIdentity() {
        Long taskId = 1L;
        ObjectNode seal = createValidClassificationSeal();
        seal.put("fileId", "file-001");
        seal.put("fileSubjectKey", "ingestion-upload:file-001");
        seal.put("fileChecksum", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        ObjectNode fields = objectMapper.createObjectNode();
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        task.setSourceType("csv");
        task.setSourceDataSourceId(null);
        task.setSourceConfig(objectMapper.createObjectNode().put("_fileId", "file-002"));
        task.setClassificationSeal(seal);
        task.setFieldClassifications(fields);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));

        assertThatThrownBy(() -> ingestionTaskService.admit(taskId, seal, fields))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("FILE_UPLOAD_EVIDENCE_MISMATCH");

        verifyNoInteractions(fileUploadService, addaxJobService, airflowDagService, dagPreheatService);
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void admit_shouldLeaveDraftUntouchedWhenSealIsInvalid() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        ObjectNode invalidSeal = objectMapper.createObjectNode().put("sealId", "invalid");
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        task.setClassificationSeal(invalidSeal);
        task.setFieldClassifications(fields);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        doThrow(new IllegalStateException("CLASSIFICATION_SEAL_INVALID"))
            .when(classificationSealGuard)
            .requireProductionSeal(any(IngestionTask.class));

        assertThatThrownBy(() -> ingestionTaskService.admit(taskId, invalidSeal, fields))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("CLASSIFICATION_SEAL_INVALID");

        assertThat(task.getStatus()).isEqualTo("draft");
        assertThat(task.getClassificationSeal()).isSameAs(invalidSeal);
        assertThat(task.getFieldClassifications()).isSameAs(fields);
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void admit_shouldRejectStaleEvidenceWithoutMutatingDraftOrCreatingRuntimeArtifacts() {
        Long taskId = 1L;
        ObjectNode storedSeal = createValidClassificationSeal();
        ObjectNode storedFields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        ObjectNode staleSeal = storedSeal.deepCopy().put("sealId", "stale-seal");
        ObjectNode staleFields = objectMapper.createObjectNode().put("customer_id", "CONFIDENTIAL");
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        task.setClassificationSeal(storedSeal);
        task.setFieldClassifications(storedFields);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));

        assertThatThrownBy(() -> ingestionTaskService.admit(taskId, staleSeal, staleFields))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("CLASSIFICATION_SEAL_STALE");

        assertThat(task.getStatus()).isEqualTo("draft");
        assertThat(task.getClassificationSeal()).isSameAs(storedSeal);
        assertThat(task.getFieldClassifications()).isSameAs(storedFields);
        verifyNoInteractions(classificationSealGuard, addaxJobService, airflowDagService, dagPreheatService);
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void admit_shouldAllowIdempotentReplayForActiveTask() {
        Long taskId = 1L;
        ObjectNode seal = createValidClassificationSeal();
        ObjectNode fields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setClassificationSeal(seal);
        task.setFieldClassifications(fields);
        IngestionTaskDTO admitted = createTestTaskDTO();
        admitted.setId(taskId);
        admitted.setStatus("active");
        admitted.setClassificationSeal(seal);
        admitted.setFieldClassifications(fields);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        when(taskMapper.toDto(task)).thenReturn(admitted);

        IngestionTaskDTO result = ingestionTaskService.admit(taskId, seal, fields);

        assertThat(result.getStatus()).isEqualTo("active");
        verify(classificationSealGuard).requireProductionSeal(task);
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void admit_shouldRejectReplacingSealOnActiveTask() {
        Long taskId = 1L;
        ObjectNode existingSeal = createValidClassificationSeal();
        ObjectNode existingFields = objectMapper.createObjectNode().put("customer_id", "INTERNAL");
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setClassificationSeal(existingSeal);
        task.setFieldClassifications(existingFields);
        ObjectNode replacementSeal = existingSeal.deepCopy();
        replacementSeal.put("sealId", "seal-replacement");
        ObjectNode replacementFields = objectMapper.createObjectNode().put("customer_id", "CONFIDENTIAL");

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));

        assertThatThrownBy(() -> ingestionTaskService.admit(taskId, replacementSeal, replacementFields))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("already active");

        assertThat(task.getClassificationSeal()).isSameAs(existingSeal);
        assertThat(task.getFieldClassifications()).isSameAs(existingFields);
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void shouldSoftDeleteTaskAndPreserveHistoricalEvidence() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setAirflowEnabled(true);

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));

        ingestionTaskService.delete(taskId);

        assertThat(task.getStatus()).isEqualTo("deleted");
        assertThat(task.getAirflowEnabled()).isFalse();
        verify(taskRepository).save(task);
        verify(executionRepository, never()).deleteByTaskId(taskId);
        verify(incrementalSyncService, never()).clearCheckpointByTaskId(taskId);
        verify(changeLogService, never()).deleteByTaskId(taskId);
        verifyNoInteractions(addaxJobService, airflowDagService);
        verify(taskRepository, never()).delete(any(IngestionTask.class));
    }

    @Test
    void deleteShouldBeIdempotentForDeletedTask() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("deleted");

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));

        ingestionTaskService.delete(taskId);

        verify(taskRepository, never()).save(any(IngestionTask.class));
        verify(executionRepository, never()).countByTaskIdAndStatusesIgnoreCase(any(), any());
        verify(executionRepository, never()).deleteByTaskId(any());
        verifyNoInteractions(addaxJobService, airflowDagService);
    }

    @Test
    void deleteShouldAuditRuntimeArtifactCleanupFailureAndAllowRetry() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("deleted");

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        doThrow(new IllegalStateException("filesystem unavailable"))
            .when(addaxJobService).deleteJobIfExists(task.getAddaxJobPath());

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));

        var result = ingestionTaskService.cleanupRetiredTaskArtifacts(taskId);

        assertThat(result.retryable()).isTrue();
        assertThat(result.addaxCleaned()).isFalse();
        assertThat(result.airflowCleaned()).isTrue();
        verify(airflowDagService).deleteDagForTask(task);
        verify(auditService).auditAction(
            eq("INGESTION_TASK_RUNTIME_ARTIFACT_CLEANUP"),
            eq(AuditStage.FAIL),
            eq(String.valueOf(taskId)),
            argThat(meta -> Boolean.TRUE.equals(meta.get("retryable")) && Boolean.FALSE.equals(meta.get("addaxCleaned")))
        );
    }

    @Test
    void deleteShouldRejectTaskWithExecutionInProgress() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(task));
        when(executionRepository.countByTaskIdAndStatusesIgnoreCase(taskId, List.of("running", "preparing", "queued", "cancel_requested")))
            .thenReturn(1L);

        assertThatThrownBy(() -> ingestionTaskService.delete(taskId))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("任务正在执行");

        assertThat(task.getStatus()).isEqualTo("active");
        verify(taskRepository, never()).save(any(IngestionTask.class));
        verify(executionRepository, never()).deleteByTaskId(any());
        verify(incrementalSyncService, never()).clearCheckpointByTaskId(any());
        verify(changeLogService, never()).deleteByTaskId(any());
        verifyNoInteractions(addaxJobService, airflowDagService);
    }

    @Test
    void checkedBulkLoadDoesNotQueueWhenAuthorizedRevisionHasChanged() {
        var task = createTestTaskEntity();
        task.setId(17L);
        task.setStatus("active");
        var revision = new IngestionTaskRevision();
        revision.setId(2L);
        revision.setEffectiveConfigChecksum("new-checksum");
        ingestionTaskService.setAccessContractService(accessContractService);
        when(taskRepository.findByIdForUpdate(17L)).thenReturn(Optional.of(task));
        when(accessContractService.requireActiveRevision(task)).thenReturn(revision);

        assertThatThrownBy(() -> ingestionTaskService.executeCheckedBulkLoad(17L,
            new IngestionTaskService.BulkLoadExpectation(2L, "old-checksum", "ods", "orders", "FULL"), "command"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("接入任务配置已变更");
        assertThatThrownBy(() -> ingestionTaskService.executeCheckedBulkLoad(17L,
            new IngestionTaskService.BulkLoadExpectation(1L, "new-checksum", "ods", "orders", "FULL"), "not-dispatched"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("INGESTION_BATCH_REVISION_CHANGED");

        verify(executionRepository, never()).save(any());
    }

    @Test
    void checkedBulkLoadDoesNotQueueWithoutMatchingTargetAndStrategy() {
        var task = createTestTaskEntity();
        task.setId(17L);
        task.setStatus("active");
        task.setSyncMode("full_refresh");
        task.setDestinationConfig(objectMapper.createObjectNode().put("table", "ods.orders")
            .put("targetDataSourceId", UUID.randomUUID().toString()));
        var revision = new IngestionTaskRevision();
        revision.setId(2L);
        revision.setEffectiveConfigChecksum("approved-checksum");
        ingestionTaskService.setAccessContractService(accessContractService);
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "targetResolver",
            new com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver());
        when(taskRepository.findByIdForUpdate(17L)).thenReturn(Optional.of(task));
        when(accessContractService.requireActiveRevision(task)).thenReturn(revision);
        when(accessContractService.materializeExecutionTask(task, 2L)).thenReturn(task);

        assertThatThrownBy(() -> ingestionTaskService.executeCheckedBulkLoad(17L,
            new IngestionTaskService.BulkLoadExpectation(2L, "approved-checksum", "ods", "different", "FULL"), "command"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("批量加载目标表");
        assertThatThrownBy(() -> ingestionTaskService.executeCheckedBulkLoad(17L,
            new IngestionTaskService.BulkLoadExpectation(2L, "approved-checksum", "ods", "orders", "INCREMENTAL"), "command"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("批量加载策略");

        verify(executionRepository, never()).save(any());
    }

    @Test
    void checkedBulkLoadUsesActualFileAndJdbcWriteStrategies() throws Exception {
        IngestionTask task = createTestTaskEntity();
        task.setId(17L);
        task.setStatus("active");
        task.setDestinationConfig(objectMapper.createObjectNode().put("table", "ods.orders")
            .put("targetDataSourceId", UUID.randomUUID().toString()));
        IngestionTaskRevision active = new IngestionTaskRevision();
        active.setId(2L);
        active.setEffectiveConfigChecksum("approved-checksum");
        ingestionTaskService.setAccessContractService(accessContractService);
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "targetResolver",
            new com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver());
        when(taskRepository.findById(17L)).thenReturn(Optional.of(task));
        when(accessContractService.requireActiveRevision(task)).thenReturn(active);
        when(accessContractService.materializeExecutionTask(task, 2L)).thenReturn(task);

        ingestionTaskService.validateCheckedBulkLoad(17L, bulkLoadExpectation("FULL"));
        assertThatThrownBy(() -> ingestionTaskService.validateCheckedBulkLoad(17L, bulkLoadExpectation("UPSERT")))
            .hasMessageContaining("INGESTION_BATCH_MODE_MISMATCH");

        task.setSyncMode("incremental");
        task.setSyncConfig(objectMapper.readTree("""
            {"incrementalColumn":"seen_at","incrementalPolicy":{"strategy":"append_only","sourceContractConfirmed":true}}
            """));
        ingestionTaskService.validateCheckedBulkLoad(17L, bulkLoadExpectation("INCREMENTAL"));
        ingestionTaskService.validateCheckedBulkLoad(17L, bulkLoadExpectation("APPEND"));
        assertThatThrownBy(() -> ingestionTaskService.validateCheckedBulkLoad(17L, bulkLoadExpectation("FULL")))
            .hasMessageContaining("INGESTION_BATCH_MODE_MISMATCH");

        task.setSyncConfig(objectMapper.readTree("""
            {"incrementalColumn":"seen_at","incrementalPolicy":{"strategy":"bounded_replay","sourceContractConfirmed":true,
            "keyColumns":["id"],"lookbackSeconds":30}}
            """));
        ingestionTaskService.validateCheckedBulkLoad(17L, bulkLoadExpectation("UPSERT"));
        assertThatThrownBy(() -> ingestionTaskService.validateCheckedBulkLoad(17L, bulkLoadExpectation("APPEND")))
            .hasMessageContaining("INGESTION_BATCH_MODE_MISMATCH");

        task.setSourceType("csv");
        task.setSyncMode("full_refresh");
        task.setSourceConfig(objectMapper.readTree("""
            {"_fileId":"file-1","_fileHash":"sha256-file-1","_fileLanding":{"targetTable":"ods.orders","loadMode":"append"}}
            """));
        ingestionTaskService.validateCheckedBulkLoad(17L, bulkLoadExpectation("APPEND"));
        assertThatThrownBy(() -> ingestionTaskService.validateCheckedBulkLoad(17L, bulkLoadExpectation("FULL")))
            .hasMessageContaining("INGESTION_BATCH_MODE_MISMATCH");
        verifyNoInteractions(executionRepository);
    }

    @Test
    void bulkLoadReplayUsesFrozenTargetAndRejectsMismatchedModeOrRevision() {
        IngestionTask task = createTestTaskEntity();
        task.setId(17L);
        task.setDestinationConfig(objectMapper.createObjectNode().put("table", "ods.orders")
            .put("targetDataSourceId", UUID.randomUUID().toString()));
        IngestionExecution execution = new IngestionExecution();
        execution.setTask(task);
        execution.setTaskRevisionId(2L);
        execution.setEffectiveConfigChecksum("approved-checksum");
        execution.setReplaceMode("BULK_LOAD_APPEND");
        ingestionTaskService.setAccessContractService(accessContractService);
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "targetResolver",
            new com.yuzhi.dts.ingestion.service.etl.IngestionTargetResolver());
        when(accessContractService.materializeExecutionTask(task, 2L)).thenReturn(task);

        ingestionTaskService.requireMatchingBulkLoadExecution(execution, bulkLoadExpectation("APPEND"));
        verify(accessContractService, never()).requireActiveRevision(any());

        assertThatThrownBy(() -> ingestionTaskService.requireMatchingBulkLoadExecution(execution, bulkLoadExpectation("FULL")))
            .hasMessageContaining("INGESTION_BATCH_IDEMPOTENCY_CONFLICT");
        assertThatThrownBy(() -> ingestionTaskService.requireMatchingBulkLoadExecution(execution,
            new IngestionTaskService.BulkLoadExpectation(3L, "approved-checksum", "ods", "orders", "APPEND")))
            .hasMessageContaining("INGESTION_BATCH_IDEMPOTENCY_CONFLICT");
        assertThatThrownBy(() -> ingestionTaskService.requireMatchingBulkLoadExecution(execution,
            new IngestionTaskService.BulkLoadExpectation(2L, "approved-checksum", "ods", "different", "APPEND")))
            .hasMessageContaining("INGESTION_BATCH_IDEMPOTENCY_CONFLICT");
    }

    private static IngestionTaskService.BulkLoadExpectation bulkLoadExpectation(String mode) {
        return new IngestionTaskService.BulkLoadExpectation(2L, "approved-checksum", "ods", "orders", mode);
    }

    @Test
    void shouldExecuteTaskWithAirflow() throws Exception {
        // Given
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setAirflowEnabled(true);
        task.setAirflowDagId("test-dag");
        task.setAddaxJobPath(java.nio.file.Files.createTempFile("addax-job", ".json").toString());

        IngestionExecution execution = new IngestionExecution();
        execution.setId(1L);
        execution.setStatus("running");

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(airflowAdapter.isEnabled()).thenReturn(true);
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());
        when(addaxJobService.splitJobIntoPerTableFiles(task.getAddaxJobPath())).thenReturn(Collections.emptyList());
        when(addaxJobService.toContainerJobPath(task.getAddaxJobPath())).thenReturn("/opt/addax/job.json");
        when(airflowDagService.createExecutionDag(task, Collections.emptyList())).thenReturn(task.getAirflowDagId());
        when(airflowAdapter.triggerIfRequested(any(), any(), eq(true), anyString())).thenReturn(Map.of("status", "triggered", "dagRunId", "dag-run-1"));
        when(taskRepository.save(task)).thenReturn(task);

        // When — execute() is now two-phase: synchronous "preparing" + async trigger after commit
        IngestionExecutionDTO result = ingestionTaskService.execute(taskId);

        // Then — Phase 1 returns immediately with "preparing" status
        assertThat(result).isNotNull();
        // Phase 2 runs in afterCommit — simulate by invoking registered synchronizations
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(airflowAdapter).triggerIfRequested(any(), anyMap(), eq(true), startsWith("ingestion_execution_"));
        ArgumentCaptor<IngestionExecution> starts = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, atLeast(1)).save(starts.capture());
        assertThat(starts.getValue().getStatus()).isEqualTo("running");
        verify(taskRepository, atLeastOnce()).save(task);
    }

    @Test
    void shouldHandleExecuteTaskFailure() throws Exception {
        // Given
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setAirflowEnabled(true);
        task.setAirflowDagId("test-dag");
        task.setAddaxJobPath(java.nio.file.Files.createTempFile("addax-job-fail", ".json").toString());

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(airflowAdapter.isEnabled()).thenReturn(true);
        when(addaxJobService.splitJobIntoPerTableFiles(task.getAddaxJobPath())).thenReturn(Collections.emptyList());
        when(addaxJobService.toContainerJobPath(task.getAddaxJobPath())).thenReturn("/opt/addax/job.json");
        when(airflowDagService.createExecutionDag(task, Collections.emptyList())).thenReturn(task.getAirflowDagId());
        when(taskRepository.save(task)).thenReturn(task);
        when(airflowAdapter.triggerIfRequested(any(), any(), anyBoolean(), anyString()))
            .thenThrow(new RuntimeException("Airflow trigger failed"));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        // When — execute() is now two-phase; Phase 1 succeeds even when Phase 2 will fail
        IngestionExecutionDTO result = ingestionTaskService.execute(taskId);
        assertThat(result).isNotNull();

        // Phase 2 runs in afterCommit — the trigger failure is handled async via markExecutionFailed
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        // A lost trigger response retains the known runtime identity for reconciliation.
        ArgumentCaptor<IngestionExecution> captor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, atLeast(2)).save(captor.capture());
        assertThat(captor.getAllValues()).noneMatch(e -> "failed".equals(e.getStatus()));
        assertThat(captor.getValue().getExecutionId()).startsWith("ingestion_execution_");
        assertThat(captor.getValue().getErrorMessage()).contains("AIRFLOW_TRIGGER_UNCONFIRMED");
        verify(platformInfraClient, never()).syncIngestionExecutionLineage(any(), any());
    }

    @ParameterizedTest
    @CsvSource({"writer_error, failed, true", "writer_error, failed, false", "cancel, cancelled, true",
        "failed, failed, true", "unconfirmed, preparing, true"})
    void recreateFileStageIsCleanedAfterCommitOnlyWhenLaunchDidNotStart(
        String outcome, String expectedStatus, boolean terminalCommit
    ) throws Exception {
        Long taskId = 1L;
        String jobPath = "/tmp/file-recreate-job.json";
        String fileHash = "a".repeat(64);
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setSourceType("csv");
        task.setSourceDataSourceId(null);
        task.setAddaxJobPath(jobPath);
        task.setClassificationSeal(createValidClassificationSeal().put("fileId", "file-001")
            .put("fileSubjectKey", "ingestion-upload:file-001").put("fileChecksum", fileHash));
        ObjectNode config = objectMapper.createObjectNode().put("_fileId", "file-001");
        config.putObject("_fileLanding").put("landingMode", "recreate_existing");
        task.setSourceConfig(config);
        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(fileUploadService.verifyManagedUpload(eq("file-001"), eq(fileHash), any())).thenReturn(
            new FileUploadService.ManagedUpload("file-001", "/tmp/file-001.csv.enc", "/uploads/file-001.csv.enc", fileHash));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenAnswer(invocation -> {
            IngestionExecution execution = invocation.getArgument(0);
            IngestionExecutionDTO dto = new IngestionExecutionDTO();
            dto.setId(execution.getId());
            return dto;
        });

        AtomicModelRefreshService atomicRefresh = mock(AtomicModelRefreshService.class);
        ReflectionTestUtils.setField(ingestionTaskService, "atomicModelRefresh", atomicRefresh);
        when(atomicRefresh.managedFileCandidate(any())).thenReturn(true);
        when(atomicRefresh.managedFileBinding(any())).thenAnswer(invocation -> {
            IngestionExecution execution = invocation.getArgument(0);
            return execution.getTargetTables() == null ? null : execution.getTargetTables().at("/0/fileWriteBinding");
        });
        when(atomicRefresh.requiresCommitRecovery(any(), any())).thenReturn(true);
        doAnswer(invocation -> {
            IngestionExecution execution = invocation.getArgument(2);
            var tables = objectMapper.createArrayNode();
            tables.addObject().putObject("fileWriteBinding").put("schemaVersion", 1).put("mode", "FILE_RECREATE");
            execution.setTargetTables(tables);
            return null;
        }).when(targetTableProvisioner).ensureTargetTables(any(IngestionTask.class), isNull(), any(IngestionExecution.class));

        switch (outcome) {
            case "writer_error" -> doThrow(new IllegalStateException("writer metadata unavailable"))
                .when(addaxJobService).resolveWriterColumnsIfNeeded(eq(jobPath), any(), any());
            case "cancel" -> doAnswer(invocation -> {
                IngestionExecution execution = invocation.getArgument(2);
                execution.setStatus("cancel_requested");
                return null;
            }).when(addaxJobService).resolveWriterColumnsIfNeeded(eq(jobPath), any(), any());
            default -> {
                when(airflowDagService.createExecutionDag(any(), anyList())).thenReturn("file-recreate-dag");
                when(addaxJobService.toContainerJobPath(jobPath)).thenReturn("/jobs/file-recreate-job.json");
                when(airflowAdapter.triggerIfRequested(any(), anyMap(), eq(true), anyString()))
                    .thenReturn(Map.of("status", outcome));
            }
        }

        IngestionExecutionDTO accepted = ingestionTaskService.execute(taskId);
        TransactionSynchronization dispatch = TransactionSynchronizationManager.getSynchronizations().getFirst();
        dispatch.afterCommit();
        IngestionExecution execution = executionRepository.findById(accepted.getId()).orElseThrow();

        verify(atomicRefresh).prepare(any(), same(execution));
        verify(atomicRefresh, never()).cleanup(any(), anyLong());
        assertThat(execution.getStatus()).isEqualTo(expectedStatus);
        var callbacks = TransactionSynchronizationManager.getSynchronizations();
        if ("unconfirmed".equals(outcome)) {
            assertThat(callbacks).containsExactly(dispatch);
            assertThat(execution.getErrorMessage()).contains("AIRFLOW_TRIGGER_UNCONFIRMED");
        } else {
            assertThat(callbacks).hasSize(2);
            TransactionSynchronization cleanup = callbacks.getLast();
            if (terminalCommit) {
                cleanup.afterCommit();
                verify(atomicRefresh).cleanup(argThat(runtime -> taskId.equals(runtime.getId())), eq(execution.getId()));
            } else {
                cleanup.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
                verify(atomicRefresh, never()).cleanup(any(), anyLong());
            }
        }
    }

    @Test
    void execute_shouldRevalidateActiveStateBeforeAsyncTriggerPhase() {
        Long taskId = 1L;
        IngestionTask activeTask = createTestTaskEntity();
        activeTask.setId(taskId);
        activeTask.setStatus("active");
        activeTask.setClassificationSeal(createValidClassificationSeal());
        activeTask.setFieldClassifications(objectMapper.createObjectNode());
        IngestionTask draftTask = createTestTaskEntity();
        draftTask.setId(taskId);
        draftTask.setStatus("draft");
        draftTask.setClassificationSeal(activeTask.getClassificationSeal());
        draftTask.setFieldClassifications(activeTask.getFieldClassifications());

        when(taskRepository.findById(taskId))
            .thenReturn(Optional.of(activeTask), Optional.of(draftTask));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        ingestionTaskService.execute(taskId);
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        ArgumentCaptor<IngestionExecution> executions = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, atLeast(2)).save(executions.capture());
        assertThat(executions.getAllValues()).anyMatch(execution -> "failed".equals(execution.getStatus()));
        assertThat(executions.getAllValues()).anyMatch(
            execution -> execution.getErrorMessage() != null
                && execution.getErrorMessage().contains("executable status")
        );
        verify(classificationSealGuard).requireProductionSeal(activeTask);
        verifyNoInteractions(addaxJobService, airflowDagService, targetTableProvisioner);
        verify(airflowAdapter, never()).triggerIfRequested(any(), anyMap(), anyBoolean(), anyString());
    }

    @Test
    void executeMustRecheckTheActiveTaskBeforeExternalPreparation() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setClassificationSeal(createValidClassificationSeal());
        task.setFieldClassifications(objectMapper.createObjectNode());
        ObjectNode governance = objectMapper.createObjectNode();
        governance.put("maxConcurrentRuns", 1);
        governance.put("rejectPolicy", "QUEUE");
        task.setSyncConfig(objectMapper.createObjectNode().set("governance", governance));

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(taskRepository.save(task)).thenReturn(task);
        when(executionRepository.countByTaskIdAndStatusesIgnoreCase(taskId, List.of("running", "preparing", "queued", "cancel_requested")))
            .thenReturn(1L);
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        ingestionTaskService.execute(taskId);
        task.setStatus("draft");
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(entityManager, never()).refresh(any(), any(jakarta.persistence.LockModeType.class));
        ArgumentCaptor<IngestionExecution> executions = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, atLeast(2)).save(executions.capture());
        assertThat(executions.getAllValues()).anyMatch(execution -> "failed".equals(execution.getStatus()));
        verifyNoInteractions(addaxJobService, airflowDagService, targetTableProvisioner);
        verify(airflowAdapter, never()).triggerIfRequested(any(), anyMap(), anyBoolean(), anyString());
    }

    @Test
    void execute_shouldReverifyManagedFileBeforeRuntimeJobGeneration() {
        Long taskId = 1L;
        String fileHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setSourceType("csv");
        task.setSourceDataSourceId(null);
        ObjectNode seal = createValidClassificationSeal();
        seal.put("fileId", "file-001");
        seal.put("fileSubjectKey", "ingestion-upload:file-001");
        seal.put("fileChecksum", fileHash);
        task.setClassificationSeal(seal);
        task.setFieldClassifications(objectMapper.createObjectNode());
        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("_fileId", "file-001");
        sourceConfig.put("_filePath", "/tmp/client-controlled.csv.enc");
        task.setSourceConfig(sourceConfig);

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());
        when(fileUploadService.verifyManagedUpload(eq("file-001"), eq(fileHash), any())).thenReturn(
            new FileUploadService.ManagedUpload(
                "file-001",
                "/srv/addax/uploads/file-001.csv.enc",
                "/opt/addax/jobs/uploads/file-001.csv.enc",
                fileHash
            )
        );
        when(addaxJobService.createJobFromTask(eq(task), isNull(), isNull(), anyMap(), anyMap())).thenReturn(
            new AddaxJobService.AddaxJobResult("job.json", "/tmp/job.json", Map.of())
        );
        when(taskRepository.save(task)).thenReturn(task);

        ingestionTaskService.execute(taskId);
        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        assertThat(task.getSourceConfig().path("_filePath").asText()).isEqualTo("/tmp/client-controlled.csv.enc");
        InOrder order = inOrder(fileUploadService, addaxJobService);
        order.verify(fileUploadService).verifyManagedUpload(eq("file-001"), eq(fileHash), any());
        order.verify(addaxJobService).createJobFromTask(argThat(runtime ->
            "/srv/addax/uploads/file-001.csv.enc".equals(runtime.getSourceConfig().path("_filePath").asText())),
            isNull(), isNull(), anyMap(), anyMap());
    }

    @Test
    void execute_shouldRunApiTaskThroughConnectorRegistryAndApiExecutor() {
        Long taskId = 1L;
        UUID sourceId = UUID.randomUUID();
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setAirflowEnabled(false);
        task.setSourceType("httpreader");
        task.setSourceDataSourceId(sourceId);
        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("path", "/orders");
        task.setSourceConfig(sourceConfig);

        ingestionTaskService.setAccessContractService(accessContractService);
        when(accessContractService.bindActiveRevision(any(IngestionExecution.class), eq(task))).thenAnswer(invocation -> {
            IngestionExecution execution = invocation.getArgument(0);
            execution.setQualityPolicyRef("dataset:00000000-0000-0000-0000-000000000001");
            return null;
        });


        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(sourceResolver.resolve(sourceId, List.of())).thenReturn(
            new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource(
                "httpreader",
                Map.of(
                    "readerType",
                    "httpreader",
                    "connectorType",
                    "api",
                    "baseUrl",
                    "https://crm.example.test/openapi",
                    "auth",
                    Map.of("provider", "bearerToken", "tokenRef", "accessToken"),
                    "secrets",
                    Map.of("accessToken", "token-123"),
                    "defaultHeaders",
                    Map.of("X-Tenant", "demo")
                ),
                null
            )
        );
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());
        SourceConnector apiConnector = mock(SourceConnector.class);
        ExecutionPlan plan = new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of("sourceDataSourceId", sourceId.toString()),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );
        when(sourceConnectorRegistry.find(any(SourceConnectorContext.class))).thenReturn(Optional.of(apiConnector));
        when(apiConnector.buildExecutionPlan(any(SourceConnectorContext.class))).thenReturn(plan);
        when(apiIngestionExecutor.execute(eq(plan), eq(task), any(IngestionExecution.class))).thenAnswer(invocation -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return ApiIngestionResult.success(12L, 12L, Map.of("stream", "orders"));
        });

        IngestionExecutionDTO result = ingestionTaskService.execute(taskId);
        assertThat(result).isNotNull();

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        ArgumentCaptor<SourceConnectorContext> contextCaptor = ArgumentCaptor.forClass(SourceConnectorContext.class);
        verify(sourceConnectorRegistry).find(contextCaptor.capture());
        verify(apiConnector).buildExecutionPlan(contextCaptor.getValue());
        verify(apiIngestionExecutor).execute(eq(plan), eq(task), any(IngestionExecution.class));
        verify(platformInfraClient, never()).triggerQualityWorkflowByPolicyRef(any(), any(), any());
        verify(airflowAdapter, never()).triggerIfRequested(any(), any(), anyBoolean());
        verify(addaxJobService, never()).resolveWriterColumnsIfNeeded(anyString());

        ArgumentCaptor<IngestionExecution> executionCaptor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, atLeast(2)).save(executionCaptor.capture());
        assertThat(executionCaptor.getAllValues()).anySatisfy(saved -> {
            assertThat(saved.getStatus()).isEqualTo("success");
            assertThat(saved.getRowsRead()).isEqualTo(12L);
            assertThat(saved.getRowsWritten()).isEqualTo(12L);
            assertThat(saved.getQualityWorkflowStatus()).isEqualTo("PENDING");
            assertThat(saved.getQualityWorkflowNextRetryAt()).isNotNull();
            assertThat(saved.getEndTime()).isNotNull();
        });

        assertThat(contextCaptor.getValue().taskId()).isEqualTo(taskId);
        assertThat(contextCaptor.getValue().sourceDataSourceId()).isEqualTo(sourceId);
        assertThat(contextCaptor.getValue().sourceConfig())
            .containsEntry("baseUrl", "https://crm.example.test/openapi")
            .containsEntry("path", "/orders");
        assertThat(contextCaptor.getValue().sourceConfig().get("auth")).isEqualTo(
            Map.of("provider", "bearerToken", "tokenRef", "accessToken")
        );
        assertThat(contextCaptor.getValue().sourceConfig().get("secrets")).isEqualTo(Map.of("accessToken", "token-123"));
        assertThat(contextCaptor.getValue().sourceConfig().get("defaultHeaders")).isEqualTo(Map.of("X-Tenant", "demo"));
    }

    @Test
    void concurrentApiClaimsLockExecutionAndAllowOnlyOneExternalDispatch() throws Exception {
        Long taskId = 1L;
        Long executionId = 9001L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setSourceType("httpreader");
        IngestionExecution execution = new IngestionExecution();
        execution.setId(executionId);
        execution.setStatus("preparing");

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch firstClaimSaved = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger lockAttempts = new java.util.concurrent.atomic.AtomicInteger();
        when(entityManager.find(
            IngestionExecution.class,
            executionId,
            jakarta.persistence.LockModeType.PESSIMISTIC_WRITE
        )).thenAnswer(invocation -> {
            if (lockAttempts.incrementAndGet() > 1
                && !firstClaimSaved.await(2, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new AssertionError("second claim was not serialized behind the execution row lock");
            }
            return execution;
        });
        when(executionRepository.save(same(execution))).thenAnswer(invocation -> {
            IngestionExecution saved = invocation.getArgument(0);
            if ("running".equals(saved.getStatus())) {
                firstClaimSaved.countDown();
            }
            return saved;
        });
        ExecutionPlan plan = new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of(),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );

        java.util.concurrent.Callable<Boolean> attempt = () -> {
            start.await(2, java.util.concurrent.TimeUnit.SECONDS);
            try {
                Object claimed = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    ingestionTaskService,
                    "claimApiExecution",
                    taskId,
                    executionId
                );
                if (claimed != null) {
                    apiIngestionExecutor.execute(plan, task, execution);
                    return true;
                }
            } catch (IllegalStateException rejected) {
                return false;
            }
            return false;
        };

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<Boolean> first = pool.submit(attempt);
            java.util.concurrent.Future<Boolean> second = pool.submit(attempt);
            start.countDown();
            int accepted = Boolean.TRUE.equals(first.get(3, java.util.concurrent.TimeUnit.SECONDS)) ? 1 : 0;
            accepted += Boolean.TRUE.equals(second.get(3, java.util.concurrent.TimeUnit.SECONDS)) ? 1 : 0;

            assertThat(accepted).isEqualTo(1);
            verify(apiIngestionExecutor, times(1)).execute(plan, task, execution);
            verify(entityManager, times(2)).find(
                IngestionExecution.class,
                executionId,
                jakarta.persistence.LockModeType.PESSIMISTIC_WRITE
            );
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void execute_shouldMarkApiExecutionFailedWhenExecutorTimesOut() {
        Long taskId = 1L;
        UUID sourceId = UUID.randomUUID();
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setAirflowEnabled(false);
        task.setSourceType("httpreader");
        task.setSourceDataSourceId(sourceId);
        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("path", "/orders");
        task.setSourceConfig(sourceConfig);

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(sourceResolver.resolve(sourceId, List.of())).thenReturn(
            new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource(
                "httpreader",
                Map.of("readerType", "httpreader", "connectorType", "api", "baseUrl", "https://crm.example.test/openapi"),
                null
            )
        );
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());
        SourceConnector apiConnector = mock(SourceConnector.class);
        ExecutionPlan plan = new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of("sourceDataSourceId", sourceId.toString(), "sourceConfig", Map.of("resources", List.of(Map.of("method", "GET")))),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );
        when(sourceConnectorRegistry.find(any(SourceConnectorContext.class))).thenReturn(Optional.of(apiConnector));
        when(apiConnector.buildExecutionPlan(any(SourceConnectorContext.class))).thenReturn(plan);
        when(apiIngestionExecutor.execute(eq(plan), eq(task), any(IngestionExecution.class))).thenThrow(
            new ApiHttpException("API_RUNTIME_TIMEOUT", "API_RUNTIME_TIMEOUT: API 入湖执行超时: 1s", null, 0)
        );

        IngestionExecutionDTO result = ingestionTaskService.execute(taskId);
        assertThat(result).isNotNull();

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        ArgumentCaptor<IngestionExecution> executionCaptor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, atLeast(2)).save(executionCaptor.capture());
        assertThat(executionCaptor.getAllValues()).anySatisfy(saved -> {
            assertThat(saved.getStatus()).isEqualTo("failed");
            assertThat(saved.getErrorMessage()).contains("API_RUNTIME_TIMEOUT");
            assertThat(saved.getFailureCategory()).isEqualTo("RUNTIME_ERROR");
            assertThat(saved.getEndTime()).isNotNull();
            assertThat(saved.getRuntimeControlSnapshot().path("apiReplayKey").textValue()).isEqualTo("read-only");
        });
        verify(apiIngestionExecutor).execute(eq(plan), eq(task), any(IngestionExecution.class));
    }

    @Test
    void apiFailedOnlyChecksTheOriginalManagedIdempotencyKeyBeforeDispatch() {
        IngestionTask task = createTestTaskEntity();
        task.setSourceType("httpreader");
        task.setSourceDataSourceId(UUID.randomUUID());
        task.setSyncMode("full_refresh");
        task.setSourceConfig(objectMapper.valueToTree(Map.of("resources", List.of(Map.of("path", "/orders", "method", "POST")))));
        when(sourceConnectorRegistry.find(any(SourceConnectorContext.class))).thenReturn(
            Optional.of(new com.yuzhi.dts.ingestion.service.etl.api.ApiHttpSourceConnector()));
        when(apiIngestionExecutor.execute(any(), eq(task), any())).thenReturn(ApiIngestionResult.success(1L, 1L, Map.of()));
        var original = new IngestionExecution();
        original.setRuntimeControlSnapshot(objectMapper.createObjectNode());
        var first = new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource("api",
            Map.of("baseUrl", "https://crm.example.test", "defaultHeaders", Map.of("Idempotency-Key", "original")), null);
        var changed = new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource("api",
            Map.of("baseUrl", "https://crm.example.test", "defaultHeaders", Map.of("Idempotency-Key", "replacement")), null);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(ingestionTaskService, "runApiIngestionPlan", task, original, first);
        assertThat(original.getRuntimeControlSnapshot().path("apiReplayKey").textValue()).startsWith("sha256:").doesNotContain("original");

        when(executionRepository.findById(443L)).thenReturn(Optional.of(original));
        var retry = new IngestionExecution();
        retry.setTriggerMode("FAILED_ONLY");
        retry.setParentExecutionId(443L);
        retry.setRuntimeControlSnapshot(objectMapper.createObjectNode());
        assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
            ingestionTaskService, "runApiIngestionPlan", task, retry, changed)).hasMessageContaining("整批重跑");
        verify(apiIngestionExecutor, never()).execute(any(), eq(task), eq(retry));
        assertThat(retry.getRuntimeControlSnapshot().has("apiReplayKey")).isFalse();
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(ingestionTaskService, "runApiIngestionPlan", task, retry, first);
        retry.setTriggerMode("FULL_RERUN");
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(ingestionTaskService, "runApiIngestionPlan", task, retry, changed);
        verify(apiIngestionExecutor, times(2)).execute(any(), eq(task), eq(retry));
    }

    @Test
    void execute_shouldClassifyApiNetworkFailureAndScheduleRetry() {
        Long taskId = 1L;
        UUID sourceId = UUID.randomUUID();
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setAirflowEnabled(false);
        task.setSourceType("httpreader");
        task.setSourceDataSourceId(sourceId);
        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("path", "/orders");
        task.setSourceConfig(sourceConfig);

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(sourceResolver.resolve(sourceId, List.of())).thenReturn(
            new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource(
                "httpreader",
                Map.of("readerType", "httpreader", "connectorType", "api", "baseUrl", "https://crm.example.test/openapi"),
                null
            )
        );
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());
        SourceConnector apiConnector = mock(SourceConnector.class);
        ExecutionPlan plan = new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of("sourceDataSourceId", sourceId.toString()),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );
        when(sourceConnectorRegistry.find(any(SourceConnectorContext.class))).thenReturn(Optional.of(apiConnector));
        when(apiConnector.buildExecutionPlan(any(SourceConnectorContext.class))).thenReturn(plan);
        when(apiIngestionExecutor.execute(eq(plan), eq(task), any(IngestionExecution.class))).thenThrow(
            new ApiHttpException("API_RUNTIME_NETWORK", "API_RUNTIME_NETWORK: connect timed out", null, 1)
        );

        IngestionExecutionDTO result = ingestionTaskService.execute(taskId);
        assertThat(result).isNotNull();

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        ArgumentCaptor<IngestionExecution> executionCaptor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, atLeast(2)).save(executionCaptor.capture());
        assertThat(executionCaptor.getAllValues()).anySatisfy(saved -> {
            assertThat(saved.getStatus()).isEqualTo("failed");
            assertThat(saved.getErrorMessage()).contains("API_RUNTIME_NETWORK");
            assertThat(saved.getFailureCategory()).isEqualTo(ExecutionFailureClassifier.CATEGORY_CONNECTION);
            assertThat(saved.getFailureAdvice()).isEqualTo(
                ExecutionFailureClassifier.advice(ExecutionFailureClassifier.CATEGORY_CONNECTION)
            );
            assertThat(saved.getEndTime()).isNotNull();
        });

        ArgumentCaptor<IngestionExecution> retryExecutionCaptor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(retryService).scheduleRetryIfEligible(retryExecutionCaptor.capture());
        assertThat(retryExecutionCaptor.getValue().getStatus()).isEqualTo("failed");
        assertThat(retryExecutionCaptor.getValue().getFailureCategory()).isEqualTo(
            ExecutionFailureClassifier.CATEGORY_CONNECTION
        );
        verify(apiIngestionExecutor).execute(eq(plan), eq(task), any(IngestionExecution.class));
    }

    @Test
    void executeInternalApi_shouldUseRequestBatchAndBackfillWindow() {
        Long taskId = 1L;
        UUID sourceId = UUID.randomUUID();
        Instant windowStart = Instant.parse("2026-06-01T00:00:00Z");
        Instant windowEnd = Instant.parse("2026-06-02T00:00:00Z");
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setAirflowEnabled(false);
        task.setSourceType("httpreader");
        task.setSourceDataSourceId(sourceId);
        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("path", "/orders");
        task.setSourceConfig(sourceConfig);

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(incrementalSyncService.validateBackfillWindow(task, "updated_at", windowStart, windowEnd)).thenReturn("updated_at");
        when(sourceResolver.resolve(sourceId, List.of())).thenReturn(
            new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource(
                "httpreader",
                Map.of("connectorType", "api", "baseUrl", "https://crm.example.test/openapi"),
                null
            )
        );
        when(executionMapper.toDto(any(IngestionExecution.class))).thenAnswer(inv -> {
            IngestionExecution execution = inv.getArgument(0);
            IngestionExecutionDTO dto = new IngestionExecutionDTO();
            dto.setId(execution.getId());
            dto.setTaskId(taskId);
            dto.setBatchId(execution.getBatchId());
            dto.setStatus(execution.getStatus());
            dto.setTriggerMode(execution.getTriggerMode());
            dto.setBackfillWindowStart(execution.getBackfillWindowStart());
            dto.setBackfillWindowEnd(execution.getBackfillWindowEnd());
            dto.setBackfillColumn(execution.getBackfillColumn());
            return dto;
        });
        SourceConnector apiConnector = mock(SourceConnector.class);
        ExecutionPlan plan = new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of("sourceDataSourceId", sourceId.toString()),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("updated_at", "updated_at", "per_resource"),
            Map.of("engine", "api-http")
        );
        when(sourceConnectorRegistry.find(any(SourceConnectorContext.class))).thenReturn(Optional.of(apiConnector));
        when(apiConnector.buildExecutionPlan(any(SourceConnectorContext.class))).thenReturn(plan);
        when(apiIngestionExecutor.execute(eq(plan), eq(task), any(IngestionExecution.class))).thenReturn(
            ApiIngestionResult.success(3L, 3L, Map.of("stream", "orders"))
        );

        IngestionExecutionDTO submitted = ingestionTaskService.executeInternalApi(
            taskId,
            "airflow-batch-001",
            "BACKFILL_RANGE",
            windowStart,
            windowEnd,
            "updated_at"
        );

        assertThat(submitted.getBatchId()).isEqualTo("airflow-batch-001");
        assertThat(submitted.getTriggerMode()).isEqualTo("BACKFILL_RANGE");
        assertThat(submitted.getBackfillWindowStart()).isEqualTo(windowStart);
        assertThat(submitted.getBackfillWindowEnd()).isEqualTo(windowEnd);
        assertThat(submitted.getBackfillColumn()).isEqualTo("updated_at");

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(apiIngestionExecutor).execute(eq(plan), eq(task), any(IngestionExecution.class));
        verify(airflowAdapter, never()).triggerIfRequested(any(), any(), anyBoolean());

        ArgumentCaptor<IngestionExecution> executionCaptor = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository, atLeast(2)).save(executionCaptor.capture());
        assertThat(executionCaptor.getAllValues()).anySatisfy(saved -> {
            assertThat(saved.getBatchId()).isEqualTo("airflow-batch-001");
            assertThat(saved.getTriggerMode()).isEqualTo("BACKFILL_RANGE");
            assertThat(saved.getBackfillWindowStart()).isEqualTo(windowStart);
            assertThat(saved.getBackfillWindowEnd()).isEqualTo(windowEnd);
            assertThat(saved.getBackfillColumn()).isEqualTo("updated_at");
        });
        assertThat(executionCaptor.getAllValues()).anySatisfy(saved -> {
            assertThat(saved.getStatus()).isEqualTo("success");
            assertThat(saved.getRowsRead()).isEqualTo(3L);
            assertThat(saved.getRowsWritten()).isEqualTo(3L);
        });
        verify(platformInfraClient, never()).syncIngestionExecutionLineage(any(), any());
        verify(platformInfraClient, never()).emitIngestionOpenLineageEvent(any(), any());
        verify(lineageDeliveryStore).enqueue(argThat(saved -> "success".equals(saved.getStatus()) && saved.getRowsWritten() == 3L));
    }

    @Test
    void scheduledSubmissionKeepsR12WhileR13IsActiveAndDefersTheWriter() {
        Long taskId = 1L;
        IngestionTask canonicalR13 = createTestTaskEntity();
        canonicalR13.setId(taskId);
        canonicalR13.setStatus("active");
        canonicalR13.setAirflowEnabled(true);
        canonicalR13.setAirflowDagId("orders_task_1_revision_13");

        IngestionTask runtimeR12 = createTestTaskEntity();
        runtimeR12.setId(taskId);
        runtimeR12.setStatus("active");
        runtimeR12.setAirflowEnabled(true);
        runtimeR12.setAirflowDagId("orders_task_1_revision_12");

        ingestionTaskService.setAccessContractService(accessContractService);
        when(executionRepository.findFirstByTaskIdAndAirflowDagIdAndExecutionId(
            taskId, "orders_task_1_revision_12", "scheduled__r12"
        )).thenReturn(Optional.empty());
        when(taskRepository.findById(taskId)).thenReturn(Optional.of(canonicalR13));
        when(taskRepository.save(canonicalR13)).thenReturn(canonicalR13);
        when(accessContractService.materializeExecutionTask(canonicalR13, 12L)).thenReturn(runtimeR12);
        when(accessContractService.bindExactRevision(
            any(IngestionExecution.class), eq(canonicalR13), eq(12L), eq("checksum-r12")
        )).thenAnswer(invocation -> {
            IngestionExecution execution = invocation.getArgument(0);
            execution.setTaskRevisionId(12L);
            execution.setRevisionNumber(12);
            execution.setEffectiveConfigChecksum("checksum-r12");
            return null;
        });
        when(executionMapper.toDto(any(IngestionExecution.class))).thenAnswer(invocation -> {
            IngestionExecution execution = invocation.getArgument(0);
            IngestionExecutionDTO dto = new IngestionExecutionDTO();
            dto.setId(execution.getId());
            dto.setTaskId(taskId);
            dto.setExecutionId(execution.getExecutionId());
            dto.setRevisionNumber(execution.getRevisionNumber());
            dto.setEffectiveConfigChecksum(execution.getEffectiveConfigChecksum());
            dto.setAirflowDagId(execution.getAirflowDagId());
            dto.setStatus(execution.getStatus());
            return dto;
        });

        IngestionExecutionDTO execution = ingestionTaskService.submitScheduledExecution(
            taskId, null, null, null, null, null, 12L, "checksum-r12", "orders_task_1_revision_12", "scheduled__r12"
        );

        assertThat(execution.getRevisionNumber()).isEqualTo(12);
        assertThat(execution.getEffectiveConfigChecksum()).isEqualTo("checksum-r12");
        assertThat(execution.getAirflowDagId()).isEqualTo("orders_task_1_revision_12");
        assertThat(execution.getStatus()).isEqualTo("preparing");
        verify(airflowDagService, never()).createExecutionDag(any(), any());
        verify(taskRepository).findByIdForUpdate(taskId);
        verify(accessContractService, never()).bindActiveRevision(any(), any());
    }

    @Test
    void concurrentScheduledSubmissionReturnsUniqueWinnerAfterConstraintConflict() {
        Long taskId = 1L;
        ingestionTaskService.setAccessContractService(accessContractService);
        IngestionExecution winner = new IngestionExecution();
        winner.setId(91L);
        winner.setTask(createTestTaskEntity());
        winner.getTask().setId(taskId);
        winner.getTask().setStatus("active");
        winner.getTask().setAirflowEnabled(true);
        winner.getTask().setAirflowDagId("orders_task_1_revision_12");
        winner.setExecutionId("scheduled__r12");
        winner.setAirflowDagId("orders_task_1_revision_12");
        winner.setTaskRevisionId(12L);
        winner.setRevisionNumber(12);
        winner.setEffectiveConfigChecksum("checksum-r12");
        winner.setStatus("running");

        when(executionRepository.findFirstByTaskIdAndAirflowDagIdAndExecutionId(
            taskId, "orders_task_1_revision_12", "scheduled__r12"
        )).thenReturn(Optional.empty(), Optional.of(winner));
        when(taskRepository.findById(taskId)).thenReturn(Optional.of(winner.getTask()));
        // A winner may commit between the initial idempotency lookup and loading
        // the task contract. The submission transaction returns the committed
        // winner after the unique constraint arbitrates the race.
        lenient().when(executionRepository.findFirstByTaskIdOrderByCreatedAtDesc(taskId)).thenReturn(Optional.of(winner));
        when(accessContractService.materializeExecutionTask(winner.getTask(), 12L)).thenReturn(winner.getTask());
        when(accessContractService.bindExactRevision(any(), eq(winner.getTask()), eq(12L), eq("checksum-r12")))
            .thenAnswer(invocation -> null);
        when(executionRepository.saveAndFlush(any(IngestionExecution.class)))
            .thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate scheduled run"));
        when(executionMapper.toDto(winner)).thenAnswer(invocation -> {
            IngestionExecutionDTO dto = new IngestionExecutionDTO();
            dto.setId(91L);
            dto.setTaskId(taskId);
            dto.setExecutionId("scheduled__r12");
            dto.setRevisionNumber(12);
            dto.setEffectiveConfigChecksum("checksum-r12");
            dto.setAirflowDagId("orders_task_1_revision_12");
            dto.setStatus("running");
            return dto;
        });

        IngestionExecutionDTO result = ingestionTaskService.submitScheduledExecution(
            taskId, null, null, null, null, null, 12L, "checksum-r12", "orders_task_1_revision_12", "scheduled__r12"
        );

        assertThat(result.getId()).isEqualTo(91L);
        verify(executionRepository).saveAndFlush(any(IngestionExecution.class));
        verify(requiresNewExecutor, atLeast(2)).execute(any());
    }

    @Test
    void concurrentExactApiCallbackShouldReadCommittedWinnerInIndependentTransaction() {
        Long taskId = 92L;
        String exactDagId = "api_task_92_revision_12";
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setSourceType("httpreader");
        task.setAirflowEnabled(true);
        task.setAirflowDagId(exactDagId);
        IngestionExecution winner = new IngestionExecution();
        winner.setId(93L);
        winner.setTask(task);
        winner.setExecutionId("scheduled__api-r12");
        winner.setAirflowDagId(exactDagId);
        winner.setTaskRevisionId(12L);
        winner.setRevisionNumber(12);
        winner.setEffectiveConfigChecksum("checksum-r12");
        winner.setStatus("preparing");
        ingestionTaskService.setAccessContractService(accessContractService);
        when(executionRepository.findFirstByTaskIdAndAirflowDagIdAndExecutionId(
            taskId, exactDagId, "scheduled__api-r12"
        )).thenReturn(Optional.empty(), Optional.of(winner));
        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(accessContractService.materializeExecutionTask(task, 12L)).thenReturn(task);
        when(executionRepository.saveAndFlush(any(IngestionExecution.class)))
            .thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate api callback"));
        when(executionMapper.toDto(winner)).thenAnswer(invocation -> {
            IngestionExecutionDTO dto = new IngestionExecutionDTO();
            dto.setId(93L);
            dto.setTaskId(taskId);
            dto.setExecutionId("scheduled__api-r12");
            dto.setAirflowDagId(exactDagId);
            dto.setRevisionNumber(12);
            dto.setEffectiveConfigChecksum("checksum-r12");
            dto.setStatus("preparing");
            return dto;
        });

        IngestionExecutionDTO result = ingestionTaskService.executeInternalApiForRevision(
            taskId,
            "batch-api-r12",
            "SCHEDULED",
            null,
            null,
            null,
            12L,
            "checksum-r12",
            exactDagId,
            "scheduled__api-r12"
        );

        assertThat(result.getId()).isEqualTo(93L);
        verify(executionRepository).saveAndFlush(any(IngestionExecution.class));
        verify(requiresNewExecutor, atLeast(2)).execute(any());
    }

    @Test
    void executeInternalApiShouldPreserveItsAdmittedDagIdentity() {
        Long taskId = 1L;
        UUID sourceId = UUID.randomUUID();
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setName("api-orders");
        task.setStatus("active");
        task.setSyncMode("full_refresh");
        task.setAirflowEnabled(true);
        task.setAirflowDagId("admitted-api-dag");
        task.setSourceType("api");
        task.setSourceDataSourceId(sourceId);
        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("path", "/orders");
        task.setSourceConfig(sourceConfig);

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(taskRepository.save(task)).thenReturn(task);
        when(sourceResolver.resolve(sourceId, List.of())).thenReturn(
            new com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver.ResolvedSource(
                "httpreader",
                Map.of("connectorType", "api", "baseUrl", "https://crm.example.test/openapi"),
                null
            )
        );
        when(executionMapper.toDto(any(IngestionExecution.class))).thenAnswer(inv -> {
            IngestionExecution execution = inv.getArgument(0);
            IngestionExecutionDTO dto = new IngestionExecutionDTO();
            dto.setId(execution.getId());
            dto.setTaskId(taskId);
            dto.setBatchId(execution.getBatchId());
            dto.setStatus(execution.getStatus());
            return dto;
        });
        SourceConnector apiConnector = mock(SourceConnector.class);
        ExecutionPlan plan = new ExecutionPlan(
            "api-http",
            "api",
            "1.2.0",
            null,
            Map.of("sourceDataSourceId", sourceId.toString()),
            List.of(),
            new ExecutionPlan.CheckpointPolicy("none", null, "task_success"),
            Map.of("engine", "api-http")
        );
        when(sourceConnectorRegistry.find(any(SourceConnectorContext.class))).thenReturn(Optional.of(apiConnector));
        when(apiConnector.buildExecutionPlan(any(SourceConnectorContext.class))).thenReturn(plan);
        when(apiIngestionExecutor.execute(eq(plan), eq(task), any(IngestionExecution.class))).thenReturn(
            ApiIngestionResult.success(2L, 2L, Map.of("stream", "orders"))
        );

        ingestionTaskService.executeInternalApi(taskId, "airflow-batch-001", "MANUAL", null, null, null);

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        assertThat(task.getAirflowDagId()).isEqualTo("admitted-api-dag");
        verifyNoInteractions(airflowDagService);
        verify(airflowAdapter, never()).triggerIfRequested(any(), any(), anyBoolean());
        verify(apiIngestionExecutor).execute(eq(plan), eq(task), any(IngestionExecution.class));
    }

    @Test
    void updateActiveApiEditsRequireTheVersionedAccessContract() {
        Long taskId = 1L;
        UUID sourceId = UUID.randomUUID();
        IngestionTaskDTO dto = createTestTaskDTO();
        dto.setId(taskId);
        dto.setSourceType("httpreader");
        dto.setSourceDataSourceId(sourceId);
        dto.setStatus("active");
        ObjectNode nextSourceConfig = objectMapper.createObjectNode();
        nextSourceConfig.put("path", "/orders");
        dto.setSourceConfig(nextSourceConfig);

        IngestionTask existingTask = createTestTaskEntity();
        existingTask.setId(taskId);
        existingTask.setSourceType("httpreader");
        existingTask.setSourceDataSourceId(sourceId);
        existingTask.setStatus("active");
        existingTask.setAirflowEnabled(true);
        existingTask.setAddaxJobPath("/tmp/old-api-job.json");

        when(taskRepository.findByIdForUpdate(taskId)).thenReturn(Optional.of(existingTask));
        doAnswer(inv -> {
            IngestionTask target = inv.getArgument(0);
            IngestionTaskDTO update = inv.getArgument(1);
            target.setSourceType(update.getSourceType());
            target.setSourceDataSourceId(update.getSourceDataSourceId());
            target.setSourceConfig(update.getSourceConfig());
            target.setStatus(update.getStatus());
            return null;
        }).when(taskMapper).partialUpdate(existingTask, dto);
        assertThatThrownBy(() -> ingestionTaskService.update(taskId, dto))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Versioned ingestion access contract is required");
        assertThat(existingTask.getStatus()).isEqualTo("active");
        assertThat(existingTask.getAddaxJobPath()).isEqualTo("/tmp/old-api-job.json");
        verify(addaxJobService, never()).createJobFromTask(any(IngestionTask.class));
        verify(airflowDagService, never()).createExecutionDag(any(), anyList());
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void shouldGetExecutionHistory() {
        // Given
        Long taskId = 1L;
        Pageable pageable = PageRequest.of(0, 20, org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "createdAt", "id"));
        List<IngestionExecution> executions = List.of(new IngestionExecution());
        Page<IngestionExecution> page = new PageImpl<>(executions, pageable, 1);

        when(executionRepository.findByTaskId(taskId, pageable)).thenReturn(page);
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());

        // When
        Page<IngestionExecutionDTO> result = ingestionTaskService.getExecutions(taskId, pageable);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getContent()).hasSize(1);
        verify(executionRepository).findByTaskId(taskId, pageable);
    }

    @Test
    void shouldGetLatestExecution() {
        // Given
        Long taskId = 1L;
        IngestionExecution execution = new IngestionExecution();
        execution.setId(1L);

        when(executionRepository.findFirstByTaskIdOrderByCreatedAtDesc(taskId))
            .thenReturn(Optional.of(execution));
        when(executionMapper.toDto(execution)).thenReturn(new IngestionExecutionDTO());

        // When
        Optional<IngestionExecutionDTO> result = ingestionTaskService.getLatestExecution(taskId);

        // Then
        assertThat(result).isPresent();
        verify(executionRepository).findFirstByTaskIdOrderByCreatedAtDesc(taskId);
    }

    @Test
    void execute_shouldRebuildAddaxJobForLegacyTxtFileSource() throws Exception {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        task.setSourceType("txt");
        task.setSourceDataSourceId(null);
        task.setAirflowEnabled(true);
        task.setAirflowDagId("legacy-txt-dag");
        String fileHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        ObjectNode seal = createValidClassificationSeal();
        seal.put("fileId", "file-legacy");
        seal.put("fileSubjectKey", "ingestion-upload:file-legacy");
        seal.put("fileChecksum", fileHash);
        task.setClassificationSeal(seal);
        task.setFieldClassifications(objectMapper.createObjectNode());
        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("_fileId", "file-legacy");
        sourceConfig.put("_filePath", "/tmp/client-legacy.xlsx.enc");
        task.setSourceConfig(sourceConfig);
        task.setAddaxJobPath("/tmp/legacy-job.json");

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(taskRepository.save(task)).thenReturn(task);
        when(executionMapper.toDto(any(IngestionExecution.class))).thenReturn(new IngestionExecutionDTO());
        when(fileUploadService.verifyManagedUpload(eq("file-legacy"), eq(fileHash), any())).thenReturn(
            new FileUploadService.ManagedUpload(
                "file-legacy",
                "/srv/addax/uploads/file-legacy.xlsx.enc",
                "/opt/addax/jobs/uploads/file-legacy.xlsx.enc",
                fileHash
            )
        );
        when(airflowAdapter.isEnabled()).thenReturn(true);
        when(addaxJobService.createJobFromTask(any(IngestionTask.class), any(), any(), any(), any())).thenReturn(
            new AddaxJobService.AddaxJobResult("legacy-txt-job.json", "/tmp/legacy-txt-job.json", Map.of())
        );
        when(addaxJobService.splitJobIntoPerTableFiles(anyString())).thenReturn(List.of());
        when(addaxJobService.toContainerJobPath(anyString())).thenReturn("/opt/addax/job.json");
        when(airflowDagService.createExecutionDag(any(IngestionTask.class), anyList())).thenReturn("legacy-txt-dag");
        when(airflowAdapter.triggerIfRequested(any(), anyMap(), eq(true), anyString())).thenReturn(
            Map.of("status", "triggered", "dagRunId", "run-001")
        );

        IngestionExecutionDTO result = ingestionTaskService.execute(taskId);
        assertThat(result).isNotNull();

        org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);

        verify(fileUploadService).verifyManagedUpload(eq("file-legacy"), eq(fileHash), any());
        verify(addaxJobService).createJobFromTask(any(IngestionTask.class), any(), any(), any(), any());
        verify(targetTableProvisioner, never()).ensureTargetTables(any(), any(), any());
    }

    @Test
    void validateAsyncExecutionRequest_shouldRejectWhenLatestExecutionStillRunning() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");

        task.setSyncConfig(objectMapper.createObjectNode().set("governance",
            objectMapper.createObjectNode().put("maxConcurrentRuns", 1).put("rejectPolicy", "REJECT")));
        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(executionRepository.countByTaskIdAndStatusesIgnoreCase(taskId,
            List.of("running", "preparing", "queued", "cancel_requested"))).thenReturn(1L);

        assertThatThrownBy(() -> ingestionTaskService.validateAsyncExecutionRequest(taskId))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("任务并发已达上限(1)");
        verify(taskRepository).findByIdForUpdate(taskId);
    }

    @Test
    void pendingSecretMigrationShouldBlockManualAsyncRetryAndAirflowCallbacks() {
        Long taskId = 81L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        IngestionExecution failed = new IngestionExecution();
        failed.setId(82L);
        failed.setTask(task);
        failed.setStatus("failed");
        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(executionRepository.findById(82L)).thenReturn(Optional.of(failed));
        when(executionRepository.findFirstByTaskIdAndAirflowDagIdAndExecutionId(any(), anyString(), anyString()))
            .thenReturn(Optional.empty());
        doThrow(new IllegalStateException("INGESTION_TASK_SECRET_MIGRATION_PENDING"))
            .when(secretMigrationService).requireTaskReady(taskId);

        assertThatThrownBy(() -> ingestionTaskService.execute(taskId))
            .hasMessage("INGESTION_TASK_SECRET_MIGRATION_PENDING");
        assertThatThrownBy(() -> ingestionTaskService.validateAsyncExecutionRequest(taskId))
            .hasMessage("INGESTION_TASK_SECRET_MIGRATION_PENDING");
        assertThatThrownBy(() -> ingestionTaskService.validateAsyncRetryRequest(taskId, 82L, "FAILED_ONLY"))
            .hasMessage("INGESTION_TASK_SECRET_MIGRATION_PENDING");
        assertThatThrownBy(() -> ingestionTaskService.executeInternalApiForRevision(
            taskId,
            "batch-81",
            "SCHEDULED",
            null,
            null,
            null,
            12L,
            "checksum-r12",
            "api-task-r12",
            "scheduled__api-r12"
        )).hasMessage("INGESTION_TASK_SECRET_MIGRATION_PENDING");
        assertThatThrownBy(() -> ingestionTaskService.submitScheduledExecution(
            taskId, null, null, null, null, null,
            12L,
            "checksum-r12",
            "db-task-r12",
            "scheduled__db-r12"
        )).hasMessage("INGESTION_TASK_SECRET_MIGRATION_PENDING");

        verify(classificationSealGuard, never()).requireProductionSeal(any());
        verify(executionRepository, never()).save(any());
        verify(executionRepository, never()).saveAndFlush(any());
    }

    @Test
    void validateAsyncExecutionRequest_shouldRejectDraftBeforeSealValidation() {
        Long taskId = 1L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));

        assertThatThrownBy(() -> ingestionTaskService.validateAsyncExecutionRequest(taskId))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("draft");

        verifyNoInteractions(classificationSealGuard);
        verify(executionRepository, never()).findFirstByTaskIdOrderByCreatedAtDesc(taskId);
    }

    @Test
    void validateAsyncRetryRequest_shouldRejectUnsupportedRetryMode() {
        Long taskId = 1L;
        Long executionId = 9L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);

        IngestionExecution execution = new IngestionExecution();
        execution.setId(executionId);
        execution.setTask(task);
        execution.setStatus("failed");

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));

        assertThatThrownBy(() -> ingestionTaskService.validateAsyncRetryRequest(taskId, executionId, "BAD_MODE"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Unsupported retry mode");
    }

    @Test
    void validateAsyncRetryRequest_shouldRejectDraftBeforeQueueing() {
        Long taskId = 1L;
        Long executionId = 9L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        IngestionExecution execution = new IngestionExecution();
        execution.setId(executionId);
        execution.setTask(task);
        execution.setStatus("failed");

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));

        assertThatThrownBy(() -> ingestionTaskService.validateAsyncRetryRequest(taskId, executionId, "FAILED_ONLY"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("draft");

        verifyNoInteractions(classificationSealGuard);
    }

    @Test
    void validateAsyncRetryRequest_shouldRejectInvalidSealBeforeQueueing() {
        Long taskId = 1L;
        Long executionId = 9L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        IngestionExecution execution = new IngestionExecution();
        execution.setId(executionId);
        execution.setTask(task);
        execution.setStatus("failed");

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        doThrow(new IllegalStateException("CLASSIFICATION_SEAL_REQUIRED"))
            .when(classificationSealGuard)
            .requireProductionSeal(task);

        assertThatThrownBy(() -> ingestionTaskService.validateAsyncRetryRequest(taskId, executionId, "FAILED_ONLY"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("CLASSIFICATION_SEAL_REQUIRED");

        verify(classificationSealGuard).requireProductionSeal(task);
    }

    @Test
    void validateAsyncRetryRequest_shouldRejectSuccessfulExecutionForFailedOnly() {
        Long taskId = 1L;
        Long executionId = 9L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        IngestionExecution execution = new IngestionExecution();
        execution.setId(executionId);
        execution.setTask(task);
        execution.setStatus("success");

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));

        assertThatThrownBy(() -> ingestionTaskService.validateAsyncRetryRequest(taskId, executionId, "FAILED_ONLY"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("仅失败执行");

        verify(executionRepository, never()).findFirstByTaskIdOrderByCreatedAtDesc(taskId);
    }

    @Test
    void retryExecution_shouldGateBeforeSuccessAuditAndExecution() {
        Long taskId = 1L;
        Long executionId = 9L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("draft");
        IngestionExecution execution = new IngestionExecution();
        execution.setId(executionId);
        execution.setTask(task);
        execution.setStatus("failed");

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));

        assertThatThrownBy(() -> ingestionTaskService.retryExecution(taskId, executionId, "FAILED_ONLY"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("draft");

        verify(auditService, never()).auditAction(
            eq("INGESTION_TASK_RETRY"),
            eq(AuditStage.SUCCESS),
            anyString(),
            anyMap()
        );
        verify(executionRepository, never()).save(any(IngestionExecution.class));
        verify(taskRepository, never()).save(any(IngestionTask.class));
    }

    @Test
    void retryExecution_shouldPersistParentLineageBeforeDispatch() {
        Long taskId = 1L;
        Long executionId = 9L;
        IngestionTask task = createTestTaskEntity();
        task.setId(taskId);
        task.setStatus("active");
        IngestionExecution failed = new IngestionExecution();
        failed.setId(executionId);
        failed.setTask(task);
        failed.setStatus("failed");
        failed.setTaskRevisionId(101L);
        failed.setRetryCount(1);
        failed.setMaxRetries(3);

        when(taskRepository.findById(taskId)).thenReturn(Optional.of(task));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(failed));
        enableVersionedContracts(task, 101L);

        ingestionTaskService.retryExecution(taskId, executionId, "FAILED_ONLY");

        ArgumentCaptor<IngestionExecution> child = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository).saveAndFlush(child.capture());
        assertThat(child.getValue().getParentExecutionId()).isEqualTo(executionId);
        assertThat(child.getValue().getRetryCount()).isEqualTo(2);
        assertThat(child.getValue().getMaxRetries()).isEqualTo(3);
    }

    @Test
    void failedApiRetryRejectsRevisionDriftBeforeCreatingAnotherExecution() {
        IngestionTask task = createTestTaskEntity();
        task.setId(1L);
        task.setStatus("active");
        task.setSourceType("api");
        IngestionExecution parent = new IngestionExecution();
        parent.setId(9L);
        parent.setTask(task);
        parent.setTaskRevisionId(101L);
        parent.setStatus("failed");
        parent.setRuntimeControlSnapshot(objectMapper.createObjectNode().put("apiReplayKey", "read-only"));
        when(taskRepository.findById(1L)).thenReturn(Optional.of(task));
        when(executionRepository.findById(9L)).thenReturn(Optional.of(parent));
        enableVersionedContracts(task, 202L);

        assertThatThrownBy(() -> ingestionTaskService.retryExecution(1L, 9L, "FAILED_ONLY"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("INGESTION_RETRY_REVISION_CHANGED");

        verify(executionRepository, never()).saveAndFlush(any());
        verifyNoInteractions(apiIngestionExecutor);
    }

    @Test
    void failedOnlyRejectsAnUnprovenApiAttemptBeforeCreatingAChild() {
        IngestionTask task = createTestTaskEntity();
        task.setSourceType("api");
        task.setId(1L);
        var parent = new IngestionExecution();
        parent.setTask(task);
        parent.setStatus("failed");
        when(taskRepository.findById(1L)).thenReturn(Optional.of(task));
        when(executionRepository.findById(9L)).thenReturn(Optional.of(parent));

        assertThatThrownBy(() -> ingestionTaskService.retryExecution(1L, 9L, "FAILED_ONLY"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("整批重跑");
        verify(executionRepository, never()).saveAndFlush(any());
        verifyNoInteractions(apiIngestionExecutor);
    }

    @Test
    void explicitFullRerunMayBindTheCurrentRevisionAfterTheParentRevisionChanges() {
        IngestionTask task = createTestTaskEntity();
        task.setId(1L);
        task.setStatus("active");
        task.setSourceType("api");
        IngestionExecution parent = new IngestionExecution();
        parent.setId(9L);
        parent.setTask(task);
        parent.setTaskRevisionId(101L);
        parent.setStatus("failed");
        when(taskRepository.findById(1L)).thenReturn(Optional.of(task));
        when(executionRepository.findById(9L)).thenReturn(Optional.of(parent));
        ingestionTaskService.setAccessContractService(accessContractService);
        doAnswer(call -> {
            call.<IngestionExecution>getArgument(0).setTaskRevisionId(202L);
            return null;
        }).when(accessContractService).bindActiveRevision(any(), eq(task));

        ingestionTaskService.retryExecution(1L, 9L, "FULL_RERUN");

        ArgumentCaptor<IngestionExecution> child = ArgumentCaptor.forClass(IngestionExecution.class);
        verify(executionRepository).saveAndFlush(child.capture());
        assertThat(child.getValue().getTaskRevisionId()).isEqualTo(202L);
        assertThat(child.getValue().getParentExecutionId()).isEqualTo(9L);
        assertThat(child.getValue().getTriggerMode()).isEqualTo("FULL_RERUN");
        verifyNoInteractions(apiIngestionExecutor);
    }

    @Test
    void replayingAnAcceptedRetryDoesNotCompareItAgainstALaterActiveRevision() {
        IngestionTask task = createTestTaskEntity();
        task.setId(1L);
        IngestionExecution parent = new IngestionExecution();
        parent.setId(9L);
        parent.setTask(task);
        parent.setTaskRevisionId(101L);
        parent.setStatus("failed");
        IngestionExecution child = new IngestionExecution();
        child.setId(10L);
        child.setTaskRevisionId(101L);
        child.setTriggerMode("FAILED_ONLY");
        IngestionExecutionDTO dto = new IngestionExecutionDTO();
        dto.setId(10L);
        when(taskRepository.findById(1L)).thenReturn(Optional.of(task));
        when(executionRepository.findById(9L)).thenReturn(Optional.of(parent));
        when(executionRepository.findFirstByParentExecutionId(9L)).thenReturn(Optional.of(child));
        when(executionMapper.toDto(child)).thenReturn(dto);

        assertThat(ingestionTaskService.retryExecution(1L, 9L, "FAILED_ONLY").getId()).isEqualTo(10L);
        verifyNoInteractions(accessContractService, apiIngestionExecutor);
    }

    @Test
    void pausingScheduleKeepsThePublishedDagAndRepeatedPauseIsIdempotent() {
        IngestionTask task = createTestTaskEntity();
        task.setId(1L);
        task.setStatus("active");
        task.setAirflowDagId("sealed-task-1");
        when(taskRepository.findById(1L)).thenReturn(Optional.of(task));

        ingestionTaskService.setSchedulePaused(1L, true);
        ingestionTaskService.setSchedulePaused(1L, true);

        assertThat(task.getStatus()).isEqualTo("paused");
        verify(airflowDagService).setDagPausedStrict("sealed-task-1", true);
        verify(airflowDagService, never()).deleteDagForTask(any());
        verify(taskRepository).save(task);
    }

    @Test
    void resumingScheduleUnpausesItsExistingVersionWithoutRewritingIt(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        IngestionTask task = createTestTaskEntity();
        task.setId(1L);
        task.setStatus("paused");
        task.setAirflowDagId("sealed-task-1");
        when(taskRepository.findById(1L)).thenReturn(Optional.of(task));
        var revision = enableVersionedContracts(task, 101L);
        revision.setRuntimeDispatchVersion(1);
        var published = root.resolve("sealed-task-1.py");
        java.nio.file.Files.writeString(published, "immutable submission");
        revision.setPublishedDagPath(published.toString());

        ingestionTaskService.setSchedulePaused(1L, false);

        assertThat(task.getStatus()).isEqualTo("active");
        assertThat(java.nio.file.Files.readString(published)).isEqualTo("immutable submission");
        verify(airflowDagService).setDagPausedStrict("sealed-task-1", false);
        verify(airflowDagService, never()).createExecutionDag(any(), anyList());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1})
    void oldOrMissingScheduleRequiresReadmission(int version, @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        IngestionTask task = createTestTaskEntity();
        task.setId(1L);
        task.setStatus("paused");
        task.setAirflowDagId("sealed-task-1");
        when(taskRepository.findById(1L)).thenReturn(Optional.of(task));
        var revision = enableVersionedContracts(task, 101L);
        revision.setRuntimeDispatchVersion(version);
        var published = root.resolve("sealed-task-1.py");
        if (version == 0) java.nio.file.Files.writeString(published, "legacy writer");
        revision.setPublishedDagPath(published.toString());

        assertThatThrownBy(() -> ingestionTaskService.setSchedulePaused(1L, false))
            .hasMessageContaining("INGESTION_SCHEDULE_READMISSION_REQUIRED");
        assertThat(task.getStatus()).isEqualTo("paused");
        verify(airflowDagService, never()).setDagPausedStrict(anyString(), anyBoolean());
        verify(taskRepository, never()).save(any());
    }

    @Test
    void failedPauseDoesNotPublishAPausedTaskState() {
        IngestionTask task = createTestTaskEntity();
        task.setId(1L);
        task.setStatus("active");
        task.setAirflowDagId("sealed-task-1");
        when(taskRepository.findById(1L)).thenReturn(Optional.of(task));
        doThrow(new IllegalStateException("airflow unavailable")).when(airflowDagService).setDagPausedStrict("sealed-task-1", true);

        assertThatThrownBy(() -> ingestionTaskService.setSchedulePaused(1L, true)).hasMessage("airflow unavailable");
        assertThat(task.getStatus()).isEqualTo("active");
        verify(taskRepository, never()).save(any());
    }

    private com.yuzhi.dts.ingestion.domain.IngestionTaskRevision enableVersionedContracts(IngestionTask task, long revisionId) {
        org.springframework.test.util.ReflectionTestUtils.setField(ingestionTaskService, "accessContractService", accessContractService);
        var revision = new com.yuzhi.dts.ingestion.domain.IngestionTaskRevision();
        revision.setId(revisionId);
        when(accessContractService.requireActiveRevision(task)).thenReturn(revision);
        lenient().doAnswer(call -> {
            IngestionExecution execution = call.getArgument(0);
            execution.setTaskRevisionId(revisionId);
            return revision;
        }).when(accessContractService).bindActiveRevision(any(), eq(task));
        return revision;
    }

    // Helper methods
    private IngestionTaskDTO createTestTaskDTO() {
        IngestionTaskDTO dto = new IngestionTaskDTO();
        dto.setName("test-task");
        dto.setSourceType("mysqlreader");
        dto.setSourceDataSourceId(TEST_SOURCE_ID);
        dto.setDestinationType("postgresqlwriter");
        dto.setSyncMode("full_refresh");

        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("host", "localhost");
        dto.setSourceConfig(sourceConfig);

        return dto;
    }

    private ObjectNode createValidClassificationSeal() {
        ObjectNode seal = objectMapper.createObjectNode();
        seal.put("sealId", "seal-test-001");
        seal.put("subjectType", "ASSET");
        seal.put("subjectKey", "data-source:" + TEST_SOURCE_ID);
        seal.put("effectiveLevel", "INTERNAL");
        seal.put("snapshotVersion", 1L);
        seal.put("checksum", "0123456789abcdef0123456789abcdef");
        seal.put("sealedAt", "2026-07-28T00:00:00Z");
        return seal;
    }

    private IngestionTaskRevision revision(
        Long revisionId,
        IngestionTask task,
        String state,
        java.nio.file.Path stagedPath,
        java.nio.file.Path publishedPath,
        String previousDagId
    ) {
        IngestionTaskRevision revision = new IngestionTaskRevision();
        revision.setId(revisionId);
        revision.setTask(task);
        revision.setRevisionNumber(revisionId.intValue());
        revision.setState(state);
        revision.setEffectiveConfigChecksum("checksum-r" + revisionId);
        revision.setStagedDagPath(stagedPath.toString());
        revision.setPublishedDagPath(publishedPath.toString());
        revision.setPreviousAirflowDagId(previousDagId);
        return revision;
    }

    private IngestionTask createTestTaskEntity() {
        IngestionTask task = new IngestionTask();
        task.setName("test-task");
        task.setSourceType("mysqlreader");
        task.setSourceDataSourceId(TEST_SOURCE_ID);
        task.setCreatedBy("tester");
        task.setLastModifiedBy("tester");
        task.setDestinationType("postgresqlwriter");
        task.setSyncMode("full_refresh");
        task.setStatus("draft");
        task.setAirflowEnabled(true);

        ObjectNode sourceConfig = objectMapper.createObjectNode();
        sourceConfig.put("host", "localhost");
        task.setSourceConfig(sourceConfig);

        return task;
    }
}
