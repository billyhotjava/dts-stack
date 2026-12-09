package com.yuzhi.dts.platform.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomainLifecycleStatus;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ClassificationUtils;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.catalog.CatalogDomainVisibilityService;
import com.yuzhi.dts.platform.service.mdm.MdmDirectoryReferences;
import com.yuzhi.dts.platform.service.mdm.MdmWorkflowAccess;
import com.yuzhi.dts.platform.service.mdm.MdmWorkflowAccess.Capability;
import com.yuzhi.dts.platform.service.mdm.MdmBusinessClient;
import com.yuzhi.dts.platform.service.mdm.MdmBusinessClient.Scope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/master-data/business-domains")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INSTITUTE_PRIVILEGED_ROLES)")
public class MdmBusinessResource {

    private static final String OBJECT_CODE = "[A-Z][A-Z0-9_]{0,63}";
    private static final String CLASSIFICATION = "PUBLIC|INTERNAL|SECRET|CONFIDENTIAL";
    private static final String OBJECT = "/{domainId}/objects/{objectCode}";
    private static final String RECORD = OBJECT + "/records/{recordId}";
    private static final String TRANSITION = "/{action:submit|approve|reject|publish}";
    private static final java.util.regex.Pattern DEPARTMENT = java.util.regex.Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private final CatalogDomainVisibilityService visibility;
    private final ClassificationUtils classification;
    private final CurrentUserDeptResolver departments;
    private final MdmBusinessClient mdm;
    private final MdmDirectoryReferences references;

    public MdmBusinessResource(
        CatalogDomainVisibilityService visibility,
        ClassificationUtils classification,
        CurrentUserDeptResolver departments,
        MdmBusinessClient mdm,
        MdmDirectoryReferences references
    ) {
        this.visibility = visibility;
        this.classification = classification;
        this.departments = departments;
        this.mdm = mdm;
        this.references = references;
    }

    @GetMapping
    public ApiResponse<List<BusinessDomain>> listDomains() {
        String actorId = MdmWorkflowAccess.currentActorId();
        String maxDataLevel = explicitLevel();
        return ApiResponses.ok(visibility.findAllVisible().stream()
            .filter(MdmBusinessResource::active)
            .map(domain -> {
                MdmWorkflowAccess access = MdmWorkflowAccess.forDomain(actorId, domain, visibility);
                return new BusinessDomain(domain.getId(), code(domain), domain.getName(),
                    new Permissions(access.allows(Capability.MODEL_EDIT), access.allows(Capability.MODEL_REVIEW), access.allows(Capability.MODEL_PUBLISH)),
                    new Permissions(access.allows(Capability.RECORD_EDIT), access.allows(Capability.RECORD_REVIEW), access.allows(Capability.RECORD_PUBLISH)),
                    actorId, maxDataLevel);
            })
            .toList());
    }

