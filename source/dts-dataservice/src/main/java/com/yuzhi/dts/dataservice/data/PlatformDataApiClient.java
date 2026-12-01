package com.yuzhi.dts.dataservice.data;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Sprint110 F6 + Sprint113 S8: calls dts-platform internal data, metadata, and dictionary APIs over HTTP only (ADR-2).
 * The external application has already passed token, IP, grant and rate checks here; platform runs the query,
 * write validation, and masking.
 */
@Component
public class PlatformDataApiClient {

    private static final Logger log = LoggerFactory.getLogger(PlatformDataApiClient.class);
    static final String SERVICE_HEADER = "X-DTS-Service";
    static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";
    static final String APP_CODE_HEADER = "X-DTS-App-Code";
    static final String APP_MAX_LEVEL_HEADER = "X-DTS-App-Max-Level";
    static final String BASE_PATH = "/api/internal/data-api/v1/";
    static final String METADATA_BASE_PATH = "/api/internal/metadata/v1";
    static final String DICT_BASE_PATH = "/api/internal/dict/v1";
    static final String SERVICE_NAME = "dts-dataservice";

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<Object>> LIST_TYPE = new TypeReference<>() {};

    private final RestClient restClient;
    private final DataserviceProperties properties;
    private final ObjectMapper objectMapper;

