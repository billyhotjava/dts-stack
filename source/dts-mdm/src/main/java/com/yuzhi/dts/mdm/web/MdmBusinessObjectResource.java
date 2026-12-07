package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.PROJECT_ARCHIVE;
import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.BUSINESS_DOMAINS_PATH;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.EDIT;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.PUBLISH;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.READ;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.REVIEW;

import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Catalog;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.ObjectSummary;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import com.yuzhi.dts.mdm.service.MdmObjectTemplates;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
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
@RequestMapping(BUSINESS_DOMAINS_PATH + "/{domainCode}/objects")
public class MdmBusinessObjectResource {

    private final MdmObjectDefinitionService definitions;

    public MdmBusinessObjectResource(MdmObjectDefinitionService definitions) {
        this.definitions = definitions;
    }

    @GetMapping
    public ApiEnvelope<List<ObjectSummary>> list(HttpServletRequest request, @PathVariable String domainCode) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, READ);
        var scope = access.scope(domainCode, null);
        return ApiEnvelope.ok(definitions.list(scope.domainId(), scope.domainCode(), access.canManage()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiEnvelope<Version> register(HttpServletRequest request, @PathVariable String domainCode, @RequestBody Registration registration) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, EDIT);
        return ApiEnvelope.ok(definitions.register(access.scope(domainCode, registration.objectCode()), registration.definition(), access.actorId()));
    }

    @GetMapping("/templates")
    public ApiEnvelope<List<MdmObjectTemplates.Template>> templates(HttpServletRequest request, @PathVariable String domainCode) {
        var scope = MdmBusinessAccess.require(request, EDIT).scope(domainCode, PROJECT_ARCHIVE);
        var templates = new ArrayList<>(MdmObjectTemplates.businessTemplates());
        if (definitions.containsProjectArchive(scope.domainId(), scope.domainCode())) {
            Definition definition = definitions.template();
            templates.addFirst(new MdmObjectTemplates.Template(PROJECT_ARCHIVE, definition.name(), definition));
        }
        return ApiEnvelope.ok(templates);
    }

    @GetMapping("/{objectCode}/definition")
    public ApiEnvelope<CatalogView> definition(HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, READ);
        Catalog catalog = definitions.catalog(access.scope(domainCode, objectCode), access.canManage());
        return ApiEnvelope.ok(new CatalogView(
            catalog.objectCode(), catalog.domainCode(), catalog.currentVersion(), catalog.versions(),
            new Permissions(access.can(EDIT), access.can(REVIEW), access.can(PUBLISH)), access.actorId()
        ));
    }

    @PostMapping("/{objectCode}/definition/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiEnvelope<Version> create(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode, @RequestBody Definition definition
    ) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, EDIT);
        return ApiEnvelope.ok(definitions.create(access.scope(domainCode, objectCode), definition, access.actorId()));
    }

    @PutMapping("/{objectCode}/definition/versions/{version}")
    public ApiEnvelope<Version> update(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode, @PathVariable int version,
        @RequestBody DefinitionUpdate update
    ) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, EDIT);
        return ApiEnvelope.ok(definitions.update(access.scope(domainCode, objectCode), version, update.revision(), update.definition(), access.actorId()));
    }

    @PostMapping("/{objectCode}/definition/versions/{version}/{action:submit|approve|reject|publish}")
    public ApiEnvelope<Version> transition(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode, @PathVariable int version,
        @PathVariable String action, @RequestBody Transition transition
    ) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, switch (action) {
            case "submit" -> EDIT;
            case "publish" -> PUBLISH;
            default -> REVIEW;
        });
        var scope = access.scope(domainCode, objectCode);
        long revision = transition.revision();
        String comment = transition.comment();
        String actor = access.actorId();
        return ApiEnvelope.ok(switch (action) {
            case "submit" -> definitions.submit(scope, version, revision, comment, actor);
            case "approve" -> definitions.approve(scope, version, revision, comment, actor);
            case "reject" -> definitions.reject(scope, version, revision, comment, actor);
            case "publish" -> definitions.publish(scope, version, revision, comment, actor);
            default -> throw new IllegalArgumentException("Invalid definition action");
        });
    }

    public record Registration(String objectCode, Definition definition) {}
    public record DefinitionUpdate(long revision, Definition definition) {}
    public record Transition(long revision, String comment) {}
    public record Permissions(boolean edit, boolean review, boolean publish) {}
    public record CatalogView(
        String objectCode, String domainCode, Integer currentVersion, List<Version> versions, Permissions permissions, String actorId
    ) {}
}
