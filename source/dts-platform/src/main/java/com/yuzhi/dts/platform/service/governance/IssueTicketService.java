package com.yuzhi.dts.platform.service.governance;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.governance.GovComplianceBatch;
import com.yuzhi.dts.platform.domain.governance.GovIssueAction;
import com.yuzhi.dts.platform.domain.governance.GovIssueTicket;
import com.yuzhi.dts.platform.domain.governance.GovQualityRun;
import com.yuzhi.dts.platform.domain.governance.GovRule;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.governance.GovComplianceBatchRepository;
import com.yuzhi.dts.platform.repository.governance.GovIssueActionRepository;
import com.yuzhi.dts.platform.repository.governance.GovIssueTicketRepository;
import com.yuzhi.dts.platform.repository.governance.GovQualityRunRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.DepartmentUtils;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.governance.dto.IssueActionDto;
import com.yuzhi.dts.platform.service.governance.dto.IssueTicketDto;
import com.yuzhi.dts.platform.service.governance.request.IssueActionRequest;
import com.yuzhi.dts.platform.service.governance.request.IssueTicketUpsertRequest;
import jakarta.persistence.EntityNotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.lang.Nullable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

@Service
@Transactional
public class IssueTicketService {

    private static final Logger log = LoggerFactory.getLogger(IssueTicketService.class);
    private static final List<String> OPEN_STATUSES = List.of("OPEN", "IN_PROGRESS", "RESOLVED");
    private static final String STATUS_OPEN = "OPEN";
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_RESOLVED = "RESOLVED";
    private static final String STATUS_CLOSED = "CLOSED";

    public enum CreateOrTouchDisposition {
        CREATED,
        TOUCHED
    }

    public record CreateOrTouchResult(IssueTicketDto ticket, CreateOrTouchDisposition disposition) {}

    private final GovIssueTicketRepository ticketRepository;
    private final GovIssueActionRepository actionRepository;
    private final GovComplianceBatchRepository batchRepository;
    private final CatalogDatasetRepository datasetRepository;
    private final com.yuzhi.dts.platform.service.security.AccessChecker accessChecker;
    private final com.yuzhi.dts.platform.service.security.OrganizationVisibilityService organizationVisibilityService;
    private final GovernanceProperties properties;
    private final QualityAuditRecorder qualityAuditRecorder;
    private final QualityEffectiveDepartmentResolver departmentResolver;
    private final QualityDatasetReadGuard datasetReadGuard;
    private final IssueSourcePolicy issueSourcePolicy;
    private final GovQualityRunRepository runRepository;
    private final IssueTicketQueryService queryService;
    private final ThreadLocal<Boolean> suppressAutomaticAudit = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public IssueTicketService(
        GovIssueTicketRepository ticketRepository,
        GovIssueActionRepository actionRepository,
        GovComplianceBatchRepository batchRepository,
        CatalogDatasetRepository datasetRepository,
        com.yuzhi.dts.platform.service.security.AccessChecker accessChecker,
        com.yuzhi.dts.platform.service.security.OrganizationVisibilityService organizationVisibilityService,
        GovernanceProperties properties,
        QualityAuditRecorder qualityAuditRecorder,
        QualityEffectiveDepartmentResolver departmentResolver,
        QualityDatasetReadGuard datasetReadGuard,
        IssueSourcePolicy issueSourcePolicy
    ) {
        this(
            ticketRepository,
            actionRepository,
            batchRepository,
            datasetRepository,
            accessChecker,
            organizationVisibilityService,
            properties,
            qualityAuditRecorder,
            departmentResolver,
            datasetReadGuard,
            issueSourcePolicy,
            null
        );
    }

    @Autowired
    public IssueTicketService(
        GovIssueTicketRepository ticketRepository,
        GovIssueActionRepository actionRepository,
        GovComplianceBatchRepository batchRepository,
        CatalogDatasetRepository datasetRepository,
        com.yuzhi.dts.platform.service.security.AccessChecker accessChecker,
        com.yuzhi.dts.platform.service.security.OrganizationVisibilityService organizationVisibilityService,
        GovernanceProperties properties,
        QualityAuditRecorder qualityAuditRecorder,
        QualityEffectiveDepartmentResolver departmentResolver,
        QualityDatasetReadGuard datasetReadGuard,
        IssueSourcePolicy issueSourcePolicy,
        @Nullable GovQualityRunRepository runRepository
    ) {
        this.ticketRepository = ticketRepository;
        this.actionRepository = actionRepository;
        this.batchRepository = batchRepository;
        this.datasetRepository = datasetRepository;
        this.accessChecker = accessChecker;
        this.organizationVisibilityService = organizationVisibilityService;
        this.properties = properties;
        this.qualityAuditRecorder = qualityAuditRecorder;
        this.departmentResolver = departmentResolver;
        this.datasetReadGuard = datasetReadGuard;
        this.issueSourcePolicy = issueSourcePolicy;
        this.runRepository = runRepository;
        this.queryService = new IssueTicketQueryService(
            ticketRepository,
            accessChecker,
            organizationVisibilityService,
            departmentResolver,
            runRepository,
            datasetRepository
        );
    }

    @Transactional(readOnly = true)
    public List<IssueTicketDto> listTickets(
        String status,
        String sourceType,
        UUID datasetId,
        String assignedTo,
        String owner,
        String priority,
        Boolean overdue,
        String keyword,
        int limit,
        String actor,
        String activeDeptHeader
    ) {
        return queryService.listTickets(
            status,
            sourceType,
            datasetId,
            assignedTo,
            owner,
            priority,
            overdue,
            keyword,
            limit,
            actor,
            activeDeptHeader
        );
    }

    @Transactional(readOnly = true)
    public IssueTicketDto get(UUID id, String actor, String activeDeptHeader) {
        return queryService.get(id, actor, activeDeptHeader);
    }

