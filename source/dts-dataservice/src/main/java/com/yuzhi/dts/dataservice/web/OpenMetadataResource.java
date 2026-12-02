package com.yuzhi.dts.dataservice.web;

import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.dataservice.access.AccessCache.AppAccess;
import com.yuzhi.dts.dataservice.access.ApiCodes;
import com.yuzhi.dts.dataservice.access.OpenApiAccessFilter;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.QueryOutcome;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sprint113 S8/T02 (PG-046): built-in open metadata query APIs ({@code metadata.assets}, {@code metadata.columns}).
 * Token, IP allowlist, grant, rate limit, and audit are enforced by {@link OpenApiAccessFilter}; metadata is pulled
 * read-only from dts-platform bounded by the external application's {@code maxLevel}.
 */
@RestController
@RequestMapping("/openapi/metadata/v1")
public class OpenMetadataResource {

    private static final Logger log = LoggerFactory.getLogger(OpenMetadataResource.class);
    private static final int MAX_PAGE_SIZE = 200;

    private final PlatformDataApiClient platform;

    public OpenMetadataResource(PlatformDataApiClient platform) {
        this.platform = platform;
    }

    @GetMapping("/assets")
    public ResponseEntity<?> assets(
        @RequestParam(name = "keyword", required = false) String keyword,
        @RequestParam(name = "domain", required = false) String domain,
        @RequestParam(name = "dept", required = false) String dept,
        @RequestParam(name = "maxLevel", required = false) String maxLevel,
        @RequestParam(name = "page", required = false) Integer page,
        @RequestParam(name = "size", required = false) Integer size,
        @RequestParam(name = "format", required = false) String format,
        @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
        HttpServletRequest request
    ) {
        if ((page != null && page < 0) || (size != null && (size <= 0 || size > MAX_PAGE_SIZE))) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        OpenApiFormat outputFormat = OpenApiFormat.resolve(format, accept);
        AppAccess access = (AppAccess) request.getAttribute(OpenApiAccessFilter.ACCESS_ATTRIBUTE);
        String effectiveLevel = resolveEffectiveLevel(access.token().maxLevel(), maxLevel);
        QueryOutcome outcome;
        try {
            outcome = platform.metadataAssets(keyword, domain, dept, effectiveLevel, page, size, access.token().appCode());
        } catch (PlatformDataApiClient.PlatformUnavailable ex) {
            log.error("event=metadata_api_platform_unavailable api={} cause={}", ApiCodes.METADATA_ASSETS, ex.code());
            throw new OpenApiException(OpenApiError.SERVICE_UNAVAILABLE);
        }
        if (outcome.rejection() != null) {
            throw new OpenApiException(OpenApiFormat.mapRejection(log, ApiCodes.METADATA_ASSETS, outcome.rejection()));
        }
        Map<String, Object> payload = outcome.payload();
        request.setAttribute(OpenMdmResource.ROWS_ATTRIBUTE, listCount(payload, "items", "assets", "rows"));
        return outputFormat.respond(payload, "metadata-assets");
    }

    @GetMapping("/assets/{id}/columns")
    public ResponseEntity<?> columns(
        @PathVariable("id") String id,
        @RequestParam(name = "maxLevel", required = false) String maxLevel,
        @RequestParam(name = "format", required = false) String format,
        @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
        HttpServletRequest request
    ) {
        String normalizedId = parseUuidOrThrow(id);
        OpenApiFormat outputFormat = OpenApiFormat.resolve(format, accept);
        AppAccess access = (AppAccess) request.getAttribute(OpenApiAccessFilter.ACCESS_ATTRIBUTE);
        String effectiveLevel = resolveEffectiveLevel(access.token().maxLevel(), maxLevel);
        QueryOutcome outcome;
        try {
            outcome = platform.metadataColumns(normalizedId, effectiveLevel, access.token().appCode());
        } catch (PlatformDataApiClient.PlatformUnavailable ex) {
            log.error("event=metadata_api_platform_unavailable api={} cause={}", ApiCodes.METADATA_COLUMNS, ex.code());
            throw new OpenApiException(OpenApiError.SERVICE_UNAVAILABLE);
        }
        if (outcome.rejection() != null) {
            throw new OpenApiException(OpenApiFormat.mapRejection(log, ApiCodes.METADATA_COLUMNS, outcome.rejection()));
        }
        Map<String, Object> payload = outcome.payload();
        request.setAttribute(OpenMdmResource.ROWS_ATTRIBUTE, listCount(payload, "items", "columns", "rows"));
        return outputFormat.respond(payload, "metadata-columns-" + normalizedId);
    }

    private static String parseUuidOrThrow(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        try {
            return UUID.fromString(rawId.trim()).toString();
        } catch (IllegalArgumentException ex) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
    }

    /** Caller may narrow maxLevel below the app cap, never raise it above the app's configured maxLevel. */
    private static String resolveEffectiveLevel(String appMaxLevel, String requestedLevel) {
        if (requestedLevel == null || requestedLevel.isBlank()) {
            return appMaxLevel;
        }
        DataSecurityLevel requested = DataSecurityLevel.parse(requestedLevel.trim());
        if (requested == null) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        if (appMaxLevel != null && !appMaxLevel.isBlank()) {
            DataSecurityLevel appMax = DataSecurityLevel.parse(appMaxLevel.trim());
            if (appMax != null && requested.number() > appMax.number()) {
                throw new OpenApiException(OpenApiError.LEVEL_NOT_ALLOWED);
            }
        }
        return requested.code();
    }

    private static Object listCount(Map<String, Object> payload, String... keys) {
        if (payload == null) {
            return null;
        }
        for (String key : keys) {
            if (payload.get(key) instanceof List<?> list) {
                return list.size();
            }
        }
        return null;
    }
}
