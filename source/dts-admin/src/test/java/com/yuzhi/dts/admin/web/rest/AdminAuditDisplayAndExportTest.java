package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.admin.security.TriadAccountRegistry;
import com.yuzhi.dts.admin.service.audit.*;
import com.yuzhi.dts.admin.service.user.AdminUserService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminAuditDisplayAndExportTest {
    private AuditEntryQueryService query;
    private MockMvc mvc;

    @BeforeEach void prepare() {
        query = mock(AuditEntryQueryService.class);
        var users = mock(AdminUserService.class);
        when(users.resolveDisplayNames(any())).thenReturn(Map.of("realuser", "真实人员"));
        var dictionary = mock(AuditResourceDictionaryService.class);
        var mapper = new AuditEntryViewMapper(dictionary, new ObjectMapper());
        var resource = new AuditEntryResource(query, mock(OperationMappingEngine.class), dictionary, users,
            mapper, mock(AuditEntryActionRecorder.class), mock(TriadAccountRegistry.class));
        when(query.search(any(), any())).thenAnswer(call -> {
            AuditSearchCriteria criteria = call.getArgument(0);
            var rows = List.of(view(1L, "realuser"), view(2L, "_system:scheduler"), view(3L, "auditadmin"), view(4L, "sysadmin"))
                .stream()
                .filter(row -> criteria.actorType() == null ||
                    ("SYSTEM".equals(criteria.actorType()) == AuditActorIdentity.isSystem(row.actorId())))
                .filter(row -> criteria.allowedActors().isEmpty() || criteria.allowedActors().contains(row.actorId()))
                .filter(row -> !criteria.excludedActors().contains(row.actorId()))
                .toList();
            return new PageImpl<>(rows, call.getArgument(1), rows.size());
        });
        when(query.findById(anyLong(), eq(true))).thenAnswer(call ->
            List.of(view(1L, "realuser"), view(2L, "_system:scheduler"), view(3L, "auditadmin"))
                .stream().filter(row -> row.id().equals(call.getArgument(0))).findFirst());
        mvc = MockMvcBuilders.standaloneSetup(resource).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("auditadmin", "unused",
            List.of(new SimpleGrantedAuthority("ROLE_SECURITY_AUDITOR"))));
    }

    @AfterEach void clean() { SecurityContextHolder.clearContext(); }

    @Test void objectNamesAreNeverSubstitutedForTheOperatorAndHistoricalMachineNamesAreReadable() throws Exception {
        mvc.perform(get("/api/audit-entries?actorType=SYSTEM"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].operatorName").value("真实人员"))
            .andExpect(jsonPath("$.data.totalElements").value(2))
            .andExpect(jsonPath("$.data.content[*].actorType").value(
                org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("SYSTEM"))));
        var criteria = ArgumentCaptor.forClass(AuditSearchCriteria.class);
        verify(query).search(criteria.capture(), any());
        assertThat(criteria.getValue().actorType()).isEqualTo("HUMAN");
        assertThat(criteria.getValue().excludedActors()).containsExactly("auditadmin");
        // Machine identities remain readable to operational consumers; only this auditor's read scope changes.
        var mapper = new AuditEntryViewMapper(mock(AuditResourceDictionaryService.class), new ObjectMapper());
        var machine = mapper.toResponse(view(2L, "_system:scheduler"), false);
        assertThat(machine).containsEntry("actor", "_system:scheduler").containsEntry("operatorName", "系统定时任务")
            .containsEntry("actorType", "SYSTEM").containsEntry("logTypeText", "系统任务审计");
        assertThat(mapper.mapSourceSystemText("ingestion")).isEqualTo("数据接入");
        assertThat(mapper.mapLogType("ingestion")).isEqualTo("接入端审计");
    }

    @Test void exportsUseTheSameActorTypeFilterAndPreserveReadableAndOriginalIdentities() throws Exception {
        var result = mvc.perform(get("/api/audit-entries/export?actorType=SYSTEM").accept("text/csv"))
            .andExpect(status().isOk()).andReturn();
        String csv = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).contains("actor_name,actor_type", "realuser", "真实人员", "HUMAN")
            .doesNotContain("_system:scheduler", "系统定时任务");
        var criteria = ArgumentCaptor.forClass(AuditSearchCriteria.class);
        verify(query).search(criteria.capture(), any());
        assertThat(criteria.getValue().actorType()).isEqualTo("HUMAN");
        assertThat(criteria.getValue().export()).isTrue();
        assertThat(criteria.getValue().excludedActors()).containsExactly("auditadmin");
    }

    @Test void auditorDefaultsToHumanRecords() throws Exception {
        mvc.perform(get("/api/audit-entries"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2))
            .andExpect(jsonPath("$.data.content[*].actor").value(
                org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("_system:scheduler"))));
        var criteria = ArgumentCaptor.forClass(AuditSearchCriteria.class);
        verify(query).search(criteria.capture(), any());
        assertThat(criteria.getValue().actorType()).isEqualTo("HUMAN");
        assertThat(criteria.getValue().excludedActors()).containsExactly("auditadmin");
    }

    @Test void auditorCanReadOtherPeopleButNotSystemOrSelfDetails() throws Exception {
        mvc.perform(get("/api/audit-entries/1")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.actor").value("realuser"));
        mvc.perform(get("/api/audit-entries/2")).andExpect(status().isForbidden());
        mvc.perform(get("/api/audit-entries/3")).andExpect(status().isForbidden());
    }

    @Test void otherTriadRolesRetainTheirExistingActorTypeFilter() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("sysadmin", "unused",
            List.of(new SimpleGrantedAuthority("ROLE_SYS_ADMIN"))));
        mvc.perform(get("/api/audit-entries?actorType=SYSTEM"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        var criteria = ArgumentCaptor.forClass(AuditSearchCriteria.class);
        verify(query).search(criteria.capture(), any());
        assertThat(criteria.getValue().actorType()).isEqualTo("SYSTEM");
        assertThat(criteria.getValue().allowedActors()).containsExactly("sysadmin");
        assertThat(criteria.getValue().excludedActors()).isEmpty();
    }

    private AuditEntryView view(Long id, String actor) {
        var entry = new AuditEntry(); org.springframework.test.util.ReflectionTestUtils.setField(entry, "id", id); entry.setOccurredAt(Instant.now());
        entry.setActorId(actor); entry.setActorName(AuditActorIdentity.isSystem(actor) ? AuditActorIdentity.displayName(actor) : actor); entry.setSourceSystem("platform");
        entry.setModuleKey("modeling"); entry.setOperationKind("QUERY"); entry.setResult("SUCCESS");
        entry.setMetadata(Map.of("targetName", "dts-platform", "resourceName", "dts-platform"));
        return AuditEntryView.from(entry, true);
    }
}
