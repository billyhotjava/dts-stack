package com.yuzhi.dts.platform.service.visualization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.visualization.BiReportLink;
import com.yuzhi.dts.platform.repository.visualization.BiReportLinkRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.mockito.Mockito.verify;

class ReportRegistrationServiceTest {

    @Test
    void replaysByStableAssetIdentityAndRejectsAnOlderVersion() {
        BiReportLinkRepository repository = mock(BiReportLinkRepository.class);
        ReportRegistrationService service = new ReportRegistrationService(repository);
        BiReportLink existing = new BiReportLink();
        existing.setAssetType("DASHBOARD");
        existing.setAssetKey("dashboard-7");
        existing.setAssetVersion(3L);
        existing.setCode("dts-bi-dashboard-dashboard-7");
        existing.setTitle("项目驾驶舱 v3");
        existing.setEngine("DTS_BI");
        existing.setReportType("DASHBOARD");
        existing.setClassification("DATA_INTERNAL");
        existing.setUrl("/bi/dashboards/7");
        when(repository.findByEngineAndAssetTypeAndAssetKey("DTS_BI", "DASHBOARD", "dashboard-7"))
            .thenReturn(Optional.of(existing));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        ReportRegistrationService.RegistrationResult result = service.register(
            new ReportRegistrationService.ReportRegistrationCommand(
                "DTS_BI", "DASHBOARD", "dashboard-7", 2L, "stale title", "DASHBOARD",
                "/bi/dashboards/7", null, null, List.of("D1"), List.of("ROLE_ANALYST"),
                "DATA_INTERNAL", null, true
            )
        );

        assertThat(result.assetVersion()).isEqualTo(3L);
        assertThat(result.reconcileStatus()).isEqualTo("STALE_IGNORED");
        assertThat(existing.getTitle()).isEqualTo("项目驾驶舱 v3");
    }

    @Test
    void maintainsPublishedAtAndPublishSeqOnCreateAndReEnableTransitions() {
        BiReportLinkRepository repository = mock(BiReportLinkRepository.class);
        ReportRegistrationService service = new ReportRegistrationService(repository);
        when(repository.findByEngineAndAssetTypeAndAssetKey("DTS_BI", "DASHBOARD", "dash-new"))
            .thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        // 1. New link with enabled=true -> publishedAt set, publishSeq = 1
        service.register(
            new ReportRegistrationService.ReportRegistrationCommand(
                "DTS_BI", "DASHBOARD", "dash-new", 1L, "新建驾驶舱", "DASHBOARD",
                "/bi/dashboards/1", null, null, List.of("D1"), List.of(),
                "DATA_INTERNAL", null, true
            )
        );
        ArgumentCaptor<BiReportLink> captor = ArgumentCaptor.forClass(BiReportLink.class);
        verify(repository).save(captor.capture());
        BiReportLink created = captor.getValue();
        assertThat(created.getPublishedAt()).isNotNull();
        assertThat(created.getPublishSeq()).isEqualTo(1);
        Instant firstPublishedAt = created.getPublishedAt();

        // 2. Update staying enabled=true -> preserves publishedAt & publishSeq
        when(repository.findByEngineAndAssetTypeAndAssetKey("DTS_BI", "DASHBOARD", "dash-new"))
            .thenReturn(Optional.of(created));
        service.register(
            new ReportRegistrationService.ReportRegistrationCommand(
                "DTS_BI", "DASHBOARD", "dash-new", 2L, "新建驾驶舱 v2", "DASHBOARD",
                "/bi/dashboards/1", null, null, List.of("D1"), List.of(),
                "DATA_INTERNAL", null, true
            )
        );
        assertThat(created.getPublishedAt()).isEqualTo(firstPublishedAt);
        assertThat(created.getPublishSeq()).isEqualTo(1);

        // 3. Disable -> enabled=false, then re-enable -> increments publishSeq to 2 and refreshes publishedAt
        service.register(
            new ReportRegistrationService.ReportRegistrationCommand(
                "DTS_BI", "DASHBOARD", "dash-new", 3L, "新建驾驶舱 v3", "DASHBOARD",
                "/bi/dashboards/1", null, null, List.of("D1"), List.of(),
                "DATA_INTERNAL", null, false
            )
        );
        assertThat(created.isEnabled()).isFalse();
        assertThat(created.getPublishSeq()).isEqualTo(1);

        service.register(
            new ReportRegistrationService.ReportRegistrationCommand(
                "DTS_BI", "DASHBOARD", "dash-new", 4L, "新建驾驶舱 v4", "DASHBOARD",
                "/bi/dashboards/1", null, null, List.of("D1"), List.of(),
                "DATA_INTERNAL", null, true
            )
        );
        assertThat(created.isEnabled()).isTrue();
        assertThat(created.getPublishedAt()).isNotNull();
        assertThat(created.getPublishSeq()).isEqualTo(2);
    }

    @Test
    void newDisabledRegistrationLeavesPublishedAtNullAndIncrementsFromNullOnEnable() {
        BiReportLinkRepository repository = mock(BiReportLinkRepository.class);
        ReportRegistrationService service = new ReportRegistrationService(repository);
        when(repository.findByEngineAndAssetTypeAndAssetKey("DTS_BI", "ANALYSIS", "draft-1"))
            .thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.register(
            new ReportRegistrationService.ReportRegistrationCommand(
                "DTS_BI", "ANALYSIS", "draft-1", 1L, "草稿分析", "ANALYSIS",
                "/bi/analysis/1", null, null, List.of("D1"), List.of(),
                "DATA_PUBLIC", null, false
            )
        );
        ArgumentCaptor<BiReportLink> captor = ArgumentCaptor.forClass(BiReportLink.class);
        verify(repository).save(captor.capture());
        BiReportLink draft = captor.getValue();
        assertThat(draft.getPublishedAt()).isNull();
        assertThat(draft.getPublishSeq()).isEqualTo(0);

        // Simulate legacy row with null publishSeq transitioning false -> true
        draft.setPublishSeq(null);
        when(repository.findByEngineAndAssetTypeAndAssetKey("DTS_BI", "ANALYSIS", "draft-1"))
            .thenReturn(Optional.of(draft));
        service.register(
            new ReportRegistrationService.ReportRegistrationCommand(
                "DTS_BI", "ANALYSIS", "draft-1", 2L, "发布分析", "ANALYSIS",
                "/bi/analysis/1", null, null, List.of("D1"), List.of(),
                "DATA_PUBLIC", null, true
            )
        );
        assertThat(draft.getPublishedAt()).isNotNull();
        assertThat(draft.getPublishSeq()).isEqualTo(1);
    }
}
