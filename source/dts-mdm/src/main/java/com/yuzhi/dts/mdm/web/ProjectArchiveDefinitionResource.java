package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.PROJECT_ARCHIVE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.PROJECT_DOMAIN;
import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.CALLER_SERVICE_ATTR;
import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.PROJECT_DEFINITION_PATH;

import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Catalog;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version;
import com.yuzhi.dts.mdm.service.MdmApiException;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService.Scope;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(PROJECT_DEFINITION_PATH)
public class ProjectArchiveDefinitionResource {

    private static final String READ = "READ";
    private static final String EDIT = "EDIT";
    private static final String REVIEW = "REVIEW";
    private static final String PUBLISH = "PUBLISH";
    private static final Set<String> PROJECT_SCOPES = Set.of(READ, EDIT, REVIEW, PUBLISH);
    private static final Pattern ACTOR_ID = Pattern.compile("[A-Za-z0-9._:@-]{1,128}");

    private final MdmObjectDefinitionService definitions;

    public ProjectArchiveDefinitionResource(MdmObjectDefinitionService definitions) {
        this.definitions = definitions;
    }

    @GetMapping
    public ApiEnvelope<ProjectCatalog> list(HttpServletRequest request) {
        Actor actor = requireActor(request, READ);
        Permissions permissions = new Permissions(actor.scopes().contains(EDIT), actor.scopes().contains(REVIEW), actor.scopes().contains(PUBLISH));
        Catalog catalog = definitions.catalog(projectScope(request), permissions.edit() || permissions.review() || permissions.publish());
        return ApiEnvelope.ok(
            new ProjectCatalog(catalog.objectCode(), catalog.domainCode(), catalog.currentVersion(), catalog.versions(), permissions, actor.id())
        );
    }

    @GetMapping("/template")
    public ApiEnvelope<Definition> template(HttpServletRequest request) {
        requireActor(request, EDIT);
        return ApiEnvelope.ok(definitions.template());
    }

    @PostMapping("/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiEnvelope<Version> create(HttpServletRequest request, @RequestBody Definition definition) {
        Actor actor = requireActor(request, EDIT);
        return ApiEnvelope.ok(definitions.create(projectScope(request), definition, actor.id()));
    }

    @PutMapping("/versions/{version}")
    public ApiEnvelope<Version> update(HttpServletRequest request, @PathVariable int version, @RequestBody DraftUpdate update) {
        Actor actor = requireActor(request, EDIT);
        return ApiEnvelope.ok(definitions.update(projectScope(request), version, update.revision(), update.definition(), actor.id()));
    }

    @PostMapping("/versions/{version}/submit")
    public ApiEnvelope<Version> submit(HttpServletRequest request, @PathVariable int version, @RequestBody Transition transition) {
        Actor actor = requireActor(request, EDIT);
        return ApiEnvelope.ok(definitions.submit(projectScope(request), version, transition.revision(), transition.comment(), actor.id()));
    }

    @PostMapping("/versions/{version}/approve")
    public ApiEnvelope<Version> approve(HttpServletRequest request, @PathVariable int version, @RequestBody Transition transition) {
        Actor actor = requireActor(request, REVIEW);
        return ApiEnvelope.ok(definitions.approve(projectScope(request), version, transition.revision(), transition.comment(), actor.id()));
    }

    @PostMapping("/versions/{version}/reject")
    public ApiEnvelope<Version> reject(HttpServletRequest request, @PathVariable int version, @RequestBody Transition transition) {
        Actor actor = requireActor(request, REVIEW);
        return ApiEnvelope.ok(definitions.reject(projectScope(request), version, transition.revision(), transition.comment(), actor.id()));
    }

    @PostMapping("/versions/{version}/publish")
    public ApiEnvelope<Version> publish(HttpServletRequest request, @PathVariable int version, @RequestBody Transition transition) {
        Actor actor = requireActor(request, PUBLISH);
        return ApiEnvelope.ok(definitions.publish(projectScope(request), version, transition.revision(), transition.comment(), actor.id()));
    }

    private static Scope projectScope(HttpServletRequest request) {
        String domainId = request.getHeader(MdmBusinessAccess.DOMAIN_HEADER);
        return new Scope(domainId == null ? null : UUID.fromString(domainId), PROJECT_DOMAIN, PROJECT_ARCHIVE);
    }

    private static Actor requireActor(HttpServletRequest request, String requiredScope) {
        String service = (String) request.getAttribute(CALLER_SERVICE_ATTR);
        String id = request.getHeader("X-DTS-MDM-Actor");
        String access = request.getHeader("X-DTS-MDM-Access");
        if (!"dts-platform".equalsIgnoreCase(service) || id == null || !ACTOR_ID.matcher(id).matches() || access == null || access.length() > 24) {
            throw new MdmApiException(403, "MDM_OBJECT_FORBIDDEN", "缺少项目档案操作身份或授权");
        }
        List<String> scopes = List.of(access.split(",", -1));
        if (!PROJECT_SCOPES.containsAll(scopes) || !scopes.contains(READ) || !scopes.contains(requiredScope)) {
            throw new MdmApiException(403, "MDM_OBJECT_FORBIDDEN", "无权执行此项目档案操作");
        }
        return new Actor(id, scopes);
    }

    private record Actor(String id, List<String> scopes) {}

    public record DraftUpdate(long revision, Definition definition) {}

    public record Transition(long revision, String comment) {}

    public record Permissions(boolean edit, boolean review, boolean publish) {}

    public record ProjectCatalog(
        String objectCode,
        String domainCode,
        Integer currentVersion,
        List<Version> versions,
        Permissions permissions,
        String actorId
    ) {}
}
