package com.yuzhi.dts.platform.service.modeling.imports.reset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelSpecImportResetOrderTest {

    private static final UUID DIM = UUID.randomUUID();
    private static final UUID DWD = UUID.randomUUID();
    private static final UUID DWS = UUID.randomUUID();
    private static final UUID ADS = UUID.randomUUID();

    @Test
    void retiresEveryModelBeforeTheInScopeModelsItReferences() {
        Map<UUID, ModelSpecImportResetService.ScopeRow> scope = new LinkedHashMap<>();
        scope.put(DIM, row(DIM, "dim", Set.of()));
        scope.put(DWD, row(DWD, "dwd", Set.of(DIM)));
        scope.put(DWS, row(DWS, "dws", Set.of(DWD)));
        scope.put(ADS, row(ADS, "ads", Set.of(DWS, DIM, UUID.randomUUID())));
        List<UUID> order = ModelSpecImportResetService.downstreamFirst(scope).stream().map(ModelSpecImportResetService.ScopeRow::modelSpecId).toList();
        assertThat(order).containsExactlyInAnyOrder(DIM, DWD, DWS, ADS);
        assertThat(order.indexOf(ADS)).isLessThan(order.indexOf(DWS));
        assertThat(order.indexOf(DWS)).isLessThan(order.indexOf(DWD));
        assertThat(order.indexOf(DWD)).isLessThan(order.indexOf(DIM));
    }

    @Test
    void referenceCyclesAreRejectedInsteadOfPartiallyRetired() {
        Map<UUID, ModelSpecImportResetService.ScopeRow> scope = new LinkedHashMap<>();
        scope.put(DWD, row(DWD, "dwd", Set.of(DWS)));
        scope.put(DWS, row(DWS, "dws", Set.of(DWD)));
        assertThatThrownBy(() -> ModelSpecImportResetService.downstreamFirst(scope))
            .isInstanceOf(ModelSpecException.class)
            .extracting(error -> ((ModelSpecException) error).code())
            .isEqualTo("MODEL_IMPORT_RESET_REFERENCE_CYCLE");
    }

    private static ModelSpecImportResetService.ScopeRow row(UUID id, String name, Set<UUID> references) {
        return new ModelSpecImportResetService.ScopeRow(id, name, "model.pjm." + name, "PUBLISHED", 1, "c".repeat(64), references);
    }
}
