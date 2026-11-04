package com.yuzhi.dts.platform.web.rest.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.OdsManagedTargetPolicy;
import org.junit.jupiter.api.Test;

class OdsManagedTargetPolicyRequestTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void readsTheInspectedRelationAnIngestionWriterSends() throws Exception {
        var request = json.readValue("""
            {"dataSourceId":"a0000000-0000-0000-0000-000000000001","targets":[
             {"database":"biadmin","schema":"public","table":"ods_patent_register","relationInspected":true,"objectId":108052}]}
            """, OdsManagedTargetPolicy.Request.class);
        assertThat(request.targets()).containsExactly(
            new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_patent_register", true, 108052L));
    }

    @Test
    void anOlderWriterThatDoesNotInspectKeepsBothFieldsEmpty() throws Exception {
        var request = json.readValue("""
            {"targets":[{"database":"biadmin","schema":"public","table":"ods_patent_register"}]}
            """, OdsManagedTargetPolicy.Request.class);
        assertThat(request.targets()).containsExactly(new OdsManagedTargetPolicy.Target("biadmin", "public", "ods_patent_register"));
        assertThat(request.targets().getFirst().relationInspected()).isNull();
    }
}
