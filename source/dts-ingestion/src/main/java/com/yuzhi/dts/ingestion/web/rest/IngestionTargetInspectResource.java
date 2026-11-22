package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.etl.IngestionTargetInspectService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/ingestion/targets")
public class IngestionTargetInspectResource {

    private static final String INFRA_MAINTAINER_EXPRESSION =
        "hasAnyAuthority("
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).ADMIN, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).OP_ADMIN, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INST_DATA_OWNER, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).DEPT_DATA_OWNER, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INST_LEADER, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).DEPT_LEADER"
            + ")";

    private final IngestionTargetInspectService inspectService;

    public IngestionTargetInspectResource(IngestionTargetInspectService inspectService) {
        this.inspectService = inspectService;
    }

    @PostMapping("/inspect")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<IngestionTargetInspectService.InspectResponse> inspectTargets(
        @RequestBody IngestionTargetInspectService.InspectRequest request
    ) {
        try {
            return ResponseEntity.ok(inspectService.inspect(request));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        }
    }
}
