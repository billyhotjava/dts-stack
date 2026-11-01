package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.AuditIngestProperties;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.audit.AuditEntryRepository;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.service.audit.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminAuditIdentityRegressionTest {
    @Test
    void trustedSchedulerRetainsMachineRoleAndReadableName() throws Exception {
        var mapper = new ObjectMapper();
        var audit = mock(AuditV2Service.class);
        when(audit.record(any())).thenReturn(new AuditEntry());
        var entries = mock(AuditEntryRepository.class);
        when(entries.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        var idempotency = new AuditIngestIdempotencyService(entries,
            new AuditIngestPersistenceService(audit, entries), new AuditIngestFingerprint(mapper));
        var auth = mock(AdminInboundServiceAuthenticator.class);
        when(auth.authenticate(any())).thenReturn(new AdminInboundServiceAuthenticator.Decision(true, "dts-platform", "trusted"));
        var mvc = MockMvcBuilders.standaloneSetup(new AuditIngestResource(idempotency, auth,
            mock(AdminKeycloakUserRepository.class), new AuditIngestProperties())).build();
        var body = Map.<String, Object>of(
            "actor", "_system:scheduler", "actorRole", "MACHINE", "eventId", "machine-role-regression-001",
            "sourceSystem", "platform", "buttonCode", "MODELING_DBT_DRAFT_PURGE",
            "action", "清理过期草稿", "result", "SUCCESS"
        );
        mvc.perform(post("/api/audit-events").contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(body))).andExpect(status().isCreated());
        var recorded = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(audit).record(recorded.capture());
        assertThat(recorded.getValue().actorRoles()).contains("MACHINE");
        assertThat(recorded.getValue().actorName()).isEqualTo("系统定时任务");
        assertThat(recorded.getValue().actorId()).isEqualTo("_system:scheduler");
    }
}
