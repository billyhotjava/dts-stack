package com.yuzhi.dts.platform.service.workbench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.domain.governance.GovRuleVersion;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetAccessRequestRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogSchemaDriftEventRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityMetricRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleVersionRepository;
import com.yuzhi.dts.platform.repository.workbench.PlatformNotificationReadRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.governance.DefaultLakeDatasetGuard;
import com.yuzhi.dts.platform.service.governance.IssueTicketService;
import com.yuzhi.dts.platform.service.governance.QualityAuditRecorder;
import com.yuzhi.dts.platform.service.governance.QualityDatasetReadGuard;
import com.yuzhi.dts.platform.service.governance.QualityDatasetStatementExecutor;
import com.yuzhi.dts.platform.service.governance.QualityRunService;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService;
import com.yuzhi.dts.platform.service.security.dto.StatementExecutionResult;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class NotificationAndQualityAlertConvergenceTest {

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("S7/T02: 质量复检恢复通过时，旧 ALERTED 运行自动收口为 RESOLVED；试跑不产生有效告警")
    void qualityRunRecoveryResolvesPriorAlertedRunsAndDryRunDoesNotAlert() {
        GovQualityRunRepository runRepo = mock(GovQualityRunRepository.class);
        QualityDatasetStatementExecutor executor = mock(QualityDatasetStatementExecutor.class);
        QualityRunService runService = new QualityRunService(
            mock(GovRuleRepository.class),
            mock(GovRuleVersionRepository.class),
            mock(GovRuleBindingRepository.class),
            runRepo,
            mock(GovQualityMetricRepository.class),
            mock(CatalogDatasetRepository.class),
            mock(Executor.class),
            executor,
            mock(QualityAuditRecorder.class),
            mock(IssueTicketService.class),
            new ObjectMapper(),
            new GovernanceProperties(),
            mock(PlatformTransactionManager.class),
            mock(DefaultLakeDatasetGuard.class),
            mock(QualityDatasetReadGuard.class)
        );

        UUID ruleId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        GovRule rule = new GovRule();
        rule.setId(ruleId);
        rule.setName("订单号非空规则");
        rule.setEnabled(Boolean.TRUE);
        rule.setAlertEnabled(Boolean.TRUE);
        rule.setAlertOwnerLogin("alice");

        GovRuleVersion ver = new GovRuleVersion();
        ver.setId(UUID.randomUUID());
        ver.setRule(rule);
        ver.setDefinition("{\"sql\":\"SELECT order_no FROM public.orders WHERE order_no IS NULL\"}");

        GovRuleBinding binding = new GovRuleBinding();
        binding.setDatasetId(datasetId);
        binding.setRuleVersion(ver);

        // 1) Dry-run failure must NOT mark ALERTED
        UUID dryRunId = UUID.randomUUID();
        GovQualityRun dryRun = buildRun(dryRunId, rule, ver, binding, datasetId, "DRY_RUN");
        when(runRepo.findById(dryRunId)).thenReturn(Optional.of(dryRun));
        when(executor.execute(any(), any())).thenReturn(
            new QualityDatasetStatementExecutor.Execution(
                List.of(new StatementExecutionResult("sql", "sql", StatementExecutionResult.Status.FAILED, "1条违规", "QUALITY_VIOLATION")),
                10,
                1
            )
        );
        ReflectionTestUtils.invokeMethod(runService, "doExecuteRun", dryRunId, Map.of());
        assertThat(dryRun.getAlertStatus()).isEqualTo("NONE");

        // 2) Real failure marks ALERTED with alertOwnerLogin=alice
        UUID failedRunId = UUID.randomUUID();
        GovQualityRun failedRun = buildRun(failedRunId, rule, ver, binding, datasetId, "MANUAL");
        when(runRepo.findById(failedRunId)).thenReturn(Optional.of(failedRun));
        ReflectionTestUtils.invokeMethod(runService, "doExecuteRun", failedRunId, Map.of());
        assertThat(failedRun.getAlertStatus()).isEqualTo("ALERTED");
        assertThat(failedRun.getAlertOwnerLogin()).isEqualTo("alice");

        // 3) Re-run succeeds -> resolves prior ALERTED run to RESOLVED
        UUID recoveredRunId = UUID.randomUUID();
        GovQualityRun recoveredRun = buildRun(recoveredRunId, rule, ver, binding, datasetId, "MANUAL");
        when(runRepo.findById(recoveredRunId)).thenReturn(Optional.of(recoveredRun));
        when(runRepo.findByRuleId(any(UUID.class), any(Pageable.class))).thenReturn(List.of(recoveredRun, failedRun));
        when(executor.execute(any(), any())).thenReturn(
            new QualityDatasetStatementExecutor.Execution(
                List.of(new StatementExecutionResult("sql", "sql", StatementExecutionResult.Status.SUCCEEDED, "通过")),
                10,
                0
            )
        );
        ReflectionTestUtils.invokeMethod(runService, "doExecuteRun", recoveredRunId, Map.of());

        assertThat(recoveredRun.getAlertStatus()).isEqualTo("NONE");
        assertThat(failedRun.getAlertStatus()).isEqualTo("RESOLVED");
    }

    @Test
    @DisplayName("S7/T02 & S11/T02: 质量告警通知仅向责任人或院级质量维护者展示，排除已恢复/已禁用规则")
    void qualityAlertNotificationsIsolateOwnersAndExcludeResolvedOrDisabled() throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        PlatformNotificationReadRepository readRepo = mock(PlatformNotificationReadRepository.class);
        when(readRepo.findByUserLogin(anyString())).thenReturn(List.of());

        PlatformNotificationQueryService service = new PlatformNotificationQueryService(jdbcTemplate, readRepo);

        ResultSet activeAlice = qualityAlertRs("run-1", "FAILED", "ALERTED", "alice", "订单非空", true, true);
        ResultSet resolvedAlice = qualityAlertRs("run-2", "FAILED", "RESOLVED", "alice", "已恢复规则", true, true);
        ResultSet ackedAlice = qualityAlertRs("run-3", "FAILED", "ACKED", "alice", "已确认规则", true, true);
        ResultSet disabledAlice = qualityAlertRs("run-4", "FAILED", "ALERTED", "alice", "已禁用规则", false, true);
        ResultSet unassigned = qualityAlertRs("run-5", "WARNING", "ALERTED", null, "无责任人规则", true, true);

        stubQualityAlertQuery(jdbcTemplate, List.of(activeAlice, resolvedAlice, ackedAlice, disabledAlice, unassigned));

        // 1) Owner alice (case-insensitive) sees ONLY her active enabled ALERTED run
        List<Map<String, Object>> aliceAlerts = service.list(
            "ALICE", "D01", List.of(AuthoritiesConstants.EMPLOYEE), "QUALITY_ALERT", false, 50
        );
        assertThat(aliceAlerts).extracting(m -> m.get("sourceId")).containsExactly("run-1");
        assertThat(aliceAlerts).extracting(m -> m.get("route")).containsExactly("/governance/rules/runs/run-1");

        // 2) Non-owner regular user bob sees ZERO quality alerts
        List<Map<String, Object>> bobAlerts = service.list(
            "bob", "D01", List.of(AuthoritiesConstants.EMPLOYEE), "QUALITY_ALERT", false, 50
        );
        assertThat(bobAlerts).isEmpty();

        // 3) Another dept owner carol (non-owner, non-institute) sees ZERO quality alerts
        List<Map<String, Object>> carolAlerts = service.list(
            "carol", "D02", List.of(AuthoritiesConstants.DEPT_DATA_OWNER), "QUALITY_ALERT", false, 50
        );
        assertThat(carolAlerts).isEmpty();

        // 4) Institute maintainer sees active enabled alerts (run-1 and run-5), still excludes RESOLVED/ACKED/disabled
        List<Map<String, Object>> instAlerts = service.list(
            "inst_owner", "D00", List.of(AuthoritiesConstants.INST_DATA_OWNER), "QUALITY_ALERT", false, 50
        );
        assertThat(instAlerts).extracting(m -> m.get("sourceId")).containsExactlyInAnyOrder("run-1", "run-5");
    }

    @Test
    @DisplayName("GAP-18 P2: 质量问题单改派 assignedTo 后，新指派人可接收有效质量告警通知，且对无关用户及已关闭工单保持隔离")
    void qualityAlertNotificationsFollowReassignedTicketAssigneeAndIsolateUnrelatedUsers() throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        PlatformNotificationReadRepository readRepo = mock(PlatformNotificationReadRepository.class);
        when(readRepo.findByUserLogin(anyString())).thenReturn(List.of());

        PlatformNotificationQueryService service = new PlatformNotificationQueryService(jdbcTemplate, readRepo);

        // Simulate active quality run owned by alice, whose open linked issue ticket was reassigned to bob,
        // plus a resolved/disabled run also assigned to bob (must remain excluded).
        stubQualityAlertQueryWithReassignment(
            jdbcTemplate,
            List.of(
                new QualityAlertFixture("run-active", "FAILED", "ALERTED", "alice", "订单主键非空", true, true, "bob"),
                new QualityAlertFixture("run-resolved", "FAILED", "RESOLVED", "alice", "已恢复规则", true, true, "bob"),
                new QualityAlertFixture("run-disabled", "FAILED", "ALERTED", "alice", "已禁用规则", false, true, "bob"),
                new QualityAlertFixture("run-other-ticket", "WARNING", "ALERTED", "alice", "另一规则", true, true, "dave")
            )
        );

        // 1) Reassigned assignee bob (case-insensitive) receives ONLY active enabled alert run-active
        List<Map<String, Object>> bobAlerts = service.list(
            "BOB", "D01", List.of(AuthoritiesConstants.EMPLOYEE), "QUALITY_ALERT", false, 50
        );
        assertThat(bobAlerts).extracting(m -> m.get("sourceId")).containsExactly("run-active");

        // 2) Original owner alice still receives her active alerts
        List<Map<String, Object>> aliceAlerts = service.list(
            "alice", "D01", List.of(AuthoritiesConstants.EMPLOYEE), "QUALITY_ALERT", false, 50
        );
        assertThat(aliceAlerts).extracting(m -> m.get("sourceId")).containsExactlyInAnyOrder("run-active", "run-other-ticket");

        // 3) Unrelated user carol receives ZERO quality alerts
        List<Map<String, Object>> carolAlerts = service.list(
            "carol", "D02", List.of(AuthoritiesConstants.EMPLOYEE), "QUALITY_ALERT", false, 50
        );
        assertThat(carolAlerts).isEmpty();

        // 4) Direct predicate checks: reassigned assignee requires ALERTED + enabled rule + non-blank actor
        assertThat(service.isQualityAlertVisible("ALERTED", true, true, "alice", true, "bob", false)).isTrue();
        assertThat(service.isQualityAlertVisible("ALERTED", true, true, "alice", false, "bob", false)).isFalse();
        assertThat(service.isQualityAlertVisible("RESOLVED", true, true, "alice", true, "bob", false)).isFalse();
        assertThat(service.isQualityAlertVisible("ALERTED", false, true, "alice", true, "bob", false)).isFalse();
        assertThat(service.isQualityAlertVisible("ALERTED", true, false, "alice", true, "bob", false)).isFalse();
        assertThat(service.isQualityAlertVisible("ALERTED", true, true, "alice", true, "   ", false)).isFalse();
    }

    @Test
    @DisplayName("S7/T02 & S11/T03: 工作台质量待办仅显示 ALERTED 且启用规则，并按责任人/院级维护者隔离")
    void workbenchQualityTodosConvergeOnActiveAlertedRunsAndOwnerIsolation() {
        GovQualityRunRepository runRepo = mock(GovQualityRunRepository.class);
        CatalogSchemaDriftEventRepository driftRepo = mock(CatalogSchemaDriftEventRepository.class);
        DatasetDataAccessApprovalService approvalService = mock(DatasetDataAccessApprovalService.class);
        when(approvalService.listPendingTasksForCurrentUser(any())).thenReturn(List.of());
        when(driftRepo.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        GovRule enabledRule = new GovRule();
        enabledRule.setId(UUID.randomUUID());
        enabledRule.setName("启用规则");
        enabledRule.setEnabled(Boolean.TRUE);
        enabledRule.setAlertEnabled(Boolean.TRUE);
        enabledRule.setAlertOwnerLogin("alice");

        GovRule disabledRule = new GovRule();
        disabledRule.setId(UUID.randomUUID());
        disabledRule.setName("禁用规则");
        disabledRule.setEnabled(Boolean.FALSE);
        disabledRule.setAlertEnabled(Boolean.TRUE);
        disabledRule.setAlertOwnerLogin("alice");

        GovQualityRun activeAlert = new GovQualityRun();
        activeAlert.setId(UUID.randomUUID());
        activeAlert.setRule(enabledRule);
        activeAlert.setStatus("FAILED");
        activeAlert.setAlertStatus("ALERTED");
        activeAlert.setAlertOwnerLogin("alice");
        activeAlert.setTriggerType("MANUAL");

        GovQualityRun resolvedAlert = new GovQualityRun();
        resolvedAlert.setId(UUID.randomUUID());
        resolvedAlert.setRule(enabledRule);
        resolvedAlert.setStatus("FAILED");
        resolvedAlert.setAlertStatus("RESOLVED");
        resolvedAlert.setAlertOwnerLogin("alice");
        resolvedAlert.setTriggerType("MANUAL");

        GovQualityRun disabledRuleAlert = new GovQualityRun();
        disabledRuleAlert.setId(UUID.randomUUID());
        disabledRuleAlert.setRule(disabledRule);
        disabledRuleAlert.setStatus("FAILED");
        disabledRuleAlert.setAlertStatus("ALERTED");
        disabledRuleAlert.setAlertOwnerLogin("alice");
        disabledRuleAlert.setTriggerType("MANUAL");

        when(runRepo.findTop100ByStatusOrderByCreatedDateDesc("FAILED"))
            .thenReturn(List.of(activeAlert, resolvedAlert, disabledRuleAlert));
        when(runRepo.findTop100ByStatusOrderByCreatedDateDesc("WARNING")).thenReturn(List.of());

        WorkbenchService workbenchService = new WorkbenchService(
            mock(CatalogDatasetRepository.class),
            driftRepo,
            runRepo,
            approvalService,
            mock(CatalogDatasetAccessRequestRepository.class)
        );

        // Owner alice -> only sees activeAlert
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("alice", "n/a", AuthorityUtils.createAuthorityList(AuthoritiesConstants.EMPLOYEE))
        );
        List<Map<String, Object>> aliceTodos = workbenchService.todoItems("D01");
        assertThat(aliceTodos)
            .filteredOn(m -> "QUALITY".equals(m.get("type")))
            .extracting(m -> m.get("id"))
            .containsExactly(activeAlert.getId().toString());

        // Non-owner bob -> sees zero quality todos
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("bob", "n/a", AuthorityUtils.createAuthorityList(AuthoritiesConstants.EMPLOYEE))
        );
        List<Map<String, Object>> bobTodos = workbenchService.todoItems("D01");
        assertThat(bobTodos).filteredOn(m -> "QUALITY".equals(m.get("type"))).isEmpty();

        // Institute maintainer -> sees activeAlert, still excludes resolvedAlert and disabledRuleAlert
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("inst", "n/a", AuthorityUtils.createAuthorityList(AuthoritiesConstants.INST_DATA_OWNER))
        );
        List<Map<String, Object>> instTodos = workbenchService.todoItems("D00");
        assertThat(instTodos)
            .filteredOn(m -> "QUALITY".equals(m.get("type")))
            .extracting(m -> m.get("id"))
            .containsExactly(activeAlert.getId().toString());
    }

    @Test
    @DisplayName("S11/T02: 新增报表通知严格按完整部门编码（10不误匹配100）、角色交集、密级上限及发布状态过滤")
    void newReportNotificationsEnforceExactDeptTokenRoleAndClassificationRules() {
        PlatformNotificationQueryService service = new PlatformNotificationQueryService(
            mock(JdbcTemplate.class),
            mock(PlatformNotificationReadRepository.class)
        );
        Instant now = Instant.now();

        // Exact dept token matching: "10" must NOT match "100"
        assertThat(PlatformNotificationQueryService.matchesDeptCode("100,200", "10")).isFalse();
        assertThat(PlatformNotificationQueryService.matchesDeptCode("100,200", "100")).isTrue();
        assertThat(PlatformNotificationQueryService.matchesDeptCode("10, 20", "10")).isTrue();

        Set<String> employeeInternalRoles = Set.of(AuthoritiesConstants.EMPLOYEE, "ROLE_INTERNAL");
        Set<String> internalClearance = Set.of("PUBLIC", "INTERNAL");
        Set<String> secretClearance = Set.of("PUBLIC", "INTERNAL", "SECRET");

        // 1) Dept prefix trap: report for dept "100" must NOT be visible to user in dept "10"
        assertThat(
            service.isReportNotificationVisible(
                "rpt-100", "DASHBOARD", "100", "ROLE_EMPLOYEE", "INTERNAL", "admin",
                true, null, now, "u10", "10", employeeInternalRoles, internalClearance, false, false
            )
        ).isFalse();

        // 2) Exact dept + role + clearance match -> visible
        assertThat(
            service.isReportNotificationVisible(
                "rpt-100", "DASHBOARD", "100,200", "ROLE_EMPLOYEE", "INTERNAL", "admin",
                true, null, now, "u100", "100", employeeInternalRoles, internalClearance, false, false
            )
        ).isTrue();

        // 3) Role mismatch: report requires ROLE_DEPT_LEADER -> employee cannot see
        assertThat(
            service.isReportNotificationVisible(
                "rpt-leader", "DASHBOARD", "100", "ROLE_DEPT_LEADER", "INTERNAL", "admin",
                true, null, now, "u100", "100", employeeInternalRoles, internalClearance, false, false
            )
        ).isFalse();

        // 4) Classification exceeded: SECRET report hidden from INTERNAL user, visible to SECRET user
        assertThat(
            service.isReportNotificationVisible(
                "rpt-secret", "DASHBOARD", "100", "ROLE_EMPLOYEE", "SECRET", "admin",
                true, null, now, "u100", "100", employeeInternalRoles, internalClearance, false, false
            )
        ).isFalse();
        assertThat(
            service.isReportNotificationVisible(
                "rpt-secret", "DASHBOARD", "100", "ROLE_EMPLOYEE", "SECRET", "admin",
                true, null, now, "u100", "100", Set.of(AuthoritiesConstants.EMPLOYEE, "ROLE_SECRET"), secretClearance, false, false
            )
        ).isTrue();

        // 5) Disabled or expired report -> hidden
        assertThat(
            service.isReportNotificationVisible(
                "rpt-disabled", "DASHBOARD", "100", "ROLE_EMPLOYEE", "INTERNAL", "admin",
                false, null, now, "u100", "100", employeeInternalRoles, internalClearance, false, false
            )
        ).isFalse();
        assertThat(
            service.isReportNotificationVisible(
                "rpt-expired", "DASHBOARD", "100", "ROLE_EMPLOYEE", "INTERNAL", "admin",
                true, now.minusSeconds(60), now, "u100", "100", employeeInternalRoles, internalClearance, false, false
            )
        ).isFalse();

        // 6) PUBLIC report with dept_codes="100" still enforces exact dept token
        assertThat(
            service.isReportNotificationVisible(
                "rpt-pub-100", "DASHBOARD", "100", null, "PUBLIC", "admin",
                true, null, now, "u10", "10", employeeInternalRoles, internalClearance, false, false
            )
        ).isFalse();
        assertThat(
            service.isReportNotificationVisible(
                "rpt-pub-all", "DASHBOARD", null, null, "PUBLIC", "admin",
                true, null, now, "u10", "10", employeeInternalRoles, internalClearance, false, false
            )
        ).isTrue();
    }

    @SuppressWarnings("unchecked")
    private static void stubQualityAlertQuery(JdbcTemplate jdbcTemplate, List<ResultSet> rows) {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            RowMapper<Map<String, Object>> mapper = inv.getArgument(1);
            if (!sql.contains("gov_quality_run")) {
                return List.of();
            }
            assertThat(sql)
                .contains("alert_status")
                .contains("ALERTED")
                .contains("rl.enabled")
                .contains("catalog_dataset")
                .contains("d.owner")
                .contains("gov_issue_ticket")
                .contains("assigned_to");
            List<Map<String, Object>> out = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                out.add(mapper.mapRow(rows.get(i), i));
            }
            return out;
        });
    }

    private record QualityAlertFixture(
        String id,
        String status,
        String alertStatus,
        String targetOwner,
        String ruleName,
        boolean ruleEnabled,
        boolean ruleAlertEnabled,
        String openTicketAssignedTo
    ) {}

    @SuppressWarnings("unchecked")
    private static void stubQualityAlertQueryWithReassignment(
        JdbcTemplate jdbcTemplate,
        List<QualityAlertFixture> fixtures
    ) {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            RowMapper<Map<String, Object>> mapper = inv.getArgument(1);
            if (!sql.contains("gov_quality_run")) {
                return List.of();
            }
            assertThat(sql)
                .contains("gov_issue_ticket")
                .contains("assigned_to")
                .contains("source_type")
                .contains("source_ref_id")
                .contains("problem_key");
            String actorParam = "";
            if (inv.getArguments().length > 2 && inv.getArgument(2) != null) {
                Object rawArg = inv.getArgument(2);
                if (rawArg instanceof Object[] arr) {
                    if (arr.length > 0 && arr[0] != null) {
                        actorParam = String.valueOf(arr[0]).trim();
                    }
                } else {
                    actorParam = String.valueOf(rawArg).trim();
                }
            }
            assertThat(actorParam).isNotBlank();
            List<Map<String, Object>> out = new ArrayList<>();
            for (int i = 0; i < fixtures.size(); i++) {
                QualityAlertFixture f = fixtures.get(i);
                boolean assignedMatch =
                    f.openTicketAssignedTo() != null &&
                    !actorParam.isEmpty() &&
                    f.openTicketAssignedTo().equalsIgnoreCase(actorParam);
                ResultSet rs = qualityAlertRs(
                    f.id(),
                    f.status(),
                    f.alertStatus(),
                    f.targetOwner(),
                    f.ruleName(),
                    f.ruleEnabled(),
                    f.ruleAlertEnabled(),
                    assignedMatch
                );
                out.add(mapper.mapRow(rs, i));
            }
            return out;
        });
    }

    private static ResultSet qualityAlertRs(
        String id,
        String status,
        String alertStatus,
        String targetOwner,
        String ruleName,
        boolean ruleEnabled,
        boolean ruleAlertEnabled
    ) throws Exception {
        return qualityAlertRs(id, status, alertStatus, targetOwner, ruleName, ruleEnabled, ruleAlertEnabled, false);
    }

    private static ResultSet qualityAlertRs(
        String id,
        String status,
        String alertStatus,
        String targetOwner,
        String ruleName,
        boolean ruleEnabled,
        boolean ruleAlertEnabled,
        boolean ticketAssignedToActor
    ) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("id")).thenReturn(id);
        when(rs.getString("status")).thenReturn(status);
        when(rs.getString("alert_status")).thenReturn(alertStatus);
        when(rs.getString("alert_target_owner")).thenReturn(targetOwner);
        when(rs.getString("rule_name")).thenReturn(ruleName);
        when(rs.getString("message")).thenReturn("存在违规数据");
        when(rs.getBoolean("rule_enabled")).thenReturn(ruleEnabled);
        when(rs.getBoolean("rule_alert_enabled")).thenReturn(ruleAlertEnabled);
        when(rs.getBoolean("ticket_assigned_to_actor")).thenReturn(ticketAssignedToActor);
        when(rs.getTimestamp("created_date")).thenReturn(Timestamp.from(Instant.now()));
        return rs;
    }

    private static GovQualityRun buildRun(
        UUID runId,
        GovRule rule,
        GovRuleVersion ver,
        GovRuleBinding binding,
        UUID datasetId,
        String triggerType
    ) {
        GovQualityRun run = new GovQualityRun();
        run.setId(runId);
        run.setRule(rule);
        run.setRuleVersion(ver);
        run.setBinding(binding);
        run.setDatasetId(datasetId);
        run.setTriggerType(triggerType);
        run.setTriggerRef("alice");
        run.setStatus("QUEUED");
        return run;
    }
}
