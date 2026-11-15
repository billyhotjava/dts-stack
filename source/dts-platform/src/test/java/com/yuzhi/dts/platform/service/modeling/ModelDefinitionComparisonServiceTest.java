package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ModelDefinitionComparisonServiceTest {
    private static final String TENANT = "comparison";
    private static final UUID MODEL = UUID.randomUUID();
    private static final UUID PLAN = UUID.randomUUID();
    private static final UUID DOMAIN = UUID.randomUUID();
    private final ModelSpecSnapshotCodec codec = new ModelSpecSnapshotCodec(new ObjectMapper().findAndRegisterModules());
    private final ModelSpecRepository repository = mock(ModelSpecRepository.class);
    private final ModelSpecReader reader = mock(ModelSpecReader.class);
    private final ModelSpecPlanWriteAccessPort plans = mock(ModelSpecPlanWriteAccessPort.class);
    private final ModelSpecDomainReadAccessPort domains = mock(ModelSpecDomainReadAccessPort.class);
    private final ModelSpecApplicationService service = new ModelSpecApplicationService(
        repository, null, codec, null, null, domains, plans, null, reader, null, null, Clock.systemUTC(), UUID::randomUUID);

    @BeforeEach
    void authorizeCurrentModel() {
        when(reader.get(TENANT, MODEL)).thenReturn(view(2, "text", "订单编号", DOMAIN));
        when(plans.canReadPlan(PLAN)).thenReturn(true);
        when(domains.canRead(DOMAIN)).thenReturn(true);
    }

    @Test
    void comparesTheExactAuthorizedVersionsAndReturnsTheirChecksums() {
        var from = view(1, "bigint", "订单编号", DOMAIN);
        var to = view(2, "text", "订单编号", DOMAIN);
        when(reader.revision(TENANT, new ModelRevisionRef(MODEL, 1))).thenReturn(from);
        when(reader.revision(TENANT, new ModelRevisionRef(MODEL, 2))).thenReturn(to);
        var comparison = service.compareRevisions(TENANT, MODEL, 1, 2, 0, 20);
        assertThat(comparison.scope()).isEqualTo("DESIGN_DEFINITION");
        assertThat(comparison.fromVersion().checksum()).isEqualTo(from.checksum());
        assertThat(comparison.toVersion().checksum()).isEqualTo(to.checksum());
        assertThat(comparison.differences().content()).anySatisfy(change -> assertThat(change.path()).isEqualTo("/fields/id/dataType"));
        verifyNoInteractions(repository);
    }

    @Test
    void anUnreadableHistoricalDomainDoesNotRevealAComparison() {
        var from = view(1, "bigint", "订单编号", UUID.randomUUID());
        when(reader.revision(TENANT, new ModelRevisionRef(MODEL, 1))).thenReturn(from);
        assertThatThrownBy(() -> service.compareRevisions(TENANT, MODEL, 1, 2, 0, 20))
            .isInstanceOfSatisfying(ModelSpecException.class, failure -> assertThat(failure.kind()).isEqualTo(ModelSpecException.Kind.NOT_FOUND));
        verify(reader, never()).revision(TENANT, new ModelRevisionRef(MODEL, 2));
    }

    @Test
    void aMissingSnapshotCannotBecomeNoDifferencesOrAnAdjacentVersion() {
        when(reader.revision(TENANT, new ModelRevisionRef(MODEL, 1))).thenThrow(
            new ModelSpecException("MODEL_SPEC_NOT_FOUND", "指定修订不存在", ModelSpecException.Kind.NOT_FOUND));
        assertThatThrownBy(() -> service.compareRevisions(TENANT, MODEL, 1, 2, 0, 20)).hasMessage("指定修订不存在");
        verify(reader, never()).revision(TENANT, new ModelRevisionRef(MODEL, 2));
    }

    @Test
    void comparesTheSameRevisionUsingOneSnapshotRead() {
        var from = view(1, "bigint", "订单编号", DOMAIN);
        when(reader.revision(TENANT, new ModelRevisionRef(MODEL, 1))).thenReturn(from);
        var comparison = service.compareRevisions(TENANT, MODEL, 1, 1, 0, 20);
        assertThat(comparison.differences().totalChanges()).isZero();
        verify(reader, times(1)).revision(TENANT, new ModelRevisionRef(MODEL, 1));
    }

    @Test
    void invalidPaginationAndRevisionNumbersFailBeforeAnyRead() {
        assertThatThrownBy(() -> service.compareRevisions(TENANT, MODEL, 0, 2, 0, 20)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> service.compareRevisions(TENANT, MODEL, 1, 0, 0, 20)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> service.compareRevisions(TENANT, MODEL, 1, 2, -1, 20)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> service.compareRevisions(TENANT, MODEL, 1, 2, 0, 101)).isInstanceOf(ModelSpecException.class);
        verifyNoInteractions(reader, repository);
    }

    @Test
    void comparisonProjectionKeepsLabelsAndExcludesLifecycleMetadata() {
        var draft = view(1, "bigint", "订单编号", DOMAIN);
        var published = codec.toLifecycleView(draft, ModelStatus.PUBLISHED, 1, Instant.parse("2026-11-16T00:00:00Z"));
        var definition = codec.definitionForComparison(draft);
        assertThat(definition).isEqualTo(codec.definitionForComparison(published));
        for (String field : List.of("id", "revision", "checksum", "status", "createdAt", "updatedAt", "compatibilityMode", "legacyRefs")) {
            assertThat(definition.has(field)).isFalse();
        }
        assertThat(definition.path("fields").get(0).path("displayName").asText()).isEqualTo("订单编号");
    }

    @Test
    void comparingOrEditingAProjectionNeverChangesTheStoredModelOrItsHash() {
        var draft = view(1, "bigint", "订单编号", DOMAIN);
        String checksum = codec.contentChecksum(draft);
        var projection = (ObjectNode) codec.definitionForComparison(draft);
        projection.put("description", "local comparison value");
        assertThat(codec.contentChecksum(draft)).isEqualTo(checksum);
        assertThat(codec.definitionForComparison(draft).path("description").asText()).isEqualTo("订单设计");
    }

    private ModelSpecView view(int revision, String type, String label, UUID domain) {
        var command = new CreateModelSpecCommand(
            PLAN, domain, ModelType.FACT, Layer.DWD, "dwd_orders", "订单设计", ImplementationMode.DESIGNER_GENERATED,
            "table", null, null, new Grain("一行一个订单", List.of("id")), null, null,
            List.of(new ModelField("id", label, type, false, null, FieldRole.KEY, null, null, false, null)),
            List.of(), List.of(), List.of(), List.of(), List.of(), null, "comparison-test"
        );
        var created = codec.toCreatedView(MODEL, command, Instant.EPOCH);
        return codec.toLifecycleView(created, ModelStatus.DRAFT, revision, Instant.EPOCH.plusSeconds(revision));
    }
}
