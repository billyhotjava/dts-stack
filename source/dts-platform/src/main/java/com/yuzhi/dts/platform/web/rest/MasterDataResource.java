package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayEnvelope;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTransport;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Optional;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
@RequestMapping("/api/master-data")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INSTITUTE_PRIVILEGED_ROLES)")
public class MasterDataResource {

    private static final String ADMIN_DIRECTORY = "/platform/directory/master-data";
    private static final String DIRECTORY_UNAVAILABLE = "主数据目录暂不可用，请稍后重试";
    private final AdminGatewayTransport transport;
    private final PlatformOutboundAdminProperties adminProperties;

    public MasterDataResource(AdminGatewayTransport transport, PlatformOutboundAdminProperties adminProperties) {
        this.transport = transport;
        this.adminProperties = adminProperties;
    }

    @GetMapping("/organizations")
    public ApiResponse<List<Organization>> organizations(@RequestParam(defaultValue = "false") boolean referenceOnly) {
        String path = ADMIN_DIRECTORY + "/organizations" + (referenceOnly ? "?referenceOnly=true" : "");
        return read(path, new ParameterizedTypeReference<>() {});
    }

    @GetMapping("/people")
    public ApiResponse<PeoplePage> people(
        @RequestParam(defaultValue = "") @Size(max = 128) String keyword,
        @RequestParam(required = false) @Min(1) Long orgId,
        @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
        @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size,
        @RequestParam(defaultValue = "false") boolean referenceOnly
    ) {
        String path = UriComponentsBuilder.fromPath(ADMIN_DIRECTORY + "/people")
            .queryParam("keyword", "{keyword}")
            .queryParamIfPresent("orgId", Optional.ofNullable(orgId))
            .queryParam("page", page)
            .queryParam("size", size)
            .queryParamIfPresent("referenceOnly", referenceOnly ? Optional.of(true) : Optional.empty())
            .encode()
            .buildAndExpand(keyword.trim())
            .toUriString();
        return read(path, new ParameterizedTypeReference<>() {});
    }

    private <T> ApiResponse<T> read(String path, ParameterizedTypeReference<AdminGatewayEnvelope<T>> type) {
        if (!adminProperties.isEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DIRECTORY_UNAVAILABLE);
        }
        try {
            return ApiResponses.ok(transport.currentDirectory(path, type));
        } catch (AdminGatewayException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, DIRECTORY_UNAVAILABLE, ex);
        }
    }

    public record Organization(String id, String parentId, String code, String name, boolean enabled) {}

    public record Person(String id, String personCode, String name, String deptCode, String organizationName, boolean enabled) {}

    public record PeoplePage(List<Person> items, long total) {}
}
