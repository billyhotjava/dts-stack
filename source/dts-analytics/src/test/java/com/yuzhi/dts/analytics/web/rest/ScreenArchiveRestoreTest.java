package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.PublicLinkService;
import com.yuzhi.dts.analytics.service.ScreenAuditService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class ScreenArchiveRestoreTest {
    private final AnalyticsSessionService session = mock(AnalyticsSessionService.class);
    private final AnalyticsScreenRepository screens = mock(AnalyticsScreenRepository.class);
    private final AnalyticsScreenVersionRepository versions = mock(AnalyticsScreenVersionRepository.class);
    private final ScreenOwnershipService grants = mock(ScreenOwnershipService.class);
    private final PublicLinkService publicLinks = mock(PublicLinkService.class);
    private final ScreenAuditService audit = mock(ScreenAuditService.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final AnalyticsScreen screen = new AnalyticsScreen();
    private final ScreenResource resource = new ScreenResource(session, screens, null, versions, null,
            null, grants, audit, null, null, null, null, null, null, publicLinks, null, null, new ObjectMapper());

    @BeforeEach
    void setUp() {
        AnalyticsUser owner = new AnalyticsUser();
        owner.setId(9L);
        owner.setPlatformUsername("screen-owner");
        when(session.resolveUser(request)).thenReturn(Optional.of(owner));
        screen.setId(4L);
        screen.setCreatorId(9L);
        screen.setName("年度工作大屏");
        screen.setArchived(true);
        screen.setComponentsJson("[]");
        when(screens.findByIdForUpdate(4L)).thenReturn(Optional.of(screen));
    }

    @Test
    void restoreKeepsTheDraftAndDoesNotKeepTheOldPublicationOrGrants() {
        assertThat(resource.restoreArchived(4L, request).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(screen.isArchived()).isFalse();
        assertThat(screen.getComponentsJson()).isEqualTo("[]");
        verify(versions).clearCurrentPublished(4L);
        verify(publicLinks).delete(PublicLinkService.MODEL_SCREEN, 4L);
        verify(grants).removeAllGrants(4L);
        verify(grants).createGrant(4L, "USER", "screen-owner", "OWNER", 9L);
        verify(audit).log(eq(4L), eq(9L), eq("screen.restore"), any(), any(), any());
        assertThat(resource.restoreArchived(4L, request).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(versions, times(1)).clearCurrentPublished(4L);
    }

    @Test
    void listingUsesCallerIdAndCannotRestoreAnotherCreatorsScreen() {
        when(screens.findAllByCreatorIdAndArchivedTrueOrderByUpdatedAtDesc(9L)).thenReturn(List.of(screen));
        assertThat(resource.listArchived(request).getBody()).asString().contains("年度工作大屏");
        verify(screens).findAllByCreatorIdAndArchivedTrueOrderByUpdatedAtDesc(9L);
        screen.setCreatorId(10L);
        assertThat(resource.restoreArchived(4L, request).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(screen.isArchived()).isTrue();
        verifyNoInteractions(versions, grants, publicLinks, audit);
    }
}
