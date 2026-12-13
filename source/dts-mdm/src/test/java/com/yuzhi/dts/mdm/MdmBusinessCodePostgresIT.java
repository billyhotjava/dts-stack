package com.yuzhi.dts.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = {"dts.mdm.service-tokens.dts-platform=it-platform-token", "dts.mdm.approval.provider=BUILTIN"})
@AutoConfigureMockMvc
class MdmBusinessCodePostgresIT {

    private static final UUID DOMAIN = UUID.fromString("a4a96b60-5392-4e7d-b235-80dd3648ad01");
    private static final String OBJECTS = "/api/internal/mdm/v2/business-domains/" + DOMAIN + "/objects";
    private static final String OWNER = "owner";
    private static final String REVIEWER = "reviewer";
    private static final String RECORD_EDIT = "READ,RECORD_EDIT";
    private static final String MODEL_EDIT = "READ,MODEL_EDIT";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void assignsCodesPerObjectAndPreservesManualEntry() throws Exception {
        var first = "AUTO_ITEM";
        var second = "AUTO_OTHER";
        var manual = "MANUAL_ITEM";
        JsonNode released = publishDefinition(first, definitionWithCodeRule(" wl- ", 6));
        assertThat(released.at("/definition/codeRule/prefix").asText()).isEqualTo("WL-");
        assertThat(released.at("/definition/codeRule/serialWidth").asInt()).isEqualTo(6);
        publishDefinition(second, definitionWithCodeRule("WL-", 6));
        publishDefinition(manual, definition());

        var sameRequestId = UUID.randomUUID();
        var draftRequest = draftRequest(recordValues("首条记录"), sameRequestId);
        assertCode(created(create(first, draftRequest)), "WL-000001");
        assertCode(created(create(second, draftRequest)), "WL-000001");
        assertCode(created(create(first, draftRequest(recordValues("下一条"), UUID.randomUUID()))), "WL-000002");
        create(manual, draftRequest).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MDM_RECORD_INVALID_VALUES"));
        var manualRequest = draftRequest(recordValues("手工管理").put("item_code", "manual-7"), UUID.randomUUID());
        assertCode(created(create(manual, manualRequest)), "MANUAL-7");
    }

    @Test
    void concurrentRequestsReconcileTheOriginalInputAndAllocateDistinctCodes() throws Exception {
        var object = "AUTO_CONCURRENT";
        publishDefinition(object, definitionWithCodeRule("C-", 2));

        var replayRequest = draftRequest(recordValues("同一请求"), UUID.randomUUID());
        var replays = concurrently(() -> create(object, replayRequest).andReturn(), () -> create(object, replayRequest).andReturn());
        var original = data(replays.first(), 201);
        assertThat(data(replays.second(), 201)).isEqualTo(original);
        assertCode(original, "C-01");

        // The two names are equal after validation, but are distinct original requests.
        var contestedId = UUID.randomUUID();
        var claimed = concurrently(
            () -> create(object, draftRequest(recordValues("同一名称"), contestedId)).andReturn(),
            () -> create(object, draftRequest(recordValues(" 同一名称 "), contestedId)).andReturn()
        );
        var firstWon = claimed.first().getResponse().getStatus() == 201;
        assertCode(data(firstWon ? claimed.first() : claimed.second(), 201), "C-02");
        assertThat(body(firstWon ? claimed.second() : claimed.first(), 409).path("code").asText()).isEqualTo("MDM_RECORD_REQUEST_CONFLICT");

        var independent = concurrently(
            () -> create(object, draftRequest(recordValues("独立请求一"), UUID.randomUUID())).andReturn(),
            () -> create(object, draftRequest(recordValues("独立请求二"), UUID.randomUUID())).andReturn()
        );
        assertThat(new String[] {code(data(independent.first(), 201)), code(data(independent.second(), 201))})
            .containsExactlyInAnyOrder("C-03", "C-04");
        assertThat(recordCount(object)).isEqualTo(4);
        assertCode(created(create(object, draftRequest(recordValues("后续取号"), UUID.randomUUID()))), "C-05");
    }

