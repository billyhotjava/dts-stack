package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.UpstreamModelInput;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRelationshipIntentTest {
    private final UUID dimension=UUID.randomUUID();
    private final String checksum="a".repeat(64);
    private Map<String,Object> intent(boolean check,String nullPolicy) {
        return new LinkedHashMap<>(Map.of("dimensionModelSpecId",dimension.toString(),"dimensionRevision",2,"dimensionChecksum",checksum,
            "cardinality","MANY_TO_ONE","keys",List.of(Map.of("factField","customer_id","dimensionField","id")),
            "referenceCheck",check,"nullPolicy",nullPolicy));
    }
    private UpstreamModelInput input() { return new UpstreamModelInput(dimension,2,checksum,5,"b".repeat(64),"model.dts_modeling.dim_customer"); }

    @Test void incompleteDesignKeysCanBeSavedButCannotBecomeAnExecutableRelationship() {
        var raw=intent(true,"FAIL");
        raw.put("keys",List.of(Map.of("factField","","dimensionField","id")));
        var settings=Map.<String,Object>of("relationshipIntents",List.of(raw));
        assertThat(ModelRelationshipIntent.readDraft(settings).getFirst().keys().getFirst().factField()).isEmpty();
        assertThatThrownBy(()->ModelRelationshipIntent.read(settings)).isInstanceOf(IllegalArgumentException.class);
        raw.put("dimensionChecksum","not-a-checksum");
        assertThatThrownBy(()->ModelRelationshipIntent.readDraft(settings)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void aLogicalRelationshipDoesNotInventATestOrAnSqlInput() {
        var logical=ModelRelationshipIntent.read(Map.of("relationshipIntents",List.of(intent(false,"FAIL"))));
        assertThat(ModelRelationshipIntent.columnTests(logical,List.of(),"customer_id",false)).isEmpty();
        assertThat(ModelRelationshipIntent.columnTests(logical,List.of(),"payment_id",true))
            .isEqualTo("        tests:\n          - not_null\n");
    }
    @Test void foreignKeyChecksPinTheActualInputAndTreatNullKeysSeparately() {
        var checks=ModelRelationshipIntent.read(Map.of("relationshipIntents",List.of(intent(true,"IGNORE"))));
        assertThatThrownBy(()->ModelRelationshipIntent.columnTests(checks,List.of(),"customer_id",false))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("维度加工输入");
        String yaml=ModelRelationshipIntent.columnTests(checks,List.of(input()),"customer_id",false);
        assertThat(yaml).contains("relationships:","ref('dim_customer')","field: id").doesNotContain("not_null");
        var required=ModelRelationshipIntent.read(Map.of("relationshipIntents",List.of(intent(true,"FAIL"))));
        assertThat(ModelRelationshipIntent.columnTests(required,List.of(input()),"customer_id",false)).contains("not_null","relationships:");
        var otherVersion=new UpstreamModelInput(dimension,3,"c".repeat(64),6,"d".repeat(64),"model.dts_modeling.dim_customer");
        assertThatThrownBy(()->ModelRelationshipIntent.columnTests(required,List.of(otherVersion),"customer_id",false))
            .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void compositeBusinessRelationshipsAreRetainedWithoutInventingAConcatenatedTestKey() {
        var raw=intent(false,"IGNORE");
        raw.put("keys",List.of(Map.of("factField","customer_id","dimensionField","id"),Map.of("factField","tenant_code","dimensionField","tenant_code")));
        assertThat(ModelRelationshipIntent.read(Map.of("relationshipIntents",List.of(raw))).getFirst().keys()).hasSize(2);
        raw.put("referenceCheck",true);
        assertThatThrownBy(()->ModelRelationshipIntent.read(Map.of("relationshipIntents",List.of(raw))))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("单字段");
    }
}
