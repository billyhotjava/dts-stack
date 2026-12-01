package com.yuzhi.dts.dataservice.web;

import com.yuzhi.dts.dataservice.data.PlatformDataApiClient.Rejection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MimeTypeUtils;

/**
 * Shared format negotiation (JSON / XML / CSV via {@code ?format=} or {@code Accept}) and platform rejection
 * mapping for open API controllers.
 */
enum OpenApiFormat {
    JSON,
    XML,
    CSV;

    static final MediaType TEXT_CSV_UTF8 = new MediaType("text", "csv", StandardCharsets.UTF_8);
    static final MediaType APPLICATION_XML_UTF8 = new MediaType(MediaType.APPLICATION_XML, StandardCharsets.UTF_8);

    static OpenApiFormat resolve(String formatParam, String acceptHeader) {
        if (formatParam != null && !formatParam.isBlank()) {
            return switch (formatParam.trim().toLowerCase(Locale.ROOT)) {
                case "json" -> JSON;
                case "xml" -> XML;
                case "csv" -> CSV;
                default -> throw new OpenApiException(OpenApiError.PARAM_INVALID);
            };
        }
        if (acceptHeader == null || acceptHeader.isBlank()) {
            return JSON;
        }
        try {
            List<MediaType> types = new ArrayList<>(MediaType.parseMediaTypes(acceptHeader));
            MimeTypeUtils.sortBySpecificity(types);
            types.sort((a, b) -> Double.compare(b.getQualityValue(), a.getQualityValue()));
            for (MediaType type : types) {
                if (type.isWildcardType()) {
                    continue;
                }
                if ("text".equalsIgnoreCase(type.getType()) && "csv".equalsIgnoreCase(type.getSubtype())) {
                    return CSV;
                }
                if (
                    ("application".equalsIgnoreCase(type.getType()) || "text".equalsIgnoreCase(type.getType())) &&
                    "xml".equalsIgnoreCase(type.getSubtype())
                ) {
                    return XML;
                }
                if ("application".equalsIgnoreCase(type.getType()) && "json".equalsIgnoreCase(type.getSubtype())) {
                    return JSON;
                }
            }
            return JSON;
        } catch (InvalidMediaTypeException ex) {
            String lower = acceptHeader.toLowerCase(Locale.ROOT);
            if (lower.contains("text/csv")) {
                return CSV;
            }
            if (lower.contains("application/xml") || lower.contains("text/xml")) {
                return XML;
            }
            return JSON;
        }
    }

    ResponseEntity<?> respond(Map<String, Object> payload, String csvBaseName) {
        return switch (this) {
            case CSV -> ResponseEntity.ok()
                .contentType(TEXT_CSV_UTF8)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + sanitizeFilename(csvBaseName) + ".csv\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(SimpleCsv.toUtf8Bytes(payload));
            case XML -> ResponseEntity.ok()
                .contentType(APPLICATION_XML_UTF8)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(SimpleXml.toUtf8Bytes(payload));
            case JSON -> ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiEnvelope.ok(payload));
        };
    }

    static OpenApiError mapRejection(Logger log, String api, Rejection rejection) {
        return switch (rejection.status()) {
            case 400 -> OpenApiError.PARAM_INVALID;
            case 403 -> "LEVEL_NOT_ALLOWED".equalsIgnoreCase(rejection.code())
                ? OpenApiError.LEVEL_NOT_ALLOWED
                : OpenApiError.FORBIDDEN;
            case 404 -> OpenApiError.NOT_FOUND;
            case 409 -> OpenApiError.API_NOT_READY;
            default -> {
                log.warn("event=platform_api_unexpected_rejection api={} status={} code={}", api, rejection.status(), rejection.code());
                yield OpenApiError.INTERNAL_ERROR;
            }
        };
    }

    private static String sanitizeFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            return "export";
        }
        String cleaned = raw.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.isBlank() ? "export" : cleaned;
    }
}
