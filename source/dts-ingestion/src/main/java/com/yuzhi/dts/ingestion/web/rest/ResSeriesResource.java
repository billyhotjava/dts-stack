package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.security.SecurityUtils;
import com.yuzhi.dts.ingestion.service.etl.ResSeriesQueryService;
import com.yuzhi.dts.ingestion.service.etl.ResSeriesQueryService.Query;
import java.sql.SQLException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/ingestion/wind/res/series")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)"
    + " and hasAuthority('ROLE_SERVICE_DTS_PLATFORM')"
    + " and authentication.principal instanceof T(com.yuzhi.dts.ingestion.security.ForwardedUserPrincipal)")
public class ResSeriesResource {
    private final ResSeriesQueryService service;

    public ResSeriesResource(ResSeriesQueryService service) {
        this.service = service;
    }

    @PostMapping("/query")
    public ResponseEntity<ResSeriesQueryService.Result> query(@RequestBody Query request) throws Exception {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.query(request, SecurityUtils.getCurrentUserLogin().orElseThrow()));
    }

    @PostMapping("/export")
    public ResponseEntity<ResSeriesQueryService.Export> export(@RequestBody Query request) throws Exception {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.export(request, SecurityUtils.getCurrentUserLogin().orElseThrow()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Object>> seriesRejected(ResponseStatusException failure) {
        int status = failure.getStatusCode().value();
        String reason = failure.getReason();
        String code = "RES_QUERY_REJECTED";
        String message = "请核对所选修订和项目授权";
        if (status == 400 && reason != null) {
            if (reason.startsWith("UNKNOWN_VARIABLE: ")) {
                code = "UNKNOWN_VARIABLE";
                message = reason.matches("UNKNOWN_VARIABLE: [a-zA-Z0-9_]{1,64}") ? reason : code;
            } else if (reason.equals("TOO_MANY_ITEMS") || reason.equals("RANGE_INVALID")) {
                code = message = reason;
            }
        }
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(new ApiResponse<>(status, message, code, null));
    }

    @ExceptionHandler(SQLException.class)
    public ResponseEntity<ApiResponse<Object>> targetUnavailable(SQLException ex) {
        int status = "42501".equals(ex.getSQLState()) ? 403 : 503;
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
            .body(new ApiResponse<>(status, "RES 目标表查询失败", "RES_TARGET_UNAVAILABLE", null));
    }
}
