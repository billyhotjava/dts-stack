package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.APPROVED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.DRAFT;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.IN_REVIEW;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.PUBLISHED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.REJECTED;

import com.fasterxml.jackson.databind.node.TextNode;
import com.yuzhi.dts.mdm.domain.MdmApproval.Decision;
import com.yuzhi.dts.mdm.domain.MdmApproval.Provider;
import com.yuzhi.dts.mdm.domain.MdmApproval.Subject;
import com.yuzhi.dts.mdm.domain.MdmApproval.Ticket;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Catalog;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.ObjectSummary;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version;
import com.yuzhi.dts.mdm.repository.MdmObjectDefinitionRepository;
import com.yuzhi.dts.mdm.repository.MdmObjectDefinitionRepository.ObjectIdentity;
import com.yuzhi.dts.mdm.repository.MdmObjectDefinitionRepository.StoredVersion;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MdmObjectDefinitionService {

    private static final Pattern OBJECT_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final Set<String> DIRECTORY_OBJECT_CODES = Set.of(
        "ORG", "ORGANIZATION", "ORGANIZATIONS", "DEPT", "DEPARTMENT", "DEPARTMENTS", "PERSON", "PERSONS",
        "PERSONNEL", "EMPLOYEE", "EMPLOYEES", "USER", "USERS", "MDM_ORGANIZATION", "MDM_DEPARTMENT", "MDM_DEPT",
        "MDM_PERSON", "MDM_PERSONNEL", "MDM_EMPLOYEE", "MDM_USER"
    );

    private final MdmObjectDefinitionRepository repository;
    private final MdmApprovalTickets tickets;

    public MdmObjectDefinitionService(MdmObjectDefinitionRepository repository, MdmApprovalTickets tickets) {
        this.repository = repository;
        this.tickets = tickets;
    }

    static boolean isDirectoryCode(String objectCode) {
        return DIRECTORY_OBJECT_CODES.contains(objectCode);
    }

    @Transactional(readOnly = true)
    public List<ObjectSummary> list(UUID domainId, boolean includeUnpublished) {
        return repository.summaries(domainId, includeUnpublished);
    }

    @Transactional
    public Version register(Scope scope, String domainCode, Definition definition, String actorId) {
        requireActor(actorId);
        String objectCode = scope.objectCode();
        if (scope.domainId() == null || objectCode == null || !OBJECT_CODE.matcher(objectCode).matches()) {
            throw MdmApiException.badRequest("MDM_OBJECT_INVALID_DEFINITION", "对象编码须以大写字母开头，最多 64 个大写字母、数字或下划线");
        }
        if (isDirectoryCode(objectCode)) {
            throw MdmApiException.badRequest("MDM_OBJECT_INVALID_DEFINITION", "人员及部门主数据由 dts-admin 管理");
        }
        Definition validated = ObjectDefinitionValidator.validate(definition);
        if (!repository.register(objectCode, ObjectDefinitionValidator.optionalText(domainCode, 64, "数据域编码"), scope.domainId())) {
            throw MdmApiException.conflict("MDM_OBJECT_CODE_CONFLICT", "业务对象编码已存在");
        }
        return repository.insert(objectCode, null, validated, actorId);
    }

    @Transactional(readOnly = true)
    public Catalog catalog(Scope scope, boolean includeUnpublished) {
        ObjectIdentity identity = requireScope(scope);
        List<Version> versions = repository.versions(scope.objectCode(), includeUnpublished);
        Integer current = versions.stream().filter(version -> version.status() == PUBLISHED).map(Version::version).findFirst().orElse(null);
        if (!includeUnpublished) {
            versions = versions.stream().map(Version::forPublishedView).toList();
        }
        return new Catalog(scope.objectCode(), identity.domainCode(), current, versions);
    }

    @Transactional(readOnly = true)
    public UUID recordDomain(Scope scope) {
        requireScope(scope);
        return scope.domainId();
    }

    @Transactional
    public UUID recordWriteDomain(Scope scope) {
        lockScope(scope);
        return scope.domainId();
    }

    @Transactional
    public Version create(Scope scope, Definition definition, String actorId) {
        requireActor(actorId);
        lockScope(scope);
        Definition validated = ObjectDefinitionValidator.validate(definition);
        Optional<Version> published = repository.published(scope.objectCode());
        published.ifPresent(current -> ObjectDefinitionValidator.requireCompatible(current.definition(), validated));
        return repository.insert(scope.objectCode(), published.map(Version::version).orElse(null), validated, actorId);
    }

    @Transactional
    public Version update(Scope scope, int version, long revision, Definition definition, String actorId) {
        requireActor(actorId);
        StoredVersion stored = lockVersion(scope, version, revision);
        requireState(stored.version(), DRAFT);
        requireAuthor(stored.version(), actorId);
        Definition validated = ObjectDefinitionValidator.validate(definition);
        Optional<Version> published = repository.published(scope.objectCode());
        requireCurrentBase(stored, published);
        published.ifPresent(current -> ObjectDefinitionValidator.requireCompatible(current.definition(), validated));
        return repository.updateDraft(scope.objectCode(), stored.version(), validated);
    }

    @Transactional
    public Version submit(Scope scope, int version, long revision, String comment, String actorId) {
        requireActor(actorId);
        String note = ObjectDefinitionValidator.optionalText(comment, 1000, "提交说明");
        StoredVersion stored = lockVersion(scope, version, revision);
        requireState(stored.version(), DRAFT);
        requireAuthor(stored.version(), actorId);
        ObjectDefinitionValidator.validate(stored.version().definition());
        requireCurrentBase(stored, repository.published(scope.objectCode()));
        Version submitted = repository.submit(scope.objectCode(), stored.version(), note);
        if (tickets.open(subject(scope, submitted.version()), submitted.revision(), actorId)) {
            return repository.review(scope.objectCode(), submitted, APPROVED, MdmApprovalTickets.SYSTEM, MdmApprovalTickets.AUTO_REASON);
        }
        return submitted;
    }

    @Transactional
    public Version approve(Scope scope, int version, long revision, String comment, String actorId) {
        return review(scope, version, revision, comment, actorId, APPROVED, Provider.BUILTIN, null);
    }

    @Transactional
    public Version reject(Scope scope, int version, long revision, String comment, String actorId) {
        return review(scope, version, revision, comment, actorId, REJECTED, Provider.BUILTIN, null);
    }

    /** Applies a decision delivered by the external approval system to the version its ticket was opened for. */
    @Transactional(propagation = Propagation.MANDATORY)
    Version decideExternally(Ticket ticket, Decision decision, String approverId, String comment, String externalRef) {
        return review(
            new Scope(ticket.domainId(), ticket.objectCode()), ticket.version(), ticket.submittedRevision(), comment, approverId,
            decision == Decision.APPROVE ? APPROVED : REJECTED, Provider.EXTERNAL, externalRef
        );
    }

    @Transactional
    public Version publish(Scope scope, int version, long revision, String comment, String actorId) {
        requireActor(actorId);
        String note = ObjectDefinitionValidator.optionalText(comment, 1000, "发布说明");
        StoredVersion stored = lockVersion(scope, version, revision);
        requireState(stored.version(), APPROVED);
        Definition validated = ObjectDefinitionValidator.validate(stored.version().definition());
        Optional<Version> published = repository.published(scope.objectCode());
        requireCurrentBase(stored, published);
        published.ifPresent(current -> {
            ObjectDefinitionValidator.requireCompatible(current.definition(), validated);
            if (current.definition().ownerDepartmentField() == null) {
                requireOwnerBindingCompatibleWithRecords(scope.objectCode(), validated);
            }
            repository.supersede(scope.objectCode(), current);
        });
        return repository.publish(scope.objectCode(), stored.version(), actorId, note);
    }

    private void requireOwnerBindingCompatibleWithRecords(String objectCode, Definition definition) {
        String fieldCode = definition.ownerDepartmentField();
        if (repository.hasConflictingOwnerValues(objectCode, fieldCode)) {
            throw new MdmApiException(409, "MDM_OBJECT_INCOMPATIBLE_DEFINITION", "所选字段与存量记录的归口部门不一致", fieldCode);
        }
        var field = definition.fields().stream().filter(candidate -> candidate.code().equals(fieldCode)).findFirst().orElseThrow();
        for (String department : repository.recordOwnerDepartments(objectCode)) {
            try {
                BusinessRecordValues.normalize(field, TextNode.valueOf(department));
            } catch (MdmApiException cause) {
                var failure = new MdmApiException(409, "MDM_OBJECT_INCOMPATIBLE_DEFINITION", "归口部门字段的限制不适用于存量记录", fieldCode);
                failure.initCause(cause);
                throw failure;
            }
        }
    }

    private Version review(
        Scope scope, int version, long revision, String comment, String actorId, Status status, Provider channel, String externalRef
    ) {
        requireActor(actorId);
        String note = ObjectDefinitionValidator.optionalText(comment, 1000, "审核意见");
        if (status == REJECTED && note == null) {
            throw MdmApiException.badRequest("MDM_OBJECT_INVALID_DEFINITION", "请填写驳回原因");
        }
        StoredVersion stored = lockVersion(scope, version, revision);
        Version current = stored.version();
        requireState(current, IN_REVIEW);
        if (current.authorId().equals(actorId)) {
            throw new MdmApiException(403, "MDM_OBJECT_SELF_REVIEW", "对象定义需由其他有权人员审核");
        }
        if (status == APPROVED) {
            requireCurrentBase(stored, repository.published(scope.objectCode()));
        }
        Ticket ticket = tickets.requireChannel(subject(scope, current.version()), channel);
        Version reviewed = repository.review(scope.objectCode(), current, status, actorId, note);
        tickets.close(ticket, status == APPROVED ? Decision.APPROVE : Decision.REJECT, actorId, note, externalRef);
        return reviewed;
    }

    private static Subject subject(Scope scope, int version) {
        return Subject.definition(scope.domainId(), scope.objectCode(), version);
    }

    private ObjectIdentity requireScope(Scope scope) {
        return repository.identity(scope.domainId(), scope.objectCode())
            .orElseThrow(MdmObjectDefinitionService::objectNotFound);
    }

    private void lockScope(Scope scope) {
        if (!repository.lockObject(scope.domainId(), scope.objectCode())) {
            throw objectNotFound();
        }
    }

    private static MdmApiException objectNotFound() {
        return MdmApiException.notFound("MDM_OBJECT_NOT_FOUND", "该数据域没有此主数据对象");
    }

    private StoredVersion lockVersion(Scope scope, int version, long revision) {
        lockScope(scope);
        StoredVersion stored = repository
            .findVersion(scope.objectCode(), version)
            .orElseThrow(() -> MdmApiException.notFound("MDM_OBJECT_VERSION_NOT_FOUND", "找不到该对象定义版本"));
        if (stored.version().revision() != revision) {
            throw MdmApiException.conflict("MDM_OBJECT_VERSION_CONFLICT", "版本已被修改，请刷新后重试");
        }
        return stored;
    }

    private static void requireCurrentBase(StoredVersion stored, Optional<Version> published) {
        if (!Objects.equals(stored.basedOnVersion(), published.map(Version::version).orElse(null))) {
            throw MdmApiException.conflict("MDM_OBJECT_VERSION_CONFLICT", "已有新的生效版本，请基于当前版本创建草稿");
        }
    }

    private static void requireState(Version version, Status expected) {
        if (version.status() != expected) {
            throw MdmApiException.conflict("MDM_OBJECT_INVALID_STATE", "当前版本状态无法执行此操作");
        }
    }

    private static void requireAuthor(Version version, String actorId) {
        if (!version.authorId().equals(actorId)) {
            throw new MdmApiException(403, "MDM_OBJECT_AUTHOR_REQUIRED", "只有草稿作者可以编辑和提交该版本");
        }
    }

    private static void requireActor(String actorId) {
        if (actorId == null || actorId.isBlank() || actorId.length() > 255) {
            throw MdmApiException.badRequest("MDM_OBJECT_INVALID_ACTOR", "缺少有效的操作人标识");
        }
    }

    public record Scope(UUID domainId, String objectCode) {}
}
