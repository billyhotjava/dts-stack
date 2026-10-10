package com.yuzhi.dts.platform.service.modeling.serving;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.repository.modeling.CatalogModelServingProjectionRepository;
import com.yuzhi.dts.platform.repository.modeling.CatalogModelServingProjectionRepository.SyncCandidate;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import com.yuzhi.dts.platform.service.modeling.serving.CatalogModelServingContract.ModelServingProjection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CatalogModelSemanticSyncServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-17T00:00:00Z");
    private static final UUID MODEL_ID = UUID.fromString("30000000-0000-0000-0000-000000000001");

    @Test
    void marksClaimedProjectionSyncedAfterAnalyticsAcceptsIt() {
        CatalogModelServingProjectionRepository repository = mock(CatalogModelServingProjectionRepository.class);
        CatalogModelSemanticPayloadFactory payloadFactory = mock(CatalogModelSemanticPayloadFactory.class);
        AnalyticsSemanticPublishClient client = mock(AnalyticsSemanticPublishClient.class);
        SyncCandidate candidate = candidate(0);
        CatalogModelSemanticContract.PublishPayload payload = mock(CatalogModelSemanticContract.PublishPayload.class);
        when(repository.claimSyncCandidates(any(Integer.class), any(Instant.class), any(java.time.Duration.class)))
            .thenReturn(List.of(candidate));
        when(payloadFactory.create(candidate)).thenReturn(payload);
        when(repository.markSyncSucceeded("tenant-a", MODEL_ID, 7)).thenReturn(true);
        CatalogModelSemanticSyncService service = new CatalogModelSemanticSyncService(
            repository,
            payloadFactory,
            client,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        var result = service.synchronizeOnce();

        verify(client).publish(payload);
        verify(repository).markSyncSucceeded("tenant-a", MODEL_ID, 7);
        assertThat(result).isEqualTo(new CatalogModelSemanticSyncService.SyncResult(1, 1, 0, 0));
    }

    @Test
    void schedulesSixtyMinuteRetryAfterFifthFailure() {
        CatalogModelServingProjectionRepository repository = mock(CatalogModelServingProjectionRepository.class);
        CatalogModelSemanticPayloadFactory payloadFactory = mock(CatalogModelSemanticPayloadFactory.class);
        AnalyticsSemanticPublishClient client = mock(AnalyticsSemanticPublishClient.class);
        SyncCandidate candidate = candidate(4);
        when(repository.claimSyncCandidates(any(Integer.class), any(Instant.class), any(java.time.Duration.class)))
            .thenReturn(List.of(candidate));
        when(payloadFactory.create(candidate)).thenThrow(
            new CatalogModelSemanticPayloadFactory.SemanticPayloadException("CATALOG_MODEL_SEMANTIC_CLASSIFICATION_NOT_READY")
        );
        when(repository.markSyncFailed(
            "tenant-a",
            MODEL_ID,
            7,
            "CATALOG_MODEL_SEMANTIC_CLASSIFICATION_NOT_READY",
            NOW.plusSeconds(3600)
        ))
            .thenReturn(true);
        CatalogModelSemanticSyncService service = new CatalogModelSemanticSyncService(
            repository,
            payloadFactory,
            client,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        var result = service.synchronizeOnce();

        verify(repository).markSyncFailed(
            "tenant-a",
            MODEL_ID,
            7,
            "CATALOG_MODEL_SEMANTIC_CLASSIFICATION_NOT_READY",
            NOW.plusSeconds(3600)
        );
        assertThat(result).isEqualTo(new CatalogModelSemanticSyncService.SyncResult(1, 0, 1, 0));
    }

    @Test
    void stopsSchedulingAfterSixthFailure() {
        CatalogModelServingProjectionRepository repository = mock(CatalogModelServingProjectionRepository.class);
        CatalogModelSemanticPayloadFactory payloadFactory = mock(CatalogModelSemanticPayloadFactory.class);
        AnalyticsSemanticPublishClient client = mock(AnalyticsSemanticPublishClient.class);
        AuditService auditService = mock(AuditService.class);
        SyncCandidate candidate = candidate(5);
        when(repository.claimSyncCandidates(any(Integer.class), any(Instant.class), any(java.time.Duration.class)))
            .thenReturn(List.of(candidate));
        when(payloadFactory.create(candidate)).thenThrow(
            new AnalyticsSemanticPublishClient.SemanticPublishException("ANALYTICS_SEMANTIC_PUBLISH_UNAVAILABLE")
        );
        when(repository.markSyncFailed("tenant-a", MODEL_ID, 7, "ANALYTICS_SEMANTIC_PUBLISH_UNAVAILABLE", null))
            .thenReturn(true);
        CatalogModelSemanticSyncService service = new CatalogModelSemanticSyncService(
            repository,
            payloadFactory,
            client,
            auditService,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        var result = service.synchronizeOnce();

        verify(repository).markSyncFailed(
            "tenant-a",
            MODEL_ID,
            7,
            "ANALYTICS_SEMANTIC_PUBLISH_UNAVAILABLE",
            null
        );
        verify(auditService).auditActionAs(
            eq("scheduler"),
            eq("model-semantic-sync:" + MODEL_ID + ":v7:a6"),
            eq(NOW),
            eq("MODELING_SEMANTIC_SYNC_TERMINAL_FAILURE"),
            eq(AuditStage.FAIL),
            eq(MODEL_ID.toString()),
            argThat(payload ->
                payload instanceof java.util.Map<?, ?> map &&
                "RETRY_EXHAUSTED".equals(map.get("terminalReason")) &&
                "ANALYTICS_SEMANTIC_PUBLISH_UNAVAILABLE".equals(map.get("errorCode"))
            )
        );
        assertThat(result.failed()).isEqualTo(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "ANALYTICS_SEMANTIC_PUBLISH_NOT_CONFIGURED, 60",
        "ANALYTICS_SEMANTIC_PUBLISH_HTTP_401, 60",
        "ANALYTICS_SEMANTIC_PUBLISH_HTTP_403, 60",
        "ANALYTICS_SEMANTIC_PUBLISH_HTTP_400, -1"
    })
    void configurationFailuresRetryWhileOtherClientErrorsStayPermanent(String errorCode, long retryAfterSeconds) {
        CatalogModelServingProjectionRepository repository = mock(CatalogModelServingProjectionRepository.class);
        CatalogModelSemanticPayloadFactory payloadFactory = mock(CatalogModelSemanticPayloadFactory.class);
        AnalyticsSemanticPublishClient client = mock(AnalyticsSemanticPublishClient.class);
        SyncCandidate candidate = candidate(0);
        when(repository.claimSyncCandidates(any(Integer.class), any(Instant.class), any(java.time.Duration.class)))
            .thenReturn(List.of(candidate));
        when(payloadFactory.create(candidate)).thenThrow(new AnalyticsSemanticPublishClient.SemanticPublishException(errorCode));
        Instant expectedNext = retryAfterSeconds < 0 ? null : NOW.plusSeconds(retryAfterSeconds);
        when(repository.markSyncFailed("tenant-a", MODEL_ID, 7, errorCode, expectedNext)).thenReturn(true);

        service(repository, payloadFactory, client).synchronizeOnce();

        verify(repository).markSyncFailed("tenant-a", MODEL_ID, 7, errorCode, expectedNext);
    }

    @Test
    void startupRequeueCoversOnlyConfigurationFailures() {
        CatalogModelServingProjectionRepository repository = mock(CatalogModelServingProjectionRepository.class);
        when(repository.requeueFailedSync(CatalogModelSemanticSyncService.CONFIGURATION_ERROR_CODES)).thenReturn(2);

        int requeued = service(
            repository,
            mock(CatalogModelSemanticPayloadFactory.class),
            mock(AnalyticsSemanticPublishClient.class)
        ).requeueConfigurationFailures();

        assertThat(requeued).isEqualTo(2);
        assertThat(CatalogModelSemanticSyncService.CONFIGURATION_ERROR_CODES).containsExactlyInAnyOrder(
            "ANALYTICS_SEMANTIC_PUBLISH_NOT_CONFIGURED",
            "ANALYTICS_SEMANTIC_PUBLISH_HTTP_401",
            "ANALYTICS_SEMANTIC_PUBLISH_HTTP_403"
        );
    }

    @Test
    void permanentIdentityFailureIsProblemizedWithoutRetryDelay() {
        CatalogModelServingProjectionRepository repository = mock(CatalogModelServingProjectionRepository.class);
        CatalogModelSemanticPayloadFactory payloadFactory = mock(CatalogModelSemanticPayloadFactory.class);
        AnalyticsSemanticPublishClient client = mock(AnalyticsSemanticPublishClient.class);
        SyncCandidate candidate = candidate(0);
        when(repository.claimSyncCandidates(any(Integer.class), any(Instant.class), any(java.time.Duration.class)))
            .thenReturn(List.of(candidate));
        when(payloadFactory.create(candidate)).thenThrow(
            new CatalogModelSemanticPayloadFactory.SemanticPayloadException("CATALOG_MODEL_SEMANTIC_ASSET_IDENTITY_MISMATCH")
        );
        when(repository.markSyncFailed(
            "tenant-a",
            MODEL_ID,
            7,
            "CATALOG_MODEL_SEMANTIC_ASSET_IDENTITY_MISMATCH",
            null
        )).thenReturn(true);
        CatalogModelSemanticSyncService service = service(repository, payloadFactory, client);

        service.synchronizeOnce();

        verify(repository).markSyncFailed(
            "tenant-a",
            MODEL_ID,
            7,
            "CATALOG_MODEL_SEMANTIC_ASSET_IDENTITY_MISMATCH",
            null
        );
    }

    @Test
    void casMissIsReportedAsStaleAndCannotOverwriteNewerVersion() {
        CatalogModelServingProjectionRepository repository = mock(CatalogModelServingProjectionRepository.class);
        CatalogModelSemanticPayloadFactory payloadFactory = mock(CatalogModelSemanticPayloadFactory.class);
        AnalyticsSemanticPublishClient client = mock(AnalyticsSemanticPublishClient.class);
        SyncCandidate candidate = candidate(0);
        CatalogModelSemanticContract.PublishPayload payload = mock(CatalogModelSemanticContract.PublishPayload.class);
        when(repository.claimSyncCandidates(any(Integer.class), any(Instant.class), any(java.time.Duration.class)))
            .thenReturn(List.of(candidate));
        when(payloadFactory.create(candidate)).thenReturn(payload);
        when(repository.markSyncSucceeded("tenant-a", MODEL_ID, 7)).thenReturn(false);
        CatalogModelSemanticSyncService service = service(repository, payloadFactory, client);

        var result = service.synchronizeOnce();

        assertThat(result).isEqualTo(new CatalogModelSemanticSyncService.SyncResult(1, 0, 0, 1));
    }

    private static CatalogModelSemanticSyncService service(
        CatalogModelServingProjectionRepository repository,
        CatalogModelSemanticPayloadFactory payloadFactory,
        AnalyticsSemanticPublishClient client
    ) {
        return new CatalogModelSemanticSyncService(
            repository,
            payloadFactory,
            client,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    private static SyncCandidate candidate(int attempts) {
        ModelServingProjection projection = new ModelServingProjection(
            "tenant-a",
            MODEL_ID,
            CatalogAssetType.SEMANTIC_MODEL,
            "semantic-model:" + MODEL_ID,
            null,
            null,
            7,
            "SYNC_PENDING",
            NOW
        );
        return new SyncCandidate(projection, attempts);
    }
}
