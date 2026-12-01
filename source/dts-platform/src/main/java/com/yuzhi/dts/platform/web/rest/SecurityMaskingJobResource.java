package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.domain.security.SecurityMaskingJob;
import com.yuzhi.dts.platform.domain.security.SecurityMaskingRun;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.security.BatchMaskingJobService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/security/masking-jobs")
@PreAuthorize("isAuthenticated()")
public class SecurityMaskingJobResource {

    private static final String SECURITY_MAINTAIN =
        "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).CATALOG_MAINTAINERS)";

    private final BatchMaskingJobService jobService;

    public SecurityMaskingJobResource(BatchMaskingJobService jobService) {
        this.jobService = jobService;
    }

    @GetMapping
    public ApiResponse<List<SecurityMaskingJob>> list() {
        return ApiResponses.ok(jobService.listJobs());
    }

    @PostMapping
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<SecurityMaskingJob> create(@RequestBody Map<String, Object> body) {
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(jobService.createJob(body, actor));
    }

    @PutMapping("/{id}")
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<SecurityMaskingJob> update(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return ApiResponses.ok(jobService.updateJob(id, body));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<Boolean> delete(@PathVariable UUID id) {
        jobService.deleteJob(id);
        return ApiResponses.ok(Boolean.TRUE);
    }

    @PostMapping("/{id}/run")
    @PreAuthorize(SECURITY_MAINTAIN)
    public ApiResponse<SecurityMaskingRun> run(@PathVariable UUID id) {
        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(jobService.runJob(id, actor));
    }

    @GetMapping("/{id}/runs")
    public ApiResponse<List<SecurityMaskingRun>> runs(@PathVariable UUID id) {
        return ApiResponses.ok(jobService.listRuns(id));
    }

    @PostMapping("/preview")
    @SuppressWarnings("unchecked")
    public ApiResponse<Map<String, Object>> preview(@RequestBody Map<String, Object> body) {
        String strategy = body.get("strategy") != null ? String.valueOf(body.get("strategy")) : "PARTIAL";
        List<String> samples = body.get("samples") instanceof List<?> l
            ? l.stream().map(v -> v == null ? "" : String.valueOf(v)).toList()
            : List.of();
        return ApiResponses.ok(jobService.previewMasking(strategy, samples));
    }
}