    public PlatformDataApiClient(
        @Qualifier("platformRestClient") RestClient restClient,
        DataserviceProperties properties,
        ObjectMapper objectMapper
    ) {
        this.restClient = restClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /** Published data APIs; {@code classification} is PUBLIC/INTERNAL/SECRET/CONFIDENTIAL or null. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CatalogEntry(
        String code,
        String name,
        String classification,
        String description,
        java.util.UUID productId,
        String productCode,
        Boolean allowWrite
    ) {
        public CatalogEntry(
            String code,
            String name,
            String classification,
            String description,
            java.util.UUID productId,
            String productCode
        ) {
            this(code, name, classification, description, productId, productCode, null);
        }
    }

    /** Platform answered with a 4xx: the API cannot run for this request. */
    public record Rejection(int status, String code) {}

    /** Outcome of a forwarded call: either the platform payload or a 4xx rejection. */
    public record QueryOutcome(Map<String, Object> payload, Rejection rejection) {}

    public List<CatalogEntry> catalog() {
        String body;
        try {
            body = send(() ->
                restClient
                    .get()
                    .uri(BASE_PATH + "catalog")
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(h -> {
                        h.set(SERVICE_HEADER, SERVICE_NAME);
                        h.set(SERVICE_TOKEN_HEADER, token());
                    })
                    .retrieve()
                    .body(String.class)
            );
        } catch (Rejected ex) {
            throw new PlatformUnavailable("HTTP_" + ex.rejection.status());
        }
        return read(body, new TypeReference<List<CatalogEntry>>() {});
    }

    /** Forwards one query ({@code batch=false}, body is an object) or a batch (body is an array). */
    public QueryOutcome query(String platformCode, boolean batch, String appCode, String maxLevel, byte[] body) {
        try {
            String response = send(() ->
                restClient
                    .post()
                    .uri(BASE_PATH + "{code}/" + (batch ? "batch" : "query"), platformCode)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(h -> {
                        h.set(SERVICE_HEADER, SERVICE_NAME);
                        h.set(SERVICE_TOKEN_HEADER, token());
                        h.set(APP_CODE_HEADER, appCode);
                        if (maxLevel != null) {
                            h.set(APP_MAX_LEVEL_HEADER, maxLevel);
                        }
                    })
                    .body(body == null || body.length == 0 ? (batch ? "[]" : "{}").getBytes(StandardCharsets.UTF_8) : body)
                    .retrieve()
                    .body(String.class)
            );
            return new QueryOutcome(read(response, MAP_TYPE), null);
        } catch (Rejected ex) {
            return new QueryOutcome(null, ex.rejection);
        }
    }

    /** Sprint113 S8/T04: forwards a controlled write request ({@code mode}, {@code row}/{@code rows}) to dts-platform. */
    public QueryOutcome write(String platformCode, String appCode, String maxLevel, byte[] body) {
        try {
            String response = send(() ->
                restClient
                    .post()
                    .uri(BASE_PATH + "{code}/write", platformCode)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(h -> {
                        h.set(SERVICE_HEADER, SERVICE_NAME);
                        h.set(SERVICE_TOKEN_HEADER, token());
                        h.set(APP_CODE_HEADER, appCode);
                        if (maxLevel != null) {
                            h.set(APP_MAX_LEVEL_HEADER, maxLevel);
                        }
                    })
                    .body(body == null || body.length == 0 ? "{}".getBytes(StandardCharsets.UTF_8) : body)
                    .retrieve()
                    .body(String.class)
            );
            return new QueryOutcome(read(response, MAP_TYPE), null);
        } catch (Rejected ex) {
            return new QueryOutcome(null, ex.rejection);
        }
    }

    /** Sprint113 S8/T02: queries published metadata assets bounded by {@code maxLevel}. */
    public QueryOutcome metadataAssets(
        String keyword,
        String domain,
        String dept,
        String maxLevel,
        Integer page,
        Integer size,
        String appCode
    ) {
        try {
            String response = send(() ->
                restClient
                    .get()
                    .uri(uriBuilder -> {
                        uriBuilder.path(METADATA_BASE_PATH + "/assets");
                        if (keyword != null && !keyword.isBlank()) {
                            uriBuilder.queryParam("keyword", keyword.trim());
                        }
                        if (domain != null && !domain.isBlank()) {
                            uriBuilder.queryParam("domain", domain.trim());
                        }
                        if (dept != null && !dept.isBlank()) {
                            uriBuilder.queryParam("dept", dept.trim());
                        }
                        if (maxLevel != null && !maxLevel.isBlank()) {
                            uriBuilder.queryParam("maxLevel", maxLevel.trim());
                        }
                        if (page != null) {
                            uriBuilder.queryParam("page", page);
                        }
                        if (size != null) {
                            uriBuilder.queryParam("size", size);
                        }
                        return uriBuilder.build();
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(h -> {
                        h.set(SERVICE_HEADER, SERVICE_NAME);
                        h.set(SERVICE_TOKEN_HEADER, token());
                        h.set(APP_CODE_HEADER, appCode);
                        if (maxLevel != null && !maxLevel.isBlank()) {
                            h.set(APP_MAX_LEVEL_HEADER, maxLevel.trim());
                        }
                    })
                    .retrieve()
                    .body(String.class)
            );
            return new QueryOutcome(readObjectPayload(response), null);
        } catch (Rejected ex) {
            return new QueryOutcome(null, ex.rejection);
        }
    }

    /** Sprint113 S8/T02: queries columns of a published metadata asset bounded by {@code maxLevel}. */
    public QueryOutcome metadataColumns(String assetId, String maxLevel, String appCode) {
        try {
            String response = send(() ->
                restClient
                    .get()
                    .uri(uriBuilder -> {
                        uriBuilder.path(METADATA_BASE_PATH + "/assets/{id}/columns");
                        if (maxLevel != null && !maxLevel.isBlank()) {
                            uriBuilder.queryParam("maxLevel", maxLevel.trim());
                        }
                        return uriBuilder.build(assetId);
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(h -> {
                        h.set(SERVICE_HEADER, SERVICE_NAME);
                        h.set(SERVICE_TOKEN_HEADER, token());
                        h.set(APP_CODE_HEADER, appCode);
                        if (maxLevel != null && !maxLevel.isBlank()) {
                            h.set(APP_MAX_LEVEL_HEADER, maxLevel.trim());
                        }
                    })
                    .retrieve()
                    .body(String.class)
            );
            return new QueryOutcome(readObjectPayload(response), null);
        } catch (Rejected ex) {
            return new QueryOutcome(null, ex.rejection);
        }
    }

    /** Sprint113 S8/T03: queries data dictionary / reference code directories. */
    public QueryOutcome dictCodes(String keyword, String appCode) {
        try {
            String response = send(() ->
                restClient
                    .get()
                    .uri(uriBuilder -> {
                        uriBuilder.path(DICT_BASE_PATH + "/codes");
                        if (keyword != null && !keyword.isBlank()) {
                            uriBuilder.queryParam("keyword", keyword.trim());
                        }
                        return uriBuilder.build();
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(h -> {
                        h.set(SERVICE_HEADER, SERVICE_NAME);
                        h.set(SERVICE_TOKEN_HEADER, token());
                        h.set(APP_CODE_HEADER, appCode);
                    })
                    .retrieve()
                    .body(String.class)
            );
            return new QueryOutcome(readObjectPayload(response), null);
        } catch (Rejected ex) {
            return new QueryOutcome(null, ex.rejection);
        }
    }

    /** Sprint113 S8/T03: queries items of a data dictionary / reference code. */
    public QueryOutcome dictItems(String code, Boolean includeDisabled, String appCode) {
        try {
            String response = send(() ->
                restClient
                    .get()
                    .uri(uriBuilder -> {
                        uriBuilder.path(DICT_BASE_PATH + "/codes/{code}/items");
                        if (includeDisabled != null) {
                            uriBuilder.queryParam("includeDisabled", includeDisabled);
                        }
                        return uriBuilder.build(code);
                    })
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(h -> {
                        h.set(SERVICE_HEADER, SERVICE_NAME);
                        h.set(SERVICE_TOKEN_HEADER, token());
                        h.set(APP_CODE_HEADER, appCode);
                    })
                    .retrieve()
                    .body(String.class)
            );
            return new QueryOutcome(readObjectPayload(response), null);
        } catch (Rejected ex) {
            return new QueryOutcome(null, ex.rejection);
        }
    }

    private String token() {
        DataserviceProperties.Platform platform = properties.getPlatform();
        if (!platform.hasServiceToken()) {
            throw new PlatformUnavailable("SERVICE_TOKEN_NOT_CONFIGURED");
        }
        return platform.getServiceToken();
    }

    private String send(java.util.function.Supplier<String> call) {
        try {
            return call.get();
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            boolean clientError = status >= 400 && status < 500 && status != 401 && status != 403;
            if (clientError || isPlatformRejection(ex)) {
                throw new Rejected(new Rejection(status, errorCode(ex.getResponseBodyAsString())));
            }
            throw new PlatformUnavailable("HTTP_" + status);
        } catch (RestClientException ex) {
            throw new PlatformUnavailable("TRANSPORT_" + rootCauseName(ex));
        }
    }

    /** 403 is a rejection only when platform says why (LEVEL_NOT_ALLOWED / FORBIDDEN); a bare 401/403 means our credential is wrong. */
    private boolean isPlatformRejection(RestClientResponseException ex) {
        return ex.getStatusCode().value() == 403 && errorCode(ex.getResponseBodyAsString()) != null;
    }

    private String errorCode(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            Object code = objectMapper.readValue(body, MAP_TYPE).get("code");
            return code == null ? null : code.toString();
        } catch (IOException ex) {
            return null;
        }
    }

    private <T> T read(String body, TypeReference<T> type) {
        if (body == null || body.isBlank()) {
            throw new PlatformUnavailable("EMPTY_BODY");
        }
        try {
            return objectMapper.readValue(body, type);
        } catch (IOException ex) {
            log.warn("event=platform_data_api_invalid_json");
            throw new PlatformUnavailable("INVALID_JSON");
        }
    }

    private Map<String, Object> readObjectPayload(String body) {
        if (body == null || body.isBlank()) {
            throw new PlatformUnavailable("EMPTY_BODY");
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            if (node == null || node.isNull()) {
                throw new PlatformUnavailable("EMPTY_BODY");
            }
            if (node.isObject()) {
                return objectMapper.convertValue(node, MAP_TYPE);
            }
            if (node.isArray()) {
                List<Object> items = objectMapper.convertValue(node, LIST_TYPE);
                Map<String, Object> wrapped = new LinkedHashMap<>();
                wrapped.put("items", items);
                wrapped.put("total", items.size());
                return wrapped;
            }
            throw new PlatformUnavailable("INVALID_JSON");
        } catch (IOException | IllegalArgumentException ex) {
            log.warn("event=platform_data_api_invalid_json");
            throw new PlatformUnavailable("INVALID_JSON");
        }
    }

    private static String rootCauseName(Throwable ex) {
        Throwable cursor = ex;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        return cursor.getClass().getSimpleName();
    }

    private static final class Rejected extends RuntimeException {

        private final Rejection rejection;

        Rejected(Rejection rejection) {
            super(rejection.code(), null, false, false);
            this.rejection = rejection;
        }
    }

    /** dts-platform could not be reached or did not answer properly; the code is safe to log. */
    public static final class PlatformUnavailable extends RuntimeException {

        private final String code;

        public PlatformUnavailable(String code) {
            super(code, null, false, false);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
