package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRunPlanContractTest {
    private final Budget budget=new Budget(1000,1000,new BigDecimal("10000"),30,1);
    @Test void trialRequiresAnExplicitHalfOpenDateRange() {
        assertThatThrownBy(() -> new Request(1,Mode.TRIAL,List.of(),null,budget)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> new DateRange("event_date",LocalDate.of(2026,11,2),LocalDate.of(2026,11,2)))
            .isInstanceOf(ModelSpecException.class);
    }
    @Test void rangeReplacementRequiresItsOwnBusinessReason() {
        var range=new DateRange("event_date",LocalDate.of(2026,11,1),LocalDate.of(2026,12,1));
        assertThatThrownBy(() -> new Request(1,Mode.BACKFILL,List.of(),range,budget)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> new Request(1,Mode.BACKFILL,List.of(),range,budget,"仅有更正行还不能替换范围"))
            .isInstanceOf(ModelSpecException.class);
        new Request(1,Mode.BACKFILL,List.of(),range,budget,"已确认本月台账为完整更正数据",true);
    }
    @Test void oneBindingCannotSilentlyCombineDifferentInputBatches() {
        UUID source=UUID.randomUUID();
        var first=new SourceBatch(source,"v1",7,"batch-a",11,null);
        var second=new SourceBatch(source,"v1",7,"batch-b",12,null);
        assertThatThrownBy(() -> new Request(1,Mode.INITIALIZE,List.of(first,second),null,budget)).isInstanceOf(ModelSpecException.class);
    }
    @Test void fileSnapshotOptionIsSignedOnlyWhenExplicitAndSurvivesScopeFreezing() throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var source = new SourceBatch(UUID.randomUUID(), "v1", 7, "batch-a", 11, null);
        var legacy = new Request(1, Mode.INITIALIZE, List.of(source), null, budget);
        var legacyDocument = mapper.valueToTree(legacy);
        assertThat(legacyDocument.has("initializeFromSelectedBatches")).isFalse();
        var restored = mapper.treeToValue(legacyDocument, Request.class);
        assertThat(restored.initializeFromSelectedBatches()).isFalse();
        assertThat(mapper.<com.fasterxml.jackson.databind.JsonNode>valueToTree(restored)).isEqualTo(legacyDocument);
        var model = UUID.randomUUID();
        var optedIn = new Request(1, Mode.INITIALIZE, List.of(source), null, budget,
            null, false, null, List.of(model), true, true).freezeModelSelection(List.of(model));
        assertThat(optedIn.initializeFromSelectedBatches()).isTrue();
        assertThat(optedIn.includeDownstream()).isFalse();
        assertThat(mapper.valueToTree(optedIn).path("initializeFromSelectedBatches").booleanValue()).isTrue();
    }

    @Test void fileSnapshotOptionRequiresInitializationAndASelectedBatch() {
        var source = new SourceBatch(UUID.randomUUID(), "v1", 7, "batch-a", 11, null);
        assertThatThrownBy(() -> new Request(1, Mode.INCREMENTAL, List.of(source), null, budget,
            null, false, null, List.of(), false, true)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> new Request(1, Mode.INITIALIZE, List.of(), null, budget,
            null, false, null, List.of(), false, true)).isInstanceOf(ModelSpecException.class);
    }

    @Test void sourceIdentifiersAndNumericBudgetsHaveFiniteRepresentations() {
        assertThatThrownBy(() -> new SourceBatch(UUID.randomUUID(),"v1",7,"batch';delete",11,null)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> new Budget(1,1,new BigDecimal("1e100000"),30,1)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> new Budget(1,1,BigDecimal.ONE,0,1)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void tableSnapshotIsAllowedForInitializeAndRejectedForIncremental() {
        UUID source = UUID.randomUUID();
        var snapshot = new SourceBatch(source, "v1", 0, "table-snapshot:v1:" + "a".repeat(32), 0, null,
            InputScope.TABLE_SNAPSHOT, 42L, "b".repeat(32));
        new Request(1, Mode.INITIALIZE, List.of(snapshot), null, budget);
        assertThatThrownBy(() -> new Request(1, Mode.INCREMENTAL, List.of(snapshot), null, budget))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("逐键增量");
        assertThatThrownBy(() -> new SourceBatch(source, "v1", 7, "table-snapshot:v1:" + "a".repeat(32), 0, null,
            InputScope.TABLE_SNAPSHOT, 42L, "b".repeat(32)))
            .isInstanceOf(ModelSpecException.class);
    }
}
