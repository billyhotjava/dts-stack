package com.yuzhi.dts.admin.security;

import static org.mockito.Mockito.*;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.user.AdminUserService;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class AuthAuditResourceTokenRegressionTest {
    @Test
    void bearerAuthenticationForAnApiRequestIsNotAnInteractiveLogin() {
        var audit = mock(AuditV2Service.class);
        var listener = new AuthAuditListener(audit, mock(AdminUserService.class));
        var jwt = Jwt.withTokenValue("test-access-token").header("alg", "none")
            .subject("sysadmin").claim("preferred_username", "sysadmin").build();
        listener.onAuthSuccess(new AuthenticationSuccessEvent(new JwtAuthenticationToken(jwt)));
        verifyNoInteractions(audit);
    }
}
