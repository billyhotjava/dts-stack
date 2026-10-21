package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.AdminInboundServiceAuthProperties;
import com.yuzhi.dts.admin.config.AuditIngestProperties;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.service.audit.AuditActionCatalogService;
import com.yuzhi.dts.admin.service.audit.AuditIngestIdempotencyService;
import com.yuzhi.dts.admin.service.audit.AuditOperationKind;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The endpoint can reject a request before a model exists; that failure still needs an audit trail. */
@Testcontainers
class SemanticPublishFailureAuditPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = SemanticPublishAuditPostgresTest.POSTGRES;

    @ParameterizedTest
    @CsvSource({
        "_system:semantic-publish,FAIL,SEMANTIC_CONTRACT_PUBLISH,201",
        "xiezm,FAIL,SEMANTIC_CONTRACT_PUBLISH,201",
        "_system:semantic-publish,SUCCESS,SEMANTIC_CONTRACT_PUBLISH,500",
        "anonymous,FAIL,SEMANTIC_CONTRACT_PUBLISH,422",
        "xiezm,FAIL,SEMANTIC_MODEL_DELETE,500"
    })
    void targetlessFailureIsAcceptedOnlyForAuthenticatedSemanticPublish(String actor, String result, String action, int expected)
        throws Exception {
        try (var context = new AnnotationConfigApplicationContext(SemanticPublishAuditPostgresTest.PersistenceConfig.class)) {
            var mapper = new ObjectMapper();
            Map<String, Object> body = mapper.readValue(Files.readString(Path.of(
                "../dts-analytics/src/test/resources/contracts/admin-audit-ingest/system/semantic-publish.json"
            )), new TypeReference<>() {});
            body.remove("resourceId");
            body.put("actor", actor);
            body.put("result", result);
            body.put("operationCode", action);
            body.put("buttonCode", action);
            var catalog = context.getBean(AuditActionCatalogService.class);
            when(catalog.resolve("analytics", "SEMANTIC_MODEL_DELETE"))
                .thenReturn(Optional.of(new AuditActionCatalogService.ResolvedAction(
                    "analytics", "semantic", "自助BI与语义层", "SEMANTIC_MODEL_DELETE", "删除语义模型",
                    AuditOperationKind.DELETE, "SEMANTIC", false
                )));
            var users = mock(AdminKeycloakUserRepository.class);
            var user = new AdminKeycloakUser();
            user.setUsername("xiezm");
            when(users.findByUsernameIgnoreCase("xiezm")).thenReturn(Optional.of(user));
            var auth = new AdminInboundServiceAuthProperties();
            auth.setTrustedServices(Map.of("dts-analytics", "test-only-semantic-failure-token-144"));
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new AuditIngestResource(
                context.getBean(AuditIngestIdempotencyService.class), new AdminInboundServiceAuthenticator(auth),
                users, new AuditIngestProperties()
            )).build();
            for (int statusCode : expected == 201 ? new int[] {201, 200} : new int[] {expected}) {
                mvc.perform(post("/api/audit-events")
                    .header("X-DTS-Service", "dts-analytics")
                    .header("X-DTS-Service-Token", "test-only-semantic-failure-token-144")
                    .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(body)))
                    .andExpect(status().is(statusCode));
            }
            var jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            assertThat(jdbc.queryForObject("select count(*) from audit_entry", Integer.class)).isEqualTo(expected == 201 ? 1 : 0);
            if (expected == 201) {
                assertThat(jdbc.queryForObject("select actor_id from audit_entry", String.class)).isEqualTo(actor);
                assertThat(jdbc.queryForObject("select count(*) from audit_entry_target", Integer.class)).isZero();
            }
        }
    }
}
