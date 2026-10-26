package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.service.ScreenPermissionService.PermissionSnapshot;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class ScreenCardAccessServiceTest {

    private static final String SCREEN_12_WIDGET =
        "{\"queryContext\":{\"source\":\"screen-component\",\"runtimeMeta\":{\"screenId\":12}}}";

    private final ObjectMapper mapper = new ObjectMapper();
    private AnalyticsScreenRepository screenRepository;
    private AnalyticsScreenVersionRepository versionRepository;
    private ScreenPermissionService permissionService;
    private AnalyticsConsumerClassificationService classificationService;
    private ScreenCardAccessService service;
    private AnalyticsUser user;
    private PlatformContext context;

    @BeforeEach
    void setUp() {
        screenRepository = Mockito.mock(AnalyticsScreenRepository.class);
        versionRepository = Mockito.mock(AnalyticsScreenVersionRepository.class);
        permissionService = Mockito.mock(ScreenPermissionService.class);
        classificationService = Mockito.mock(AnalyticsConsumerClassificationService.class);
        service = new ScreenCardAccessService(screenRepository, versionRepository, permissionService, classificationService);
        user = new AnalyticsUser();
        user.setId(5L);
        context = new PlatformContext("D01", "INTERNAL", "ROLE_PTR");
        when(versionRepository.findFirstByScreenIdAndCurrentPublishedTrue(12L)).thenReturn(Optional.empty());
    }

    private JsonNode body(String json) throws Exception {
        return mapper.readTree(json);
    }

    private AnalyticsScreen screen(boolean archived) {
        AnalyticsScreen screen = new AnalyticsScreen();
        screen.setId(12L);
        screen.setClassification("CONFIDENTIAL");
        screen.setArchived(archived);
        return screen;
    }

    @Test
    void screen_id_comes_only_from_a_screen_widget_context() throws Exception {
        assertThat(ScreenCardAccessService.screenIdOf(body(SCREEN_12_WIDGET))).isEqualTo(12L);
        assertThat(ScreenCardAccessService.screenIdOf(body(
            "{\"queryContext\":{\"source\":\"screen-component\",\"runtimeMeta\":{\"screenId\":\"12\"}}}"
        ))).isEqualTo(12L);
        assertThat(ScreenCardAccessService.screenIdOf(body(
            "{\"queryContext\":{\"source\":\"card-page\",\"runtimeMeta\":{\"screenId\":12}}}"
        ))).isNull();
        assertThat(ScreenCardAccessService.screenIdOf(body(
            "{\"queryContext\":{\"source\":\"screen-component\",\"runtimeMeta\":{\"screenId\":0}}}"
        ))).isNull();
        assertThat(ScreenCardAccessService.screenIdOf(body("{\"queryContext\":{\"source\":\"screen-component\"}}"))).isNull();
        assertThat(ScreenCardAccessService.screenIdOf(body("{\"parameters\":[]}"))).isNull();
        assertThat(ScreenCardAccessService.screenIdOf(null)).isNull();
    }

    @Test
    void card_read_by_a_screen_the_caller_can_open_follows_the_screen() throws Exception {
        AnalyticsScreen screen = screen(false);
        when(screenRepository.findById(12L)).thenReturn(Optional.of(screen));
        when(permissionService.snapshot(screen, user, context)).thenReturn(PermissionSnapshot.readOnly());
        when(classificationService.screenReadsCard(screen, null, 7L)).thenReturn(true);

        assertThat(service.readsCardInsideOpenScreen(body(SCREEN_12_WIDGET), 7L, user, context)).isTrue();
    }

    @Test
    void card_the_screen_does_not_read_keeps_the_card_check() throws Exception {
        AnalyticsScreen screen = screen(false);
        when(screenRepository.findById(12L)).thenReturn(Optional.of(screen));
        when(permissionService.snapshot(screen, user, context)).thenReturn(PermissionSnapshot.readOnly());
        when(classificationService.screenReadsCard(screen, null, 99L)).thenReturn(false);

        assertThat(service.readsCardInsideOpenScreen(body(SCREEN_12_WIDGET), 99L, user, context)).isFalse();
    }

    @Test
    void screen_the_caller_cannot_open_keeps_the_card_check() throws Exception {
        AnalyticsScreen screen = screen(false);
        when(screenRepository.findById(12L)).thenReturn(Optional.of(screen));
        when(permissionService.snapshot(screen, user, context)).thenReturn(PermissionSnapshot.none());

        assertThat(service.readsCardInsideOpenScreen(body(SCREEN_12_WIDGET), 7L, user, context)).isFalse();
        verify(classificationService, never()).screenReadsCard(any(), any(), anyLong());
    }

    @Test
    void archived_or_missing_screen_keeps_the_card_check() throws Exception {
        when(screenRepository.findById(12L)).thenReturn(Optional.of(screen(true)));
        assertThat(service.readsCardInsideOpenScreen(body(SCREEN_12_WIDGET), 7L, user, context)).isFalse();

        when(screenRepository.findById(12L)).thenReturn(Optional.empty());
        assertThat(service.readsCardInsideOpenScreen(body(SCREEN_12_WIDGET), 7L, user, context)).isFalse();
        verify(permissionService, never()).snapshot(any(), any(), any(PlatformContext.class));
    }
}
