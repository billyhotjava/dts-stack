package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.ResCaseService;
import com.yuzhi.dts.ingestion.service.etl.ResLandingService;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/wind")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)"
    + " and hasAuthority('ROLE_SERVICE_DTS_PLATFORM')"
    + " and authentication.principal instanceof T(com.yuzhi.dts.ingestion.security.ForwardedUserPrincipal)")
public class ResCaseResource {
    private final ResCaseService cases;
    private final ResLandingService landing;

    public ResCaseResource(ResCaseService cases, ResLandingService landing) {
        this.landing = landing;
        this.cases = cases;
    }

    public record NewProject(UUID targetDataSourceId, String targetTable, String name) {}

    @PostMapping("/projects")
    public ResCaseService.Project createProject(@RequestBody NewProject project) {
        return landing.createProject(project.targetDataSourceId(), project.targetTable(), project.name());
    }

    @GetMapping("/cases")
    public Map<String, Object> cases(@RequestParam UUID targetDataSourceId,
                                     @RequestParam(required = false) String targetTable,
                                     @RequestParam(required = false) String fileName,
                                     @RequestParam(required = false) String fileSha256,
                                     @RequestParam(required = false) String caseKey,
                                     @RequestParam(required = false) UUID caseId) {
        if (targetTable == null) return Map.of("projects", cases.projects(targetDataSourceId));
        return cases.lookup(targetDataSourceId, targetTable, fileName, fileSha256, caseKey, caseId);
    }
}
