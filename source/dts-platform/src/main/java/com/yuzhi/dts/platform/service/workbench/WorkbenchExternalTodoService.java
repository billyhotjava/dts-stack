package com.yuzhi.dts.platform.service.workbench;

import com.yuzhi.dts.platform.domain.workbench.WorkbenchExternalTodo;
import com.yuzhi.dts.platform.repository.workbench.WorkbenchExternalTodoRepository;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class WorkbenchExternalTodoService {

    private final WorkbenchExternalTodoRepository repo;

    public WorkbenchExternalTodoService(WorkbenchExternalTodoRepository repo) {
        this.repo = repo;
    }

    public WorkbenchExternalTodo upsert(
        String sourceSystem,
        String externalTaskId,
        String title,
        String assigneeLogin,
        String assigneeDept,
        String status,
        String externalUrl,
        Instant dueAt
    ) {
        String sys = required(sourceSystem, "sourceSystem");
        String extId = required(externalTaskId, "externalTaskId");
        String cleanTitle = required(title, "title");
        String assignee = required(assigneeLogin, "assigneeLogin");
        String safeUrl = sanitizeUrl(externalUrl);
        String normStatus = StringUtils.hasText(status) ? status.trim().toUpperCase(Locale.ROOT) : "OPEN";
        if (!List.of("OPEN", "DONE", "CANCELLED").contains(normStatus)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效状态：" + status);
        }

        WorkbenchExternalTodo todo = repo
            .findBySourceSystemAndExternalTaskId(sys, extId)
            .orElseGet(() -> {
                WorkbenchExternalTodo created = new WorkbenchExternalTodo();
                created.setId(UUID.randomUUID());
                created.setSourceSystem(sys);
                created.setExternalTaskId(extId);
                return created;
            });
        todo.setTitle(cleanTitle);
        todo.setAssigneeLogin(assignee);
        todo.setAssigneeDept(StringUtils.hasText(assigneeDept) ? assigneeDept.trim() : null);
        todo.setStatus(normStatus);
        todo.setExternalUrl(safeUrl);
        todo.setDueAt(dueAt);
        todo.setUpdatedAt(Instant.now());
        return repo.save(todo);
    }

    @Transactional(readOnly = true)
    public List<WorkbenchExternalTodo> listOpen() {
        return repo.findByStatusOrderByUpdatedAtDesc("OPEN");
    }

    public static String sanitizeUrl(String url) {
        if (!StringUtils.hasText(url)) {
            return null;
        }
        String trimmed = url.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("/")) {
            return trimmed;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "externalUrl 仅允许 http://、https:// 或站内相对路径");
    }

    private static String required(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 不能为空");
        }
        return value.trim();
    }
}
