package com.yuzhi.dts.platform.service.mdm;

import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.catalog.CatalogDomainVisibilityService;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;

/** Workflow capabilities derived from the authenticated portal session and the current domain. */
public record MdmWorkflowAccess(String actorId, boolean edit, boolean review, boolean publish) {

    private static final Pattern ACTOR_ID = Pattern.compile("[A-Za-z0-9._:@-]{1,128}");

    public enum Capability {
        READ,
        EDIT,
        REVIEW,
        PUBLISH
    }

    public static String currentActorId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof OAuth2AuthenticatedPrincipal principal)) {
            throw invalidActor();
        }
        // The opaque session subject is a login name; ownership uses the durable directory identity.
        String actorId = principal.getAttribute("directory_user_id");
        if (actorId == null || !ACTOR_ID.matcher(actorId).matches()) {
            throw invalidActor();
        }
        return actorId;
    }

    public static MdmWorkflowAccess forDomain(String actorId, CatalogDomain domain, CatalogDomainVisibilityService visibility) {
        boolean maintain = SecurityUtils.hasCurrentUserThisAuthority(AuthoritiesConstants.INST_DATA_OWNER) && visibility.canMaintain(domain);
        boolean review = SecurityUtils.hasCurrentUserThisAuthority(AuthoritiesConstants.INST_LEADER);
        return new MdmWorkflowAccess(actorId, maintain, review, maintain);
    }

    public void require(Capability capability) {
        if (!allows(capability)) {
            throw new AccessDeniedException("当前无权执行该主数据操作");
        }
    }

    public String capabilities() {
        return Arrays.stream(Capability.values()).filter(this::allows).map(Capability::name).collect(Collectors.joining(","));
    }

    private boolean allows(Capability capability) {
        return switch (capability) {
            case READ -> true;
            case EDIT -> edit;
            case REVIEW -> review;
            case PUBLISH -> publish;
        };
    }

    private static AccessDeniedException invalidActor() {
        return new AccessDeniedException("主数据访问要求有效的目录账号");
    }
}
