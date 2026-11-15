package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionDiff.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelDefinitionDiffTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void objectPropertyOrderDoesNotCreateFalseDifferences() throws Exception {
        var page = compare("{\"description\":\"same\",\"name\":\"orders\"}", "{\"name\":\"orders\",\"description\":\"same\"}");
        assertThat(page.totalChanges()).isZero();
        assertThat(page.structureReviewRequired()).isFalse();
    }

    @Test
    void descriptionsRemainInformational() throws Exception {
        var page = compare("{\"description\":\"old\"}", "{\"description\":\"new\"}");
        assertThat(page.content()).singleElement().satisfies(change -> {
            assertThat(change.path()).isEqualTo("/description");
            assertThat(change.beforeValue().asText()).isEqualTo("old");
            assertThat(change.afterValue().asText()).isEqualTo("new");
            assertThat(change.attention()).isEmpty();
        });
    }

    @Test
    void fieldReorderingDoesNotPretendThatTypesOrNamesChanged() throws Exception {
        var page = compare("{\"fields\":[{\"name\":\"id\",\"dataType\":\"bigint\"},{\"name\":\"amount\",\"dataType\":\"numeric\"}]}",
            "{\"fields\":[{\"name\":\"amount\",\"dataType\":\"numeric\"},{\"name\":\"id\",\"dataType\":\"bigint\"}]}");
        assertThat(page.content()).singleElement().satisfies(change -> assertThat(change.path()).isEqualTo("/fieldsOrder"));
        assertThat(page.structureReviewRequired()).isTrue();
    }

    @Test
    void removedFieldsRequireAnExplicitStructureReview() throws Exception {
        var page = compare("{\"fields\":[{\"name\":\"id\"},{\"name\":\"amount\"}]}", "{\"fields\":[{\"name\":\"id\"}]}");
        assertThat(page.content()).anySatisfy(change -> {
            assertThat(change.path()).isEqualTo("/fields/amount");
            assertThat(change.kind()).isEqualTo(ChangeKind.REMOVED);
            assertThat(change.attention()).extracting(Attention::code).contains("FIELD_REMOVED");
        });
        assertThat(page.structureReviewRequired()).isTrue();
    }

    @Test
    void typesNullabilityAndClassificationKeepTheirOwnReasons() throws Exception {
        var page = compare("{\"fields\":[{\"name\":\"amount\",\"dataType\":\"numeric(18,2)\",\"nullable\":true,\"securityLevel\":\"L2\"}]}",
            "{\"fields\":[{\"name\":\"amount\",\"dataType\":\"numeric(8,2)\",\"nullable\":false,\"securityLevel\":\"L3\"}]}");
        assertThat(page.totalChanges()).isEqualTo(3);
        assertThat(page.content().stream().flatMap(change -> change.attention().stream())).extracting(Attention::code)
            .contains("FIELD_TYPE_CHANGED", "NULLABILITY_TIGHTENED", "SECURITY_LEVEL_CHANGED");
        assertThat(page.structureReviewRequired()).isTrue();
    }

    @Test
    void requiredNewFieldsExplainTheExistingDataConcern() throws Exception {
        var page = compare("{\"fields\":[]}", "{\"fields\":[{\"name\":\"id\",\"nullable\":false}]}");
        assertThat(page.content()).anySatisfy(change -> {
            assertThat(change.path()).isEqualTo("/fields/id");
            assertThat(change.attention()).extracting(Attention::code).contains("REQUIRED_FIELD_ADDED");
        });
    }

    @Test
    void pinnedInputAndStandardChangesAreVisibleWithoutBuildingAnything() throws Exception {
        var page = compare("{\"dependsOn\":[{\"modelSpecId\":\"upstream\",\"revision\":1}],\"standardBindings\":[{\"fieldName\":\"amount\",\"standardElementVersion\":1}]}",
            "{\"dependsOn\":[{\"modelSpecId\":\"upstream\",\"revision\":2}],\"standardBindings\":[{\"fieldName\":\"amount\",\"standardElementVersion\":2}]}");
        assertThat(page.totalChanges()).isEqualTo(2);
        assertThat(page.content()).allSatisfy(change ->
            assertThat(change.attention()).extracting(Attention::scope).contains(AttentionScope.REFERENCES));
    }

    @Test
    void pagingDoesNotHideAttentionBeyondTheVisiblePage() {
        var before = mapper.createObjectNode().put("description", "old");
        var after = mapper.createObjectNode().put("description", "new");
        ArrayNode oldFields = before.putArray("fields"), newFields = after.putArray("fields");
        for (int i = 0; i < 11; i++) {
            oldFields.addObject().put("name", "field_" + i).put("dataType", "text");
            newFields.addObject().put("name", "field_" + i).put("dataType", "integer");
        }
        var first = ModelDefinitionDiff.between(before, after, 0, 1);
        assertThat(first.totalChanges()).isEqualTo(12);
        assertThat(first.totalAttentionChanges()).isEqualTo(11);
        assertThat(first.content()).singleElement().satisfies(change -> assertThat(change.attention()).isEmpty());
        assertThat(first.structureReviewRequired()).isTrue();
        assertThat(first.nextOffset()).isEqualTo(1);
        var remainder = ModelDefinitionDiff.between(before, after, 1, 100);
        assertThat(remainder.content()).hasSize(11);
        assertThat(remainder.nextOffset()).isNull();
    }

    @Test
    void ambiguousHistoricalFieldNamesCannotBecomeANoChangeResult() throws Exception {
        var duplicate = mapper.readTree("{\"fields\":[{\"name\":\"id\"},{\"name\":\"id\"}]}");
        var valid = mapper.readTree("{\"fields\":[{\"name\":\"id\"}]}");
        assertThatThrownBy(() -> ModelDefinitionDiff.between(duplicate, valid, 0, 20)).isInstanceOf(ModelSpecException.class);
    }

    private Page compare(String before, String after) throws Exception {
        return ModelDefinitionDiff.between(mapper.readTree(before), mapper.readTree(after), 0, 100);
    }
}
