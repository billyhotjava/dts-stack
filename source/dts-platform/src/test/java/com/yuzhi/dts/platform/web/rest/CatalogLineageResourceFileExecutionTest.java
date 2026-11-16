package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.catalog.CatalogColumnLineageRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetLineageRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogLineageJobRepository;
import com.yuzhi.dts.platform.repository.infra.InfraOdsTableMappingRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.lineage.IngestionLineageWriter;
import com.yuzhi.dts.platform.service.etl.OdsTableMappingSyncService;
import com.yuzhi.dts.platform.service.etl.IngestionLineageDeliveryService;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;
import static org.mockito.Mockito.mock;

class CatalogLineageResourceFileExecutionTest {

    private final IngestionLineageDeliveryService mappingSyncService = mock(IngestionLineageDeliveryService.class);
    private final CatalogLineageResource resource = new CatalogLineageResource(
        mock(CatalogDatasetRepository.class),
        mock(CatalogDatasetLineageRepository.class),
        mock(CatalogColumnLineageRepository.class),
        mock(CatalogLineageJobRepository.class),
        mock(InfraOdsTableMappingRepository.class),
        mock(InfraDataSourceRepository.class),
        mock(IngestionLineageWriter.class),
        mappingSyncService,
        mock(AccessChecker.class),
        mock(AuditService.class)
    );

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void catalogMaintainerCannotAssertFileLandingMetadata() {
        authenticate("catalog-user", AuthoritiesConstants.ADMIN);
        assertThatThrownBy(() -> resource.syncIngestionExecutionLineage(payload()))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("403");
        verify(mappingSyncService, never()).syncFromIngestionPayload(any(), any());
    }

    @Test
    void otherInternalServiceCannotAssertFileLandingMetadata() {
        authenticate("service:dts-analytics", AuthoritiesConstants.SERVICE_INTERNAL);
        assertThatThrownBy(() -> resource.syncIngestionExecutionLineage(payload()))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("403");
        verify(mappingSyncService, never()).syncFromIngestionPayload(any(), any());
    }

    @Test
    void unsynchronizedFileMetadataReturnsConflictInsteadOfSuccess() {
        authenticate("service:dts-ingestion", AuthoritiesConstants.SERVICE_INTERNAL);
        when(mappingSyncService.syncFromIngestionPayload(any(), any()))
            .thenReturn(new OdsTableMappingSyncService.SyncResult(false, 0, "目标表尚未确认"));
        assertThatThrownBy(() -> resource.syncIngestionExecutionLineage(payload()))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("409")
            .hasMessageContaining("目标表尚未确认");
    }

    @Test
    void ingestionServiceCanPublishConfirmedFileMetadata() {
        authenticate("service:dts-ingestion", AuthoritiesConstants.SERVICE_INTERNAL);
        when(mappingSyncService.syncFromIngestionPayload(any(), any()))
            .thenReturn(new OdsTableMappingSyncService.SyncResult(true, 1, "ok"));
        resource.syncIngestionExecutionLineage(payload());
        verify(mappingSyncService).syncFromIngestionPayload(any(), any());
    }

    private static void authenticate(String name, String authority) {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(name, null, List.of(new SimpleGrantedAuthority(authority)))
        );
    }

    private static Map<String, Object> payload() {
        return Map.of(
            "task", Map.of("id", "10", "sourceConfig", Map.of("_fileLanding", Map.of("targetTable", "public.ods_orders"))),
            "execution", Map.of("id", 100L, "executionId", "file-100", "status", "SUCCESS")
        );
    }
}
