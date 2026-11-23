package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ModelChangeImpactPolicyTest {
    private final Budget budget=new Budget(1000,1000,BigDecimal.valueOf(10000),30,1);
    private final DateRange november=range("2026-11-01","2026-12-01");

    @Test
    void fullInitializationCannotReplaceTheWholeTableWithAnInputOrOutputSlice() {
        var wholeBatch = new SourceBatch(UUID.randomUUID(), "v1", 8, "batch-10", 10, null);
        var slicedBatch = new SourceBatch(wholeBatch.sourceBindingId(), "v1", 8, "batch-10", 10, november);

        assertThatThrownBy(() -> ModelChangeImpactPolicy.requireSupported(new Request(2, Mode.INITIALIZE, List.of(wholeBatch), november, budget)))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("初始化全量数据不能带日期范围");
        assertThatThrownBy(() -> ModelChangeImpactPolicy.requireSupported(new Request(2, Mode.INITIALIZE, List.of(slicedBatch), null, budget)))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("初始化全量数据不能带日期范围");
        assertThatCode(() -> ModelChangeImpactPolicy.requireSupported(new Request(2, Mode.INITIALIZE, List.of(wholeBatch), null, budget)))
            .doesNotThrowAnyException();
    }

    @Test void existingIncrementalPoliciesCannotManufactureAMissingBusinessKeyConfirmation() {
        var legacy=new Request(2,Mode.INCREMENTAL,List.of(),null,budget);
        assertThatThrownBy(()->ModelChangeImpactPolicy.requireSupported(legacy)).isInstanceOf(ModelSpecException.class)
            .extracting("code").isEqualTo("MODEL_CHANGE_SCOPE_UNSUPPORTED");
        var approved=new Request(2,Mode.INCREMENTAL,List.of(),null,budget,null,false,
            new ChangeIntent(ChangeKind.KEY_STABLE_UPSERTS,List.of(),true));
        assertThatCode(()->ModelChangeImpactPolicy.requireSupported(approved)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @EnumSource(value=ChangeKind.class,names={"VALUE_CORRECTION","DELETE","DIMENSION_CHANGE"})
    void correctionsAndDeletionsRebuildOnlyAnExplicitlyConfirmedCompleteRange(ChangeKind kind) {
        var approved=backfill(november,new ChangeIntent(kind,List.of(november),true),List.of());
        assertThatCode(()->ModelChangeImpactPolicy.requireSupported(approved)).doesNotThrowAnyException();
        var unknown=backfill(november,new ChangeIntent(kind,List.of(november),false),List.of());
        assertThatThrownBy(()->ModelChangeImpactPolicy.requireSupported(unknown)).isInstanceOf(ModelSpecException.class);
        var incremental=new Request(2,Mode.INCREMENTAL,List.of(),null,budget,null,false,approved.changeIntent());
        assertThatThrownBy(()->ModelChangeImpactPolicy.requireSupported(incremental)).isInstanceOf(ModelSpecException.class);
    }

    @Test void movingADetailToAnotherMonthRequiresBothOldAndNewPeriodsWithoutAutomaticExpansion() {
        var december=range("2026-12-01","2027-01-01");
        var moved=new ChangeIntent(ChangeKind.KEY_OR_DATE_CHANGE,List.of(november,december),true);
        assertThatThrownBy(()->ModelChangeImpactPolicy.requireSupported(backfill(november,moved,List.of())))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("不会自行扩大");
        var selected=range("2026-11-01","2027-01-01");
        assertThatCode(()->ModelChangeImpactPolicy.requireSupported(backfill(selected,moved,List.of()))).doesNotThrowAnyException();
        var onlyNew=new ChangeIntent(ChangeKind.KEY_OR_DATE_CHANGE,List.of(december),true);
        assertThatThrownBy(()->ModelChangeImpactPolicy.requireSupported(backfill(selected,onlyNew,List.of())))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("变更前");
    }

    @Test void aSameNamedDateRangeCannotHideADifferentBusinessDateOrFilterOutUnchangedDetails() {
        var wrongField=new DateRange("loaded_on",november.fromInclusive(),november.toExclusive());
        var mismatched=new ChangeIntent(ChangeKind.VALUE_CORRECTION,List.of(wrongField),true);
        assertThatThrownBy(()->ModelChangeImpactPolicy.requireSupported(backfill(november,mismatched,List.of())))
            .isInstanceOf(ModelSpecException.class);
        var changedRows=new SourceBatch(UUID.randomUUID(),"v2",8,"changed-only",10,november);
        var complete=new ChangeIntent(ChangeKind.DELETE,List.of(november),true);
        assertThatThrownBy(()->ModelChangeImpactPolicy.requireSupported(backfill(november,complete,List.of(changedRows))))
            .isInstanceOf(ModelSpecException.class).hasMessageContaining("完整有效输入");
    }

    private Request backfill(DateRange selected,ChangeIntent intent,List<SourceBatch> sources) {
        return new Request(2,Mode.BACKFILL,sources,selected,budget,"已核对受影响期间的完整有效明细",true,intent);
    }
    private static DateRange range(String from,String to) { return new DateRange("business_date",LocalDate.parse(from),LocalDate.parse(to)); }
}
