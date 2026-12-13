package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.security.SessionDepartmentValidator;
import com.yuzhi.dts.platform.security.session.PortalSessionInactivityFilter;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.etl.OdsTableMappingSyncService;
import com.yuzhi.dts.platform.service.infra.DefaultDestinationSyncService;
import com.yuzhi.dts.platform.service.infra.DefaultDestinationSyncService.DefaultDestinationSnapshot;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionClassificationAdmissionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionFlowProjectionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.ingestion.IngestionStorageApprovalService;
import com.yuzhi.dts.platform.service.ops.ExternalRunLogService;
import com.yuzhi.dts.platform.web.filter.AuditLoggingFilter;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

@Import({ IngestionClassificationAdmissionService.class, CurrentUserDeptResolver.class })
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

    @MockBean
    private SessionDepartmentValidator sessionDepartmentValidator;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @BeforeEach
    void setUp() {
        when(accessDecisionService.canonicalizeTaskPayloadIdentifiers(anyMap()))
            .thenAnswer(invocation -> new LinkedHashMap<>(invocation.<Map<String, Object>>getArgument(0)));
        when(accessDecisionService.retainExplicitSecrets(any(), any()))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(accessDecisionService.sanitizeResponse(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(accessDecisionService.requireTaskAuthorizationAccess(any(), anyBoolean())).thenReturn(
            new LinkedHashMap<>(Map.of("id", 88L, "name", "订单接入"))
        );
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
        when(destinationSyncService.ensureDefaultDestination()).thenReturn(
            new DefaultDestinationSnapshot(
                "postgresqlwriter",
                "lake",
                Map.of("jdbcUrl", "jdbc:postgresql://dts-pg:5432/biadmin"),
                UUID.randomUUID().toString()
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

        authenticate("inst_owner", AuthoritiesConstants.INST_DATA_OWNER, "D00");
        mockMvc
            .perform(get("/api/ingestion/storage-approvals/pending").param("ownerDept", "D01").param("limit", "20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isArray());
        verify(storageApprovalService).listPending("D01", 20);
    }

    @Test
    void listPendingStorageApprovalsEnforcesDepartmentIsolationAndFailClosed() throws Exception {
        when(sessionDepartmentValidator.validateDepartmentCode("D01"))
            .thenReturn(
                new SessionDepartmentValidator.CodeResolution(
                    SessionDepartmentValidator.CodeResolutionStatus.RESOLVED_BY_CODE,
                    "D01",
                    "研发一部",
                    null,
                    null
                )
            );
        when(sessionDepartmentValidator.validateDepartmentCode("AMBIG"))
            .thenReturn(
                new SessionDepartmentValidator.CodeResolution(
                    SessionDepartmentValidator.CodeResolutionStatus.AMBIGUOUS_COLLISION,
                    null,
                    null,
                    null,
                    "部门编码冲突"
                )
            );
        when(storageApprovalService.listPending(any(), anyInt())).thenReturn(List.of());

        for (String role : List.of(
            AuthoritiesConstants.DEPT_DATA_OWNER,
            AuthoritiesConstants.DEPT_LEADER,
            "ROLE_GOV_ADMIN",
            "ROLE_DATA_STEWARD",
            "ROLE_INFRA_ADMIN"
        )) {
            reset(storageApprovalService);
            when(storageApprovalService.listPending(any(), anyInt())).thenReturn(List.of());
            authenticate("dept_user", role, "D01");

            mockMvc
                .perform(
                    get("/api/ingestion/storage-approvals/pending")
                        .param("ownerDept", "D02")
                        .header("X-Active-Dept", "D02")
                        .param("limit", "30")
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());

            verify(storageApprovalService).listPending("D01", 30);
            verify(storageApprovalService, never()).listPending(eq("D02"), anyInt());
            verify(storageApprovalService, never()).listPending(isNull(), anyInt());
        }

        // Unresolved or ambiguous caller dept for non-institute roles must fail closed
        for (String unresolvedDept : new String[] { null, "", "   ", "AMBIG" }) {
            reset(storageApprovalService);
            authenticate("gov_admin", "ROLE_GOV_ADMIN", unresolvedDept);

            mockMvc
                .perform(get("/api/ingestion/storage-approvals/pending").param("ownerDept", "D02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());

            verify(storageApprovalService, never()).listPending(any(), anyInt());
        }

        // Institute-privileged roles may query institute-wide (null) or explicit allowlisted ownerDept
        for (String role : List.of(
            AuthoritiesConstants.ADMIN,
            AuthoritiesConstants.OP_ADMIN,
            AuthoritiesConstants.INST_DATA_OWNER,
            AuthoritiesConstants.INST_LEADER
        )) {
            reset(storageApprovalService);
            when(storageApprovalService.listPending(any(), anyInt())).thenReturn(List.of());
            authenticate("inst_user", role, "D00");

            mockMvc
                .perform(get("/api/ingestion/storage-approvals/pending").header("X-Active-Dept", "D02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
            verify(storageApprovalService).listPending(null, 50);

            mockMvc
                .perform(get("/api/ingestion/storage-approvals/pending").param("ownerDept", " D02 ").param("limit", "15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
            verify(storageApprovalService).listPending("D02", 15);
        }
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

    @Test
    void scheduledAdmitTaskBlocksWhenUnapprovedAndAllowsOnceApprovedWithoutRecordingExecution() throws Exception {
        Map<String, Object> scheduledTask = new LinkedHashMap<>();
        scheduledTask.put("id", 88L);
        scheduledTask.put("name", "定时入湖任务");
        scheduledTask.put("sourceType", "mysqlreader");
        scheduledTask.put("syncMode", "incremental");
        scheduledTask.put("syncSchedule", "0 2 * * *");
        scheduledTask.put("airflowEnabled", true);
        scheduledTask.put("tableMapping", List.of(Map.of("source", "src.orders", "target", "ods.ods_orders")));
        when(ingestionClient.getTask(88L)).thenReturn(new ApiResponse<>(200, "ok", scheduledTask));

        when(storageApprovalService.requireApprovedForExecution(eq(88L), anyMap(), anyString()))
            .thenThrow(
                new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "INGESTION_STORAGE_APPROVAL_REQUIRED: 定时任务未通过入湖存储审批"
                )
            );

        mockMvc.perform(post("/api/ingestion/tasks/88/admit")).andExpect(status().isForbidden());
        verify(ingestionClient, never()).admitTask(eq(88L), anyMap());

        var approved = List.of(
            new IngestionStorageApprovalService.ApprovedTableRecord(UUID.randomUUID(), "ods.ods_orders", "steward")
        );
        org.mockito.Mockito.reset(storageApprovalService);
        when(storageApprovalService.requireApprovedForExecution(eq(88L), anyMap(), anyString())).thenReturn(approved);
        when(ingestionClient.admitTask(eq(88L), anyMap()))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("id", 88L, "status", "active")));

        mockMvc
            .perform(post("/api/ingestion/tasks/88/admit"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("active"));

        verify(storageApprovalService).requireApprovedForExecution(eq(88L), anyMap(), anyString());
        verify(storageApprovalService, never()).recordExecution(any(), any(), any(), anyString());
        verify(ingestionClient).admitTask(eq(88L), anyMap());
    }

    @Test
    void manualAdmitTaskBypassesAdmissionGateSoWizardCanProceedBeforeApproval() throws Exception {
        Map<String, Object> manualTask = new LinkedHashMap<>();
        manualTask.put("id", 89L);
        manualTask.put("name", "手动入湖任务");
        manualTask.put("sourceType", "mysqlreader");
        manualTask.put("syncMode", "full_refresh");
        manualTask.put("syncSchedule", "manual");
        manualTask.put("tableMapping", List.of(Map.of("source", "src.orders", "target", "ods.ods_orders")));
        when(ingestionClient.getTask(89L)).thenReturn(new ApiResponse<>(200, "ok", manualTask));
        when(ingestionClient.admitTask(eq(89L), anyMap()))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("id", 89L, "status", "active")));

        mockMvc
            .perform(post("/api/ingestion/tasks/89/admit"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("active"));

        verify(storageApprovalService, never()).requireApprovedForExecution(eq(89L), anyMap(), anyString());
        verify(ingestionClient).admitTask(eq(89L), anyMap());
    }

    @Test
    void updateTaskWithActiveStatusRequiresStorageApprovalUsingAuthoritativeTargetsAndSkipsNonActivatingUpdates()
        throws Exception {
        when(storageApprovalService.requireApprovedForExecution(eq(88L), anyMap(), anyString()))
            .thenThrow(
                new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "INGESTION_STORAGE_APPROVAL_REQUIRED: 未通过逐表入湖存储审批"
                )
            );

        mockMvc
            .perform(
                put("/api/ingestion/tasks/88")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\"}")
            )
            .andExpect(status().isForbidden());

        verify(accessDecisionService).requireTaskAccess(88L, true);
        verify(ingestionClient, never()).updateTask(eq(88L), anyMap());

        // Non-activating update must neither fetch full task nor invoke storage approval gate
        when(ingestionClient.updateTask(eq(88L), anyMap()))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("id", 88L, "name", "renamed")));

        mockMvc
            .perform(
                put("/api/ingestion/tasks/88")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"renamed\"}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.name").value("renamed"));

        verify(accessDecisionService, org.mockito.Mockito.times(1)).requireTaskAccess(88L, true);
        verify(storageApprovalService, org.mockito.Mockito.times(1))
            .requireApprovedForExecution(eq(88L), anyMap(), anyString());

        // Once approved, activating update succeeds with authoritative tableMapping (and forwards override targets if supplied)
        org.mockito.Mockito.reset(storageApprovalService);
        var approved = List.of(
            new IngestionStorageApprovalService.ApprovedTableRecord(UUID.randomUUID(), "ods.ods_orders_v2", "steward")
        );
        when(storageApprovalService.requireApprovedForExecution(eq(88L), anyMap(), anyString())).thenReturn(approved);
        when(ingestionClient.updateTask(eq(88L), anyMap()))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("id", 88L, "status", "active")));

        mockMvc
            .perform(
                put("/api/ingestion/tasks/88")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\",\"tableMapping\":[{\"source\":\"src.orders\",\"target\":\"ods.ods_orders_v2\"}]}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("active"));

        verify(storageApprovalService).requireApprovedForExecution(
            eq(88L),
            argThat(payload -> String.valueOf(payload.get("tableMapping")).contains("ods.ods_orders_v2")),
            anyString()
        );
        verify(storageApprovalService, never()).recordExecution(any(), any(), any(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateTaskWithActiveStatusRejectsDestinationPartialOverridesMaskingApprovedTableMapping() throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        GovernanceProperties strictProps = new GovernanceProperties();
        strictProps.setRelaxed(false);
        IngestionStorageApprovalService realGate = new IngestionStorageApprovalService(jdbcTemplate, strictProps, null);

        Map<String, Object> fullTaskWithApprovedOrders = new LinkedHashMap<>();
        fullTaskWithApprovedOrders.put("id", 88L);
        fullTaskWithApprovedOrders.put("name", "订单接入");
        fullTaskWithApprovedOrders.put(
            "tableMapping",
            List.of(Map.of("source", "src.orders", "target", "ods.ods_orders"))
        );
        fullTaskWithApprovedOrders.put("destinationConfig", Map.of("schema", "ods", "table", "ods_orders"));
        when(accessDecisionService.requireTaskAccess(88L, true)).thenReturn(fullTaskWithApprovedOrders);

        ResultSet approvedRow = mock(ResultSet.class);
        when(approvedRow.getObject("id", UUID.class)).thenReturn(UUID.randomUUID());
        when(approvedRow.getLong("task_id")).thenReturn(88L);
        when(approvedRow.getString("task_name")).thenReturn("订单接入");
        when(approvedRow.getString("owner_dept")).thenReturn("D01");
        when(approvedRow.getString("source_table")).thenReturn("src.orders");
        when(approvedRow.getString("target_schema")).thenReturn("ods");
        when(approvedRow.getString("target_table")).thenReturn("ods_orders");
        when(approvedRow.getString("target_table_key")).thenReturn("ods.ods_orders");
        when(approvedRow.getString("write_mode")).thenReturn("DEFAULT");
        when(approvedRow.getString("task_config_checksum"))
            .thenReturn(IngestionStorageApprovalService.computeChecksum(88L, "ods.ods_orders", "DEFAULT"));
        when(approvedRow.getString("status")).thenReturn(IngestionStorageApprovalService.STATUS_APPROVED);
        when(approvedRow.getString("requester")).thenReturn("alice");
        when(approvedRow.getString("approver")).thenReturn("steward");
        Timestamp nowTs = Timestamp.from(Instant.now());
        when(approvedRow.getTimestamp("decided_at")).thenReturn(nowTs);
        when(approvedRow.getTimestamp("created_date")).thenReturn(nowTs);

        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(88L))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            return List.of(mapper.mapRow(approvedRow, 0));
        });
        when(storageApprovalService.requireApprovedForExecution(eq(88L), anyMap(), anyString())).thenAnswer(inv ->
            realGate.requireApprovedForExecution(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2))
        );
        when(ingestionClient.updateTask(eq(88L), anyMap()))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("id", 88L, "status", "active")));

        // 1. Partial {"status":"active"} with NO target override validates fullTask's approved targets -> 200
        mockMvc
            .perform(
                put("/api/ingestion/tasks/88")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\"}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("active"));
        verify(ingestionClient).updateTask(eq(88L), anyMap());

        // 2. Partial destinationConfig overrides without tableMapping MUST NOT be masked by approved tableMapping
        reset(ingestionClient);
        for (String body : List.of(
            "{\"status\":\"active\",\"destinationConfig\":{\"table\":[\"ods.ods_rogue\"]}}",
            "{\"status\":\"active\",\"destinationConfig\":{\"targetTable\":\"ods.ods_rogue\"}}",
            "{\"status\":\"active\",\"destinationConfig\":{\"connection\":[{\"table\":[\"ods.ods_rogue\"]}]}}",
            "{\"status\":\"active\",\"destinationConfig\":{\"tables\":[\"ods.ods_rogue\"]}}",
            "{\"status\":\"active\",\"destinationConfig\":{\"destinationTable\":\"ods.ods_rogue\"}}",
            "{\"status\":\"active\",\"destinationConfig\":{\"modelTarget\":{\"schemaName\":\"ods\",\"tableName\":\"ods_rogue\"}}}",
            "{\"status\":\"active\",\"targetTable\":\"ods.ods_rogue\"}"
        )) {
            mockMvc
                .perform(put("/api/ingestion/tasks/88").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(result ->
                    assertThat(result.getResolvedException())
                        .isInstanceOf(ResponseStatusException.class)
                        .satisfies(ex ->
                            assertThat(((ResponseStatusException) ex).getReason())
                                .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                                .contains("ods.ods_rogue")
                        )
                );
            verify(ingestionClient, never()).updateTask(eq(88L), anyMap());
        }

        // 2b. Top-level syncPrefix without tableMapping clears stale targets and blocks activation
        mockMvc
            .perform(
                put("/api/ingestion/tasks/88")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\",\"syncPrefix\":\"rogue_\"}")
            )
            .andExpect(status().isUnprocessableEntity())
            .andExpect(result ->
                assertThat(result.getResolvedException())
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(ex ->
                        assertThat(((ResponseStatusException) ex).getReason())
                            .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                    )
            );
        verify(ingestionClient, never()).updateTask(eq(88L), anyMap());

        // 3. Unapproved task with plain {"status":"active"} must remain blocked (403)
        reset(jdbcTemplate, ingestionClient);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(88L))).thenReturn(List.of());
        mockMvc
            .perform(
                put("/api/ingestion/tasks/88")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\"}")
            )
            .andExpect(status().isForbidden())
            .andExpect(result ->
                assertThat(result.getResolvedException())
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(ex ->
                        assertThat(((ResponseStatusException) ex).getReason())
                            .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                            .contains("ods.ods_orders")
                    )
            );
        verify(ingestionClient, never()).updateTask(eq(88L), anyMap());
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateTaskWithActiveStatusRejectsHigherPriorityMaskingAcrossModelTargetTableOnlyAndFileLandingVectors()
        throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        GovernanceProperties strictProps = new GovernanceProperties();
        strictProps.setRelaxed(false);
        IngestionStorageApprovalService realGate = new IngestionStorageApprovalService(jdbcTemplate, strictProps, null);

        when(storageApprovalService.requireApprovedForExecution(any(), anyMap(), anyString())).thenAnswer(inv ->
            realGate.requireApprovedForExecution(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2))
        );

        // Task 288: destinationConfig={modelTarget:{table:"ods.ods_orders"}} (NO schema key)
        Map<String, Object> modelTargetOnlyTask = new LinkedHashMap<>();
        modelTargetOnlyTask.put("id", 288L);
        modelTargetOnlyTask.put("name", "模型目标入湖");
        modelTargetOnlyTask.put("destinationConfig", Map.of("modelTarget", Map.of("table", "ods.ods_orders")));
        when(accessDecisionService.requireTaskAuthorizationAccess(288L, true)).thenReturn(modelTargetOnlyTask);
        when(accessDecisionService.requireTaskAccess(288L, true)).thenReturn(modelTargetOnlyTask);
        mockApprovedRow(jdbcTemplate, 288L, "ods.ods_orders", "MODEL_BOUND_COMPAT");
        when(ingestionClient.updateTask(eq(288L), anyMap()))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("id", 288L, "status", "active")));

        mockMvc
            .perform(
                put("/api/ingestion/tasks/288")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\"}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("active"));
        verify(ingestionClient).updateTask(eq(288L), anyMap());

        reset(ingestionClient);
        for (String body : List.of(
            "{\"status\":\"active\",\"tableMapping\":[{\"source\":\"src.orders\",\"target\":\"ods.ods_rogue\"}]}",
            "{\"status\":\"active\",\"syncConfig\":{\"tableMapping\":[{\"source\":\"src.orders\",\"target\":\"ods.ods_rogue\"}]}}",
            "{\"status\":\"active\",\"syncConfig\":{\"targetTable\":\"ods.ods_rogue\"}}",
            "{\"status\":\"active\",\"sourceConfig\":{\"resource\":{\"landing\":{\"targetTable\":\"ods.ods_rogue\"}}}}",
            "{\"status\":\"active\",\"sourceConfig\":{\"_fileLanding\":{\"targetTable\":\"ods.ods_rogue\"}}}"
        )) {
            mockMvc
                .perform(put("/api/ingestion/tasks/288").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(result ->
                    assertThat(result.getResolvedException())
                        .isInstanceOf(ResponseStatusException.class)
                        .satisfies(ex ->
                            assertThat(((ResponseStatusException) ex).getReason())
                                .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                                .contains("ods.ods_rogue")
                        )
                );
            verify(ingestionClient, never()).updateTask(eq(288L), anyMap());
        }

        // Task 388: destinationConfig={table:"ods.ods_orders"} (NO schema key)
        Map<String, Object> destTableOnlyTask = new LinkedHashMap<>();
        destTableOnlyTask.put("id", 388L);
        destTableOnlyTask.put("name", "目标表直写入湖");
        destTableOnlyTask.put("destinationConfig", Map.of("table", "ods.ods_orders"));
        when(accessDecisionService.requireTaskAuthorizationAccess(388L, true)).thenReturn(destTableOnlyTask);
        when(accessDecisionService.requireTaskAccess(388L, true)).thenReturn(destTableOnlyTask);
        mockApprovedRow(jdbcTemplate, 388L, "ods.ods_orders", "DEFAULT");
        when(ingestionClient.updateTask(eq(388L), anyMap()))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("id", 388L, "status", "active")));

        mockMvc
            .perform(
                put("/api/ingestion/tasks/388")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\"}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("active"));
        verify(ingestionClient).updateTask(eq(388L), anyMap());

        reset(ingestionClient);
        mockMvc
            .perform(
                put("/api/ingestion/tasks/388")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\",\"syncConfig\":{\"targetTable\":\"ods.ods_rogue\"}}")
            )
            .andExpect(status().isForbidden())
            .andExpect(result ->
                assertThat(result.getResolvedException())
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(ex ->
                        assertThat(((ResponseStatusException) ex).getReason())
                            .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                            .contains("ods.ods_rogue")
                    )
            );
        verify(ingestionClient, never()).updateTask(eq(388L), anyMap());

        // Task 488: destinationConfig={schema:"ods", modelTarget:{table:"ods.ods_orders"}}
        Map<String, Object> modelTargetWithSchemaTask = new LinkedHashMap<>();
        modelTargetWithSchemaTask.put("id", 488L);
        modelTargetWithSchemaTask.put("name", "带Schema模型目标入湖");
        modelTargetWithSchemaTask.put(
            "destinationConfig",
            Map.of("schema", "ods", "modelTarget", Map.of("table", "ods.ods_orders"))
        );
        when(accessDecisionService.requireTaskAuthorizationAccess(488L, true)).thenReturn(modelTargetWithSchemaTask);
        when(accessDecisionService.requireTaskAccess(488L, true)).thenReturn(modelTargetWithSchemaTask);
        mockApprovedRow(jdbcTemplate, 488L, "ods.ods_orders", "MODEL_BOUND_COMPAT");

        for (String body : List.of(
            "{\"status\":\"active\",\"sourceConfig\":{\"_fileLanding\":{\"targetTable\":\"ods.ods_rogue\"}}}",
            "{\"status\":\"active\",\"tableMapping\":[{\"source\":\"src.orders\",\"target\":\"ods.ods_rogue\"}]}"
        )) {
            mockMvc
                .perform(put("/api/ingestion/tasks/488").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(result ->
                    assertThat(result.getResolvedException())
                        .isInstanceOf(ResponseStatusException.class)
                        .satisfies(ex ->
                            assertThat(((ResponseStatusException) ex).getReason())
                                .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                                .contains("ods.ods_rogue")
                        )
                );
            verify(ingestionClient, never()).updateTask(eq(488L), anyMap());
        }

        // Task 588: destinationConfig={schemaName:"ods", table:"ods_orders"} with schema override in destinationConfig.schema
        Map<String, Object> schemaNameTask = new LinkedHashMap<>();
        schemaNameTask.put("id", 588L);
        schemaNameTask.put("name", "SchemaName直写入湖");
        schemaNameTask.put("destinationConfig", Map.of("schemaName", "ods", "table", "ods_orders"));
        when(accessDecisionService.requireTaskAuthorizationAccess(588L, true)).thenReturn(schemaNameTask);
        when(accessDecisionService.requireTaskAccess(588L, true)).thenReturn(schemaNameTask);
        mockApprovedRow(jdbcTemplate, 588L, "ods.ods_orders", "DEFAULT");

        mockMvc
            .perform(
                put("/api/ingestion/tasks/588")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\",\"destinationConfig\":{\"schema\":\"ods_rogue\"}}")
            )
            .andExpect(status().isForbidden())
            .andExpect(result ->
                assertThat(result.getResolvedException())
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(ex ->
                        assertThat(((ResponseStatusException) ex).getReason())
                            .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                            .contains("ods_rogue.ods_orders")
                    )
            );
        verify(ingestionClient, never()).updateTask(eq(588L), anyMap());
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateTaskWithActiveStatusDecouplesExplicitTableMappingFromStaleSyncConfigAndHandlesNullOverrides()
        throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        GovernanceProperties strictProps = new GovernanceProperties();
        strictProps.setRelaxed(false);
        IngestionStorageApprovalService realGate = new IngestionStorageApprovalService(jdbcTemplate, strictProps, null);

        when(storageApprovalService.requireApprovedForExecution(any(), anyMap(), anyString())).thenAnswer(inv ->
            realGate.requireApprovedForExecution(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2))
        );

        // Task 688: syncConfig.tableMapping = ods.ods_orders (no top-level tableMapping)
        Map<String, Object> syncMappingTask = new LinkedHashMap<>();
        syncMappingTask.put("id", 688L);
        syncMappingTask.put("name", "SyncConfig映射入湖");
        syncMappingTask.put(
            "syncConfig",
            Map.of(
                "tableMapping",
                List.of(Map.of("source", "src.orders", "target", "ods.ods_orders")),
                "targetTable",
                "ods.ods_orders"
            )
        );
        when(accessDecisionService.requireTaskAuthorizationAccess(688L, true)).thenReturn(syncMappingTask);
        when(accessDecisionService.requireTaskAccess(688L, true)).thenReturn(syncMappingTask);
        mockApprovedRow(jdbcTemplate, 688L, "ods.ods_orders", "DEFAULT");
        when(ingestionClient.updateTask(eq(688L), anyMap()))
            .thenReturn(new ApiResponse<>(200, "ok", Map.of("id", 688L, "status", "active")));

        // 1. Plain {"status":"active"} must still succeed (200)
        mockMvc
            .perform(
                put("/api/ingestion/tasks/688")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\"}")
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("active"));
        verify(ingestionClient).updateTask(eq(688L), anyMap());

        // 2. Empty/null explicit tableMapping or null syncConfig paired with unapproved target must be rejected (403)
        reset(ingestionClient);
        for (String body : List.of(
            "{\"status\":\"active\",\"tableMapping\":[],\"destinationConfig\":{\"schema\":\"ods\",\"table\":\"ods_rogue\"}}",
            "{\"status\":\"active\",\"tableMapping\":null,\"destinationConfig\":{\"schema\":\"ods\",\"table\":\"ods_rogue\"}}",
            "{\"status\":\"active\",\"tableMapping\":[],\"destinationConfig\":{\"tables\":[\"ods.ods_rogue\"]}}",
            "{\"status\":\"active\",\"tableMapping\":[],\"sourceConfig\":{\"_fileLanding\":{\"targetTable\":\"ods.ods_rogue\"}}}",
            "{\"status\":\"active\",\"tableMapping\":[],\"targetTable\":\"ods.ods_rogue\"}",
            "{\"status\":\"active\",\"syncConfig\":null,\"destinationConfig\":{\"schema\":\"ods\",\"table\":\"ods_rogue\"}}"
        )) {
            mockMvc
                .perform(put("/api/ingestion/tasks/688").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(result ->
                    assertThat(result.getResolvedException())
                        .isInstanceOf(ResponseStatusException.class)
                        .satisfies(ex ->
                            assertThat(((ResponseStatusException) ex).getReason())
                                .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                                .contains("ods.ods_rogue")
                        )
                );
            verify(ingestionClient, never()).updateTask(eq(688L), anyMap());
        }

        // 3. Symmetric t88 (fullTask.tableMapping = ods.ods_orders) receiving syncConfig.tableMapping: [] / null + rogue target -> 403
        Map<String, Object> topMappingTask = new LinkedHashMap<>();
        topMappingTask.put("id", 88L);
        topMappingTask.put("name", "订单接入");
        topMappingTask.put("tableMapping", List.of(Map.of("source", "src.orders", "target", "ods.ods_orders")));
        when(accessDecisionService.requireTaskAuthorizationAccess(88L, true)).thenReturn(topMappingTask);
        when(accessDecisionService.requireTaskAccess(88L, true)).thenReturn(topMappingTask);
        mockApprovedRow(jdbcTemplate, 88L, "ods.ods_orders", "DEFAULT");
        for (String body : List.of(
            "{\"status\":\"active\",\"syncConfig\":{\"tableMapping\":[]},\"destinationConfig\":{\"schema\":\"ods\",\"table\":\"ods_rogue\"}}",
            "{\"status\":\"active\",\"syncConfig\":{\"tableMapping\":null},\"destinationConfig\":{\"schema\":\"ods\",\"table\":\"ods_rogue\"}}"
        )) {
            mockMvc
                .perform(put("/api/ingestion/tasks/88").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(result ->
                    assertThat(result.getResolvedException())
                        .isInstanceOf(ResponseStatusException.class)
                        .satisfies(ex ->
                            assertThat(((ResponseStatusException) ex).getReason())
                                .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                                .contains("ods.ods_rogue")
                        )
                );
            verify(ingestionClient, never()).updateTask(eq(88L), anyMap());
        }

        // 4. Symmetric t288 (destinationConfig.modelTarget = ods.ods_orders) receiving modelTarget: null + syncConfig.targetTable -> 403
        Map<String, Object> modelTargetTask = new LinkedHashMap<>();
        modelTargetTask.put("id", 288L);
        modelTargetTask.put("name", "模型目标入湖");
        modelTargetTask.put("destinationConfig", Map.of("modelTarget", Map.of("table", "ods.ods_orders")));
        when(accessDecisionService.requireTaskAuthorizationAccess(288L, true)).thenReturn(modelTargetTask);
        when(accessDecisionService.requireTaskAccess(288L, true)).thenReturn(modelTargetTask);
        mockApprovedRow(jdbcTemplate, 288L, "ods.ods_orders", "MODEL_BOUND_COMPAT");

        mockMvc
            .perform(
                put("/api/ingestion/tasks/288")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"status\":\"active\",\"destinationConfig\":{\"modelTarget\":null},\"syncConfig\":{\"targetTable\":\"ods.ods_rogue\"}}")
            )
            .andExpect(status().isForbidden())
            .andExpect(result ->
                assertThat(result.getResolvedException())
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(ex ->
                        assertThat(((ResponseStatusException) ex).getReason())
                            .contains("INGESTION_STORAGE_APPROVAL_REQUIRED")
                            .contains("ods.ods_rogue")
                    )
            );
        verify(ingestionClient, never()).updateTask(eq(288L), anyMap());
    }

    @SuppressWarnings("unchecked")
    private static void mockApprovedRow(
        JdbcTemplate jdbcTemplate,
        long taskId,
        String targetTableKey,
        String writeMode
    ) throws Exception {
        String[] parts = targetTableKey.split("\\.", 2);
        String schema = parts.length == 2 ? parts[0] : null;
        String table = parts.length == 2 ? parts[1] : targetTableKey;
        ResultSet approvedRow = mock(ResultSet.class);
        when(approvedRow.getObject("id", UUID.class)).thenReturn(UUID.randomUUID());
        when(approvedRow.getLong("task_id")).thenReturn(taskId);
        when(approvedRow.getString("task_name")).thenReturn("接入任务-" + taskId);
        when(approvedRow.getString("owner_dept")).thenReturn("D01");
        when(approvedRow.getString("source_table")).thenReturn("src.orders");
        when(approvedRow.getString("target_schema")).thenReturn(schema);
        when(approvedRow.getString("target_table")).thenReturn(table);
        when(approvedRow.getString("target_table_key")).thenReturn(targetTableKey);
        when(approvedRow.getString("write_mode")).thenReturn(writeMode);
        when(approvedRow.getString("task_config_checksum"))
            .thenReturn(IngestionStorageApprovalService.computeChecksum(taskId, targetTableKey, writeMode));
        when(approvedRow.getString("status")).thenReturn(IngestionStorageApprovalService.STATUS_APPROVED);
        when(approvedRow.getString("requester")).thenReturn("alice");
        when(approvedRow.getString("approver")).thenReturn("steward");
        Timestamp nowTs = Timestamp.from(Instant.now());
        when(approvedRow.getTimestamp("decided_at")).thenReturn(nowTs);
        when(approvedRow.getTimestamp("created_date")).thenReturn(nowTs);
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(taskId))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            return List.of(mapper.mapRow(approvedRow, 0));
        });
    }

    private static void authenticate(String login, String role, String deptCode) {
        Map<String, Object> claims = deptCode == null
            ? Map.of("preferred_username", login)
            : Map.of("preferred_username", login, "dept_code", deptCode);
        List<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(role));
        var principal = new DefaultOAuth2AuthenticatedPrincipal(login, claims, authorities);
        SecurityContextHolder.getContext()
            .setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, "n/a", authorities));
    }
}
