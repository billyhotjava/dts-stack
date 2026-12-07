package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.domain.modeling.DataSecurityLevel;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandardVersion;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardVersionRepository;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.modeling.dto.BasisDocumentRefDto;
import com.yuzhi.dts.platform.service.modeling.dto.MetadataStandardDto;
import com.yuzhi.dts.platform.service.modeling.dto.MetadataStandardVersionDto;
import jakarta.persistence.EntityNotFoundException;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class MetadataStandardService {

    private final MetadataStandardRepository repository;
    private final ModelingAssetReferenceService referenceService;
    private final MetadataStandardVersionRepository versionRepository;

    @Autowired(required = false)
    private MetadataStandardBasisDocumentService basisDocumentService;

    public MetadataStandardService(MetadataStandardRepository repository, ModelingAssetReferenceService referenceService) {
        this(repository, referenceService, null);
    }

    @Autowired
    public MetadataStandardService(
        MetadataStandardRepository repository,
        ModelingAssetReferenceService referenceService,
        @Autowired(required = false) MetadataStandardVersionRepository versionRepository
    ) {
        this.repository = repository;
        this.referenceService = referenceService;
        this.versionRepository = versionRepository;
    }

    public void setBasisDocumentService(MetadataStandardBasisDocumentService basisDocumentService) {
        this.basisDocumentService = basisDocumentService;
    }

    @Transactional(readOnly = true)
    public Page<MetadataStandardDto> list(MetadataStandardFilter filter, Pageable pageable) {
        MetadataStandardFilter effective = filter != null ? filter : new MetadataStandardFilter();
        Specification<MetadataStandard> spec = buildSpecification(effective);
        Page<MetadataStandardDto> page = repository.findAll(spec, pageable).map(MetadataStandardMapper::toDto);
        if (basisDocumentService != null && !page.isEmpty()) {
            List<UUID> ids = page.getContent().stream().map(MetadataStandardDto::getId).filter(Objects::nonNull).toList();
            Map<UUID, List<BasisDocumentRefDto>> byElement = basisDocumentService.resolveBasisDocumentsForElements(ids);
            for (MetadataStandardDto dto : page.getContent()) {
                dto.setBasisDocuments(byElement.getOrDefault(dto.getId(), List.of()));
            }
        }
        return page;
    }

    @Transactional(readOnly = true)
    public MetadataStandardDto get(UUID id) {
        MetadataStandard entity = repository.findById(id).orElseThrow(() -> new EntityNotFoundException("元数据标准不存在"));
        return toEnrichedDto(entity);
    }

    @Transactional(readOnly = true)
    public List<MetadataStandardDto> listForRelationshipGraph(Collection<UUID> ids, int limit) {
        if (ids == null || ids.isEmpty() || limit < 1) {
            return List.of();
        }
        List<UUID> boundedIds = ids
            .stream()
            .filter(Objects::nonNull)
            .distinct()
            .sorted()
            .limit(Math.min(limit, 500))
            .toList();
        if (boundedIds.isEmpty()) {
            return List.of();
        }
        return repository
            .findAllById(boundedIds)
            .stream()
            .sorted(
                Comparator
                    .comparing(MetadataStandardService::standardLabel, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(standard -> standard.getId().toString())
            )
            .limit(Math.min(limit, 500))
            .map(MetadataStandardMapper::toDto)
            .toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> references(UUID id) {
        MetadataStandard entity = repository.findById(id).orElseThrow(() -> new EntityNotFoundException("元数据标准不存在"));
        return referenceService.metadataStandardReferences(entity);
    }

    @Transactional(readOnly = true)
    public List<MetadataStandardVersionDto> versions(UUID id) {
        MetadataStandard entity = repository.findById(id).orElseThrow(() -> new EntityNotFoundException("元数据标准不存在"));
        if (versionRepository != null) {
            List<MetadataStandardVersion> history = versionRepository.findByStandardIdOrderBySnapshotAtDescVersionDesc(id);
            if (!history.isEmpty()) {
                return history.stream().map(this::toEnrichedVersionDto).toList();
            }
        }
        MetadataStandardVersion baseline = buildSnapshot(entity, "BASELINE", "当前版本快照", currentActor(), currentTimestamp(entity));
        return List.of(toEnrichedVersionDto(baseline));
    }

    public MetadataStandardDto create(MetadataStandardUpsertRequest request) {
        MetadataStandard entity = new MetadataStandard();
        applyUpsert(entity, request);
        entity.setStatus(DataStandardStatus.DRAFT);
        entity.setVersion(1);
        entity = repository.save(entity);
        if (basisDocumentService != null && request != null && request.getBasisDocuments() != null) {
            basisDocumentService.replaceElementBasisDocuments(entity.getId(), request.getBasisDocuments());
        }
        recordSnapshot(entity, "CREATE", "创建字段标准");
        return toEnrichedDto(entity);
    }

    public MetadataStandardDto update(UUID id, MetadataStandardUpsertRequest request) {
        MetadataStandard entity = repository.findById(id).orElseThrow(() -> new EntityNotFoundException("元数据标准不存在"));
        if (effectiveStatus(entity) == DataStandardStatus.ARCHIVED) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "已归档的字段标准不可直接编辑，请先恢复为草稿后再修订"
            );
        }
        applyUpsert(entity, request);
        entity.setVersion(Objects.requireNonNullElse(entity.getVersion(), 0) + 1);
        entity = repository.save(entity);
        if (basisDocumentService != null && request != null && request.getBasisDocuments() != null) {
            basisDocumentService.replaceElementBasisDocuments(entity.getId(), request.getBasisDocuments());
        }
        recordSnapshot(entity, "UPDATE", "修订字段标准属性");
        return toEnrichedDto(entity);
    }

    public MetadataStandardDto publish(UUID id, String reason) {
        MetadataStandard entity = repository.findById(id).orElseThrow(() -> new EntityNotFoundException("元数据标准不存在"));
        DataStandardStatus current = effectiveStatus(entity);
        if (current == DataStandardStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "字段标准已处于发布生效状态");
        }
        if (current == DataStandardStatus.ARCHIVED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已归档的字段标准不可直接发布，请先恢复为草稿");
        }
        Instant now = Instant.now();
        String actor = currentActor();
        entity.setStatus(DataStandardStatus.ACTIVE);
        entity.setPublishedAt(now);
        entity.setPublishedBy(actor);
        entity.setStatusReason(trimToMax(reason, 512));
        entity = repository.save(entity);
        recordSnapshot(entity, "PUBLISH", StringUtils.hasText(reason) ? reason.trim() : "发布字段标准");
        return toEnrichedDto(entity);
    }

    public MetadataStandardDto deprecate(UUID id, String reason) {
        MetadataStandard entity = repository.findById(id).orElseThrow(() -> new EntityNotFoundException("元数据标准不存在"));
        DataStandardStatus current = effectiveStatus(entity);
        if (current == DataStandardStatus.DEPRECATED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "字段标准已处于停用状态");
        }
        if (current == DataStandardStatus.ARCHIVED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已归档的字段标准不可直接停用，请先恢复");
        }
        Instant now = Instant.now();
        String actor = currentActor();
        entity.setStatus(DataStandardStatus.DEPRECATED);
        entity.setDeprecatedAt(now);
        entity.setDeprecatedBy(actor);
        entity.setStatusReason(trimToMax(reason, 512));
        entity = repository.save(entity);
        recordSnapshot(entity, "DEPRECATE", StringUtils.hasText(reason) ? reason.trim() : "停用字段标准");
        return toEnrichedDto(entity);
    }

    public MetadataStandardDto archive(UUID id, String reason) {
        MetadataStandard entity = repository.findById(id).orElseThrow(() -> new EntityNotFoundException("元数据标准不存在"));
        DataStandardStatus current = effectiveStatus(entity);
        if (current == DataStandardStatus.ARCHIVED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "字段标准已处于归档状态");
        }
        Instant now = Instant.now();
        String actor = currentActor();
        entity.setStatus(DataStandardStatus.ARCHIVED);
        entity.setArchivedAt(now);
        entity.setArchivedBy(actor);
        entity.setStatusReason(trimToMax(reason, 512));
        entity = repository.save(entity);
        recordSnapshot(entity, "ARCHIVE", StringUtils.hasText(reason) ? reason.trim() : "归档字段标准");
        return toEnrichedDto(entity);
    }

    public MetadataStandardDto restore(UUID id, String reason) {
        MetadataStandard entity = repository.findById(id).orElseThrow(() -> new EntityNotFoundException("元数据标准不存在"));
        DataStandardStatus current = effectiveStatus(entity);
        if (current != DataStandardStatus.DEPRECATED && current != DataStandardStatus.ARCHIVED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已停用或已归档的字段标准支持恢复为草稿");
        }
        entity.setStatus(DataStandardStatus.DRAFT);
        entity.setStatusReason(trimToMax(reason, 512));
        entity = repository.save(entity);
        recordSnapshot(entity, "RESTORE", StringUtils.hasText(reason) ? reason.trim() : "恢复字段标准为草稿");
        return toEnrichedDto(entity);
    }

    public void delete(UUID id) {
        MetadataStandard entity = repository.findById(id).orElseThrow(() -> new EntityNotFoundException("元数据标准不存在"));
        Map<String, Object> references = referenceService.metadataStandardReferences(entity);
        int impact = referenceService.countReferences(references);
        if (impact > 0) {
            String summary = referenceService.summarizeReferences(references, 5);
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "存在引用依赖，无法删除（影响对象 " + impact + " 个）" + (summary.isBlank() ? "" : "：" + summary)
            );
        }
        if (basisDocumentService != null) {
            basisDocumentService.deleteLinksForElement(id);
        }
        if (versionRepository != null) {
            versionRepository.deleteByStandardId(id);
        }
        repository.delete(entity);
    }

    private Specification<MetadataStandard> buildSpecification(MetadataStandardFilter filter) {
        Specification<MetadataStandard> spec = Specification.where(null);
        if (StringUtils.hasText(filter.getDomain())) {
            String domain = filter.getDomain().trim();
            spec = spec.and((root, query, cb) -> cb.equal(root.get("domain"), domain));
        }
        if (StringUtils.hasText(filter.getSourceSystem())) {
            String sourceSystem = filter.getSourceSystem().trim();
            spec = spec.and((root, query, cb) -> cb.equal(root.get("sourceSystem"), sourceSystem));
        }
        if (StringUtils.hasText(filter.getDataType())) {
            String dataType = filter.getDataType().trim().toUpperCase(Locale.ROOT);
            spec = spec.and((root, query, cb) -> cb.equal(cb.upper(root.get("dataType")), dataType));
        }
        if (StringUtils.hasText(filter.getStatus())) {
            DataStandardStatus status = parseStatusFilter(filter.getStatus());
            spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), status));
        }
        if (StringUtils.hasText(filter.getKeyword())) {
            String like = "%" + filter.getKeyword().trim().toLowerCase(Locale.ROOT) + "%";
            spec =
                spec.and(
                    (root, query, cb) ->
                        cb.or(
                            cb.like(cb.lower(root.get("fieldNameCn")), like),
                            cb.like(cb.lower(root.get("fieldNameEn")), like),
                            cb.like(cb.lower(root.get("description")), like)
                        )
                );
        }
        return spec;
    }

    private void applyUpsert(MetadataStandard entity, MetadataStandardUpsertRequest request) {
        entity.setFieldNameCn(trimToNull(request.getFieldNameCn()));
        entity.setFieldNameEn(trimToNull(request.getFieldNameEn()));
        entity.setDataType(trimToNull(request.getDataType()));
        entity.setDataLength(request.getDataLength());
        entity.setDataPrecision(request.getDataPrecision());
        entity.setDataScale(request.getDataScale());
        entity.setNullable(request.getNullable() != null ? request.getNullable() : Boolean.TRUE);
        entity.setDomain(trimToNull(request.getDomain()));
        entity.setDescription(trimToNull(request.getDescription()));
        entity.setSourceSystem(trimToNull(request.getSourceSystem()));
        entity.setCodeSet(trimToNull(request.getCodeSet()));
        entity.setDefaultValue(trimToNull(request.getDefaultValue()));
        entity.setIsPk(request.getIsPk());
        DataSecurityLevel level = request.getSecurityLevel();
        entity.setSecurityLevel(Objects.requireNonNullElse(level, DataSecurityLevel.INTERNAL));
    }

    public void recordSnapshot(MetadataStandard entity, String actionType, String summary) {
        if (versionRepository == null || entity.getId() == null) {
            return;
        }
        versionRepository.save(buildSnapshot(entity, actionType, summary, currentActor(), Instant.now()));
    }

    private MetadataStandardVersion buildSnapshot(
        MetadataStandard entity,
        String actionType,
        String summary,
        String actor,
        Instant snapshotAt
    ) {
        MetadataStandardVersion snapshot = new MetadataStandardVersion();
        snapshot.setStandardId(entity.getId());
        snapshot.setVersion(Objects.requireNonNullElse(entity.getVersion(), 1));
        snapshot.setStatus(effectiveStatus(entity));
        snapshot.setActionType(actionType);
        snapshot.setChangeSummary(trimToMax(summary, 512));
        snapshot.setFieldNameCn(Objects.requireNonNullElse(entity.getFieldNameCn(), ""));
        snapshot.setFieldNameEn(Objects.requireNonNullElse(entity.getFieldNameEn(), ""));
        snapshot.setDataType(Objects.requireNonNullElse(entity.getDataType(), ""));
        snapshot.setDataLength(entity.getDataLength());
        snapshot.setDataPrecision(entity.getDataPrecision());
        snapshot.setDataScale(entity.getDataScale());
        snapshot.setNullable(Objects.requireNonNullElse(entity.getNullable(), Boolean.TRUE));
        snapshot.setDomain(Objects.requireNonNullElse(entity.getDomain(), ""));
        snapshot.setDescription(Objects.requireNonNullElse(entity.getDescription(), ""));
        snapshot.setSourceSystem(entity.getSourceSystem());
        snapshot.setCodeSet(entity.getCodeSet());
        snapshot.setDefaultValue(entity.getDefaultValue());
        snapshot.setIsPk(entity.getIsPk());
        snapshot.setSecurityLevel(Objects.requireNonNullElse(entity.getSecurityLevel(), DataSecurityLevel.INTERNAL));
        snapshot.setSnapshotBy(trimToMax(actor, 64));
        snapshot.setSnapshotAt(snapshotAt != null ? snapshotAt : Instant.now());
        if (basisDocumentService != null && entity.getId() != null) {
            List<BasisDocumentRefDto> docs = basisDocumentService.resolveBasisDocumentsForElement(entity.getId());
            snapshot.setBasisDocumentsJson(basisDocumentService.serializeBasisDocuments(docs));
        }
        return snapshot;
    }

    private MetadataStandardDto toEnrichedDto(MetadataStandard entity) {
        MetadataStandardDto dto = MetadataStandardMapper.toDto(entity);
        if (basisDocumentService != null && entity != null && entity.getId() != null) {
            dto.setBasisDocuments(basisDocumentService.resolveBasisDocumentsForElement(entity.getId()));
        }
        return dto;
    }

    private MetadataStandardVersionDto toEnrichedVersionDto(MetadataStandardVersion entity) {
        MetadataStandardVersionDto dto = MetadataStandardMapper.toVersionDto(entity);
        if (basisDocumentService != null && entity != null && StringUtils.hasText(entity.getBasisDocumentsJson())) {
            dto.setBasisDocuments(basisDocumentService.deserializeBasisDocuments(entity.getBasisDocumentsJson()));
        }
        return dto;
    }

    private static DataStandardStatus effectiveStatus(MetadataStandard entity) {
        return Objects.requireNonNullElse(entity.getStatus(), DataStandardStatus.DRAFT);
    }

    private static DataStandardStatus parseStatusFilter(String raw) {
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if ("PUBLISHED".equals(upper)) {
            return DataStandardStatus.ACTIVE;
        }
        try {
            return DataStandardStatus.valueOf(upper);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的字段标准状态筛选：" + raw);
        }
    }

    private static Instant currentTimestamp(MetadataStandard entity) {
        if (entity.getLastModifiedDate() != null) {
            return entity.getLastModifiedDate();
        }
        if (entity.getCreatedDate() != null) {
            return entity.getCreatedDate();
        }
        return Instant.now();
    }

    private static String currentActor() {
        return SecurityUtils.getCurrentUserLogin().orElse("system");
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String trimToMax(String value, int maxLen) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    private static String standardLabel(MetadataStandard standard) {
        if (StringUtils.hasText(standard.getFieldNameCn())) return standard.getFieldNameCn().trim();
        if (StringUtils.hasText(standard.getFieldNameEn())) return standard.getFieldNameEn().trim();
        return standard.getId() == null ? "" : standard.getId().toString();
    }
}
