package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovIssueAction;
import com.yuzhi.dts.platform.domain.governance.GovIssueTicket;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.domain.governance.GovRuleBinding;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovComplianceBatchRepository;
import com.yuzhi.dts.platform.repository.governance.GovIssueActionRepository;
import com.yuzhi.dts.platform.repository.governance.GovIssueTicketRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.governance.request.IssueActionRequest;
import com.yuzhi.dts.platform.service.governance.request.IssueTicketUpsertRequest;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.access.AccessDeniedException;

@ExtendWith(MockitoExtension.class)
class IssueTicketServiceAutomaticAuditTest {

    private static final UUID SOURCE_ID = UUID.fromString("10000000-0000-0000-0000-000000000081");
    private static final UUID TICKET_ID = UUID.fromString("20000000-0000-0000-0000-000000000081");

    @Mock private GovIssueTicketRepository ticketRepository;
    @Mock private GovIssueActionRepository actionRepository;
    @Mock private GovComplianceBatchRepository batchRepository;
    @Mock private CatalogDatasetRepository datasetRepository;
    @Mock private AccessChecker accessChecker;
    @Mock private OrganizationVisibilityService organizationVisibilityService;
    @Mock private QualityAuditRecorder qualityAuditRecorder;
    @Mock private QualityEffectiveDepartmentResolver departmentResolver;
    @Mock private QualityDatasetReadGuard datasetReadGuard;
    @Mock private IssueSourcePolicy issueSourcePolicy;
    @Mock private GovQualityRunRepository runRepository;

