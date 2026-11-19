package com.yuzhi.dts.platform.web.rest.catalog;

import com.yuzhi.dts.platform.service.catalog.ProductSharingService;
import static com.yuzhi.dts.platform.web.rest.catalog.CatalogResourceHelper.CATALOG_MAINTAINER_EXPRESSION;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogDataProductService;
import com.yuzhi.dts.platform.service.catalog.CatalogDataProductService.ProductDetail;
import com.yuzhi.dts.platform.service.catalog.CatalogDataProductService.ProductPage;
import com.yuzhi.dts.platform.service.catalog.CatalogDataProductService.ProductRequest;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

/** 数据产品 (Sprint110 F7). Publishing and taking offline are separate actions checked by the service. */
@RestController
@RequestMapping("/api/catalog")
public class CatalogDataProductResource {

	private final CatalogDataProductService service;
    private final ProductSharingService sharing;
	private final AuditService audit;
	private final CatalogResourceHelper helper;

	public CatalogDataProductResource(CatalogDataProductService service, AuditService audit, CatalogResourceHelper helper, ProductSharingService sharing) {
		this.service = service;
		this.audit = audit;
        this.sharing = sharing;
		this.helper = helper;
	}

	@GetMapping("/data-products")
	public ApiResponse<ProductPage> list(
		@RequestParam(required = false) String keyword,
		@RequestParam(required = false) String status,
		@RequestParam(defaultValue = "0") int page,
		@RequestParam(defaultValue = "10") int size
	) {
		return ApiResponses.ok(service.list(keyword, status, page, size));
	}

	@GetMapping("/data-products/{id}")
	public ApiResponse<ProductDetail> get(
		@PathVariable UUID id,
		@RequestHeader(value = "X-Active-Dept", required = false) String activeDept
	) {
		return ApiResponses.ok(service.detail(id, resolveActiveDepartment(activeDept)));
	}

    @GetMapping("/data-products/{id}/publication-check")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<?> checkPublication(@PathVariable UUID id, @RequestHeader(value = "X-Active-Dept", required = false) String dept) {
        return ApiResponses.ok(sharing.check(id, resolveActiveDepartment(dept)));
    }

    @GetMapping("/data-products/member-fields/{assetId}")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<?> memberFields(@PathVariable UUID assetId, @RequestHeader(value = "X-Active-Dept", required = false) String dept) {
        return ApiResponses.ok(sharing.fields(assetId, resolveActiveDepartment(dept)));
    }

	@PostMapping("/data-products")
	@PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
	public ApiResponse<ProductDetail> create(
		@RequestBody ProductRequest body,
		@RequestHeader(value = "X-Active-Dept", required = false) String activeDept
	) {
		ProductDetail saved = service.create(body, resolveActiveDepartment(activeDept));
		audit.auditAction("CATALOG_DATA_PRODUCT_CREATE", AuditStage.SUCCESS, saved.product().id().toString(), null);
		return ApiResponses.ok(saved);
	}

	@PutMapping("/data-products/{id}")
	@PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
	public ApiResponse<ProductDetail> update(
		@PathVariable UUID id,
		@RequestBody ProductRequest body,
		@RequestHeader(value = "X-Active-Dept", required = false) String activeDept
	) {
		ProductDetail saved = service.update(id, body, resolveActiveDepartment(activeDept));
		audit.auditAction("CATALOG_DATA_PRODUCT_UPDATE", AuditStage.SUCCESS, id.toString(), null);
		return ApiResponses.ok(saved);
	}

	/** Recorded as an update with the new status, like other status changes of this product. */
	@PostMapping("/data-products/{id}/publish")
	@PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
	public ApiResponse<ProductDetail> publish(
		@PathVariable UUID id,
		@RequestHeader(value = "X-Active-Dept", required = false) String activeDept
	) {
		ProductDetail saved = service.publish(id, resolveActiveDepartment(activeDept));
		audit.auditAction("CATALOG_DATA_PRODUCT_UPDATE", AuditStage.SUCCESS, id.toString(), Map.of("status", "PUBLISHED"));
		return ApiResponses.ok(saved);
	}

	@PostMapping("/data-products/{id}/offline")
	@PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
	public ApiResponse<ProductDetail> offline(
		@PathVariable UUID id,
		@RequestHeader(value = "X-Active-Dept", required = false) String activeDept
	) {
		ProductDetail saved = service.offline(id, resolveActiveDepartment(activeDept));
		audit.auditAction("CATALOG_DATA_PRODUCT_UPDATE", AuditStage.SUCCESS, id.toString(), Map.of("status", "OFFLINE"));
		return ApiResponses.ok(saved);
	}

	@DeleteMapping("/data-products/{id}")
	@PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
	public ApiResponse<Boolean> delete(@PathVariable UUID id) {
		service.delete(id);
		audit.auditAction("CATALOG_DATA_PRODUCT_DELETE", AuditStage.SUCCESS, id.toString(), null);
		return ApiResponses.ok(Boolean.TRUE);
	}

	/** Same rule as the asset portal: only institute-level roles may switch the active department. */
	private String resolveActiveDepartment(String requestedActiveDept) {
		String tokenDepartment = SecurityUtils.getCurrentUserDept().orElseGet(() -> helper.claim("dept_code"));
		if (
			SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES) &&
			StringUtils.hasText(requestedActiveDept)
		) {
			return requestedActiveDept.trim();
		}
		return StringUtils.hasText(tokenDepartment) ? tokenDepartment.trim() : null;
	}
}
