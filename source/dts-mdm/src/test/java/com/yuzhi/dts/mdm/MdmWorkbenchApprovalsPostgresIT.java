package com.yuzhi.dts.mdm;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = "dts.mdm.service-tokens.dts-platform=it-platform-token")
@AutoConfigureMockMvc
class MdmWorkbenchApprovalsPostgresIT {

    private static final UUID DOMAIN = UUID.fromString("4d99fbff-0262-45fa-886f-a8de6c3eed04");
    private static final UUID OTHER_DOMAIN = UUID.fromString("4cae3c0f-a7ca-4488-bfec-7db3ee7a7446");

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
    JdbcTemplate jdbc;

    @Test
    void workbenchKeepsItsPendingBuiltinTicketWhenOlderExternalTicketsFillTheApprovalList() throws Exception {
        jdbc.update("""
            INSERT INTO mdm_object_definition (object_code, domain_code, domain_id)
            SELECT 'TASK_ITEM_' || item, 'TASK_DOMAIN', ? FROM generate_series(1, 201) AS item
            """, DOMAIN);
        jdbc.update("""
            INSERT INTO mdm_object_definition_version (object_code, version, revision, status, definition, author_id, submitted_at)
            SELECT 'TASK_ITEM_' || item, 1, 2, 'IN_REVIEW', jsonb_build_object('name', '审批对象 ' || item), 'author',
                   TIMESTAMPTZ '2026-12-01 00:00:00Z' + item * INTERVAL '1 second'
              FROM generate_series(1, 201) AS item
            """);
        jdbc.update("""
            INSERT INTO mdm_approval_ticket (id, subject_type, domain_id, object_code, version,
                                            submitted_revision, provider, status, submitter_id, created_at)
            SELECT gen_random_uuid(), 'DEFINITION', ?, 'TASK_ITEM_' || item, 1, 2,
                   CASE WHEN item <= 200 THEN 'EXTERNAL' ELSE 'BUILTIN' END, 'PENDING', 'author',
                   TIMESTAMPTZ '2026-12-01 00:00:00Z' + item * INTERVAL '1 second'
              FROM generate_series(1, 201) AS item
            """, DOMAIN);

        mvc.perform(approvals(DOMAIN, "reviewer", "READ,MODEL_REVIEW"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(200))
            .andExpect(jsonPath("$.data[199].provider").value("EXTERNAL"));
        mvc.perform(approvals(DOMAIN, "reviewer", "READ,MODEL_REVIEW").param("provider", "BUILTIN"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].provider").value("BUILTIN"))
            .andExpect(jsonPath("$.data[0].objectCode").value("TASK_ITEM_201"))
            .andExpect(jsonPath("$.data[0].objectName").value("审批对象 201"));

        mvc.perform(approvals(DOMAIN, "author", "READ,MODEL_REVIEW").param("provider", "BUILTIN"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(approvals(DOMAIN, "reviewer", "READ").param("provider", "BUILTIN"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(approvals(OTHER_DOMAIN, "reviewer", "READ,MODEL_REVIEW").param("provider", "BUILTIN"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(approvals(DOMAIN, "reviewer", "READ,MODEL_REVIEW").param("provider", "EXTERNAL"))
            .andExpect(status().isBadRequest());
        mvc.perform(approvals(DOMAIN, "reviewer", "READ,MODEL_REVIEW").param("scope", "mine").param("provider", "BUILTIN"))
            .andExpect(status().isBadRequest());
    }

    private static MockHttpServletRequestBuilder approvals(UUID domain, String actor, String scopes) {
        return get("/api/internal/mdm/v2/business-domains/{domainId}/approvals", domain)
            .header("X-DTS-Service", "dts-platform")
            .header("X-DTS-Service-Token", "it-platform-token")
            .header("X-DTS-MDM-Domain-Id", domain.toString())
            .header("X-DTS-MDM-Actor", actor)
            .header("X-DTS-MDM-Access", scopes);
    }
}
