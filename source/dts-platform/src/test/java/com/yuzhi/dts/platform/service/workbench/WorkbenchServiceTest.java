package com.yuzhi.dts.platform.service.workbench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogSchemaDriftEvent;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetAccessRequestRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogSchemaDriftEventRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.PendingLifecycleRequestView;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

class WorkbenchServiceTest {

    private CatalogDatasetRepository datasetRepository;
    private CatalogSchemaDriftEventRepository driftRepository;
    private GovQualityRunRepository qualityRunRepository;
    private DatasetDataAccessApprovalService accessApprovalService;
    private CatalogDatasetAccessRequestRepository accessRequestRepository;
    private CatalogGovernanceWorkbenchService governanceWorkbenchService;
    private WorkbenchService workbenchService;

    @BeforeEach
    void setUp() {
        datasetRepository = mock(CatalogDatasetRepository.class);
        driftRepository = mock(CatalogSchemaDriftEventRepository.class);
        qualityRunRepository = mock(GovQualityRunRepository.class);
        accessApprovalService = mock(DatasetDataAccessApprovalService.class);
        accessRequestRepository = mock(CatalogDatasetAccessRequestRepository.class);
        governanceWorkbenchService = mock(CatalogGovernanceWorkbenchService.class);

        when(accessApprovalService.listPendingTasksForCurrentUser(anyString())).thenReturn(List.of());
        when(accessApprovalService.listPendingTasksForCurrentUser(null)).thenReturn(List.of());
        when(qualityRunRepository.findTop100ByStatusOrderByCreatedDateDesc(anyString())).thenReturn(List.of());
        when(driftRepository.findAll(org.mockito.ArgumentMatchers.any(Pageable.class)))
            .thenReturn(Page.<CatalogSchemaDriftEvent>empty());

        workbenchService = new WorkbenchService(
            datasetRepository,
            driftRepository,
            qualityRunRepository,
            accessApprovalService,
            accessRequestRepository,
            governanceWorkbenchService
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void institutePrivilegedRoleAggregatesAllThreeLifecycleSourcesInstituteWideEvenWithOwnActiveDept() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "inst_owner",
                "n/a",
                AuthorityUtils.createAuthorityList(AuthoritiesConstants.INST_DATA_OWNER)
            )
        );
        UUID legacyId = UUID.randomUUID();
        UUID controlId = UUID.randomUUID();
        UUID storageId = UUID.randomUUID();
        UUID ds1 = UUID.randomUUID();
        UUID ds2 = UUID.randomUUID();
        Instant now = Instant.now();

        when(governanceWorkbenchService.pendingLifecycleRequests(null, 50)).thenReturn(
            List.of(
                new PendingLifecycleRequestView(
                    legacyId,
                    ds1,
                    "d1_orders",
                    "D01",
                    "ARCHIVE",
                    "PENDING",
                    "IN_USE",
                    "ARCHIVED",
                    "到期归档",
                    "alice",
                    now,
                    "LEGACY_REQUEST",
                    null,
                    null,
                    "INTERNAL"
                ),
                new PendingLifecycleRequestView(
                    controlId,
                    ds2,
                    "d2_finance",
                    "D02",
                    "PERMANENT_DESTROY",
                    "SECOND_APPROVAL_PENDING",
                    "TRASHED",
                    "DESTROYED",
                    "二次销毁审批",
                    "bob",
                    now,
                    "CONTROL_ACTION",
                    null,
                    null,
                    "SECRET"
                ),
                new PendingLifecycleRequestView(
                    storageId,
                    null,
                    "订单接入 · ods.ods_orders",
                    "D02",
                    "INGESTION_STORAGE",
                    "PENDING",
                    "UNAPPROVED",
                    "STORAGE_APPROVED",
                    "首期入湖",
                    "carol",
                    now,
                    "INGESTION_STORAGE",
                    77L,
                    "ods.ods_orders",
                    null
                )
            )
        );

        List<Map<String, Object>> todos = workbenchService.todoItems("D00");

