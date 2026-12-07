package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.PROJECT_ARCHIVE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.PROJECT_DOMAIN;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.APPROVED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.DRAFT;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.IN_REVIEW;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.PUBLISHED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.REJECTED;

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
import org.springframework.transaction.annotation.Transactional;

@Service
public class MdmObjectDefinitionService {

    private static final Scope LEGACY_PROJECT = new Scope(null, PROJECT_DOMAIN, PROJECT_ARCHIVE);
    private static final Pattern OBJECT_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final Set<String> DIRECTORY_OBJECT_CODES = Set.of(
        "ORG", "ORGANIZATION", "ORGANIZATIONS", "DEPT", "DEPARTMENT", "DEPARTMENTS", "PERSON", "PERSONS",
        "PERSONNEL", "EMPLOYEE", "EMPLOYEES", "USER", "USERS", "MDM_ORGANIZATION", "MDM_DEPARTMENT", "MDM_DEPT",
        "MDM_PERSON", "MDM_PERSONNEL", "MDM_EMPLOYEE", "MDM_USER"
    );

    private final MdmObjectDefinitionRepository repository;

    public MdmObjectDefinitionService(MdmObjectDefinitionRepository repository) {
        this.repository = repository;
    }

    static boolean isDirectoryCode(String objectCode) {
        return DIRECTORY_OBJECT_CODES.contains(objectCode);
    }

    @Transactional(readOnly = true)
    public List<ObjectSummary> list(UUID domainId, String domainCode, boolean includeUnpublished) {
        return repository.summaries(domainId, domainCode, includeUnpublished);
    }

    @Transactional
    public Version register(Scope scope, Definition definition, String actorId) {
        requireActor(actorId);
        String objectCode = scope.objectCode();
        if (scope.domainId() == null || objectCode == null || !OBJECT_CODE.matcher(objectCode).matches()) {
            throw MdmApiException.badRequest("MDM_OBJECT_INVALID_DEFINITION", "对象编码须以大写字母开头，最多 64 个大写字母、数字或下划线");
        }
        if (isDirectoryCode(objectCode)) {
            throw MdmApiException.badRequest("MDM_OBJECT_INVALID_DEFINITION", "人员及部门主数据由 dts-admin 管理");
        }
        Definition validated = ProjectArchiveDefinition.validate(objectCode, definition);
        if (!repository.register(objectCode, scope.domainCode(), scope.domainId())) {
            throw MdmApiException.conflict("MDM_OBJECT_CODE_CONFLICT", "业务对象编码已存在");
        }
        return repository.insert(objectCode, null, validated, actorId);
    }

    public Definition template() {
        return ProjectArchiveDefinition.TEMPLATE;
    }

    @Transactional(readOnly = true)
    public boolean containsProjectArchive(UUID domainId, String domainCode) {
        Scope scope = new Scope(domainId, domainCode, PROJECT_ARCHIVE);
        return repository.identity(PROJECT_ARCHIVE).filter(identity -> inScope(scope, identity)).isPresent();
    }

    @Transactional(readOnly = true)
    public Catalog catalog(boolean includeUnpublished) {
        return catalog(LEGACY_PROJECT, includeUnpublished);
    }

    @Transactional(readOnly = true)
    public Catalog catalog(Scope scope, boolean includeUnpublished) {
        requireScope(scope);
        List<Version> versions = repository.versions(scope.objectCode(), includeUnpublished);
        Integer current = versions.stream().filter(version -> version.status() == PUBLISHED).map(Version::version).findFirst().orElse(null);
        if (!includeUnpublished) {
            versions = versions.stream().map(Version::forPublishedView).toList();
        }
        return new Catalog(scope.objectCode(), scope.domainCode(), current, versions);
    }

    @Transactional(readOnly = true)
    public String recordDomain(Scope scope) {
        return requireScope(scope).domainCode();
    }

    @Transactional
    public String recordWriteDomain(Scope scope) {
        return lockScope(scope).domainCode();
    }

    @Transactional
    public Version create(Definition definition, String actorId) {
        return create(LEGACY_PROJECT, definition, actorId);
    }

    @Transactional
    public Version create(Scope scope, Definition definition, String actorId) {
        requireActor(actorId);
        lockScope(scope);
        Definition validated = ProjectArchiveDefinition.validate(scope.objectCode(), definition);
        Optional<Version> published = repository.published(scope.objectCode());
        published.ifPresent(current -> ProjectArchiveDefinition.requireCompatible(scope.objectCode(), current.definition(), validated));
        return repository.insert(scope.objectCode(), published.map(Version::version).orElse(null), validated, actorId);
    }

