package com.yuzhi.dts.dataservice.web;

import com.yuzhi.dts.dataservice.access.AccessCache.AppAccess;
import com.yuzhi.dts.dataservice.access.ApiCodes;
import com.yuzhi.dts.dataservice.access.OpenApiAccessFilter;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.QueryOutcome;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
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
 * Sprint113 S8/T03 (PG-048): built-in open data dictionary / reference code query APIs ({@code dict.codes},
 * {@code dict.items}). Token, IP allowlist, grant, rate limit, and audit are enforced by {@link OpenApiAccessFilter};
 * dictionary data is pulled read-only from dts-platform.
 */
@RestController
@RequestMapping("/openapi/dict/v1")
public class OpenDictResource {

    private static final Logger log = LoggerFactory.getLogger(OpenDictResource.class);

    private final PlatformDataApiClient platform;

    public OpenDictResource(PlatformDataApiClient platform) {
        this.platform = platform;
    }

    @GetMapping("/codes")
    public ResponseEntity<?> codes(
        @RequestParam(name = "keyword", required = false) String keyword,
        @RequestParam(name = "format", required = false) String format,
        @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
        HttpServletRequest request
    ) {
        OpenApiFormat outputFormat = OpenApiFormat.resolve(format, accept);
        AppAccess access = (AppAccess) request.getAttribute(OpenApiAccessFilter.ACCESS_ATTRIBUTE);
        QueryOutcome outcome;
        try {
            outcome = platform.dictCodes(keyword, access.token().appCode());
        } catch (PlatformDataApiClient.PlatformUnavailable ex) {
            log.error("event=dict_api_platform_unavailable api={} cause={}", ApiCodes.DICT_CODES, ex.code());
            throw new OpenApiException(OpenApiError.SERVICE_UNAVAILABLE);
        }
        if (outcome.rejection() != null) {
            throw new OpenApiException(OpenApiFormat.mapRejection(log, ApiCodes.DICT_CODES, outcome.rejection()));
        }
        Map<String, Object> payload = outcome.payload();
        request.setAttribute(OpenMdmResource.ROWS_ATTRIBUTE, listCount(payload, "items", "codes", "rows"));
        return outputFormat.respond(payload, "dict-codes");
    }

    @GetMapping("/codes/{code}/items")
    public ResponseEntity<?> items(
        @PathVariable("code") String code,
        @RequestParam(name = "includeDisabled", required = false) Boolean includeDisabled,
        @RequestParam(name = "format", required = false) String format,
        @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
        HttpServletRequest request
    ) {
        OpenApiFormat outputFormat = OpenApiFormat.resolve(format, accept);
        AppAccess access = (AppAccess) request.getAttribute(OpenApiAccessFilter.ACCESS_ATTRIBUTE);
        QueryOutcome outcome;
        try {
            outcome = platform.dictItems(code, includeDisabled, access.token().appCode());
        } catch (PlatformDataApiClient.PlatformUnavailable ex) {
            log.error("event=dict_api_platform_unavailable api={} cause={}", ApiCodes.DICT_ITEMS, ex.code());
            throw new OpenApiException(OpenApiError.SERVICE_UNAVAILABLE);
        }
        if (outcome.rejection() != null) {
            throw new OpenApiException(OpenApiFormat.mapRejection(log, ApiCodes.DICT_ITEMS, outcome.rejection()));
        }
        Map<String, Object> payload = outcome.payload();
        request.setAttribute(OpenMdmResource.ROWS_ATTRIBUTE, listCount(payload, "items", "rows"));
        return outputFormat.respond(payload, "dict-items-" + code);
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
