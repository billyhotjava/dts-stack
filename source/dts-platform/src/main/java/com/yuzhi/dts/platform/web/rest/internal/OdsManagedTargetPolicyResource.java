package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.service.modeling.OdsManagedTargetPolicy;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/internal/modeling/ingestion-targets")
public class OdsManagedTargetPolicyResource {
    private final OdsManagedTargetPolicy policy;
    public OdsManagedTargetPolicyResource(OdsManagedTargetPolicy policy) { this.policy=policy; }
    @PostMapping("/structure-policy")
    @PreAuthorize("hasAuthority('ROLE_SERVICE_INTERNAL')")
    public ApiResponse<OdsManagedTargetPolicy.Decision> inspect(@Valid @RequestBody OdsManagedTargetPolicy.Request request) {
        return ApiResponses.ok(policy.inspect(request));
    }
}