    @Transactional
    public Version update(int version, long revision, Definition definition, String actorId) {
        return update(LEGACY_PROJECT, version, revision, definition, actorId);
    }

    @Transactional
    public Version update(Scope scope, int version, long revision, Definition definition, String actorId) {
        requireActor(actorId);
        StoredVersion stored = lockVersion(scope, version, revision);
        requireState(stored.version(), DRAFT);
        requireAuthor(stored.version(), actorId);
        Definition validated = ProjectArchiveDefinition.validate(scope.objectCode(), definition);
        Optional<Version> published = repository.published(scope.objectCode());
        requireCurrentBase(stored, published);
        published.ifPresent(current -> ProjectArchiveDefinition.requireCompatible(scope.objectCode(), current.definition(), validated));
        return repository.updateDraft(scope.objectCode(), stored.version(), validated);
    }

    @Transactional
    public Version submit(int version, long revision, String comment, String actorId) {
        return submit(LEGACY_PROJECT, version, revision, comment, actorId);
    }

    @Transactional
    public Version submit(Scope scope, int version, long revision, String comment, String actorId) {
        requireActor(actorId);
        String note = ProjectArchiveDefinition.optionalText(comment, 1000, "提交说明");
        StoredVersion stored = lockVersion(scope, version, revision);
        requireState(stored.version(), DRAFT);
        requireAuthor(stored.version(), actorId);
        requireCurrentBase(stored, repository.published(scope.objectCode()));
        return repository.submit(scope.objectCode(), stored.version(), note);
    }

    @Transactional
    public Version approve(int version, long revision, String comment, String actorId) {
        return approve(LEGACY_PROJECT, version, revision, comment, actorId);
    }

    @Transactional
    public Version approve(Scope scope, int version, long revision, String comment, String actorId) {
        return review(scope, version, revision, comment, actorId, APPROVED);
    }

    @Transactional
    public Version reject(int version, long revision, String comment, String actorId) {
        return reject(LEGACY_PROJECT, version, revision, comment, actorId);
    }

    @Transactional
    public Version reject(Scope scope, int version, long revision, String comment, String actorId) {
        return review(scope, version, revision, comment, actorId, REJECTED);
    }

    @Transactional
    public Version publish(int version, long revision, String comment, String actorId) {
        return publish(LEGACY_PROJECT, version, revision, comment, actorId);
    }

    @Transactional
    public Version publish(Scope scope, int version, long revision, String comment, String actorId) {
        requireActor(actorId);
        String note = ProjectArchiveDefinition.optionalText(comment, 1000, "发布说明");
        StoredVersion stored = lockVersion(scope, version, revision);
        requireState(stored.version(), APPROVED);
        Optional<Version> published = repository.published(scope.objectCode());
        requireCurrentBase(stored, published);
        published.ifPresent(current -> {
            ProjectArchiveDefinition.requireCompatible(scope.objectCode(), current.definition(), stored.version().definition());
            repository.supersede(scope.objectCode(), current);
        });
        return repository.publish(scope.objectCode(), stored.version(), actorId, note);
    }

    private Version review(Scope scope, int version, long revision, String comment, String actorId, Status status) {
        requireActor(actorId);
        String note = ProjectArchiveDefinition.optionalText(comment, 1000, "审核意见");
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
        return repository.review(scope.objectCode(), current, status, actorId, note);
    }

    private ObjectIdentity requireScope(Scope scope) {
        return repository.identity(scope.objectCode())
            .filter(identity -> inScope(scope, identity))
            .orElseThrow(MdmObjectDefinitionService::objectNotFound);
    }

    private static boolean inScope(Scope scope, ObjectIdentity identity) {
        if (identity.domainId() != null) {
            return identity.domainId().equals(scope.domainId());
        }
        return PROJECT_ARCHIVE.equals(scope.objectCode()) && identity.domainCode().equalsIgnoreCase(scope.domainCode());
    }

    private ObjectIdentity lockScope(Scope scope) {
        requireScope(scope);
        repository.lockObject(scope.objectCode());
        ObjectIdentity identity = requireScope(scope);
        if (identity.domainId() == null && scope.domainId() != null) {
            repository.pinProjectDomain(scope.objectCode(), scope.domainId());
        }
        return identity;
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

    public record Scope(UUID domainId, String domainCode, String objectCode) {}
}
