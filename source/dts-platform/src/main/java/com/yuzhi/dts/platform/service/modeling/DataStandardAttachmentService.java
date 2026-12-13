package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.Workflow;
import com.yuzhi.dts.platform.config.DataStandardProperties;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.modeling.DataStandard;
import com.yuzhi.dts.platform.domain.modeling.DataStandardAttachment;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentRepository;
import com.yuzhi.dts.platform.repository.modeling.DataStandardAttachmentSummaryProjection;
import com.yuzhi.dts.platform.repository.modeling.DataStandardRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardAttachmentContent;
import com.yuzhi.dts.platform.service.modeling.dto.DataStandardAttachmentDto;
import com.yuzhi.dts.platform.service.modeling.dto.DocumentReferencedCodeSetDto;
import com.yuzhi.dts.platform.service.modeling.dto.DocumentReferencedElementDto;
import jakarta.persistence.EntityNotFoundException;
import jakarta.transaction.Transactional;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.crypto.SecretKey;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class DataStandardAttachmentService {

    @org.springframework.beans.factory.annotation.Autowired
    private AdminWorkflowConfigClient workflows;

    private final DataStandardRepository standardRepository;
    private final DataStandardAttachmentRepository attachmentRepository;
    private final DataStandardProperties properties;
    private final DataStandardSecurity security;

    @Autowired(required = false)
    private GovernanceProperties governanceProperties;

    @Autowired(required = false)
    private MetadataStandardBasisDocumentService basisDocumentService;

    public DataStandardAttachmentService(
        DataStandardRepository standardRepository,
        DataStandardAttachmentRepository attachmentRepository,
        DataStandardProperties properties,
        DataStandardSecurity security
    ) {
        this.standardRepository = standardRepository;
        this.attachmentRepository = attachmentRepository;
        this.properties = properties;
        this.security = security;
    }

    public void setGovernanceProperties(GovernanceProperties governanceProperties) {
        this.governanceProperties = governanceProperties;
    }

    public void setBasisDocumentService(MetadataStandardBasisDocumentService basisDocumentService) {
        this.basisDocumentService = basisDocumentService;
    }

    public DataStandardAttachmentDto upload(UUID standardId, MultipartFile file, String version, String activeDeptHeader) {
        return upload(standardId, file, version, activeDeptHeader, null, null, null);
    }

    public DataStandardAttachmentDto upload(
        UUID standardId,
        MultipartFile file,
        String version,
        String activeDeptHeader,
        UUID replaceAttachmentId,
        String changeReason
    ) {
        return upload(standardId, file, version, activeDeptHeader, replaceAttachmentId, changeReason, null);
    }

    public DataStandardAttachmentDto upload(
        UUID standardId,
        MultipartFile file,
        String version,
        String activeDeptHeader,
        UUID replaceAttachmentId,
        String changeReason,
        List<UUID> elementIds
    ) {
        DataStandard standard = loadStandard(standardId);
        security.ensureWritable(standard, activeDeptHeader);
        DataStandardAttachment replaced = null;
        if (replaceAttachmentId != null) {
            replaced = attachmentRepository
                .findByIdAndStandard(replaceAttachmentId, standard)
                .orElseThrow(() -> new EntityNotFoundException("待替换的原附件不存在"));
            if (!isActiveStatus(replaced.getApprovalStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅现行生效附件允许提交替换申请");
            }
            if (attachmentRepository.existsBySupersedesAttachmentIdAndApprovalStatus(replaceAttachmentId, "PENDING_REPLACE")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该原件已有待审批的替换申请，请勿重复提交");
            }
        }
        String extension = validateFile(file);
        SecretKey secretKey = resolveKey();
        byte[] bytes = toBytes(file);
        String detectedContentType = AttachmentSignatureValidator.validate(extension, bytes);
        byte[] iv = DataStandardCrypto.randomIv();
        byte[] cipher = DataStandardCrypto.encrypt(bytes, secretKey, iv);

        String strategy = String.valueOf(properties.getAttachment().getStorageStrategy());
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        boolean relaxed = governanceProperties != null && governanceProperties.isRelaxed();
        boolean automatic = !relaxed && workflows != null && workflows.automatic(Workflow.STANDARD_ATTACHMENT);

        DataStandardAttachment attachment = new DataStandardAttachment();
        attachment.setStandard(standard);
        attachment.setVersion(StringUtils.hasText(version) ? version : standard.getCurrentVersion());
        attachment.setFileName(file.getOriginalFilename());
        attachment.setContentType(detectedContentType);
        attachment.setFileSize(file.getSize());
        attachment.setSha256(DataStandardCrypto.sha256(bytes));
        attachment.setKeyVersion(properties.getKeyVersion());
        attachment.setIv(iv);
        attachment.setSupersedesAttachmentId(replaceAttachmentId);
        attachment.setChangeReason(StringUtils.hasText(changeReason) ? changeReason.trim() : null);
        attachment.setSubmittedBy(actor);
        attachment.setSubmittedAt(Instant.now());
        if (relaxed || automatic) {
            if (replaced != null) {
                replaced.setApprovalStatus("ARCHIVED");
                attachmentRepository.save(replaced);
            }
            attachment.setApprovalStatus("ACTIVE");
            if (automatic) attachment.setApprovalComment(AdminWorkflowConfigClient.AUTO_REASON);
            attachment.setApprovedBy(automatic ? AdminWorkflowConfigClient.SYSTEM : actor);
            attachment.setApprovedAt(Instant.now());
        } else {
            attachment.setApprovalStatus(replaceAttachmentId != null ? "PENDING_REPLACE" : "PENDING_CREATE");
        }

        try {
            if ("filesystem".equalsIgnoreCase(strategy)) {
                attachment.setCipherBlob(null);
                attachment = attachmentRepository.save(attachment);
                if (replaceAttachmentId != null) {
                    attachmentRepository.flush();
                }
                writeEncryptedToFilesystem(standard.getId(), attachment.getId(), cipher);
            } else {
                attachment.setCipherBlob(cipher);
                attachment = attachmentRepository.save(attachment);
                if (replaceAttachmentId != null) {
                    attachmentRepository.flush();
                }
            }
            DataStandardAttachmentDto dto = DataStandardMapper.toDto(attachment);
            if (
                basisDocumentService != null &&
                elementIds != null &&
                !elementIds.isEmpty() &&
                isActiveStatus(attachment.getApprovalStatus())
            ) {
                dto.setReferencedElements(
                    basisDocumentService.bindElementsToAttachment(standard.getId(), attachment.getId(), elementIds)
                );
            }
            return dto;
        } catch (DataIntegrityViolationException ex) {
            if (isPendingReplaceUniqueViolation(ex)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该原件已有待审批的替换申请，请勿重复提交", ex);
            }
            throw ex;
        }
    }

    public DataStandardAttachmentDto requestDelete(UUID standardId, UUID attachmentId, String changeReason, String activeDeptHeader) {
        DataStandard standard = loadStandard(standardId);
        security.ensureWritable(standard, activeDeptHeader);
        DataStandardAttachment attachment = attachmentRepository
            .findByIdAndStandard(attachmentId, standard)
            .orElseThrow(() -> new EntityNotFoundException("附件不存在"));
        String currentStatus = attachment.getApprovalStatus();
        if ("PENDING_DELETE".equalsIgnoreCase(currentStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该附件已提交删除审批，请勿重复申请");
        }
        if (!isActiveStatus(currentStatus)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已生效附件可发起删除申请，当前状态：" + currentStatus);
        }
        if (attachmentRepository.existsBySupersedesAttachmentIdAndApprovalStatus(attachmentId, "PENDING_REPLACE")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该附件已有待审批的替换申请，暂不可发起删除申请");
        }
        if (basisDocumentService != null) {
            basisDocumentService.assertAttachmentDeletable(standardId, attachmentId);
        }
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        boolean relaxed = governanceProperties != null && governanceProperties.isRelaxed();
        boolean automatic = !relaxed && workflows != null && workflows.automatic(Workflow.STANDARD_ATTACHMENT);
        if (relaxed || automatic) {
            attachment.setApprovalStatus("ARCHIVED");
            attachment.setApprovedBy(automatic ? AdminWorkflowConfigClient.SYSTEM : actor);
            attachment.setApprovedAt(Instant.now());
            attachment.setSubmittedBy(actor);
            attachment.setSubmittedAt(Instant.now());
            attachment.setChangeReason(changeReason);
            attachment.setApprovalComment(automatic ? AdminWorkflowConfigClient.AUTO_REASON : "宽松模式直接归档删除");
            attachmentRepository.save(attachment);
            return DataStandardMapper.toDto(attachment);
        }
        attachment.setApprovalStatus("PENDING_DELETE");
        attachment.setChangeReason(StringUtils.hasText(changeReason) ? changeReason.trim() : "申请删除附件");
        attachment.setSubmittedBy(actor);
        attachment.setSubmittedAt(Instant.now());
        attachmentRepository.save(attachment);
        return DataStandardMapper.toDto(attachment);
    }

    public DataStandardAttachmentDto approve(UUID standardId, UUID attachmentId, String comment, String activeDeptHeader) {
        DataStandard standard = loadStandard(standardId);
        security.ensureWritable(standard, activeDeptHeader);
        DataStandardAttachment attachment = attachmentRepository
            .findByIdAndStandard(attachmentId, standard)
            .orElseThrow(() -> new EntityNotFoundException("附件不存在"));
        String status = attachment.getApprovalStatus();
        if (status == null || !status.startsWith("PENDING_")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该附件当前不是待审批状态：" + status);
        }
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        boolean relaxed = governanceProperties != null && governanceProperties.isRelaxed();
        if (!relaxed && workflows != null) workflows.requireReviewer(Workflow.STANDARD_ATTACHMENT);
        if (
            !relaxed &&
            StringUtils.hasText(attachment.getSubmittedBy()) &&
            StringUtils.hasText(actor) &&
            attachment.getSubmittedBy().trim().equalsIgnoreCase(actor.trim())
        ) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "严格审批模式下，提交人不能审批本人提交的附件维护申请");
        }
        if ("PENDING_DELETE".equals(status)) {
            if (basisDocumentService != null) {
                basisDocumentService.assertAttachmentDeletable(standardId, attachmentId);
            }
            attachment.setApprovedBy(actor);
            attachment.setApprovedAt(Instant.now());
            attachment.setApprovalComment(StringUtils.hasText(comment) ? comment.trim() : "审批通过");
            attachment.setApprovalStatus("ARCHIVED");
            attachmentRepository.save(attachment);
            return DataStandardMapper.toDto(attachment);
        }
        DataStandardAttachment oldAtt = null;
        if ("PENDING_REPLACE".equals(status) && attachment.getSupersedesAttachmentId() != null) {
            oldAtt = attachmentRepository
                .findByIdForUpdate(attachment.getSupersedesAttachmentId())
                .filter(candidate ->
                    candidate.getStandard() == null ||
                    candidate.getStandard().getId() == null ||
                    candidate.getStandard().getId().equals(standard.getId())
                )
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "原附件已失效或已被其他替换申请归档，不能重复生效"));
            if (!isActiveStatus(oldAtt.getApprovalStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "原附件已失效或已被其他替换申请归档，不能重复生效");
            }
        }
        if (oldAtt != null) {
            oldAtt.setApprovalStatus("ARCHIVED");
            attachmentRepository.save(oldAtt);
        }
        attachment.setApprovedBy(actor);
        attachment.setApprovedAt(Instant.now());
        attachment.setApprovalComment(StringUtils.hasText(comment) ? comment.trim() : "审批通过");
        attachment.setApprovalStatus("ACTIVE");
        attachmentRepository.save(attachment);
        return DataStandardMapper.toDto(attachment);
    }

    public DataStandardAttachmentDto reject(UUID standardId, UUID attachmentId, String comment, String activeDeptHeader) {
        DataStandard standard = loadStandard(standardId);
        security.ensureWritable(standard, activeDeptHeader);
        DataStandardAttachment attachment = attachmentRepository
            .findByIdAndStandard(attachmentId, standard)
            .orElseThrow(() -> new EntityNotFoundException("附件不存在"));
        String status = attachment.getApprovalStatus();
        if (status == null || !status.startsWith("PENDING_")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该附件当前不是待审批状态：" + status);
        }
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        boolean relaxed = governanceProperties != null && governanceProperties.isRelaxed();
        if (!relaxed && workflows != null) workflows.requireReviewer(Workflow.STANDARD_ATTACHMENT);
        if (
            !relaxed &&
            StringUtils.hasText(attachment.getSubmittedBy()) &&
            StringUtils.hasText(actor) &&
            attachment.getSubmittedBy().trim().equalsIgnoreCase(actor.trim())
        ) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "严格审批模式下，提交人不能驳回本人提交的附件维护申请");
        }
        attachment.setApprovedBy(actor);
        attachment.setApprovedAt(Instant.now());
        attachment.setApprovalComment(StringUtils.hasText(comment) ? comment.trim() : "审批驳回");
        if ("PENDING_DELETE".equals(status)) {
            attachment.setApprovalStatus("ACTIVE");
        } else {
            attachment.setApprovalStatus("REJECTED");
        }
        attachmentRepository.save(attachment);
        return DataStandardMapper.toDto(attachment);
    }

    public DataStandardAttachmentDto withdraw(UUID standardId, UUID attachmentId, String activeDeptHeader) {
        DataStandard standard = loadStandard(standardId);
        security.ensureWritable(standard, activeDeptHeader);
        DataStandardAttachment attachment = attachmentRepository
            .findByIdAndStandard(attachmentId, standard)
            .orElseThrow(() -> new EntityNotFoundException("附件不存在"));
        String status = attachment.getApprovalStatus();
        String normalizedStatus = StringUtils.hasText(status) ? status.trim().toUpperCase(Locale.ROOT) : "";
        if (!normalizedStatus.startsWith("PENDING_")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅待审批状态的附件申请可撤回，当前状态：" + status);
        }
        String actor = SecurityUtils.getCurrentUserLogin().orElse("");
        boolean isSubmitter =
            StringUtils.hasText(attachment.getSubmittedBy()) &&
            StringUtils.hasText(actor) &&
            attachment.getSubmittedBy().trim().equalsIgnoreCase(actor.trim());
        boolean isAdmin =
            SecurityUtils.isOpAdminAccount() ||
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.ADMIN);
        if (!isSubmitter && !isAdmin) {
            throw new AccessDeniedException("仅原提交人或维护管理员可撤回该附件申请");
        }
        if ("PENDING_DELETE".equals(normalizedStatus)) {
            attachment.setApprovalStatus("ACTIVE");
            attachment.setChangeReason(null);
            attachment.setSubmittedBy(null);
            attachment.setSubmittedAt(null);
        } else {
            attachment.setApprovalStatus("WITHDRAWN");
            attachment.setApprovalComment("申请人已撤回申请");
        }
        attachmentRepository.save(attachment);
        return DataStandardMapper.toDto(attachment);
    }

    public List<DataStandardAttachmentDto> listPendingApprovals() {
        return attachmentRepository
            .findByApprovalStatusStartingWithOrderBySubmittedAtDesc("PENDING_")
            .stream()
            .map(DataStandardMapper::toDto)
            .toList();
    }

    public Map<String, Object> listAll(
        String keyword,
        String domain,
        String format,
        String status,
        UUID standardId,
        int page,
        int size,
        String activeDeptHeader
    ) {
        boolean canMaintain = canMaintainAttachments();
        List<DataStandardAttachmentSummaryProjection> allRows = attachmentRepository.findAllSummaryOrderByLatestActivityDesc();
        List<DataStandardAttachmentSummaryProjection> visibleRows = canMaintain
            ? allRows
            : allRows.stream().filter(this::isProjectionVisibleToNormalReader).toList();

        String kw = StringUtils.hasText(keyword) ? keyword.trim().toLowerCase(Locale.ROOT) : "";
        String dom = StringUtils.hasText(domain) ? domain.trim() : "";
        String fmt = StringUtils.hasText(format) ? format.trim().toUpperCase(Locale.ROOT) : "";
        String statusKey = StringUtils.hasText(status) ? status.trim().toUpperCase(Locale.ROOT) : "ALL";

        // Index pending replacements targeting active rows so active rows show in-flight badges
        Map<UUID, DataStandardAttachmentSummaryProjection> pendingReplaceByTarget = new HashMap<>();
        if (canMaintain) {
            for (DataStandardAttachmentSummaryProjection row : visibleRows) {
                if (
                    row.getSupersedesAttachmentId() != null &&
                    "PENDING_REPLACE".equalsIgnoreCase(Objects.toString(row.getApprovalStatus(), ""))
                ) {
                    pendingReplaceByTarget.putIfAbsent(row.getSupersedesAttachmentId(), row);
                }
            }
        }

        List<DataStandardAttachmentSummaryProjection> scoped = visibleRows
            .stream()
            .filter(row -> standardId == null || Objects.equals(standardId, row.getStandardId()))
            .filter(row -> dom.isEmpty() || dom.equalsIgnoreCase(Objects.toString(row.getStandardDomain(), "").trim()))
            .filter(row -> fmt.isEmpty() || fmt.equalsIgnoreCase(DataStandardMapper.extractFormat(row.getFileName())))
            .filter(row -> matchesKeyword(row, kw))
            .toList();

        long countAll = 0;
        long countActive = 0;
        long countPending = 0;
        long countArchived = 0;
        long countRejected = 0;
        for (DataStandardAttachmentSummaryProjection row : scoped) {
            String st = normalizeStatus(row.getApprovalStatus());
            if ("ARCHIVED".equals(st)) {
                countArchived++;
            } else {
                countAll++;
            }
            if (isEffectiveStatus(st)) {
                countActive++;
            }
            if (st.startsWith("PENDING_")) {
                countPending++;
            }
            if ("REJECTED".equals(st) || "WITHDRAWN".equals(st)) {
                countRejected++;
            }
        }

        List<DataStandardAttachmentSummaryProjection> matched = scoped
            .stream()
            .filter(row -> matchesStatusFilter(row.getApprovalStatus(), statusKey, canMaintain))
            .toList();

        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        int fromIndex = Math.min(safePage * safeSize, matched.size());
        int toIndex = Math.min(fromIndex + safeSize, matched.size());
        List<DataStandardAttachmentSummaryProjection> pageSlice = matched.subList(fromIndex, toIndex);

        MetadataStandardBasisDocumentService.AttachmentLineageIndex lineageIndex =
            MetadataStandardBasisDocumentService.AttachmentLineageIndex.of(visibleRows);
        Map<UUID, List<DocumentReferencedElementDto>> refsByAttachment = basisDocumentService != null
            ? basisDocumentService.resolveReferencedElementsForAttachments(pageSlice, allRows)
            : Map.of();
        Map<UUID, List<DocumentReferencedCodeSetDto>> codeSetRefsByAttachment = basisDocumentService != null
            ? basisDocumentService.resolveReferencedCodeSetsForAttachments(pageSlice, allRows)
            : Map.of();

        List<DataStandardAttachmentDto> content = pageSlice
            .stream()
            .map(row -> {
                DataStandardAttachmentDto dto = DataStandardMapper.toDto(row);
                DataStandardAttachmentSummaryProjection pendingRep = pendingReplaceByTarget.get(row.getId());
                if (pendingRep != null) {
                    dto.setPendingAttachmentId(pendingRep.getId());
                    dto.setPendingApprovalStatus(pendingRep.getApprovalStatus());
                    dto.setPendingVersion(pendingRep.getVersion());
                    dto.setPendingSubmittedBy(pendingRep.getSubmittedBy());
                }
                List<DataStandardAttachmentSummaryProjection> chain = lineageIndex.collectFullVersionChain(row.getId());
                dto.setVersionCount(Math.max(1, chain.size()));
                dto.setReferencedElements(refsByAttachment.getOrDefault(row.getId(), List.of()));
                dto.setReferencedCodeSets(codeSetRefsByAttachment.getOrDefault(row.getId(), List.of()));
                return dto;
            })
            .toList();

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("all", countAll);
        counts.put("active", countActive);
        counts.put("pending", canMaintain ? countPending : 0L);
        counts.put("archived", canMaintain ? countArchived : 0L);
        counts.put("rejected", canMaintain ? countRejected : 0L);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", content);
        result.put("total", matched.size());
        result.put("page", safePage);
        result.put("size", safeSize);
        result.put("counts", counts);
        return result;
    }

    public List<DataStandardAttachmentDto> listVersionChain(UUID standardId, UUID attachmentId, String activeDeptHeader) {
        DataStandard standard = loadStandard(standardId);
        security.ensureReadable(standard, activeDeptHeader);
        boolean canMaintain = canMaintainAttachments();
        List<DataStandardAttachmentSummaryProjection> groupRows = attachmentRepository.findSummaryByStandardIdIn(
            List.of(standardId)
        );
        MetadataStandardBasisDocumentService.AttachmentLineageIndex index =
            MetadataStandardBasisDocumentService.AttachmentLineageIndex.of(groupRows);
        DataStandardAttachmentSummaryProjection target = index.get(attachmentId);
        if (target == null) {
            throw new EntityNotFoundException("附件不存在");
        }
        if (!canMaintain && !isProjectionVisibleToNormalReader(target)) {
            throw new AccessDeniedException("附件尚未审批生效或已驳回/归档，无权查看版本历史");
        }
        List<DataStandardAttachmentSummaryProjection> chain = index
            .collectFullVersionChain(attachmentId)
            .stream()
            .filter(row -> canMaintain || isProjectionVisibleToNormalReader(row))
            .toList();
        Map<UUID, List<DocumentReferencedElementDto>> refsByAttachment = basisDocumentService != null
            ? basisDocumentService.resolveReferencedElementsForAttachments(chain, groupRows)
            : Map.of();
        Map<UUID, List<DocumentReferencedCodeSetDto>> codeSetRefsByAttachment = basisDocumentService != null
            ? basisDocumentService.resolveReferencedCodeSetsForAttachments(chain, groupRows)
            : Map.of();
        return chain
            .stream()
            .map(row -> {
                DataStandardAttachmentDto dto = DataStandardMapper.toDto(row);
                dto.setVersionCount(chain.size());
                dto.setReferencedElements(refsByAttachment.getOrDefault(row.getId(), List.of()));
                dto.setReferencedCodeSets(codeSetRefsByAttachment.getOrDefault(row.getId(), List.of()));
                return dto;
            })
            .toList();
    }

    public List<DocumentReferencedElementDto> bindBasisElements(
        UUID standardId,
        UUID attachmentId,
        List<UUID> elementIds,
        String activeDeptHeader
    ) {
        DataStandard standard = loadStandard(standardId);
        security.ensureWritable(standard, activeDeptHeader);
        if (basisDocumentService == null) {
            return List.of();
        }
        return basisDocumentService.bindElementsToAttachment(standardId, attachmentId, elementIds);
    }

    public List<DocumentReferencedCodeSetDto> bindBasisCodeSets(
        UUID standardId,
        UUID attachmentId,
        List<String> codeTypeIds,
        String activeDeptHeader
    ) {
        DataStandard standard = loadStandard(standardId);
        security.ensureWritable(standard, activeDeptHeader);
        if (basisDocumentService == null) {
            return List.of();
        }
        return basisDocumentService.bindCodeSetsToAttachment(standardId, attachmentId, codeTypeIds);
    }

    private boolean matchesKeyword(DataStandardAttachmentSummaryProjection row, String kw) {
        if (kw.isEmpty()) {
            return true;
        }
        return (
            containsLower(row.getFileName(), kw) ||
            containsLower(row.getStandardName(), kw) ||
            containsLower(row.getStandardCode(), kw) ||
            containsLower(row.getStandardDomain(), kw) ||
            containsLower(row.getVersion(), kw) ||
            containsLower(row.getChangeReason(), kw)
        );
    }

    private static boolean containsLower(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private boolean matchesStatusFilter(String rawStatus, String statusKey, boolean canMaintain) {
        String st = normalizeStatus(rawStatus);
        if (!canMaintain) {
            return isEffectiveStatus(st);
        }
        return switch (statusKey) {
            case "ACTIVE" -> isEffectiveStatus(st);
            case "PENDING" -> st.startsWith("PENDING_");
            case "ARCHIVED" -> "ARCHIVED".equals(st);
            case "REJECTED" -> "REJECTED".equals(st) || "WITHDRAWN".equals(st);
            default -> !"ARCHIVED".equals(st);
        };
    }

    private boolean isProjectionVisibleToNormalReader(DataStandardAttachmentSummaryProjection row) {
        return row != null && isEffectiveStatus(normalizeStatus(row.getApprovalStatus()));
    }

    private static String normalizeStatus(String status) {
        return StringUtils.hasText(status) ? status.trim().toUpperCase(Locale.ROOT) : "ACTIVE";
    }

    private static boolean isEffectiveStatus(String normalizedUpperStatus) {
        return (
            "ACTIVE".equals(normalizedUpperStatus) ||
            "APPROVED".equals(normalizedUpperStatus) ||
            "PENDING_DELETE".equals(normalizedUpperStatus)
        );
    }

    public List<DataStandardAttachmentDto> list(UUID standardId, String activeDeptHeader) {
        return list(standardId, activeDeptHeader, false);
    }

    public List<DataStandardAttachmentDto> list(UUID standardId, String activeDeptHeader, boolean includePending) {
        DataStandard standard = loadStandard(standardId);
        security.ensureReadable(standard, activeDeptHeader);
        boolean allowPending = includePending && canMaintainAttachments();
        return attachmentRepository
            .findByStandardOrderByCreatedDateDesc(standard)
            .stream()
            .filter(att -> allowPending ? !"ARCHIVED".equalsIgnoreCase(att.getApprovalStatus()) : isVisibleToNormalReader(att))
            .map(DataStandardMapper::toDto)
            .toList();
    }

    public DataStandardAttachmentContent download(UUID standardId, UUID attachmentId, String activeDeptHeader) {
        DataStandard standard = loadStandard(standardId);
        security.ensureReadable(standard, activeDeptHeader);
        DataStandardAttachment attachment = attachmentRepository
            .findByIdAndStandard(attachmentId, standard)
            .orElseThrow(() -> new EntityNotFoundException("附件不存在"));
        if (!isVisibleToNormalReader(attachment) && !canMaintainAttachments()) {
            throw new AccessDeniedException("附件尚未审批生效或已驳回/归档，无权下载");
        }
        SecretKey secretKey = resolveKey();
        byte[] cipher;
        String strategy = String.valueOf(properties.getAttachment().getStorageStrategy());
        if ("filesystem".equalsIgnoreCase(strategy)) {
            cipher = readEncryptedFromFilesystem(standardId, attachmentId);
        } else {
            cipher = attachment.getCipherBlob();
        }
        byte[] data = DataStandardCrypto.decrypt(cipher, secretKey, attachment.getIv());
        return new DataStandardAttachmentContent(data, attachment.getFileName(), attachment.getContentType());
    }

    public DataStandardAttachmentDto getMetadata(UUID standardId, UUID attachmentId, String activeDeptHeader) {
        DataStandard standard = loadStandard(standardId);
        security.ensureReadable(standard, activeDeptHeader);
        DataStandardAttachment attachment = attachmentRepository
            .findByIdAndStandard(attachmentId, standard)
            .orElseThrow(() -> new EntityNotFoundException("附件不存在"));
        if (!isVisibleToNormalReader(attachment) && !canMaintainAttachments()) {
            throw new AccessDeniedException("附件尚未审批生效或已驳回/归档，无权查看");
        }
        return DataStandardMapper.toDto(attachment);
    }

    public void delete(UUID standardId, UUID attachmentId, String activeDeptHeader) {
        requestDelete(standardId, attachmentId, "删除附件申请", activeDeptHeader);
    }

    private boolean isPendingReplaceUniqueViolation(DataIntegrityViolationException ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof ConstraintViolationException cve) {
                String constraintName = cve.getConstraintName();
                if (constraintName != null && constraintName.toLowerCase(Locale.ROOT).contains("uk_std_att_pending_replace")) {
                    return true;
                }
            }
            String message = cursor.getMessage();
            if (message != null && message.toLowerCase(Locale.ROOT).contains("uk_std_att_pending_replace")) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private boolean isActiveStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return true;
        }
        String upper = status.trim().toUpperCase(Locale.ROOT);
        return "ACTIVE".equals(upper) || "APPROVED".equals(upper);
    }

    private boolean isVisibleToNormalReader(DataStandardAttachment attachment) {
        if (attachment == null) {
            return false;
        }
        String status = attachment.getApprovalStatus();
        if (isActiveStatus(status)) {
            return true;
        }
        return "PENDING_DELETE".equals(status.trim().toUpperCase(Locale.ROOT));
    }

    private boolean canMaintainAttachments() {
        return (
            SecurityUtils.isOpAdminAccount() ||
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.CATALOG_MAINTAINERS)
        );
    }

    private String validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择需要上传的文件");
        }
        long maxSize = properties.getAttachment().getMaxFileSize();
        if (file.getSize() > maxSize) {
            long sizeMb = Math.max(1, maxSize / (1024 * 1024));
            throw new IllegalArgumentException("文件大小超过限制（最大 " + sizeMb + "MB）");
        }
        String filename = file.getOriginalFilename();
        if (!StringUtils.hasText(filename)) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        String ext = extractExtension(filename);
        Set<String> allowed = properties
            .getAttachment()
            .getAllowedExtensions()
            .stream()
            .map(value -> value.toLowerCase(Locale.ROOT))
            .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        if (!allowed.isEmpty() && !allowed.contains(ext)) {
            String available = String.join(", ", allowed);
            throw new IllegalArgumentException("不支持的文件类型: " + ext + "，请上传 " + available + " 文件");
        }
        return ext;
    }

    private byte[] toBytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new IllegalStateException("读取上传文件失败", e);
        }
    }

    private SecretKey resolveKey() {
        String encodedKey = properties.getEncryptionKey();
        if (!StringUtils.hasText(encodedKey)) {
            throw new IllegalStateException("未配置数据标准附件加密密钥");
        }
        return DataStandardCrypto.buildKey(encodedKey);
    }

    private void writeEncryptedToFilesystem(UUID standardId, UUID attachmentId, byte[] cipher) {
        try {
            Path path = buildFsPath(standardId, attachmentId);
            Files.createDirectories(path.getParent());
            Files.write(path, cipher, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException("写入附件文件失败", e);
        }
    }

    private byte[] readEncryptedFromFilesystem(UUID standardId, UUID attachmentId) {
        try {
            Path path = buildFsPath(standardId, attachmentId);
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new IllegalStateException("读取附件文件失败", e);
        }
    }

    private Path buildFsPath(UUID standardId, UUID attachmentId) {
        String base = properties.getAttachment().getStorageDir();
        if (!StringUtils.hasText(base)) {
            base = "/opt/dts/upload";
        }
        // Use a deterministic layout so we don't need to store file path in DB
        String dir = base.replaceAll("/+$", "") + "/data-standard/" + standardId;
        return Path.of(dir, attachmentId.toString() + ".enc");
    }

    private DataStandard loadStandard(UUID id) {
        return standardRepository.findById(id).orElseThrow(() -> new EntityNotFoundException("数据标准不存在"));
    }

    private String extractExtension(String filename) {
        String name = filename.toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot == -1) {
            return "";
        }
        return name.substring(dot + 1);
    }
}
