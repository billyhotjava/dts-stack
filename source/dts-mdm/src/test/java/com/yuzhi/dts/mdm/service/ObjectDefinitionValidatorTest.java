package com.yuzhi.dts.mdm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ObjectDefinitionValidatorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DEFINITION = """
        {
          "name":"采购登记","businessKey":"request_code","ownerDepartmentField":"operating_unit","classificationField":"release_level",
          "fields":[
            {"code":"request_code","label":"申请编码","dataType":"STRING","maxLength":64,"required":true},
            {"code":"operating_unit","label":"归口单位","dataType":"STRING","reference":"ORGANIZATION","required":true},
            {"code":"release_level","label":"发布密级","dataType":"STRING","allowedValues":["INTERNAL","SECRET"],"required":false},
            {"code":"amount","label":"金额","dataType":"DECIMAL","required":false,"precision":18,"scale":4,"minValue":"0","maxValue":"150.00"},
            {"code":"count","label":"件数","dataType":"INTEGER","required":false,"minValue":"0"},
            {"code":"status_code","label":"签收状态","dataType":"STRING","required":false,"allowedValues":["READY","SIGNED"]},
            {"code":"acceptance_code","label":"签收单号","dataType":"STRING","required":false,"maxLength":64,"pattern":"^[A-Z0-9-]{1,64}$"},
            {"code":"requested_date","label":"申请日期","dataType":"DATE","required":false,"minValue":"2026-01-01"},
            {"code":"delivered_date","label":"交付日期","dataType":"DATE","required":false}
          ],
          "rules":[
            {"type":"REQUIRED_WHEN","field":"acceptance_code","when":{"field":"status_code","op":"IN","values":["READY","SIGNED"]},"message":" 请填写签收单号 "},
            {"type":"COMPARE","left":"delivered_date","op":"GT","right":"requested_date","message":"交付日期须晚于申请日期"}
          ]
        }
        """;

    @Test
    void normalizesExplicitRolesTypedBoundsAndRuleLiterals() throws Exception {
        Definition result = validated(base());
        assertThat(result.ownerDepartmentField()).isEqualTo("operating_unit");
        assertThat(result.classificationField()).isEqualTo("release_level");
        assertThat(result.minimumClassification()).isEqualTo("INTERNAL");
        assertThat(result.fields().get(3).maxValue()).isEqualTo("150");
        assertThat(result.rules()).hasSize(2);
        assertThat(result.rules().getFirst().message()).isEqualTo(" 请填写签收单号 ");
        assertThat(ObjectDefinitionValidator.matchesPattern("^[A-Z]{2}-[0-9]{2}$", "CT-01")).isTrue();

        ObjectNode body = base();
        var condition = (ObjectNode) body.at("/rules/0/when");
        condition.put("field", "amount").put("op", "EQ").putArray("values").add(12.50);
        assertThat(validated(body).rules().getFirst().when().values()).containsExactly(MAPPER.readTree("\"12.5\""));
    }

    @ParameterizedTest
    @CsvSource({
        "ownerDepartmentField,missing",
        "ownerDepartmentField,request_code",
        "classificationField,missing",
        "classificationField,request_code",
        "classificationField,operating_unit",
        "minimumClassification,unknown",
        "minimumClassification,CONFIDENTIAL"
    })
    void rejectsInvalidFieldRolesAndSecurityOptions(String attribute, String value) throws Exception {
        invalid(base().put(attribute, value));
    }

    @Test
    void rejectsOmittedOrOptionalOwnersAndNonstandardLevels() throws Exception {
        ObjectNode body = base();
        body.remove("ownerDepartmentField");
        invalid(body);
        body = base();
        field(body, 1).put("required", false);
        invalid(body);
        body = base();
        field(body, 2).putArray("allowedValues").add("CONFIDENTIAL").add("秘密");
        invalid(body);
        body.putNull("classificationField");
        assertThat(validated(body).classificationField()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
        "3,precision,0",
        "3,precision,39",
        "3,scale,19",
        "3,scale,-1",
        "0,precision,10"
    })
    void rejectsInvalidPrecisions(int index, String property, int value) throws Exception {
        ObjectNode body = base();
        field(body, index).put(property, value);
        invalid(body);
    }

    @ParameterizedTest
    @CsvSource({
        "3,minValue,not_decimal",
        "3,minValue,151",
        "4,maxValue,0.1",
        "0,maxValue,100",
        "7,minValue,2026-02-30",
        "7,maxValue,2025-12-31"
    })
    void rejectsUnusableTypedBounds(int index, String property, String value) throws Exception {
        ObjectNode body = base();
        field(body, index).put(property, value);
        invalid(body);
    }

    @ParameterizedTest
    @ValueSource(strings = { "(AB)+", "(?:AB){2}", "(AB)?", "(A)\\1", "A(?=B)", "(?<=A)B", "[A-Z" })
    void rejectsUnsupportedPatterns(String pattern) throws Exception {
        ObjectNode body = base();
        field(body, 6).put("pattern", pattern);
        invalid(body);
    }

    @Test
    void requiresEveryEnumOptionToMatchItsPattern() throws Exception {
        ObjectNode body = base();
        var status = field(body, 5).put("maxLength", 32).put("pattern", "^[A-Z]+$");
        assertThat(validated(body).fields().get(5).allowedValues()).containsExactly("READY", "SIGNED");

        status.put("pattern", "^SIGNED$");
        assertThatThrownBy(() -> validated(body)).isInstanceOfSatisfying(MdmApiException.class, failure -> {
            assertThat(failure.code()).isEqualTo("MDM_OBJECT_INVALID_DEFINITION");
            assertThat(failure.getMessage()).contains("status_code");
        });
    }

    @Test
    void limitsPatternAndDefinitionSize() throws Exception {
        ObjectNode body = base();
        field(body, 6).put("maxLength", 257);
        invalid(body);
        body = base();
        field(body, 6).put("pattern", "A".repeat(129));
        invalid(body);
        body = base();
        field(body, 4).put("pattern", ".+");
        invalid(body);
        body = base();
        var fields = body.withArray("fields");
        while (fields.size() <= 100) fields.add(fields.get(0));
        invalid(body);
        body = base();
        var rules = body.withArray("rules");
        while (rules.size() <= 50) rules.add(rules.get(0));
        invalid(body);
    }

    @Test
    void rejectsInvalidRuleOperandsValuesAndMessages() throws Exception {
        ObjectNode body = base();
        ((ObjectNode) body.at("/rules/0/when")).putArray("values").add("UNKNOWN");
        invalid(body);
        body = base();
        ((ObjectNode) body.at("/rules/0/when")).put("field", "acceptance_code");
        invalid(body);
        body = base();
        ((ObjectNode) body.at("/rules/0/when")).put("op", "LT");
        invalid(body);
        body = base();
        ((ObjectNode) body.at("/rules/0/when")).put("op", "EQ");
        invalid(body);
        body = base();
        ((ObjectNode) body.at("/rules/1")).put("right", "status_code");
        invalid(body);
        body = base();
        ((ObjectNode) body.at("/rules/1")).put("op", "IN");
        invalid(body);
        body = base();
        ((ObjectNode) body.at("/rules/0")).put("message", " ");
        invalid(body);
        body = base();
        ((ObjectNode) body.at("/rules/1")).put("message", "甲".repeat(201));
        invalid(body);
    }

    @Test
    void requiresNoValuesForNotEmptyAndAcceptsMissingRules() throws Exception {
        ObjectNode body = base();
        var condition = (ObjectNode) body.at("/rules/0/when");
        condition.put("op", "NOT_EMPTY");
        invalid(body);
        condition.remove("values");
        assertThat(validated(body).rules().getFirst().when().values()).isEmpty();
        body.remove("rules");
        assertThat(validated(body).rules()).isEmpty();
    }

    @Test
    void acceptsConditionalUniquenessForTextAndKeepsCompatibilityChecks() throws Exception {
        Definition previous = validated(base());
        ObjectNode body = base();
        ObjectNode uniqueness = ((ObjectNode) body.at("/rules/0")).deepCopy().put("type", "UNIQUE_WHEN");
        body.withArray("rules").add(uniqueness);
        assertThat(validated(body).rules().getLast().when().values()).hasSize(2);
        incompatible(previous, body);

        uniqueness.put("field", "amount");
        invalid(body);
    }

    @Test
    void normalizesBusinessKeyLiteralsAndLimitsTheConditionValueCount() throws Exception {
        ObjectNode body = base();
        field(body, 0).put("pattern", "^[A-Z0-9-]+$");
        var condition = (ObjectNode) body.at("/rules/0/when");
        condition.put("field", "request_code").put("op", "EQ").putArray("values").add(" req-1 ");
        assertThat(validated(body).rules().getFirst().when().values().getFirst().asText()).isEqualTo("REQ-1");
        condition.putArray("values").add("invalid code");
        invalid(body);
        var values = condition.put("op", "IN").putArray("values");
        for (int index = 0; index <= 100; index++) values.add("REQ-" + index);
        invalid(body);
    }

    @Test
    void acceptsRemovingConstraintsAndReducingTheCasesWhereAFieldIsRequired() throws Exception {
        Definition previous = validated(base());
        ObjectNode candidate = base();
        field(candidate, 3).put("minValue", "-1").put("maxValue", "151");
        field(candidate, 6).remove("pattern");
        var condition = (ObjectNode) candidate.at("/rules/0/when");
        condition.put("op", "EQ").putArray("values").add("SIGNED");
        ((ObjectNode) candidate.at("/rules/1")).put("op", "GE");
        assertThatCode(() -> ObjectDefinitionValidator.requireCompatible(previous, validated(candidate))).doesNotThrowAnyException();
        candidate.remove("rules");
        assertThatCode(() -> ObjectDefinitionValidator.requireCompatible(previous, validated(candidate))).doesNotThrowAnyException();
    }

    @Test
    void rejectsTighteningPublishedRolesBoundsPrecisionPatternsAndRules() throws Exception {
        Definition previous = validated(base());
        ObjectNode candidate = base();
        candidate.putNull("classificationField");
        incompatible(previous, candidate);
        candidate = base();
        field(candidate, 3).put("minValue", "0.1");
        incompatible(previous, candidate);
        candidate = base();
        field(candidate, 3).put("maxValue", "100");
        incompatible(previous, candidate);
        candidate = base();
        field(candidate, 3).put("precision", 19);
        incompatible(previous, candidate);
        candidate = base();
        field(candidate, 3).put("scale", 3);
        incompatible(previous, candidate);
        candidate = base();
        field(candidate, 6).put("pattern", "^[A-Z]{4}$");
        incompatible(previous, candidate);
        candidate = base();
        ((ObjectNode) candidate.at("/rules/0/when")).put("op", "NOT_EMPTY").remove("values");
        incompatible(previous, candidate);
        candidate = base();
        ((ObjectNode) candidate.at("/rules/1")).put("op", "EQ");
        incompatible(previous, candidate);
        candidate = base();
        candidate.withArray("rules").addObject().put("type", "COMPARE").put("left", "requested_date").put("op", "LE")
            .put("right", "requested_date").put("message", "新规则");
        incompatible(previous, candidate);
    }

    @ParameterizedTest
    @ValueSource(strings = { "supplier", "contract", "project" })
    void readsAndValidatesDeliveryRegistration(String file) throws Exception {
        Path path = Path.of("..", "..", "docs", "delivery-v2.2.5", "mdm-object-definitions", file + ".json");
        JsonNode body = MAPPER.readTree(path.toFile());
        Definition definition = MAPPER.treeToValue(body.path("definition"), Definition.class);
        assertThat(ObjectDefinitionValidator.validate(definition).fields()).hasSize(definition.fields().size());
    }

    private static ObjectNode base() throws Exception {
        return (ObjectNode) MAPPER.readTree(DEFINITION);
    }

    private static ObjectNode field(ObjectNode definition, int index) {
        return (ObjectNode) definition.withArray("fields").get(index);
    }

    private static Definition validated(ObjectNode json) throws Exception {
        return ObjectDefinitionValidator.validate(MAPPER.treeToValue(json, Definition.class));
    }

    private static void invalid(ObjectNode input) {
        assertThatThrownBy(() -> validated(input)).isInstanceOfSatisfying(
            MdmApiException.class, error -> assertThat(error.code()).isEqualTo("MDM_OBJECT_INVALID_DEFINITION"));
    }

    private static void incompatible(Definition previous, ObjectNode change) throws Exception {
        Definition next = validated(change);
        assertThatThrownBy(() -> ObjectDefinitionValidator.requireCompatible(previous, next)).isInstanceOfSatisfying(
            MdmApiException.class, error -> assertThat(error.code()).isEqualTo("MDM_OBJECT_INCOMPATIBLE_DEFINITION"));
    }
}
