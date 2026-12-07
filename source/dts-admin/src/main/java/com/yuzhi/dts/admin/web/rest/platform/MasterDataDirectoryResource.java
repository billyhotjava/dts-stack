package com.yuzhi.dts.admin.web.rest.platform;

import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.service.openmdm.MasterDataDirectoryService;
import com.yuzhi.dts.admin.service.openmdm.MasterDataDirectoryService.Organization;
import com.yuzhi.dts.admin.service.openmdm.MasterDataDirectoryService.PeoplePage;
import com.yuzhi.dts.admin.service.openmdm.MasterDataDirectoryService.ResolvedReferences;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/platform/directory/master-data")
public class MasterDataDirectoryResource {

    private final AdminInboundServiceAuthenticator authenticator;
    private final MasterDataDirectoryService directory;

    public MasterDataDirectoryResource(AdminInboundServiceAuthenticator authenticator, MasterDataDirectoryService directory) {
        this.authenticator = authenticator;
        this.directory = directory;
    }

    @GetMapping("/organizations")
    public ApiResponse<List<Organization>> organizations(@RequestParam(defaultValue = "false") boolean referenceOnly, HttpServletRequest request) {
        requirePlatform(request);
        return ApiResponse.ok(directory.organizations(referenceOnly));
    }

    @GetMapping("/people")
    public ApiResponse<PeoplePage> people(
        @RequestParam(defaultValue = "") @Size(max = 128) String keyword,
        @RequestParam(required = false) @Min(1) Long orgId,
        @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
        @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size,
        @RequestParam(defaultValue = "false") boolean referenceOnly,
        HttpServletRequest request
    ) {
        requirePlatform(request);
        return ApiResponse.ok(directory.people(keyword, orgId, page, size, referenceOnly));
    }

    @PostMapping("/reference-check")
    public ApiResponse<ResolvedReferences> resolveReferences(@Valid @RequestBody ReferenceRequest body, HttpServletRequest request) {
        requirePlatform(request);
        return ApiResponse.ok(directory.resolveReferences(body.departmentCodes(), body.personCodes()));
    }

    private void requirePlatform(HttpServletRequest request) {
        if (!authenticator.authenticate(request, "dts-platform").accepted()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    public record ReferenceRequest(
        @NotNull @Size(max = 128) List<@NotBlank @Size(max = 64) String> departmentCodes,
        @NotNull @Size(max = 128) List<@NotBlank @Size(max = 64) String> personCodes
    ) {}
}
