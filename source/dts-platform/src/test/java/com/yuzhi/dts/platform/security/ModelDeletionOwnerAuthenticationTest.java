package com.yuzhi.dts.platform.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.config.PlatformInboundServiceAuthProperties;
import com.yuzhi.dts.platform.service.services.SvcTokenAuthService;
import jakarta.servlet.FilterChain;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContextHolder;

class ModelDeletionOwnerAuthenticationTest {
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @Test void existenceAndReceiptCleanupAreRestrictedToTheIngestionOwner() throws Exception {
        String exists="/api/internal/modeling/model-specs/existence",receipt="/api/catalog/lineage/ingestion-tasks/7/receipt";
        assertThat(authenticated("dts-ingestion","POST",exists,"ingestion-test")).isTrue();
        assertThat(authenticated("dts-ingestion","GET",exists,"ingestion-test")).isFalse();
        assertThat(authenticated("dts-ingestion","POST",exists,"wrong")).isFalse();
        assertThat(authenticated("dts-analytics","POST",exists,"analytics-test")).isFalse();
        assertThat(authenticated("dts-ingestion","DELETE",receipt,"ingestion-test")).isTrue();
        assertThat(authenticated("dts-ingestion","GET",receipt,"ingestion-test")).isFalse();
        assertThat(authenticated("dts-analytics","DELETE",receipt,"analytics-test")).isFalse();
    }
    private boolean authenticated(String service,String method,String path,String token) throws Exception {
        SecurityContextHolder.clearContext();
        var properties=new PlatformInboundServiceAuthProperties();properties.setTrustedServices(Map.of("dts-ingestion","ingestion-test","dts-analytics","analytics-test"));
        var request=new MockHttpServletRequest(method,path);request.addHeader("X-DTS-Service",service);request.addHeader("X-DTS-Service-Token",token);
        new ServiceDependencyAuthenticationFilter(properties,mock(SvcTokenAuthService.class)).doFilter(request,new MockHttpServletResponse(),mock(FilterChain.class));
        var identity=SecurityContextHolder.getContext().getAuthentication();return identity!=null&&identity.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_SERVICE_INTERNAL"));
    }
}
