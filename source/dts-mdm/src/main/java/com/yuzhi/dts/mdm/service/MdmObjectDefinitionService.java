package com.yuzhi.dts.mdm.service;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.PROJECT_ARCHIVE;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.APPROVED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.DRAFT;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.IN_REVIEW;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.PUBLISHED;
import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status.REJECTED;

import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Catalog;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version;
import com.yuzhi.dts.mdm.repository.MdmObjectDefinitionRepository;
import com.yuzhi.dts.mdm.repository.MdmObjectDefinitionRepository.StoredVersion;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MdmObjectDefinitionService {

    private final MdmObjectDefinitionRepository repository;

    public MdmObjectDefinitionService(MdmObjectDefinitionRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Catalog catalog(boolean includeUnpublished) {
        String domainCode = repository.domainCode(PROJECT_ARCHIVE);
        List<Version> versions = repository.versions(PROJECT_ARCHIVE, includeUnpublished);
        Integer current = versions.stream().filter(version -> version.status() == PUBLISHED).map(Version::version).findFirst().orElse(null);
        if (!includeUnpublished) {
            versions = versions.stream().map(Version::forPublishedView).toList();
        }
        return new Catalog(PROJECT_ARCHIVE, domainCode, current, versions);
    }

    public Definition template() {
        return ProjectArchiveDefinition.TEMPLATE;
    }

    @Transactional
    public Version create(Definition definition, String actorId) {
        requireActor(actorId);
        Definition validated = ProjectArchiveDefinition.validate(definition);
        repository.lockObject(PROJECT_ARCHIVE);
        Optional<Version> published = repository.published(PROJECT_ARCHIVE);
        published.ifPresent(current -> ProjectArchiveDefinition.requireCompatible(current.definition(), validated));
        return repository.insert(PROJECT_ARCHIVE, published.map(Version::version).orElse(null), validated, actorId);
    }

    @Transactional
    public Version update(int version, long revision, Definition definition, String actorId) {
        requireActor(actorId);
        Definition validated = ProjectArchiveDefinition.validate(definition);
        StoredVersion stored = lockVersion(version, revision);
        requireState(stored.version(), DRAFT);
        requireAuthor(stored.version(), actorId);
        Optional<Version> published = repository.published(PROJECT_ARCHIVE);
        requireCurrentBase(stored, published);
        published.ifPresent(current -> ProjectArchiveDefinition.requireCompatible(current.definition(), validated));
        return repository.updateDraft(PROJECT_ARCHIVE, stored.version(), validated);
    }

    @Transactional
    public Version submit(int version, long revision, String comment, String actorId) {
        requireActor(actorId);
        String note = ProjectArchiveDefinition.optionalText(comment, 1000, "提交说明");
        StoredVersion stored = lockVersion(version, revision);
        requireState(stored.version(), DRAFT);
        requireAuthor(stored.version(), actorId);
        requireCurrentBase(stored, repository.published(PROJECT_ARCHIVE));
        return repository.submit(PROJECT_ARCHIVE, stored.version(), note);
    }

    @Transactional
    public Version approve(int version, long revision, String comment, String actorId) {
        return review(version, revision, comment, actorId, APPROVED);
    }

    @Transactional
    public Version reject(int version, long revision, String comment, String actorId) {
        return review(version, revision, comment, actorId, REJECTED);
    }

    @Transactional
    public Version publish(int version, long revision, String comment, String actorId) {
        requireActor(actorId);
        String note = ProjectArchiveDefinition.optionalText(comment, 1000, "发布说明");
        StoredVersion stored = lockVersion(version, revision);
        requireState(stored.version(), APPROVED);
        Optional<Version> published = repository.published(PROJECT_ARCHIVE);
        requireCurrentBase(stored, published);
        published.ifPresent(current -> {
            ProjectArchiveDefinition.requireCompatible(current.definition(), stored.version().definition());
            repository.supersede(PROJECT_ARCHIVE, current);
        });
        return repository.publish(PROJECT_ARCHIVE, stored.version(), actorId, note);
    }

    private Version review(int version, long revision, String comment, String actorId, Status status) {
        requireActor(actorId);
        String note = ProjectArchiveDefinition.optionalText(comment, 1000, "审核意见");
        if (status == REJECTED && note == null) {
            throw MdmApiException.badRequest("MDM_OBJECT_INVALID_DEFINITION", "请填写驳回原因");
        }
        StoredVersion stored = lockVersion(version, revision);
        Version current = stored.version();
        requireState(current, IN_REVIEW);
        if (current.authorId().equals(actorId)) {
            throw new MdmApiException(403, "MDM_OBJECT_SELF_REVIEW", "对象定义需由其他有权人员审核");
        }
        if (status == APPROVED) {
            requireCurrentBase(stored, repository.published(PROJECT_ARCHIVE));
        }
        return repository.review(PROJECT_ARCHIVE, current, status, actorId, note);
    }

    private StoredVersion lockVersion(int version, long revision) {
        // Serialize writers against the same definition before they read the current published version.
        repository.lockObject(PROJECT_ARCHIVE);
        StoredVersion stored = repository
            .findVersion(PROJECT_ARCHIVE, version)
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
}
