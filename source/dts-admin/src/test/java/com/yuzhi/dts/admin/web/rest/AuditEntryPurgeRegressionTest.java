package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.admin.service.audit.*;
import com.yuzhi.dts.admin.security.TriadAccountRegistry;
import com.yuzhi.dts.admin.service.user.AdminUserService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class AuditEntryPurgeRegressionTest {
    @Test
    void everyTriadRoleIsUnableToEraseTheAuditTrail() {
        for (String role : List.of("ROLE_SYS_ADMIN", "ROLE_AUTH_ADMIN", "ROLE_SECURITY_AUDITOR")) {
            var query = mock(AuditEntryQueryService.class);
            var resource = new AuditEntryResource(query, mock(OperationMappingEngine.class), mock(AuditResourceDictionaryService.class),
                mock(AdminUserService.class), mock(AuditEntryViewMapper.class), mock(AuditEntryActionRecorder.class), mock(TriadAccountRegistry.class));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("reviewer", "unused",
                List.of(new SimpleGrantedAuthority(role))));
            try {
                assertThatThrownBy(resource::purge).isInstanceOf(ResponseStatusException.class).hasMessageContaining("405");
                verify(query, never()).purgeAll();
            } finally { SecurityContextHolder.clearContext(); }
        }
    }
}
