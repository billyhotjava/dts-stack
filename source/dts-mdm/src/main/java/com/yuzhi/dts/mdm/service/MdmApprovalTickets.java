package com.yuzhi.dts.mdm.service;

import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.mdm.config.MdmApprovalProperties;
import com.yuzhi.dts.mdm.config.MdmProperties;
import com.yuzhi.dts.mdm.domain.MdmApproval.Decision;
import com.yuzhi.dts.mdm.domain.MdmApproval.Provider;
import com.yuzhi.dts.mdm.domain.MdmApproval.Subject;
import com.yuzhi.dts.mdm.domain.MdmApproval.Ticket;
import com.yuzhi.dts.mdm.domain.MdmApproval.TicketStatus;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.repository.MdmApprovalTicketRepository;
import com.yuzhi.dts.mdm.repository.MdmApprovalTicketRepository.ReviewerFilter;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Opens and closes approval tickets inside the submit and review transactions of definitions and records. */
@Service
public class MdmApprovalTickets {

    static final String SYSTEM = "system";
    static final String AUTO_REASON = "未配置审核节点，系统自动通过";
    static final int LIST_LIMIT = 200;

    private final MdmApprovalTicketRepository tickets;
    private final Provider provider;

    public MdmApprovalTickets(MdmApprovalTicketRepository tickets, MdmApprovalProperties approval, MdmProperties properties) {
        this.tickets = tickets;
        this.provider = approval.getProvider();
        if (provider == Provider.EXTERNAL && properties.expectedToken(properties.canonicalServiceName(MdmApprovalProperties.GATEWAY_SERVICE)) == null) {
            throw new IllegalStateException(
                "dts.mdm.approval.provider=EXTERNAL requires the dts-approval-gateway service token (DTS_MDM_TOKEN_APPROVAL)"
            );
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean open(Subject subject, long submittedRevision, String submitterId) {
        // Automatic decisions use the built-in channel and the same ticket history.
        boolean automatic = provider == Provider.AUTO;
        tickets.insert(subject, submittedRevision, automatic ? Provider.BUILTIN : provider, submitterId);
        if (automatic) {
            close(requireChannel(subject, Provider.BUILTIN), Decision.APPROVE, SYSTEM, AUTO_REASON, null);
        }
        return automatic;
    }

    /** Locks the ticket and rejects a decision that arrives through a channel other than the ticket's provider. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Ticket requireChannel(Subject subject, Provider channel) {
        Ticket ticket = tickets.lockBySubject(subject).filter(found -> found.status() == TicketStatus.PENDING).orElseThrow(() ->
            MdmApiException.conflict("MDM_APPROVAL_TICKET_MISSING", "该版本没有待处理的审批单，请刷新后重试")
        );
        if (ticket.provider() != channel) {
            throw MdmApiException.conflict(
                "MDM_APPROVAL_CHANNEL_MISMATCH",
                ticket.provider() == Provider.EXTERNAL ? "该版本由外部审批系统审批，请在外部系统处理" : "该版本使用平台内置审批"
            );
        }
        return ticket;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void close(Ticket ticket, Decision decision, String decidedBy, String comment, String externalRef) {
        TicketStatus status = decision == Decision.APPROVE ? TicketStatus.APPROVED : TicketStatus.REJECTED;
        tickets.decide(ticket.id(), status, decidedBy, comment, externalRef);
    }

    @Transactional(readOnly = true)
    public List<Ticket> pendingForReviewer(UUID domainId, Actor actor, boolean modelReview) {
        return pendingForReviewer(domainId, actor, modelReview, false);
    }

    @Transactional(readOnly = true)
    public List<Ticket> pendingForReviewer(UUID domainId, Actor actor, boolean modelReview, boolean builtinOnly) {
        DataSecurityLevel level = DataSecurityLevel.parse(actor.maxDataLevel());
        var filter = new ReviewerFilter(
            actor.id(), modelReview, actor.review(), level == null ? DataSecurityLevel.PUBLIC.number() : level.number(),
            BusinessRecordValues.normalizeDepartment(actor.departmentCode()), actor.institutionWide()
        );
        return tickets.pendingForReviewer(domainId, filter, LIST_LIMIT, builtinOnly);
    }

    @Transactional(readOnly = true)
    public List<Ticket> submittedBy(UUID domainId, String actorId) {
        return tickets.submittedBy(domainId, actorId, LIST_LIMIT);
    }
}
