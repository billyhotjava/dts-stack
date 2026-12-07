package com.yuzhi.dts.mdm.web;

import static com.yuzhi.dts.mdm.security.ServiceTokenAuthFilter.BUSINESS_DOMAINS_PATH;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.EDIT;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.PUBLISH;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.READ;
import static com.yuzhi.dts.mdm.web.MdmBusinessAccess.REVIEW;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordDetail;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordPage;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Version;
import com.yuzhi.dts.mdm.service.MdmBusinessRecordService;
import com.yuzhi.dts.mdm.service.MdmObjectDefinitionService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(BUSINESS_DOMAINS_PATH + "/{domainCode}/objects/{objectCode}/records")
public class MdmBusinessRecordResource {

    private final MdmObjectDefinitionService definitions;
    private final MdmBusinessRecordService records;

    public MdmBusinessRecordResource(MdmObjectDefinitionService definitions, MdmBusinessRecordService records) {
        this.definitions = definitions;
        this.records = records;
    }

    @GetMapping
    public ApiEnvelope<RecordPage> list(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode,
        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
        @RequestParam(defaultValue = "") String keyword
    ) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, READ);
        String registeredDomain = definitions.recordDomain(access.scope(domainCode, objectCode));
        return ApiEnvelope.ok(records.list(registeredDomain, objectCode, access.recordActor(request, false), page, size, keyword));
    }

    @GetMapping("/{recordId}")
    public ApiEnvelope<RecordDetail> detail(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode, @PathVariable UUID recordId
    ) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, READ);
        String registeredDomain = definitions.recordDomain(access.scope(domainCode, objectCode));
        return ApiEnvelope.ok(records.detail(registeredDomain, objectCode, recordId, access.recordActor(request, false)));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiEnvelope<Version> create(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode, @RequestBody Draft draft
    ) {
        var context = writeContext(request, domainCode, objectCode, EDIT);
        return ApiEnvelope.ok(records.create(context.domain(), objectCode, draft.values(), draft.classification(), draft.requestId(), context.actor()));
    }

    @PostMapping("/{recordId}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiEnvelope<Version> revise(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode, @PathVariable UUID recordId,
        @RequestBody Revision draft
    ) {
        var context = writeContext(request, domainCode, objectCode, EDIT);
        return ApiEnvelope.ok(records.revise(
            context.domain(), objectCode, recordId, draft.baseVersion(), draft.values(), draft.classification(), draft.requestId(), context.actor()
        ));
    }

    @PutMapping("/{recordId}/versions/{version}")
    public ApiEnvelope<Version> update(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode, @PathVariable UUID recordId,
        @PathVariable int version, @RequestBody Update update
    ) {
        var context = writeContext(request, domainCode, objectCode, EDIT);
        return ApiEnvelope.ok(records.update(
            context.domain(), objectCode, recordId, version, update.revision(), update.values(), update.classification(), context.actor()
        ));
    }

    @PostMapping("/{recordId}/versions/{version}/{action:submit|approve|reject|publish}")
    public ApiEnvelope<Version> transition(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode, @PathVariable UUID recordId,
        @PathVariable int version, @PathVariable String action, @RequestBody Transition transition
    ) {
        var context = writeContext(request, domainCode, objectCode, switch (action) {
            case "submit" -> EDIT;
            case "publish" -> PUBLISH;
            default -> REVIEW;
        });
        String domain = context.domain();
        Actor actor = context.actor();
        long revision = transition.revision();
        String comment = transition.comment();
        return ApiEnvelope.ok(switch (action) {
            case "submit" -> records.submit(domain, objectCode, recordId, version, revision, comment, actor);
            case "approve" -> records.approve(domain, objectCode, recordId, version, revision, comment, actor);
            case "reject" -> records.reject(domain, objectCode, recordId, version, revision, comment, actor);
            case "publish" -> records.publish(domain, objectCode, recordId, version, revision, comment, actor);
            default -> throw new IllegalArgumentException("Invalid record action");
        });
    }

    @PostMapping("/{recordId}/retire")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiEnvelope<Version> retire(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode,
        @PathVariable UUID recordId, @RequestBody Retire command
    ) {
        var context = writeContext(request, domainCode, objectCode, EDIT);
        return ApiEnvelope.ok(records.retire(
            context.domain(), objectCode, recordId, command.baseVersion(), command.comment(), command.requestId(), context.actor()
        ));
    }

    @PostMapping("/{recordId}/restore")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiEnvelope<Version> restore(
        HttpServletRequest request, @PathVariable String domainCode, @PathVariable String objectCode,
        @PathVariable UUID recordId, @RequestBody Restore command
    ) {
        var context = writeContext(request, domainCode, objectCode, EDIT);
        return ApiEnvelope.ok(records.restore(
            context.domain(), objectCode, recordId, command.baseVersion(), command.targetVersion(), command.comment(), command.requestId(),
            context.actor()
        ));
    }

    private WriteContext writeContext(HttpServletRequest request, String domainCode, String objectCode, String requiredAction) {
        MdmBusinessAccess access = MdmBusinessAccess.require(request, requiredAction);
        Actor actor = access.recordActor(request, true);
        return new WriteContext(definitions.recordWriteDomain(access.scope(domainCode, objectCode)), actor);
    }

    private record WriteContext(String domain, Actor actor) {}
    public record Draft(JsonNode values, String classification, UUID requestId) {}
    public record Revision(Integer baseVersion, JsonNode values, String classification, UUID requestId) {}
    public record Update(long revision, JsonNode values, String classification) {}
    public record Transition(long revision, String comment) {}
    public record Retire(int baseVersion, String comment, UUID requestId) {}
    public record Restore(int baseVersion, int targetVersion, String comment, UUID requestId) {}
}
