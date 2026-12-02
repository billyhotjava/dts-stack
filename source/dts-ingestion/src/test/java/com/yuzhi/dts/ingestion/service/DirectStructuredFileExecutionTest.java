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
import com.yuzhi.dts.ingestion.service.etl.TargetTableProvisioner;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorRegistry;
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
    private IngestionTaskService service;

    @BeforeEach
    void setUp() {
        taskRepository = mock(IngestionTaskRepository.class);
        executionRepository = mock(IngestionExecutionRepository.class);
        addaxJobService = mock(AddaxJobService.class);
        airflowAdapter = mock(AirflowAdapter.class);
        fileUploadService = mock(FileUploadService.class);
        odsTableWriter = mock(ManagedOdsTableWriter.class);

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
}
