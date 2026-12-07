package com.yuzhi.dts.platform.web.rest;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.domain.catalog.CatalogDomainLifecycleStatus;
import com.yuzhi.dts.platform.repository.catalog.CatalogDomainRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogDomainVisibilityService;
import com.yuzhi.dts.platform.service.mdm.MdmWorkflowAccess;
import com.yuzhi.dts.platform.service.mdm.MdmWorkflowAccess.Capability;
import com.yuzhi.dts.platform.service.mdm.ProjectArchiveMdmClient;
import com.yuzhi.dts.platform.service.mdm.ProjectArchiveMdmClient.Scope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/master-data/object-definitions/project-archive")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INSTITUTE_PRIVILEGED_ROLES)")
public class ProjectArchiveObjectResource {

    private static final String PROJECT_DOMAIN_CODE = "Domain_Prj";
    private static final String DOMAIN_NOT_ACCESSIBLE = "当前无权访问项目档案主数据对象";

    private final CatalogDomainRepository domains;
    private final CatalogDomainVisibilityService visibility;
    private final ProjectArchiveMdmClient mdm;

    public ProjectArchiveObjectResource(
        CatalogDomainRepository domains,
        CatalogDomainVisibilityService visibility,
        ProjectArchiveMdmClient mdm
    ) {
        this.domains = domains;
        this.visibility = visibility;
        this.mdm = mdm;
    }

    @GetMapping
    public ApiResponse<ObjectNode> catalogue() {
        return readOrChange(HttpMethod.GET, "", null, Capability.READ);
    }

    @GetMapping("/template")
    public ApiResponse<ObjectNode> template() {
        return readOrChange(HttpMethod.GET, "/template", null, Capability.EDIT);
    }

    @PostMapping("/versions")
    public ApiResponse<ObjectNode> create(@RequestBody ObjectNode definition) {
        return readOrChange(HttpMethod.POST, "/versions", definition, Capability.EDIT);
    }

    @PutMapping("/versions/{version}")
    public ApiResponse<ObjectNode> update(@PathVariable @Positive int version, @Valid @RequestBody UpdateRequest request) {
        return readOrChange(HttpMethod.PUT, "/versions/" + version, request, Capability.EDIT);
    }

    @PostMapping("/versions/{version}/submit")
    public ApiResponse<ObjectNode> submit(@PathVariable @Positive int version, @Valid @RequestBody TransitionRequest request) {
        return readOrChange(HttpMethod.POST, "/versions/" + version + "/submit", request, Capability.EDIT);
    }

    @PostMapping("/versions/{version}/approve")
    public ApiResponse<ObjectNode> approve(@PathVariable @Positive int version, @Valid @RequestBody TransitionRequest request) {
        return readOrChange(HttpMethod.POST, "/versions/" + version + "/approve", request, Capability.REVIEW);
    }

    @PostMapping("/versions/{version}/reject")
    public ApiResponse<ObjectNode> reject(@PathVariable @Positive int version, @Valid @RequestBody TransitionRequest request) {
        return readOrChange(HttpMethod.POST, "/versions/" + version + "/reject", request, Capability.REVIEW);
    }

    @PostMapping("/versions/{version}/publish")
    public ApiResponse<ObjectNode> publish(@PathVariable @Positive int version, @Valid @RequestBody TransitionRequest request) {
        return readOrChange(HttpMethod.POST, "/versions/" + version + "/publish", request, Capability.PUBLISH);
    }

    private ApiResponse<ObjectNode> readOrChange(HttpMethod method, String path, Object body, Capability required) {
        String actorId = MdmWorkflowAccess.currentActorId();
        CatalogDomain domain = projectDomain();
        MdmWorkflowAccess access = MdmWorkflowAccess.forDomain(actorId, domain, visibility);
        access.require(required);
        return ApiResponses.ok(mdm.call(method, path, new Scope(domain.getId(), actorId, access.capabilities(), null, null, false), body));
    }

    private CatalogDomain projectDomain() {
        List<UUID> matches = domains.findIdsByNormalizedCode(PROJECT_DOMAIN_CODE);
        if (matches.size() != 1) {
            throw new AccessDeniedException(DOMAIN_NOT_ACCESSIBLE);
        }
        return visibility.findVisibleById(matches.getFirst())
            .filter(visible -> visible.getLifecycleStatus() == CatalogDomainLifecycleStatus.ACTIVE)
            .filter(visible -> visible.getCode() != null && PROJECT_DOMAIN_CODE.equalsIgnoreCase(visible.getCode().strip()))
            .orElseThrow(() -> new AccessDeniedException(DOMAIN_NOT_ACCESSIBLE));

    }

    public record UpdateRequest(@Positive long revision, @NotNull ObjectNode definition) {}

    public record TransitionRequest(@Positive long revision, @Size(max = 1000) String comment) {}
}
