package com.yuzhi.dts.admin.service.audit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.repository.audit.AuditEntryRepository;
import com.yuzhi.dts.admin.web.filter.AdminAuditRequestFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class AdminAuditDomainAcknowledgementTest {
    @AfterEach void clean() { SecurityContextHolder.clearContext(); }

    @Test
    void successfulAndDeduplicatedDomainEventsDoNotGenerateFallbackDuplicates() throws Exception {
        var repository = mock(AuditEntryRepository.class);
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        var factory = new StaticListableBeanFactory(Map.of("clock", Clock.fixed(Instant.parse("2026-11-01T00:00:00Z"), ZoneOffset.UTC)));
        var mapper = new ObjectMapper();
        var service = new AuditV2Service(new AuditRecorder(repository, factory.getBeanProvider(Clock.class), mapper),
            mock(AuditButtonRegistry.class), mock(ChangeSnapshotFormatter.class), mapper, mock(AuditActionCatalogService.class));
        var mvc = MockMvcBuilders.standaloneSetup(new DomainController(service))
            .addFilters(new AdminAuditRequestFilter(service, new SimpleMeterRegistry())).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("sysadmin", "unused",
            List.of(new SimpleGrantedAuthority("ROLE_SYS_ADMIN"))));
        mvc.perform(get("/api/admin/users?page=0")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/users?page=0")).andExpect(status().isOk());
        verify(repository).save(any());
        mvc.perform(get("/api/admin/users?page=1")).andExpect(status().isOk());
        verify(repository, times(2)).save(any());
    }

    @RestController
    static class DomainController {
        private final AuditV2Service audit;
        DomainController(AuditV2Service audit) { this.audit = audit; }
        @GetMapping("/api/admin/users")
        String users(HttpServletRequest request) {
            audit.record(AuditActionRequest.builder("sysadmin", "ADMIN_USER_LIST")
                .moduleOverride("system-admin", "系统管理")
                .operationOverride("USER_LIST", "查看用户列表", AuditOperationKind.QUERY)
                .request(request.getRequestURI(), "GET").allowEmptyTargets().build());
            return "ok";
        }
    }
}