    @Transactional(readOnly = true)
    public Optional<IssueTicketDto> findBySource(
        String sourceType,
        UUID sourceRefId,
        String actor,
        String activeDeptHeader
    ) {
        if ("QUALITY_RUN".equalsIgnoreCase(StringUtils.trimToEmpty(sourceType))) {
            String effectiveActor = StringUtils.defaultIfBlank(actor, SecurityUtils.getCurrentUserLogin().orElse("anonymous"));
            try {
                GovQualityRun run = issueSourcePolicy.requireReadableQualityRun(sourceRefId, activeDeptHeader);
                if (run != null) {
                    GovIssueTicket ticket = ticketRepository
                        .findFirstByProblemKeyAndStatusInOrderByCreatedDateDesc(
                            QualityIssueIdentity.problemKey(run),
                            OPEN_STATUSES
                        )
                        .orElse(null);
                    if (ticket != null) {
                        IssueTicketDto result = queryService.get(ticket.getId(), actor, activeDeptHeader);
                        result.setSourceId(sourceRefId);
                        return Optional.of(result);
                    }
                }
            } catch (AccessDeniedException | IllegalArgumentException | IllegalStateException ex) {
                if (sourceRefId != null) {
                    GovIssueTicket direct = ticketRepository
                        .findFirstBySourceTypeIgnoreCaseAndSourceRefIdOrderByCreatedDateDesc("QUALITY_RUN", sourceRefId)
                        .orElse(null);
                    if (direct != null) {
                        if (
                            dataLevelAllowed(direct) &&
                            (isOwnerOrAssignee(direct, effectiveActor) ||
                                isDatasetOwner(direct, effectiveActor) ||
                                isDeptOwnerForTicket(direct, activeDeptHeader))
                        ) {
                            IssueTicketDto result = queryService.enrich(
                                GovernanceMapper.toDto(direct),
                                effectiveActor,
                                activeDeptHeader
                            );
                            result.setSourceId(sourceRefId);
                            return Optional.of(result);
                        }
                        if (ex instanceof AccessDeniedException) {
                            throw ex;
                        }
                        throw new AccessDeniedException("无权访问该问题单");
                    }
                }
                throw ex;
            }
        }
        return queryService.findBySource(sourceType, sourceRefId, actor, activeDeptHeader);
    }

    public IssueTicketDto create(IssueTicketUpsertRequest request, String actor, String activeDeptHeader) {
        try {
            issueSourcePolicy.validateClientCreate(request, activeDeptHeader);
            String problemKey = qualityProblemKey(request, activeDeptHeader);
            if (request != null && StringUtils.isNotBlank(request.getSourceType()) && request.getSourceId() != null) {
                Optional<IssueTicketDto> existing = findBySource(
                    request.getSourceType(),
                    request.getSourceId(),
                    actor,
                    activeDeptHeader
                );
                if (existing.isPresent()) {
                    return existing.orElseThrow();
                }
            }
            return createInternal(request, actor, activeDeptHeader, true, problemKey);
        } catch (RuntimeException ex) {
            recordIssueFailure("GOV_ISSUE_CREATE", "UNASSIGNED", "新建问题单失败", ex);
            throw ex;
        }
    }

    private IssueTicketDto createInternal(
        IssueTicketUpsertRequest request,
        String actor,
        String activeDeptHeader,
        boolean enforceDatasetRead,
        String problemKey
    ) {
        String effectiveActor = StringUtils.defaultIfBlank(actor, SecurityUtils.getCurrentUserLogin().orElse("anonymous"));
        GovIssueTicket ticket = new GovIssueTicket();
        applyUpsert(ticket, request, activeDeptHeader, enforceDatasetRead);
        if (StringUtils.isBlank(ticket.getStatus())) {
            ticket.setStatus(STATUS_OPEN);
        }
        if (StringUtils.isBlank(ticket.getPriority())) {
            ticket.setPriority(properties.getIssue().getDefaultPriority());
        }
        if (StringUtils.isBlank(ticket.getAssignedTo())) {
            ticket.setAssignedTo(properties.getIssue().getDefaultAssignee());
        }
        if (StringUtils.isNotBlank(ticket.getAssignedTo()) && ticket.getAssignedAt() == null) {
            ticket.setAssignedAt(Instant.now());
        }
        if (ticket.getDueAt() == null) {
            ticket.setDueAt(Instant.now().plus(resolveSlaDuration(ticket.getSeverity(), ticket.getPriority())));
        }
        setSource(ticket, request.getSourceType(), request.getSourceId());
        ticket.setProblemKey(StringUtils.trimToNull(problemKey));
        ticketRepository.save(ticket);
        ticketRepository.flush();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "新建问题单：" + StringUtils.defaultString(ticket.getTitle(), ticket.getId().toString()));
        payload.put("title", ticket.getTitle());
        payload.put("status", ticket.getStatus());
        payload.put("severity", ticket.getSeverity());
        payload.put("priority", ticket.getPriority());
        payload.put("dataLevel", ticket.getDataLevel());
        payload.put("datasetId", ticket.getDatasetId() != null ? ticket.getDatasetId().toString() : null);
        payload.put("ownerDept", ticket.getOwnerDept());
        payload.put("assignedTo", ticket.getAssignedTo());
        payload.put("actor", effectiveActor);
        if (!Boolean.TRUE.equals(suppressAutomaticAudit.get())) {
            qualityAuditRecorder.recordAction("GOV_ISSUE_CREATE", AuditStage.SUCCESS, ticket.getId().toString(), payload);
        }

