package com.yuzhi.dts.platform.service.mdm;

import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.catalog.CatalogDomainVisibilityService;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;

/** Workflow capabilities derived from the authenticated portal session and the current domain. */
public record MdmWorkflowAccess(String actorId, Set<Capability> permitted) {

    private static final Pattern ACTOR_ID = Pattern.compile("[A-Za-z0-9._:@-]{1,128}");

    public enum Capability {
        READ,
        MODEL_EDIT,
        MODEL_REVIEW,
        MODEL_PUBLISH,
        RECORD_EDIT,
        RECORD_REVIEW,
        RECORD_PUBLISH
    }

    public MdmWorkflowAccess {
        permitted = Set.copyOf(permitted);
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
        // Both callers resolve the domain through the visibility service before granting READ.
        EnumSet<Capability> permitted = EnumSet.of(Capability.READ);
        if (SecurityUtils.hasCurrentUserThisAuthority(AuthoritiesConstants.INST_DATA_OWNER) && visibility.canMaintain(domain)) {
            permitted.addAll(EnumSet.of(Capability.MODEL_EDIT, Capability.MODEL_PUBLISH, Capability.RECORD_EDIT, Capability.RECORD_PUBLISH));
        }
        if (SecurityUtils.hasCurrentUserThisAuthority(AuthoritiesConstants.INST_LEADER) && visibility.canRead(domain)) {
            permitted.addAll(EnumSet.of(Capability.MODEL_REVIEW, Capability.RECORD_REVIEW));
        }
        return new MdmWorkflowAccess(actorId, permitted);
    }

    public void require(Capability capability) {
        if (!allows(capability)) {
            throw new AccessDeniedException("当前无权执行该主数据操作");
        }
    }

    public String capabilities() {
        return Arrays.stream(Capability.values()).filter(this::allows).map(Capability::name).collect(Collectors.joining(","));
    }

    public boolean allows(Capability capability) {
        return permitted.contains(capability);
    }

    private static AccessDeniedException invalidActor() {
        return new AccessDeniedException("主数据访问要求有效的目录账号");
    }
}