    @Test
    void invalidUnauthorizedAndRolledBackRequestsDoNotConsumeCodes() throws Exception {
        var object = "AUTO_ROLLBACK";
        publishDefinition(object, definitionWithCodeRule("RB-", 2));
        var valid = draftRequest(recordValues("保留首号"), UUID.randomUUID());
        http(post(records(object)), OWNER, "READ", valid).andExpect(status().isForbidden());
        create(object, draftRequest(mapper.createObjectNode().put("owner_dept", "DTS-S100"), UUID.randomUUID()))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MDM_RECORD_INVALID_VALUES"));
        create(object, draftRequest(recordValues("显式空值").putNull("item_code"), UUID.randomUUID()))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.data.field").value("item_code"));
        create(object, draftRequest(recordValues("客户端试填编码").put("item_code", "OVERRIDE"), UUID.randomUUID()))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MDM_RECORD_INVALID_VALUES"));

        // Fail the first version insert after the record identity has been written.
        jdbc.execute("""
            ALTER TABLE mdm_business_record_version ADD CONSTRAINT reject_rollback_fixture
            CHECK (object_code <> 'AUTO_ROLLBACK' OR record_data ->> 'item_code' <> 'RB-01')
            """);
        try {
            create(object, valid).andExpect(status().isServiceUnavailable());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM mdm_business_record WHERE object_code = ?", Long.class, object))
                .isZero();
        } finally {
            jdbc.execute("ALTER TABLE mdm_business_record_version DROP CONSTRAINT reject_rollback_fixture");
        }

        assertCode(created(create(object, valid)), "RB-01");
        assertCode(created(create(object, draftRequest(recordValues("第二个成功请求"), UUID.randomUUID()))), "RB-02");
    }

