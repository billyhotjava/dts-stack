package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.service.services.ApiCatalogService;
import com.yuzhi.dts.platform.service.services.DataApiCaller;
import com.yuzhi.dts.platform.service.services.DataApiQueryException;
import com.yuzhi.dts.platform.service.services.SvcApiQueryService;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sprint110 F6: data APIs are called from outside only through dts-dataservice, which has already checked the external
 * application's token, IP allowlist, grant and rate limit. This resource runs the query for that application.
 */
@RestController
@RequestMapping("/api/internal/data-api/v1")
@PreAuthorize(
    "hasAuthority('" + AuthoritiesConstants.SERVICE_INTERNAL + "') and authentication.name == 'service:dts-dataservice'"
)
public class DataApiInternalResource {

    static final String APP_CODE_HEADER = "X-DTS-App-Code";
    static final String APP_MAX_LEVEL_HEADER = "X-DTS-App-Max-Level";

    private final ApiCatalogService catalogService;
    private final SvcApiQueryService queryService;

    public DataApiInternalResource(ApiCatalogService catalogService, SvcApiQueryService queryService) {
        this.catalogService = catalogService;
        this.queryService = queryService;
    }

    /** Published data APIs that an external application can be granted. */
    @GetMapping("/catalog")
    public List<ApiCatalogService.PublishedApi> catalog() {
        return catalogService.publishedApis();
    }

    @PostMapping("/{code}/query")
    public Map<String, Object> query(
        @PathVariable("code") String code,
        @RequestHeader(APP_CODE_HEADER) String appCode,
        @RequestHeader(value = APP_MAX_LEVEL_HEADER, required = false) String maxLevel,
        @RequestBody(required = false) Map<String, Object> body
    ) {
        return queryService.query(code.trim(), body != null ? body : Map.of(), caller(appCode, maxLevel)).payload();
    }

    @PostMapping("/{code}/batch")
    public Map<String, Object> batch(
        @PathVariable("code") String code,
        @RequestHeader(APP_CODE_HEADER) String appCode,
        @RequestHeader(value = APP_MAX_LEVEL_HEADER, required = false) String maxLevel,
        @RequestBody(required = false) List<Map<String, Object>> body
    ) {
        return queryService.batchQuery(code.trim(), body, caller(appCode, maxLevel));
    }

    @PostMapping("/{code}/write")
    public Map<String, Object> write(
        @PathVariable("code") String code,
        @RequestHeader(APP_CODE_HEADER) String appCode,
        @RequestHeader(value = APP_MAX_LEVEL_HEADER, required = false) String maxLevel,
        @RequestBody(required = false) Map<String, Object> body
    ) {
        return queryService.write(code.trim(), body != null ? body : Map.of(), caller(appCode, maxLevel));
    }

    @ExceptionHandler(DataApiQueryException.class)
    ResponseEntity<Map<String, String>> rejected(DataApiQueryException ex) {
        return ResponseEntity.status(ex.status()).body(Map.of("code", ex.code(), "message", ex.getMessage()));
    }

    private static DataApiCaller caller(String appCode, String maxLevel) {
        if (!StringUtils.hasText(maxLevel)) {
            return new DataApiCaller(appCode, null);
        }
        DataLevel level = DataLevel.normalize(maxLevel);
        if (level == null) {
            throw DataApiQueryException.badRequest("应用最高密级不合法：" + maxLevel);
        }
        return new DataApiCaller(appCode, level);
    }
}
