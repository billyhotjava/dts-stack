package com.yuzhi.dts.analytics.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDashboardCardRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsMetricRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenAccessRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenImportRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsSemanticModelRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsTableRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.AnalyticsClassificationClient;
import com.yuzhi.dts.analytics.service.AnalyticsConsumerClassificationService;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.PublicLinkService;
import com.yuzhi.dts.analytics.service.ScreenAiGenerationService;
import com.yuzhi.dts.analytics.service.ScreenAuditService;
import com.yuzhi.dts.analytics.service.ScreenComplianceService;
import com.yuzhi.dts.analytics.service.ScreenEditLockService;
import com.yuzhi.dts.analytics.service.ScreenImportService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService;
import com.yuzhi.dts.analytics.service.ScreenPermissionService;
import com.yuzhi.dts.analytics.service.ScreenServerRenderExportService;
import com.yuzhi.dts.analytics.service.ScreenSpecValidator;
import com.yuzhi.dts.analytics.service.ScreenWarmupService;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;

/** Exercise the real controller and draft classification service for S10DC-186. */
class ScreenResourceUpdateClassificationTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AnalyticsSessionService session = mock(AnalyticsSessionService.class);
    private final AnalyticsScreenRepository screens = mock(AnalyticsScreenRepository.class);
    private final AnalyticsScreenVersionRepository versions = mock(AnalyticsScreenVersionRepository.class);
    private final ScreenPermissionService permissions = mock(ScreenPermissionService.class);
    private final ScreenAuditService audit = mock(ScreenAuditService.class);
    private final AnalyticsClassificationClient client = mock(AnalyticsClassificationClient.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private AnalyticsConsumerClassificationService classification;
    private AnalyticsScreen screen;
    private ScreenResource resource;

    @BeforeEach
    void setup() {
        AnalyticsUser owner = new AnalyticsUser();
        owner.setId(7L);
        screen = new AnalyticsScreen();
        screen.setId(3L);
        screen.setCreatorId(7L);
        screen.setClassification("SECRET");
        screen.setManualClassificationFloor("SECRET");
        screen.setComponentsJson("""
            [{"id":"eqp-gantt","type":"gantt-chart","name":"设备采购甘特",
              "dataSource":{"type":"sql","sqlConfig":{
                "databaseId":"{{DATABASE_ID}}","query":"select * from public.biz_ads_eqp_tracking_board"}}}]
            """);
        request.addHeader("X-DTS-Personnel-Level", "CONFIDENTIAL");
        when(session.resolveUser(request)).thenReturn(Optional.of(owner));
        when(screens.findById(3L)).thenReturn(Optional.of(screen));
        when(permissions.snapshot(eq(screen), eq(owner), any(PlatformContext.class)))
            .thenReturn(ScreenPermissionService.PermissionSnapshot.all());
        classification = new AnalyticsConsumerClassificationService(
            client, mock(AnalyticsCardRepository.class), mock(AnalyticsDashboardCardRepository.class),
            mock(AnalyticsMetricRepository.class), screens, mock(AnalyticsTableRepository.class),
            mock(AnalyticsDatabaseRepository.class), mock(AnalyticsSemanticModelRepository.class), mapper
        );
        resource = new ScreenResource(
            session, screens, mock(AnalyticsScreenAccessRepository.class), versions,
            mock(AnalyticsUserRepository.class), permissions, mock(ScreenOwnershipService.class),
            audit, mock(ScreenEditLockService.class), mock(ScreenWarmupService.class),
            mock(ScreenAiGenerationService.class), mock(ScreenComplianceService.class),
            mock(ScreenServerRenderExportService.class), mock(ScreenSpecValidator.class),
            mock(PublicLinkService.class), classification,
            new ScreenImportService(mock(AnalyticsScreenImportRepository.class), mapper), mapper
        );
    }

    @Test
    void managerCanSetAndClearDisplayOrderWithoutEditingDraftOrPublishing() {
        when(screens.updateDisplayOrder(eq(3L), any())).thenReturn(1);
        assertThat(resource.updateDisplayOrder(3L, mapper.createObjectNode().put("displayOrder", 10), request)
            .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(screens).updateDisplayOrder(3L, 10);
        assertThat(resource.updateDisplayOrder(3L, mapper.createObjectNode().putNull("displayOrder"), request)
            .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(screens).updateDisplayOrder(3L, null);
        verify(screens, never()).findByIdForUpdate(anyLong());
        verify(audit, org.mockito.Mockito.times(2)).log(eq(3L), eq(7L), eq("screen.display_order.update"), any(), any(), any());
        verifyNoInteractions(versions, client);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"displayOrder\":0}", "{\"displayOrder\":1.5}", "{\"displayOrder\":2147483648}"})
    void invalidDisplayOrderIsRejected(String json) throws Exception {
        assertThat(resource.updateDisplayOrder(3L, mapper.readTree(json), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(screens, never()).findByIdForUpdate(anyLong());
        verify(screens, never()).updateDisplayOrder(anyLong(), any());
        verifyNoInteractions(audit);
    }

    @Test
    void nullDisplayOrderBodyIsRejected() {
        assertThat(resource.updateDisplayOrder(3L, null, request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(screens, never()).updateDisplayOrder(anyLong(), any());
        verifyNoInteractions(audit);
    }

    @Test
    void viewerCannotChangeDisplayOrder() {
        when(permissions.snapshot(eq(screen), any(), any(PlatformContext.class))).thenReturn(
            new ScreenPermissionService.PermissionSnapshot(true, false, false, false));
        assertThat(resource.updateDisplayOrder(3L, mapper.createObjectNode().put("displayOrder", 1), request)
            .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(screens, never()).findByIdForUpdate(anyLong());
        verify(screens, never()).updateDisplayOrder(anyLong(), any());
        verifyNoInteractions(audit);
    }

    @Test
    void updateDisplayOrderReturnsNotFoundWhenRowDisappearedConcurrently() {
        when(screens.updateDisplayOrder(3L, 5)).thenReturn(0);
        assertThat(resource.updateDisplayOrder(3L, mapper.createObjectNode().put("displayOrder", 5), request)
            .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(audit);
    }

    @Test
    void ownerCanRaiseUnboundSqlDraftAndPublishWhileExportStaysBlocked() throws Exception {
        when(versions.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var response = resource.updateClassification(3L, mapper.createObjectNode().put("classification", "CONFIDENTIAL"), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Map<?, ?>) response.getBody()).get("classification")).isEqualTo("CONFIDENTIAL");
        assertThat(screen.getManualClassificationFloor()).isEqualTo("CONFIDENTIAL");
        assertThat(screen.getClassification()).isEqualTo("CONFIDENTIAL");
        assertThat(screen.getClassificationSnapshotId()).isNull();
        assertThat(screen.getClassificationSnapshotVersion()).isNull();
        assertThat(mapper.readTree(screen.getClassificationEvidenceJson()).path("status").asText()).isEqualTo("BLOCKED_UNRESOLVED");
        verify(screens).save(screen);
        verify(audit).log(eq(3L), eq(7L), eq("screen.classification.update"), any(), any(), any());
        assertThatThrownBy(() -> classification.requireCurrentScreen(3L)).isInstanceOf(IllegalStateException.class);
        assertThat(resource.publish(3L, mapper.createObjectNode(), request).getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(versions).save(any());
        assertThatThrownBy(() -> classification.requireCurrentScreen(3L)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(client);
    }

    @Test
    void resolvedSourcesStillDeriveTheirEffectiveLevel() {
        screen.setComponentsJson("[]");
        screen.setManualClassificationFloor("INTERNAL");
        when(client.derive(eq("SCREEN"), eq("screen:3"), eq("SECRET"), anyList(), anyString()))
            .thenReturn(new AnalyticsClassificationClient.ClassificationResult(
                "SCREEN", "screen:3", "CONFIDENTIAL", "snapshot-3", 8L, List.of(), "SECRET", List.of()
            ));
        var response = resource.updateClassification(3L, mapper.createObjectNode().put("classification", "SECRET"), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(screen.getClassification()).isEqualTo("CONFIDENTIAL");
        assertThat(screen.getManualClassificationFloor()).isEqualTo("SECRET");
        assertThat(screen.getClassificationSnapshotId()).isEqualTo("snapshot-3");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"SECRET", "invalid"})
    void ownerCanSetALevelAboveTheirOwnClearance(String clearance) {
        request.removeHeader("X-DTS-Personnel-Level");
        if (clearance != null) request.addHeader("X-DTS-Personnel-Level", clearance);
        var response = resource.updateClassification(3L, mapper.createObjectNode().put("classification", "CONFIDENTIAL"), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(screen.getClassification()).isEqualTo("CONFIDENTIAL");
        assertThat(screen.getManualClassificationFloor()).isEqualTo("CONFIDENTIAL");
        verify(screens).save(screen);
        verifyNoInteractions(client);
    }

    @Test
    void stillRejectsDowngradeBeforeDerivingSources() {
        var response = resource.updateClassification(3L, mapper.createObjectNode().put("classification", "INTERNAL"), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(screen.getClassification()).isEqualTo("SECRET");
        verify(screens, never()).save(any());
        verifyNoInteractions(client, audit);
    }

    @Test
    void sameFloorIsAnIdempotentNoop() {
        var response = resource.updateClassification(3L, mapper.createObjectNode().put("classification", "SECRET"), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(screens, never()).save(any());
        verifyNoInteractions(client, audit);
    }

    @Test
    void nonOwnerCannotChangeTheFloor() {
        when(permissions.snapshot(eq(screen), any(AnalyticsUser.class), any(PlatformContext.class)))
            .thenReturn(ScreenPermissionService.PermissionSnapshot.none());
        assertThat(resource.updateClassification(3L, mapper.createObjectNode().put("classification", "CONFIDENTIAL"), request).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);
        verify(screens, never()).save(any());
    }

    @Test
    void platformFailureIsRecordedInsteadOfBlockingTheWrite() throws Exception {
        screen.setComponentsJson("[]");
        when(client.derive(anyString(), anyString(), anyString(), anyList(), anyString()))
            .thenThrow(new AnalyticsClassificationClient.ClassificationContractException("unreachable", new ResourceAccessException("refused")));
        var response = resource.updateClassification(3L, mapper.createObjectNode().put("classification", "CONFIDENTIAL"), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var evidence = mapper.readTree(screen.getClassificationEvidenceJson());
        assertThat(evidence.path("status").asText()).isEqualTo("BLOCKED_SOURCE");
        assertThat(evidence.path("reason").asText()).contains("密级服务暂不可用");
        assertThat(screen.getClassificationSnapshotId()).isNull();
        verify(audit).log(eq(3L), eq(7L), eq("screen.classification.update"), any(), any(), any());
        assertThatThrownBy(() -> classification.requireCurrentScreen(3L)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unauthenticatedRequestIsRejectedBeforeReadingTheScreen() {
        when(session.resolveUser(request)).thenReturn(Optional.empty());
        assertThat(resource.updateClassification(3L, mapper.createObjectNode().put("classification", "CONFIDENTIAL"), request).getStatusCode())
            .isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(screens, never()).findById(anyLong());
        verifyNoInteractions(audit, client);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingOrArchivedScreenIsNotWritable(boolean archived) {
        if (archived) screen.setArchived(true);
        else when(screens.findById(3L)).thenReturn(Optional.empty());
        assertThat(resource.updateClassification(3L, mapper.createObjectNode().put("classification", "CONFIDENTIAL"), request).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
        verify(screens, never()).save(any());
        verifyNoInteractions(audit, client);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "INVALID", "TOP_SECRET"})
    void invalidRequestedLevelDoesNotModifyTheScreen(String value) {
        assertThat(resource.updateClassification(3L, mapper.createObjectNode().put("classification", value), request).getStatusCode())
            .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(screen.getManualClassificationFloor()).isEqualTo("SECRET");
        verify(screens, never()).save(any());
        verifyNoInteractions(audit, client);
    }
}
