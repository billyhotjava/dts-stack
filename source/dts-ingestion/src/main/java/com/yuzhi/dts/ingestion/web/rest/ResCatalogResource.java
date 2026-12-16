package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.security.SecurityUtils;
import com.yuzhi.dts.ingestion.service.etl.ResCatalogService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ingestion/wind")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)"
    + " and hasAuthority('ROLE_SERVICE_DTS_PLATFORM')"
    + " and authentication.principal instanceof T(com.yuzhi.dts.ingestion.security.ForwardedUserPrincipal)")
public class ResCatalogResource {
    private final ResCatalogService catalog;

    public ResCatalogResource(ResCatalogService catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/catalog")
    public JsonNode catalog(@RequestParam UUID targetDataSourceId, @RequestParam String targetTable)
        throws JsonProcessingException {
        return catalog.list(targetDataSourceId, targetTable, SecurityUtils.getCurrentUserLogin().orElseThrow());
    }
}
