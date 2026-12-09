package com.yuzhi.dts.mdm;

import static com.yuzhi.dts.mdm.MdmApprovalBuiltinPostgresIT.ACCOUNT;
import static com.yuzhi.dts.mdm.MdmApprovalBuiltinPostgresIT.DEFINITION;
import static com.yuzhi.dts.mdm.MdmApprovalBuiltinPostgresIT.OWNER;
import static com.yuzhi.dts.mdm.MdmApprovalBuiltinPostgresIT.REVIEWER;
import static com.yuzhi.dts.mdm.MdmApprovalBuiltinPostgresIT.assertError;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.APPROVED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.IN_REVIEW;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.REJECTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Version;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** External approval: OA pulls pending tickets and posts decisions; the platform review path is closed for those tickets. */
@Testcontainers
@SpringBootTest(properties = {
    "dts.mdm.approval.provider=EXTERNAL",
    "dts.mdm.service-tokens.dts-approval-gateway=it-gateway-token",
})
@AutoConfigureMockMvc
class MdmApprovalExternalPostgresIT {

    private static final String APPROVALS = "/api/internal/mdm/v2/approvals";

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
    MdmObjectDefinitionService definitions;

    @Autowired
    MdmBusinessRecordService records;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        jdbc.execute("""
            TRUNCATE mdm_approval_ticket, mdm_business_record_version, mdm_business_record,
                     mdm_business_code_counter, mdm_object_definition_version, mdm_object_definition
            """);
    }

    @Test
    void externalSystemPullsPendingTicketsAndItsDecisionIsAppliedOnceAndReplayedSafely() throws Exception {
        var first = submitDefinition(ACCOUNT);
        submitDefinition(new Scope(ACCOUNT.domainId(), "APPROVAL_SECOND"));
        assertError(() -> definitions.approve(ACCOUNT, first.version(), first.revision(), null, "reviewer"), "MDM_APPROVAL_CHANNEL_MISMATCH");
        assertThat(definitionStatus(ACCOUNT)).isEqualTo(IN_REVIEW.name());

        JsonNode page = body(gateway(get(APPROVALS).param("limit", "1")).andExpect(status().isOk()));
        assertThat(page.path("hasMore").asBoolean()).isTrue();
        JsonNode ticket = page.path("items").get(0);
        assertThat(ticket.path("objectCode").asText()).isEqualTo(ACCOUNT.objectCode());
        assertThat(ticket.path("provider").asText()).isEqualTo("EXTERNAL");
        JsonNode next = body(gateway(get(APPROVALS).param("limit", "1").param("after", page.path("nextCursor").asText())));
        assertThat(next.path("items")).singleElement().satisfies(item -> assertThat(item.path("objectCode").asText()).isEqualTo("APPROVAL_SECOND"));
        assertThat(next.path("hasMore").asBoolean()).isFalse();
        gateway(get(APPROVALS).param("limit", "0")).andExpect(status().isBadRequest());

        String decision = APPROVALS + "/" + ticket.path("id").asText() + "/decision";
        gateway(post(decision), Map.of("decision", "APPROVE", "approverId", "author"))
            .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MDM_OBJECT_SELF_REVIEW"));
        var approve = Map.of("decision", "APPROVE", "approverId", "oa-user", "comment", "OA 已批", "externalRef", "OA-2026-001");
        JsonNode decided = body(gateway(post(decision), approve).andExpect(status().isOk()));
        assertThat(decided.path("status").asText()).isEqualTo("APPROVED");
        assertThat(decided.path("externalRef").asText()).isEqualTo("OA-2026-001");
        assertThat(definitionStatus(ACCOUNT)).isEqualTo(APPROVED.name());
        assertThat(jdbc.queryForObject("SELECT reviewer_id FROM mdm_object_definition_version WHERE object_code = ?", String.class,
            ACCOUNT.objectCode())).isEqualTo("oa-user");

        assertThat(body(gateway(post(decision), approve).andExpect(status().isOk())).path("decidedAt").asText())
            .isEqualTo(decided.path("decidedAt").asText());
        gateway(post(decision), Map.of("decision", "REJECT", "approverId", "oa-user", "comment", "改判"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MDM_APPROVAL_ALREADY_DECIDED"));
        gateway(post(APPROVALS + "/" + UUID.randomUUID() + "/decision"), approve).andExpect(status().isNotFound());
        mvc.perform(get(APPROVALS).header("X-DTS-Service", "dts-approval-gateway").header("X-DTS-Service-Token", "wrong"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void externalRejectionOfARecordRequiresAReason() throws Exception {
        var submittedDefinition = submitDefinition(ACCOUNT);
        String definitionTicket = pendingTicketId();
        gateway(post(APPROVALS + "/" + definitionTicket + "/decision"), Map.of("decision", "APPROVE", "approverId", "oa-user"))
            .andExpect(status().isOk());
        definitions.publish(ACCOUNT, submittedDefinition.version(), submittedDefinition.revision() + 1, null, "publisher");

        var values = mapper.createObjectNode().put("account_code", "B-001").put("accounting_unit", "DTS-S100");
        Version draft = records.create(ACCOUNT.domainId(), ACCOUNT.objectCode(), values, "SECRET", UUID.randomUUID(), OWNER);
        Version submitted = records.submit(ACCOUNT.domainId(), ACCOUNT.objectCode(), draft.recordId(), 1, draft.revision(), null, OWNER);
        assertError(() -> records.approve(ACCOUNT.domainId(), ACCOUNT.objectCode(), draft.recordId(), 1, submitted.revision(), null, REVIEWER),
            "MDM_APPROVAL_CHANNEL_MISMATCH");

        String decision = APPROVALS + "/" + pendingTicketId() + "/decision";
        gateway(post(decision), Map.of("decision", "REJECT", "approverId", "oa-user"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MDM_RECORD_INVALID_VALUES"));
        gateway(post(decision), Map.of("decision", "REJECT", "approverId", "oa-user", "comment", "缺少附件")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT status FROM mdm_business_record_version WHERE record_id = ?", String.class, draft.recordId()))
            .isEqualTo(REJECTED.name());
    }

    private com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version submitDefinition(Scope scope) {
        var draft = definitions.register(scope, null, DEFINITION, "author");
        return definitions.submit(scope, draft.version(), draft.revision(), null, "author");
    }

    private String pendingTicketId() throws Exception {
        return body(gateway(get(APPROVALS))).path("items").get(0).path("id").asText();
    }

    private String definitionStatus(Scope scope) {
        return jdbc.queryForObject("SELECT status FROM mdm_object_definition_version WHERE object_code = ?", String.class, scope.objectCode());
    }

    private ResultActions gateway(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-DTS-Service", "dts-approval-gateway").header("X-DTS-Service-Token", "it-gateway-token"));
    }

    private ResultActions gateway(MockHttpServletRequestBuilder request, Map<String, String> body) throws Exception {
        return gateway(request.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString()).path("data");
    }
}
