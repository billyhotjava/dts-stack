package com.yuzhi.dts.platform.web.rest.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.OdsManagedTargetPolicy;
import java.util.List;
import org.junit.jupiter.api.Test;

class OdsManagedTargetPolicyRequestTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void anOlderWriterThatStillSendsTheInspectedRelationIsAccepted() throws Exception {
        var request = json.readValue("""
            {"dataSourceId":"a0000000-0000-0000-0000-000000000001","targets":[
             {"database":"biadmin","schema":"public","table":"ods_patent_register","relationInspected":true,"objectId":108052}]}
            """, OdsManagedTargetPolicy.Request.class);
        assertThat(request.targets()).containsExactly(
            new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_patent_register", 108052L));
    }

    @Test
    void readsTheTableName() throws Exception {
        var request = json.readValue("""
            {"targets":[{"database":"biadmin","schema":"public","table":"ods_patent_register"}]}
            """, OdsManagedTargetPolicy.Request.class);
        assertThat(request.targets()).containsExactly(new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_patent_register"));
    }

    @Test
    void alwaysEmitsTheInspectedObjectIdOrAnExplicitNull() {
        var nonNullMapper = json.copy().setSerializationInclusion(JsonInclude.Include.NON_NULL);
        var view = new OdsManagedTargetPolicy.TargetDecision(
            "biadmin", "public", "stg_orders", "MODEL_DERIVED", false, false, List.of(), true, false, null
        );
        var table = new OdsManagedTargetPolicy.TargetDecision(
            "biadmin", "public", "ods_orders", "INGESTION_ALLOWED", true, true, List.of(), false, false, 108052L
        );
        assertThat(nonNullMapper.valueToTree(view).path("objectId").isNull()).isTrue();
        assertThat(nonNullMapper.valueToTree(table).path("objectId").asLong()).isEqualTo(108052L);
    }
}
