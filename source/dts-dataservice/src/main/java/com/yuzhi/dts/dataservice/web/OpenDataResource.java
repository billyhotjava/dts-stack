package com.yuzhi.dts.dataservice.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.access.AccessCache.AppAccess;
import com.yuzhi.dts.dataservice.access.OpenApiAccessFilter;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.QueryOutcome;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.Rejection;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sprint110 F6: data APIs published in "数据 API 管理", called with an external application token. Token, IP allowlist,
 * grant ({@code data.<code>}) and rate cap are checked by {@link OpenApiAccessFilter}; the query itself runs in
 * dts-platform with the application's optional highest data level. Platform being down only affects these APIs.
 */
@RestController
@RequestMapping("/openapi/data/v1")
public class OpenDataResource {

    private static final Logger log = LoggerFactory.getLogger(OpenDataResource.class);

    private final PlatformDataApiClient platform;
    private final ObjectMapper objectMapper;

    public OpenDataResource(PlatformDataApiClient platform, ObjectMapper objectMapper) {
        this.platform = platform;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/{code}")
    public ResponseEntity<?> query(
        @PathVariable("code") String code,
        @RequestBody(required = false) JsonNode body,
        @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
        HttpServletRequest request
    ) throws IOException {
        if (body != null && !body.isObject()) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        Map<String, Object> payload = forward(code, false, body, request);
        request.setAttribute(OpenMdmResource.ROWS_ATTRIBUTE, rowCount(payload.get("rows")));
        if (accept != null && accept.toLowerCase(java.util.Locale.ROOT).contains(MediaType.APPLICATION_XML_VALUE)) {
            return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.APPLICATION_XML, StandardCharsets.UTF_8))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(SimpleXml.of(payload).getBytes(StandardCharsets.UTF_8));
        }
        return ok(payload);
    }

    @PostMapping("/{code}/batch")
    public ResponseEntity<?> batch(
        @PathVariable("code") String code,
        @RequestBody(required = false) JsonNode body,
        HttpServletRequest request
    ) throws IOException {
        if (body != null && !body.isArray()) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        Map<String, Object> payload = forward(code, true, body, request);
        request.setAttribute(OpenMdmResource.ROWS_ATTRIBUTE, payload.get("count"));
        return ok(payload);
    }

    private Map<String, Object> forward(String code, boolean batch, JsonNode body, HttpServletRequest request)
        throws IOException {
        AppAccess access = (AppAccess) request.getAttribute(OpenApiAccessFilter.ACCESS_ATTRIBUTE);
        byte[] raw = body == null ? null : objectMapper.writeValueAsBytes(body);
        QueryOutcome outcome;
        try {
            outcome = platform.query(code, batch, access.token().appCode(), access.token().maxLevel(), raw);
        } catch (PlatformDataApiClient.PlatformUnavailable ex) {
            log.error("event=data_api_platform_unavailable api={} cause={}", code, ex.code());
            throw new OpenApiException(OpenApiError.SERVICE_UNAVAILABLE);
        }
        if (outcome.rejection() != null) {
            throw new OpenApiException(map(code, outcome.rejection()));
        }
        return outcome.payload();
    }

    private static OpenApiError map(String code, Rejection rejection) {
        return switch (rejection.status()) {
            case 400 -> OpenApiError.PARAM_INVALID;
            case 403 -> OpenApiError.LEVEL_NOT_ALLOWED;
            case 404 -> OpenApiError.NOT_FOUND;
            case 409 -> OpenApiError.API_NOT_READY;
            default -> {
                log.warn("event=data_api_unexpected_rejection api={} status={} code={}", code, rejection.status(), rejection.code());
                yield OpenApiError.INTERNAL_ERROR;
            }
        };
    }

    private static ResponseEntity<ApiEnvelope<Map<String, Object>>> ok(Map<String, Object> payload) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(ApiEnvelope.ok(payload));
    }

    private static Object rowCount(Object rows) {
        return rows instanceof List<?> list ? list.size() : null;
    }
}
