package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.dto.ColumnInfo;
import com.yuzhi.dts.ingestion.service.etl.AddaxJobService;
import com.yuzhi.dts.ingestion.service.etl.AirflowAdapter;
import com.yuzhi.dts.ingestion.service.etl.AirflowClient;
import com.yuzhi.dts.ingestion.service.etl.AirflowDagService;
import com.yuzhi.dts.ingestion.service.etl.CsvParseService;
import com.yuzhi.dts.ingestion.service.etl.DagPreheatService;
import com.yuzhi.dts.ingestion.service.etl.ExcelParseService;
import com.yuzhi.dts.ingestion.service.etl.FileExecutionSourceService;
import com.yuzhi.dts.ingestion.service.etl.FileUploadService;
import com.yuzhi.dts.ingestion.service.etl.IncrementalSyncService;
import com.yuzhi.dts.ingestion.service.etl.IngestionRetryService;
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
import com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter;
import com.yuzhi.dts.ingestion.service.etl.ResLandingService;
import com.yuzhi.dts.ingestion.service.etl.TargetTableProvisioner;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorRegistry;
import com.yuzhi.dts.ingestion.service.etl.mq.KafkaIngestionService;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import com.yuzhi.dts.ingestion.service.mapper.IngestionExecutionMapper;
import com.yuzhi.dts.ingestion.service.mapper.IngestionTaskMapper;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class DirectStructuredFileExecutionTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private IngestionTaskRepository taskRepository;
    private IngestionExecutionRepository executionRepository;
    private AddaxJobService addaxJobService;
    private AirflowAdapter airflowAdapter;
    private FileUploadService fileUploadService;
    private ManagedOdsTableWriter odsTableWriter;
    private KafkaIngestionService kafkaIngestionService;
    private IngestionTaskService service;

    @BeforeEach
    void setUp() {
        taskRepository = mock(IngestionTaskRepository.class);
        executionRepository = mock(IngestionExecutionRepository.class);
        addaxJobService = mock(AddaxJobService.class);
        airflowAdapter = mock(AirflowAdapter.class);
        fileUploadService = mock(FileUploadService.class);
        odsTableWriter = mock(ManagedOdsTableWriter.class);
        kafkaIngestionService = mock(KafkaIngestionService.class);

        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Executor directExecutor = Runnable::run;

        IngestionClassificationSealGuard sealGuard = mock(IngestionClassificationSealGuard.class);
        IngestionExecutionMapper executionMapper = mock(IngestionExecutionMapper.class);
        when(executionMapper.toDto(any())).thenAnswer(inv -> {
            IngestionExecution exec = inv.getArgument(0);
            var dto = new com.yuzhi.dts.ingestion.service.dto.IngestionExecutionDTO();
            dto.setId(exec.getId());
            dto.setStatus(exec.getStatus());
            return dto;
        });

        service = new IngestionTaskService(
            taskRepository,
            mock(IngestionTaskRevisionRepository.class),
            executionRepository,
            mock(IngestionTaskMapper.class),
            executionMapper,
            addaxJobService,
            airflowAdapter,
            mock(AirflowClient.class),
            mock(AirflowDagService.class),
            mock(IngestionSourceResolver.class),
            mock(TargetTableProvisioner.class),
            mock(IncrementalSyncService.class),
            mock(AuditService.class),
            mock(IngestionTaskChangeLogService.class),
            mock(ExcelParseService.class),
            fileUploadService,
            mock(CsvParseService.class),
            mock(IngestionRetryService.class),
            mock(DagPreheatService.class),
            mock(PlatformInfraClient.class),
            mock(SourceConnectorRegistry.class),
            mock(ApiIngestionExecutor.class),
            sealGuard,
            mock(EntityManager.class),
            txManager,
            directExecutor
        );
        service.setOdsTableWriter(odsTableWriter);
        service.setKafkaIngestionService(kafkaIngestionService);

        IngestionResourceAdmission admission = mock(IngestionResourceAdmission.class);
        when(admission.submit(any(), any())).thenReturn(true);
        when(admission.dispatch(any())).thenReturn(true);
        ReflectionTestUtils.setField(service, "resourceAdmission", admission);
        ReflectionTestUtils.setField(
            service,
            "fileExecutionSources",
            new FileExecutionSourceService(executionRepository, mock(IngestionAccessContractService.class), objectMapper)
        );
        when(odsTableWriter.sanitizeColumnName(any(), anyInt(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(odsTableWriter.resolveSafeColumnSqlType(any(), any(), anyInt())).thenAnswer(inv -> {
            String t = inv.getArgument(0);
            if ("JSONB".equalsIgnoreCase(t)) return "JSONB";
            if ("LONG".equalsIgnoreCase(t) || "BIGINT".equalsIgnoreCase(t)) return "BIGINT";
            return "TEXT";
        });
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void resRetryRequiresTheLatestFailureAndRecordsItsParentOnlyOnce() {
        var landing = mock(ResLandingService.class);
        var contract = mock(IngestionAccessContractService.class);
        ReflectionTestUtils.setField(service, "resLandingService", landing);
        ReflectionTestUtils.setField(service, "accessContractService", contract);
        var task = new IngestionTask();
        task.setId(505L);
        task.setName("RES batch");
        task.setStatus("active");
        task.setSourceType("txtfilereader");
        task.setSyncMode("full_refresh");
        task.setAirflowEnabled(false);
        task.setSourceConfig(objectMapper.createObjectNode().put("_fileId", "file-res").put("_fileType", "res"));
        var parent = new IngestionExecution();
        parent.setTask(task);
        parent.setStatus("failed");
        parent.setId(905L);
        parent.setTaskRevisionId(14L);
        var revision = new com.yuzhi.dts.ingestion.domain.IngestionTaskRevision();
        revision.setId(14L);
        when(contract.requireActiveRevision(task)).thenReturn(revision);
        when(taskRepository.findById(505L)).thenReturn(Optional.of(task));
        when(taskRepository.findByIdForUpdate(505L)).thenReturn(Optional.of(task));
        when(executionRepository.findById(905L)).thenReturn(Optional.of(parent));
        when(executionRepository.findFirstByTaskIdOrderByCreatedAtDesc(505L)).thenReturn(Optional.of(parent));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.execute(505L)).hasMessageContaining("已有执行记录");
        when(executionRepository.existsLaterAttempt(505L, 905L)).thenReturn(true, false);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.retryExecution(505L, 905L, "FAILED_ONLY"))
            .hasMessageContaining("最近一次失败执行");
        when(executionRepository.saveAndFlush(any())).thenAnswer(inv -> {
            IngestionExecution child = inv.getArgument(0);
            child.setId(906L);
            assertThat(child.getParentExecutionId()).isEqualTo(905L);
            when(executionRepository.findFirstByParentExecutionId(905L)).thenReturn(Optional.of(child));
            return child;
        });
        TransactionSynchronizationManager.initSynchronization();
        assertThat(service.retryExecution(505L, 905L, "FAILED_ONLY").getId()).isEqualTo(906L);
        assertThat(service.retryExecution(505L, 905L, "FAILED_ONLY").getId()).isEqualTo(906L);
        verify(landing).prepareRetry(task, 905L);
        verify(executionRepository).saveAndFlush(any());
    }

    @Test
    void resReconciliationRestoresExecutionAndTaskWithoutStartingAnotherWrite() {
        var landing = mock(ResLandingService.class);
        ReflectionTestUtils.setField(service, "resLandingService", landing);
        var task = new IngestionTask();
        task.setId(506L);
        task.setSourceConfig(objectMapper.createObjectNode().put("_fileType", "res"));
        var failed = new IngestionExecution();
        failed.setId(907L);
        failed.setTask(task);
        failed.setStatus("failed");
        failed.setErrorMessage("commit result unknown");
        when(taskRepository.findByIdForUpdate(506L)).thenReturn(Optional.of(task));
        when(taskRepository.findById(506L)).thenReturn(Optional.of(task));
        when(executionRepository.findByIdForUpdate(907L)).thenReturn(Optional.of(failed));
        when(landing.reconcile(task, 907L, true)).thenReturn(new ResLandingService.CheckResult("VERIFIED", 6001));
        assertThat(service.reconcileRes(506L, 907L).state()).isEqualTo("VERIFIED");
        assertThat(failed.getStatus()).isEqualTo("success");
        assertThat(failed.getRowsWritten()).isEqualTo(6001L);
        assertThat(failed.getErrorMessage()).isNull();
        assertThat(task.getLastExecutionStatus()).isEqualTo("success");
        verify(landing, never()).execute(any(), eq(907L));
    }

    @Test
    void resUsesOnlyTheDedicatedWriterAndConfirmsPhysicalLinesAfterSuccess() {
        var landing = mock(ResLandingService.class);
        ReflectionTestUtils.setField(service, "resLandingService", landing);
        var task = new IngestionTask();
        task.setId(504L);
        task.setName("RES test");
        task.setStatus("active");
        task.setSourceType("txtfilereader");
        task.setSyncMode("full_refresh");
        task.setAirflowEnabled(false);
        task.setSourceConfig(objectMapper.createObjectNode().put("_fileId", "file-res").put("_fileType", "res"));
        when(taskRepository.findById(504L)).thenReturn(Optional.of(task));
        when(taskRepository.findByIdForUpdate(504L)).thenReturn(Optional.of(task));
        when(executionRepository.save(any())).thenAnswer(inv -> {
            IngestionExecution execution = inv.getArgument(0);
            execution.setId(904L);
            when(executionRepository.findById(904L)).thenReturn(Optional.of(execution));
            when(executionRepository.findByIdForUpdate(904L)).thenReturn(Optional.of(execution));
            return execution;
        });
        when(executionRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(landing.execute(any(), eq(904L))).thenReturn(6001);
        TransactionSynchronizationManager.initSynchronization();
        service.execute(504L);
        var callbacks = List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        TransactionSynchronizationManager.clearSynchronization();
        var execution = executionRepository.findById(904L).orElseThrow();
        assertThat(execution.getFileSourceSnapshot().path("positionVerified").asBoolean()).isFalse();
        callbacks.forEach(TransactionSynchronization::afterCommit);
        verify(landing).execute(any(), eq(904L));
        verifyNoInteractions(addaxJobService, airflowAdapter, odsTableWriter);
        assertThat(execution.getStatus()).isEqualTo("success");
        assertThat(execution.getRowsWritten()).isEqualTo(6001L);
        assertThat(execution.getFileSourceSnapshot().path("rowNumberKind").asText()).isEqualTo("RES_PHYSICAL_LINE");
        assertThat(execution.getFileSourceSnapshot().path("positionVerified").asBoolean()).isTrue();
    }

    @Test
    void jsonFileTaskRoutesDirectlyToManagedOdsWriterWithoutAddaxOrAirflow() throws Exception {
        UUID targetDsId = UUID.randomUUID();
        IngestionTask task = new IngestionTask();
        task.setId(501L);
        task.setName("json-events-task");
        task.setStatus("active");
        task.setSourceType("jsonfilereader");
        task.setSyncMode("full_refresh");
        task.setAirflowEnabled(false);

        ObjectNode srcCfg = objectMapper.createObjectNode();
        srcCfg.put("_fileId", "file-json-1");
        srcCfg.put("_fileType", "json");
        srcCfg.put("_originalName", "events.ndjson");
        ObjectNode landing = srcCfg.putObject("_fileLanding");
        landing.put("targetTable", "public.ods_json_events");
        landing.put("loadMode", "replace");
        landing.put("landingMode", "create_new");
        task.setSourceConfig(srcCfg);
        task.setDestinationConfig(objectMapper.createObjectNode().put("targetDataSourceId", targetDsId.toString()));

        when(taskRepository.findById(501L)).thenReturn(Optional.of(task));
        when(taskRepository.findByIdForUpdate(501L)).thenReturn(Optional.of(task));
        when(executionRepository.save(any())).thenAnswer(inv -> {
            IngestionExecution ex = inv.getArgument(0);
            if (ex.getId() == null) {
                ex.setId(901L);
            }
            when(executionRepository.findById(901L)).thenReturn(Optional.of(ex));
            when(executionRepository.findByIdForUpdate(901L)).thenReturn(Optional.of(ex));
            return ex;
        });
        when(executionRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(executionRepository.existsLaterAttempt(501L, 901L)).thenReturn(false);

        when(fileUploadService.parseAllRowsById("file-json-1", null, null, null, null)).thenReturn(
            new FileUploadService.ParsedFileRows(
                "file-json-1",
                "events.ndjson",
                "json",
                "hash-json-1",
                List.of(
                    new ColumnInfo("event_id", "LONG", 100, "event_id"),
                    new ColumnInfo("meta", "JSONB", 100, "meta")
                ),
                List.of(
                    List.of("10", "{\"env\":\"prod\"}"),
                    List.of("11", "{\"env\":\"stage\"}")
                ),
                0,
                null,
                List.of(),
                null
            )
        );
        when(odsTableWriter.writeRows(eq(targetDsId), eq("public.ods_json_events"), anyList(), anyList(), eq(false), anyMap(), anyList(), any()))
            .thenReturn(2L);

        TransactionSynchronizationManager.initSynchronization();
        service.execute(501L);
        List<TransactionSynchronization> syncs = List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        TransactionSynchronizationManager.clearSynchronization();
        syncs.forEach(TransactionSynchronization::afterCommit);

        verifyNoInteractions(addaxJobService);
        verifyNoInteractions(airflowAdapter);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ManagedOdsTableWriter.ColumnDef>> colsCaptor = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> deleteCaptor = ArgumentCaptor.forClass(Map.class);
        verify(odsTableWriter).writeRows(
            eq(targetDsId),
            eq("public.ods_json_events"),
            colsCaptor.capture(),
            anyList(),
            eq(false),
            deleteCaptor.capture(),
            anyList(),
            eq(ManagedOdsTableWriter.ConflictMode.NONE)
        );
        assertThat(colsCaptor.getValue())
            .extracting(ManagedOdsTableWriter.ColumnDef::name, ManagedOdsTableWriter.ColumnDef::sqlType)
            .contains(
                org.assertj.core.groups.Tuple.tuple("event_id", "BIGINT"),
                org.assertj.core.groups.Tuple.tuple("meta", "JSONB")
            );
        assertThat(deleteCaptor.getValue()).containsEntry("_dts_task_id", "501");

        IngestionExecution finished = executionRepository.findById(901L).orElseThrow();
        assertThat(finished.getStatus()).isEqualTo("success");
        assertThat(finished.getRowsRead()).isEqualTo(2L);
        assertThat(finished.getRowsWritten()).isEqualTo(2L);
        assertThat(finished.getRowsFailed()).isEqualTo(0L);
        assertThat(finished.getStartTime()).isNotNull();
        assertThat(finished.getEndTime()).isNotNull();
        assertThat(finished.getErrorMessage()).isNull();
    }

    @Test
    void logFileTaskForwardsTemplateRegexAndUsesFileHashDedupOnAppend() throws Exception {
        IngestionTask task = new IngestionTask();
        task.setId(502L);
        task.setName("app-log-append");
        task.setStatus("active");
        task.setSourceType("logfilereader");
        task.setSyncMode("full_refresh");
        task.setAirflowEnabled(true);

        ObjectNode srcCfg = objectMapper.createObjectNode();
        srcCfg.put("_fileId", "file-log-2");
        srcCfg.put("_fileType", "log");
        srcCfg.put("_originalName", "app.log");
        srcCfg.put("_logTemplate", "CUSTOM_REGEX");
        srcCfg.put("_logRegex", "^(?<level>\\w+)\\s+(?<msg>.*)$");
        ObjectNode landing = srcCfg.putObject("_fileLanding");
        landing.put("targetTable", "public.ods_app_log");
        landing.put("loadMode", "append");
        task.setSourceConfig(srcCfg);

        when(taskRepository.findById(502L)).thenReturn(Optional.of(task));
        when(taskRepository.findByIdForUpdate(502L)).thenReturn(Optional.of(task));
        when(executionRepository.save(any())).thenAnswer(inv -> {
            IngestionExecution ex = inv.getArgument(0);
            if (ex.getId() == null) ex.setId(902L);
            when(executionRepository.findById(902L)).thenReturn(Optional.of(ex));
            when(executionRepository.findByIdForUpdate(902L)).thenReturn(Optional.of(ex));
            return ex;
        });
        when(executionRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(executionRepository.existsLaterAttempt(502L, 902L)).thenReturn(false);

        when(fileUploadService.parseAllRowsById("file-log-2", null, null, "CUSTOM_REGEX", "^(?<level>\\w+)\\s+(?<msg>.*)$"))
            .thenReturn(new FileUploadService.ParsedFileRows(
                "file-log-2",
                "app.log",
                "log",
                "sha256-log-hash",
                List.of(new ColumnInfo("level", "STRING", 100, "level"), new ColumnInfo("msg", "STRING", 100, "msg")),
                List.of(List.of("INFO", "started")),
                1,
                "1 行未匹配模板",
                List.of(2),
                "CUSTOM_REGEX"
            ));
        when(odsTableWriter.writeRows(any(), eq("public.ods_app_log"), anyList(), anyList(), eq(false), anyMap(), anyList(), any()))
            .thenReturn(1L);

        TransactionSynchronizationManager.initSynchronization();
        service.execute(502L);
        List<TransactionSynchronization> syncs = List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        TransactionSynchronizationManager.clearSynchronization();
        syncs.forEach(TransactionSynchronization::afterCommit);

        verifyNoInteractions(addaxJobService);
        verifyNoInteractions(airflowAdapter);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> deleteCaptor = ArgumentCaptor.forClass(Map.class);
        verify(odsTableWriter).writeRows(
            any(),
            eq("public.ods_app_log"),
            anyList(),
            anyList(),
            eq(false),
            deleteCaptor.capture(),
            anyList(),
            eq(ManagedOdsTableWriter.ConflictMode.NONE)
        );
        assertThat(deleteCaptor.getValue())
            .containsEntry("_dts_file_hash", "sha256-log-hash")
            .containsEntry("_dts_task_id", "502");

        IngestionExecution finished = executionRepository.findById(902L).orElseThrow();
        assertThat(finished.getStatus()).isEqualTo("success");
        assertThat(finished.getRowsRead()).isEqualTo(1L);
        assertThat(finished.getRowsWritten()).isEqualTo(1L);
        assertThat(finished.getRowsFailed()).isEqualTo(1L);
    }

    @Test
    void directFileFailureRecordsFailedExecutionStatusAndErrorMessage() throws Exception {
        IngestionTask task = new IngestionTask();
        task.setId(503L);
        task.setName("broken-json");
        task.setStatus("active");
        task.setSourceType("json");
        task.setSyncMode("full_refresh");
        task.setAirflowEnabled(false);

        ObjectNode srcCfg = objectMapper.createObjectNode();
        srcCfg.put("_fileId", "missing-file");
        srcCfg.put("_fileType", "json");
        srcCfg.putObject("_fileLanding").put("targetTable", "public.ods_broken");
        task.setSourceConfig(srcCfg);

        when(taskRepository.findById(503L)).thenReturn(Optional.of(task));
        when(taskRepository.findByIdForUpdate(503L)).thenReturn(Optional.of(task));
        when(executionRepository.save(any())).thenAnswer(inv -> {
            IngestionExecution ex = inv.getArgument(0);
            if (ex.getId() == null) ex.setId(903L);
            when(executionRepository.findById(903L)).thenReturn(Optional.of(ex));
            when(executionRepository.findByIdForUpdate(903L)).thenReturn(Optional.of(ex));
            return ex;
        });
        when(executionRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(fileUploadService.parseAllRowsById("missing-file", null, null, null, null))
            .thenThrow(new IllegalArgumentException("解析 JSON 文件失败: 文件不存在"));

        TransactionSynchronizationManager.initSynchronization();
        service.execute(503L);
        List<TransactionSynchronization> syncs = List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        TransactionSynchronizationManager.clearSynchronization();
        syncs.forEach(TransactionSynchronization::afterCommit);

        verify(odsTableWriter, never()).writeRows(any(), any(), anyList(), anyList(), anyBoolean(), anyMap(), anyList(), any());
        IngestionExecution finished = executionRepository.findById(903L).orElseThrow();
        assertThat(finished.getStatus()).isEqualTo("failed");
        assertThat(finished.getErrorMessage()).contains("解析 JSON 文件失败");
        assertThat(finished.getEndTime()).isNotNull();
    }

    @Test
    void jsonFileTaskWithReplaceScopeWritesScopeColumnsAndDeletesOnlyMatchingScopeAndPeriod() throws Exception {
        UUID targetDsId = UUID.randomUUID();
        IngestionTask task = new IngestionTask();
        task.setId(504L);
        task.setName("json-scoped-task");
        task.setStatus("active");
        task.setSourceType("jsonfilereader");
        task.setSyncMode("full_refresh");
        task.setAirflowEnabled(false);

        ObjectNode srcCfg = objectMapper.createObjectNode();
        srcCfg.put("_fileId", "file-json-scope");
        srcCfg.put("_fileType", "json");
        srcCfg.put("_originalName", "sales_202604.json");
        ObjectNode landing = srcCfg.putObject("_fileLanding");
        landing.put("targetTable", "public.ods_sales_json");
        landing.put("loadMode", "replace_scope");
        landing.put("landingMode", "recreate_existing"); // replace_scope must never truncate whole table
        landing.put("scopeCode", "dept-east");
        landing.put("periodCode", "2026-04");
        task.setSourceConfig(srcCfg);
        task.setDestinationConfig(objectMapper.createObjectNode().put("targetDataSourceId", targetDsId.toString()));

        when(taskRepository.findById(504L)).thenReturn(Optional.of(task));
        when(taskRepository.findByIdForUpdate(504L)).thenReturn(Optional.of(task));
        when(executionRepository.save(any())).thenAnswer(inv -> {
            IngestionExecution ex = inv.getArgument(0);
            if (ex.getId() == null) ex.setId(904L);
            when(executionRepository.findById(904L)).thenReturn(Optional.of(ex));
            when(executionRepository.findByIdForUpdate(904L)).thenReturn(Optional.of(ex));
            return ex;
        });
        when(executionRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(executionRepository.existsLaterAttempt(504L, 904L)).thenReturn(false);

        when(fileUploadService.parseAllRowsById("file-json-scope", null, null, null, null)).thenReturn(
            new FileUploadService.ParsedFileRows(
                "file-json-scope",
                "sales_202604.json",
                "json",
                "hash-scope-1",
                List.of(new ColumnInfo("order_id", "STRING", 100, "order_id")),
                List.of(List.of("ORD-1")),
                0,
                null,
                List.of(),
                null
            )
        );
        when(odsTableWriter.writeRows(eq(targetDsId), eq("public.ods_sales_json"), anyList(), anyList(), eq(false), anyMap(), anyList(), any()))
            .thenReturn(1L);

        TransactionSynchronizationManager.initSynchronization();
        service.execute(504L);
        List<TransactionSynchronization> syncs = List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        TransactionSynchronizationManager.clearSynchronization();
        syncs.forEach(TransactionSynchronization::afterCommit);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ManagedOdsTableWriter.ColumnDef>> colsCaptor = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<List<Object>>> rowsCaptor = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> deleteCaptor = ArgumentCaptor.forClass(Map.class);
        verify(odsTableWriter).writeRows(
            eq(targetDsId),
            eq("public.ods_sales_json"),
            colsCaptor.capture(),
            rowsCaptor.capture(),
            eq(false),
            deleteCaptor.capture(),
            anyList(),
            eq(ManagedOdsTableWriter.ConflictMode.NONE)
        );
        assertThat(colsCaptor.getValue())
            .extracting(ManagedOdsTableWriter.ColumnDef::name)
            .contains("_dts_scope_code", "_dts_period_code");
        assertThat(rowsCaptor.getValue().get(0)).contains("dept-east", "2026-04");
        assertThat(deleteCaptor.getValue())
            .containsExactlyInAnyOrderEntriesOf(Map.of(
                "_dts_task_id", "504",
                "_dts_scope_code", "dept-east",
                "_dts_period_code", "2026-04"
            ));
        IngestionExecution finished = executionRepository.findById(904L).orElseThrow();
        assertThat(finished.getStatus()).isEqualTo("success");
        assertThat(finished.getRowsWritten()).isEqualTo(1L);
    }

    @Test
    void kafkaTaskStandardExecuteRunsMicroBatchAndPersistsSuccessMetrics() throws Exception {
        UUID sourceDsId = UUID.randomUUID();
        UUID targetDsId = UUID.randomUUID();
        IngestionTask task = new IngestionTask();
        task.setId(601L);
        task.setName("kafka-orders-stream");
        task.setStatus("active");
        task.setSourceType("kafka");
        task.setSourceDataSourceId(sourceDsId);
        task.setSyncMode("KAFKA_STREAM");
        task.setAirflowEnabled(false);

        ObjectNode srcCfg = objectMapper.createObjectNode();
        srcCfg.put("connectorType", "kafka");
        srcCfg.put("bootstrapServers", "kafka:9092");
        srcCfg.put("topic", "ods-orders");
        srcCfg.put("consumerGroup", "cg-orders");
        srcCfg.put("targetTable", "ods.mq_orders");
        srcCfg.put("dataFormat", "JSON");
        srcCfg.put("maxBatchSize", 100);
        srcCfg.putArray("primaryKeyColumns").add("order_id");
        task.setSourceConfig(srcCfg);
        task.setDestinationConfig(objectMapper.createObjectNode().put("targetDataSourceId", targetDsId.toString()));

        when(taskRepository.findById(601L)).thenReturn(Optional.of(task));
        when(taskRepository.findByIdForUpdate(601L)).thenReturn(Optional.of(task));
        when(executionRepository.save(any())).thenAnswer(inv -> {
            IngestionExecution ex = inv.getArgument(0);
            if (ex.getId() == null) ex.setId(961L);
            when(executionRepository.findById(961L)).thenReturn(Optional.of(ex));
            when(executionRepository.findByIdForUpdate(961L)).thenReturn(Optional.of(ex));
            return ex;
        });
        when(executionRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(executionRepository.existsLaterAttempt(601L, 961L)).thenReturn(false);

        when(kafkaIngestionService.pullBatch(any())).thenReturn(
            new KafkaIngestionService.KafkaPullResult(
                true,
                601L,
                "ods-orders",
                "ods.mq_orders",
                12L,
                11L,
                1,
                Map.of(0, 12L),
                45L,
                null,
                null
            )
        );

        TransactionSynchronizationManager.initSynchronization();
        service.execute(601L);
        List<TransactionSynchronization> syncs = List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        TransactionSynchronizationManager.clearSynchronization();
        syncs.forEach(TransactionSynchronization::afterCommit);

        verifyNoInteractions(addaxJobService);
        verifyNoInteractions(airflowAdapter);

        ArgumentCaptor<KafkaIngestionService.KafkaPullRequest> reqCaptor =
            ArgumentCaptor.forClass(KafkaIngestionService.KafkaPullRequest.class);
        verify(kafkaIngestionService).pullBatch(reqCaptor.capture());
        assertThat(reqCaptor.getValue().taskId()).isEqualTo(601L);
        assertThat(reqCaptor.getValue().targetTable()).isEqualTo("ods.mq_orders");
        assertThat(reqCaptor.getValue().targetDataSourceId()).isEqualTo(targetDsId);
        assertThat(reqCaptor.getValue().maxBatchSize()).isEqualTo(100);
        assertThat(reqCaptor.getValue().primaryKeyColumns()).containsExactly("order_id");
        assertThat(reqCaptor.getValue().connection().sourceDataSourceId()).isEqualTo(sourceDsId);
        assertThat(reqCaptor.getValue().connection().topic()).isEqualTo("ods-orders");

        IngestionExecution finished = executionRepository.findById(961L).orElseThrow();
        assertThat(finished.getStatus()).isEqualTo("success");
        assertThat(finished.getRowsRead()).isEqualTo(12L);
        assertThat(finished.getRowsWritten()).isEqualTo(11L);
        assertThat(finished.getRowsFailed()).isEqualTo(1L);
        assertThat(finished.getErrorMessage()).isNull();
    }

    @Test
    void kafkaTaskStandardExecutePersistsFailedStatusWhenPullFails() throws Exception {
        IngestionTask task = new IngestionTask();
        task.setId(602L);
        task.setName("kafka-broken-stream");
        task.setStatus("active");
        task.setSourceType("kafka");
        task.setSourceDataSourceId(UUID.randomUUID());
        task.setSyncMode("KAFKA_STREAM");
        task.setAirflowEnabled(false);

        ObjectNode srcCfg = objectMapper.createObjectNode();
        srcCfg.put("topic", "missing-topic");
        srcCfg.put("targetTable", "ods.mq_missing");
        task.setSourceConfig(srcCfg);

        when(taskRepository.findById(602L)).thenReturn(Optional.of(task));
        when(taskRepository.findByIdForUpdate(602L)).thenReturn(Optional.of(task));
        when(executionRepository.save(any())).thenAnswer(inv -> {
            IngestionExecution ex = inv.getArgument(0);
            if (ex.getId() == null) ex.setId(962L);
            when(executionRepository.findById(962L)).thenReturn(Optional.of(ex));
            when(executionRepository.findByIdForUpdate(962L)).thenReturn(Optional.of(ex));
            return ex;
        });
        when(executionRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(executionRepository.existsLaterAttempt(602L, 962L)).thenReturn(false);

        when(kafkaIngestionService.pullBatch(any())).thenReturn(
            new KafkaIngestionService.KafkaPullResult(
                false,
                602L,
                "missing-topic",
                "ods.mq_missing",
                0L,
                0L,
                0,
                Map.of(),
                30L,
                "未找到 Kafka Topic 或无可用分区: missing-topic",
                "KAFKA_TOPIC_NOT_FOUND"
            )
        );

        TransactionSynchronizationManager.initSynchronization();
        service.execute(602L);
        List<TransactionSynchronization> syncs = List.copyOf(TransactionSynchronizationManager.getSynchronizations());
        TransactionSynchronizationManager.clearSynchronization();
        syncs.forEach(TransactionSynchronization::afterCommit);

        IngestionExecution finished = executionRepository.findById(962L).orElseThrow();
        assertThat(finished.getStatus()).isEqualTo("failed");
        assertThat(finished.getErrorMessage()).contains("未找到 Kafka Topic");
    }
}