    private IssueTicketService service;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        service = new IssueTicketService(
            ticketRepository,
            actionRepository,
            batchRepository,
            datasetRepository,
            accessChecker,
            organizationVisibilityService,
            new GovernanceProperties(),
            qualityAuditRecorder,
            departmentResolver,
            datasetReadGuard,
            issueSourcePolicy,
            runRepository
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void automaticCreateReturnsDispositionWithoutDuplicatingBuiltInAudit() {
        when(ticketRepository.findFirstBySourceTypeIgnoreCaseAndSourceRefIdAndStatusInOrderByCreatedDateDesc(
            "QUALITY_RUN",
            SOURCE_ID,
            List.of("OPEN", "IN_PROGRESS", "RESOLVED")
        )).thenReturn(Optional.empty());
        when(ticketRepository.save(any(GovIssueTicket.class))).thenAnswer(invocation -> {
            GovIssueTicket ticket = invocation.getArgument(0);
            ticket.setId(TICKET_ID);
            return ticket;
        });

        IssueTicketService.CreateOrTouchResult result = service.createOrTouchWithDisposition(
            "QUALITY_RUN",
            SOURCE_ID,
            request(),
            "system",
            null
        );

        assertThat(result.disposition()).isEqualTo(IssueTicketService.CreateOrTouchDisposition.CREATED);
        assertThat(result.ticket().getId()).isEqualTo(TICKET_ID);
        verify(qualityAuditRecorder, never()).recordAction(eq("GOV_ISSUE_CREATE"), any(AuditStage.class), any(), any());
    }

    @Test
    void repeatedQualityFailureReopensAndTouchesTheSameProblem() {
        String problemKey = "quality:dataset:binding:EXECUTION_ERROR";
        GovIssueTicket existing = new GovIssueTicket();
        existing.setId(TICKET_ID);
        existing.setStatus("RESOLVED");
        existing.setResolution("previous recovery");
        existing.setProblemKey(problemKey);
        when(ticketRepository.findFirstByProblemKeyAndStatusInOrderByCreatedDateDesc(
            problemKey,
            List.of("OPEN", "IN_PROGRESS", "RESOLVED")
        )).thenReturn(Optional.of(existing));

        IssueTicketService.CreateOrTouchResult result = service.createOrTouchQualityProblem(
            problemKey,
            SOURCE_ID,
            request(),
            "quality-workflow",
            "new failure evidence"
        );

        assertThat(result.disposition()).isEqualTo(IssueTicketService.CreateOrTouchDisposition.TOUCHED);
        assertThat(existing.getStatus()).isEqualTo("OPEN");
        assertThat(existing.getResolution()).isNull();
        verify(actionRepository).save(any(GovIssueAction.class));
    }

    @Test
    void successfulRunResolvesAllOpenProblemsForTheSameBinding() {
        UUID datasetId = UUID.fromString("30000000-0000-0000-0000-000000000081");
        UUID bindingId = UUID.fromString("40000000-0000-0000-0000-000000000081");
        GovRuleBinding binding = new GovRuleBinding();
        binding.setId(bindingId);
        GovQualityRun run = new GovQualityRun();
        run.setId(SOURCE_ID);
        run.setDatasetId(datasetId);
        run.setBinding(binding);
        GovIssueTicket open = new GovIssueTicket();
        open.setId(TICKET_ID);
        open.setStatus("OPEN");
        when(ticketRepository.findByProblemKeyStartingWithAndStatusInOrderByCreatedDateDesc(
            QualityIssueIdentity.problemPrefix(run),
            List.of("OPEN", "IN_PROGRESS", "RESOLVED")
        )).thenReturn(List.of(open));

        List<UUID> resolved = service.resolveQualityProblems(run, "quality-workflow");

        assertThat(resolved).containsExactly(TICKET_ID);
        assertThat(open.getStatus()).isEqualTo("RESOLVED");
        assertThat(open.getResolution()).contains("自动转为已恢复");
        verify(actionRepository).save(any(GovIssueAction.class));
    }

    @Test
    void successfulRunClosesAlreadyResolvedProblemsWithAutoRecoveryAction() {
        UUID datasetId = UUID.fromString("30000000-0000-0000-0000-000000000081");
        UUID bindingId = UUID.fromString("40000000-0000-0000-0000-000000000081");
        GovRuleBinding binding = new GovRuleBinding();
        binding.setId(bindingId);
        GovQualityRun run = new GovQualityRun();
        run.setId(SOURCE_ID);
        run.setDatasetId(datasetId);
        run.setBinding(binding);
        GovIssueTicket resolvedTicket = new GovIssueTicket();
        resolvedTicket.setId(TICKET_ID);
        resolvedTicket.setStatus("RESOLVED");
        resolvedTicket.setResolution("研发已修复源表空值");
        when(ticketRepository.findByProblemKeyStartingWithAndStatusInOrderByCreatedDateDesc(
            QualityIssueIdentity.problemPrefix(run),
            List.of("OPEN", "IN_PROGRESS", "RESOLVED")
        )).thenReturn(List.of(resolvedTicket));

        List<UUID> closed = service.resolveQualityProblems(run, "quality-workflow");

        assertThat(closed).containsExactly(TICKET_ID);
        assertThat(resolvedTicket.getStatus()).isEqualTo("CLOSED");
        assertThat(resolvedTicket.getResolution()).isEqualTo("研发已修复源表空值");
        org.mockito.ArgumentCaptor<GovIssueAction> actionCaptor =
            org.mockito.ArgumentCaptor.forClass(GovIssueAction.class);
        verify(actionRepository).save(actionCaptor.capture());
        assertThat(actionCaptor.getValue().getActionType()).isEqualTo("AUTO_RECOVERY");
        assertThat(actionCaptor.getValue().getNotes()).isEqualTo("后续质量验证已通过，问题单自动关闭");
    }

    @Test
    void legacyCreateOrTouchKeepsItsBuiltInAudit() {
        when(ticketRepository.findFirstBySourceTypeIgnoreCaseAndSourceRefIdAndStatusInOrderByCreatedDateDesc(
            "QUALITY_RUN",
            SOURCE_ID,
            List.of("OPEN", "IN_PROGRESS", "RESOLVED")
        )).thenReturn(Optional.empty());
        when(ticketRepository.save(any(GovIssueTicket.class))).thenAnswer(invocation -> {
            GovIssueTicket ticket = invocation.getArgument(0);
            ticket.setId(TICKET_ID);
            return ticket;
        });

        service.createOrTouch("QUALITY_RUN", SOURCE_ID, request(), "alice", null);

        verify(qualityAuditRecorder).recordAction(
            eq("GOV_ISSUE_CREATE"),
            eq(AuditStage.SUCCESS),
            eq(TICKET_ID.toString()),
            any()
        );
    }

    @Test
    void strictSuccessAuditFailurePropagatesToRollbackTheOwningTransaction() {
        when(ticketRepository.save(any(GovIssueTicket.class))).thenAnswer(invocation -> {
            GovIssueTicket ticket = invocation.getArgument(0);
            ticket.setId(TICKET_ID);
            return ticket;
        });
        IllegalStateException auditFailure = new IllegalStateException("strict audit unavailable");
        doThrow(auditFailure).when(qualityAuditRecorder).recordAction(
            eq("GOV_ISSUE_CREATE"), eq(AuditStage.SUCCESS), eq(TICKET_ID.toString()), any()
        );

        assertThatThrownBy(() -> service.create(request(), "alice", null)).isSameAs(auditFailure);
        assertThat(IssueTicketService.class.getAnnotation(Transactional.class)).isNotNull();
        verify(qualityAuditRecorder).recordFailureAction(eq("GOV_ISSUE_CREATE"), eq("UNASSIGNED"), any());
    }

    @Test
    void failureAuditFailureNeverMasksTheOriginalBusinessException() {
        IllegalStateException businessFailure = new IllegalStateException("ticket repository unavailable");
        when(ticketRepository.save(any(GovIssueTicket.class))).thenThrow(businessFailure);
        doThrow(new IllegalStateException("failure audit unavailable"))
            .when(qualityAuditRecorder)
            .recordFailureAction(eq("GOV_ISSUE_CREATE"), eq("UNASSIGNED"), any());

        assertThatThrownBy(() -> service.create(request(), "alice", null)).isSameAs(businessFailure);
    }

    @Test
    void rejectsHumanIssueCreationForAnUnreadableDatasetBeforePersistence() {
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000081");
        IssueTicketUpsertRequest request = request();
        request.setDatasetId(datasetId);
        doThrow(new AccessDeniedException("denied"))
            .when(datasetReadGuard)
            .requireReadable(datasetId, "dept-a");

        assertThatThrownBy(() -> service.create(request, "alice", "dept-a"))
            .isInstanceOf(AccessDeniedException.class);
        verify(ticketRepository, never()).save(any(GovIssueTicket.class));
    }

    @Test
    void boundDatasetClassificationCannotBeDowngradedByTheRequest() {
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000082");
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setClassification("CONFIDENTIAL");
        IssueTicketUpsertRequest request = request();
        request.setDatasetId(datasetId);
        request.setDataLevel("DATA_INTERNAL");
        when(datasetReadGuard.requireReadable(datasetId, "dept-a")).thenReturn(dataset);
        when(ticketRepository.save(any(GovIssueTicket.class))).thenAnswer(invocation -> {
            GovIssueTicket ticket = invocation.getArgument(0);
            ticket.setId(TICKET_ID);
            return ticket;
        });

        var created = service.create(request, "alice", "dept-a");

        assertThat(created.getDataLevel()).isEqualTo("CONFIDENTIAL");
    }

    @Test
    void lowClearanceUserCannotReadAConfidentialDatasetIssue() {
        GovIssueTicket ticket = new GovIssueTicket();
        ticket.setId(TICKET_ID);
        ticket.setTitle("高密级数据质量问题");
        ticket.setDataLevel("CONFIDENTIAL");
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);

        assertThatThrownBy(() -> service.get(TICKET_ID, "bob", "dept-a"))
            .isInstanceOf(AccessDeniedException.class)
            .hasMessageContaining("无权访问");
    }

