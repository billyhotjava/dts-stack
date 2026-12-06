package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovIssueTicket;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovQualityTask;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.domain.governance.GovRuleVersion;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovComplianceBatchRepository;
import com.yuzhi.dts.platform.repository.governance.GovIssueActionRepository;
import com.yuzhi.dts.platform.repository.governance.GovIssueTicketRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityMetricRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityTaskRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleBindingRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleRepository;
import com.yuzhi.dts.platform.repository.governance.GovRuleVersionRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.governance.dto.IssueTicketDto;
import com.yuzhi.dts.platform.service.governance.dto.QualityRunDto;
import com.yuzhi.dts.platform.service.governance.request.IssueTicketUpsertRequest;
import com.yuzhi.dts.platform.service.governance.request.QualityRuleUpsertRequest;
import com.yuzhi.dts.platform.service.modeling.DataStandardSecurity;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import com.yuzhi.dts.platform.service.security.dto.StatementExecutionResult;
import com.yuzhi.dts.platform.web.rest.GovernanceResource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

class QualityAlertAndIssueHardeningTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void resolveAlertsForRuleResolvesMoreThan200ActiveRunsAndSetsAlertRecoveredAt() {
        GovQualityRunRepository runRepo = mock(GovQualityRunRepository.class);
        QualityRunService runService = buildRunService(runRepo, mock(Executor.class), mock(QualityDatasetStatementExecutor.class));

