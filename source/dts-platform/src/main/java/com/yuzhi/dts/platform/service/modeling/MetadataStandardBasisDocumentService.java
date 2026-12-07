package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.governance.StdCodeDirectory;
import com.yuzhi.dts.platform.domain.modeling.DataStandardStatus;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandard;
import com.yuzhi.dts.platform.domain.modeling.MetadataStandardBasisDocument;
import com.yuzhi.dts.platform.repository.governance.StdCodeDirectoryRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentSummaryProjection;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardBasisDocumentRepository;
import com.yuzhi.dts.platform.repository.modeling.MetadataStandardRepository;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.modeling.dto.BasisDocumentRefDto;
import com.yuzhi.dts.platform.service.modeling.dto.BasisDocumentSelectionRequest;
import com.yuzhi.dts.platform.service.modeling.dto.DocumentReferencedCodeSetDto;
import com.yuzhi.dts.platform.service.modeling.dto.DocumentReferencedElementDto;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * State-Pull bidirectional linkage between Standard Document Attachments ({@code data_standard_attachment})
 * and Field Standards ({@code metadata_standard}).
 *
 * <p>Upgrading a standard document never silently mutates {@code metadata_standard}; staleness is
 * derived at read time by traversing the {@code supersedes_attachment_id} lineage chain.
 */
@Service
@Transactional
public class MetadataStandardBasisDocumentService {

    private static final TypeReference<List<BasisDocumentRefDto>> BASIS_LIST_TYPE = new TypeReference<>() {};

    private final MetadataStandardBasisDocumentRepository basisRepository;
    private final DataStandardAttachmentRepository attachmentRepository;
    private final MetadataStandardRepository metadataStandardRepository;
    private final ObjectMapper objectMapper;
    private StdCodeDirectoryRepository codeDirectoryRepository;

    public MetadataStandardBasisDocumentService(
        MetadataStandardBasisDocumentRepository basisRepository,
        DataStandardAttachmentRepository attachmentRepository,
        MetadataStandardRepository metadataStandardRepository,
        ObjectMapper objectMapper
    ) {
        this.basisRepository = basisRepository;
        this.attachmentRepository = attachmentRepository;
        this.metadataStandardRepository = metadataStandardRepository;
        this.objectMapper = objectMapper;
    }

    @Autowired(required = false)
    public void setCodeDirectoryRepository(StdCodeDirectoryRepository codeDirectoryRepository) {
        this.codeDirectoryRepository = codeDirectoryRepository;
    }

    @Transactional(readOnly = true)
    public List<BasisDocumentRefDto> resolveBasisDocumentsForElement(UUID elementId) {
        if (elementId == null) {
            return List.of();
        }
        return resolveBasisDocumentsForElements(List.of(elementId)).getOrDefault(elementId, List.of());
    }

