package com.yuzhi.dts.dataservice.web;

import com.yuzhi.dts.dataservice.access.ManagementDtos.ProductGrantRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import com.yuzhi.dts.dataservice.access.ExternalAppService;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppCreateRequest;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppDetail;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppListItem;
import com.yuzhi.dts.dataservice.access.ManagementDtos.AppUpdateRequest;
import com.yuzhi.dts.dataservice.access.ManagementDtos.GrantsRequest;
import com.yuzhi.dts.dataservice.access.ManagementDtos.IpsRequest;
import com.yuzhi.dts.dataservice.access.ManagementDtos.IssuedToken;
import com.yuzhi.dts.dataservice.access.ManagementDtos.PageResult;
import com.yuzhi.dts.dataservice.access.ManagementDtos.StatsView;
import com.yuzhi.dts.dataservice.access.ManagementDtos.TokenIssueRequest;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Management API (F3 contract). Outside the container it is reached as {@code /dataservice/api/apps}
 * on the platform UI host; Traefik strips {@code /dataservice}. {@link ManagementAuthFilter} has
 * already authenticated the caller.
 */
@RestController
@RequestMapping(path = "/api/apps", produces = MediaType.APPLICATION_JSON_VALUE)
public class ExternalAppResource {

    private final ExternalAppService service;

    public ExternalAppResource(ExternalAppService service) {
        this.service = service;
    }

    @GetMapping
    public ApiEnvelope<PageResult<AppListItem>> list(
        @RequestParam(name = "keyword", required = false) String keyword,
        @RequestParam(name = "status", required = false) String status,
        @RequestParam(name = "page", required = false) Integer page,
        @RequestParam(name = "size", required = false) Integer size
    ) {
        return ApiEnvelope.ok(service.list(keyword, status, page, size));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiEnvelope<AppDetail>> create(@RequestBody AppCreateRequest body, HttpServletRequest request) {
        return ResponseEntity.status(201).body(ApiEnvelope.ok(service.create(body, operator(request))));
    }

    @GetMapping("/{id}")
    public ApiEnvelope<AppDetail> detail(@PathVariable("id") UUID id) {
        return ApiEnvelope.ok(service.detail(id));
    }

    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiEnvelope<AppDetail> update(@PathVariable("id") UUID id, @RequestBody AppUpdateRequest body, HttpServletRequest request) {
        return ApiEnvelope.ok(service.update(id, body, operator(request)));
    }

    @PostMapping("/{id}/tokens")
    public ResponseEntity<ApiEnvelope<IssuedToken>> issueToken(
        @PathVariable("id") UUID id,
        @RequestBody(required = false) TokenIssueRequest body,
        HttpServletRequest request
    ) {
        IssuedToken issued = service.issueToken(id, body == null ? null : body.ttlDays(), operator(request));
        return ResponseEntity.status(201).header("Cache-Control", "no-store").body(ApiEnvelope.ok(issued));
    }

    @PostMapping("/{id}/tokens/{tokenId}/revoke")
    public ApiEnvelope<AppDetail> revokeToken(@PathVariable("id") UUID id, @PathVariable("tokenId") UUID tokenId, HttpServletRequest request) {
        return ApiEnvelope.ok(service.revokeToken(id, tokenId, operator(request)));
    }

    @PutMapping(path = "/{id}/grants", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiEnvelope<AppDetail> grants(@PathVariable("id") UUID id, @RequestBody GrantsRequest body, HttpServletRequest request) {
        return ApiEnvelope.ok(service.replaceGrants(id, body == null ? null : body.apiCodes(), operator(request)));
    }

    @PutMapping(path = "/{id}/ips", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiEnvelope<AppDetail> ips(@PathVariable("id") UUID id, @RequestBody IpsRequest body, HttpServletRequest request) {
        return ApiEnvelope.ok(service.replaceCidrs(id, body == null ? null : body.cidrs(), operator(request)));
    }

    @GetMapping("/{id}/stats")
    public ApiEnvelope<StatsView> stats(@PathVariable("id") UUID id, @RequestParam(name = "days", required = false) Integer days) {
        return ApiEnvelope.ok(service.stats(id, days));
    }

    private static Operator operator(HttpServletRequest request) {
        Object operator = request.getAttribute(Operator.REQUEST_ATTRIBUTE);
        if (operator instanceof Operator value) {
            return value;
        }
        throw new ManagementException(401, "UNAUTHENTICATED", "未登录或登录已过期");
    }

    @PutMapping("/{id}/product-grants/{productId}")
    public ApiEnvelope<AppDetail> grantProduct(@PathVariable("id") UUID id, @PathVariable("productId") UUID productId,
        @RequestBody ProductGrantRequest body, HttpServletRequest request) {
        return ApiEnvelope.ok(service.grantProduct(id, productId, body.expiresAt(), operator(request)));
    }

    @DeleteMapping("/{id}/product-grants/{productId}")
    public ApiEnvelope<AppDetail> revokeProduct(@PathVariable("id") UUID id, @PathVariable("productId") UUID productId, HttpServletRequest request) {
        return ApiEnvelope.ok(service.revokeProduct(id, productId, operator(request)));
    }

}
