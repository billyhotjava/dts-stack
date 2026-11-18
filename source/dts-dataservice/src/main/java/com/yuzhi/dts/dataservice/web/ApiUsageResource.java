package com.yuzhi.dts.dataservice.web;

import com.yuzhi.dts.dataservice.access.ExternalAppService;
import com.yuzhi.dts.dataservice.access.ManagementDtos.ApiUsageView;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only grant and call summary per API (Sprint110 F7). Reached as {@code /dataservice/api/api-usage}; like
 * {@link ExternalAppResource} it is behind the management filter, so only institute-level administrators see it.
 */
@RestController
@RequestMapping(path = "/api/api-usage", produces = MediaType.APPLICATION_JSON_VALUE)
public class ApiUsageResource {

    private final ExternalAppService service;

    public ApiUsageResource(ExternalAppService service) {
        this.service = service;
    }

    @GetMapping
    public ApiEnvelope<ApiUsageView> usage(
        @RequestParam(name = "codes", required = false) List<String> codes,
        @RequestParam(name = "days", required = false) Integer days
    ) {
        return ApiEnvelope.ok(service.apiUsage(codes, days));
    }
}