    @Transactional(readOnly = true)
    public Map<UUID, List<BasisDocumentRefDto>> resolveBasisDocumentsForElements(Collection<UUID> elementIds) {
        if (elementIds == null || elementIds.isEmpty()) {
            return Map.of();
        }
        List<UUID> distinctIds = elementIds.stream().filter(Objects::nonNull).distinct().toList();
        if (distinctIds.isEmpty()) {
            return Map.of();
        }
        List<MetadataStandardBasisDocument> links = basisRepository.findByStandardTypeAndTargetStandardIdInOrderByCreatedDateAsc(
            MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT,
            distinctIds
        );
        if (links.isEmpty()) {
            return Map.of();
        }
        Set<UUID> standardIds = links
            .stream()
            .map(MetadataStandardBasisDocument::getDocumentStandardId)
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        List<DataStandardAttachmentSummaryProjection> groupAttachments = standardIds.isEmpty()
            ? List.of()
            : attachmentRepository.findSummaryByStandardIdIn(standardIds);
        AttachmentLineageIndex index = AttachmentLineageIndex.of(groupAttachments);

        Map<UUID, List<BasisDocumentRefDto>> result = new LinkedHashMap<>();
        for (MetadataStandardBasisDocument link : links) {
            BasisDocumentRefDto dto = toBasisDocumentRefDto(link, index);
            result.computeIfAbsent(link.getTargetStandardId(), ignored -> new ArrayList<>()).add(dto);
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Map<UUID, List<DocumentReferencedElementDto>> resolveReferencedElementsForAttachments(
        Collection<DataStandardAttachmentSummaryProjection> targetAttachments,
        Collection<DataStandardAttachmentSummaryProjection> allGroupAttachments
    ) {
        if (targetAttachments == null || targetAttachments.isEmpty()) {
            return Map.of();
        }
        AttachmentLineageIndex index = AttachmentLineageIndex.of(allGroupAttachments);
        Set<UUID> allRelevantAttachmentIds = new LinkedHashSet<>();
        Map<UUID, Set<UUID>> lineageIdsByTarget = new HashMap<>();

        for (DataStandardAttachmentSummaryProjection att : targetAttachments) {
            if (att == null || att.getId() == null) {
                continue;
            }
            Set<UUID> relevantIds;
            if (isEffectiveStatus(att.getApprovalStatus())) {
                relevantIds = index.collectSelfAndAncestors(att.getId());
            } else {
                relevantIds = Set.of(att.getId());
            }
            lineageIdsByTarget.put(att.getId(), relevantIds);
            allRelevantAttachmentIds.addAll(relevantIds);
        }
        if (allRelevantAttachmentIds.isEmpty()) {
            return Map.of();
        }

        List<MetadataStandardBasisDocument> links = basisRepository.findByStandardTypeAndBasisAttachmentIdIn(
            MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT,
            allRelevantAttachmentIds
        );
        if (links.isEmpty()) {
            return Map.of();
        }

        Set<UUID> elementIds = links
            .stream()
            .map(MetadataStandardBasisDocument::getTargetStandardId)
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<UUID, MetadataStandard> elementsById = new HashMap<>();
        for (MetadataStandard element : metadataStandardRepository.findAllById(elementIds)) {
            if (element != null && element.getId() != null) {
                elementsById.put(element.getId(), element);
            }
        }

        Map<UUID, List<MetadataStandardBasisDocument>> linksByAttachmentId = new HashMap<>();
        for (MetadataStandardBasisDocument link : links) {
            linksByAttachmentId.computeIfAbsent(link.getBasisAttachmentId(), ignored -> new ArrayList<>()).add(link);
        }

        Map<UUID, List<DocumentReferencedElementDto>> result = new LinkedHashMap<>();
        for (DataStandardAttachmentSummaryProjection att : targetAttachments) {
            if (att == null || att.getId() == null) {
                continue;
            }
            Set<UUID> relevantIds = lineageIdsByTarget.getOrDefault(att.getId(), Set.of());
            Map<UUID, DocumentReferencedElementDto> dedupedByElement = new LinkedHashMap<>();
            DataStandardAttachmentSummaryProjection latestActive = index.findLatestEffectiveDescendant(att.getId());
            String currentVersion = latestActive != null ? latestActive.getVersion() : att.getVersion();

            for (UUID refAttId : relevantIds) {
                for (MetadataStandardBasisDocument link : linksByAttachmentId.getOrDefault(refAttId, List.of())) {
                    MetadataStandard element = elementsById.get(link.getTargetStandardId());
                    if (element == null || element.getStatus() == DataStandardStatus.ARCHIVED) {
                        continue;
                    }
                    boolean outdated;
                    if (isEffectiveStatus(att.getApprovalStatus())) {
                        outdated = !att.getId().equals(link.getBasisAttachmentId());
                    } else {
                        outdated = latestActive != null && !latestActive.getId().equals(link.getBasisAttachmentId());
                    }
                    DocumentReferencedElementDto item = new DocumentReferencedElementDto();
                    item.setElementId(element.getId());
                    item.setFieldNameCn(element.getFieldNameCn());
                    item.setFieldNameEn(element.getFieldNameEn());
                    item.setDomain(element.getDomain());
                    item.setStatus(effectiveElementStatus(element).name());
                    item.setElementVersion(element.getVersion());
                    item.setBasisAttachmentId(link.getBasisAttachmentId());
                    item.setBasisVersion(resolveLinkVersion(link, index));
                    item.setCurrentVersion(currentVersion);
                    item.setOutdated(outdated);

                    DocumentReferencedElementDto existing = dedupedByElement.get(element.getId());
                    if (existing == null || (existing.isOutdated() && !item.isOutdated())) {
                        dedupedByElement.put(element.getId(), item);
                    }
                }
            }
            List<DocumentReferencedElementDto> sorted = new ArrayList<>(dedupedByElement.values());
            sorted.sort(
                Comparator
                    .comparing(DocumentReferencedElementDto::isOutdated, Comparator.reverseOrder())
                    .thenComparing(
                        dto -> Objects.toString(dto.getFieldNameCn(), ""),
                        String.CASE_INSENSITIVE_ORDER
                    )
            );
            result.put(att.getId(), sorted);
        }
        return result;
    }

    public List<BasisDocumentRefDto> replaceElementBasisDocuments(
        UUID elementId,
        List<BasisDocumentSelectionRequest> selections
    ) {
        if (elementId == null || selections == null) {
            return resolveBasisDocumentsForElement(elementId);
        }
        List<MetadataStandardBasisDocument> existingLinks =
            basisRepository.findByStandardTypeAndTargetStandardIdOrderByCreatedDateAsc(
                MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT,
                elementId
            );
        Set<UUID> previouslyLinkedAttachmentIds = existingLinks
            .stream()
            .map(MetadataStandardBasisDocument::getBasisAttachmentId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

        List<UUID> requestedIds = selections
            .stream()
            .filter(Objects::nonNull)
            .map(BasisDocumentSelectionRequest::getAttachmentId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();

        Map<UUID, DataStandardAttachmentSummaryProjection> summariesById = new HashMap<>();
        if (!requestedIds.isEmpty()) {
            for (DataStandardAttachmentSummaryProjection row : attachmentRepository.findSummaryByIdIn(requestedIds)) {
                summariesById.put(row.getId(), row);
            }
        }

        List<MetadataStandardBasisDocument> toSave = new ArrayList<>();
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        Instant now = Instant.now();

        for (UUID attachmentId : requestedIds) {
            DataStandardAttachmentSummaryProjection att = summariesById.get(attachmentId);
            if (att == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "依据标准文件不存在：" + attachmentId);
            }
            boolean alreadyLinked = previouslyLinkedAttachmentIds.contains(attachmentId);
            if (!alreadyLinked && !isEffectiveStatus(att.getApprovalStatus())) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "仅已生效的标准文件可作为字段标准依据：" + att.getFileName()
                );
            }
            MetadataStandardBasisDocument link = new MetadataStandardBasisDocument();
            link.setStandardType(MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT);
            link.setTargetStandardId(elementId);
            link.setTargetStandardKey(elementId.toString());
            link.setDocumentStandardId(att.getStandardId());
            link.setBasisAttachmentId(att.getId());
            link.setBasisVersion(StringUtils.hasText(att.getVersion()) ? att.getVersion().trim() : null);
            link.setCreatedBy(actor);
            link.setCreatedDate(now);
            toSave.add(link);
        }

        basisRepository.deleteByStandardTypeAndTargetStandardId(
            MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT,
            elementId
        );
        basisRepository.flush();
        if (!toSave.isEmpty()) {
            basisRepository.saveAll(toSave);
        }
        return resolveBasisDocumentsForElement(elementId);
    }

    public List<DocumentReferencedElementDto> bindElementsToAttachment(
        UUID standardId,
        UUID attachmentId,
        Collection<UUID> requestedElementIds
    ) {
        List<DataStandardAttachmentSummaryProjection> groupAttachments = attachmentRepository.findSummaryByStandardIdIn(
            List.of(standardId)
        );
        AttachmentLineageIndex index = AttachmentLineageIndex.of(groupAttachments);
        DataStandardAttachmentSummaryProjection target = index.get(attachmentId);
        if (target == null || !Objects.equals(target.getStandardId(), standardId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "标准文件不存在");
        }
        if (!isEffectiveStatus(target.getApprovalStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已生效的标准文件支持维护适用字段标准关联");
        }

        Set<UUID> desiredElementIds = requestedElementIds == null
            ? Set.of()
            : requestedElementIds.stream().filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));

        if (!desiredElementIds.isEmpty()) {
            Map<UUID, MetadataStandard> found = new HashMap<>();
            for (MetadataStandard item : metadataStandardRepository.findAllById(desiredElementIds)) {
                found.put(item.getId(), item);
            }
            for (UUID elementId : desiredElementIds) {
                MetadataStandard item = found.get(elementId);
                if (item == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "字段标准不存在：" + elementId);
                }
                if (item.getStatus() == DataStandardStatus.ARCHIVED) {
                    throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "已归档字段标准不可关联：" + formatElementLabel(item)
                    );
                }
            }
        }

        Set<UUID> lineageIds = index.collectSelfAndAncestors(attachmentId);
        List<MetadataStandardBasisDocument> existingLineageLinks =
            basisRepository.findByStandardTypeAndBasisAttachmentIdIn(
                MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT,
                lineageIds
            );

        List<MetadataStandardBasisDocument> toDelete = new ArrayList<>();
        Set<UUID> alreadyAtExactTarget = new HashSet<>();
        for (MetadataStandardBasisDocument link : existingLineageLinks) {
            UUID elementId = link.getTargetStandardId();
            if (!desiredElementIds.contains(elementId)) {
                toDelete.add(link);
            } else if (attachmentId.equals(link.getBasisAttachmentId())) {
                alreadyAtExactTarget.add(elementId);
            } else {
                // Upgrade stale ancestor citation to the current confirmed version
                toDelete.add(link);
            }
        }
        if (!toDelete.isEmpty()) {
            basisRepository.deleteAll(toDelete);
            basisRepository.flush();
        }

        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        Instant now = Instant.now();
        List<MetadataStandardBasisDocument> toInsert = new ArrayList<>();
        for (UUID elementId : desiredElementIds) {
            if (alreadyAtExactTarget.contains(elementId)) {
                continue;
            }
            MetadataStandardBasisDocument link = new MetadataStandardBasisDocument();
            link.setStandardType(MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT);
            link.setTargetStandardId(elementId);
            link.setTargetStandardKey(elementId.toString());
            link.setDocumentStandardId(standardId);
            link.setBasisAttachmentId(attachmentId);
            link.setBasisVersion(StringUtils.hasText(target.getVersion()) ? target.getVersion().trim() : null);
            link.setCreatedBy(actor);
            link.setCreatedDate(now);
            toInsert.add(link);
        }
        if (!toInsert.isEmpty()) {
            basisRepository.saveAll(toInsert);
        }

        return resolveReferencedElementsForAttachments(List.of(target), groupAttachments).getOrDefault(
            attachmentId,
            List.of()
        );
    }

    @Transactional(readOnly = true)
    public List<BasisDocumentRefDto> resolveBasisDocumentsForCodeSet(String codeTypeId) {
        if (!StringUtils.hasText(codeTypeId)) {
            return List.of();
        }
        String normalized = codeTypeId.trim();
        return resolveBasisDocumentsForCodeSets(List.of(normalized)).getOrDefault(normalized, List.of());
    }

    @Transactional(readOnly = true)
    public Map<String, List<BasisDocumentRefDto>> resolveBasisDocumentsForCodeSets(Collection<String> codeTypeIds) {
        if (codeTypeIds == null || codeTypeIds.isEmpty()) {
            return Map.of();
        }
        List<String> distinctKeys = codeTypeIds
            .stream()
            .filter(StringUtils::hasText)
            .map(String::trim)
            .distinct()
            .toList();
        if (distinctKeys.isEmpty()) {
            return Map.of();
        }
        List<MetadataStandardBasisDocument> links =
            basisRepository.findByStandardTypeAndTargetStandardKeyInOrderByCreatedDateAsc(
                MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET,
                distinctKeys
            );
        if (links.isEmpty()) {
            return Map.of();
        }
        Set<UUID> standardIds = links
            .stream()
            .map(MetadataStandardBasisDocument::getDocumentStandardId)
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        List<DataStandardAttachmentSummaryProjection> groupAttachments = standardIds.isEmpty()
            ? List.of()
            : attachmentRepository.findSummaryByStandardIdIn(standardIds);
        AttachmentLineageIndex index = AttachmentLineageIndex.of(groupAttachments);

        Map<String, List<BasisDocumentRefDto>> result = new LinkedHashMap<>();
        for (MetadataStandardBasisDocument link : links) {
            if (!StringUtils.hasText(link.getTargetStandardKey())) {
                continue;
            }
            BasisDocumentRefDto dto = toBasisDocumentRefDto(link, index);
            result.computeIfAbsent(link.getTargetStandardKey(), ignored -> new ArrayList<>()).add(dto);
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Map<UUID, List<DocumentReferencedCodeSetDto>> resolveReferencedCodeSetsForAttachments(
        Collection<DataStandardAttachmentSummaryProjection> targetAttachments,
        Collection<DataStandardAttachmentSummaryProjection> allGroupAttachments
    ) {
        if (targetAttachments == null || targetAttachments.isEmpty() || codeDirectoryRepository == null) {
            return Map.of();
        }
        AttachmentLineageIndex index = AttachmentLineageIndex.of(allGroupAttachments);
        Set<UUID> allRelevantAttachmentIds = new LinkedHashSet<>();
        Map<UUID, Set<UUID>> lineageIdsByTarget = new HashMap<>();

        for (DataStandardAttachmentSummaryProjection att : targetAttachments) {
            if (att == null || att.getId() == null) {
                continue;
            }
            Set<UUID> relevantIds = isEffectiveStatus(att.getApprovalStatus())
                ? index.collectSelfAndAncestors(att.getId())
                : Set.of(att.getId());
            lineageIdsByTarget.put(att.getId(), relevantIds);
            allRelevantAttachmentIds.addAll(relevantIds);
        }
        if (allRelevantAttachmentIds.isEmpty()) {
            return Map.of();
        }

        List<MetadataStandardBasisDocument> links = basisRepository.findByStandardTypeAndBasisAttachmentIdIn(
            MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET,
            allRelevantAttachmentIds
        );
        if (links.isEmpty()) {
            return Map.of();
        }

        Set<String> codeTypeIds = links
            .stream()
            .map(MetadataStandardBasisDocument::getTargetStandardKey)
            .filter(StringUtils::hasText)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, StdCodeDirectory> directoriesById = new HashMap<>();
        if (!codeTypeIds.isEmpty()) {
            for (StdCodeDirectory dir : codeDirectoryRepository.findAllById(codeTypeIds)) {
                if (dir != null && StringUtils.hasText(dir.getCodeTypeId())) {
                    directoriesById.put(dir.getCodeTypeId(), dir);
                }
            }
        }

        Map<UUID, List<MetadataStandardBasisDocument>> linksByAttachmentId = new HashMap<>();
        for (MetadataStandardBasisDocument link : links) {
            linksByAttachmentId.computeIfAbsent(link.getBasisAttachmentId(), ignored -> new ArrayList<>()).add(link);
        }

        Map<UUID, List<DocumentReferencedCodeSetDto>> result = new LinkedHashMap<>();
        for (DataStandardAttachmentSummaryProjection att : targetAttachments) {
            if (att == null || att.getId() == null) {
                continue;
            }
            Set<UUID> relevantIds = lineageIdsByTarget.getOrDefault(att.getId(), Set.of());
            Map<String, DocumentReferencedCodeSetDto> dedupedByCodeSet = new LinkedHashMap<>();
            DataStandardAttachmentSummaryProjection latestActive = index.findLatestEffectiveDescendant(att.getId());
            String currentVersion = latestActive != null ? latestActive.getVersion() : att.getVersion();

            for (UUID refAttId : relevantIds) {
                for (MetadataStandardBasisDocument link : linksByAttachmentId.getOrDefault(refAttId, List.of())) {
                    StdCodeDirectory dir = directoriesById.get(link.getTargetStandardKey());
                    if (dir == null || Integer.valueOf(2).equals(dir.getStatus())) {
                        continue;
                    }
                    boolean outdated = isEffectiveStatus(att.getApprovalStatus())
                        ? !att.getId().equals(link.getBasisAttachmentId())
                        : (latestActive != null && !latestActive.getId().equals(link.getBasisAttachmentId()));
                    DocumentReferencedCodeSetDto item = new DocumentReferencedCodeSetDto();
                    item.setCodeTypeId(dir.getCodeTypeId());
                    item.setCodeTypeCode(dir.getCodeTypeCode());
                    item.setCodeTypeName(dir.getCodeTypeName());
                    item.setBizCatalog(dir.getBizCatalog());
                    item.setStatus(dir.getStatus());
                    item.setVersion(dir.getVersion());
                    item.setBasisAttachmentId(link.getBasisAttachmentId());
                    item.setBasisVersion(resolveLinkVersion(link, index));
                    item.setCurrentVersion(currentVersion);
                    item.setOutdated(outdated);

                    DocumentReferencedCodeSetDto existing = dedupedByCodeSet.get(dir.getCodeTypeId());
                    if (existing == null || (existing.isOutdated() && !item.isOutdated())) {
                        dedupedByCodeSet.put(dir.getCodeTypeId(), item);
                    }
                }
            }
            List<DocumentReferencedCodeSetDto> sorted = new ArrayList<>(dedupedByCodeSet.values());
            sorted.sort(
                Comparator
                    .comparing(DocumentReferencedCodeSetDto::isOutdated, Comparator.reverseOrder())
                    .thenComparing(
                        dto -> Objects.toString(dto.getCodeTypeName(), ""),
                        String.CASE_INSENSITIVE_ORDER
                    )
            );
            result.put(att.getId(), sorted);
        }
        return result;
    }

    public List<BasisDocumentRefDto> replaceCodeSetBasisDocuments(
        String codeTypeId,
        List<BasisDocumentSelectionRequest> selections
    ) {
        if (!StringUtils.hasText(codeTypeId) || selections == null) {
            return resolveBasisDocumentsForCodeSet(codeTypeId);
        }
        String normalizedKey = codeTypeId.trim();
        UUID syntheticId = MetadataStandardBasisDocument.deterministicCodeSetId(normalizedKey);
        List<MetadataStandardBasisDocument> existingLinks =
            basisRepository.findByStandardTypeAndTargetStandardKeyOrderByCreatedDateAsc(
                MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET,
                normalizedKey
            );
        Set<UUID> previouslyLinkedAttachmentIds = existingLinks
            .stream()
            .map(MetadataStandardBasisDocument::getBasisAttachmentId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

        List<UUID> requestedIds = selections
            .stream()
            .filter(Objects::nonNull)
            .map(BasisDocumentSelectionRequest::getAttachmentId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();

        Map<UUID, DataStandardAttachmentSummaryProjection> summariesById = new HashMap<>();
        if (!requestedIds.isEmpty()) {
            for (DataStandardAttachmentSummaryProjection row : attachmentRepository.findSummaryByIdIn(requestedIds)) {
                summariesById.put(row.getId(), row);
            }
        }

        List<MetadataStandardBasisDocument> toSave = new ArrayList<>();
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        Instant now = Instant.now();

        for (UUID attachmentId : requestedIds) {
            DataStandardAttachmentSummaryProjection att = summariesById.get(attachmentId);
            if (att == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "依据标准文件不存在：" + attachmentId);
            }
            boolean alreadyLinked = previouslyLinkedAttachmentIds.contains(attachmentId);
            if (!alreadyLinked && !isEffectiveStatus(att.getApprovalStatus())) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "仅已生效的标准文件可作为公共码表依据：" + att.getFileName()
                );
            }
            MetadataStandardBasisDocument link = new MetadataStandardBasisDocument();
            link.setStandardType(MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET);
            link.setTargetStandardId(syntheticId);
            link.setTargetStandardKey(normalizedKey);
            link.setDocumentStandardId(att.getStandardId());
            link.setBasisAttachmentId(att.getId());
            link.setBasisVersion(StringUtils.hasText(att.getVersion()) ? att.getVersion().trim() : null);
            link.setCreatedBy(actor);
            link.setCreatedDate(now);
            toSave.add(link);
        }

        basisRepository.deleteByStandardTypeAndTargetStandardKey(
            MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET,
            normalizedKey
        );
        basisRepository.flush();
        if (!toSave.isEmpty()) {
            basisRepository.saveAll(toSave);
        }
        return resolveBasisDocumentsForCodeSet(normalizedKey);
    }

    public List<DocumentReferencedCodeSetDto> bindCodeSetsToAttachment(
        UUID standardId,
        UUID attachmentId,
        Collection<String> requestedCodeTypeIds
    ) {
        if (codeDirectoryRepository == null) {
            return List.of();
        }
        List<DataStandardAttachmentSummaryProjection> groupAttachments = attachmentRepository.findSummaryByStandardIdIn(
            List.of(standardId)
        );
        AttachmentLineageIndex index = AttachmentLineageIndex.of(groupAttachments);
        DataStandardAttachmentSummaryProjection target = index.get(attachmentId);
        if (target == null || !Objects.equals(target.getStandardId(), standardId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "标准文件不存在");
        }
        if (!isEffectiveStatus(target.getApprovalStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已生效的标准文件支持维护适用公共码表关联");
        }

        Set<String> desiredCodeTypeIds = requestedCodeTypeIds == null
            ? Set.of()
            : requestedCodeTypeIds
                .stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        if (!desiredCodeTypeIds.isEmpty()) {
            Map<String, StdCodeDirectory> found = new HashMap<>();
            for (StdCodeDirectory item : codeDirectoryRepository.findAllById(desiredCodeTypeIds)) {
                found.put(item.getCodeTypeId(), item);
            }
            for (String codeTypeId : desiredCodeTypeIds) {
                StdCodeDirectory item = found.get(codeTypeId);
                if (item == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "公共码表不存在：" + codeTypeId);
                }
                if (Integer.valueOf(2).equals(item.getStatus())) {
                    throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "已废弃公共码表不可关联：" + formatCodeSetLabel(item)
                    );
                }
            }
        }

        Set<UUID> lineageIds = index.collectSelfAndAncestors(attachmentId);
        List<MetadataStandardBasisDocument> existingLineageLinks =
            basisRepository.findByStandardTypeAndBasisAttachmentIdIn(
                MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET,
                lineageIds
            );

        List<MetadataStandardBasisDocument> toDelete = new ArrayList<>();
        Set<String> alreadyAtExactTarget = new HashSet<>();
        for (MetadataStandardBasisDocument link : existingLineageLinks) {
            String key = link.getTargetStandardKey();
            if (key == null || !desiredCodeTypeIds.contains(key)) {
                toDelete.add(link);
            } else if (attachmentId.equals(link.getBasisAttachmentId())) {
                alreadyAtExactTarget.add(key);
            } else {
                toDelete.add(link);
            }
        }
        if (!toDelete.isEmpty()) {
            basisRepository.deleteAll(toDelete);
            basisRepository.flush();
        }

        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        Instant now = Instant.now();
        List<MetadataStandardBasisDocument> toInsert = new ArrayList<>();
        for (String codeTypeId : desiredCodeTypeIds) {
            if (alreadyAtExactTarget.contains(codeTypeId)) {
                continue;
            }
            MetadataStandardBasisDocument link = new MetadataStandardBasisDocument();
            link.setStandardType(MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET);
            link.setTargetStandardId(MetadataStandardBasisDocument.deterministicCodeSetId(codeTypeId));
            link.setTargetStandardKey(codeTypeId);
            link.setDocumentStandardId(standardId);
            link.setBasisAttachmentId(attachmentId);
            link.setBasisVersion(StringUtils.hasText(target.getVersion()) ? target.getVersion().trim() : null);
            link.setCreatedBy(actor);
            link.setCreatedDate(now);
            toInsert.add(link);
        }
        if (!toInsert.isEmpty()) {
            basisRepository.saveAll(toInsert);
        }

        return resolveReferencedCodeSetsForAttachments(List.of(target), groupAttachments).getOrDefault(
            attachmentId,
            List.of()
        );
    }

    public void deleteLinksForCodeSet(String codeTypeId) {
        if (!StringUtils.hasText(codeTypeId)) {
            return;
        }
        basisRepository.deleteByStandardTypeAndTargetStandardKey(
            MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET,
            codeTypeId.trim()
        );
    }

    @Transactional(readOnly = true)
    public void assertAttachmentDeletable(UUID standardId, UUID attachmentId) {
        if (standardId == null || attachmentId == null) {
            return;
        }
        List<DataStandardAttachmentSummaryProjection> groupAttachments = attachmentRepository.findSummaryByStandardIdIn(
            List.of(standardId)
        );
        AttachmentLineageIndex index = AttachmentLineageIndex.of(groupAttachments);
        Set<UUID> lineageIds = index.collectSelfAndAncestors(attachmentId);
        List<MetadataStandardBasisDocument> elementLinks = basisRepository.findByStandardTypeAndBasisAttachmentIdIn(
            MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT,
            lineageIds
        );
        List<MetadataStandard> activeElements = loadNonArchivedElements(elementLinks);
        List<StdCodeDirectory> activeCodeSets = loadActiveCodeSets(
            basisRepository.findByStandardTypeAndBasisAttachmentIdIn(
                MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET,
                lineageIds
            )
        );
        if (!activeElements.isEmpty() || !activeCodeSets.isEmpty()) {
            List<String> parts = new ArrayList<>();
            if (!activeElements.isEmpty()) {
                parts.add(activeElements.size() + " 项在用字段标准：" + summarizeElements(activeElements, 5));
            }
            if (!activeCodeSets.isEmpty()) {
                parts.add(activeCodeSets.size() + " 项在用公共码表：" + summarizeCodeSets(activeCodeSets, 5));
            }
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "该标准文件仍被以下在用标准作为依据引用，请先解除关联后再删除（" + String.join("；", parts) + "）"
            );
        }
    }

    @Transactional(readOnly = true)
    public void assertDocumentGroupDeletable(UUID documentStandardId) {
        if (documentStandardId == null) {
            return;
        }
        List<MetadataStandardBasisDocument> elementLinks = basisRepository.findByStandardTypeAndDocumentStandardId(
            MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT,
            documentStandardId
        );
        List<MetadataStandard> activeElements = loadNonArchivedElements(elementLinks);
        List<StdCodeDirectory> activeCodeSets = loadActiveCodeSets(
            basisRepository.findByStandardTypeAndDocumentStandardId(
                MetadataStandardBasisDocument.STANDARD_TYPE_CODE_SET,
                documentStandardId
            )
        );
        if (!activeElements.isEmpty() || !activeCodeSets.isEmpty()) {
            List<String> parts = new ArrayList<>();
            if (!activeElements.isEmpty()) {
                parts.add(activeElements.size() + " 项在用字段标准：" + summarizeElements(activeElements, 5));
            }
            if (!activeCodeSets.isEmpty()) {
                parts.add(activeCodeSets.size() + " 项在用公共码表：" + summarizeCodeSets(activeCodeSets, 5));
            }
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "该标准分组下的文件仍被以下在用标准引用，请先解除关联后再删除（" + String.join("；", parts) + "）"
            );
        }
    }

    public void deleteLinksForElement(UUID elementId) {
        if (elementId == null) {
            return;
        }
        basisRepository.deleteByStandardTypeAndTargetStandardId(
            MetadataStandardBasisDocument.STANDARD_TYPE_ELEMENT,
            elementId
        );
    }

    public String serializeBasisDocuments(List<BasisDocumentRefDto> docs) {
        if (docs == null || docs.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(docs);
        } catch (Exception ex) {
            return null;
        }
    }

    public List<BasisDocumentRefDto> deserializeBasisDocuments(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            List<BasisDocumentRefDto> parsed = objectMapper.readValue(json, BASIS_LIST_TYPE);
            return parsed == null ? List.of() : parsed;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private BasisDocumentRefDto toBasisDocumentRefDto(
        MetadataStandardBasisDocument link,
        AttachmentLineageIndex index
    ) {
        DataStandardAttachmentSummaryProjection cited = index.get(link.getBasisAttachmentId());
        DataStandardAttachmentSummaryProjection latestActive = cited != null
            ? index.findLatestEffectiveDescendant(cited.getId())
            : null;

        BasisDocumentRefDto dto = new BasisDocumentRefDto();
        dto.setDocumentStandardId(link.getDocumentStandardId());
        dto.setAttachmentId(link.getBasisAttachmentId());
        dto.setBasisVersion(resolveLinkVersion(link, index));

        if (cited != null) {
            dto.setDocumentStandardCode(cited.getStandardCode());
            dto.setDocumentStandardName(cited.getStandardName());
            dto.setDocumentDomain(cited.getStandardDomain());
            dto.setFileName(cited.getFileName());
        }

        if (latestActive != null) {
            dto.setCurrentAttachmentId(latestActive.getId());
            dto.setCurrentFileName(latestActive.getFileName());
            dto.setCurrentVersion(latestActive.getVersion());
            dto.setOutdated(!latestActive.getId().equals(link.getBasisAttachmentId()));
            dto.setArchived(false);
        } else {
            dto.setCurrentAttachmentId(cited != null ? cited.getId() : link.getBasisAttachmentId());
            dto.setCurrentFileName(cited != null ? cited.getFileName() : null);
            dto.setCurrentVersion(cited != null ? cited.getVersion() : link.getBasisVersion());
            dto.setOutdated(false);
            dto.setArchived(cited == null || !isEffectiveStatus(cited.getApprovalStatus()));
        }
        return dto;
    }

    private List<MetadataStandard> loadNonArchivedElements(List<MetadataStandardBasisDocument> links) {
        if (links == null || links.isEmpty()) {
            return List.of();
        }
        Set<UUID> ids = links
            .stream()
            .map(MetadataStandardBasisDocument::getTargetStandardId)
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (ids.isEmpty()) {
            return List.of();
        }
        List<MetadataStandard> active = new ArrayList<>();
        for (MetadataStandard element : metadataStandardRepository.findAllById(ids)) {
            if (element != null && element.getStatus() != DataStandardStatus.ARCHIVED) {
                active.add(element);
            }
        }
        active.sort(Comparator.comparing(MetadataStandardBasisDocumentService::formatElementLabel, String.CASE_INSENSITIVE_ORDER));
        return active;
    }

    private static String summarizeElements(List<MetadataStandard> elements, int maxItems) {
        String joined = elements
            .stream()
            .limit(maxItems)
            .map(MetadataStandardBasisDocumentService::formatElementLabel)
            .collect(Collectors.joining("、"));
        if (elements.size() > maxItems) {
            return joined + " 等 " + elements.size() + " 项";
        }
        return joined;
    }

    private static String formatElementLabel(MetadataStandard element) {
        String cn = StringUtils.hasText(element.getFieldNameCn()) ? element.getFieldNameCn().trim() : "";
        String en = StringUtils.hasText(element.getFieldNameEn()) ? element.getFieldNameEn().trim() : "";
        if (!cn.isEmpty() && !en.isEmpty()) {
            return cn + "(" + en + ")";
        }
        return !cn.isEmpty() ? cn : (!en.isEmpty() ? en : String.valueOf(element.getId()));
    }

    private List<StdCodeDirectory> loadActiveCodeSets(List<MetadataStandardBasisDocument> links) {
        if (links == null || links.isEmpty() || codeDirectoryRepository == null) {
            return List.of();
        }
        Set<String> keys = links
            .stream()
            .map(MetadataStandardBasisDocument::getTargetStandardKey)
            .filter(StringUtils::hasText)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (keys.isEmpty()) {
            return List.of();
        }
        List<StdCodeDirectory> active = new ArrayList<>();
        for (StdCodeDirectory dir : codeDirectoryRepository.findAllById(keys)) {
            if (dir != null && !Integer.valueOf(2).equals(dir.getStatus())) {
                active.add(dir);
            }
        }
        active.sort(Comparator.comparing(MetadataStandardBasisDocumentService::formatCodeSetLabel, String.CASE_INSENSITIVE_ORDER));
        return active;
    }

    private static String summarizeCodeSets(List<StdCodeDirectory> codeSets, int maxItems) {
        String joined = codeSets
            .stream()
            .limit(maxItems)
            .map(MetadataStandardBasisDocumentService::formatCodeSetLabel)
            .collect(Collectors.joining("、"));
        if (codeSets.size() > maxItems) {
            return joined + " 等 " + codeSets.size() + " 项";
        }
        return joined;
    }

    private static String formatCodeSetLabel(StdCodeDirectory dir) {
        String name = StringUtils.hasText(dir.getCodeTypeName()) ? dir.getCodeTypeName().trim() : "";
        String code = StringUtils.hasText(dir.getCodeTypeCode()) ? dir.getCodeTypeCode().trim() : "";
        if (!name.isEmpty() && !code.isEmpty()) {
            return name + "(" + code + ")";
        }
        return !name.isEmpty() ? name : (!code.isEmpty() ? code : String.valueOf(dir.getCodeTypeId()));
    }

    private static String resolveLinkVersion(MetadataStandardBasisDocument link, AttachmentLineageIndex index) {
        if (StringUtils.hasText(link.getBasisVersion())) {
            return link.getBasisVersion().trim();
        }
        DataStandardAttachmentSummaryProjection cited = index.get(link.getBasisAttachmentId());
        return cited != null ? cited.getVersion() : null;
    }

    private static DataStandardStatus effectiveElementStatus(MetadataStandard element) {
        return Objects.requireNonNullElse(element.getStatus(), DataStandardStatus.DRAFT);
    }

    static boolean isEffectiveStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return true;
        }
        String upper = status.trim().toUpperCase(Locale.ROOT);
        return "ACTIVE".equals(upper) || "APPROVED".equals(upper) || "PENDING_DELETE".equals(upper);
    }

    static boolean isHistoricalOrEffectiveStatus(String status) {
        if (isEffectiveStatus(status)) {
            return true;
        }
        String upper = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return "ARCHIVED".equals(upper);
    }

    static final class AttachmentLineageIndex {

        private final Map<UUID, DataStandardAttachmentSummaryProjection> byId;
        private final Map<UUID, List<DataStandardAttachmentSummaryProjection>> childrenBySupersedesId;

        private AttachmentLineageIndex(
            Map<UUID, DataStandardAttachmentSummaryProjection> byId,
            Map<UUID, List<DataStandardAttachmentSummaryProjection>> childrenBySupersedesId
        ) {
            this.byId = byId;
            this.childrenBySupersedesId = childrenBySupersedesId;
        }

        static AttachmentLineageIndex of(Collection<DataStandardAttachmentSummaryProjection> rows) {
            if (rows == null || rows.isEmpty()) {
                return new AttachmentLineageIndex(Map.of(), Map.of());
            }
            Map<UUID, DataStandardAttachmentSummaryProjection> byId = new LinkedHashMap<>();
            Map<UUID, List<DataStandardAttachmentSummaryProjection>> children = new HashMap<>();
            for (DataStandardAttachmentSummaryProjection row : rows) {
                if (row == null || row.getId() == null) {
                    continue;
                }
                byId.put(row.getId(), row);
                if (row.getSupersedesAttachmentId() != null) {
                    children.computeIfAbsent(row.getSupersedesAttachmentId(), ignored -> new ArrayList<>()).add(row);
                }
            }
            return new AttachmentLineageIndex(byId, children);
        }

        DataStandardAttachmentSummaryProjection get(UUID id) {
            return id == null ? null : byId.get(id);
        }

        Set<UUID> collectSelfAndAncestors(UUID startId) {
            Set<UUID> visited = new LinkedHashSet<>();
            UUID cursor = startId;
            while (cursor != null && visited.add(cursor)) {
                DataStandardAttachmentSummaryProjection row = byId.get(cursor);
                cursor = row != null ? row.getSupersedesAttachmentId() : null;
            }
            return visited;
        }

        DataStandardAttachmentSummaryProjection findLatestEffectiveDescendant(UUID startId) {
            DataStandardAttachmentSummaryProjection start = byId.get(startId);
            if (start == null) {
                return null;
            }
            if (isEffectiveStatus(start.getApprovalStatus())) {
                return start;
            }
            Deque<UUID> queue = new ArrayDeque<>();
            Set<UUID> visited = new HashSet<>();
            queue.add(startId);
            visited.add(startId);
            DataStandardAttachmentSummaryProjection best = null;

            while (!queue.isEmpty()) {
                UUID current = queue.poll();
                for (DataStandardAttachmentSummaryProjection child : childrenBySupersedesId.getOrDefault(current, List.of())) {
                    if (child.getId() == null || !visited.add(child.getId())) {
                        continue;
                    }
                    if (!isHistoricalOrEffectiveStatus(child.getApprovalStatus())) {
                        continue;
                    }
                    if (isEffectiveStatus(child.getApprovalStatus())) {
                        if (best == null || compareFreshness(child, best) > 0) {
                            best = child;
                        }
                    }
                    queue.add(child.getId());
                }
            }
            return best;
        }

        List<DataStandardAttachmentSummaryProjection> collectFullVersionChain(UUID targetId) {
            if (targetId == null || !byId.containsKey(targetId)) {
                return Collections.emptyList();
            }
            // Walk back to root ancestor first
            UUID root = targetId;
            Set<UUID> backVisited = new HashSet<>();
            backVisited.add(root);
            while (true) {
                DataStandardAttachmentSummaryProjection cur = byId.get(root);
                UUID parent = cur != null ? cur.getSupersedesAttachmentId() : null;
                if (parent == null || !byId.containsKey(parent) || !backVisited.add(parent)) {
                    break;
                }
                root = parent;
            }
            // BFS forward from root to collect entire lineage family
            List<DataStandardAttachmentSummaryProjection> chain = new ArrayList<>();
            Deque<UUID> queue = new ArrayDeque<>();
            Set<UUID> seen = new HashSet<>();
            queue.add(root);
            seen.add(root);
            while (!queue.isEmpty()) {
                UUID current = queue.poll();
                DataStandardAttachmentSummaryProjection node = byId.get(current);
                if (node != null) {
                    chain.add(node);
                }
                for (DataStandardAttachmentSummaryProjection child : childrenBySupersedesId.getOrDefault(current, List.of())) {
                    if (child.getId() != null && seen.add(child.getId())) {
                        queue.add(child.getId());
                    }
                }
            }
            chain.sort((a, b) -> compareFreshness(b, a));
            return chain;
        }

        private static int compareFreshness(
            DataStandardAttachmentSummaryProjection a,
            DataStandardAttachmentSummaryProjection b
        ) {
            Instant ta = latestTimestamp(a);
            Instant tb = latestTimestamp(b);
            if (ta != null && tb != null) {
                int cmp = ta.compareTo(tb);
                if (cmp != 0) {
                    return cmp;
                }
            } else if (ta != null) {
                return 1;
            } else if (tb != null) {
                return -1;
            }
            return Objects.toString(a.getVersion(), "").compareToIgnoreCase(Objects.toString(b.getVersion(), ""));
        }

        private static Instant latestTimestamp(DataStandardAttachmentSummaryProjection row) {
            if (row.getApprovedAt() != null) {
                return row.getApprovedAt();
            }
            if (row.getSubmittedAt() != null) {
                return row.getSubmittedAt();
            }
            return row.getCreatedDate();
        }
    }
}
