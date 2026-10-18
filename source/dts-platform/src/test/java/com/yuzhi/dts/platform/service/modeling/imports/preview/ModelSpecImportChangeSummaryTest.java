package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class ModelSpecImportChangeSummaryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void reportsAttributeAndFieldChangesWithoutSql() throws Exception {
        JsonNode current = objectMapper.readTree(
            """
            {"name":"预算事实","layer":"DWD","domainId":"d1","idempotencyKey":"k1",
             "fields":[{"name":"id","dataType":"bigint"},{"name":"amount","dataType":"numeric","description":"金额"},
                       {"name":"legacy","dataType":"text"},{"name":"note","dataType":"text","description":"旧"}]}
            """
        );
        JsonNode proposed = objectMapper.readTree(
            """
            {"name":"预算事实","layer":"DWS","domainId":"d1","idempotencyKey":"k2",
             "fields":[{"name":"id","dataType":"bigint"},{"name":"amount","dataType":"numeric(18,2)","description":"金额"},
                       {"name":"note","dataType":"text","description":"新"},{"name":"currency","dataType":"text"}]}
            """
        );

        JsonNode summary = ModelSpecImportChangeSummary.summarize(objectMapper, current, proposed, true);

        assertThat(summary.path("attributes")).extracting(JsonNode::asText).containsExactly("layer");
        assertThat(summary.path("fieldsAdded")).extracting(JsonNode::asText).containsExactly("currency");
        assertThat(summary.path("fieldsRemoved")).extracting(JsonNode::asText).containsExactly("legacy");
        assertThat(summary.path("fieldTypesChanged").get(0).path("name").asText()).isEqualTo("amount");
        assertThat(summary.path("fieldTypesChanged").get(0).path("to").asText()).isEqualTo("numeric(18,2)");
        assertThat(summary.path("fieldsOtherwiseChanged")).extracting(JsonNode::asText).containsExactly("note");
        assertThat(summary.path("implementationChanged").asBoolean()).isTrue();
        assertThat(summary.toString()).doesNotContain("select").doesNotContain("idempotencyKey");
    }

    @Test
    void returnsNullWhenNothingReviewedChangedAndTreatsAbsentAsEmpty() throws Exception {
        JsonNode current = objectMapper.readTree("{\"name\":\"m\",\"sourceRefs\":[],\"fields\":[{\"name\":\"id\",\"dataType\":\"bigint\"}]}");
        JsonNode proposed = objectMapper.readTree("{\"name\":\"m\",\"idempotencyKey\":\"new\",\"fields\":[{\"name\":\"id\",\"dataType\":\"bigint\"}]}");

        assertThat(ModelSpecImportChangeSummary.summarize(objectMapper, current, proposed, false)).isNull();
        assertThat(ModelSpecImportChangeSummary.summarize(objectMapper, current, proposed, true)).isNotNull();
        assertThat(ModelSpecImportChangeSummary.summarize(objectMapper, null, proposed, true)).isNull();
    }
}