    @Test
    void exhaustionPreservesTheLastReplayAndCreatesNoPartialRecord() throws Exception {
        var object = "AUTO_LIMIT";
        publishDefinition(object, definitionWithCodeRule("L-", 1));
        for (int serial = 1; serial < 9; serial++) {
            assertCode(created(create(object, draftRequest(recordValues("可分配编号"), UUID.randomUUID()))), "L-" + serial);
        }
        var lastRequest = draftRequest(recordValues("最后一号"), UUID.randomUUID());
        var last = created(create(object, lastRequest));
        assertCode(last, "L-9");

        var exhausted = draftRequest(recordValues("超出范围"), UUID.randomUUID());
        create(object, exhausted).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MDM_RECORD_CODE_EXHAUSTED"));
        assertThat(created(create(object, lastRequest))).isEqualTo(last);
        assertThat(recordCount(object)).isEqualTo(9);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"prefix\":\"C-\",\"serialWidth\":0}",
        "{\"prefix\":\"C-\",\"serialWidth\":19}",
        "{\"prefix\":\"C-\",\"serialWidth\":6.5}",
        "{\"prefix\":\"C-\",\"serialWidth\":\"6\"}",
        "{\"prefix\":123,\"serialWidth\":6}",
        "{\"prefix\":\"ß-\",\"serialWidth\":6}",
        "{\"prefix\":\"LONG-PREFIX-\",\"serialWidth\":18}"
    })
    void rejectsInvalidRuleInput(String rule) throws Exception {
        var definition = definition().set("codeRule", mapper.readTree(rule));
        http(post(OBJECTS), OWNER, MODEL_EDIT, registration("INVALID_CODE_RULE", definition))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MDM_OBJECT_INVALID_DEFINITION"));
    }

    @Test
    void rejectsAutomaticNumberingWithABusinessKeyPattern() throws Exception {
        var definition = definitionWithCodeRule("C-", 2);
        ((ObjectNode) definition.path("fields").get(0)).put("pattern", "C-[0-9]{2}");
        http(post(OBJECTS), OWNER, MODEL_EDIT, registration("INVALID_CODE_PATTERN", definition))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MDM_OBJECT_INVALID_DEFINITION"));
    }

    @Test
    void onlyUnpublishedDefinitionsCanChangeCodeRule() throws Exception {
        var automatic = "AUTO_RULE";
        var manual = "MANUAL_RULE";
        var draft = register(automatic, definitionWithCodeRule("OLD-", 2));
        var draftPath = definitionVersions(automatic) + "/" + draft.path("version").asInt();
        var updatedRule = versionRevision(draft).set("definition", definitionWithCodeRule("NEW-", 2));
        var updated = data(http(put(draftPath), OWNER, MODEL_EDIT, updatedRule).andReturn(), 200);
        publishDefinitionDraft(automatic, updated);
        publishDefinition(manual, definition());

        http(post(definitionVersions(automatic)), OWNER, MODEL_EDIT, definitionWithCodeRule("DIFF-", 2))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MDM_OBJECT_INCOMPATIBLE_DEFINITION"));
        http(post(definitionVersions(automatic)), OWNER, MODEL_EDIT, definitionWithCodeRule("NEW-", 3))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MDM_OBJECT_INCOMPATIBLE_DEFINITION"));
        http(post(definitionVersions(automatic)), OWNER, MODEL_EDIT, definition())
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MDM_OBJECT_INCOMPATIBLE_DEFINITION"));
        http(post(definitionVersions(manual)), OWNER, MODEL_EDIT, definitionWithCodeRule("NEW-", 2))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MDM_OBJECT_INCOMPATIBLE_DEFINITION"));

        assertCode(created(create(automatic, draftRequest(recordValues("使用已发布规则"), UUID.randomUUID()))), "NEW-01");
        var sameRule = created(http(post(definitionVersions(automatic)), OWNER, MODEL_EDIT, definitionWithCodeRule(" new- ", 2)));
        publishDefinitionDraft(automatic, sameRule);
        assertCode(created(create(automatic, draftRequest(recordValues("重新发布后继续取号"), UUID.randomUUID()))), "NEW-02");
    }

    @Test
    void generatedKeySurvivesEditingRejectionPublicationRetirementAndRestoration() throws Exception {
        var object = "AUTO_LIFECYCLE";
        publishDefinition(object, definitionWithCodeRule("WF-", 3));
        var draft = created(create(object, draftRequest(recordValues("原始草稿"), UUID.randomUUID())));
        assertCode(draft, "WF-001");
        var record = records(object) + "/" + draft.path("recordId").asText();
        var versions = record + "/versions";
        var edits = versionRevision(draft).put("classification", "INTERNAL")
            .set("values", recordValues("修改草稿").put("item_code", "WF-001"));
        var edited = data(http(put(versions + "/1"), OWNER, RECORD_EDIT, edits).andReturn(), 200);
        assertCode(edited, "WF-001");
        var submitted = transition(versions, edited, "submit", OWNER, RECORD_EDIT);
        var reviewDetail = data(http(get(record), REVIEWER, "READ,RECORD_REVIEW", null).andReturn(), 200);
        assertThat(reviewDetail.path("versions")).singleElement().satisfies(version -> {
            assertCode(version, "WF-001");
            assertThat(version.path("status").asText()).isEqualTo("IN_REVIEW");
        });
        var rejected = transition(versions, submitted, "reject", REVIEWER, "READ,RECORD_REVIEW");
        assertCode(rejected, "WF-001");

        var revised = created(http(post(versions), OWNER, RECORD_EDIT,
            draftRequest(recordValues("驳回后修订").put("item_code", "WF-001"), UUID.randomUUID())));
        var published = publishRecord(versions, revised);
        assertCode(published, "WF-001");

        var retire = mapper.createObjectNode().put("baseVersion", published.path("version").asInt())
            .put("requestId", UUID.randomUUID().toString()).put("comment", "结束使用");
        var retired = publishRecord(versions, created(http(post(record + "/retire"), OWNER, RECORD_EDIT, retire)));
        assertThat(data(http(get(record), OWNER, RECORD_EDIT, null).andReturn(), 200).path("recordStatus").asText()).isEqualTo("RETIRED");
        assertCode(created(create(object, draftRequest(recordValues("退役后新增"), UUID.randomUUID()))), "WF-002");

        var restore = retire.deepCopy().put("baseVersion", retired.path("version").asInt()).put("targetVersion", published.path("version").asInt())
            .put("requestId", UUID.randomUUID().toString()).put("comment", "恢复使用");
        var restored = publishRecord(versions, created(http(post(record + "/restore"), OWNER, RECORD_EDIT, restore)));
        var detail = data(http(get(record), OWNER, RECORD_EDIT, null).andReturn(), 200);
        assertCode(restored, "WF-001");
        assertThat(detail.path("businessKey").asText()).isEqualTo("WF-001");
        assertThat(detail.path("recordStatus").asText()).isEqualTo("ACTIVE");
        assertThat(detail.path("versions")).hasSize(4).allSatisfy(version -> assertCode(version, "WF-001"));
        assertThat(recordCount(object)).isEqualTo(2);
    }

    private ObjectNode definition() throws Exception {
        return (ObjectNode) mapper.readTree("""
            {
              "name": "物料",
              "businessKey": "item_code",
              "ownerDepartmentField": "owner_dept",
              "minimumClassification": "INTERNAL",
              "fields": [
                {"code": "item_code", "label": "编码", "dataType": "STRING", "maxLength": 24, "required": true},
                {"code": "item_name", "label": "名称", "dataType": "STRING", "maxLength": 64, "required": true},
                {"code": "owner_dept", "label": "归口部门", "dataType": "STRING", "maxLength": 64, "required": true, "reference": "ORGANIZATION"}
              ]
            }
            """);
    }

    private ObjectNode definitionWithCodeRule(String prefix, int serialWidth) throws Exception {
        var result = definition();
        result.putObject("codeRule").put("prefix", prefix).put("serialWidth", serialWidth);
        return result;
    }

    private JsonNode register(String object, ObjectNode definition) throws Exception {
        return created(http(post(OBJECTS), OWNER, MODEL_EDIT, registration(object, definition)));
    }

    private ObjectNode registration(String object, JsonNode definition) {
        return mapper.createObjectNode().put("objectCode", object).set("definition", definition);
    }

    private JsonNode publishDefinition(String object, ObjectNode definition) throws Exception {
        return publishDefinitionDraft(object, register(object, definition));
    }

    private JsonNode publishDefinitionDraft(String object, JsonNode draft) throws Exception {
        var versions = definitionVersions(object);
        var submitted = transition(versions, draft, "submit", OWNER, MODEL_EDIT);
        var approved = transition(versions, submitted, "approve", REVIEWER, "READ,MODEL_REVIEW");
        return transition(versions, approved, "publish", OWNER, "READ,MODEL_PUBLISH");
    }

    private JsonNode publishRecord(String versions, JsonNode draft) throws Exception {
        var submitted = transition(versions, draft, "submit", OWNER, RECORD_EDIT);
        var approved = transition(versions, submitted, "approve", REVIEWER, "READ,RECORD_REVIEW");
        return transition(versions, approved, "publish", OWNER, "READ,RECORD_PUBLISH");
    }

    private JsonNode transition(String versions, JsonNode previous, String action, String actor, String scopes) throws Exception {
        var request = versionRevision(previous).put("comment", "S15 " + action);
        return data(http(post(versions + "/" + previous.path("version").asInt() + "/" + action), actor, scopes, request).andReturn(), 200);
    }

    private ObjectNode recordValues(String name) {
        return mapper.createObjectNode().put("item_name", name).put("owner_dept", "DTS-S100");
    }

    private ObjectNode draftRequest(ObjectNode values, UUID requestId) {
        return mapper.createObjectNode().put("classification", "INTERNAL").put("requestId", requestId.toString()).set("values", values);
    }

    private ObjectNode versionRevision(JsonNode previous) {
        return mapper.createObjectNode().put("revision", previous.path("revision").asLong());
    }

    private ResultActions create(String object, ObjectNode request) throws Exception {
        return http(post(records(object)), OWNER, RECORD_EDIT, request);
    }

    private long recordCount(String object) throws Exception {
        return data(http(get(records(object)), OWNER, RECORD_EDIT, null).andReturn(), 200).path("total").asLong();
    }

    private ResultActions http(MockHttpServletRequestBuilder request, String actor, String scopes, JsonNode body) throws Exception {
        request.header("X-DTS-Service", "dts-platform").header("X-DTS-Service-Token", "it-platform-token")
            .header("X-DTS-MDM-Actor", actor).header("X-DTS-MDM-Access", scopes).header("X-DTS-MDM-Domain-Id", DOMAIN.toString())
            .header("X-DTS-MDM-Max-Data-Level", "SECRET").header("X-DTS-MDM-Institute-Wide", "true");
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(body));
        }
        return mvc.perform(request);
    }

    private JsonNode created(ResultActions result) throws Exception {
        return data(result.andReturn(), 201);
    }

    private JsonNode data(MvcResult result, int expectedStatus) throws Exception {
        return body(result, expectedStatus).path("data");
    }

    private JsonNode body(MvcResult result, int expectedStatus) throws Exception {
        var response = result.getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(expectedStatus);
        return mapper.readTree(response.getContentAsByteArray());
    }

    private static String records(String object) {
        return OBJECTS + "/" + object + "/records";
    }

    private static String definitionVersions(String object) {
        return OBJECTS + "/" + object + "/definition/versions";
    }

    private static void assertCode(JsonNode record, String expected) {
        assertThat(code(record)).isEqualTo(expected);
    }

    private static String code(JsonNode record) {
        return record.at("/values/item_code").asText();
    }

    private static Requests concurrently(Callable<MvcResult> first, Callable<MvcResult> second) throws Exception {
        var ready = new CountDownLatch(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> startTogether(ready, first));
            var b = executor.submit(() -> startTogether(ready, second));
            return new Requests(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
        }
    }

    private static MvcResult startTogether(CountDownLatch ready, Callable<MvcResult> request) throws Exception {
        ready.countDown();
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        return request.call();
    }

    private record Requests(MvcResult first, MvcResult second) {}
}
