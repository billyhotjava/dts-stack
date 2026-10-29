package com.yuzhi.dts.platform.service.workbench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.domain.permission.AssetGrant;
import com.yuzhi.dts.platform.domain.visualization.BiReportLink;
import com.yuzhi.dts.platform.repository.permission.AssetGrantRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.visualization.BiReportLinkRepository;
import com.yuzhi.dts.platform.repository.visualization.BiReportVisitRepository;
import com.yuzhi.dts.platform.service.permission.DashboardAccessGuard;
import com.yuzhi.dts.platform.service.permission.DashboardCallerResolver;
import com.yuzhi.dts.platform.service.workbench.dto.ReportVisitAggregateRow;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class WorkbenchScreenSharingContractTest {
    @Test
    void revokedPublicScreenIsRemovedFromHistoryCountsAndFallback() {
        BiReportLinkRepository reports = mock(BiReportLinkRepository.class);
        BiReportVisitRepository visits = mock(BiReportVisitRepository.class);
        AssetGrantRepository grants = mock(AssetGrantRepository.class);
        DashboardCallerResolver caller = mock(DashboardCallerResolver.class);
        TopReportsFallbackService fallback = mock(TopReportsFallbackService.class);
        BiReportLink screen = new BiReportLink();
        screen.setId(UUID.randomUUID());
        screen.setCode("screen-7");
        screen.setReportType("SCREEN");
        screen.setTitle("共享范围回归大屏");
        screen.setCreatedBy("alice");
        screen.setClassification("PUBLIC");
        screen.setEnabled(true);
        when(caller.current()).thenReturn(DashboardAccessGuard.Caller.of("bob", Set.of("PUBLIC"), Set.of("ROLE_EMPLOYEE"), "D01"));
        when(visits.findDistinctReportIdsVisitedByUser(eq("bob"), any(), any())).thenReturn(List.of(screen.getId()));
        when(visits.findTopRecentByUser(eq("bob"), any(), any())).thenReturn(List.of(new ReportVisitAggregateRow(
            screen.getId(), screen.getTitle(), 1L, null, "PUBLIC", Instant.now(), null, "DTS_BI"
        )));
        when(reports.findAllById(any())).thenReturn(List.of(screen));
        when(fallback.tryFetchFallback(any(), any())).thenReturn(List.of(screen));
        AssetGrant share = new AssetGrant();
        share.setPermission("READ");
        AtomicReference<List<AssetGrant>> currentGrants = new AtomicReference<>(List.of(share));
        when(grants.findActiveGrantsForUser(anyString(), anyString(), anyString(), anyList(), anyString(), any()))
            .thenAnswer(invocation -> currentGrants.get());
        WorkbenchLeaderOverviewService service = new WorkbenchLeaderOverviewService(
            new WorkbenchRoleResolver(), reports, visits, mock(CatalogDatasetRepository.class),
            mock(com.yuzhi.dts.platform.service.catalog.CatalogDomainVisibilityService.class), new WorkbenchLeaderOverviewProperties(), fallback, new DashboardAccessGuard(grants), caller
        );
        var shared = service.build("bob", List.of("ROLE_EMPLOYEE"), "D01", "MINE", null, null, "MONTH");
        assertThat(shared.topReports()).hasSize(1);
        assertThat(shared.kpis().reportsTotal()).isEqualTo(1);

        currentGrants.set(List.of());
        var revoked = service.build("bob", List.of("ROLE_EMPLOYEE"), "D01", "MINE", null, null, "MONTH");
        assertThat(revoked.topReports()).isEmpty();
        assertThat(revoked.kpis().reportsTotal()).isZero();
        verify(fallback).tryFetchFallback(any(), any());
    }
}