    /**
     * Approval tickets across the visible active domains. {@code review} queries only domains where the actor may review,
     * {@code mine} only domains where the actor may submit; each ticket carries its domain name for the approval list.
     */
    @GetMapping("/approvals")
    public ApiResponse<List<JsonNode>> approvals(
        @RequestParam(defaultValue = "review") @Pattern(regexp = "review|mine") String scope,
        @RequestParam(required = false) @Pattern(regexp = "BUILTIN") String provider
    ) {
        String actorId = MdmWorkflowAccess.currentActorId();
        boolean review = "review".equals(scope);
        if (provider != null && !review) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批渠道筛选仅支持待我审批");
        }
        String level = explicitLevel();
        List<JsonNode> tickets = new ArrayList<>();
        for (CatalogDomain domain : visibility.findAllVisible()) {
            if (!active(domain)) continue;
            MdmWorkflowAccess access = MdmWorkflowAccess.forDomain(actorId, domain, visibility);
            boolean relevant = review
                ? access.allows(Capability.MODEL_REVIEW) || access.allows(Capability.RECORD_REVIEW)
                : access.allows(Capability.MODEL_EDIT) || access.allows(Capability.RECORD_EDIT);
            if (!relevant) continue;
            for (JsonNode ticket : mdm.approvals(scope(domain, actorId, access, level, true), scope, provider)) {
                tickets.add(((ObjectNode) ticket).put("domainName", domain.getName()));
            }
        }
        tickets.sort(Comparator.comparing(ticket -> ticket.path("createdAt").asText()));
        return ApiResponses.ok(tickets);
    }

    @GetMapping("/{domainId}/objects")
    public ApiResponse<JsonNode> listObjects(@PathVariable UUID domainId) {
        return definitionCall(domainId, HttpMethod.GET, "", null, Capability.READ);
    }

    @PostMapping("/{domainId}/objects")
    public ApiResponse<JsonNode> register(@PathVariable UUID domainId, @Valid @RequestBody RegisterObject body) {
        DomainAccess access = authorize(domainId, Capability.MODEL_EDIT, false);
        var registration = new InternalRegistration(body.objectCode(), access.domainCode(), body.definition());
        return ApiResponses.ok(mdm.callBusiness(HttpMethod.POST, "", access.scope(), registration));
    }

    @GetMapping(OBJECT + "/definition")
    public ApiResponse<JsonNode> definition(@PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode) {
        return definitionCall(domainId, HttpMethod.GET, "/" + objectCode + "/definition", null, Capability.READ);
    }

    @PostMapping(OBJECT + "/definition/versions")
    public ApiResponse<JsonNode> createDefinitionVersion(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode, @RequestBody ObjectNode definition
    ) {
        return definitionCall(domainId, HttpMethod.POST, "/" + objectCode + "/definition/versions", definition, Capability.MODEL_EDIT);
    }

    @PutMapping(OBJECT + "/definition/versions/{version}")
    public ApiResponse<JsonNode> updateDefinitionVersion(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode, @PathVariable @Positive int version,
        @Valid @RequestBody UpdateDefinition body
    ) {
        return definitionCall(domainId, HttpMethod.PUT, "/" + objectCode + "/definition/versions/" + version, body, Capability.MODEL_EDIT);
    }

    @PostMapping(OBJECT + "/definition/versions/{version}" + TRANSITION)
    public ApiResponse<JsonNode> transitionDefinition(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode, @PathVariable @Positive int version,
        @PathVariable Action action, @Valid @RequestBody Transition body
    ) {
        return definitionCall(domainId, HttpMethod.POST, "/" + objectCode + "/definition/versions/" + version + "/" + action,
            body, action.model);
    }

    @GetMapping(OBJECT + "/records")
    public ApiResponse<JsonNode> listRecords(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode,
        @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
        @RequestParam(defaultValue = "") @Size(max = 128) String keyword
    ) {
        return call(domainId, HttpMethod.GET, "/" + objectCode + "/records", null, Capability.READ, true,
            Map.of("page", page, "size", size, "keyword", keyword));
    }

    @GetMapping(RECORD)
    public ApiResponse<JsonNode> record(@PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode,
                                        @PathVariable UUID recordId) {
        return recordCall(domainId, HttpMethod.GET, recordPath(objectCode, recordId), null, Capability.READ);
    }

    @PostMapping(OBJECT + "/records")
    public ApiResponse<JsonNode> createRecord(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode, @Valid @RequestBody CreateRecord body
    ) {
        return recordValuesCall(domainId, objectCode, HttpMethod.POST, "/" + objectCode + "/records", body, body.values());
    }

    @PostMapping(RECORD + "/versions")
    public ApiResponse<JsonNode> reviseRecord(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode, @PathVariable UUID recordId,
        @Valid @RequestBody ReviseRecord body
    ) {
        return recordValuesCall(domainId, objectCode, HttpMethod.POST, recordPath(objectCode, recordId) + "/versions", body, body.values());
    }

    @PutMapping(RECORD + "/versions/{version}")
    public ApiResponse<JsonNode> updateRecordVersion(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode, @PathVariable UUID recordId,
        @PathVariable @Positive int version, @Valid @RequestBody UpdateRecord body
    ) {
        return recordValuesCall(domainId, objectCode, HttpMethod.PUT, recordPath(objectCode, recordId) + "/versions/" + version,
            body, body.values());
    }

    @PostMapping(RECORD + "/versions/{version}" + TRANSITION)
    public ApiResponse<JsonNode> transitionRecord(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode, @PathVariable UUID recordId,
        @PathVariable @Positive int version, @PathVariable Action action, @Valid @RequestBody Transition body
    ) {
        return recordCall(domainId, HttpMethod.POST, recordPath(objectCode, recordId) + "/versions/" + version + "/" + action,
            body, action.record);
    }

    @PostMapping(RECORD + "/retire")
    public ApiResponse<JsonNode> retireRecord(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode, @PathVariable UUID recordId,
        @Valid @RequestBody RetireRecord body
    ) {
        return recordCall(domainId, HttpMethod.POST, recordPath(objectCode, recordId) + "/retire", body, Capability.RECORD_EDIT);
    }

    @PostMapping(RECORD + "/restore")
    public ApiResponse<JsonNode> restoreRecord(
        @PathVariable UUID domainId, @PathVariable @Pattern(regexp = OBJECT_CODE) String objectCode, @PathVariable UUID recordId,
        @Valid @RequestBody RestoreRecord body
    ) {
        return recordCall(domainId, HttpMethod.POST, recordPath(objectCode, recordId) + "/restore", body, Capability.RECORD_EDIT);
    }

    private ApiResponse<JsonNode> definitionCall(UUID domainId, HttpMethod method, String path, Object body, Capability required) {
        return call(domainId, method, path, body, required, false, Map.of());
    }

    private ApiResponse<JsonNode> recordCall(UUID domainId, HttpMethod method, String path, Object body, Capability required) {
        return call(domainId, method, path, body, required, true, Map.of());
    }

    private ApiResponse<JsonNode> recordValuesCall(UUID domainId, String objectCode, HttpMethod method, String path, Object body,
                                                   ObjectNode values) {
        DomainAccess access = authorize(domainId, Capability.RECORD_EDIT, true);
        JsonNode definition = mdm.callBusiness(HttpMethod.GET, "/" + objectCode + "/definition", access.scope(), null);
        references.validate(values, definition);
        return ApiResponses.ok(mdm.callBusiness(method, path, access.scope(), body));
    }

    private ApiResponse<JsonNode> call(UUID domainId, HttpMethod method, String path, Object body, Capability required,
                                       boolean records, Map<String, ?> query) {
        DomainAccess access = authorize(domainId, required, records);
        return ApiResponses.ok(mdm.callBusiness(method, path, access.scope(), body, query));
    }

    private DomainAccess authorize(UUID domainId, Capability required, boolean records) {
        String actorId = MdmWorkflowAccess.currentActorId();
        CatalogDomain domain = visibility.findVisibleById(domainId).filter(MdmBusinessResource::active)
            .orElseThrow(MdmBusinessResource::domainDenied);
        MdmWorkflowAccess access = MdmWorkflowAccess.forDomain(actorId, domain, visibility);
        access.require(required);
        String level = explicitLevel();
        if (records && required != Capability.READ && level == null) {
            throw new AccessDeniedException("维护主数据记录要求有效的密级授权");
        }
        return new DomainAccess(code(domain), scope(domain, actorId, access, level, records));
    }

    private Scope scope(CatalogDomain domain, String actorId, MdmWorkflowAccess access, String level, boolean records) {
        String department = records ? departments.resolveCurrentUserDept().filter(DEPARTMENT.asMatchPredicate()).orElse(null) : null;
        boolean instituteWide = records && SecurityUtils.hasCurrentUserAnyOfAuthorities(
            AuthoritiesConstants.INST_DATA_OWNER, AuthoritiesConstants.INST_LEADER);
        return new Scope(domain.getId(), actorId, access.capabilities(), level == null ? DataSecurityLevel.PUBLIC.code() : level,
            department, instituteWide);
    }

    private String explicitLevel() {
        return classification.getCurrentUserExplicitMaxLevel().map(DataSecurityLevel::parse).map(DataSecurityLevel::code).orElse(null);
    }

    private static boolean active(CatalogDomain domain) {
        return domain.getLifecycleStatus() == CatalogDomainLifecycleStatus.ACTIVE;
    }

    private static String code(CatalogDomain domain) {
        return domain.getCode() == null || domain.getCode().isBlank() ? null : domain.getCode().strip();
    }

    private static AccessDeniedException domainDenied() {
        return new AccessDeniedException("当前无权访问该主数据域");
    }

    private static String recordPath(String objectCode, UUID recordId) {
        return "/" + objectCode + "/records/" + recordId;
    }

    public enum Action {
        submit(Capability.MODEL_EDIT, Capability.RECORD_EDIT),
        approve(Capability.MODEL_REVIEW, Capability.RECORD_REVIEW),
        reject(Capability.MODEL_REVIEW, Capability.RECORD_REVIEW),
        publish(Capability.MODEL_PUBLISH, Capability.RECORD_PUBLISH);

        private final Capability model;
        private final Capability record;

        Action(Capability model, Capability record) {
            this.model = model;
            this.record = record;
        }
    }

    public record Permissions(boolean edit, boolean review, boolean publish) {}
    private record DomainAccess(String domainCode, Scope scope) {}
    record InternalRegistration(String objectCode, String domainCode, ObjectNode definition) {}
    public record BusinessDomain(UUID id, String code, String name, Permissions permissions, Permissions recordPermissions,
                                 String actorId, String maxDataLevel) {}
    public record RegisterObject(@NotBlank @Pattern(regexp = OBJECT_CODE) String objectCode, @NotNull ObjectNode definition) {}
    public record UpdateDefinition(@Positive long revision, @NotNull ObjectNode definition) {}
    public record Transition(@Positive long revision, @Size(max = 1000) String comment) {}
    public record CreateRecord(@NotNull ObjectNode values, @NotBlank @Pattern(regexp = CLASSIFICATION) String classification,
                               @NotNull UUID requestId) {}
    public record ReviseRecord(@Positive Integer baseVersion, @NotNull ObjectNode values,
                               @NotBlank @Pattern(regexp = CLASSIFICATION) String classification, @NotNull UUID requestId) {}
    public record UpdateRecord(@Positive long revision, @NotNull ObjectNode values,
                               @NotBlank @Pattern(regexp = CLASSIFICATION) String classification) {}
    public record RetireRecord(@Positive int baseVersion, @Size(max = 1000) String comment, @NotNull UUID requestId) {}
    public record RestoreRecord(@Positive int baseVersion, @Positive int targetVersion, @Size(max = 1000) String comment,
                                @NotNull UUID requestId) {}
}
