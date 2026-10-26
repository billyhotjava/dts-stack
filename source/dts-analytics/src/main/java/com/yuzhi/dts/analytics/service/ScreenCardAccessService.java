package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Card and metric widgets inside a screen follow the screen's access, not the card's classification.
 * Screens ignore personnel level (as in 06patch), so a card read from a screen the caller can open is
 * not held to the card's own classification. The card must be one that screen actually reads; a card
 * opened on its own keeps the personnel-level check.
 */
@Service
public class ScreenCardAccessService {

    private static final Logger LOG = LoggerFactory.getLogger(ScreenCardAccessService.class);
    private static final String SCREEN_COMPONENT_SOURCE = "screen-component";

    private final AnalyticsScreenRepository screenRepository;
    private final AnalyticsScreenVersionRepository screenVersionRepository;
    private final ScreenPermissionService screenPermissionService;
    private final AnalyticsConsumerClassificationService classificationService;

    public ScreenCardAccessService(
            AnalyticsScreenRepository screenRepository,
            AnalyticsScreenVersionRepository screenVersionRepository,
            ScreenPermissionService screenPermissionService,
            AnalyticsConsumerClassificationService classificationService) {
        this.screenRepository = screenRepository;
        this.screenVersionRepository = screenVersionRepository;
        this.screenPermissionService = screenPermissionService;
        this.classificationService = classificationService;
    }

    /** True when the query comes from a widget of a screen the caller can open and that screen reads the card. */
    public boolean readsCardInsideOpenScreen(JsonNode queryBody, long cardId, AnalyticsUser user, PlatformContext context) {
        Long screenId = screenIdOf(queryBody);
        if (screenId == null || user == null) {
            return false;
        }
        try {
            AnalyticsScreen screen = screenRepository.findById(screenId).orElse(null);
            if (screen == null || screen.isArchived()) {
                return false;
            }
            if (!screenPermissionService.snapshot(screen, user, context).canRead()) {
                return false;
            }
            AnalyticsScreenVersion published =
                    screenVersionRepository.findFirstByScreenIdAndCurrentPublishedTrue(screenId).orElse(null);
            return classificationService.screenReadsCard(screen, published, cardId);
        } catch (RuntimeException ex) {
            LOG.warn("event=screen_card_access_check_failed screenId={} cardId={} reason={}", screenId, cardId, ex.getMessage());
            return false;
        }
    }

    /** The screen id a screen widget sends as {@code queryContext.runtimeMeta.screenId}. */
    static Long screenIdOf(JsonNode queryBody) {
        if (queryBody == null) {
            return null;
        }
        JsonNode context = queryBody.path("queryContext");
        if (!SCREEN_COMPONENT_SOURCE.equals(context.path("source").asText(null))) {
            return null;
        }
        JsonNode id = context.path("runtimeMeta").path("screenId");
        long value;
        if (id.isIntegralNumber()) {
            value = id.asLong();
        } else if (id.isTextual()) {
            try {
                value = Long.parseLong(id.asText().trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        } else {
            return null;
        }
        return value > 0 ? value : null;
    }
}
