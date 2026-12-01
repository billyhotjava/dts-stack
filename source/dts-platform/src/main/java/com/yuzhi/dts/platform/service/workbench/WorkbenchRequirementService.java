package com.yuzhi.dts.platform.service.workbench;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.domain.workbench.WorkbenchRequirementFeedback;
import com.yuzhi.dts.platform.repository.workbench.WorkbenchRequirementFeedbackRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class WorkbenchRequirementService {

    private static final Set<String> VALID_CATEGORIES = Set.of("DATA_DEMAND", "FEATURE", "BUG", "QUALITY", "OTHER");
    private static final Set<String> VALID_STATUSES = Set.of("SUBMITTED", "IN_PROGRESS", "RESOLVED", "REJECTED");

    private final WorkbenchRequirementFeedbackRepository repo;
    private final AuditService auditService;

    public WorkbenchRequirementService(WorkbenchRequirementFeedbackRepository repo, AuditService auditService) {
        this.repo = repo;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<WorkbenchRequirementFeedback> list(
        String userLogin,
        boolean canViewAll,
        boolean mineOnly,
        String status,
        String category,
        String keyword,
        int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        PageRequest page = PageRequest.of(0, safeLimit);
        List<WorkbenchRequirementFeedback> base = (!canViewAll || mineOnly)
            ? repo.findBySubmitterLoginOrderByUpdatedAtDesc(userLogin, page)
            : repo.findAllByOrderByUpdatedAtDesc(page);

        String normStatus = trimToNull(status);
        String normCat = trimToNull(category);
        String normKw = trimToNull(keyword);
        return base
            .stream()
            .filter(item -> normStatus == null || normStatus.equalsIgnoreCase(item.getStatus()))
            .filter(item -> normCat == null || normCat.equalsIgnoreCase(item.getCategory()))
            .filter(item -> {
                if (normKw == null) return true;
                String kw = normKw.toLowerCase(Locale.ROOT);
                String t = item.getTitle() != null ? item.getTitle().toLowerCase(Locale.ROOT) : "";
                String d = item.getDescription() != null ? item.getDescription().toLowerCase(Locale.ROOT) : "";
                return t.contains(kw) || d.contains(kw);
            })
            .toList();
    }

    public WorkbenchRequirementFeedback create(
        String title,
        String category,
        String description,
        String submitterLogin,
        String submitterDept
    ) {
        String cleanTitle = trimToNull(title);
        if (cleanTitle == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "需求标题不能为空");
        }
        WorkbenchRequirementFeedback item = new WorkbenchRequirementFeedback();
        item.setId(UUID.randomUUID());
        item.setTitle(cleanTitle);
        item.setCategory(normalizeCategory(category));
        item.setDescription(trimToNull(description));
        item.setStatus("SUBMITTED");
        item.setSubmitterLogin(submitterLogin);
        item.setSubmitterDept(trimToNull(submitterDept));
        item.setCreatedAt(Instant.now());
        item.setUpdatedAt(Instant.now());
        WorkbenchRequirementFeedback saved = repo.save(item);
        auditService.auditAction(
            "WORKBENCH_REQUIREMENT_CREATE",
            AuditStage.SUCCESS,
            saved.getId().toString(),
            Map.of("summary", "提交需求反馈：" + saved.getTitle(), "category", saved.getCategory())
        );
        return saved;
    }

    public WorkbenchRequirementFeedback updateOwn(
        UUID id,
        String title,
        String category,
        String description,
        String actorLogin,
        boolean isAdmin
    ) {
        WorkbenchRequirementFeedback existing = repo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "需求反馈不存在"));
        if (!isAdmin && !actorLogin.equalsIgnoreCase(existing.getSubmitterLogin())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅提交人或管理员可编辑");
        }
        if (StringUtils.hasText(title)) {
            existing.setTitle(title.trim());
        }
        if (StringUtils.hasText(category)) {
            existing.setCategory(normalizeCategory(category));
        }
        if (description != null) {
            existing.setDescription(trimToNull(description));
        }
        existing.setUpdatedAt(Instant.now());
        return repo.save(existing);
    }

    public WorkbenchRequirementFeedback updateStatus(
        UUID id,
        String status,
        String replyComment,
        String handlerLogin
    ) {
        WorkbenchRequirementFeedback existing = repo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "需求反馈不存在"));
        String normStatus = normalizeStatus(status);
        existing.setStatus(normStatus);
        if (replyComment != null) {
            existing.setReplyComment(trimToNull(replyComment));
        }
        existing.setHandledBy(handlerLogin);
        existing.setUpdatedAt(Instant.now());
        WorkbenchRequirementFeedback saved = repo.save(existing);
        auditService.auditAction(
            "WORKBENCH_REQUIREMENT_HANDLE",
            AuditStage.SUCCESS,
            saved.getId().toString(),
            Map.of("summary", "处理需求反馈：" + saved.getTitle(), "status", normStatus, "handler", handlerLogin)
        );
        return saved;
    }

    public void delete(UUID id, String actorLogin, boolean isAdmin) {
        WorkbenchRequirementFeedback existing = repo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "需求反馈不存在"));
        if (!isAdmin && !actorLogin.equalsIgnoreCase(existing.getSubmitterLogin())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅提交人或管理员可删除");
        }
        repo.delete(existing);
        auditService.auditAction(
            "WORKBENCH_REQUIREMENT_DELETE",
            AuditStage.SUCCESS,
            id.toString(),
            Map.of("summary", "删除需求反馈：" + existing.getTitle())
        );
    }

    private String normalizeCategory(String raw) {
        if (!StringUtils.hasText(raw)) return "OTHER";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return VALID_CATEGORIES.contains(upper) ? upper : "OTHER";
    }

    private String normalizeStatus(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "状态不能为空");
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_STATUSES.contains(upper)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的需求状态：" + raw);
        }
        return upper;
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
