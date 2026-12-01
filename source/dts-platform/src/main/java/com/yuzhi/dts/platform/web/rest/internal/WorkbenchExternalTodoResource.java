package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.domain.workbench.WorkbenchExternalTodo;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.workbench.WorkbenchExternalTodoService;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/internal/workbench/external-todos")
@PreAuthorize(
    "hasAnyAuthority('" +
    AuthoritiesConstants.SERVICE_INTERNAL +
    "','" +
    AuthoritiesConstants.ADMIN +
    "','" +
    AuthoritiesConstants.OP_ADMIN +
    "')"
)
public class WorkbenchExternalTodoResource {

    private final WorkbenchExternalTodoService externalTodoService;

    public WorkbenchExternalTodoResource(WorkbenchExternalTodoService externalTodoService) {
        this.externalTodoService = externalTodoService;
    }

    @GetMapping
    public ApiResponse<List<WorkbenchExternalTodo>> listOpen() {
        return ApiResponses.ok(externalTodoService.listOpen());
    }

    @PutMapping
    public ApiResponse<WorkbenchExternalTodo> upsert(@RequestBody Map<String, Object> body) {
        Instant dueAt = null;
        if (body.get("dueAt") != null && !String.valueOf(body.get("dueAt")).isBlank()) {
            dueAt = Instant.parse(String.valueOf(body.get("dueAt")).trim());
        }
        return ApiResponses.ok(
            externalTodoService.upsert(
                str(body.get("sourceSystem")),
                str(body.get("externalTaskId")),
                str(body.get("title")),
                str(body.get("assigneeLogin")),
                str(body.get("assigneeDept")),
                str(body.get("status")),
                str(body.get("externalUrl")),
                dueAt
            )
        );
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
