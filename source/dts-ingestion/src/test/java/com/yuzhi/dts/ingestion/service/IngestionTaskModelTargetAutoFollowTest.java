package com.yuzhi.dts.ingestion.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRevisionRepository;
import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.dto.IngestionTaskChangeLogDTO;
import com.yuzhi.dts.ingestion.service.etl.AddaxJobService;
import com.yuzhi.dts.ingestion.service.etl.AirflowAdapter;
import com.yuzhi.dts.ingestion.service.etl.AirflowClient;
import com.yuzhi.dts.ingestion.service.etl.AirflowDagService;
import com.yuzhi.dts.ingestion.service.etl.CsvParseService;
import com.yuzhi.dts.ingestion.service.etl.DagPreheatService;
import com.yuzhi.dts.ingestion.service.etl.ExcelParseService;
import com.yuzhi.dts.ingestion.service.etl.FileUploadService;
import com.yuzhi.dts.ingestion.service.etl.IncrementalSyncService;
import com.yuzhi.dts.ingestion.service.etl.IngestionRetryService;
import com.yuzhi.dts.ingestion.service.etl.IngestionSourceResolver;
import com.yuzhi.dts.ingestion.service.etl.TargetTableProvisioner;
import com.yuzhi.dts.ingestion.service.etl.api.ApiIngestionExecutor;
import com.yuzhi.dts.ingestion.service.etl.connector.SourceConnectorRegistry;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import com.yuzhi.dts.ingestion.service.mapper.IngestionExecutionMapper;
import com.yuzhi.dts.ingestion.service.mapper.IngestionTaskMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;

class IngestionTaskModelTargetAutoFollowTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final IngestionTaskRepository taskRepository = mock(IngestionTaskRepository.class);
    private final PlatformInfraClient platformInfraClient = mock(PlatformInfraClient.class);
    private final IngestionAccessContractService accessContractService = mock(IngestionAccessContractService.class);
    private final IngestionTaskChangeLogService changeLogService = mock(IngestionTaskChangeLogService.class);
    private IngestionTaskService service;

    @BeforeEach
    void setUp() {
        service = new IngestionTaskService(
            taskRepository,
            mock(IngestionTaskRevisionRepository.class),
            mock(IngestionExecutionRepository.class),
            mock(IngestionTaskMapper.class),
            mock(IngestionExecutionMapper.class),
            mock(AddaxJobService.class),
            mock(AirflowAdapter.class),
            mock(AirflowClient.class),
            mock(AirflowDagService.class),
            mock(IngestionSourceResolver.class),
            mock(TargetTableProvisioner.class),
            mock(IncrementalSyncService.class),
            mock(AuditService.class),
            changeLogService,
            mock(ExcelParseService.class),
            mock(FileUploadService.class),
            mock(CsvParseService.class),
            mock(IngestionRetryService.class),
            mock(DagPreheatService.class),
            platformInfraClient,
            mock(SourceConnectorRegistry.class),
            mock(ApiIngestionExecutor.class),
            mock(IngestionClassificationSealGuard.class),
            mock(EntityManager.class),
            mock(PlatformTransactionManager.class),
            Runnable::run
        );
        service.setAccessContractService(accessContractService);
    }

    @Test
    void autoFollowUpdatesModelTargetSealsRevisionAndRecordsChangeLogWhenCompatible() throws Exception {
        IngestionTask task = new IngestionTask();
        task.setId(88L);
        task.setName("订单主表接入");
        task.setDestinationConfig(objectMapper.readTree("""
            {
              "fieldMappings": [{"sourceField": "id", "targetField": "id"}],
              "modelTarget": {
                "schemaVersion": 1,
                "modelSpecId": "00000000-0000-0000-0000-000000000001",
                "modelRevision": 1,
                "environment": "dev",
                "candidateId": "00000000-0000-0000-0000-0000000000c1",
                "objectId": 42,
                "physicalVersion": "00000000-0000-0000-0000-0000000000f1",
                "columns": [{"name": "id", "dataType": "bigint", "nullable": false}]
              }
            }
            """));
        JsonNode latestR2 = objectMapper.readTree("""
            {
              "schemaVersion": 1,
              "modelSpecId": "00000000-0000-0000-0000-000000000001",
              "modelRevision": 2,
              "environment": "dev",
              "candidateId": "00000000-0000-0000-0000-0000000000c2",
              "objectId": 42,
              "physicalVersion": "00000000-0000-0000-0000-0000000000f2",
              "columns": [
                {"name": "id", "dataType": "bigint", "nullable": false},
                {"name": "remark", "dataType": "varchar(128)", "nullable": true}
              ]
            }
            """);
        when(platformInfraClient.resolveCurrentModelIngestionTarget(any())).thenReturn(latestR2);

        boolean followed = service.autoFollowModelTargetIfNeeded(task, task);

        assertThat(followed).isTrue();
        assertThat(task.getDestinationConfig().path("modelTarget").path("modelRevision").asInt()).isEqualTo(2);
        verify(taskRepository).save(task);
        verify(accessContractService).recordAutoFollowedModelTargetRevision(task);

        ArgumentCaptor<IngestionTaskChangeLogDTO> logCaptor = ArgumentCaptor.forClass(IngestionTaskChangeLogDTO.class);
        verify(changeLogService).createManualLog(logCaptor.capture());
        assertThat(logCaptor.getValue().getChangeType()).isEqualTo("MODEL_TARGET_AUTO_FOLLOW");
        assertThat(logCaptor.getValue().getSummary()).contains("r1 -> r2");
        assertThat(logCaptor.getValue().getDetail()).contains("00000000-0000-0000-0000-0000000000c2");
    }

    @Test
    void autoFollowRejectsDroppedMappedColumnWithoutMutatingTaskOrSealingRevision() throws Exception {
        IngestionTask task = new IngestionTask();
        task.setId(89L);
        task.setName("订单主表接入");
        task.setDestinationConfig(objectMapper.readTree("""
            {
              "fieldMappings": [
                {"sourceField": "id", "targetField": "id"},
                {"sourceField": "legacy_code", "targetField": "legacy_code"}
              ],
              "modelTarget": {
                "schemaVersion": 1,
                "modelSpecId": "00000000-0000-0000-0000-000000000001",
                "modelRevision": 1,
                "environment": "dev",
                "candidateId": "00000000-0000-0000-0000-0000000000c1",
                "objectId": 42,
                "physicalVersion": "00000000-0000-0000-0000-0000000000f1",
                "columns": [
                  {"name": "id", "dataType": "bigint", "nullable": false},
                  {"name": "legacy_code", "dataType": "varchar(32)", "nullable": true}
                ]
              }
            }
            """));
        JsonNode latestR2DroppedColumn = objectMapper.readTree("""
            {
              "schemaVersion": 1,
              "modelSpecId": "00000000-0000-0000-0000-000000000001",
              "modelRevision": 2,
              "environment": "dev",
              "candidateId": "00000000-0000-0000-0000-0000000000c2",
              "objectId": 42,
              "physicalVersion": "00000000-0000-0000-0000-0000000000f2",
              "columns": [{"name": "id", "dataType": "bigint", "nullable": false}]
            }
            """);
        when(platformInfraClient.resolveCurrentModelIngestionTarget(any())).thenReturn(latestR2DroppedColumn);

        assertThatThrownBy(() -> service.autoFollowModelTargetIfNeeded(task, task))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("MODEL_INGESTION_FIELD_MISMATCH")
            .hasMessageContaining("legacy_code");

        assertThat(task.getDestinationConfig().path("modelTarget").path("modelRevision").asInt()).isEqualTo(1);
        verify(taskRepository, never()).save(any());
        verify(accessContractService, never()).recordAutoFollowedModelTargetRevision(any());
        verify(changeLogService, never()).createManualLog(any());
    }
}