        UUID ruleId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        List<GovQualityRun> activeRuns = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            GovQualityRun run = new GovQualityRun();
            run.setId(UUID.randomUUID());
            run.setDatasetId(datasetId);
            run.setStatus("FAILED");
            run.setAlertStatus("ALERTED");
            activeRuns.add(run);
        }
        when(runRepo.findByRuleIdAndAlertStatus(ruleId, "ALERTED")).thenReturn(activeRuns);

        int resolved = runService.resolveAlertsForRule(ruleId);

        assertThat(resolved).isEqualTo(250);
        assertThat(activeRuns).allSatisfy(run -> {
            assertThat(run.getAlertStatus()).isEqualTo("RESOLVED");
            assertThat(run.getAlertRecoveredAt()).isNotNull();
        });
        verify(runRepo, times(250)).save(any(GovQualityRun.class));
        verify(runRepo, never()).findByRuleId(any(UUID.class), any(Pageable.class));

        QualityRunDto dto = GovernanceMapper.toDto(activeRuns.get(0), List.of());
        assertThat(dto.getAlertStatus()).isEqualTo("RESOLVED");
        assertThat(dto.getAlertRecoveredAt()).isEqualTo(activeRuns.get(0).getAlertRecoveredAt());
    }

    @Test
    void successfulRunResolvesActiveAlertsByRuleAndDatasetAndPopulatesRecoveredAt() {
        GovQualityRunRepository runRepo = mock(GovQualityRunRepository.class);
        QualityDatasetStatementExecutor executor = mock(QualityDatasetStatementExecutor.class);
        QualityRunService runService = buildRunService(runRepo, mock(Executor.class), executor);

        UUID ruleId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        GovRule rule = new GovRule();
        rule.setId(ruleId);
        rule.setName("唯一性检查");
        rule.setEnabled(Boolean.TRUE);
        rule.setAlertEnabled(Boolean.TRUE);
        rule.setAlertOwnerLogin("alice");

        GovRuleVersion version = new GovRuleVersion();
        version.setId(UUID.randomUUID());
        version.setRule(rule);
        version.setDefinition("{\"sql\":\"SELECT id FROM public.orders\"}");

        GovRuleBinding binding = new GovRuleBinding();
        binding.setDatasetId(datasetId);
        binding.setRuleVersion(version);

        GovQualityRun priorAlerted = new GovQualityRun();
        priorAlerted.setId(UUID.randomUUID());
        priorAlerted.setRule(rule);
        priorAlerted.setDatasetId(datasetId);
        priorAlerted.setStatus("FAILED");
        priorAlerted.setAlertStatus("ALERTED");

        UUID currentRunId = UUID.randomUUID();
        GovQualityRun currentRun = new GovQualityRun();
        currentRun.setId(currentRunId);
        currentRun.setRule(rule);
        currentRun.setRuleVersion(version);
        currentRun.setBinding(binding);
        currentRun.setDatasetId(datasetId);
        currentRun.setTriggerType("MANUAL");
        currentRun.setStatus("QUEUED");

        when(runRepo.findById(currentRunId)).thenReturn(Optional.of(currentRun));
        when(runRepo.findByRuleIdAndDatasetIdAndAlertStatus(ruleId, datasetId, "ALERTED"))
            .thenReturn(List.of(priorAlerted));
        when(executor.execute(any(), any())).thenReturn(
            new QualityDatasetStatementExecutor.Execution(
                List.of(new StatementExecutionResult("sql", "sql", StatementExecutionResult.Status.SUCCEEDED, "通过")),
                100,
                0
            )
        );

        ReflectionTestUtils.invokeMethod(runService, "doExecuteRun", currentRunId, Map.of());

        assertThat(priorAlerted.getAlertStatus()).isEqualTo("RESOLVED");
        assertThat(priorAlerted.getAlertRecoveredAt()).isNotNull();
        assertThat(currentRun.getAlertStatus()).isEqualTo("NONE");
        assertThat(currentRun.getAlertRecoveredAt()).isNull();
    }

    @Test
    void dispatchRejectedRunAppliesAlertState() {
        GovQualityRunRepository runRepo = mock(GovQualityRunRepository.class);
        Executor taskExecutor = mock(Executor.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        QualityRunService runService = buildRunService(runRepo, taskExecutor, mock(QualityDatasetStatementExecutor.class), txManager);

        UUID runId = UUID.randomUUID();
        GovRule rule = new GovRule();
        rule.setId(UUID.randomUUID());
        rule.setName("空值检测");
        rule.setEnabled(Boolean.TRUE);
        rule.setAlertEnabled(Boolean.TRUE);
        rule.setAlertOwnerLogin("alert_owner");

        GovQualityRun run = new GovQualityRun();
        run.setId(runId);
        run.setRule(rule);
        run.setDatasetId(UUID.randomUUID());
        run.setTriggerType("MANUAL");
        run.setStatus("QUEUED");

        when(txManager.getTransaction(any(TransactionDefinition.class))).thenReturn(mock(TransactionStatus.class));
        when(runRepo.findById(runId)).thenReturn(Optional.of(run));
        doThrow(new RejectedExecutionException("pool full")).when(taskExecutor).execute(any(Runnable.class));

        ReflectionTestUtils.invokeMethod(runService, "dispatchOne", runId, Map.of());

        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(run.getErrorCategory()).isEqualTo("DISPATCH_REJECTED");
        assertThat(run.getAlertStatus()).isEqualTo("ALERTED");
        assertThat(run.getAlertOwnerLogin()).isEqualTo("alert_owner");
        assertThat(run.getAlertRecoveredAt()).isNull();
    }

    @Test
    void disablingQualityRuleTriggersAlertResolution() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("admin", "n/a", AuthoritiesConstants.ADMIN)
        );
        GovRuleRepository ruleRepo = mock(GovRuleRepository.class);
        GovRuleVersionRepository versionRepo = mock(GovRuleVersionRepository.class);
        GovRuleBindingRepository bindingRepo = mock(GovRuleBindingRepository.class);
        QualityRunService qualityRunService = mock(QualityRunService.class);
        QualityRuleService ruleService = new QualityRuleService(
            ruleRepo,
            versionRepo,
            bindingRepo,
            mock(CatalogDatasetRepository.class),
            mock(DefaultLakeDatasetGuard.class),
            mock(QualityAuditRecorder.class),
            new ObjectMapper().findAndRegisterModules(),
            new GovernanceProperties(),
            mock(AccessChecker.class),
            mock(OrganizationVisibilityService.class),
            mock(QualityEffectiveDepartmentResolver.class),
            mock(QualityDatasetReadGuard.class),
            mock(QualityRulePreflightService.class),
            qualityRunService
        );

        UUID ruleId = UUID.randomUUID();
        GovRule rule = new GovRule();
        rule.setId(ruleId);
        rule.setName("可停用规则");
        rule.setEnabled(Boolean.TRUE);
        when(ruleRepo.findById(ruleId)).thenReturn(Optional.of(rule));
        when(ruleRepo.save(any(GovRule.class))).thenAnswer(inv -> inv.getArgument(0));

        ruleService.toggleRule(ruleId, false, null);
        verify(qualityRunService, times(1)).resolveAlertsForRule(ruleId);

        ruleService.toggleRule(ruleId, true, null);
        verify(qualityRunService, times(1)).resolveAlertsForRule(ruleId);

        // Also test disabling through updateRule
        GovRuleVersion latest = new GovRuleVersion();
        latest.setId(UUID.randomUUID());
        latest.setRule(rule);
        latest.setVersion(1);
        latest.setStatus("PUBLISHED");
        rule.setLatestVersion(latest);
        rule.setEnabled(Boolean.TRUE);
        when(ruleRepo.findByIdForUpdate(ruleId)).thenReturn(Optional.of(rule));
        when(versionRepo.findFirstByRuleIdOrderByVersionDesc(ruleId)).thenReturn(Optional.of(latest));
        when(versionRepo.save(any(GovRuleVersion.class))).thenAnswer(inv -> inv.getArgument(0));

        QualityRuleUpsertRequest updateReq = new QualityRuleUpsertRequest();
        updateReq.setName("可停用规则");
        updateReq.setExpectedVersion(1);
        updateReq.setEnabled(Boolean.FALSE);
        updateReq.setPublishNow(Boolean.FALSE);
        updateReq.setDefinition(Map.of("sql", "SELECT 1"));

        ruleService.updateRule(ruleId, updateReq, "admin", null);
        verify(qualityRunService, times(2)).resolveAlertsForRule(ruleId);
    }

    @Test
    void taskFailureIssuePopulatesOwnerAndAssigneeFromRuleOrDatasetOwner() {
        GovQualityTaskRepository taskRepo = mock(GovQualityTaskRepository.class);
        GovRuleBindingRepository bindingRepo = mock(GovRuleBindingRepository.class);
        GovRuleRepository ruleRepo = mock(GovRuleRepository.class);
        CatalogDatasetRepository datasetRepo = mock(CatalogDatasetRepository.class);
        QualityWorkflowOrchestrator orchestrator = mock(QualityWorkflowOrchestrator.class);
        QualityAuditRecorder auditRecorder = mock(QualityAuditRecorder.class);
        IssueTicketService issueTicketService = mock(IssueTicketService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        QualityTaskService taskService = new QualityTaskService(
            taskRepo,
            bindingRepo,
            ruleRepo,
            datasetRepo,
            orchestrator,
            auditRecorder,
            issueTicketService,
            mock(DataStandardSecurity.class),
            mock(QualityEffectiveDepartmentResolver.class),
            mock(OrganizationVisibilityService.class),
            mock(AccessChecker.class),
            mock(DefaultLakeDatasetGuard.class),
            txManager
        );

        UUID taskId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        UUID ruleId = UUID.randomUUID();

        GovRule rule = new GovRule();
        rule.setId(ruleId);
        rule.setAlertOwnerLogin("rule_alert_owner");
        rule.setOwner("rule_owner");
        when(ruleRepo.findById(ruleId)).thenReturn(Optional.of(rule));

        GovQualityTask taskWithRule = new GovQualityTask();
        taskWithRule.setId(taskId);
        taskWithRule.setName("按规则巡检");
        taskWithRule.setDatasetId(datasetId);
        taskWithRule.setRuleId(ruleId);
        taskWithRule.setEnabled(Boolean.TRUE);

        IssueTicketDto ticketDto = new IssueTicketDto();
        ticketDto.setId(UUID.randomUUID());
        when(issueTicketService.createOrTouchWithDisposition(eq("QUALITY_TASK"), eq(taskId), any(), eq("system"), any()))
            .thenReturn(new IssueTicketService.CreateOrTouchResult(ticketDto, IssueTicketService.CreateOrTouchDisposition.CREATED));

        ReflectionTestUtils.invokeMethod(
            taskService,
            "createIssueForTaskFailure",
            taskWithRule,
            "INTERNAL_ERROR",
            "attempt-1",
            Instant.now()
        );

        // Fallback to dataset owner when task has no ruleId
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setOwner("dataset_owner");
        when(datasetRepo.findById(datasetId)).thenReturn(Optional.of(dataset));

        GovQualityTask taskWithoutRule = new GovQualityTask();
        taskWithoutRule.setId(taskId);
        taskWithoutRule.setName("资产巡检");
        taskWithoutRule.setDatasetId(datasetId);
        taskWithoutRule.setEnabled(Boolean.TRUE);

        ReflectionTestUtils.invokeMethod(
            taskService,
            "createIssueForTaskFailure",
            taskWithoutRule,
            "INTERNAL_ERROR",
            "attempt-2",
            Instant.now()
        );

        ArgumentCaptor<IssueTicketUpsertRequest> reqCaptor = ArgumentCaptor.forClass(IssueTicketUpsertRequest.class);
        verify(issueTicketService, times(2))
            .createOrTouchWithDisposition(eq("QUALITY_TASK"), eq(taskId), reqCaptor.capture(), eq("system"), any());

        assertThat(reqCaptor.getAllValues().get(0).getOwner()).isEqualTo("rule_alert_owner");
        assertThat(reqCaptor.getAllValues().get(0).getAssignedTo()).isEqualTo("rule_alert_owner");
        assertThat(reqCaptor.getAllValues().get(1).getOwner()).isEqualTo("dataset_owner");
        assertThat(reqCaptor.getAllValues().get(1).getAssignedTo()).isEqualTo("dataset_owner");
    }

    @Test
    void nonMaintainerOwnerOrCreatorCanSelfClaimUnassignedTicketButCannotReassignThirdParty() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("alice", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        GovIssueTicketRepository ticketRepo = mock(GovIssueTicketRepository.class);
        AccessChecker accessChecker = mock(AccessChecker.class);
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_CONFIDENTIAL);
        when(ticketRepo.save(any(GovIssueTicket.class))).thenAnswer(inv -> inv.getArgument(0));

        IssueTicketService issueService = new IssueTicketService(
            ticketRepo,
            mock(GovIssueActionRepository.class),
            mock(GovComplianceBatchRepository.class),
            mock(CatalogDatasetRepository.class),
            accessChecker,
            mock(OrganizationVisibilityService.class),
            new GovernanceProperties(),
            mock(QualityAuditRecorder.class),
            mock(QualityEffectiveDepartmentResolver.class),
            mock(QualityDatasetReadGuard.class),
            mock(IssueSourcePolicy.class)
        );

        UUID ticketId = UUID.randomUUID();
        GovIssueTicket unassignedOwned = new GovIssueTicket();
        unassignedOwned.setId(ticketId);
        unassignedOwned.setTitle("数据空值异常");
        unassignedOwned.setStatus("OPEN");
        unassignedOwned.setDataLevel("INTERNAL");
        unassignedOwned.setOwner("alice");
        unassignedOwned.setAssignedTo(null);
        unassignedOwned.setCreatedBy("system");
        when(ticketRepo.findById(ticketId)).thenReturn(Optional.of(unassignedOwned));

        // 1) Owner self-claiming unassigned ticket -> ALLOWED
        IssueTicketUpsertRequest selfClaim = new IssueTicketUpsertRequest();
        selfClaim.setStatus("IN_PROGRESS");
        selfClaim.setAssignedTo("ALICE");
        IssueTicketDto claimed = issueService.update(ticketId, selfClaim, "alice", "D01");
        assertThat(claimed.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(claimed.getAssignedTo()).isEqualTo("alice");
        assertThat(claimed.getAssignedAt()).isNotNull();

        // 2) Owner attempting to assign unassigned ticket to a third person -> 403
        unassignedOwned.setStatus("OPEN");
        unassignedOwned.setAssignedTo(null);
        IssueTicketUpsertRequest assignOther = new IssueTicketUpsertRequest();
        assignOther.setStatus("IN_PROGRESS");
        assignOther.setAssignedTo("charlie");
        assertThatThrownBy(() -> issueService.update(ticketId, assignOther, "alice", "D01"))
            .isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("无权修改问题单指派人");

        // 3) Owner attempting to hijack ticket already assigned to bob -> 403
        unassignedOwned.setAssignedTo("bob");
        IssueTicketUpsertRequest hijack = new IssueTicketUpsertRequest();
        hijack.setStatus("IN_PROGRESS");
        hijack.setAssignedTo("alice");
        assertThatThrownBy(() -> issueService.update(ticketId, hijack, "alice", "D01"))
            .isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("无权修改问题单指派人");

        // 4) Non-maintainer creator claiming unassigned ticket -> ALLOWED
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("bob", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        unassignedOwned.setOwner(null);
        unassignedOwned.setCreatedBy("bob");
        unassignedOwned.setAssignedTo("   ");
        unassignedOwned.setAssignedAt(null);
        IssueTicketUpsertRequest creatorClaim = new IssueTicketUpsertRequest();
        creatorClaim.setStatus("IN_PROGRESS");
        creatorClaim.setAssignedTo("bob");
        IssueTicketDto claimedByCreator = issueService.update(ticketId, creatorClaim, "bob", "D01");
        assertThat(claimedByCreator.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(claimedByCreator.getAssignedTo()).isEqualTo("bob");
    }

    @Test
    @SuppressWarnings("unchecked")
    void issueTicketQueryServiceFailsClosedWhenHighestDataLevelIsNull() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("alice", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        GovIssueTicketRepository ticketRepo = mock(GovIssueTicketRepository.class);
        AccessChecker accessChecker = mock(AccessChecker.class);
        when(accessChecker.resolveHighestDataLevel()).thenReturn(null);

        IssueTicketQueryService queryService = new IssueTicketQueryService(
            ticketRepo,
            accessChecker,
            mock(OrganizationVisibilityService.class),
            mock(QualityEffectiveDepartmentResolver.class)
        );

        UUID ticketId = UUID.randomUUID();
        GovIssueTicket ticket = new GovIssueTicket();
        ticket.setId(ticketId);
        ticket.setTitle("内部问题");
        ticket.setStatus("OPEN");
        ticket.setDataLevel("INTERNAL");
        ticket.setOwner("alice");
        when(ticketRepo.findById(ticketId)).thenReturn(Optional.of(ticket));
        when(ticketRepo.findAll(any(Specification.class), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(ticket)));

        assertThatThrownBy(() -> queryService.get(ticketId, "alice", "D01"))
            .isInstanceOf(AccessDeniedException.class);
        assertThat(queryService.listTickets(null, null, null, null, null, null, null, null, 20, "alice", "D01"))
            .isEmpty();
    }

    @Test
    void ruleHistoryIncludesAlertAndRecoveryFieldsFromQualityRunDto() {
        QualityRunService qualityRunService = mock(QualityRunService.class);
        GovernanceResource resource = new GovernanceResource(
            null,
            qualityRunService,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            new GovernanceProperties(),
            null,
            null,
            null,
            null,
            null,
            null
        );

        UUID ruleId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        Instant finishedAt = Instant.parse("2026-12-03T01:00:00Z");
        Instant recoveredAt = Instant.parse("2026-12-03T01:30:00Z");
        QualityRunDto run = new QualityRunDto();
        run.setId(runId);
        run.setStatus("FAILED");
        run.setFinishedAt(finishedAt);
        run.setRowsTotal(100);
        run.setFailingRowCount(5);
        run.setAlertStatus("RESOLVED");
        run.setAlertOwnerLogin("alert_owner");
        run.setAlertRecoveredAt(recoveredAt);

        when(qualityRunService.recentByRule(ruleId, 10, "D01")).thenReturn(List.of(run));

        List<Map<String, Object>> history = resource.getRuleHistory(ruleId, 10, "D01").getData();
        assertThat(history).hasSize(1);
        Map<String, Object> item = history.get(0);
        assertThat(item).containsEntry("runId", runId);
        assertThat(item).containsEntry("status", "FAILED");
        assertThat(item).containsEntry("failingRows", 5);
        assertThat(item).containsEntry("alertStatus", "RESOLVED");
        assertThat(item).containsEntry("alertOwnerLogin", "alert_owner");
        assertThat(item).containsEntry("alertRecoveredAt", recoveredAt);
    }

    @Test
    void disablingAlertEnabledViaUpdateRuleResolvesActiveAlertsOnce() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("admin", "n/a", AuthoritiesConstants.ADMIN)
        );
        GovRuleRepository ruleRepo = mock(GovRuleRepository.class);
        GovRuleVersionRepository versionRepo = mock(GovRuleVersionRepository.class);
        GovRuleBindingRepository bindingRepo = mock(GovRuleBindingRepository.class);
        QualityRunService qualityRunService = mock(QualityRunService.class);
        QualityRuleService ruleService = new QualityRuleService(
            ruleRepo,
            versionRepo,
            bindingRepo,
            mock(CatalogDatasetRepository.class),
            mock(DefaultLakeDatasetGuard.class),
            mock(QualityAuditRecorder.class),
            new ObjectMapper().findAndRegisterModules(),
            new GovernanceProperties(),
            mock(AccessChecker.class),
            mock(OrganizationVisibilityService.class),
            mock(QualityEffectiveDepartmentResolver.class),
            mock(QualityDatasetReadGuard.class),
            mock(QualityRulePreflightService.class),
            qualityRunService
        );

        UUID ruleId = UUID.randomUUID();
        GovRule rule = new GovRule();
        rule.setId(ruleId);
        rule.setName("告警开关测试规则");
        rule.setEnabled(Boolean.TRUE);
        rule.setAlertEnabled(null); // null defaults to enabled
        GovRuleVersion latest = new GovRuleVersion();
        latest.setId(UUID.randomUUID());
        latest.setRule(rule);
        latest.setVersion(1);
        latest.setStatus("PUBLISHED");
        rule.setLatestVersion(latest);

        when(ruleRepo.findByIdForUpdate(ruleId)).thenReturn(Optional.of(rule));
        when(ruleRepo.findById(ruleId)).thenReturn(Optional.of(rule));
        when(ruleRepo.save(any(GovRule.class))).thenAnswer(inv -> inv.getArgument(0));
        when(versionRepo.findFirstByRuleIdOrderByVersionDesc(ruleId)).thenReturn(Optional.of(latest));
        when(versionRepo.save(any(GovRuleVersion.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1) Transition alertEnabled from default(enabled) -> false while rule stays enabled -> resolves alerts
        QualityRuleUpsertRequest disableAlertReq = new QualityRuleUpsertRequest();
        disableAlertReq.setName("告警开关测试规则");
        disableAlertReq.setExpectedVersion(1);
        disableAlertReq.setEnabled(Boolean.TRUE);
        disableAlertReq.setAlertEnabled(Boolean.FALSE);
        disableAlertReq.setPublishNow(Boolean.FALSE);
        disableAlertReq.setDefinition(Map.of("sql", "SELECT 1"));

        ruleService.updateRule(ruleId, disableAlertReq, "admin", null);
        verify(qualityRunService, times(1)).resolveAlertsForRule(ruleId);

        // 2) Updating again while alertEnabled is already false does NOT re-trigger resolution
        latest.setVersion(2);
        QualityRuleUpsertRequest keepDisabledReq = new QualityRuleUpsertRequest();
        keepDisabledReq.setName("告警开关测试规则");
        keepDisabledReq.setExpectedVersion(2);
        keepDisabledReq.setEnabled(Boolean.TRUE);
        keepDisabledReq.setAlertEnabled(Boolean.FALSE);
        keepDisabledReq.setPublishNow(Boolean.FALSE);
        keepDisabledReq.setDefinition(Map.of("sql", "SELECT 1"));

        ruleService.updateRule(ruleId, keepDisabledReq, "admin", null);
        verify(qualityRunService, times(1)).resolveAlertsForRule(ruleId);
    }

    @Test
    void findBySourceAllowsReassignedNonMaintainerAssigneeAndFailsClosedForUnauthorizedUsers() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("bob", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        GovIssueTicketRepository ticketRepo = mock(GovIssueTicketRepository.class);
        AccessChecker accessChecker = mock(AccessChecker.class);
        IssueSourcePolicy issueSourcePolicy = mock(IssueSourcePolicy.class);

        IssueTicketService issueService = new IssueTicketService(
            ticketRepo,
            mock(GovIssueActionRepository.class),
            mock(GovComplianceBatchRepository.class),
            mock(CatalogDatasetRepository.class),
            accessChecker,
            mock(OrganizationVisibilityService.class),
            new GovernanceProperties(),
            mock(QualityAuditRecorder.class),
            mock(QualityEffectiveDepartmentResolver.class),
            mock(QualityDatasetReadGuard.class),
            issueSourcePolicy
        );

        UUID runId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();
        GovIssueTicket ticket = new GovIssueTicket();
        ticket.setId(ticketId);
        ticket.setTitle("跨部门质量异常问题");
        ticket.setStatus("OPEN");
        ticket.setDataLevel("INTERNAL");
        ticket.setSourceType("QUALITY_RUN");
        ticket.setSourceRefId(runId);
        ticket.setOwnerDept("D01");
        ticket.setOwner("alice");
        ticket.setAssignedTo("bob");
        ticket.setCreatedBy("system");

        doThrow(new AccessDeniedException("当前账号无权访问该数据集"))
            .when(issueSourcePolicy)
            .requireReadableQualityRun(runId, "D02");
        when(ticketRepo.findFirstBySourceTypeIgnoreCaseAndSourceRefIdOrderByCreatedDateDesc("QUALITY_RUN", runId))
            .thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);

        // 1) Reassigned non-maintainer assignee with sufficient clearance -> ALLOWED
        Optional<IssueTicketDto> found = issueService.findBySource("QUALITY_RUN", runId, "bob", "D02");
        assertThat(found).isPresent();
        assertThat(found.orElseThrow().getId()).isEqualTo(ticketId);
        assertThat(found.orElseThrow().getSourceId()).isEqualTo(runId);

        // 2) Same assignee when dataset is non-default-lake (IllegalArgumentException) -> ALLOWED
        doThrow(new IllegalArgumentException("数据质量仅允许选择默认数据湖下的数据集"))
            .when(issueSourcePolicy)
            .requireReadableQualityRun(runId, "D02");
        Optional<IssueTicketDto> foundNonLake = issueService.findBySource("QUALITY_RUN", runId, "bob", "D02");
        assertThat(foundNonLake).isPresent();
        assertThat(foundNonLake.orElseThrow().getId()).isEqualTo(ticketId);

        // 3) Reassigned assignee lacking dataLevel clearance -> FAILS CLOSED (403)
        ticket.setDataLevel("CONFIDENTIAL");
        doThrow(new AccessDeniedException("当前账号无权访问该数据集"))
            .when(issueSourcePolicy)
            .requireReadableQualityRun(runId, "D02");
        assertThatThrownBy(() -> issueService.findBySource("QUALITY_RUN", runId, "bob", "D02"))
            .isInstanceOf(AccessDeniedException.class);

        // 4) Unrelated non-maintainer user -> FAILS CLOSED (403) even for INTERNAL ticket
        ticket.setDataLevel("INTERNAL");
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("charlie", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        assertThatThrownBy(() -> issueService.findBySource("QUALITY_RUN", runId, "charlie", "D02"))
            .isInstanceOf(AccessDeniedException.class);

        // 5) Unrelated user on non-default-lake quality run with linked ticket -> FAILS CLOSED (403)
        doThrow(new IllegalArgumentException("数据质量仅允许选择默认数据湖下的数据集"))
            .when(issueSourcePolicy)
            .requireReadableQualityRun(runId, "D02");
        assertThatThrownBy(() -> issueService.findBySource("QUALITY_RUN", runId, "charlie", "D02"))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void issueTicketQueryServiceMatchesAssignedToCaseInsensitivelyForAssignedToMe() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("ALICE", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        GovIssueTicketRepository ticketRepo = mock(GovIssueTicketRepository.class);
        AccessChecker accessChecker = mock(AccessChecker.class);
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);

        IssueTicketQueryService queryService = new IssueTicketQueryService(
            ticketRepo,
            accessChecker,
            mock(OrganizationVisibilityService.class),
            mock(QualityEffectiveDepartmentResolver.class)
        );

        UUID ticketId = UUID.randomUUID();
        GovIssueTicket ticket = new GovIssueTicket();
        ticket.setId(ticketId);
        ticket.setTitle("大小写登录名工单");
        ticket.setStatus("OPEN");
        ticket.setDataLevel("INTERNAL");
        ticket.setAssignedTo("alice");
        when(ticketRepo.findAll(any(Specification.class), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(ticket)));

        List<IssueTicketDto> results = queryService.listTickets(
            null,
            null,
            null,
            "me",
            null,
            null,
            null,
            null,
            20,
            "ALICE",
            "D01"
        );
        assertThat(results).singleElement().satisfies(dto -> assertThat(dto.getId()).isEqualTo(ticketId));

        jakarta.persistence.criteria.CriteriaBuilder cb = mock(jakarta.persistence.criteria.CriteriaBuilder.class);
        jakarta.persistence.criteria.Root<GovIssueTicket> root = mock(jakarta.persistence.criteria.Root.class);
        jakarta.persistence.criteria.CriteriaQuery<?> cq = mock(jakarta.persistence.criteria.CriteriaQuery.class);
        jakarta.persistence.criteria.Path<Object> path = mock(jakarta.persistence.criteria.Path.class);
        jakarta.persistence.criteria.Expression<String> lowerExpr = mock(jakarta.persistence.criteria.Expression.class);
        when(root.get("assignedTo")).thenReturn(path);
        when(cb.lower(any())).thenReturn(lowerExpr);
        org.mockito.ArgumentCaptor<Specification<GovIssueTicket>> specCaptor =
            org.mockito.ArgumentCaptor.forClass(Specification.class);
        verify(ticketRepo).findAll(specCaptor.capture(), any(Pageable.class));
        specCaptor.getValue().toPredicate(root, cq, cb);
        verify(cb).lower(any());
        verify(cb).equal(lowerExpr, "alice");
    }

    private QualityRunService buildRunService(
        GovQualityRunRepository runRepo,
        Executor taskExecutor,
        QualityDatasetStatementExecutor statementExecutor
    ) {
        return buildRunService(runRepo, taskExecutor, statementExecutor, mock(PlatformTransactionManager.class));
    }

    private QualityRunService buildRunService(
        GovQualityRunRepository runRepo,
        Executor taskExecutor,
        QualityDatasetStatementExecutor statementExecutor,
        PlatformTransactionManager txManager
    ) {
        return new QualityRunService(
            mock(GovRuleRepository.class),
            mock(GovRuleVersionRepository.class),
            mock(GovRuleBindingRepository.class),
            runRepo,
            mock(GovQualityMetricRepository.class),
            mock(CatalogDatasetRepository.class),
            taskExecutor,
            statementExecutor,
            mock(QualityAuditRecorder.class),
            mock(IssueTicketService.class),
            new ObjectMapper(),
            new GovernanceProperties(),
            txManager,
            mock(DefaultLakeDatasetGuard.class),
            mock(QualityDatasetReadGuard.class)
        );
    }
}
