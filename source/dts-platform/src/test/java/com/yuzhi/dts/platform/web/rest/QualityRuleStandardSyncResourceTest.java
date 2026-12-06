package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.governance.QualityRuleStandardSyncService;
import com.yuzhi.dts.platform.service.governance.dto.QualityRuleDto;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class QualityRuleStandardSyncResourceTest {

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void forwardsXActiveDeptHeaderAcrossAllStandardSyncEndpoints() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("alice", "n/a"));
        QualityRuleStandardSyncService syncService = mock(QualityRuleStandardSyncService.class);
        QualityRuleStandardSyncResource resource = new QualityRuleStandardSyncResource(syncService);

        UUID stdId = UUID.fromString("11000000-0000-0000-0000-000000000001");
        UUID datasetId = UUID.fromString("22000000-0000-0000-0000-000000000002");
        UUID ruleId = UUID.fromString("33000000-0000-0000-0000-000000000003");

        QualityRuleDto dto = new QualityRuleDto();
        dto.setId(ruleId);
        when(
            syncService.generateFromStandard(
                stdId,
                datasetId,
                "order_no",
                Boolean.TRUE,
                Boolean.FALSE,
                "owner1",
                "alice",
                "D01"
            )
        ).thenReturn(dto);

        ApiResponse<QualityRuleDto> created = resource.generateFromStandard(
            Map.of(
                "standardId",
                stdId.toString(),
                "datasetId",
                datasetId.toString(),
                "columnName",
                "order_no",
                "autoSyncStandard",
                true,
                "alertEnabled",
                false,
                "alertOwnerLogin",
                "owner1"
            ),
            "D01"
        );
        assertThat(created.getData()).isSameAs(dto);
        verify(syncService).generateFromStandard(
            stdId,
            datasetId,
            "order_no",
            Boolean.TRUE,
            Boolean.FALSE,
            "owner1",
            "alice",
            "D01"
        );

        List<Map<String, Object>> driftRows = List.of(Map.of("ruleId", ruleId.toString(), "drifted", true));
        when(syncService.listStandardDrift("D01")).thenReturn(driftRows);
        assertThat(resource.standardDrift("D01").getData()).isEqualTo(driftRows);
        verify(syncService).listStandardDrift("D01");

        Map<String, Object> syncResult = Map.of("updated", 1);
        when(syncService.syncDriftedStandards(ruleId, true, "alice", "D01")).thenReturn(syncResult);
        assertThat(resource.syncStandards(Map.of("ruleId", ruleId.toString(), "force", true), "D01").getData())
            .isEqualTo(syncResult);
        verify(syncService).syncDriftedStandards(ruleId, true, "alice", "D01");
    }
}
