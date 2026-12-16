package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.security.SecurityUtils;
import com.yuzhi.dts.ingestion.service.etl.ResQualityService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/wind/revisions/{revisionId}")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)"
    + " and hasAuthority('ROLE_SERVICE_DTS_PLATFORM')"
    + " and authentication.principal instanceof T(com.yuzhi.dts.ingestion.security.ForwardedUserPrincipal)")
public class ResQualityResource {
    private final ResQualityService service;

    public ResQualityResource(ResQualityService service) {
        this.service = service;
    }

    @GetMapping("/quality")
    public ResQualityService.Report quality(@PathVariable UUID revisionId, @RequestParam long taskId) {
        return service.report(taskId,revisionId,SecurityUtils.getCurrentUserLogin().orElseThrow());
    }

    @PostMapping("/reviews")
    public ResQualityService.History review(@PathVariable UUID revisionId, @RequestParam long taskId,
                                             @Valid @RequestBody ResQualityService.Review review) {
        return service.review(taskId,revisionId,SecurityUtils.getCurrentUserLogin().orElseThrow(),review);
    }

    @GetMapping(value = "/source", params = { "!sheetIndex", "!sheetName" })
    public ResQualityService.Source source(@PathVariable UUID revisionId, @RequestParam long taskId,
                                           @RequestParam int sourceLine, @RequestParam(defaultValue = "Time") String variable) {
        return service.source(taskId,revisionId,SecurityUtils.getCurrentUserLogin().orElseThrow(),sourceLine,variable);
    }
}
