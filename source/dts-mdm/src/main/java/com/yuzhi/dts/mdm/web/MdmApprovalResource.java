package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.BUSINESS_DOMAINS_PATH;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.MODEL_REVIEW;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.READ;

import com.yuzhi.dts.mdm.domain.MdmApproval.Provider;
import com.yuzhi.dts.mdm.domain.MdmApproval.Ticket;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmApprovalTickets;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Approval lists of one domain for the platform approval page: tickets awaiting the actor, or tickets the actor submitted. */
@RestController
@RequestMapping(BUSINESS_DOMAINS_PATH + "/{domainId}/approvals")
public class MdmApprovalResource {

    private final MdmApprovalTickets tickets;

    public MdmApprovalResource(MdmApprovalTickets tickets) {
        this.tickets = tickets;
    }

    @GetMapping
    public ApiEnvelope<List<Ticket>> list(
        HttpServletRequest request, @PathVariable UUID domainId, @RequestParam(defaultValue = "review") String scope,
        @RequestParam(required = false) String provider
    ) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, domainId, READ);
        if (provider != null && !("review".equals(scope) && Provider.BUILTIN.name().equals(provider))) {
            throw MdmApiException.badRequest("MDM_APPROVAL_INVALID_REQUEST", "审批渠道筛选无效");
        }
        return ApiEnvelope.ok(switch (scope) {
            case "review" -> tickets.pendingForReviewer(domainId, access.recordActor(request, false), access.can(MODEL_REVIEW), provider != null);
            case "mine" -> tickets.submittedBy(domainId, access.actorId());
            default -> throw MdmApiException.badRequest("MDM_APPROVAL_INVALID_REQUEST", "审批列表范围无效");
        });
    }
}
