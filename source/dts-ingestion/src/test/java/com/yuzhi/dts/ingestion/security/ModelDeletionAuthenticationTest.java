package com.yuzhi.dts.ingestion.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.ingestion.config.IngestionProperties;
import jakarta.servlet.FilterChain;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContextHolder;

class ModelDeletionAuthenticationTest {
    private static final String PATH="/api/ingestion/internal/model-deletions";
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @Test void onlyThePlatformServiceCanQueueModelDeletionWithoutForwardingAUser() throws Exception {
        assertThat(authenticated("dts-platform","POST",PATH,null)).isTrue();
        assertThat(authenticated("dts-platform","POST",PATH,"operator")).isFalse();
        assertThat(authenticated("dts-platform","GET",PATH,null)).isFalse();
        assertThat(authenticated("dts-platform","POST",PATH+"/extra",null)).isFalse();
        assertThat(authenticated("dts-airflow","POST",PATH,null)).isFalse();
    }
    private boolean authenticated(String service,String method,String path,String user) throws Exception {
        SecurityContextHolder.clearContext();
        var properties=new IngestionProperties();properties.setTrustedServiceTokens(Map.of("dts-platform","p".repeat(40),"dts-airflow","a".repeat(40)));
        var request=new MockHttpServletRequest(method,path);
        request.addHeader("X-DTS-Service",service);request.addHeader("X-DTS-Service-Token",service.equals("dts-platform")?"p".repeat(40):"a".repeat(40));
        if(user!=null)request.addHeader("X-DTS-User",user);
        new ServiceDependencyAuthenticationFilter(properties).doFilter(request,new MockHttpServletResponse(),mock(FilterChain.class));
        var identity=SecurityContextHolder.getContext().getAuthentication();
        return identity!=null&&identity.getAuthorities().stream().anyMatch(a->a.getAuthority().equals(AuthoritiesConstants.SERVICE_DTS_PLATFORM));
    }
}