        verify(governanceWorkbenchService).pendingLifecycleRequests(null, 50);
        List<Map<String, Object>> lifecycleTodos = todos
            .stream()
            .filter(item -> "LIFECYCLE_APPROVAL".equals(item.get("type")))
            .toList();
        assertThat(lifecycleTodos).hasSize(3);
        assertThat(lifecycleTodos)
            .extracting(item -> item.get("sourceKind"))
            .containsExactly("LEGACY_REQUEST", "CONTROL_ACTION", "INGESTION_STORAGE");
        assertThat(lifecycleTodos.get(0)).containsEntry("route", "/catalog/assets").containsEntry("ownerDept", "D01");
        assertThat(lifecycleTodos.get(1))
            .containsEntry("status", "SECOND_APPROVAL_PENDING")
            .containsEntry("route", "/catalog/assets")
            .containsEntry("message", "二次销毁审批");
        assertThat(lifecycleTodos.get(2))
            .containsEntry("taskId", 77L)
            .containsEntry("targetTable", "ods.ods_orders")
            .containsEntry("route", "/foundation/data-sources/access/77");
    }

    @Test
    void deptScopedRoleAndGovStewardUseDeptIsolationAndFailClosedWhenActiveDeptMissing() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "dept_owner",
                "n/a",
                AuthorityUtils.createAuthorityList(AuthoritiesConstants.DEPT_DATA_OWNER)
            )
        );
        when(governanceWorkbenchService.pendingLifecycleRequests("D01", 50)).thenReturn(
            List.of(
                new PendingLifecycleRequestView(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    "d1_orders",
                    "D01",
                    "ARCHIVE",
                    "PENDING",
                    "IN_USE",
                    "ARCHIVED",
                    null,
                    "alice",
                    Instant.now(),
                    "LEGACY_REQUEST",
                    null,
                    null,
                    null
                )
            )
        );

        List<Map<String, Object>> scopedTodos = workbenchService.todoItems(" D01 ");
        verify(governanceWorkbenchService).pendingLifecycleRequests("D01", 50);
        assertThat(scopedTodos).filteredOn(m -> "LIFECYCLE_APPROVAL".equals(m.get("type"))).hasSize(1);

        // Missing/blank dept fails closed without calling pendingLifecycleRequests(null, 50)
        List<Map<String, Object>> emptyDeptTodos = workbenchService.todoItems("  ");
        verify(governanceWorkbenchService, never()).pendingLifecycleRequests(eqNull(), anyInt());
        assertThat(emptyDeptTodos).filteredOn(m -> "LIFECYCLE_APPROVAL".equals(m.get("type"))).isEmpty();

        // ROLE_GOV_ADMIN gets lifecycle todos routed to /catalog/assets (not infra access detail route)
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "gov_admin",
                "n/a",
                AuthorityUtils.createAuthorityList("ROLE_GOV_ADMIN")
            )
        );
        when(governanceWorkbenchService.pendingLifecycleRequests("D02", 50)).thenReturn(
            List.of(
                new PendingLifecycleRequestView(
                    UUID.randomUUID(),
                    null,
                    "任务 #88 · ods.ods_t2",
                    "D02",
                    "INGESTION_STORAGE",
                    "PENDING",
                    "UNAPPROVED",
                    "STORAGE_APPROVED",
                    null,
                    "dave",
                    Instant.now(),
                    "INGESTION_STORAGE",
                    88L,
                    "ods.ods_t2",
                    null
                )
            )
        );
        List<Map<String, Object>> govTodos = workbenchService.todoItems("D02");
        assertThat(govTodos)
            .filteredOn(m -> "LIFECYCLE_APPROVAL".equals(m.get("type")))
            .singleElement()
            .satisfies(item -> assertThat(item.get("route")).isEqualTo("/catalog/assets"));
    }

    @Test
    void employeeDoesNotSeeLifecycleApprovalTodosAndFiveArgConstructorRemainsCompatible() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "emp",
                "n/a",
                AuthorityUtils.createAuthorityList(AuthoritiesConstants.EMPLOYEE)
            )
        );

        List<Map<String, Object>> empTodos = workbenchService.todoItems("D01");
        assertThat(empTodos).filteredOn(m -> "LIFECYCLE_APPROVAL".equals(m.get("type"))).isEmpty();
        verify(governanceWorkbenchService, never()).pendingLifecycleRequests(anyString(), anyInt());
        verify(governanceWorkbenchService, never()).pendingLifecycleRequests(eqNull(), anyInt());

        WorkbenchService legacyService = new WorkbenchService(
            datasetRepository,
            driftRepository,
            qualityRunRepository,
            accessApprovalService,
            accessRequestRepository
        );
        assertThat(legacyService.todoItems("D01")).isEmpty();
    }

    @Test
    void qualityAlertTodoRoutesToRunDetailAndFallsBackToDatasetOwnerAndPullsAssignedIssueTickets() {
        UUID datasetId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID issueId = UUID.randomUUID();
        GovRule rule = new GovRule();
        rule.setId(UUID.randomUUID());
        rule.setName("客户手机号格式");
        rule.setEnabled(Boolean.TRUE);
        rule.setAlertEnabled(Boolean.TRUE);
        GovQualityRun alertedRun = new GovQualityRun();
        alertedRun.setId(runId);
        alertedRun.setRule(rule);
        alertedRun.setDatasetId(datasetId);
        alertedRun.setStatus("FAILED");
        alertedRun.setAlertStatus("ALERTED");
        alertedRun.setTriggerType("MANUAL");

        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setOwner("alice");
        when(datasetRepository.findById(datasetId)).thenReturn(java.util.Optional.of(dataset));
        when(qualityRunRepository.findTop100ByStatusOrderByCreatedDateDesc("FAILED")).thenReturn(List.of(alertedRun));
        when(qualityRunRepository.findTop100ByStatusOrderByCreatedDateDesc("WARNING")).thenReturn(List.of());

        org.springframework.jdbc.core.JdbcTemplate jdbcTemplate = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        org.springframework.test.util.ReflectionTestUtils.setField(workbenchService, "jdbcTemplate", jdbcTemplate);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenReturn(0L);
        when(jdbcTemplate.query(anyString(), org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Map<String, Object>>>any(), org.mockito.ArgumentMatchers.any(Object[].class)))
            .thenAnswer(inv -> {
                String sql = inv.getArgument(0);
                if (sql.contains("gov_issue_ticket")) {
                    return List.of(
                        Map.of(
                            "type", "QUALITY_ISSUE",
                            "id", issueId.toString(),
                            "title", "修复客户手机号空值",
                            "status", "OPEN",
                            "route", "/governance/rules/runs/" + runId + "?issueId=" + issueId
                        )
                    );
                }
                return List.of();
            });

        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "ALICE",
                "n/a",
                AuthorityUtils.createAuthorityList(AuthoritiesConstants.EMPLOYEE)
            )
        );

        List<Map<String, Object>> todos = workbenchService.todoItems("D01");

        assertThat(todos)
            .filteredOn(item -> "QUALITY".equals(item.get("type")))
            .singleElement()
            .satisfies(item -> {
                assertThat(item.get("alertOwnerLogin")).isEqualTo("alice");
                assertThat(item.get("route")).isEqualTo("/governance/rules/runs/" + runId);
            });
        assertThat(todos)
            .filteredOn(item -> "QUALITY_ISSUE".equals(item.get("type")))
            .singleElement()
            .satisfies(item -> {
                assertThat(item.get("id")).isEqualTo(issueId.toString());
                assertThat(item.get("route")).isEqualTo("/governance/rules/runs/" + runId + "?issueId=" + issueId);
            });
    }

    private static UUID eqNullUuid() {
        return org.mockito.ArgumentMatchers.isNull();
    }

    private static String eqNull() {
        return org.mockito.ArgumentMatchers.isNull();
    }
}
