package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.infra.InfraOdsTableMapping;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.infra.InfraOdsTableMappingRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationAdmissionService;
import com.yuzhi.dts.platform.service.catalog.CatalogColumnSyncService;
import com.yuzhi.dts.platform.service.catalog.lineage.IngestionLineageWriter;
import com.yuzhi.dts.platform.service.etl.IngestionLandingProvenanceResolver.IngestionLandingProvenance;
import com.yuzhi.dts.platform.service.infra.JdbcCatalogSyncService;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OdsManagedFileClassificationTest {
    private static final UUID TARGET = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final UUID CONNECTION = UUID.nameUUIDFromBytes("ingestion-task:12".getBytes(StandardCharsets.UTF_8));
    private final InfraOdsTableMappingRepository mappings = mock(InfraOdsTableMappingRepository.class);
    private final InfraDataSourceRepository sources = mock(InfraDataSourceRepository.class);
    private final CatalogDatasetRepository datasets = mock(CatalogDatasetRepository.class);
    private final CatalogTableSchemaRepository tables = mock(CatalogTableSchemaRepository.class);
    private final CatalogClassificationAdmissionService admission = mock(CatalogClassificationAdmissionService.class);
    private final IngestionLineageWriter lineage = mock(IngestionLineageWriter.class);
    private final DbtSourceService dbt = mock(DbtSourceService.class);
    private final JdbcCatalogSyncService jdbc = mock(JdbcCatalogSyncService.class);
    private final InfraDataSource targetSource = new InfraDataSource();
    private OdsTableMappingSyncService service;

    @BeforeEach
    void setUp() {
        service = new OdsTableMappingSyncService(mappings, sources, datasets, tables,
            mock(CatalogColumnSyncService.class), dbt, lineage, mock(AuditService.class), admission,
            new ObjectMapper(), mock(EntityManager.class), mock(org.springframework.context.ApplicationEventPublisher.class));
        service.setJdbcCatalogSyncService(jdbc);
        targetSource.setId(TARGET);
        targetSource.setType("POSTGRESQL");
        CatalogDataset published = new CatalogDataset();
        published.setId(UUID.randomUUID());
        published.setSourceId(TARGET);
        when(datasets.findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(TARGET, "public", "ods_budget_import"))
            .thenReturn(java.util.Optional.of(published));
        when(sources.findById(TARGET)).thenReturn(java.util.Optional.of(targetSource));
        when(mappings.findByConnectionIdOrderByCreatedDateDesc(CONNECTION)).thenReturn(List.of());
        when(mappings.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(dbt.refreshOdsSources()).thenReturn(DbtSourceService.DbtSourceRefreshResult.success("/tmp/ods.yml", 1));
        when(lineage.writeAddaxLineage(any(), any()))
            .thenReturn(new IngestionLineageWriter.LineageWriteResult(1, 0, 0, 0, 1, "created"));
        CatalogClassificationSnapshot snapshot = new CatalogClassificationSnapshot();
        snapshot.setEffectiveLevel("SECRET");
        when(admission.requireValid(any())).thenReturn(snapshot);
        when(jdbc.synchronizeLandingTable(eq(targetSource), eq("public"), eq("ods_budget_import"), any(), any()))
            .thenReturn(success());
    }

    @Test
    void oldFileTaskWithoutTableMappingPublishesItsActualTargetAfterSuccessfulExecution() {
        var result = service.syncFromIngestionPayload(task(), successObservation());
        assertThat(result.synced()).isTrue();
        ArgumentCaptor<InfraOdsTableMapping> mapping = ArgumentCaptor.forClass(InfraOdsTableMapping.class);
        verify(mappings).save(mapping.capture());
        assertThat(mapping.getValue().getOdsSchema()).isEqualTo("public");
        assertThat(mapping.getValue().getOdsTable()).isEqualTo("ods_budget_import");
        assertThat(mapping.getValue().getTargetDataSourceId()).isEqualTo(TARGET);
        assertThat(mapping.getValue().getLandingClassification()).isEqualTo("SECRET");
        verify(jdbc).synchronizeLandingTable(eq(targetSource), eq("public"), eq("ods_budget_import"), any(), eq(List.of("project_no")));
        verify(datasets).findFirstBySourceIdAndHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(TARGET, "public", "ods_budget_import");
        verify(datasets, never()).findFirstByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(any(), any());
        assertThat(mapping.getValue().getDatasetId()).isNotNull();
        verifyNoInteractions(tables);
    }

    @Test
    void creatingTaskOnlyRegistersDeclarationWithoutInventingHarvestedAssets() {
        service.syncFromIngestionPayload(task());
        verify(mappings).save(any());
        verifyNoInteractions(jdbc, datasets, tables, lineage);
    }

    @Test
    void failedExecutionDoesNotPublishPhysicalAssets() {
        service.syncFromIngestionPayload(task(), IngestionLineageWriter.LineageObservation.fromExecution("failed", "execution-1", "batch", Instant.now()));
        verifyNoInteractions(jdbc, datasets, tables, lineage);
    }

    @Test
    void renamedTargetColumnInheritsTheSealedSourceFieldLevel() {
        Map<String, Object> task = task();
        task.put("fieldClassifications", Map.of("original_project_no", "SECRET"));
        source(task).put("_fileLanding", Map.of("targetTable", "public.ods_budget_import", "columns", List.of(Map.of("name", "project_no", "label", "original_project_no"))));
        service.syncFromIngestionPayload(task, successObservation());
        ArgumentCaptor<IngestionLandingProvenance> declaration = ArgumentCaptor.forClass(IngestionLandingProvenance.class);
        verify(jdbc).synchronizeLandingTable(eq(targetSource), eq("public"), eq("ods_budget_import"), declaration.capture(), any());
        assertThat(declaration.getValue().fieldClassifications()).containsExactlyEntriesOf(Map.of("project_no", "SECRET"));
    }

    @Test
    void renamedSourceFieldIsMatchedWithoutDependingOnLetterCase() {
        Map<String, Object> task = task();
        task.put("fieldClassifications", Map.of("Original_Project_No", "CONFIDENTIAL"));
        source(task).put("_fileLanding", Map.of("targetTable", "public.ods_budget_import", "columns", List.of(Map.of("name", "project_no", "label", "original_project_no"))));
        service.syncFromIngestionPayload(task, successObservation());
        ArgumentCaptor<IngestionLandingProvenance> declaration = ArgumentCaptor.forClass(IngestionLandingProvenance.class);
        verify(jdbc).synchronizeLandingTable(eq(targetSource), eq("public"), eq("ods_budget_import"), declaration.capture(), any());
        assertThat(declaration.getValue().fieldClassifications()).containsEntry("project_no", "CONFIDENTIAL");
    }

    @Test
    void targetSourceIsRequiredAndSameNamedAssetsElsewhereAreNeverUsed() {
        Map<String, Object> task = task();
        destination(task).remove("targetDataSourceId");
        assertThatThrownBy(() -> service.syncFromIngestionPayload(task, successObservation())).hasMessageContaining("FILE_LANDING_TARGET_SOURCE_REQUIRED");
        verifyNoInteractions(jdbc, datasets, tables);
    }

    @Test
    void declaredReferenceSourceMustMatchTheActualTargetSource() {
        Map<String, Object> task = task();
        source(task).put("_fileLanding", Map.of("targetTable", "public.ods_budget_import", "referenceDataSourceId", UUID.randomUUID().toString(), "columns", List.of(Map.of("name", "project_no"))));
        assertThatThrownBy(() -> service.syncFromIngestionPayload(task, successObservation())).hasMessageContaining("FILE_LANDING_TARGET_SOURCE_MISMATCH");
        verifyNoInteractions(jdbc, datasets, tables);
    }

    @Test
    void failedCatalogPublicationIsVisibleAndSameCallbackCanBeRetried() {
        when(jdbc.synchronizeLandingTable(eq(targetSource), eq("public"), eq("ods_budget_import"), any(), any()))
            .thenReturn(JdbcCatalogSyncService.JdbcSyncResult.failed(TARGET, "column mismatch"), success());
        assertThatThrownBy(() -> service.syncFromIngestionPayload(task(), successObservation()))
            .hasMessageContaining("FILE_LANDING_CATALOG_SYNC_FAILED");
        assertThat(service.syncFromIngestionPayload(task(), successObservation()).synced()).isTrue();
        verify(jdbc, times(2)).synchronizeLandingTable(eq(targetSource), eq("public"), eq("ods_budget_import"), any(), any());
        verify(lineage, times(1)).writeAddaxLineage(any(), any());
    }

    @Test
    void successfulCallbackNeedsAnExecutionIdAndCurrentValidSeal() {
        assertThatThrownBy(() -> service.syncFromIngestionPayload(task(), IngestionLineageWriter.LineageObservation.fromExecution("success", null, null, Instant.now())))
            .hasMessageContaining("FILE_LANDING_EXECUTION_EVIDENCE_REQUIRED");
        verifyNoInteractions(jdbc);
    }

    @Test
    void missingTargetReturnsAnExplicitConfigurationFailure() {
        Map<String, Object> task = task();
        source(task).put("_fileLanding", Map.of("columns", List.of(Map.of("name", "project_no"))));
        assertThatThrownBy(() -> service.syncFromIngestionPayload(task, successObservation()))
            .hasMessageContaining("FILE_LANDING_TARGET_INVALID");
        verifyNoInteractions(jdbc, datasets, tables);
    }

    @Test
    void missingColumnNameReturnsAnExplicitMappingFailure() {
        Map<String, Object> task = task();
        source(task).put("_fileLanding", Map.of("targetTable", "public.ods_budget_import", "columns", List.of(Map.of("label", "project_no"))));
        assertThatThrownBy(() -> service.syncFromIngestionPayload(task, successObservation()))
            .hasMessageContaining("FILE_LANDING_FIELD_MAPPING_INVALID");
        verifyNoInteractions(jdbc, datasets, tables);
    }

    @Test
    void placeholderTargetIsNeverAcceptedAsAPhysicalTable() {
        Map<String, Object> task = task();
        source(task).put("_fileLanding", Map.of("targetTable", "${table}", "columns", List.of(Map.of("name", "project_no"))));
        assertThatThrownBy(() -> service.syncFromIngestionPayload(task, successObservation())).hasMessageContaining("FILE_LANDING_TARGET_INVALID");
        verifyNoInteractions(jdbc, datasets, tables);
    }

    private static Map<String, Object> task() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("_fileId", "file-id");
        source.put("_originalName", "budget.xlsx");
        source.put("_fileLanding", Map.of("targetTable", "public.ods_budget_import", "columns", List.of(Map.of("name", "project_no"))));
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("id", "12");
        task.put("name", "budget import");
        task.put("sourceType", "txtfilereader");
        task.put("sourceConfig", source);
        task.put("destinationConfig", new LinkedHashMap<>(Map.of("targetDataSourceId", TARGET.toString(), "writerType", "postgres")));
        task.put("classificationSeal", Map.of("subjectType", "ASSET", "subjectKey", "ingestion-file:sealed", "assetType", "DATASET", "effectiveLevel", "SECRET"));
        task.put("fieldClassifications", Map.of("project_no", "SECRET"));
        return task;
    }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> source(Map<String, Object> task) { return (Map<String, Object>) task.get("sourceConfig"); }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> destination(Map<String, Object> task) { return (Map<String, Object>) task.get("destinationConfig"); }
    private static IngestionLineageWriter.LineageObservation successObservation() {
        return IngestionLineageWriter.LineageObservation.fromExecution("success", "execution-1", "batch", Instant.now());
    }
    private static JdbcCatalogSyncService.JdbcSyncResult success() {
        return new JdbcCatalogSyncService.JdbcSyncResult(TARGET, "SUCCESS", null, 0, "PostgreSQL", "17", List.of("public"), 1, 1, 0, 1, 1, 0, 0, 0);
    }
}
