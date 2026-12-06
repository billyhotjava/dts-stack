package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsPublicLink;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsPublicLinkRepository;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.PublicLinkService;
import com.yuzhi.dts.analytics.service.ScreenAuditService;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class PublicCardAndScreenAuthenticationTest {
    private final AnalyticsSessionService sessions = mock(AnalyticsSessionService.class);
    private final AnalyticsPublicLinkRepository links = mock(AnalyticsPublicLinkRepository.class);
    private final AnalyticsCardRepository cards = mock(AnalyticsCardRepository.class);
    private final PublicLinkService permission = new PublicLinkService(links,
            mock(AnalyticsConsumerClassificationService.class), mock(ScreenAuditService.class));
    private final PublicResource resource = new PublicResource(sessions, permission,
            cards, mock(AnalyticsDashboardRepository.class), mock(AnalyticsDashboardCardRepository.class),
            null, null, null, null, null, null, null, null, new ObjectMapper(), null);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @BeforeEach
    void setUp() {
        // A PUBLIC link without department scope: before login was required, forged or absent
        // headers were enough to pass PublicLinkService for these endpoints.
        when(links.findByPublicUuid("card-share")).thenReturn(Optional.of(link(PublicLinkService.MODEL_CARD)));
        when(links.findByPublicUuid("screen-share")).thenReturn(Optional.of(link(PublicLinkService.MODEL_SCREEN)));
        request.addHeader("X-DTS-Personnel-Level", "CONFIDENTIAL");
    }

    private static AnalyticsPublicLink link(String model) {
        AnalyticsPublicLink link = new AnalyticsPublicLink();
        link.setModel(model);
        link.setModelId(7L);
        link.setPublicUuid(model + "-share");
        link.setClassification("PUBLIC");
        return link;
    }

    private ResponseEntity<?> call(int endpoint) {
        return switch (endpoint) {
            case 0 -> resource.card("card-share", request);
            case 1 -> resource.cardQuery("card-share", null, request);
            case 2 -> resource.pivotCardQuery("card-share", null, request);
            case 3 -> resource.screen("screen-share", request);
            case 4 -> resource.publicScreenProjectCockpitOverview("screen-share", null, null, null, null, null, request);
            case 5 -> resource.publicScreenProjectCockpitExecution("screen-share", null, null, null, null, null, request);
            case 6 -> resource.publicScreenProjectCockpitRisk("screen-share", null, null, null, null, null, request);
            case 7 -> resource.publicScreenProjectCockpitTree("screen-share", null, null, null, null, null, request);
            default -> resource.publicScreenProjectCockpitMetricsCompare("screen-share", null, null, null, null, null, request);
        };
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7, 8})
    void anonymousRequestsRequireLoginBeforeReadingLinkOrData(int endpoint) {
        when(sessions.resolveUser(request)).thenReturn(Optional.empty());
        assertThat(call(endpoint).getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(links, cards);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void authenticatedCardRequestsStillGoThroughLinkChecks(int endpoint) {
        when(sessions.resolveUser(request)).thenReturn(Optional.of(new AnalyticsUser()));
        when(cards.findById(7L)).thenReturn(Optional.empty());
        assertThat(call(endpoint).getStatusCode().value()).isEqualTo(404);
    }
}
