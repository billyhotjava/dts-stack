package com.yuzhi.dts.admin.web.rest.internal;

import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.service.openmdm.OpenMdmDeptItem;
import com.yuzhi.dts.admin.service.openmdm.OpenMdmExportResponse;
import com.yuzhi.dts.admin.service.openmdm.OpenMdmExportService;
import com.yuzhi.dts.admin.service.openmdm.OpenMdmUserItem;
import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * F1: full department/person export for dts-dataservice only. Spring Security lets the path through
 * (no Keycloak user is involved); this resource accepts nothing but the pairwise dts-dataservice token, and
 * Traefik refuses the path from outside the compose network.
 */
@RestController
@RequestMapping("/api/internal/open-mdm/v1")
public class OpenMdmExportResource {

    static final String DATASERVICE = "dts-dataservice";

    private static final Logger LOG = LoggerFactory.getLogger(OpenMdmExportResource.class);

    private final AdminInboundServiceAuthenticator authenticator;
    private final OpenMdmExportService exportService;

    public OpenMdmExportResource(AdminInboundServiceAuthenticator authenticator, OpenMdmExportService exportService) {
        this.authenticator = authenticator;
        this.exportService = exportService;
    }

    @GetMapping("/depts")
    public ResponseEntity<OpenMdmExportResponse<OpenMdmDeptItem>> depts(HttpServletRequest request) {
        return export(request, "depts", exportService::exportDepts);
    }

    @GetMapping("/users")
    public ResponseEntity<OpenMdmExportResponse<OpenMdmUserItem>> users(HttpServletRequest request) {
        return export(request, "users", exportService::exportUsers);
    }

    private <T> ResponseEntity<OpenMdmExportResponse<T>> export(
        HttpServletRequest request,
        String dataset,
        Supplier<OpenMdmExportResponse<T>> reader
    ) {
        AdminInboundServiceAuthenticator.Decision decision = authenticator.authenticate(request, DATASERVICE);
        if (!decision.accepted()) {
            LOG.warn("open-mdm.export.denied dataset={} reason={}", dataset, decision.reason());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            OpenMdmExportResponse<T> body = reader.get();
            LOG.info("open-mdm.export.served dataset={} count={}", dataset, body.count());
            return ResponseEntity.ok(body);
        } catch (RuntimeException ex) {
            LOG.error("open-mdm.export.failed dataset={}", dataset, ex);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
    }
}
