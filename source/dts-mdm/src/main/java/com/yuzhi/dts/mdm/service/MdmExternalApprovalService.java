package com.yuzhi.dts.mdm.service;

import com.yuzhi.dts.mdm.domain.MdmApproval.Decision;
import com.yuzhi.dts.mdm.domain.MdmApproval.ExternalPage;
import com.yuzhi.dts.mdm.domain.MdmApproval.Provider;
import com.yuzhi.dts.mdm.domain.MdmApproval.SubjectType;
import com.yuzhi.dts.mdm.domain.MdmApproval.Ticket;
import com.yuzhi.dts.mdm.domain.MdmApproval.TicketStatus;
import com.yuzhi.dts.mdm.repository.MdmApprovalTicketRepository;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Pull-and-callback contract for an external approval system (OA or the integrated platform), see D-MDM-11. */
@Service
public class MdmExternalApprovalService {

    static final int MAX_PAGE = 200;
    private static final Pattern APPROVER_ID = Pattern.compile("[A-Za-z0-9._:@-]{1,128}");

    private final MdmApprovalTicketRepository tickets;
    private final MdmObjectDefinitionService definitions;
    private final MdmBusinessRecordService records;

    public MdmExternalApprovalService(
        MdmApprovalTicketRepository tickets, MdmObjectDefinitionService definitions, MdmBusinessRecordService records
    ) {
        this.tickets = tickets;
        this.definitions = definitions;
        this.records = records;
    }

    @Transactional(readOnly = true)
    public ExternalPage pending(UUID after, int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw MdmApiException.badRequest("MDM_APPROVAL_INVALID_REQUEST", "单次拉取数量须在 1 到 " + MAX_PAGE + " 之间");
        }
        if (after != null && !tickets.exists(after)) {
            throw MdmApiException.badRequest("MDM_APPROVAL_INVALID_REQUEST", "拉取游标无效");
        }
        List<Ticket> found = tickets.pendingExternal(after, limit + 1);
        boolean hasMore = found.size() > limit;
        List<Ticket> items = hasMore ? found.subList(0, limit) : found;
        return new ExternalPage(items, hasMore ? items.getLast().id().toString() : null, hasMore);
    }

    /**
     * Applies the external decision. Repeating the same decision by the same approver returns the decided ticket, so the
     * caller may retry after a timeout; a different decision on a closed ticket is a conflict.
     */
    @Transactional
    public Ticket decide(UUID ticketId, Decision decision, String approverId, String comment, String externalRef) {
        if (decision == null || approverId == null || !APPROVER_ID.matcher(approverId).matches()
            || (externalRef != null && (externalRef.isBlank() || externalRef.length() > 128))) {
            throw MdmApiException.badRequest("MDM_APPROVAL_INVALID_REQUEST", "审批结论、审批人或外部单号无效");
        }
        Ticket ticket = find(ticketId);
        if (ticket.provider() != Provider.EXTERNAL) {
            throw MdmApiException.conflict("MDM_APPROVAL_CHANNEL_MISMATCH", "该审批单使用平台内置审批");
        }
        if (ticket.status() != TicketStatus.PENDING) {
            return replay(ticket, decision, approverId);
        }
        if (ticket.subjectType() == SubjectType.DEFINITION) {
            definitions.decideExternally(ticket, decision, approverId, comment, externalRef);
        } else {
            records.decideExternally(ticket, decision, approverId, comment, externalRef);
        }
        return find(ticketId);
    }

    private Ticket find(UUID ticketId) {
        return tickets.findById(ticketId).orElseThrow(() -> MdmApiException.notFound("MDM_APPROVAL_NOT_FOUND", "审批单不存在"));
    }

    private static Ticket replay(Ticket ticket, Decision decision, String approverId) {
        TicketStatus expected = decision == Decision.APPROVE ? TicketStatus.APPROVED : TicketStatus.REJECTED;
        if (ticket.status() == expected && Objects.equals(ticket.decidedBy(), approverId)) {
            return ticket;
        }
        throw MdmApiException.conflict("MDM_APPROVAL_ALREADY_DECIDED", "该审批单已有不同的审批结论");
    }
}
