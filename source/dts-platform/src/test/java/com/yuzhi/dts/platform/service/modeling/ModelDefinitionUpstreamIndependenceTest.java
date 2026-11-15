package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelDefinitionUpstreamIndependenceTest {
    private static final String TENANT = "tenant";
    private static final UUID UPSTREAM = UUID.randomUUID();
    private static final ModelRevisionRef PIN = new ModelRevisionRef(UPSTREAM, 3);
    private static final String CHECKSUM = "a".repeat(64);
    private static final ModelFieldSourcePreviewService.UpstreamReference INPUT = new ModelFieldSourcePreviewService.UpstreamReference(UPSTREAM, 3, CHECKSUM);
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final CatalogSourceReferenceReadPort catalog = mock(CatalogSourceReferenceReadPort.class);
    private final ModelSpecSourceValidationPort physical = mock(ModelSpecSourceValidationPort.class);
    private final WarehousePlanActorProvider actors = mock(WarehousePlanActorProvider.class);
    private final ModelSpecRepository repository = mock(ModelSpecRepository.class);

    private ModelSpecView upstream() {
        var model = mock(ModelSpecView.class);
        when(model.id()).thenReturn(UPSTREAM);
        when(model.revision()).thenReturn(3);
        when(model.checksum()).thenReturn(CHECKSUM);
        when(model.status()).thenReturn(ModelStatus.DRAFT);
        when(model.contractVersion()).thenReturn(ModelSpecContract.CONTRACT_VERSION);
        when(model.compatibilityMode()).thenReturn(CompatibilityMode.CANONICAL);
        when(model.modelType()).thenReturn(ModelType.FACT);
        when(model.layer()).thenReturn(Layer.DWD);
        when(model.fields()).thenReturn(List.of(new ModelField("id", "BIGINT", false, null, FieldRole.KEY, "SECRET", null, false, null)));
        return model;
    }
    private ModelFieldSourcePreviewService preview() {
        when(actors.currentActor()).thenReturn(new WarehousePlanActorProvider.WarehousePlanActor("alice", "finance"));
        return new ModelFieldSourcePreviewService(catalog, physical, models, actors, repository, new ObjectMapper());
    }
    private ModelFieldSourcePreviewService.Request request(String checksum) {
        return new ModelFieldSourcePreviewService.Request("UPSTREAM_MODEL", null, null, null, null,
            UPSTREAM, 3, checksum, null, null, null, null, ModelType.SUMMARY);
    }
    @Test void readsAuthorizedPinnedDefinitionWithoutAnImplementationOrLifecycleLookup() {
        var model = upstream();
        when(models.revision(TENANT, PIN)).thenReturn(model);
        var result = preview().preview(TENANT, request(CHECKSUM));
        assertThat(result.canAssociate()).isTrue();
        assertThat(result.input()).isEqualTo(INPUT);
        assertThat(result.fields().getFirst().securityLevel()).isEqualTo("SECRET");
        verify(models).revision(TENANT, PIN);
        verifyNoInteractions(physical, catalog);
        verify(models, never()).get(TENANT, UPSTREAM);
    }
    @Test void propagatesPinnedRevisionAuthorizationFailureWithoutReturningFields() {
        var denial = new ModelSpecException("MODEL_SPEC_NOT_FOUND", "not visible", ModelSpecException.Kind.NOT_FOUND);
        when(models.revision(TENANT, PIN)).thenThrow(denial);
        assertThatThrownBy(() -> preview().preview(TENANT, request(CHECKSUM))).isSameAs(denial);
        verifyNoInteractions(physical, catalog);
    }
    @Test void rejectsWrongSnapshotChecksumInsteadOfSilentlySelectingTheCurrentRevision() {
        var model = upstream();
        when(models.revision(TENANT, PIN)).thenReturn(model);
        assertThatThrownBy(() -> preview().preview(TENANT, request("b".repeat(64))))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("版本已变化");
    }
    @Test void designReferencesDoNotFabricateAnExecutableImplementationVersion() {
        assertThat(new ModelFieldSourcePreviewService.UpstreamReference(UPSTREAM, 3, CHECKSUM)).isEqualTo(INPUT);
        assertThatThrownBy(() -> new ModelFieldSourcePreviewService.UpstreamReference(UPSTREAM, 0, CHECKSUM)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModelFieldSourcePreviewService.UpstreamReference(UPSTREAM, 3, "bad")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void responseJsonContainsOnlyTheLogicalIdentityExpectedByTheExistingClient() {
        var mapper = new ObjectMapper();
        var input = mapper.valueToTree(INPUT);
        assertThat(input.size()).isEqualTo(3);
        assertThat(input.path("modelSpecId").asText()).isEqualTo(UPSTREAM.toString());
        assertThat(input.path("revision").asInt()).isEqualTo(3);
        assertThat(input.path("checksum").asText()).isEqualTo(CHECKSUM);
        assertThat(input.has("implementationRevision")).isFalse();
        var physical = mapper.valueToTree(new ModelFieldSourcePreviewService.PhysicalReference(UPSTREAM, "v1"));
        assertThat(physical.size()).isEqualTo(2);
    }

}
