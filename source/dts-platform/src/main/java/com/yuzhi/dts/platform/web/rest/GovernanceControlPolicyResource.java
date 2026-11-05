package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.config.GovernanceProperties;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The effective mode used by existing governance operations and their page actions. */
@RestController
@RequestMapping("/api/governance/control-policy")
public class GovernanceControlPolicyResource {

    private final GovernanceProperties properties;

    public GovernanceControlPolicyResource(GovernanceProperties properties) {
        this.properties = properties;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<ControlPolicy> get() {
        return ApiResponses.ok(new ControlPolicy(properties.isRelaxed()));
    }

    public record ControlPolicy(boolean relaxed) {}
}
