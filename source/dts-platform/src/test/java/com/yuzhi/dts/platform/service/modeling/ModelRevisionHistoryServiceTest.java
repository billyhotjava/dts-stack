package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.StoredModelSpec;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.RevisionSnapshot;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ModelRevisionHistoryServiceTest {
    private static final String TENANT = "history";
    private static final UUID MODEL = UUID.randomUUID();
    private static final UUID PLAN = UUID.randomUUID();
    private static final UUID DOMAIN = UUID.randomUUID();
    private final ModelSpecRepository repository = mock(ModelSpecRepository.class);
    private final ModelSpecReader reader = mock(ModelSpecReader.class);
    private final ModelSpecPlanWriteAccessPort plans = mock(ModelSpecPlanWriteAccessPort.class);
    private final ModelSpecDomainReadAccessPort domains = mock(ModelSpecDomainReadAccessPort.class);
    private final ModelSpecSnapshotCodec codec = new ModelSpecSnapshotCodec(new ObjectMapper().findAndRegisterModules());
    private final ModelSpecApplicationService service = new ModelSpecApplicationService(
        repository, null, codec, null, null, domains, plans, null, reader, null, null, Clock.systemUTC(), UUID::randomUUID);

    @BeforeEach
    void currentModelIsVisible() {
        var stored = snapshot(3, DOMAIN);
        var current = reader.read(stored.model());
        when(reader.get(TENANT, MODEL)).thenReturn(current);
        when(plans.canReadPlan(PLAN)).thenReturn(true);
        when(domains.canRead(DOMAIN)).thenReturn(true);
    }

    @Test
    void returnsSavedDefinitionsWithoutAnyLifecycleOrImplementationEvidence() {
        var three = snapshot(3, DOMAIN);
        var two = snapshot(2, DOMAIN);
        when(repository.listRevisionSnapshots(TENANT, MODEL, 3, null, 21)).thenReturn(List.of(three, two));
        var page = service.revisions(TENANT, MODEL, null, 20);
        assertThat(page.currentRevision()).isEqualTo(3);
        assertThat(page.content()).extracting(ModelSpecApplicationService.RevisionSummary::revision).containsExactly(3, 2);
        assertThat(page.content().getFirst().checksum()).isEqualTo("3".repeat(64));
        assertThat(page.content().getFirst().savedAt()).isEqualTo(Instant.parse("2026-11-10T00:00:00Z"));
        assertThat(page.nextBeforeRevision()).isNull();
    }

    @Test
    void usesAStrictRevisionCursorAndOneLookaheadRow() {
        var two = snapshot(2, DOMAIN);
        var one = snapshot(1, DOMAIN);
        when(repository.listRevisionSnapshots(TENANT, MODEL, 3, 3, 2)).thenReturn(List.of(two, one));
        var page = service.revisions(TENANT, MODEL, 3, 1);
        assertThat(page.content()).extracting(ModelSpecApplicationService.RevisionSummary::revision).containsExactly(2);
        assertThat(page.nextBeforeRevision()).isEqualTo(2);
    }

    @Test
    void doesNotRevealAHistoricalRevisionFromAnUnreadableDomain() {
        UUID hidden = UUID.randomUUID();
        var three = snapshot(3, DOMAIN);
        var two = snapshot(2, hidden);
        var one = snapshot(1, DOMAIN);
        when(repository.listRevisionSnapshots(TENANT, MODEL, 3, null, 3)).thenReturn(List.of(three, two, one));
        var page = service.revisions(TENANT, MODEL, null, 2);
        assertThat(page.content()).extracting(ModelSpecApplicationService.RevisionSummary::revision).containsExactly(3);
        assertThat(page.nextBeforeRevision()).isEqualTo(2);
    }

    @Test
    void deniedCurrentModelNeverReadsItsRevisionPage() {
        when(domains.canRead(DOMAIN)).thenReturn(false);
        assertThatThrownBy(() -> service.revisions(TENANT, MODEL, null, 20)).isInstanceOf(ModelSpecException.class);
        verify(repository, never()).listRevisionSnapshots(anyString(), any(), anyInt(), any(), anyInt());
    }

    @Test
    void unavailableHistoryIsNotReportedAsNoVersions() {
        when(repository.listRevisionSnapshots(TENANT, MODEL, 3, null, 21)).thenThrow(new IllegalStateException("history unavailable"));
        assertThatThrownBy(() -> service.revisions(TENANT, MODEL, null, 20)).hasMessage("history unavailable");
    }

    @Test
    void anInvalidStoredSnapshotIsNotSkippedAsAnEmptyPage() {
        var broken = mock(StoredModelSpec.class);
        when(repository.listRevisionSnapshots(TENANT, MODEL, 3, null, 21)).thenReturn(List.of(new RevisionSnapshot(broken, Instant.EPOCH)));
        when(reader.read(broken)).thenThrow(new IllegalStateException("snapshot checksum mismatch"));
        assertThatThrownBy(() -> service.revisions(TENANT, MODEL, null, 20)).hasMessage("snapshot checksum mismatch");
    }

    @Test
    void rejectsUnboundedOrInvalidPagination() {
        for (int limit : List.of(0, -1, 101)) {
            assertThatThrownBy(() -> service.revisions(TENANT, MODEL, null, limit)).isInstanceOf(ModelSpecException.class);
        }
        assertThatThrownBy(() -> service.revisions(TENANT, MODEL, 0, 20)).isInstanceOf(ModelSpecException.class);
        verify(repository, never()).listRevisionSnapshots(anyString(), any(), anyInt(), any(), anyInt());
    }

    private RevisionSnapshot snapshot(int revision, UUID domain) {
        var stored = mock(StoredModelSpec.class);
        when(stored.revision()).thenReturn(revision);
        var view = mock(ModelSpecView.class);
        when(reader.read(stored)).thenReturn(view);
        when(view.id()).thenReturn(MODEL);
        when(view.planId()).thenReturn(PLAN);
        when(view.domainId()).thenReturn(domain);
        when(view.contractVersion()).thenReturn(2);
        when(view.compatibilityMode()).thenReturn(CompatibilityMode.CANONICAL);
        when(view.revision()).thenReturn(revision);
        when(view.checksum()).thenReturn(Integer.toString(revision).repeat(64));
        when(view.status()).thenReturn(ModelStatus.DRAFT);
        when(view.updatedAt()).thenReturn(Instant.parse("2026-11-15T00:00:00Z"));
        return new RevisionSnapshot(stored, Instant.parse("2026-11-10T00:00:00Z"));
    }
}
