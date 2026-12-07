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
    static final String MODEL_EDIT = "MODEL_EDIT";
    static final String MODEL_REVIEW = "MODEL_REVIEW";
    static final String MODEL_PUBLISH = "MODEL_PUBLISH";
    static final String RECORD_EDIT = "RECORD_EDIT";
    static final String RECORD_REVIEW = "RECORD_REVIEW";
    static final String RECORD_PUBLISH = "RECORD_PUBLISH";
    static final String DOMAIN_HEADER = "X-DTS-MDM-Domain-Id";
    private static final Set<String> SCOPES = Set.of(READ, MODEL_EDIT, MODEL_REVIEW, MODEL_PUBLISH, RECORD_EDIT, RECORD_REVIEW, RECORD_PUBLISH);
    private static final Pattern ACTOR_ID = Pattern.compile("[A-Za-z0-9._:@-]{1,128}");

    static MdmBusinessAccess require(HttpServletRequest request, UUID domainId, String required) {
        String service = (String) request.getAttribute(CALLER_SERVICE_ATTR);
        String actor = request.getHeader("X-DTS-MDM-Actor");
        String access = request.getHeader("X-DTS-MDM-Access");
        if (!"dts-platform".equalsIgnoreCase(service) || actor == null || !ACTOR_ID.matcher(actor).matches() ||
            access == null || access.length() > 128 || !domainId.toString().equalsIgnoreCase(request.getHeader(DOMAIN_HEADER))) {
            throw forbidden();
        }
        List<String> scopes = List.of(access.split(",", -1));
        if (!SCOPES.containsAll(scopes) || !scopes.contains(READ) || !scopes.contains(required)) {
            throw forbidden();
        }
        return new MdmBusinessAccess(actor, scopes, domainId);
    }

    Scope scope(String objectCode) {
        return new Scope(domainId, objectCode);
    }

    boolean can(String action) {
        return scopes.contains(action);
    }

    boolean canManageModels() {
        return can(MODEL_EDIT) || can(MODEL_REVIEW) || can(MODEL_PUBLISH);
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
            can(RECORD_EDIT),
            can(RECORD_REVIEW),
            can(RECORD_PUBLISH),
            level == null ? DataSecurityLevel.PUBLIC.code() : level.code(),
            department,
            "true".equals(request.getHeader("X-DTS-MDM-Institute-Wide"))
        );
    }

    private static MdmApiException forbidden() {
        return new MdmApiException(403, "MDM_BUSINESS_FORBIDDEN", "缺少业务主数据操作身份或授权");
    }
}
