package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
    @Test void sourceIdentifiersAndNumericBudgetsHaveFiniteRepresentations() {
        assertThatThrownBy(() -> new SourceBatch(UUID.randomUUID(),"v1",7,"batch';delete",11,null)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> new Budget(1,1,new BigDecimal("1e100000"),30,1)).isInstanceOf(ModelSpecException.class);
        assertThatThrownBy(() -> new Budget(1,1,BigDecimal.ONE,0,1)).isInstanceOf(IllegalArgumentException.class);
    }
}
