
package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository.SourceBindingState;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationBoundary;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationBoundary.ClassificationFact;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelSourceClassificationReadTest {
    private final String tenant = "tenant";
    private final UUID plan = UUID.randomUUID(), bindingId = UUID.randomUUID(), tableId = UUID.randomUUID();
    private final ModelSpecRepository models = mock(ModelSpecRepository.class);
    private final CatalogSourceReferenceReadPort sources = mock(CatalogSourceReferenceReadPort.class);
    private final CatalogClassificationBoundary facts = mock(CatalogClassificationBoundary.class);
    private final ModelClassificationPublishGate gate = new ModelClassificationPublishGate(
        mock(ModelSpecApplicationService.class), models, mock(ModelLifecycleRepository.class), sources, facts, new ObjectMapper());
    private void binding(String status) {
        when(models.findSourceBinding(tenant, plan, bindingId)).thenReturn(Optional.of(new SourceBindingState(
            bindingId, "CATALOG_TABLE", tableId.toString(), "v1", status, "{}", "owner", "dept")));
        lenient().when(sources.findDatasetAssetKeyByTableId(tableId)).thenReturn(Optional.of("source:key/schema:s/table:t"));
    }
    @Test void readsCurrentSealedLevelUsingThePublishGatesSourceIdentity() {
        binding("CONFIRMED");
        when(facts.resolve("ASSET", "source:key/schema:s/table:t")).thenReturn(Optional.of(
            new ClassificationFact("ASSET", "source:key/schema:s/table:t", "SECRET", "PROPAGATED")));
        var result = gate.sourceClassification(tenant, plan, bindingId);
        assertThat(result.effectiveLevel()).isEqualTo("SECRET");
        assertThat(result.sourceVersion()).isEqualTo("v1");
        assertThat(result.reasonCodes()).isEmpty();
        verify(facts, never()).sealOrRaise(any());
    }
    @Test void missingOrForeignPlanBindingDoesNotDiscloseAClassification() {
        when(models.findSourceBinding(tenant, plan, bindingId)).thenReturn(Optional.empty());
        var result = gate.sourceClassification(tenant, plan, bindingId);
        assertThat(result.effectiveLevel()).isNull();
        assertThat(result.reasonCodes()).contains("CLASSIFICATION_SOURCE_BINDING_STALE");
        verifyNoInteractions(sources, facts);
    }
    @Test void unconfirmedBindingCannotSupplyAConfirmedFloor() {
        binding("CANDIDATE");
        assertThat(gate.sourceClassification(tenant, plan, bindingId).effectiveLevel()).isNull();
        verifyNoInteractions(sources, facts);
    }
    @Test void pendingPropagationDoesNotBecomeAConfirmedFloor() {
        binding("CONFIRMED");
        when(facts.resolve("ASSET", "source:key/schema:s/table:t")).thenReturn(Optional.of(
            new ClassificationFact("ASSET", "source:key/schema:s/table:t", "SECRET", "PENDING")));
        var result = gate.sourceClassification(tenant, plan, bindingId);
        assertThat(result.effectiveLevel()).isNull();
        assertThat(result.reasonCodes()).contains("CLASSIFICATION_PROPAGATION_PENDING");
    }
}
