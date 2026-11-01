package com.yuzhi.dts.platform.web.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AuditProperties;
import com.yuzhi.dts.platform.repository.audit.PlatformAuditOutboxRepository;
import com.yuzhi.dts.platform.service.audit.AuditFlowManager;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService;
import com.yuzhi.dts.platform.service.audit.AuditTenantResolver;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

class GovernancePolicyAuditClassificationTest {
    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    @ParameterizedTest
    @CsvSource({
        "GET,,VIEW,查看模型发布治理策略,QUERY,200", "GET,,VIEW,查看模型发布治理策略,QUERY,403", "GET,,VIEW,查看模型发布治理策略,QUERY,500",
        "GET,/impact,IMPACT,查看治理策略切换影响,QUERY,200", "GET,/impact,IMPACT,查看治理策略切换影响,QUERY,403", "GET,/impact,IMPACT,查看治理策略切换影响,QUERY,500",
        "PUT,,UPDATE,修改模型发布治理策略,UPDATE,200", "PUT,,UPDATE,修改模型发布治理策略,UPDATE,400", "PUT,,UPDATE,修改模型发布治理策略,UPDATE,500"
    })
    void realForwardedEventsHaveRegisteredCodesAndSpecificPolicyTargets(String method, String suffix, String action,
        String title, String kind, int status) throws Exception {
        var properties = new AuditProperties();
        properties.setEnabled(true);
        properties.setTenancyMode(AuditProperties.TenancyMode.SINGLE_TENANT);
        properties.setTenantId("audit-classification-test");
        var outbox = mock(PlatformAuditOutboxRepository.class);
        var mapper = new ObjectMapper();
        var forwarder = new AuditForwarderService(properties, outbox, mapper, new AuditTenantResolver(properties));
        @SuppressWarnings("unchecked")
        var provider = (ObjectProvider<AuditForwarderService>) mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(forwarder);
        var filter = new AuditLoggingFilter(provider, mock(AuditFlowManager.class), false);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("sysadmin", "n/a",
            AuthorityUtils.createAuthorityList("ROLE_SYS_ADMIN")));
        String uri = "/api/internal/modeling/governance-policy" + (suffix == null ? "" : suffix);
        var request = new MockHttpServletRequest(method, uri);
        request.addHeader("Forwarded", "for=192.0.2.7;proto=https");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) ->
            ((jakarta.servlet.http.HttpServletResponse) res).setStatus(status));
        var capture = ArgumentCaptor.forClass(PlatformAuditOutboxRepository.EnqueueCommand.class);
        verify(outbox).enqueue(capture.capture());
        Map<String, Object> body = mapper.readValue(capture.getValue().bodyJson(), new TypeReference<>() {});
        assertThat(body).containsEntry("sourceSystem", "platform")
            .containsEntry("buttonCode", "MODELING_GOVERNANCE_POLICY_" + action)
            .containsEntry("operationCode", "MODELING_GOVERNANCE_POLICY_" + action)
            .containsEntry("summary", title)
            .containsEntry("module", "platform.modeling")
            .containsEntry("resourceType", "model_governance_policy")
            .containsEntry("resourceId", "PLATFORM_DEFAULT")
            .containsEntry("operationType", kind)
            .containsEntry("actor", "sysadmin")
            .containsEntry("clientIp", "192.0.2.7")
            .containsEntry("requestUri", uri)
            .containsEntry("result", status >= 400 ? "FAILED" : "SUCCESS");
        assertThat(body.get("action")).isNotEqualTo("查看modeling");
    }
}
