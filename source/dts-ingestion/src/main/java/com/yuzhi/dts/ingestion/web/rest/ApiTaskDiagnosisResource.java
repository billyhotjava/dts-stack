package com.yuzhi.dts.ingestion.web.rest;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Exposes task-scoped API interface diagnosis so any saved API ingestion task can be diagnosed without hardcoding endpoints. */
@RestController
@RequestMapping("/api/ingestion/tasks")
public class ApiTaskDiagnosisResource {

    private static final String INFRA_MAINTAINER_EXPRESSION =
        "hasAnyAuthority(T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INFRA_MAINTAINERS)";

    private final ApiConnectorContractResource contractResource;

    public ApiTaskDiagnosisResource(ApiConnectorContractResource contractResource) {
        this.contractResource = contractResource;
    }

    @PostMapping("/{id}/diagnose")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<Map<String, Object>> diagnoseTask(
        @PathVariable("id") Long id,
        @RequestBody(required = false) ApiConnectorContractResource.ApiTaskDiagnoseRequest request
    ) {
        return contractResource.diagnoseTask(id, request);
    }
}
