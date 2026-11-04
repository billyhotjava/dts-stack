package com.yuzhi.dts.platform.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AuditProperties;
import com.yuzhi.dts.platform.repository.audit.PlatformAuditOutboxRepository;
import com.yuzhi.dts.platform.web.filter.AuditLoggingFilter;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

class PlatformAuditObservedCoverageTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach void authenticate() {
        AuditRequestContext.clear();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "employee", "unused", AuthorityUtils.createAuthorityList("ROLE_EMPLOYEE")));
    }
    @AfterEach void clean() {
        AuditRequestContext.clear();
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @CsvFileSource(resources = "/audit/platform-http-20261104.csv", delimiter = '|', numLinesToSkip = 1)
    void observedRequestsRetainTheirBusinessMeaningOnSuccessAndFailure(
        String method, String uri, String code, String title, String kind, String module, String resource, String target
    ) throws Exception {
        for (int status : new int[] {200, 403, 409, 500}) {
            var storage = mock(PlatformAuditOutboxRepository.class);
            when(storage.enqueue(any())).thenReturn(UUID.randomUUID());
            var config = new AuditProperties();
            config.setEnabled(true);
            config.setTenancyMode(AuditProperties.TenancyMode.SINGLE_TENANT);
            config.setTenantId("observed-coverage");
            var forwarder = new AuditForwarderService(config, storage, mapper, new AuditTenantResolver(config));
            var filter = new AuditLoggingFilter(
                new StaticListableBeanFactory(Map.of("audit", forwarder)).getBeanProvider(AuditForwarderService.class),
                mock(AuditFlowManager.class), false);
            var response = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest(method, uri), response,
                (request, result) -> ((jakarta.servlet.http.HttpServletResponse) result).setStatus(status));
            // Successful directory lookups remain auxiliary; their failures still need accurate evidence.
            if (status == 200 && uri.equals("/api/directory/users/resolve")) {
                verifyNoInteractions(storage);
                continue;
            }
            var command = ArgumentCaptor.forClass(PlatformAuditOutboxRepository.EnqueueCommand.class);
            verify(storage).enqueue(command.capture());
            var body = mapper.readTree(command.getValue().bodyJson());
            assertThat(body.path("buttonCode").asText()).as(uri).isEqualTo(code);
            assertThat(body.path("action").asText()).isEqualTo(title);
            assertThat(body.path("operationType").asText()).isEqualTo(kind);
            assertThat(body.path("module").asText()).isEqualTo(module);
            assertThat(body.path("resourceType").asText()).isEqualTo(resource);
            assertThat(body.path("resourceId").asText("")).isEqualTo(target == null ? "" : target);
            assertThat(body.path("result").asText()).isEqualTo(status == 200 ? "SUCCESS" : "FAILED");
            assertThat(response.getStatus()).isEqualTo(status);
        }
    }

    @Test void postQueriesWithEqualSizeBodiesKeepBothAttempts() throws Exception {
        var storage = mock(PlatformAuditOutboxRepository.class);
        when(storage.enqueue(any())).thenReturn(UUID.randomUUID());
        var config = new AuditProperties();
        config.setEnabled(true);
        config.setTenancyMode(AuditProperties.TenancyMode.SINGLE_TENANT);
        config.setTenantId("observed-coverage");
        var forwarder = new AuditForwarderService(config, storage, mapper, new AuditTenantResolver(config));
        var filter = new AuditLoggingFilter(
            new StaticListableBeanFactory(Map.of("audit", forwarder)).getBeanProvider(AuditForwarderService.class),
            mock(AuditFlowManager.class), false);
        for (String body : new String[] {"{\"model\":\"a\"}", "{\"model\":\"b\"}"}) {
            var request = new MockHttpServletRequest("POST", "/api/modeling/model-specs/upstream-availability");
            request.setContentType("application/json");
            request.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> req.getInputStream().readAllBytes());
        }
        verify(storage, times(2)).enqueue(any());
    }

    @Test void unknownModelRoutesAreNotMistakenForModelIdentifiers() {
        var event = new AuditForwarderService.PendingAuditEvent();
        event.action = "original evidence";
        assertThat(PlatformHttpAuditCatalog.apply("GET", "/api/modeling/model-specs/future-capabilities", event)).isFalse();
        assertThat(PlatformHttpAuditCatalog.apply("POST", "/api/modeling/model-specs/00000001-1111-4111-8111-111111111111/lifecycle", event)).isFalse();
        assertThat(event.action).isEqualTo("original evidence");
        assertThat(event.resourceId).isNull();
    }
}