        return GovernanceMapper.toDto(ticket);
    }

    public IssueTicketDto createOrTouch(
        String sourceType,
        UUID sourceRefId,
        IssueTicketUpsertRequest request,
        String actor,
        String note
    ) {
        return createOrTouch(sourceType, sourceRefId, request, actor, note, null);
    }

    public IssueTicketDto createOrTouch(
        String sourceType,
        UUID sourceRefId,
        IssueTicketUpsertRequest request,
        String actor,
        String note,
        String activeDeptHeader
    ) {
        return createOrTouchResult(sourceType, sourceRefId, request, actor, note, activeDeptHeader, false).ticket();
    }

    public CreateOrTouchResult createOrTouchWithDisposition(
        String sourceType,
        UUID sourceRefId,
        IssueTicketUpsertRequest request,
        String actor,
        String note
    ) {
        return createOrTouchResult(sourceType, sourceRefId, request, actor, note, null, true);
    }

    CreateOrTouchResult createOrTouchQualityProblem(
        String problemKey,
        UUID representativeRunId,
        IssueTicketUpsertRequest request,
        String actor,
        String note
    ) {
        if (StringUtils.isBlank(problemKey)) {
            throw new IllegalArgumentException("质量问题身份不能为空");
        }
        return createOrTouchResult(
            "QUALITY_RUN",
            representativeRunId,
            request,
            actor,
            note,
            null,
            true,
            problemKey.trim()
        );
    }

    private CreateOrTouchResult createOrTouchResult(
        String sourceType,
        UUID sourceRefId,
        IssueTicketUpsertRequest request,
        String actor,
        String note,
        String activeDeptHeader,
        boolean suppressBuiltInAudit
    ) {
        return createOrTouchResult(
            sourceType,
            sourceRefId,
            request,
            actor,
            note,
            activeDeptHeader,
            suppressBuiltInAudit,
            null
        );
    }

    private CreateOrTouchResult createOrTouchResult(
        String sourceType,
        UUID sourceRefId,
        IssueTicketUpsertRequest request,
        String actor,
        String note,
        String activeDeptHeader,
        boolean suppressBuiltInAudit,
        String problemKey
    ) {
        Boolean previousSuppression = suppressAutomaticAudit.get();
        suppressAutomaticAudit.set(suppressBuiltInAudit || Boolean.TRUE.equals(previousSuppression));
        try {
            String normalizedType = StringUtils.trimToNull(sourceType);
            if (normalizedType != null) {
                normalizedType = normalizedType.trim().toUpperCase(Locale.ROOT);
            }

            if (normalizedType != null && sourceRefId != null) {
                GovIssueTicket existing = StringUtils.isNotBlank(problemKey)
                    ? ticketRepository
                        .findFirstByProblemKeyAndStatusInOrderByCreatedDateDesc(problemKey, OPEN_STATUSES)
                        .orElse(null)
                    : ticketRepository
                        .findFirstBySourceTypeIgnoreCaseAndSourceRefIdAndStatusInOrderByCreatedDateDesc(
                            normalizedType,
                            sourceRefId,
                            OPEN_STATUSES
                        )
                        .orElse(null);
                if (existing != null) {
                    boolean enriched = enrichTicket(existing, request, activeDeptHeader);
                    boolean reopened = StringUtils.isNotBlank(problemKey) &&
                        STATUS_RESOLVED.equals(normalizeIssueStatus(existing.getStatus()));
                    if (reopened) {
                        existing.setStatus(STATUS_OPEN);
                        existing.setResolution(null);
                        existing.setResolvedAt(null);
                    }
                    if (enriched || reopened) {
                        ticketRepository.save(existing);
                        ticketRepository.flush();
                    }
                    String effectiveNote = StringUtils.isNotBlank(note)
                        ? note
                        : (reopened ? "系统自动重开：后续质量验证再次未通过" : null);
                    if (StringUtils.isNotBlank(effectiveNote)) {
                        if (suppressBuiltInAudit) {
                            appendAutomaticAction(existing, "AUTO_NOTE", effectiveNote, actor);
                        } else {
                            IssueActionRequest action = new IssueActionRequest();
                            action.setActionType("AUTO_NOTE");
                            action.setNotes(effectiveNote);
                            appendActionWithAudit(existing.getId(), action, actor, activeDeptHeader);
                        }
                    }
                    return new CreateOrTouchResult(GovernanceMapper.toDto(existing), CreateOrTouchDisposition.TOUCHED);
                }
            }

            IssueTicketUpsertRequest effective = request != null ? request : new IssueTicketUpsertRequest();
            effective.setSourceType(normalizedType);
            effective.setSourceId(sourceRefId);
            IssueTicketDto created;
            try {
                created = createInternal(effective, actor, activeDeptHeader, false, problemKey);
            } catch (RuntimeException ex) {
                recordIssueFailure("GOV_ISSUE_CREATE", "UNASSIGNED", "新建问题单失败", ex);
                throw ex;
            }
            if (created != null && created.getId() != null && StringUtils.isNotBlank(note)) {
                if (suppressBuiltInAudit) {
                    GovIssueTicket createdTicket = ticketRepository.findById(created.getId()).orElse(null);
                    if (createdTicket != null) {
                        appendAutomaticAction(createdTicket, "AUTO_NOTE", note, actor);
                    }
                } else {
                    IssueActionRequest action = new IssueActionRequest();
                    action.setActionType("AUTO_NOTE");
                    action.setNotes(note);
                    appendActionWithAudit(created.getId(), action, actor, activeDeptHeader);
                }
            }
            return new CreateOrTouchResult(created, CreateOrTouchDisposition.CREATED);
        } finally {
            if (Boolean.TRUE.equals(previousSuppression)) {
                suppressAutomaticAudit.set(Boolean.TRUE);
            } else {
                suppressAutomaticAudit.remove();
            }
        }
    }

    private void appendAutomaticAction(GovIssueTicket ticket, String actionType, String note, String actor) {
        GovIssueAction action = new GovIssueAction();
        action.setTicket(ticket);
        action.setActionType(actionType);
        action.setActor(StringUtils.defaultIfBlank(actor, "quality-workflow"));
        action.setNotes(StringUtils.trimToNull(note));
        if (action.getCreatedDate() == null) {
            action.setCreatedDate(Instant.now());
        }
        actionRepository.save(action);
        actionRepository.flush();
        if (ticket.getActions() != null) {
            try {
                ticket.getActions().add(action);
            } catch (RuntimeException ignored) {}
        }
    }

    List<UUID> resolveQualityProblems(GovQualityRun run, String actor) {
        String problemPrefix = QualityIssueIdentity.problemPrefix(run);
        List<GovIssueTicket> tickets = ticketRepository
            .findByProblemKeyStartingWithAndStatusInOrderByCreatedDateDesc(
                problemPrefix,
                List.of(STATUS_OPEN, STATUS_IN_PROGRESS, STATUS_RESOLVED)
            );
        if (tickets == null || tickets.isEmpty()) {
            return List.of();
        }
        Instant recoveredAt = run.getFinishedAt() != null ? run.getFinishedAt() : Instant.now();
        String effectiveActor = StringUtils.defaultIfBlank(actor, "quality-workflow");
        for (GovIssueTicket ticket : tickets) {
            boolean alreadyResolved = STATUS_RESOLVED.equals(normalizeIssueStatusLenient(ticket.getStatus()));
            if (alreadyResolved) {
                ticket.setStatus(STATUS_CLOSED);
                if (StringUtils.isBlank(ticket.getResolution())) {
                    ticket.setResolution("后续质量验证已通过，问题单自动关闭");
                }
                ticket.setResolvedAt(recoveredAt);
            } else {
                ticket.setStatus(STATUS_RESOLVED);
                ticket.setResolution("后续质量验证已通过，问题自动转为已恢复");
                ticket.setResolvedAt(recoveredAt);
            }
            ticketRepository.save(ticket);

            GovIssueAction action = new GovIssueAction();
            action.setTicket(ticket);
            action.setActionType("AUTO_RECOVERY");
            action.setActor(effectiveActor);
            action.setNotes(alreadyResolved ? "后续质量验证已通过，问题单自动关闭" : recoveryNote(run));
            actionRepository.save(action);
        }
        ticketRepository.flush();
        actionRepository.flush();
        return tickets.stream().map(GovIssueTicket::getId).filter(Objects::nonNull).toList();
    }

    private String qualityProblemKey(IssueTicketUpsertRequest request, String activeDeptHeader) {
        if (
            request == null ||
            !"QUALITY_RUN".equalsIgnoreCase(StringUtils.trimToEmpty(request.getSourceType())) ||
            request.getSourceId() == null
        ) {
            return null;
        }
        GovQualityRun run = issueSourcePolicy.requireReadableQualityRun(request.getSourceId(), activeDeptHeader);
        return run != null ? QualityIssueIdentity.problemKey(run) : null;
    }

    private String recoveryNote(GovQualityRun run) {
        StringBuilder note = new StringBuilder("系统自动恢复：后续质量验证已通过");
        if (run.getId() != null) {
            note.append("；运行编号=").append(run.getId());
        }
        if (run.getJobId() != null) {
            note.append("；工作流编号=").append(run.getJobId());
        }
        return note.toString();
    }

    public IssueTicketDto update(UUID id, IssueTicketUpsertRequest request, String actor, String activeDeptHeader) {
        try {
            return updateInternal(id, request, actor, activeDeptHeader);
        } catch (RuntimeException ex) {
            recordIssueFailure("GOV_ISSUE_UPDATE", resourceId(id), "更新问题单失败", ex);
            throw ex;
        }
    }

    private IssueTicketDto updateInternal(UUID id, IssueTicketUpsertRequest request, String actor, String activeDeptHeader) {
        String effectiveActor = StringUtils.defaultIfBlank(actor, SecurityUtils.getCurrentUserLogin().orElse("anonymous"));
        GovIssueTicket ticket = ticketRepository.findById(id).orElseThrow(EntityNotFoundException::new);
        ensureWritable(ticket, effectiveActor, activeDeptHeader);
        if (request == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        String previousStatus = normalizeIssueStatus(ticket.getStatus());
        if (isGovernanceMaintainer()) {
            issueSourcePolicy.assertImmutable(ticket, request, activeDeptHeader);
            applyUpsert(ticket, request, activeDeptHeader, true);
            if (StringUtils.isNotBlank(request.getSeverity())) {
                ticket.setSeverity(request.getSeverity());
            }
            if (StringUtils.isNotBlank(request.getPriority())) {
                ticket.setPriority(request.getPriority());
            }
            if (request.getDueAt() != null) {
                ticket.setDueAt(request.getDueAt());
            }
        } else {
            enforceNonMaintainerUpdateWhitelist(ticket, request, effectiveActor, activeDeptHeader);
            if (
                StringUtils.isBlank(ticket.getAssignedTo()) &&
                isAllowedSelfClaim(ticket, request, effectiveActor, activeDeptHeader)
            ) {
                ticket.setAssignedTo(effectiveActor.trim());
                if (ticket.getAssignedAt() == null) {
                    ticket.setAssignedAt(Instant.now());
                }
            }
        }
        if (StringUtils.isNotBlank(request.getResolution())) {
            ticket.setResolution(request.getResolution().trim());
        }
        String requestedStatus = normalizeIssueStatus(request.getStatus());
        if (requestedStatus != null) {
            ensureStatusTransition(previousStatus, requestedStatus);
            if (STATUS_CLOSED.equals(requestedStatus) && !STATUS_CLOSED.equals(previousStatus)) {
                ensureCloseAuthorized(ticket);
            }
            ticket.setStatus(requestedStatus);
            if (STATUS_RESOLVED.equals(requestedStatus) && ticket.getResolvedAt() == null) {
                ticket.setResolvedAt(Instant.now());
            }
            if (!STATUS_RESOLVED.equals(requestedStatus) && !STATUS_CLOSED.equals(requestedStatus)) {
                ticket.setResolvedAt(null);
                ticket.setResolution(null);
            }
        }
        if ((STATUS_RESOLVED.equals(ticket.getStatus()) || STATUS_CLOSED.equals(ticket.getStatus())) && StringUtils.isBlank(ticket.getResolution())) {
            throw new IllegalArgumentException("问题单进入已解决/已关闭状态时必须填写处理结论");
        }
        if (StringUtils.isNotBlank(ticket.getAssignedTo()) && ticket.getAssignedAt() == null) {
            ticket.setAssignedAt(Instant.now());
        }
        if (ticket.getDueAt() == null) {
            ticket.setDueAt(Instant.now().plus(resolveSlaDuration(ticket.getSeverity(), ticket.getPriority())));
        }
        ticketRepository.save(ticket);
        ticketRepository.flush();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "更新问题单：" + StringUtils.defaultString(ticket.getTitle(), ticket.getId().toString()));
        payload.put("title", ticket.getTitle());
        payload.put("status", ticket.getStatus());
        payload.put("severity", ticket.getSeverity());
        payload.put("priority", ticket.getPriority());
        payload.put("dataLevel", ticket.getDataLevel());
        payload.put("datasetId", ticket.getDatasetId() != null ? ticket.getDatasetId().toString() : null);
        payload.put("ownerDept", ticket.getOwnerDept());
        payload.put("assignedTo", ticket.getAssignedTo());
        payload.put("actor", effectiveActor);
        qualityAuditRecorder.recordAction("GOV_ISSUE_UPDATE", AuditStage.SUCCESS, id.toString(), payload);

        return GovernanceMapper.toDto(ticket);
    }

    public IssueTicketDto close(UUID id, String resolution, String actor, String activeDeptHeader) {
        try {
            return closeInternal(id, resolution, actor, activeDeptHeader);
        } catch (RuntimeException ex) {
            recordIssueFailure("GOV_ISSUE_CLOSE", resourceId(id), "关闭问题单失败", ex);
            throw ex;
        }
    }

    private IssueTicketDto closeInternal(UUID id, String resolution, String actor, String activeDeptHeader) {
        String effectiveActor = StringUtils.defaultIfBlank(actor, SecurityUtils.getCurrentUserLogin().orElse("anonymous"));
        GovIssueTicket ticket = ticketRepository.findById(id).orElseThrow(EntityNotFoundException::new);
        ensureWritable(ticket, effectiveActor, activeDeptHeader);
        ensureStatusTransition(normalizeIssueStatus(ticket.getStatus()), STATUS_CLOSED);
        ensureCloseAuthorized(ticket);
        if (StringUtils.isBlank(resolution)) {
            throw new IllegalArgumentException("关闭问题单必须填写处理结论");
        }
        ticket.setStatus(STATUS_CLOSED);
        ticket.setResolution(resolution.trim());
        ticket.setResolvedAt(Instant.now());
        ticketRepository.save(ticket);
        ticketRepository.flush();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "关闭问题单：" + StringUtils.defaultString(ticket.getTitle(), ticket.getId().toString()));
        payload.put("title", ticket.getTitle());
        payload.put("resolution", resolution);
        payload.put("actor", effectiveActor);
        qualityAuditRecorder.recordAction("GOV_ISSUE_CLOSE", AuditStage.SUCCESS, id.toString(), payload);

        return GovernanceMapper.toDto(ticket);
    }

    public IssueActionDto appendAction(UUID ticketId, IssueActionRequest request, String actor, String activeDeptHeader) {
        try {
            return appendActionInternal(ticketId, request, actor, activeDeptHeader, false);
        } catch (RuntimeException ex) {
            recordIssueFailure("GOV_ISSUE_ACTION_APPEND", resourceId(ticketId), "追加问题单处理记录失败", ex);
            throw ex;
        }
    }

    private IssueActionDto appendActionWithAudit(
        UUID ticketId,
        IssueActionRequest request,
        String actor,
        String activeDeptHeader
    ) {
        try {
            return appendActionInternal(ticketId, request, actor, activeDeptHeader, true);
        } catch (RuntimeException ex) {
            recordIssueFailure("GOV_ISSUE_ACTION_APPEND", resourceId(ticketId), "追加问题单处理记录失败", ex);
            throw ex;
        }
    }

    private IssueActionDto appendActionInternal(
        UUID ticketId,
        IssueActionRequest request,
        String actor,
        String activeDeptHeader,
        boolean allowSystemAction
    ) {
        if (request == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        String effectiveActor = StringUtils.defaultIfBlank(actor, SecurityUtils.getCurrentUserLogin().orElse("anonymous"));
        GovIssueTicket ticket = ticketRepository.findById(ticketId).orElseThrow(EntityNotFoundException::new);
        ensureWritable(ticket, effectiveActor, activeDeptHeader);
        String requestedActionType = StringUtils.defaultIfBlank(StringUtils.trimToNull(request.getActionType()), "NOTE");
        if (!allowSystemAction) {
            if ("AUTO_RECOVERY".equalsIgnoreCase(requestedActionType)) {
                throw new AccessDeniedException("系统自动恢复动作仅由质量复检流程自动记录，禁止手动写入");
            }
            if (!isGovernanceMaintainer() && isReservedSystemActionType(requestedActionType)) {
                throw new AccessDeniedException("非治理维护者禁止写入系统保留动作类型");
            }
        }
        GovIssueAction action = new GovIssueAction();
        action.setTicket(ticket);
        action.setActionType(requestedActionType);
        action.setActor(effectiveActor);
        action.setNotes(StringUtils.trimToNull(request.getNotes()));
        action.setAttachmentsJson(GovernanceMapper.writeJsonList(request.getAttachments()));
        actionRepository.save(action);
        actionRepository.flush();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", "追加问题单处理记录：" + StringUtils.defaultString(ticket.getTitle(), ticket.getId().toString()));
        payload.put("title", ticket.getTitle());
        payload.put("actionType", action.getActionType());
        payload.put("actor", effectiveActor);
        if (!Boolean.TRUE.equals(suppressAutomaticAudit.get())) {
            qualityAuditRecorder.recordAction("GOV_ISSUE_ACTION_APPEND", AuditStage.SUCCESS, ticketId.toString(), payload);
        }

        return GovernanceMapper.toDto(action);
    }

    private void recordIssueFailure(String actionCode, String resourceId, String summary, RuntimeException original) {
        if (Boolean.TRUE.equals(suppressAutomaticAudit.get())) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary", summary);
        payload.put("errorType", original.getClass().getSimpleName());
        try {
            qualityAuditRecorder.recordFailureAction(actionCode, resourceId, payload);
        } catch (RuntimeException auditFailure) {
            log.warn(
                "event=quality_issue_failure_audit_write_failed actionCode={} resourceId={} errorType={}",
                actionCode,
                resourceId,
                auditFailure.getClass().getSimpleName()
            );
        }
    }

    private String resourceId(UUID id) {
        return id != null ? id.toString() : "UNASSIGNED";
    }

    @Transactional(readOnly = true)
    public Map<String, Object> issueSlaMetrics(int days, String actor, String activeDeptHeader) {
        return queryService.issueSlaMetrics(days, actor, activeDeptHeader);
    }

    private void applyUpsert(
        GovIssueTicket ticket,
        IssueTicketUpsertRequest request,
        String activeDeptHeader,
        boolean enforceDatasetRead
    ) {
        if (ticket == null || request == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        ticket.setTitle(StringUtils.trimToNull(request.getTitle()));
        ticket.setSummary(StringUtils.trimToNull(request.getSummary()));
        ticket.setSeverity(StringUtils.trimToNull(request.getSeverity()));
        ticket.setPriority(StringUtils.trimToNull(request.getPriority()));
        String normalizedStatus = normalizeIssueStatus(request.getStatus());
        if (normalizedStatus != null) {
            ticket.setStatus(normalizedStatus);
        }
        ticket.setDataLevel(StringUtils.trimToNull(request.getDataLevel()));
        ticket.setDatasetId(request.getDatasetId());
        ticket.setOwner(StringUtils.trimToNull(request.getOwner()));
        ticket.setAssignedTo(StringUtils.trimToNull(request.getAssignedTo()));
        if (request.getDueAt() != null) {
            ticket.setDueAt(request.getDueAt());
        }
        if (StringUtils.isNotBlank(request.getResolution())) {
            ticket.setResolution(request.getResolution().trim());
        }
        ticket.setTags(GovernanceMapper.joinCsv(request.getTags()));
        normalizeTicketFields(ticket, request, activeDeptHeader, enforceDatasetRead);
    }

    private void normalizeTicketFields(
        GovIssueTicket ticket,
        IssueTicketUpsertRequest request,
        String activeDeptHeader,
        boolean enforceDatasetRead
    ) {
        if (ticket == null) {
            return;
        }
        UUID datasetId = ticket.getDatasetId();
        if (datasetId == null) {
            datasetId = parseDatasetIdFromTags(request != null ? request.getTags() : null);
        }
        if (datasetId == null) {
            datasetId = parseDatasetIdFromCsvTags(ticket.getTags());
        }
        if (datasetId != null) {
            ticket.setDatasetId(datasetId);
        }

        CatalogDataset dataset = null;
        if (datasetId != null) {
            dataset = enforceDatasetRead
                ? datasetReadGuard.requireReadable(datasetId, activeDeptHeader)
                : datasetRepository.findById(datasetId).orElse(null);
        }
        if (datasetId != null && dataset == null) {
            throw new IllegalArgumentException("数据集不存在");
        }

        ticket.setDataLevel(resolveEffectiveDataLevel(ticket.getDataLevel(), dataset));
        if (StringUtils.isBlank(ticket.getOwnerDept())) {
            String inferredDept = dataset != null ? StringUtils.trimToNull(dataset.getOwnerDept()) : null;
            if (StringUtils.isBlank(inferredDept)) {
                inferredDept = departmentResolver.resolve(activeDeptHeader);
            }
            ticket.setOwnerDept(StringUtils.trimToNull(inferredDept));
        }
    }

    private String resolveEffectiveDataLevel(String requestedDataLevel, CatalogDataset dataset) {
        DataLevel requested = DataLevel.normalize(requestedDataLevel);
        DataLevel datasetLevel = dataset != null ? DataLevel.normalize(dataset.getClassification()) : null;
        DataLevel effective = requested;
        if (datasetLevel != null && (effective == null || datasetLevel.rank() > effective.rank())) {
            effective = datasetLevel;
        }
        if (effective == null) {
            effective = DataLevel.DATA_INTERNAL;
        }
        return effective.classification();
    }

    private boolean enrichTicket(GovIssueTicket ticket, IssueTicketUpsertRequest request, String activeDeptHeader) {
        if (ticket == null || request == null) {
            return false;
        }
        UUID beforeDatasetId = ticket.getDatasetId();
        String beforeDataLevel = ticket.getDataLevel();
        String beforeOwnerDept = ticket.getOwnerDept();
        String beforeOwner = ticket.getOwner();
        String beforeAssignedTo = ticket.getAssignedTo();
        if (ticket.getDatasetId() == null && request.getDatasetId() != null) {
            ticket.setDatasetId(request.getDatasetId());
        }
        if (StringUtils.isBlank(ticket.getDataLevel()) && StringUtils.isNotBlank(request.getDataLevel())) {
            ticket.setDataLevel(StringUtils.trimToNull(request.getDataLevel()));
        }
        if (StringUtils.isBlank(ticket.getOwner()) && StringUtils.isNotBlank(request.getOwner())) {
            ticket.setOwner(StringUtils.trimToNull(request.getOwner()));
        }
        if (StringUtils.isBlank(ticket.getAssignedTo()) && StringUtils.isNotBlank(request.getAssignedTo())) {
            ticket.setAssignedTo(StringUtils.trimToNull(request.getAssignedTo()));
            if (ticket.getAssignedAt() == null) {
                ticket.setAssignedAt(Instant.now());
            }
        }
        if (StringUtils.isBlank(ticket.getOwnerDept())) {
            String inferredDept = departmentResolver.resolve(activeDeptHeader);
            ticket.setOwnerDept(StringUtils.trimToNull(inferredDept));
        }
        normalizeTicketFields(ticket, request, activeDeptHeader, false);
        return !Objects.equals(beforeDatasetId, ticket.getDatasetId()) ||
            !Objects.equals(beforeDataLevel, ticket.getDataLevel()) ||
            !Objects.equals(beforeOwnerDept, ticket.getOwnerDept()) ||
            !Objects.equals(beforeOwner, ticket.getOwner()) ||
            !Objects.equals(beforeAssignedTo, ticket.getAssignedTo());
    }

    private UUID parseDatasetIdFromTags(List<String> tags) {
        if (CollectionUtils.isEmpty(tags)) {
            return null;
        }
        for (String tag : tags) {
            UUID parsed = parseDatasetIdTag(tag);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private UUID parseDatasetIdFromCsvTags(String tagsCsv) {
        if (StringUtils.isBlank(tagsCsv)) {
            return null;
        }
        for (String token : tagsCsv.split(",")) {
            UUID parsed = parseDatasetIdTag(token);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private UUID parseDatasetIdTag(String token) {
        if (StringUtils.isBlank(token)) {
            return null;
        }
        String trimmed = token.trim();
        if (!trimmed.startsWith("datasetId=")) {
            return null;
        }
        String value = trimmed.substring("datasetId=".length()).trim();
        if (value.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void setSource(GovIssueTicket ticket, String sourceType, UUID sourceId) {
        if (StringUtils.isBlank(sourceType)) {
            ticket.setSourceType(null);
            ticket.setSourceRefId(null);
            ticket.setComplianceBatch(null);
            return;
        }
        ticket.setSourceType(sourceType.trim());
        ticket.setSourceRefId(sourceId);
        if ("COMPLIANCE".equalsIgnoreCase(sourceType) && sourceId != null) {
            GovComplianceBatch batch = batchRepository.findById(sourceId).orElseThrow(EntityNotFoundException::new);
            ticket.setComplianceBatch(batch);
        } else {
            ticket.setComplianceBatch(null);
        }
    }

    private void ensureWritable(GovIssueTicket ticket, String actor, String activeDeptHeader) {
        if (ticket == null) {
            throw new EntityNotFoundException("问题单不存在");
        }
        if (isSuperAdmin()) {
            return;
        }
        if (!dataLevelAllowed(ticket)) {
            throw new AccessDeniedException("无权限维护该密级问题单");
        }
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.GOVERNANCE_MAINTAINERS)) {
            if (hasInstituteScope()) {
                return;
            }
            if (isOwnerOrAssignee(ticket, actor) || isDatasetOwner(ticket, actor)) {
                return;
            }
            String ownerDept = resolveTicketOwnerDept(ticket);
            String activeDept = departmentResolver.resolve(activeDeptHeader);
            if (StringUtils.isBlank(ownerDept) || StringUtils.isBlank(activeDept)) {
                throw new AccessDeniedException("无权限维护该问题单");
            }
            if (organizationVisibilityService.isRoot(ownerDept) || DepartmentUtils.matches(ownerDept, activeDept)) {
                return;
            }
            throw new AccessDeniedException("无权限维护该问题单");
        }
        if (isOwnerOrAssignee(ticket, actor) || (StringUtils.isBlank(ticket.getAssignedTo()) && isDatasetOwner(ticket, actor))) {
            return;
        }
        throw new AccessDeniedException("无权限维护该问题单");
    }

    private void enforceNonMaintainerUpdateWhitelist(
        GovIssueTicket ticket,
        IssueTicketUpsertRequest request,
        String actor,
        String activeDeptHeader
    ) {
        if (request.getSourceType() != null && !sameTextIgnoreCase(request.getSourceType(), ticket.getSourceType())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单来源类型");
        }
        UUID currentSourceId = ticket.getSourceRefId() != null
            ? ticket.getSourceRefId()
            : (ticket.getComplianceBatch() != null ? ticket.getComplianceBatch().getId() : null);
        if (request.getSourceId() != null && !Objects.equals(request.getSourceId(), currentSourceId)) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单来源标识");
        }
        if (request.getDatasetId() != null && !Objects.equals(request.getDatasetId(), ticket.getDatasetId())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单关联数据集");
        }
        if (request.getTitle() != null && !sameText(request.getTitle(), ticket.getTitle())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单标题");
        }
        if (request.getSummary() != null && !sameText(request.getSummary(), ticket.getSummary())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单摘要");
        }
        if (request.getSeverity() != null && !sameTextIgnoreCase(request.getSeverity(), ticket.getSeverity())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单严重程度");
        }
        if (request.getPriority() != null && !sameTextIgnoreCase(request.getPriority(), ticket.getPriority())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单优先级");
        }
        if (request.getDataLevel() != null && !sameDataLevel(request.getDataLevel(), ticket.getDataLevel())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单密级");
        }
        if (request.getOwner() != null && !sameTextIgnoreCase(request.getOwner(), ticket.getOwner())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单负责人");
        }
        if (
            request.getAssignedTo() != null &&
            !sameTextIgnoreCase(request.getAssignedTo(), ticket.getAssignedTo()) &&
            !isAllowedSelfClaim(ticket, request, actor, activeDeptHeader)
        ) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单指派人");
        }
        if (request.getDueAt() != null && !Objects.equals(request.getDueAt(), ticket.getDueAt())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单处置时限");
        }
        if (request.getTags() != null && !sameTags(request.getTags(), ticket.getTags())) {
            throw new AccessDeniedException("非治理维护人员无权修改问题单标签");
        }
    }

    private boolean isAllowedSelfClaim(
        GovIssueTicket ticket,
        IssueTicketUpsertRequest request,
        String actor,
        String activeDeptHeader
    ) {
        if (ticket == null || request == null || StringUtils.isBlank(actor)) {
            return false;
        }
        String requestedAssignee = StringUtils.trimToNull(request.getAssignedTo());
        if (requestedAssignee == null) {
            return false;
        }
        String normalizedActor = actor.trim();
        boolean actorIsEligible =
            sameTextIgnoreCase(normalizedActor, ticket.getOwner()) ||
            sameTextIgnoreCase(normalizedActor, ticket.getCreatedBy()) ||
            isDatasetOwner(ticket, normalizedActor) ||
            isDeptOwnerForTicket(ticket, activeDeptHeader);
        if (!actorIsEligible) {
            return false;
        }
        String currentAssignee = StringUtils.trimToNull(ticket.getAssignedTo());
        boolean currentBlankOrSelf =
            currentAssignee == null || sameTextIgnoreCase(currentAssignee, normalizedActor);
        if (!currentBlankOrSelf || !sameTextIgnoreCase(requestedAssignee, normalizedActor)) {
            return false;
        }
        if (StringUtils.isBlank(request.getStatus())) {
            return true;
        }
        return STATUS_IN_PROGRESS.equals(normalizeIssueStatus(request.getStatus()));
    }

    private void ensureCloseAuthorized(GovIssueTicket ticket) {
        if (isGovernanceMaintainer() || hasVerifiedQualityRetestPass(ticket)) {
            return;
        }
        throw new AccessDeniedException("仅治理维护者或复检通过后可关闭问题单，请先标记为已解决");
    }

    private boolean hasVerifiedQualityRetestPass(GovIssueTicket ticket) {
        if (ticket == null) {
            return false;
        }
        Instant since = ticket.getCreatedDate();
        Instant latestAutoRecoveryAt = null;
        if (ticket.getActions() != null) {
            for (GovIssueAction action : ticket.getActions()) {
                if (action == null) {
                    continue;
                }
                String actionType = StringUtils.trimToEmpty(action.getActionType()).toUpperCase(Locale.ROOT);
                Instant actionTs = action.getCreatedDate();
                if (actionTs == null) {
                    continue;
                }
                if ("AUTO_NOTE".equals(actionType) || "REOPENED".equals(actionType) || "AUTO_REOPEN".equals(actionType)) {
                    if (since == null || actionTs.isAfter(since)) {
                        since = actionTs;
                    }
                } else if ("AUTO_RECOVERY".equals(actionType)) {
                    if (latestAutoRecoveryAt == null || actionTs.isAfter(latestAutoRecoveryAt)) {
                        latestAutoRecoveryAt = actionTs;
                    }
                }
            }
        }
        if (
            runRepository != null &&
            "QUALITY_RUN".equalsIgnoreCase(StringUtils.trimToEmpty(ticket.getSourceType())) &&
            ticket.getSourceRefId() != null
        ) {
            GovQualityRun sourceRun = runRepository.findById(ticket.getSourceRefId()).orElse(null);
            if (sourceRun != null) {
                if (since == null) {
                    since = effectiveRunTimestamp(sourceRun);
                }
                GovRule rule = sourceRun.getRule();
                if (rule == null && sourceRun.getRuleVersion() != null) {
                    rule = sourceRun.getRuleVersion().getRule();
                }
                UUID datasetId = sourceRun.getDatasetId() != null ? sourceRun.getDatasetId() : ticket.getDatasetId();
                if (rule != null && rule.getId() != null) {
                    List<GovQualityRun> candidates = runRepository.findByRuleId(
                        rule.getId(),
                        PageRequest.of(0, 50, Sort.Direction.DESC, "createdDate")
                    );
                    GovQualityRun latestCompleted = findLatestCompletedNonDryRun(candidates, datasetId);
                    if (latestCompleted != null) {
                        Instant latestTs = effectiveRunTimestamp(latestCompleted);
                        if (isFailedRunStatus(latestCompleted.getStatus())) {
                            if (latestAutoRecoveryAt == null || (latestTs != null && latestTs.isAfter(latestAutoRecoveryAt))) {
                                return false;
                            }
                        } else if (isPassedRunStatus(latestCompleted.getStatus())) {
                            if (since == null || (latestTs != null && latestTs.isAfter(since))) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return latestAutoRecoveryAt != null && (since == null || latestAutoRecoveryAt.isAfter(since));
    }

    private static boolean isReservedSystemActionType(String actionType) {
        String normalized = StringUtils.trimToEmpty(actionType).toUpperCase(Locale.ROOT);
        return normalized.startsWith("AUTO_") || "REOPENED".equals(normalized) || "SYSTEM".equals(normalized);
    }

    private static GovQualityRun findLatestCompletedNonDryRun(List<GovQualityRun> candidates, UUID datasetId) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        return candidates
            .stream()
            .filter(Objects::nonNull)
            .filter(candidate -> !"DRY_RUN".equalsIgnoreCase(StringUtils.trimToEmpty(candidate.getTriggerType())))
            .filter(candidate -> Objects.equals(datasetId, candidate.getDatasetId()))
            .filter(candidate -> isPassedRunStatus(candidate.getStatus()) || isFailedRunStatus(candidate.getStatus()))
            .sorted(
                Comparator.comparing(
                    IssueTicketService::effectiveRunTimestamp,
                    Comparator.nullsLast(Comparator.reverseOrder())
                ).thenComparing(
                    GovQualityRun::getCreatedDate,
                    Comparator.nullsLast(Comparator.reverseOrder())
                )
            )
            .findFirst()
            .orElse(null);
    }

    private static Instant effectiveRunTimestamp(GovQualityRun run) {
        if (run == null) {
            return null;
        }
        return run.getFinishedAt() != null ? run.getFinishedAt() : run.getCreatedDate();
    }

    private static boolean isPassedRunStatus(String status) {
        String normalized = StringUtils.trimToEmpty(status).toUpperCase(Locale.ROOT);
        return "SUCCEEDED".equals(normalized) ||
            "SUCCESS".equals(normalized) ||
            "PASSED".equals(normalized) ||
            "COMPLETED".equals(normalized);
    }

    private static boolean isFailedRunStatus(String status) {
        String normalized = StringUtils.trimToEmpty(status).toUpperCase(Locale.ROOT);
        return "FAILED".equals(normalized) ||
            "ERROR".equals(normalized) ||
            "ABORTED".equals(normalized) ||
            "BLOCKED".equals(normalized) ||
            "TIMED_OUT".equals(normalized);
    }

    private boolean isDatasetOwner(GovIssueTicket ticket, String actor) {
        if (ticket == null || ticket.getDatasetId() == null || datasetRepository == null || StringUtils.isBlank(actor)) {
            return false;
        }
        String datasetOwner = datasetRepository
            .findById(ticket.getDatasetId())
            .map(CatalogDataset::getOwner)
            .map(StringUtils::trimToNull)
            .orElse(null);
        return sameTextIgnoreCase(actor, datasetOwner);
    }

    private String resolveTicketOwnerDept(GovIssueTicket ticket) {
        if (ticket == null) {
            return null;
        }
        String ownerDept = StringUtils.trimToNull(ticket.getOwnerDept());
        if (ownerDept != null || ticket.getDatasetId() == null || datasetRepository == null) {
            return ownerDept;
        }
        return datasetRepository
            .findById(ticket.getDatasetId())
            .map(CatalogDataset::getOwnerDept)
            .map(StringUtils::trimToNull)
            .orElse(null);
    }

    private boolean isDeptOwnerForTicket(GovIssueTicket ticket, String activeDeptHeader) {
        if (
            ticket == null ||
            !SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.DEPT_DATA_OWNER, AuthoritiesConstants.DEPT_LEADER)
        ) {
            return false;
        }
        String ownerDept = resolveTicketOwnerDept(ticket);
        if (StringUtils.isBlank(ownerDept)) {
            return false;
        }
        if (organizationVisibilityService.isRoot(ownerDept)) {
            return true;
        }
        String activeDept = departmentResolver.resolve(activeDeptHeader);
        return StringUtils.isNotBlank(activeDept) && DepartmentUtils.matches(ownerDept, activeDept);
    }

    private boolean isGovernanceMaintainer() {
        return isSuperAdmin() ||
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.GOVERNANCE_MAINTAINERS);
    }

    private boolean sameText(String requested, String current) {
        return Objects.equals(StringUtils.trimToNull(requested), StringUtils.trimToNull(current));
    }

    private boolean sameTextIgnoreCase(String requested, String current) {
        return StringUtils.equalsIgnoreCase(StringUtils.trimToNull(requested), StringUtils.trimToNull(current));
    }

    private boolean sameDataLevel(String requested, String current) {
        String req = StringUtils.trimToNull(requested);
        String cur = StringUtils.trimToNull(current);
        if (Objects.equals(req, cur)) {
            return true;
        }
        DataLevel reqLevel = DataLevel.normalize(req);
        DataLevel curLevel = DataLevel.normalize(cur);
        if (reqLevel != null && curLevel != null) {
            return reqLevel == curLevel;
        }
        return StringUtils.equalsIgnoreCase(req, cur);
    }

    private boolean sameTags(List<String> requested, String currentCsv) {
        return Objects.equals(
            GovernanceMapper.joinCsv(requested),
            GovernanceMapper.joinCsv(GovernanceMapper.splitCsv(currentCsv))
        );
    }

    private boolean isOwnerOrAssignee(GovIssueTicket ticket, String actor) {
        if (ticket == null || StringUtils.isBlank(actor)) {
            return false;
        }
        String normalizedActor = actor.trim();
        return StringUtils.equalsIgnoreCase(normalizedActor, ticket.getAssignedTo()) ||
            StringUtils.equalsIgnoreCase(normalizedActor, ticket.getOwner()) ||
            StringUtils.equalsIgnoreCase(normalizedActor, ticket.getCreatedBy());
    }

    private boolean dataLevelAllowed(GovIssueTicket ticket) {
        if (ticket == null) {
            return false;
        }
        DataLevel required = DataLevel.normalize(ticket.getDataLevel());
        if (required == null) {
            required = DataLevel.DATA_INTERNAL;
        }
        DataLevel highest = accessChecker.resolveHighestDataLevel();
        if (highest == null) {
            return false;
        }
        return required.rank() <= highest.rank();
    }

    private boolean isSuperAdmin() {
        if (SecurityUtils.hasCurrentUserAnyOfAuthorities(
            AuthoritiesConstants.OP_ADMIN,
            AuthoritiesConstants.ADMIN
        )) {
            return true;
        }
        return SecurityUtils.isOpAdminAccount();
    }

    private boolean hasInstituteScope() {
        return SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES);
    }

    private String normalizeIssueStatus(String status) {
        String normalized = StringUtils.trimToNull(status);
        if (normalized == null) {
            return null;
        }
        normalized = normalized.toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "NEW", "OPEN" -> STATUS_OPEN;
            case "PROCESSING", "IN_PROGRESS", "PENDING" -> STATUS_IN_PROGRESS;
            case "RESOLVED" -> STATUS_RESOLVED;
            case "CLOSED" -> STATUS_CLOSED;
            default -> throw new IllegalArgumentException("不支持的问题单状态: " + status);
        };
    }

    private String normalizeIssueStatusLenient(String status) {
        try {
            String normalized = normalizeIssueStatus(status);
            return normalized != null ? normalized : STATUS_OPEN;
        } catch (Exception ex) {
            return STATUS_OPEN;
        }
    }

    private void ensureStatusTransition(String fromStatus, String toStatus) {
        String current = StringUtils.defaultIfBlank(fromStatus, STATUS_OPEN);
        if (Objects.equals(current, toStatus)) {
            return;
        }
        List<String> allowed = switch (current) {
            case STATUS_OPEN -> List.of(STATUS_IN_PROGRESS);
            case STATUS_IN_PROGRESS -> List.of(STATUS_RESOLVED);
            case STATUS_RESOLVED -> List.of(STATUS_CLOSED);
            case STATUS_CLOSED -> List.of();
            default -> List.of();
        };
        if (!allowed.contains(toStatus)) {
            throw new IllegalStateException("问题单状态不允许从 " + current + " 变更为 " + toStatus);
        }
    }

    private Duration resolveSlaDuration(String severity, String priority) {
        String priorityKey = StringUtils.defaultString(priority).trim().toUpperCase(Locale.ROOT);
        if (priorityKey.isEmpty()) {
            priorityKey = StringUtils.defaultString(severity).trim().toUpperCase(Locale.ROOT);
        }
        return switch (priorityKey) {
            case "URGENT", "CRITICAL" -> Duration.ofHours(24);
            case "HIGH" -> Duration.ofHours(48);
            case "MEDIUM" -> Duration.ofHours(72);
            case "LOW" -> Duration.ofHours(120);
            default -> Duration.ofHours(72);
        };
    }
}
