package com.yuzhi.dts.platform.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.config.PlatformInboundServiceAuthProperties;
import com.yuzhi.dts.platform.service.services.SvcTokenAuthService;
import jakarta.servlet.FilterChain;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class OdsInternalAuthenticationTest {
    private static final String PATH="/api/internal/modeling/ingestion-targets/structure-policy";
    private static final String RESOLVE_CURRENT_PATH="/api/internal/modeling/ingestion-targets/resolve-current";
    @AfterEach void cleanup(){SecurityContextHolder.clearContext();}
    @Test void exactIngestionPolicyPostRequiresTheMatchingServiceToken() throws Exception {
        assertThat(authenticated("dts-ingestion","POST",PATH,"ingestion-test")).isTrue();
        assertThat(authenticated("dts-ingestion","POST",RESOLVE_CURRENT_PATH,"ingestion-test")).isTrue();
        assertThat(authenticated("dts-ingestion","POST",PATH,"wrong")).isFalse();
        assertThat(authenticated("dts-ingestion","POST",RESOLVE_CURRENT_PATH,"wrong")).isFalse();
        assertThat(authenticated("dts-ingestion","GET",PATH,"ingestion-test")).isFalse();
        assertThat(authenticated("dts-ingestion","GET",RESOLVE_CURRENT_PATH,"ingestion-test")).isFalse();
        assertThat(authenticated("dts-ingestion","POST",PATH+"/extra","ingestion-test")).isFalse();
    }
    @Test void otherServicesCannotUseTheirValidTokenOnThisContract() throws Exception {
        assertThat(authenticated("dts-analytics","POST",PATH,"analytics-test")).isFalse();
        assertThat(authenticated("dts-analytics","POST",RESOLVE_CURRENT_PATH,"analytics-test")).isFalse();
        assertThat(authenticated("dts-admin","POST",PATH,"admin-test")).isFalse();
        assertThat(authenticated("dts-ingestion","POST","/api/internal/modeling/model-specs/delete","ingestion-test")).isFalse();
    }
    private boolean authenticated(String service,String method,String path,String token) throws Exception {
        SecurityContextHolder.clearContext();
        var properties=new PlatformInboundServiceAuthProperties();
        properties.setTrustedServices(Map.of("dts-ingestion","ingestion-test","dts-analytics","analytics-test","dts-admin","admin-test"));
        var filter=new ServiceDependencyAuthenticationFilter(properties,mock(SvcTokenAuthService.class));
        var request=new MockHttpServletRequest(method,path);
        request.addHeader("X-DTS-Service",service);request.addHeader("X-DTS-Service-Token",token);
        filter.doFilter(request,new MockHttpServletResponse(),mock(FilterChain.class));
        var identity=SecurityContextHolder.getContext().getAuthentication();
        return identity!=null && identity.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_SERVICE_INTERNAL"));
    }
}
