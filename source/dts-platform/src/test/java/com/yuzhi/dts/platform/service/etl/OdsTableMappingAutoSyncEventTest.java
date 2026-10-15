package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.infra.InfraOdsTableMappingRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationAdmissionService;
import com.yuzhi.dts.platform.service.catalog.CatalogColumnSyncService;
import com.yuzhi.dts.platform.service.catalog.lineage.IngestionLineageWriter;
import com.yuzhi.dts.platform.service.infra.event.IngestionLandingCompletedEvent;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class OdsTableMappingAutoSyncEventTest {

    @Test
    void successfulFileLandingPublishesItsTargetSourceForCollection() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        OdsTableMappingSyncService service = service(publisher);
        UUID lakeId = UUID.randomUUID();
        service.syncFromIngestionPayload(payload(lakeId), observation("success"));
        verify(publisher).publishEvent(new IngestionLandingCompletedEvent(lakeId));
    }

    @Test
    void failedRunningAndDeclaredMappingsNeverTriggerCollection() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        OdsTableMappingSyncService service = service(publisher);
        UUID lakeId = UUID.randomUUID();
        for (String status : List.of("failed", "running", "cancelled")) {
            service.syncFromIngestionPayload(payload(lakeId), observation(status));
        }
        service.syncFromIngestionPayload(payload(lakeId));
        verifyNoInteractions(publisher);
    }

    @Test
    void missingLandingIdentityNeverFallsBackToScanningAnUnrelatedSource() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        service(publisher).syncFromIngestionPayload(payload(null), observation("success"));
        verifyNoInteractions(publisher);
    }

    private OdsTableMappingSyncService service(ApplicationEventPublisher publisher) {
        InfraOdsTableMappingRepository mappings = mock(InfraOdsTableMappingRepository.class);
        when(mappings.save(any())).thenAnswer(call -> call.getArgument(0));
        DbtSourceService dbt = mock(DbtSourceService.class);
        when(dbt.refreshOdsSources()).thenReturn(DbtSourceService.DbtSourceRefreshResult.success("/tmp/diagnostic.yml", 1));
        IngestionLineageWriter lineage = mock(IngestionLineageWriter.class);
        when(lineage.writeAddaxLineage(any(), any())).thenReturn(IngestionLineageWriter.LineageWriteResult.skipped("no-source"));
        return new OdsTableMappingSyncService(
            mappings, mock(InfraDataSourceRepository.class), mock(CatalogDatasetRepository.class),
            mock(CatalogTableSchemaRepository.class), mock(CatalogColumnSyncService.class), dbt, lineage,
            mock(AuditService.class), mock(CatalogClassificationAdmissionService.class), new ObjectMapper(),
            mock(EntityManager.class), publisher
        );
    }

    private Map<String, Object> payload(UUID lakeId) {
        return Map.of("task", Map.of(
            "id", "file-import-1", "name", "file-import", "sourceType", "txtfilereader",
            "tableMapping", List.of(Map.of("source", "uploaded_file", "target", "public.ods_file_orders")),
            "destinationConfig", lakeId == null ? Map.of() : Map.of("targetDataSourceId", lakeId.toString())
        ));
    }

    private IngestionLineageWriter.LineageObservation observation(String status) {
        return IngestionLineageWriter.LineageObservation.fromExecution(status, "file-run-1", "batch-1", Instant.now());
    }
}
