package com.yuzhi.dts.admin.web.rest.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.AdminInboundServiceAuthProperties;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.service.audit.AuditEntryQueryService;
import com.yuzhi.dts.admin.service.audit.AuditEntryView;
import com.yuzhi.dts.admin.service.audit.AuditEntryViewMapper;
import com.yuzhi.dts.admin.service.audit.AuditResourceDictionaryService;
import com.yuzhi.dts.admin.service.audit.AuditSearchCriteria;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpsErrorLogInternalResourceTest {

    private static final String PLATFORM_TOKEN = "platform-to-admin-secret-token-0123456789abcdef";

    private AuditEntryQueryService queryService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        AdminInboundServiceAuthProperties props = new AdminInboundServiceAuthProperties();
        props.setTrustedServices(Map.of("dts-platform", PLATFORM_TOKEN));
        AdminInboundServiceAuthenticator authenticator = new AdminInboundServiceAuthenticator(props);
        queryService = mock(AuditEntryQueryService.class);
        AuditResourceDictionaryService dictionary = mock(AuditResourceDictionaryService.class);
        AuditEntryViewMapper viewMapper = new AuditEntryViewMapper(dictionary, new ObjectMapper());
        OpsErrorLogInternalResource resource = new OpsErrorLogInternalResource(authenticator, queryService, viewMapper);
        mockMvc = MockMvcBuilders.standaloneSetup(resource).build();
    }

    @Test
    void rejectsMissingOrInvalidServiceToken() throws Exception {
        mockMvc.perform(get("/api/platform/internal/ops-error-logs")).andExpect(status().isForbidden());
        mockMvc
            .perform(
                get("/api/platform/internal/ops-error-logs")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", "wrong-token")
            )
            .andExpect(status().isUnauthorized());
        mockMvc
            .perform(
                get("/api/platform/internal/ops-error-logs")
                    .header("X-DTS-Service", "dts-analytics")
                    .header("X-DTS-Service-Token", PLATFORM_TOKEN)
            )
            .andExpect(status().isForbidden());
        verifyNoInteractions(queryService);
    }

    @Test
    void enforcesOnlyFailuresAndStripsSensitivePayloadAndActorFields() throws Exception {
        AuditEntry entry = new AuditEntry();
        ReflectionTestUtils.setField(entry, "id", 88L);
        entry.setOccurredAt(Instant.parse("2026-12-06T08:00:00Z"));
        entry.setSourceSystem("platform");
        entry.setModuleKey("catalog");
        entry.setModuleName("数据资产");
        entry.setButtonCode("CATALOG_EXPORT");
        entry.setOperationCode("CATALOG_EXPORT");
        entry.setOperationName("导出数据集");
        entry.setOperationKind("EXPORT");
        entry.setResult("FAILED");
        entry.setSummary("导出数据集失败");
        entry.setActorId("alice");
        entry.setActorName("爱丽丝");
        entry.setActorRoles(List.of("ROLE_DEPT_DATA_OWNER"));
        entry.setChangeRequestRef("CR-123");
        entry.setTargetIp("10.88.1.9");
        entry.setAffectedFeature("数据资产 / 导出数据集");
        entry.setErrorMessage("ACCESS_DENIED: 无权访问该资源 (HTTP 403)");
        entry.setHttpStatus(403);
        entry.setDurationMs(24L);
        entry.setMetadata(Map.of("secretToken", "should-not-leak"));
        entry.setExtraAttributes(Map.of("privateKey", "should-not-leak"));
        AuditEntryView view = AuditEntryView.from(entry, true);

        when(queryService.search(any(), any())).thenAnswer(inv -> new PageImpl<>(List.of(view), inv.getArgument(1), 1));

        var mvcResult = mockMvc
            .perform(
                get("/api/platform/internal/ops-error-logs")
                    .param("result", "SUCCESS")
                    .param("affectedFeature", "数据资产")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", PLATFORM_TOKEN)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.faultSummaryOnly").value(true))
            .andExpect(jsonPath("$.data.content[0].id").value(88))
            .andExpect(jsonPath("$.data.content[0].targetIp").value("10.88.1.9"))
            .andExpect(jsonPath("$.data.content[0].affectedFeature").value("数据资产 / 导出数据集"))
            .andExpect(jsonPath("$.data.content[0].errorMessage").value("ACCESS_DENIED: 无权访问该资源 (HTTP 403)"))
            .andExpect(jsonPath("$.data.content[0].httpStatus").value(403))
            .andExpect(jsonPath("$.data.content[0].actor").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].actorName").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].operatorName").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].actorRoles").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].details").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].payload").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].metadata").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].extraAttributes").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].changeRequestRef").doesNotExist())
            .andReturn();

        assertThat(mvcResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
            .doesNotContain("alice", "爱丽丝", "should-not-leak", "CR-123");

        ArgumentCaptor<AuditSearchCriteria> captor = ArgumentCaptor.forClass(AuditSearchCriteria.class);
        verify(queryService).search(captor.capture(), any());
        assertThat(captor.getValue().onlyFailures()).isTrue();
        assertThat(captor.getValue().result()).isNull();
        assertThat(captor.getValue().affectedFeature()).isEqualTo("数据资产");
    }

    @Test
    void exportStreamsSanitizedFailureCsvWithFormulaGuard() throws Exception {
        AuditEntry entry = new AuditEntry();
        ReflectionTestUtils.setField(entry, "id", 99L);
        entry.setOccurredAt(Instant.parse("2026-12-06T08:05:00Z"));
        entry.setSourceSystem("ingestion");
        entry.setModuleKey("ingestion.tasks");
        entry.setOperationCode("INGESTION_TASKS_EXECUTE");
        entry.setOperationName("执行接入任务");
        entry.setOperationKind("EXECUTE");
        entry.setResult("FAILED");
        entry.setSummary("=cmd|'/C calc'!A0");
        entry.setActorId("alice");
        entry.setActorName("爱丽丝");
        entry.setTargetIp("10.88.1.12");
        entry.setAffectedFeature("数据接入 / 执行接入任务");
        entry.setErrorMessage("INTERNAL_ERROR: 服务内部处理失败 (HTTP 500)");
        entry.setHttpStatus(500);
        entry.setDurationMs(41L);

        when(queryService.search(any(), any())).thenReturn(new PageImpl<>(List.of(AuditEntryView.from(entry, false))));

        var res = mockMvc
            .perform(
                get("/api/platform/internal/ops-error-logs/export")
                    .param("result", "SUCCESS")
                    .accept("text/csv")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", PLATFORM_TOKEN)
            )
            .andExpect(status().isOk())
            .andReturn();

        String csv = res.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv)
            .contains("id,occurred_at,source_system,module,action,result")
            .contains("'=cmd|'/C calc'!A0")
            .contains("10.88.1.12")
            .doesNotContain("actor_name", "alice", "爱丽丝");
    }
}
