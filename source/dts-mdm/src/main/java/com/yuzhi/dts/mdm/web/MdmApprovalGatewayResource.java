package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.APPROVALS_PATH;

import com.yuzhi.dts.mdm.domain.MdmApproval.Decision;
import com.yuzhi.dts.mdm.domain.MdmApproval.ExternalPage;
import com.yuzhi.dts.mdm.domain.MdmApproval.Ticket;
import com.yuzhi.dts.mdm.service.MdmExternalApprovalService;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Endpoints for the external approval gateway (service {@code dts-approval-gateway}); only EXTERNAL tickets are exposed. */
@RestController
@RequestMapping(APPROVALS_PATH)
public class MdmApprovalGatewayResource {

    private final MdmExternalApprovalService approvals;

    public MdmApprovalGatewayResource(MdmExternalApprovalService approvals) {
        this.approvals = approvals;
    }

    @GetMapping
    public ApiEnvelope<ExternalPage> pending(
        @RequestParam(required = false) UUID after, @RequestParam(defaultValue = "50") int limit
    ) {
        return ApiEnvelope.ok(approvals.pending(after, limit));
    }

    @PostMapping("/{ticketId}/decision")
    public ApiEnvelope<Ticket> decide(@PathVariable UUID ticketId, @RequestBody DecisionRequest body) {
        return ApiEnvelope.ok(approvals.decide(ticketId, body.decision(), body.approverId(), body.comment(), body.externalRef()));
    }

    public record DecisionRequest(Decision decision, String approverId, String comment, String externalRef) {}
}
