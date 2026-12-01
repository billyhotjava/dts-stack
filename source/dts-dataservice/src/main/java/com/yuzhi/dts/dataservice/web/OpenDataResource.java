package com.yuzhi.dts.dataservice.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.access.AccessCache.AppAccess;
import com.yuzhi.dts.dataservice.access.ApiCodes;
import com.yuzhi.dts.dataservice.access.OpenApiAccessFilter;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient;
import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.QueryOutcome;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sprint110 F6 + Sprint113 S8/T01 & S8/T04: data APIs published in "数据 API 管理", called with an external
 * application token. Token, IP allowlist, grant ({@code data.<code>}) and rate cap are checked by
 * {@link OpenApiAccessFilter}; queries and controlled writes run in dts-platform with the application's optional
 * highest data level. Platform being down only affects these APIs.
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
        @RequestParam(name = "format", required = false) String format,
        @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
        HttpServletRequest request
    ) throws IOException {
        if (body != null && !body.isObject()) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        OpenApiFormat outputFormat = OpenApiFormat.resolve(format, accept);
        Map<String, Object> payload = forwardQuery(code, false, body, request);
        request.setAttribute(OpenMdmResource.ROWS_ATTRIBUTE, rowCount(payload.get("rows")));
        return outputFormat.respond(payload, code);
    }

    @PostMapping("/{code}/batch")
    public ResponseEntity<?> batch(
        @PathVariable("code") String code,
        @RequestBody(required = false) JsonNode body,
        @RequestParam(name = "format", required = false) String format,
        @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept,
        HttpServletRequest request
    ) throws IOException {
        if (body != null && !body.isArray()) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        OpenApiFormat outputFormat = OpenApiFormat.resolve(format, accept);
        Map<String, Object> payload = forwardQuery(code, true, body, request);
        request.setAttribute(OpenMdmResource.ROWS_ATTRIBUTE, payload.get("count"));
        return outputFormat.respond(payload, code);
    }

    /**
     * Sprint113 S8/T04: controlled data update API (default OFF). Requires explicit {@code allowWrite=true}
     * on the external app's grant for {@code data.<code>} in addition to platform API-level write allowlist.
     */
    @PostMapping("/{code}/write")
    public ResponseEntity<?> write(
        @PathVariable("code") String code,
        @RequestBody(required = false) JsonNode body,
        HttpServletRequest request
    ) throws IOException {
        AppAccess access = (AppAccess) request.getAttribute(OpenApiAccessFilter.ACCESS_ATTRIBUTE);
        if (access == null || !access.allowsWrite(ApiCodes.dataCode(code))) {
            throw new OpenApiException(OpenApiError.FORBIDDEN);
        }
        validateWriteBody(body);
        byte[] raw = objectMapper.writeValueAsBytes(body);
        QueryOutcome outcome;
        try {
            outcome = platform.write(code, access.token().appCode(), access.token().maxLevel(), raw);
        } catch (PlatformDataApiClient.PlatformUnavailable ex) {
            log.error("event=data_api_write_platform_unavailable api={} cause={}", code, ex.code());
            throw new OpenApiException(OpenApiError.SERVICE_UNAVAILABLE);
        }
        if (outcome.rejection() != null) {
            throw new OpenApiException(OpenApiFormat.mapRejection(log, code, outcome.rejection()));
        }
        Map<String, Object> payload = outcome.payload();
        request.setAttribute(OpenMdmResource.ROWS_ATTRIBUTE, affectedCount(payload));
        return OpenApiFormat.JSON.respond(payload, code);
    }

    private Map<String, Object> forwardQuery(String code, boolean batch, JsonNode body, HttpServletRequest request)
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
            throw new OpenApiException(OpenApiFormat.mapRejection(log, code, outcome.rejection()));
        }
        return outcome.payload();
    }

    private static void validateWriteBody(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        JsonNode mode = body.get("mode");
        if (mode != null && !mode.isNull() && (!mode.isTextual() || mode.asText().isBlank())) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        JsonNode row = body.get("row");
        JsonNode rows = body.get("rows");
        boolean hasRow = row != null && !row.isNull();
        boolean hasRows = rows != null && !rows.isNull();
        if (!hasRow && !hasRows) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        if (hasRow && !row.isObject()) {
            throw new OpenApiException(OpenApiError.PARAM_INVALID);
        }
        if (hasRows) {
            if (!rows.isArray() || rows.isEmpty()) {
                throw new OpenApiException(OpenApiError.PARAM_INVALID);
            }
            for (JsonNode element : rows) {
                if (element == null || !element.isObject()) {
                    throw new OpenApiException(OpenApiError.PARAM_INVALID);
                }
            }
        }
    }

    private static Object rowCount(Object rows) {
        return rows instanceof List<?> list ? list.size() : null;
    }

    private static Object affectedCount(Map<String, Object> payload) {
        if (payload == null) {
            return null;
        }
        if (payload.get("affectedRows") != null) {
            return payload.get("affectedRows");
        }
        if (payload.get("affected") != null) {
            return payload.get("affected");
        }
        return payload.get("count");
    }
}
