package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionPublicationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionPublicationRepository.ModelHead;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStageGateService.GateStatus;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Commits only definition selection facts; data release, DDL, jobs, quality and assets have their own operations. */
@Service
public class ModelDefinitionPublicationService {
    private final ModelSpecApplicationService models;
    private final ModelSpecWriteAccessPort access;
    private final ModelSpecDomainWriteAccessPort domains;
    private final ModelDefinitionPublicationRepository events;
    private final ModelSpecStageGateService rules;
    private final ModelDefinitionReferenceValidator references;
    private final AuditService audit;

    public ModelDefinitionPublicationService(ModelSpecApplicationService models, ModelSpecWriteAccessPort access,
        ModelSpecDomainWriteAccessPort domains, ModelDefinitionPublicationRepository events,
        ModelSpecStageGateService rules, ModelDefinitionReferenceValidator references, AuditService audit) {
        this.models=models;this.access=access;this.domains=domains;this.events=events;
        this.rules=rules;this.references=references;this.audit=audit;
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Fact read(String tenant, UUID modelId) {
        return fact(tenant, models.get(tenant, modelId));
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public PublicationPage publications(String tenant, UUID modelId, UUID beforePublicationId, int limit) {
        if (limit<1 || limit>100) throw invalid();
        ModelSpecView current=models.get(tenant,modelId);
        Long before=beforePublicationId==null ? null : publication(tenant,modelId,beforePublicationId).order();
        var found=events.listPublished(tenant,modelId,before,limit+1);
        var page=found.size()>limit ? found.subList(0,limit) : found;
        var references=page.stream().map(row -> new ModelRevisionRef(modelId,row.publication().revision())).distinct().toList();
        var visible=models.revisionsForRelationshipGraph(tenant,references,100).stream()
            .collect(java.util.stream.Collectors.toMap(ModelSpecView::revision,java.util.function.Function.identity()));
        ModelingUser actor=ModelingIdentity.current();
        boolean canEdit=isPublisher(actor) && access.canEdit(tenant,modelId,actor.id()) &&
            current.domainId()!=null && domains.canMaintain(current.domainId());
        var content=new java.util.ArrayList<PublicationVersion>();
        for (var row:page) {
            Event event=row.publication();
            ModelSpecView pinned=visible.get(event.revision());
            if (pinned==null) continue; // Existing batch reader hides snapshots outside historical domain visibility.
            if (!Objects.equals(pinned.checksum(),event.checksum())) {
                throw conflict("MODEL_DEFINITION_SNAPSHOT_CONFLICT","发布引用与设计快照不一致，请核对版本事实");
            }
            boolean withdrawn=row.withdrawalId()!=null;
            content.add(new PublicationVersion(
                new Publication(event.id(),event.modelRef(),event.actorId(),event.comment(),event.createdAt()),
                withdrawn,row.withdrawnAt(),canEdit && !withdrawn && pinned.domainId()!=null && domains.canMaintain(pinned.domainId())));
        }
        UUID next=found.size()>limit ? page.getLast().publication().id() : null;
        return new PublicationPage(modelId,java.util.List.copyOf(content),next,Instant.now());
    }

    @Transactional(timeout = 30)
    public CommandResult publish(String tenant, UUID modelId, PublishCommand command) {
        if (command == null || command.revision() < 1 || command.checksum() == null ||
            !command.checksum().matches("[a-f0-9]{64}")) throw invalid();
        String key=key(command.idempotencyKey()), comment=comment(command.comment());
        ModelingUser actor=requirePublisher();
        access.requireEdit(tenant,modelId,actor.id());
        ModelHead locked=events.lockModel(tenant,modelId).orElseThrow(ModelDefinitionPublicationService::missing);
        ModelSpecView model=models.get(tenant,modelId);
        requireDomain(model);
        String requestHash=hash(Action.PUBLISH,actor.id(),modelId,command.revision(),command.checksum(),
            null,command.expectedEventId(),comment);
        Event replay=events.findCommand(tenant,modelId,Action.PUBLISH,key).orElse(null);
        if (replay != null) return replay(tenant,model,replay,requestHash);
        if (locked.revision()!=command.revision() || !Objects.equals(locked.checksum(),command.checksum()) ||
            model.revision()!=locked.revision() || !Objects.equals(model.checksum(),locked.checksum())) {
            throw conflict("MODEL_DEFINITION_REVISION_CONFLICT","已保存的设计已变化，请刷新后核对指定修订");
        }
        if (model.status()==ModelStatus.ARCHIVED || !"DRAFT".equals(locked.status()) && !"PUBLISHED".equals(locked.status())) {
            throw conflict("MODEL_DEFINITION_STATUS_INVALID","当前模型不可发布定义");
        }
        Event previous=events.latest(tenant,modelId).orElse(null);
        requireExpectedEvent(previous,command.expectedEventId());
        if (previous != null && previous.headAfterId()!=null) {
            Event selected=publication(tenant,modelId,previous.headAfterId());
            if (selected.revision()==model.revision() && Objects.equals(selected.checksum(),model.checksum())) {
                throw conflict("MODEL_DEFINITION_ALREADY_PUBLISHED","该设计已有生效的发布引用，请使用现有引用");
            }
        }
        var decision=rules.evaluateDefinitionRules(tenant,model);
        if (decision.status()!=GateStatus.READY || decision.revision()!=model.revision() ||
            !Objects.equals(decision.checksum(),model.checksum())) {
            throw new ModelSpecException("MODEL_DEFINITION_RULES_BLOCKED","定义规则尚未通过，请核对字段、关系与标准",
                ModelSpecException.Kind.UNPROCESSABLE,Map.of("rules",decision));
        }
        var inputs=references.requireValid(tenant,model);
        UUID eventId=UUID.randomUUID();
        Event committed=events.append(new Event(0,eventId,tenant,modelId,model.revision(),model.checksum(),Action.PUBLISH,
            eventId,eventId,key,requestHash,actor.id(),comment,Instant.now()));
        events.appendInputs(committed,inputs);
        audit(committed);
        return new CommandResult(receipt(committed),fact(tenant,model),false);
    }

    @Transactional(timeout = 30)
    public CommandResult withdraw(String tenant, UUID modelId, UUID publicationId, WithdrawCommand command) {
        if (publicationId==null || command==null) throw invalid();
        String key=key(command.idempotencyKey()), comment=comment(command.comment());
        ModelingUser actor=requirePublisher();
        access.requireRetirement(tenant,java.util.List.of(modelId),actor.id());
        events.lockModel(tenant,modelId).orElseThrow(ModelDefinitionPublicationService::missing);
        ModelSpecView current=models.get(tenant,modelId);
        requireDomain(current);
        Event publication=publication(tenant,modelId,publicationId);
        ModelSpecView pinned=authorizedPublicationModel(tenant,publication);
        requireDomain(pinned);
        String requestHash=hash(Action.WITHDRAW,actor.id(),modelId,publication.revision(),publication.checksum(),
            publicationId,command.expectedEventId(),comment);
        Event replay=events.findCommand(tenant,modelId,Action.WITHDRAW,key).orElse(null);
        if (replay!=null) return replay(tenant,current,replay,requestHash);
        Event previous=events.latest(tenant,modelId).orElse(null);
        requireExpectedEvent(previous,command.expectedEventId());
        if (events.withdrawn(tenant,modelId,publicationId)) {
            throw conflict("MODEL_DEFINITION_ALREADY_WITHDRAWN","该发布引用已经撤回");
        }
        UUID selected=previous==null ? null : previous.headAfterId();
        UUID headAfter=Objects.equals(selected,publicationId) ? null : selected;
        Event committed=events.append(new Event(0,UUID.randomUUID(),tenant,modelId,publication.revision(),publication.checksum(),
            Action.WITHDRAW,publicationId,headAfter,key,requestHash,actor.id(),comment,Instant.now()));
        audit(committed);
        return new CommandResult(receipt(committed),fact(tenant,current),false);
    }

    private CommandResult replay(String tenant, ModelSpecView current, Event original, String requestHash) {
        if (!Objects.equals(original.requestHash(),requestHash)) {
            throw conflict("MODEL_DEFINITION_IDEMPOTENCY_CONFLICT","该幂等键已用于其他定义操作内容");
        }
        requireDomain(authorizedPublicationModel(tenant,original));
        return new CommandResult(receipt(original),fact(tenant,current),true);
    }

    private Fact fact(String tenant, ModelSpecView current) {
        Event last=events.latest(tenant,current.id()).orElse(null);
        Publication selected=null;
        ModelSpecView published=null;
        if (last!=null && last.headAfterId()!=null) {
            Event event=publication(tenant,current.id(),last.headAfterId());
            published=authorizedPublicationModel(tenant,event);
            if (events.withdrawn(tenant,current.id(),event.id())) {
                throw new IllegalStateException("Definition selection refers to a withdrawn publication");
            }
            selected=new Publication(event.id(),event.modelRef(),event.actorId(),event.comment(),event.createdAt());
        }
        ModelingUser actor=ModelingIdentity.current();
        boolean canEdit=isPublisher(actor) && access.canEdit(tenant,current.id(),actor.id());
        boolean currentDomain=canEdit && current.domainId()!=null && domains.canMaintain(current.domainId());
        boolean canonical=current.contractVersion()==ModelSpecContract.CONTRACT_VERSION &&
            current.compatibilityMode()==ModelSpecContract.CompatibilityMode.CANONICAL;
        boolean samePublished=selected!=null && selected.model().revision()==current.revision() &&
            Objects.equals(selected.model().checksum(),current.checksum());
        return new Fact(1,"MODELING_DEFINITION",current.id(),
            selected!=null ? State.PUBLISHED : last==null ? State.UNPUBLISHED : State.WITHDRAWN,
            new ModelRef(current.id(),current.revision(),current.checksum()),last==null ? null : last.id(),selected,
            currentDomain && canonical && current.status()!=ModelStatus.ARCHIVED && !samePublished,
            currentDomain && selected!=null && published.domainId()!=null && domains.canMaintain(published.domainId()),Instant.now());
    }

    private ModelSpecView authorizedPublicationModel(String tenant, Event event) {
        ModelSpecView view=models.revision(tenant,new ModelRevisionRef(event.modelSpecId(),event.revision()));
        if (!Objects.equals(view.checksum(),event.checksum())) {
            throw conflict("MODEL_DEFINITION_SNAPSHOT_CONFLICT","发布引用与设计快照不一致，请核对版本事实");
        }
        return view;
    }

    private Event publication(String tenant, UUID modelId, UUID publicationId) {
        return events.findPublication(tenant,modelId,publicationId).orElseThrow(ModelDefinitionPublicationService::missing);
    }

    private void requireDomain(ModelSpecView model) {
        if (model.domainId()==null || !domains.canMaintain(model.domainId())) {
            throw new ModelSpecException("MODEL_DEFINITION_DOMAIN_FORBIDDEN","没有维护该定义所属数据域的权限",ModelSpecException.Kind.FORBIDDEN);
        }
    }

    private void audit(Event event) {
        Map<String,Object> payload=new LinkedHashMap<>();
        payload.put("scope","MODEL_DEFINITION");payload.put("tenantId",event.tenantId());
        payload.put("actor",event.actorId());payload.put("eventId",event.id());payload.put("publicationId",event.publicationId());
        payload.put("revision",event.revision());payload.put("checksum",event.checksum());
        payload.put("headAfterId",event.headAfterId());
        audit.auditActionStrict(event.action()==Action.PUBLISH ? "MODELING_DEFINITION_PUBLISH" : "MODELING_DEFINITION_WITHDRAW",
            AuditStage.SUCCESS,event.modelSpecId().toString(),payload);
    }

    private static CommandReceipt receipt(Event event) {
        return new CommandReceipt(event.id(),event.action(),event.publicationId(),event.modelRef(),
            event.headAfterId(),event.actorId(),event.comment(),event.createdAt());
    }

    private static void requireExpectedEvent(Event previous, UUID expected) {
        if (!Objects.equals(previous==null ? null : previous.id(),expected)) {
            throw conflict("MODEL_DEFINITION_EVENT_CONFLICT","定义发布事实已变化，请刷新后重新核对操作");
        }
    }

    private static ModelingUser requirePublisher() {
        ModelingUser actor=ModelingIdentity.current();
        if (!isPublisher(actor)) throw new ModelSpecException("MODEL_DEFINITION_RELEASE_DUTY_REQUIRED",
            "当前用户没有模型定义发布职责",ModelSpecException.Kind.FORBIDDEN);
        return actor;
    }

    private static boolean isPublisher(ModelingUser actor) {
        return Boolean.TRUE.equals(actor.enabled()) && actor.roles()!=null &&
            Arrays.stream(AuthoritiesConstants.MODEL_RELEASE_DUTIES).anyMatch(actor.roles()::contains);
    }

    private static String key(String value) {
        if (value==null || value.isBlank() || value.trim().length()>128 || value.indexOf(0)>=0) throw invalid();
        return value.trim();
    }

    private static String comment(String value) {
        if (value==null) return "";
        if (value.length()>2000 || value.indexOf(0)>=0) throw invalid();
        return value.trim();
    }

    private static String hash(Action action,String actor,UUID modelId,int revision,String checksum,UUID publication,
        UUID expected,String comment) {
        String canonical=String.join("\u0000",action.name(),actor,modelId.toString(),Integer.toString(revision),checksum,
            publication==null ? "" : publication.toString(),expected==null ? "" : expected.toString(),comment);
        return DigestUtils.sha256Hex(canonical.getBytes(StandardCharsets.UTF_8));
    }

    private static ModelSpecException invalid() {
        return new ModelSpecException("MODEL_DEFINITION_COMMAND_INVALID","定义操作参数无效，请核对修订、校验值、幂等键和说明长度",ModelSpecException.Kind.BAD_REQUEST);
    }
    private static ModelSpecException missing() {
        return new ModelSpecException("MODEL_DEFINITION_PUBLICATION_NOT_FOUND","定义发布引用不存在或不可读取",ModelSpecException.Kind.NOT_FOUND);
    }
    private static ModelSpecException conflict(String code,String message) {
        return new ModelSpecException(code,message,ModelSpecException.Kind.CONFLICT);
    }
}
