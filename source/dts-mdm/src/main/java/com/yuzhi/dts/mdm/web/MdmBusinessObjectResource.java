package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.BUSINESS_DOMAINS_PATH;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.MODEL_EDIT;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.MODEL_PUBLISH;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.MODEL_REVIEW;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.READ;

import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Catalog;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.ObjectSummary;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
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
@RequestMapping(BUSINESS_DOMAINS_PATH + "/{domainId}/objects")
public class MdmBusinessObjectResource {

    private final MdmObjectDefinitionService definitions;

    public MdmBusinessObjectResource(MdmObjectDefinitionService definitions) {
        this.definitions = definitions;
    }

    @GetMapping
    public ApiEnvelope<List<ObjectSummary>> list(HttpServletRequest request, @PathVariable UUID domainId) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, domainId, READ);
        return ApiEnvelope.ok(definitions.list(access.domainId(), access.canManageModels()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiEnvelope<Version> register(HttpServletRequest request, @PathVariable UUID domainId, @RequestBody Registration registration) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, domainId, MODEL_EDIT);
        return ApiEnvelope.ok(definitions.register(
            access.scope(registration.objectCode()), registration.domainCode(), registration.definition(), access.actorId()
        ));
    }

    @GetMapping("/{objectCode}/definition")
    public ApiEnvelope<CatalogView> definition(HttpServletRequest request, @PathVariable UUID domainId, @PathVariable String objectCode) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, domainId, READ);
        Catalog catalog = definitions.catalog(access.scope(objectCode), access.canManageModels());
        return ApiEnvelope.ok(new CatalogView(
            catalog.objectCode(), catalog.domainCode(), catalog.currentVersion(), catalog.versions(),
            new Permissions(access.can(MODEL_EDIT), access.can(MODEL_REVIEW), access.can(MODEL_PUBLISH)), access.actorId()
        ));
    }

    @PostMapping("/{objectCode}/definition/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiEnvelope<Version> create(
        HttpServletRequest request, @PathVariable UUID domainId, @PathVariable String objectCode, @RequestBody Definition definition
    ) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, domainId, MODEL_EDIT);
        return ApiEnvelope.ok(definitions.create(access.scope(objectCode), definition, access.actorId()));
    }

    @PutMapping("/{objectCode}/definition/versions/{version}")
    public ApiEnvelope<Version> update(
        HttpServletRequest request, @PathVariable UUID domainId, @PathVariable String objectCode, @PathVariable int version,
        @RequestBody DefinitionUpdate update
    ) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, domainId, MODEL_EDIT);
        return ApiEnvelope.ok(definitions.update(access.scope(objectCode), version, update.revision(), update.definition(), access.actorId()));
    }

    @PostMapping("/{objectCode}/definition/versions/{version}/{action:submit|approve|reject|publish}")
    public ApiEnvelope<Version> transition(
        HttpServletRequest request, @PathVariable UUID domainId, @PathVariable String objectCode, @PathVariable int version,
        @PathVariable String action, @RequestBody Transition transition
    ) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, domainId, switch (action) {
            case "submit" -> MODEL_EDIT;
            case "publish" -> MODEL_PUBLISH;
            default -> MODEL_REVIEW;
        });
        var scope = access.scope(objectCode);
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

    public record Registration(String objectCode, String domainCode, Definition definition) {}
    public record DefinitionUpdate(long revision, Definition definition) {}
    public record Transition(long revision, String comment) {}
    public record Permissions(boolean edit, boolean review, boolean publish) {}
    public record CatalogView(
        String objectCode, String domainCode, Integer currentVersion, List<Version> versions, Permissions permissions, String actorId
    ) {}
}
