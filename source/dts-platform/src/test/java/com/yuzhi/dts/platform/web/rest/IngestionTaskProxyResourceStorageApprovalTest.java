package com.yuzhi.dts.platform.web.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.security.session.PortalSessionInactivityFilter;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.etl.OdsTableMappingSyncService;
import com.yuzhi.dts.platform.service.infra.DefaultDestinationSyncService;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionClassificationAdmissionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionFlowProjectionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.ingestion.IngestionStorageApprovalService;
import com.yuzhi.dts.platform.service.ops.ExternalRunLogService;
import com.yuzhi.dts.platform.web.filter.AuditLoggingFilter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.oauth2.client.servlet.OAuth2ClientAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

@Import(IngestionClassificationAdmissionService.class)
@WebMvcTest(
    value = IngestionTaskProxyResource.class,
    excludeAutoConfiguration = OAuth2ClientAutoConfiguration.class,
    properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.security.oauth2.client.servlet.OAuth2ClientAutoConfiguration"
    }
)
@AutoConfigureMockMvc(addFilters = false)
class IngestionTaskProxyResourceStorageApprovalTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private IngestionServiceClient ingestionClient;

    @MockBean
    private DefaultDestinationSyncService destinationSyncService;

    @MockBean
    private AuditService auditService;

    @MockBean
    private OdsTableMappingSyncService odsTableMappingSyncService;

    @MockBean
    private ExternalRunLogService externalRunLogService;

    @MockBean
    private InfraDataSourceRepository dataSourceRepository;

    @MockBean
    private CatalogClassificationService classificationService;

    @MockBean
    private ClassificationUtils classificationUtils;

    @MockBean
    private IngestionAccessDecisionService accessDecisionService;

    @MockBean
    private IngestionFlowProjectionService flowProjectionService;

    @MockBean
    private IngestionStorageApprovalService storageApprovalService;

    @MockBean
    private PortalSessionInactivityFilter portalSessionInactivityFilter;

    @MockBean
    private AuditLoggingFilter auditLoggingFilter;

    @MockBean
    private com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftRejectionAudit dbtImplementationDraftRejectionAudit;

    @BeforeEach
    void setUp() {
        when(accessDecisionService.sanitizeResponse(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(accessDecisionService.requireTaskAccess(any(), anyBoolean())).thenReturn(
            Map.of(
                "id",
                88L,
                "name",
                "订单接入",
                "tableMapping",
                List.of(Map.of("source", "src.orders", "target", "ods.ods_orders"))
            )
        );
        when(auditService.auditActionStrict(anyString(), any(AuditStage.class), anyString(), any()))
            .thenReturn(UUID.randomUUID());
    }

    @Test
    void blocksExecutionAndTableWriteEntrypointsBeforeCallingIngestionWhenUnapproved() throws Exception {
        when(storageApprovalService.requireApprovedForExecution(eq(88L), anyMap(), anyString()))
            .thenThrow(
                new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "INGESTION_STORAGE_APPROVAL_REQUIRED: 未通过逐表入湖存储审批"
                )
            );
        when(storageApprovalService.requireApprovedForDirectTarget(any(), any(), any(), anyString()))
            .thenThrow(
                new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "INGESTION_STORAGE_APPROVAL_REQUIRED: 直接落地未获批"
                )
            );

        mockMvc.perform(post("/api/ingestion/tasks/88/execute")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/ingestion/tasks/88/execute/async")).andExpect(status().isForbidden());
        mockMvc
            .perform(post("/api/ingestion/tasks/88/backfill").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/ingestion/tasks/88/executions/9/retry")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/ingestion/tasks/88/schedule/enable")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/ingestion/tasks/88/align-template")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/ingestion/tasks/88/submit")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/ingestion/realtime/tasks/88/start")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/ingestion/realtime/tasks/88/trigger-once")).andExpect(status().isForbidden());
        mockMvc
            .perform(
                post("/api/ingestion/mq/pull")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"taskId\":88}")
            )
            .andExpect(status().isForbidden());
        mockMvc
            .perform(
                post("/api/ingestion/files/land")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"fileId\":\"f1\",\"targetTable\":\"ods_orders\"}")
            )
            .andExpect(status().isForbidden());

        verify(ingestionClient, never()).executeTask(any());
        verify(ingestionClient, never()).executeTaskAsync(any());
        verify(ingestionClient, never()).backfillTask(any(), any());
        verify(ingestionClient, never()).retryExecution(any(), any(), any());
        verify(ingestionClient, never()).setTaskSchedulePaused(eq(88L), eq(false));
        verify(ingestionClient, never()).alignTaskTemplate(any(), any());
        verify(ingestionClient, never()).submitStaging(any());
        verify(ingestionClient, never()).startRealtimeTask(any(), any());
        verify(ingestionClient, never()).triggerRealtimeTaskOnce(any());
        verify(ingestionClient, never()).pullMqBatch(any());
        verify(ingestionClient, never()).landUploadedFile(any());
    }

    @Test
    void allowsExecutionAndLinksExecutionEvidenceOnceApproved() throws Exception {
        UUID reqId = UUID.randomUUID();
        var approved = List.of(
            new IngestionStorageApprovalService.ApprovedTableRecord(reqId, "ods.ods_orders", "steward")
        );
        when(storageApprovalService.requireApprovedForExecution(eq(88L), anyMap(), anyString())).thenReturn(approved);
        when(ingestionClient.executeTask(88L))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("id", 501, "executionId", "exec-501")));

        mockMvc
            .perform(post("/api/ingestion/tasks/88/execute"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.executionId").value("exec-501"));

        verify(storageApprovalService).recordExecution(
            eq(88L),
            eq(approved),
            eq(Map.of("id", 501, "executionId", "exec-501")),
            anyString()
        );
    }

    @Test
    void exposesStorageApprovalSummarySubmitDecideAndPendingEndpoints() throws Exception {
        UUID reqId = UUID.randomUUID();
        var summary = new IngestionStorageApprovalService.TaskStorageApprovalSummary(
            88L,
            "订单接入",
            "D01",
            true,
            false,
            1,
            0,
            1,
            0,
            0,
            0,
            "待审批",
            List.of()
        );
        when(storageApprovalService.summaryForTask(eq(88L), anyMap(), anyString())).thenReturn(summary);
        when(storageApprovalService.submitForTask(eq(88L), anyMap(), any(), anyString(), any())).thenReturn(summary);
        var requestView = new IngestionStorageApprovalService.StorageApprovalRequestView(
            reqId,
            88L,
            "订单接入",
            "D01",
            "src.orders",
            "ods",
            "ods_orders",
            "ods.ods_orders",
            "INCREMENTAL",
            "abc",
            "APPROVED",
            "alice",
            "reason",
            "steward",
            Instant.now(),
            "ok",
            null,
            null,
            null,
            Instant.now()
        );
        when(storageApprovalService.getRequest(reqId)).thenReturn(requestView);
        when(storageApprovalService.decide(eq(reqId), eq(true), eq("ok"), anyString())).thenReturn(requestView);
        when(storageApprovalService.listPending("D01", 20)).thenReturn(List.of());

        mockMvc
            .perform(get("/api/ingestion/tasks/88/storage-approvals"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.strictMode").value(true))
            .andExpect(jsonPath("$.data.pendingCount").value(1));

        mockMvc
            .perform(
                post("/api/ingestion/tasks/88/storage-approvals")
                    .header("X-Active-Dept", "D01")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"targetTables\":[\"ods.ods_orders\"],\"reason\":\"首期入湖\"}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.taskId").value(88));

        mockMvc
            .perform(
                post("/api/ingestion/storage-approvals/" + reqId + "/decide")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"approved\":true,\"notes\":\"ok\"}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("APPROVED"));

        verify(accessDecisionService, org.mockito.Mockito.times(2)).requireTaskAccess(88L, false);

        mockMvc
            .perform(get("/api/ingestion/storage-approvals/pending").param("ownerDept", "D01").param("limit", "20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void blocksRealtimeStartWhenOverrideTargetTableDoesNotMatchApprovedTargets() throws Exception {
        UUID reqId = UUID.randomUUID();
        var approved = List.of(
            new IngestionStorageApprovalService.ApprovedTableRecord(reqId, "ods.ods_orders", "steward")
        );
        when(storageApprovalService.requireApprovedForExecution(eq(88L), anyMap(), anyString())).thenReturn(approved);
        org.mockito.Mockito.doThrow(
            new ResponseStatusException(HttpStatus.FORBIDDEN, "INGESTION_STORAGE_APPROVAL_REQUIRED: 审批对象不符")
        )
            .when(storageApprovalService)
            .requireApprovedTargetMatchesOverride(eq(88L), eq(approved), anyMap(), anyString());

        mockMvc
            .perform(
                post("/api/ingestion/realtime/tasks/88/start")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"mode\":\"DB_MICRO_BATCH\",\"config\":{\"targetTable\":\"ods.rogue_table\"}}")
            )
            .andExpect(status().isForbidden());

        verify(ingestionClient, never()).startRealtimeTask(any(), any());
    }
}
