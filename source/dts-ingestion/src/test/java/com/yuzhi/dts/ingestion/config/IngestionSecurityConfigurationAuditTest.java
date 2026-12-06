package com.yuzhi.dts.ingestion.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionHttpAuditOutboxEvent;
import com.yuzhi.dts.ingestion.repository.IngestionHttpAuditOutboxRepository;
import com.yuzhi.dts.ingestion.security.ServiceDependencyAuthenticationFilter;
import com.yuzhi.dts.ingestion.service.audit.IngestionHttpAuditForwarderService;
import com.yuzhi.dts.ingestion.web.filter.IngestionAuditLoggingFilter;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

@SpringJUnitConfig(IngestionSecurityConfigurationAuditTest.TestConfig.class)
@WebAppConfiguration
class IngestionSecurityConfigurationAuditTest {

    private static final String PLATFORM_TOKEN = "platform-to-ingestion-audit-test-token-32";

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private FilterChainProxy springSecurityFilterChain;

    @Autowired
    private FilterRegistrationBean<IngestionAuditLoggingFilter> auditFilterRegistration;

    @Autowired
    private List<IngestionHttpAuditOutboxEvent> recordedOutbox;

    @Autowired
    private ObjectMapper objectMapper;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        recordedOutbox.clear();
        mockMvc = MockMvcBuilders
            .webAppContextSetup(context)
            .apply(springSecurity())
            .build();
    }

    @Test
    void securityFilterChainBootsAndPlacesIngestionAuditBeforeServiceAuthBeforeAnonymous() {
        assertThat(auditFilterRegistration.isEnabled()).isFalse();
        List<SecurityFilterChain> chains = springSecurityFilterChain.getFilterChains();
        assertThat(chains).hasSize(1);
        List<Class<?>> filterClasses = chains.get(0).getFilters().stream().<Class<?>>map(Filter::getClass).toList();
        int auditIdx = filterClasses.indexOf(IngestionAuditLoggingFilter.class);
        int serviceAuthIdx = filterClasses.indexOf(ServiceDependencyAuthenticationFilter.class);
        int anonIdx = filterClasses.indexOf(AnonymousAuthenticationFilter.class);
        assertThat(auditIdx).isGreaterThanOrEqualTo(0);
        assertThat(serviceAuthIdx).isGreaterThan(auditIdx);
        assertThat(anonIdx).isGreaterThan(serviceAuthIdx);
    }

    @Test
    void recordsSingleSixElementOutboxEventAcrossAuthenticatedUnauthenticatedAndErrorStatuses() throws Exception {
        // 1. Authenticated POST /api/tasks -> 201 Created
        mockMvc
            .perform(
                post("/api/tasks")
                    .with(user("alice").roles("ADMIN"))
                    .header("X-Forwarded-For", "10.10.4.11")
                    .with(req -> {
                        req.setLocalAddr("10.88.4.11");
                        return req;
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}")
            )
            .andExpect(status().isCreated());
        Map<String, Object> body201 = assertSingleOutboxPayloadAndClear();
        assertSixElements(body201, "alice", "SUCCESS", 201, "/api/tasks");
        assertThat(body201).containsEntry("operationType", "CREATE").doesNotContainKey("targetIds");

        // 2. ServiceDependencyAuthenticationFilter authenticated POST /api/ingestion/tasks -> 201 Created
        mockMvc
            .perform(
                post("/api/ingestion/tasks")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", PLATFORM_TOKEN)
                    .header("X-DTS-User", "alice")
                    .header("X-DTS-Roles", "ROLE_ADMIN")
                    .header("X-Forwarded-For", "10.10.4.12")
                    .with(req -> {
                        req.setLocalAddr("10.88.4.12");
                        return req;
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}")
            )
            .andExpect(status().isCreated());
        Map<String, Object> bodyService201 = assertSingleOutboxPayloadAndClear();
        assertSixElements(bodyService201, "alice", "SUCCESS", 201, "/api/ingestion/tasks");
        assertThat(bodyService201).containsEntry("operationType", "CREATE").doesNotContainKey("targetIds");

        // 3. Authenticated POST /api/tasks/123/execute extracts targetIds=["123"]
        mockMvc
            .perform(
                post("/api/tasks/123/execute")
                    .with(user("alice").roles("ADMIN"))
                    .header("X-Forwarded-For", "10.10.4.13")
                    .with(req -> {
                        req.setLocalAddr("10.88.4.13");
                        return req;
                    })
            )
            .andExpect(status().isOk());
        Map<String, Object> bodyExec200 = assertSingleOutboxPayloadAndClear();
        assertSixElements(bodyExec200, "alice", "SUCCESS", 200, "/api/tasks/123/execute");
        assertThat(bodyExec200)
            .containsEntry("operationType", "EXECUTE")
            .containsEntry("resourceId", "123")
            .containsEntry("targetIds", List.of("123"));

        // 4. Unauthenticated POST /api/tasks -> 403 Forbidden
        mockMvc
            .perform(
                post("/api/tasks")
                    .header("X-Forwarded-For", "10.10.4.14")
                    .with(req -> {
                        req.setLocalAddr("10.88.4.14");
                        return req;
                    })
            )
            .andExpect(status().isForbidden());
        Map<String, Object> body403 = assertSingleOutboxPayloadAndClear();
        assertSixElements(body403, "unauthenticated", "FAILED", 403, "/api/tasks");
        assertThat(String.valueOf(body403.get("errorReason"))).contains("ACCESS_DENIED");

        // 5. Authenticated 404 Not Found
        mockMvc
            .perform(
                get("/api/tasks/does-not-exist")
                    .with(user("alice").roles("ADMIN"))
                    .header("X-Forwarded-For", "10.10.4.15")
                    .with(req -> {
                        req.setLocalAddr("10.88.4.15");
                        return req;
                    })
            )
            .andExpect(status().isNotFound());
        Map<String, Object> body404 = assertSingleOutboxPayloadAndClear();
        assertSixElements(body404, "alice", "FAILED", 404, "/api/tasks/does-not-exist");
        assertThat(String.valueOf(body404.get("errorReason"))).contains("UNKNOWN_ROUTE");

        // 6. Authenticated 405 Method Not Allowed
        mockMvc
            .perform(
                delete("/api/tasks")
                    .with(user("alice").roles("ADMIN"))
                    .header("X-Forwarded-For", "10.10.4.16")
                    .with(req -> {
                        req.setLocalAddr("10.88.4.16");
                        return req;
                    })
            )
            .andExpect(status().isMethodNotAllowed());
        Map<String, Object> body405 = assertSingleOutboxPayloadAndClear();
        assertSixElements(body405, "alice", "FAILED", 405, "/api/tasks");
        assertThat(String.valueOf(body405.get("errorReason"))).contains("METHOD_NOT_ALLOWED");

        // 7. Authenticated 500 unhandled controller exception
        assertThatThrownBy(() ->
            mockMvc.perform(
                post("/api/tasks/boom")
                    .with(user("alice").roles("ADMIN"))
                    .header("X-Forwarded-For", "10.10.4.17")
                    .with(req -> {
                        req.setLocalAddr("10.88.4.17");
                        return req;
                    })
            )
        ).isInstanceOf(ServletException.class);
        Map<String, Object> body500 = assertSingleOutboxPayloadAndClear();
        assertSixElements(body500, "alice", "FAILED", 500, "/api/tasks/boom");
        assertThat(String.valueOf(body500.get("errorReason")))
            .contains("UNHANDLED_REQUEST_EXCEPTION")
            .doesNotContain("secret-db-err");
    }

    private Map<String, Object> assertSingleOutboxPayloadAndClear() throws Exception {
        assertThat(recordedOutbox).hasSize(1);
        IngestionHttpAuditOutboxEvent event = recordedOutbox.remove(0);
        return objectMapper.readValue(event.getPayloadJson(), new TypeReference<>() {});
    }

    private void assertSixElements(
        Map<String, Object> body,
        String expectedActor,
        String expectedResult,
        int expectedStatus,
        String expectedUri
    ) {
        assertThat(body)
            .containsEntry("producer", "dts-ingestion")
            .containsEntry("sourceSystem", "ingestion")
            .containsEntry("actor", expectedActor)
            .containsEntry("result", expectedResult)
            .containsEntry("httpStatus", expectedStatus)
            .containsEntry("requestUri", expectedUri);
        assertThat(Instant.parse(String.valueOf(body.get("occurredAt")))).isNotNull();
        assertThat(String.valueOf(body.get("clientIp"))).startsWith("10.10.4.");
        assertThat(String.valueOf(body.get("targetIp"))).startsWith("10.88.4.");
        assertThat(String.valueOf(body.get("affectedFeature"))).startsWith("数据接入 / ");
        if ("FAILED".equals(expectedResult)) {
            assertThat(String.valueOf(body.get("errorReason"))).isNotBlank();
        }
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import(SecurityConfiguration.class)
    static class TestConfig {

        @Bean
        IngestionProperties ingestionProperties() {
            IngestionProperties props = new IngestionProperties();
            props.setEnabled(true);
            props.setTrustedServiceTokens(Map.of("dts-platform", PLATFORM_TOKEN));
            return props;
        }

        @Bean
        IngestionAdminAuditProperties ingestionAdminAuditProperties() {
            IngestionAdminAuditProperties props = new IngestionAdminAuditProperties();
            props.setEnabled(true);
            props.setBaseUrl("http://dts-admin:8081");
            props.setServiceToken("ingestion-to-admin-token-0123456789abcdef");
            return props;
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        List<IngestionHttpAuditOutboxEvent> recordedOutbox() {
            return new ArrayList<>();
        }

        @Bean
        IngestionHttpAuditOutboxRepository ingestionHttpAuditOutboxRepository(List<IngestionHttpAuditOutboxEvent> recordedOutbox) {
            IngestionHttpAuditOutboxRepository repo = mock(IngestionHttpAuditOutboxRepository.class);
            when(repo.save(any())).thenAnswer(invocation -> {
                IngestionHttpAuditOutboxEvent row = invocation.getArgument(0);
                recordedOutbox.add(row);
                return row;
            });
            return repo;
        }

        @Bean
        IngestionHttpAuditForwarderService ingestionHttpAuditForwarderService(
            IngestionAdminAuditProperties props,
            IngestionHttpAuditOutboxRepository repo,
            ObjectMapper mapper
        ) {
            return new IngestionHttpAuditForwarderService(props, repo, mapper);
        }

        @Bean
        ProbeTasksController probeTasksController() {
            return new ProbeTasksController();
        }
    }

    @RestController
    static class ProbeTasksController {

        @PostMapping("/api/tasks")
        @ResponseStatus(HttpStatus.CREATED)
        Map<String, Object> createTask() {
            return Map.of("id", 101);
        }

        @PostMapping("/api/ingestion/tasks")
        @ResponseStatus(HttpStatus.CREATED)
        Map<String, Object> createIngestionTask() {
            return Map.of("id", 102);
        }

        @PostMapping("/api/tasks/{id}/execute")
        Map<String, Object> executeTask(@PathVariable String id) {
            return Map.of("executed", id);
        }

        @PostMapping("/api/tasks/boom")
        Map<String, Object> boom() {
            throw new IllegalStateException("secret-db-err");
        }
    }
}