    @Test
    void exactSourceLookupReturnsOnlyTheAuthorizedIssue() {
        GovIssueTicket ticket = new GovIssueTicket();
        ticket.setId(TICKET_ID);
        ticket.setSourceType("QUALITY_RUN");
        ticket.setSourceRefId(SOURCE_ID);
        ticket.setTitle("质量运行问题");
        ticket.setDataLevel("INTERNAL");
        ticket.setOwner("alice");
        when(ticketRepository.findFirstBySourceTypeIgnoreCaseAndSourceRefIdOrderByCreatedDateDesc("QUALITY_RUN", SOURCE_ID))
            .thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_CONFIDENTIAL);

        assertThat(service.findBySource("QUALITY_RUN", SOURCE_ID, "alice", "dept-a"))
            .get()
            .extracting(result -> result.getId())
            .isEqualTo(TICKET_ID);
    }

    @Test
    void exactSourceLookupReportsAnAbsentIssueWithoutEnumeratingTickets() {
        when(ticketRepository.findFirstBySourceTypeIgnoreCaseAndSourceRefIdOrderByCreatedDateDesc("QUALITY_RUN", SOURCE_ID))
            .thenReturn(Optional.empty());

        assertThat(service.findBySource("QUALITY_RUN", SOURCE_ID, "alice", "dept-a")).isEmpty();
    }

    @Test
    void automaticCreationUsesResolvedAssigneeAndFallsBackToDefaultAssigneeWhenBlank() {
        GovernanceProperties props = new GovernanceProperties();
        props.getIssue().setDefaultAssignee("default_ops");
        IssueTicketService customService = new IssueTicketService(
            ticketRepository,
            actionRepository,
            batchRepository,
            datasetRepository,
            accessChecker,
            organizationVisibilityService,
            props,
            qualityAuditRecorder,
            departmentResolver,
            datasetReadGuard,
            issueSourcePolicy
        );
        when(ticketRepository.findFirstByProblemKeyAndStatusInOrderByCreatedDateDesc(any(), any())).thenReturn(Optional.empty());
        when(ticketRepository.save(any(GovIssueTicket.class))).thenAnswer(invocation -> {
            GovIssueTicket ticket = invocation.getArgument(0);
            if (ticket.getId() == null) {
                ticket.setId(TICKET_ID);
            }
            return ticket;
        });

        IssueTicketUpsertRequest explicitReq = request();
        explicitReq.setOwner("rule_owner");
        explicitReq.setAssignedTo("rule_owner");
        var explicit = customService.createOrTouchQualityProblem("pk-1", SOURCE_ID, explicitReq, "system", null);
        assertThat(explicit.ticket().getOwner()).isEqualTo("rule_owner");
        assertThat(explicit.ticket().getAssignedTo()).isEqualTo("rule_owner");
        assertThat(explicit.ticket().getAssignedAt()).isNotNull();

        IssueTicketUpsertRequest blankReq = request();
        blankReq.setOwner(null);
        blankReq.setAssignedTo(null);
        var fallback = customService.createOrTouchQualityProblem("pk-2", SOURCE_ID, blankReq, "system", null);
        assertThat(fallback.ticket().getAssignedTo()).isEqualTo("default_ops");
        assertThat(fallback.ticket().getAssignedAt()).isNotNull();
    }

    @Test
    void assignedNonMaintainerWithSufficientClearanceCanUpdateStatusResolutionAppendActionAndClose() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("bob", "n/a", AuthoritiesConstants.USER)
        );
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000091");
        Instant dueAt = Instant.parse("2026-12-10T00:00:00Z");
        GovIssueTicket ticket = sampleTicket(datasetId, dueAt);
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);
        when(ticketRepository.save(any(GovIssueTicket.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(actionRepository.save(any(GovIssueAction.class))).thenAnswer(invocation -> {
            GovIssueAction action = invocation.getArgument(0);
            action.setId(UUID.randomUUID());
            return action;
        });

        // 1) Partial update: OPEN -> IN_PROGRESS must preserve all governance metadata
        IssueTicketUpsertRequest claimReq = new IssueTicketUpsertRequest();
        claimReq.setStatus("IN_PROGRESS");
        var claimed = service.update(TICKET_ID, claimReq, "bob", "dept-b");
        assertThat(claimed.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(claimed.getTitle()).isEqualTo("原始问题单标题");
        assertThat(claimed.getSeverity()).isEqualTo("HIGH");
        assertThat(claimed.getPriority()).isEqualTo("HIGH");
        assertThat(claimed.getDatasetId()).isEqualTo(datasetId);
        assertThat(claimed.getDataLevel()).isEqualTo("INTERNAL");
        assertThat(claimed.getOwner()).isEqualTo("alice");
        assertThat(claimed.getAssignedTo()).isEqualTo("bob");
        assertThat(claimed.getTags()).containsExactly("quality_run");

        // 2) Append handling comment
        IssueActionRequest actionReq = new IssueActionRequest();
        actionReq.setActionType("COMMENT");
        actionReq.setNotes("正在修复空值数据");
        var actionDto = service.appendAction(TICKET_ID, actionReq, "bob", "dept-b");
        assertThat(actionDto.getActor()).isEqualTo("bob");
        assertThat(actionDto.getNotes()).isEqualTo("正在修复空值数据");

        // 3) Full echoed payload (like frontend buildIssueUpdatePayload): IN_PROGRESS -> RESOLVED
        IssueTicketUpsertRequest resolveReq = new IssueTicketUpsertRequest();
        resolveReq.setSourceType("QUALITY_RUN");
        resolveReq.setSourceId(SOURCE_ID);
        resolveReq.setDatasetId(datasetId);
        resolveReq.setTitle("原始问题单标题");
        resolveReq.setSummary("原始摘要");
        resolveReq.setSeverity("HIGH");
        resolveReq.setPriority("HIGH");
        resolveReq.setDataLevel("INTERNAL");
        resolveReq.setOwner("alice");
        resolveReq.setAssignedTo("bob");
        resolveReq.setDueAt(dueAt);
        resolveReq.setTags(List.of("QUALITY_RUN"));
        resolveReq.setStatus("RESOLVED");
        resolveReq.setResolution("已修复 2500 条异常记录");
        var resolved = service.update(TICKET_ID, resolveReq, "bob", "dept-b");
        assertThat(resolved.getStatus()).isEqualTo("RESOLVED");
        assertThat(resolved.getResolution()).isEqualTo("已修复 2500 条异常记录");
        assertThat(resolved.getResolvedAt()).isNotNull();

        // 4) Close gate blocks ordinary assignee without maintainer role or verified re-test pass
        assertThatThrownBy(() -> service.close(TICKET_ID, "尝试直接关闭", "bob", "dept-b"))
            .isInstanceOf(AccessDeniedException.class);
        IssueTicketUpsertRequest directCloseUpdate = new IssueTicketUpsertRequest();
        directCloseUpdate.setStatus("CLOSED");
        directCloseUpdate.setResolution("尝试通过更新直接关闭");
        assertThatThrownBy(() -> service.update(TICKET_ID, directCloseUpdate, "bob", "dept-b"))
            .isInstanceOf(AccessDeniedException.class);

        // 5) Once maintainer closes or re-test AUTO_RECOVERY passes, close succeeds
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("maintainer", "n/a", AuthoritiesConstants.INST_DATA_OWNER)
        );
        var closed = service.close(TICKET_ID, "复检通过并关闭", "maintainer", "D01");
        assertThat(closed.getStatus()).isEqualTo("CLOSED");
        assertThat(closed.getResolution()).isEqualTo("复检通过并关闭");
    }

    @Test
    void populatesSafeRunSummaryOnQualityRunTicketWithoutExposingSqlOrRows() {
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000099");
        UUID ruleId = UUID.fromString("50000000-0000-0000-0000-000000000099");
        UUID bindingId = UUID.fromString("60000000-0000-0000-0000-000000000099");
        GovRule rule = new GovRule();
        rule.setId(ruleId);
        rule.setName("订单号非空检查");
        GovRuleBinding binding = new GovRuleBinding();
        binding.setId(bindingId);
        GovQualityRun run = new GovQualityRun();
        run.setId(SOURCE_ID);
        run.setRule(rule);
        run.setBinding(binding);
        run.setDatasetId(datasetId);
        run.setStatus("FAILED");
        run.setTriggerType("MANUAL");
        run.setErrorCategory(QualityRunOutcomeSemantics.QUALITY_VIOLATION);
        run.setRowsTotal(1000);
        run.setFailingRowCount(1);
        run.setAlertStatus("ALERTED");
        run.setAlertOwnerLogin("bob");
        run.setMessage("发现 1 条违规");
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setName("核心订单表");
        GovIssueTicket ticket = sampleTicket(datasetId, Instant.parse("2026-12-10T00:00:00Z"));
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);
        when(runRepository.findById(SOURCE_ID)).thenReturn(Optional.of(run));
        when(datasetRepository.findAllById(any())).thenReturn(List.of(dataset));

        var dto = service.get(TICKET_ID, "bob", "D01");

        assertThat(dto.getRunSummary()).isNotNull();
        assertThat(dto.getRunSummary().getRunId()).isEqualTo(SOURCE_ID);
        assertThat(dto.getRunSummary().getRuleId()).isEqualTo(ruleId);
        assertThat(dto.getRunSummary().getRuleName()).isEqualTo("订单号非空检查");
        assertThat(dto.getRunSummary().getBindingId()).isEqualTo(bindingId);
        assertThat(dto.getRunSummary().getDatasetName()).isEqualTo("核心订单表");
        assertThat(dto.getRunSummary().getPassRate()).isEqualByComparingTo("99.90");
        assertThat(dto.getRunSummary().getStatisticsStatus()).isEqualTo("EXACT");
        assertThat(dto.getRunSummary().getExecutionOutcome()).isEqualTo("OK");
    }

    @Test
    void datasetOwnerCanSelfClaimUnassignedIssueTicket() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("ds_owner", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000098");
        GovIssueTicket ticket = sampleTicket(datasetId, Instant.parse("2026-12-10T00:00:00Z"));
        ticket.setOwner(null);
        ticket.setAssignedTo(null);
        ticket.setCreatedBy("system");
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setOwner("ds_owner");
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);
        when(datasetRepository.findById(datasetId)).thenReturn(Optional.of(dataset));
        when(ticketRepository.save(any(GovIssueTicket.class))).thenAnswer(invocation -> invocation.getArgument(0));

        IssueTicketUpsertRequest claimReq = new IssueTicketUpsertRequest();
        claimReq.setStatus("IN_PROGRESS");
        claimReq.setAssignedTo("ds_owner");
        var claimed = service.update(TICKET_ID, claimReq, "ds_owner", "D01");

        assertThat(claimed.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(claimed.getAssignedTo()).isEqualTo("ds_owner");
    }

    @Test
    void assignedNonMaintainerAboveClearanceLevelIsRejectedFromAllWriteOperations() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("bob", "n/a", AuthoritiesConstants.USER)
        );
        GovIssueTicket confidentialTicket = sampleTicket(
            UUID.fromString("40000000-0000-0000-0000-000000000092"),
            Instant.parse("2026-12-10T00:00:00Z")
        );
        confidentialTicket.setDataLevel("CONFIDENTIAL");
        confidentialTicket.setStatus("RESOLVED");
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(confidentialTicket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);

        IssueTicketUpsertRequest updateReq = new IssueTicketUpsertRequest();
        updateReq.setStatus("RESOLVED");
        updateReq.setResolution("尝试越级提交");
        IssueActionRequest actionReq = new IssueActionRequest();
        actionReq.setActionType("COMMENT");
        actionReq.setNotes("尝试越级追加");

        assertThatThrownBy(() -> service.update(TICKET_ID, updateReq, "bob", "dept-b"))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.close(TICKET_ID, "尝试越级关闭", "bob", "dept-b"))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.appendAction(TICKET_ID, actionReq, "bob", "dept-b"))
            .isInstanceOf(AccessDeniedException.class);

        verify(ticketRepository, never()).save(any(GovIssueTicket.class));
        verify(actionRepository, never()).save(any(GovIssueAction.class));
    }

    @Test
    void assignedNonMaintainerCannotTamperWithProtectedGovernanceMetadata() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("bob", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000093");
        GovIssueTicket ticket = sampleTicket(datasetId, Instant.parse("2026-12-10T00:00:00Z"));
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_CONFIDENTIAL);

        List<IssueTicketUpsertRequest> tamperingRequests = List.of(
            tamper(r -> r.setDatasetId(UUID.randomUUID())),
            tamper(r -> r.setDataLevel("DATA_PUBLIC")),
            tamper(r -> r.setSeverity("LOW")),
            tamper(r -> r.setPriority("LOW")),
            tamper(r -> r.setAssignedTo("charlie")),
            tamper(r -> r.setOwner("charlie")),
            tamper(r -> r.setSourceType("MANUAL")),
            tamper(r -> r.setSourceId(UUID.randomUUID())),
            tamper(r -> r.setTitle("被篡改的标题")),
            tamper(r -> r.setSummary("被篡改的摘要")),
            tamper(r -> r.setDueAt(Instant.parse("2099-01-01T00:00:00Z"))),
            tamper(r -> r.setTags(List.of("tampered")))
        );

        for (IssueTicketUpsertRequest tampered : tamperingRequests) {
            assertThatThrownBy(() -> service.update(TICKET_ID, tampered, "bob", "dept-b"))
                .isInstanceOf(AccessDeniedException.class);
        }
        verify(ticketRepository, never()).save(any(GovIssueTicket.class));
    }

    @Test
    void unauthorizedThirdPartyUserCannotUpdateCloseOrAppendAction() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("mallory", "n/a", AuthoritiesConstants.USER)
        );
        GovIssueTicket ticket = sampleTicket(
            UUID.fromString("40000000-0000-0000-0000-000000000094"),
            Instant.parse("2026-12-10T00:00:00Z")
        );
        ticket.setStatus("RESOLVED");
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_CONFIDENTIAL);

        IssueTicketUpsertRequest updateReq = new IssueTicketUpsertRequest();
        updateReq.setStatus("RESOLVED");
        updateReq.setResolution("越权修改");
        IssueActionRequest actionReq = new IssueActionRequest();
        actionReq.setActionType("COMMENT");
        actionReq.setNotes("越权评论");

        assertThatThrownBy(() -> service.update(TICKET_ID, updateReq, "mallory", "dept-c"))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.close(TICKET_ID, "越权关闭", "mallory", "dept-c"))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.appendAction(TICKET_ID, actionReq, "mallory", "dept-c"))
            .isInstanceOf(AccessDeniedException.class);

        verify(ticketRepository, never()).save(any(GovIssueTicket.class));
        verify(actionRepository, never()).save(any(GovIssueAction.class));
    }

    @Test
    void governanceMaintainerCanUpdateProtectedMetadataFields() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("dept_mgr", "n/a", AuthoritiesConstants.DEPT_DATA_OWNER)
        );
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000095");
        GovIssueTicket ticket = sampleTicket(datasetId, Instant.parse("2026-12-10T00:00:00Z"));
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setClassification("INTERNAL");
        dataset.setOwnerDept("D01");
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_CONFIDENTIAL);
        when(departmentResolver.resolve("D01")).thenReturn("D01");
        when(datasetReadGuard.requireReadable(datasetId, "D01")).thenReturn(dataset);
        when(ticketRepository.save(any(GovIssueTicket.class))).thenAnswer(invocation -> invocation.getArgument(0));

        IssueTicketUpsertRequest updateReq = new IssueTicketUpsertRequest();
        updateReq.setDatasetId(datasetId);
        updateReq.setTitle("升级后的标题");
        updateReq.setSummary("升级后的摘要");
        updateReq.setSeverity("CRITICAL");
        updateReq.setPriority("URGENT");
        updateReq.setDataLevel("INTERNAL");
        updateReq.setOwner("alice");
        updateReq.setAssignedTo("charlie");
        updateReq.setStatus("IN_PROGRESS");

        var updated = service.update(TICKET_ID, updateReq, "dept_mgr", "D01");
        assertThat(updated.getTitle()).isEqualTo("升级后的标题");
        assertThat(updated.getSeverity()).isEqualTo("CRITICAL");
        assertThat(updated.getAssignedTo()).isEqualTo("charlie");
        assertThat(updated.getStatus()).isEqualTo("IN_PROGRESS");
    }

    @Test
    void nonMaintainerCannotForgeSystemRecoveryActionToBypassCloseGate() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("bob", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000096");
        GovIssueTicket ticket = sampleTicket(datasetId, Instant.parse("2026-12-10T00:00:00Z"));
        ticket.setStatus("RESOLVED");
        ticket.setResolution("研发自称已修复");
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);

        IssueActionRequest forgedRecovery = new IssueActionRequest();
        forgedRecovery.setActionType("AUTO_RECOVERY");
        forgedRecovery.setNotes("伪造系统自动恢复");
        assertThatThrownBy(() -> service.appendAction(TICKET_ID, forgedRecovery, "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);

        IssueActionRequest forgedNote = new IssueActionRequest();
        forgedNote.setActionType("AUTO_NOTE");
        forgedNote.setNotes("伪造系统备注");
        assertThatThrownBy(() -> service.appendAction(TICKET_ID, forgedNote, "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);

        verify(actionRepository, never()).save(any(GovIssueAction.class));
        assertThatThrownBy(() -> service.close(TICKET_ID, "尝试直接关闭", "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);
        IssueTicketUpsertRequest closeUpdate = new IssueTicketUpsertRequest();
        closeUpdate.setStatus("CLOSED");
        closeUpdate.setResolution("尝试更新为已关闭");
        assertThatThrownBy(() -> service.update(TICKET_ID, closeUpdate, "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void reopenedTicketWithHistoricalAutoRecoveryCannotBeClosedWithoutNewPassingRetest() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("bob", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000097");
        UUID ruleId = UUID.fromString("50000000-0000-0000-0000-000000000097");
        Instant t0 = Instant.now().minusSeconds(600);
        Instant t1Recovery = t0.plusSeconds(120);
        Instant t2Reopen = t1Recovery.plusSeconds(120);

        GovIssueTicket ticket = sampleTicket(datasetId, Instant.now().plusSeconds(3600));
        ticket.setCreatedDate(t0);
        ticket.setStatus("RESOLVED");
        ticket.setResolution("重开后再次自称修复");

        GovIssueAction oldRecovery = new GovIssueAction();
        oldRecovery.setActionType("AUTO_RECOVERY");
        oldRecovery.setCreatedDate(t1Recovery);
        GovIssueAction reopenNote = new GovIssueAction();
        reopenNote.setActionType("AUTO_NOTE");
        reopenNote.setCreatedDate(t2Reopen);
        ticket.getActions().add(oldRecovery);
        ticket.getActions().add(reopenNote);

        GovRule rule = new GovRule();
        rule.setId(ruleId);
        GovQualityRun sourceRun = new GovQualityRun();
        sourceRun.setId(SOURCE_ID);
        sourceRun.setRule(rule);
        sourceRun.setDatasetId(datasetId);
        sourceRun.setStatus("FAILED");
        sourceRun.setCreatedDate(t0);

        GovQualityRun oldPass = new GovQualityRun();
        oldPass.setId(UUID.randomUUID());
        oldPass.setRule(rule);
        oldPass.setDatasetId(datasetId);
        oldPass.setStatus("SUCCEEDED");
        oldPass.setTriggerType("MANUAL");
        oldPass.setCreatedDate(t1Recovery);
        oldPass.setFinishedAt(t1Recovery);

        GovQualityRun reopenFail = new GovQualityRun();
        reopenFail.setId(UUID.randomUUID());
        reopenFail.setRule(rule);
        reopenFail.setDatasetId(datasetId);
        reopenFail.setStatus("FAILED");
        reopenFail.setTriggerType("MANUAL");
        reopenFail.setCreatedDate(t2Reopen);
        reopenFail.setFinishedAt(t2Reopen);

        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);
        when(runRepository.findById(SOURCE_ID)).thenReturn(Optional.of(sourceRun));
        when(runRepository.findByRuleId(eq(ruleId), any())).thenReturn(List.of(reopenFail, oldPass, sourceRun));

        assertThatThrownBy(() -> service.close(TICKET_ID, "尝试借助历史自动恢复关单", "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void olderSucceededRunFollowedByNewerFailedRunBlocksNonMaintainerClose() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("bob", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000098");
        UUID ruleId = UUID.fromString("50000000-0000-0000-0000-000000000098");
        Instant t0 = Instant.now().minusSeconds(600);
        Instant t1Pass = t0.plusSeconds(120);
        Instant t2Fail = t1Pass.plusSeconds(120);

        GovIssueTicket ticket = sampleTicket(datasetId, Instant.now().plusSeconds(3600));
        ticket.setCreatedDate(t0);
        ticket.setStatus("RESOLVED");
        ticket.setResolution("声称已修复");

        GovRule rule = new GovRule();
        rule.setId(ruleId);
        GovQualityRun sourceRun = new GovQualityRun();
        sourceRun.setId(SOURCE_ID);
        sourceRun.setRule(rule);
        sourceRun.setDatasetId(datasetId);
        sourceRun.setStatus("FAILED");
        sourceRun.setCreatedDate(t0);

        GovQualityRun passT1 = new GovQualityRun();
        passT1.setId(UUID.randomUUID());
        passT1.setRule(rule);
        passT1.setDatasetId(datasetId);
        passT1.setStatus("SUCCEEDED");
        passT1.setTriggerType("MANUAL");
        passT1.setCreatedDate(t1Pass);
        passT1.setFinishedAt(t1Pass);

        GovQualityRun failT2 = new GovQualityRun();
        failT2.setId(UUID.randomUUID());
        failT2.setRule(rule);
        failT2.setDatasetId(datasetId);
        failT2.setStatus("FAILED");
        failT2.setTriggerType("MANUAL");
        failT2.setCreatedDate(t2Fail);
        failT2.setFinishedAt(t2Fail);

        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);
        when(runRepository.findById(SOURCE_ID)).thenReturn(Optional.of(sourceRun));
        // Even if returned unsorted, latest completed run T2 (FAILED) must block closing
        when(runRepository.findByRuleId(eq(ruleId), any())).thenReturn(List.of(passT1, failT2, sourceRun));

        assertThatThrownBy(() -> service.close(TICKET_ID, "尝试利用旧通过运行关单", "bob", "D01"))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void findBySourceFallbackAllowsDatasetOwnerAndPopulatesCanClaimOnUnassignedTicket() {
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("ds_owner", "n/a", AuthoritiesConstants.EMPLOYEE)
        );
        UUID datasetId = UUID.fromString("40000000-0000-0000-0000-000000000099");
        GovIssueTicket ticket = sampleTicket(datasetId, Instant.now().plusSeconds(3600));
        ticket.setOwner(null);
        ticket.setAssignedTo(null);
        ticket.setCreatedBy("system");
        CatalogDataset dataset = new CatalogDataset();
        dataset.setId(datasetId);
        dataset.setName("核心账务表");
        dataset.setOwner("ds_owner");

        when(issueSourcePolicy.requireReadableQualityRun(SOURCE_ID, "D01"))
            .thenThrow(new AccessDeniedException("no run read permission"));
        when(ticketRepository.findFirstBySourceTypeIgnoreCaseAndSourceRefIdOrderByCreatedDateDesc("QUALITY_RUN", SOURCE_ID))
            .thenReturn(Optional.of(ticket));
        when(accessChecker.resolveHighestDataLevel()).thenReturn(DataLevel.DATA_INTERNAL);
        when(datasetRepository.findById(datasetId)).thenReturn(Optional.of(dataset));
        when(datasetRepository.findAllById(any())).thenReturn(List.of(dataset));

        var found = service.findBySource("QUALITY_RUN", SOURCE_ID, "ds_owner", "D01");

        assertThat(found).isPresent();
        assertThat(found.orElseThrow().getDatasetOwner()).isEqualTo("ds_owner");
        assertThat(found.orElseThrow().getCanClaim()).isTrue();
    }

    private GovIssueTicket sampleTicket(UUID datasetId, Instant dueAt) {
        GovIssueTicket ticket = new GovIssueTicket();
        ticket.setId(TICKET_ID);
        ticket.setSourceType("QUALITY_RUN");
        ticket.setSourceRefId(SOURCE_ID);
        ticket.setDatasetId(datasetId);
        ticket.setTitle("原始问题单标题");
        ticket.setSummary("原始摘要");
        ticket.setStatus("OPEN");
        ticket.setSeverity("HIGH");
        ticket.setPriority("HIGH");
        ticket.setDataLevel("INTERNAL");
        ticket.setOwnerDept("D01");
        ticket.setOwner("alice");
        ticket.setAssignedTo("bob");
        ticket.setCreatedBy("system");
        ticket.setDueAt(dueAt);
        ticket.setTags("quality_run");
        return ticket;
    }

    private IssueTicketUpsertRequest tamper(java.util.function.Consumer<IssueTicketUpsertRequest> mutator) {
        IssueTicketUpsertRequest req = new IssueTicketUpsertRequest();
        req.setStatus("IN_PROGRESS");
        mutator.accept(req);
        return req;
    }

    private IssueTicketUpsertRequest request() {
        IssueTicketUpsertRequest request = new IssueTicketUpsertRequest();
        request.setTitle("质量检测失败");
        request.setSummary("受控摘要");
        request.setSeverity("HIGH");
        return request;
    }
}
