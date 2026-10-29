package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenAccess;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenAccessRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ScreenSharingContractTest {
    @Mock AnalyticsScreenAccessRepository grants;
    @Mock AnalyticsScreenRepository screens;

    @ParameterizedTest
    @ValueSource(strings = { "PUBLIC", "INTERNAL", "SECRET", "CONFIDENTIAL" })
    void localFallbackNeverOpensAnUnsharedScreen(String classification) {
        var service = new ScreenPermissionService(grants, screens);
        var result = service.snapshot(screen(classification), user(), new PlatformContext("D01", "CONFIDENTIAL", "ROLE_EMPLOYEE"));
        assertThat(result.canRead()).isFalse();
    }

    @Test
    void localFallbackNeverAddsUnsharedPublicScreensToTheList() {
        lenient().when(screens.findPublicIds()).thenReturn(List.of(7L));
        var service = new ScreenPermissionService(grants, screens);
        assertThat(service.listAccessibleScreenIds(user(), List.of("ROLE_EMPLOYEE"))).isEmpty();
    }

    @Test
    void platformDenialCannotBeBypassedByPublicClassificationInLocalFallback() {
        PlatformPermissionClient client = mock(PlatformPermissionClient.class);
        when(client.check(anyString(), anyString(), anyString(), eq("SCREEN"), eq("7"), anyString(), eq("PUBLIC")))
            .thenReturn(PlatformPermissionClient.PermissionResult.DENIED);
        var service = new ScreenPermissionService(grants, screens, client, true, true);
        assertThat(service.snapshot(screen("PUBLIC"), user(), new PlatformContext("D01", "PUBLIC", "ROLE_EMPLOYEE")).canRead()).isFalse();
    }

    @Test
    void revokingTheOnlyShareRemovesPublicScreenAccess() {
        AnalyticsScreenAccess share = new AnalyticsScreenAccess();
        share.setPermission("VIEWER");
        when(grants.findGrantsForUser(eq(7L), eq("bob"), anyList())).thenReturn(List.of(share), List.of());
        var service = new ScreenPermissionService(grants, screens);
        var context = new PlatformContext("D01", "PUBLIC", "ROLE_EMPLOYEE");
        assertThat(service.snapshot(screen("PUBLIC"), user(), context).canRead()).isTrue();
        assertThat(service.snapshot(screen("PUBLIC"), user(), context).canRead()).isFalse();
    }

    private AnalyticsScreen screen(String classification) {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(7L);
        screen.setCreatorId(1L);
        screen.setClassification(classification);
        return screen;
    }

    private AnalyticsUser user() {
        AnalyticsUser user = new AnalyticsUser();
        user.setId(2L);
        user.setPlatformUsername("bob");
        user.setSuperuser(false);
        return user;
    }
}
