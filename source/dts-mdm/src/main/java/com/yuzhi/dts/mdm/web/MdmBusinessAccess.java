package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.CALLER_SERVICE_ATTR;

import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

record MdmBusinessAccess(String actorId, List<String> scopes, UUID domainId) {

    static final String READ = "READ";
    static final String EDIT = "EDIT";
    static final String REVIEW = "REVIEW";
    static final String PUBLISH = "PUBLISH";
    static final String DOMAIN_HEADER = "X-DTS-MDM-Domain-Id";
    private static final Set<String> SCOPES = Set.of(READ, EDIT, REVIEW, PUBLISH);
    private static final Pattern ACTOR_ID = Pattern.compile("[A-Za-z0-9._:@-]{1,128}");
    private static final Pattern DOMAIN_CODE = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,63}");

    static MdmBusinessAccess require(HttpServletRequest request, String required) {
        String service = (String) request.getAttribute(CALLER_SERVICE_ATTR);
        String actor = request.getHeader("X-DTS-MDM-Actor");
        String access = request.getHeader("X-DTS-MDM-Access");
        if (!"dts-platform".equalsIgnoreCase(service) || actor == null || !ACTOR_ID.matcher(actor).matches() ||
            access == null || access.length() > 24) {
            throw forbidden();
        }
        List<String> scopes = List.of(access.split(",", -1));
        if (!SCOPES.containsAll(scopes) || !scopes.contains(READ) || !scopes.contains(required)) {
            throw forbidden();
        }
        return new MdmBusinessAccess(actor, scopes, requireDomainId(request));
    }

    private static UUID requireDomainId(HttpServletRequest request) {
        String id = request.getHeader(DOMAIN_HEADER);
        if (id == null) {
            throw forbidden();
        }
        return UUID.fromString(id);
    }

    Scope scope(String domainCode, String objectCode) {
        if (!DOMAIN_CODE.matcher(domainCode).matches()) {
            throw MdmApiException.badRequest("MDM_OBJECT_INVALID_DEFINITION", "数据域编码无效");
        }
        return new Scope(domainId, domainCode, objectCode);
    }

    boolean can(String action) {
        return scopes.contains(action);
    }

    boolean canManage() {
        return can(EDIT) || can(REVIEW) || can(PUBLISH);
    }

    Actor recordActor(HttpServletRequest request, boolean write) {
        DataSecurityLevel level = DataSecurityLevel.parse(request.getHeader("X-DTS-MDM-Max-Data-Level"));
        if (level == null && write) {
            throw forbidden();
        }
        String department = request.getHeader("X-DTS-MDM-Department");
        if (department != null && department.length() > 128) {
            throw forbidden();
        }
        return new Actor(
            actorId,
            can(EDIT),
            can(REVIEW),
            can(PUBLISH),
            level == null ? DataSecurityLevel.PUBLIC.code() : level.code(),
            department,
            "true".equals(request.getHeader("X-DTS-MDM-Institute-Wide"))
        );
    }

    private static MdmApiException forbidden() {
        return new MdmApiException(403, "MDM_BUSINESS_FORBIDDEN", "缺少业务主数据操作身份或授权");
    }
}
