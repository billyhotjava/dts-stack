package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.analytics.domain.AnalyticsPublicLink;
import com.yuzhi.dts.analytics.repository.AnalyticsPublicLinkRepository;
import com.yuzhi.dts.analytics.service.publication.AnalysisPublicationService.PublicationCommand;
import com.yuzhi.dts.analytics.service.publication.DashboardPublicationService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

class PublicLinkServiceTest {

    private AnalyticsPublicLinkRepository repository;
    private AnalyticsConsumerClassificationService classificationService;
    private ScreenAuditService auditService;
    private PublicLinkService service;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(AnalyticsPublicLinkRepository.class);
        classificationService = Mockito.mock(AnalyticsConsumerClassificationService.class);
        auditService = Mockito.mock(ScreenAuditService.class);
        service = new PublicLinkService(repository, classificationService, auditService);
    }

    @Test
    void stale_screen_link_is_denied_and_audited() {
        AnalyticsPublicLink link = link(PublicLinkService.MODEL_SCREEN, 7L, "CONFIDENTIAL");
        Mockito.doThrow(new IllegalStateException("snapshot changed"))
            .when(classificationService)
            .requireCurrentPublicLink("public-7");

        boolean allowed = service.canAccess(link, null, "CONFIDENTIAL");

        assertThat(allowed).isFalse();
        verify(auditService).log(
            eq(7L),
            eq(null),
            eq("screen.public_link.access.denied"),
            eq(null),
            any(),
            eq(null)
        );
    }

    @Test
    void current_screen_link_still_requires_personnel_clearance() {
        AnalyticsPublicLink link = link(PublicLinkService.MODEL_SCREEN, 7L, "CONFIDENTIAL");

        boolean allowed = service.canAccess(link, null, "SECRET");

        assertThat(allowed).isFalse();
        verify(classificationService).requireCurrentPublicLink("public-7");
    }

    @Test
    void public_screen_link_allows_anonymous_classification_after_snapshot_check() {
        AnalyticsPublicLink link = link(PublicLinkService.MODEL_SCREEN, 7L, "PUBLIC");

        boolean allowed = service.canAccess(link, null, null);

        assertThat(allowed).isTrue();
        verify(classificationService).requireCurrentPublicLink("public-7");
        verify(auditService, never()).log(any(), any(), any(), any(), any(), any());
    }

    @Test
    void creation_uses_derived_classification_and_binds_snapshot() {
        when(repository.findByModelAndModelId(PublicLinkService.MODEL_SCREEN, 7L))
            .thenReturn(Optional.empty());
        when(classificationService.ensurePublicConsumer(PublicLinkService.MODEL_SCREEN, 7L))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "SCREEN",
                "screen:7",
                "CONFIDENTIAL",
                "snapshot-7",
                3L,
                List.of(),
                null,
                List.of()
            ));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        String uuid = service.getOrCreateScoped(
            PublicLinkService.MODEL_SCREEN,
            7L,
            12L,
            null,
            "PUBLIC"
        );

        ArgumentCaptor<AnalyticsPublicLink> saved = ArgumentCaptor.forClass(AnalyticsPublicLink.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getClassification()).isEqualTo("CONFIDENTIAL");
        assertThat(uuid).isEqualTo(saved.getValue().getPublicUuid());
        verify(classificationService).bindPublicLink(
            uuid,
            PublicLinkService.MODEL_SCREEN,
            7L,
            null
        );
    }

    @Test
    void published_dashboard_link_follows_the_published_department_audience_not_the_creator_department() {
        PublicLinkService scoped = dashboardScopedService(new PublicationCommand(
            List.of("1153"), List.of(), "DATA_INTERNAL", null));
        AnalyticsPublicLink link = creatorScopedDashboardLink();

        assertThat(scoped.canAccess(link, "1153", "GENERAL", List.of("ROLE_USER"), null, null)).isTrue();
        assertThat(scoped.canAccess(link, "1152", "GENERAL", List.of("ROLE_USER"), null, null)).isFalse();
        assertThat(scoped.canAccess(link, null, "GENERAL", List.of("ROLE_USER"), null, null)).isFalse();
    }

    @Test
    void published_dashboard_role_audience_admits_matching_roles_from_any_department() {
        PublicLinkService scoped = dashboardScopedService(new PublicationCommand(
            List.of(), List.of("DATA_VIEWER"), "DATA_INTERNAL", null));
        AnalyticsPublicLink link = creatorScopedDashboardLink();

        assertThat(scoped.canAccess(link, "2001", "GENERAL", List.of("ROLE_DATA_VIEWER"), null, null)).isTrue();
        assertThat(scoped.canAccess(link, "1152", "GENERAL", List.of("ROLE_USER"), null, null)).isFalse();
    }

    @Test
    void institute_privileged_roles_are_exempt_from_the_department_dimension_only() {
        PublicLinkService scoped = dashboardScopedService(new PublicationCommand(
            List.of("1153"), List.of("DATA_VIEWER"), "DATA_INTERNAL", null));
        AnalyticsPublicLink link = creatorScopedDashboardLink();

        assertThat(scoped.canAccess(
            link, "2001", "GENERAL", List.of("ROLE_INST_DATA_OWNER", "ROLE_DATA_VIEWER"), null, null)).isTrue();
        assertThat(scoped.canAccess(link, "2001", "GENERAL", List.of("ROLE_INST_DATA_OWNER"), null, null)).isFalse();
    }

    @Test
    void published_dashboard_audience_still_enforces_expiry_classification_and_link_controls() {
        AnalyticsPublicLink link = creatorScopedDashboardLink();
        PublicLinkService expired = dashboardScopedService(new PublicationCommand(
            List.of("1153"), List.of(), "DATA_INTERNAL", Instant.now().minusSeconds(60)));
        PublicLinkService secret = dashboardScopedService(new PublicationCommand(
            List.of("1153"), List.of(), "DATA_SECRET", null));

        assertThat(expired.canAccess(link, "1153", "GENERAL", List.of(), null, null)).isFalse();
        assertThat(secret.canAccess(link, "1153", "INTERNAL", List.of(), null, null)).isFalse();
        assertThat(secret.canAccess(link, "1153", "GENERAL", List.of(), null, null)).isTrue();

        link.setPasswordHash(PublicLinkService.hashPassword("share-pass"));
        assertThat(secret.canAccess(link, "1153", "GENERAL", List.of(), null, "wrong")).isFalse();
        assertThat(secret.canAccess(link, "1153", "GENERAL", List.of(), null, "share-pass")).isTrue();
    }

    @Test
    void dashboard_without_published_audience_keeps_the_creator_department_scope() {
        DashboardPublicationService publications = Mockito.mock(DashboardPublicationService.class);
        when(publications.publishedAudience(9L)).thenReturn(Optional.empty());
        PublicLinkService scoped = new PublicLinkService(repository, classificationService, auditService, publications);
        AnalyticsPublicLink link = creatorScopedDashboardLink();

        assertThat(scoped.canAccess(link, "1152", "GENERAL", List.of(), null, null)).isTrue();
        assertThat(scoped.canAccess(link, "1153", "GENERAL", List.of(), null, null)).isFalse();
    }

    private PublicLinkService dashboardScopedService(PublicationCommand audience) {
        DashboardPublicationService publications = Mockito.mock(DashboardPublicationService.class);
        when(publications.publishedAudience(9L)).thenReturn(Optional.of(audience));
        return new PublicLinkService(repository, classificationService, auditService, publications);
    }

    private AnalyticsPublicLink creatorScopedDashboardLink() {
        AnalyticsPublicLink link = link(PublicLinkService.MODEL_DASHBOARD, 9L, "INTERNAL");
        link.setDept("1152");
        return link;
    }

    private AnalyticsPublicLink link(String model, long modelId, String classification) {
        AnalyticsPublicLink link = new AnalyticsPublicLink();
        link.setModel(model);
        link.setModelId(modelId);
        link.setPublicUuid("public-7");
        link.setClassification(classification);
        return link;
    }
}
