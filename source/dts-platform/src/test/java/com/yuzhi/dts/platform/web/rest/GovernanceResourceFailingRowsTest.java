package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.governance.GovQualityFailingRow;
import com.yuzhi.dts.platform.repository.governance.GovQualityFailingRowRepository;
import com.yuzhi.dts.platform.service.governance.QualityAuditRecorder;
import com.yuzhi.dts.platform.service.governance.QualityRunService;
import com.yuzhi.dts.platform.service.governance.dto.QualityRunDto;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

class GovernanceResourceFailingRowsTest {

    @Test
    void listFailingRowsReturnsServerSidePagingMetadataAndCapsPageSizeAt100() {
        QualityRunService runService = mock(QualityRunService.class);
        GovQualityFailingRowRepository failingRowRepository = mock(GovQualityFailingRowRepository.class);
        QualityAuditRecorder auditRecorder = mock(QualityAuditRecorder.class);

        GovernanceResource resource = new GovernanceResource(
            null,
            runService,
            null,
            null,
            null,
            null,
            null,
            null,
            auditRecorder,
            null,
            null,
            null,
            failingRowRepository,
            null,
            null,
            new GovernanceProperties(),
            null,
            null,
            null,
            null,
            null,
            null
        );

        UUID runId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        QualityRunDto runDto = new QualityRunDto();
        runDto.setId(runId);
        runDto.setDatasetId(datasetId);
        when(runService.getRun(runId, "D01")).thenReturn(runDto);

        GovQualityFailingRow row = new GovQualityFailingRow();
        row.setId(UUID.randomUUID());
        row.setRowId("row-21");
        row.setTableName("ods_orders");
        row.setColumnName("order_no");
        row.setActualValue("");
        row.setFailReason("订单号为空");

        when(failingRowRepository.findByRunId(eq(runId), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(row), PageRequest.of(1, 20), 250L));

        Map<String, Object> page1 = resource.listFailingRows(runId, 1, 20, null, "D01").getData();
        assertThat(page1)
            .containsEntry("totalElements", 250L)
            .containsEntry("totalPages", 13)
            .containsEntry("number", 1)
            .containsEntry("size", 20);
        assertThat((List<?>) page1.get("content")).hasSize(1);

        // Requesting size=500 must cap at 100
        when(failingRowRepository.findByRunId(eq(runId), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(row), PageRequest.of(0, 100), 250L));
        resource.listFailingRows(runId, 0, 500, null, "D01");

        // Negative page & zero size must clamp to page=0, size=1 without IllegalArgumentException
        when(failingRowRepository.findByRunId(eq(runId), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(row), PageRequest.of(0, 1), 250L));
        Map<String, Object> clamped = resource.listFailingRows(runId, -1, 0, null, "D01").getData();
        assertThat(clamped).containsEntry("number", 0).containsEntry("size", 1);

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(failingRowRepository, org.mockito.Mockito.times(3)).findByRunId(eq(runId), pageableCaptor.capture());
        assertThat(pageableCaptor.getAllValues().get(0).getPageNumber()).isEqualTo(1);
        assertThat(pageableCaptor.getAllValues().get(0).getPageSize()).isEqualTo(20);
        assertThat(pageableCaptor.getAllValues().get(1).getPageSize()).isEqualTo(100);
        assertThat(pageableCaptor.getAllValues().get(2).getPageNumber()).isEqualTo(0);
        assertThat(pageableCaptor.getAllValues().get(2).getPageSize()).isEqualTo(1);
    }
}
