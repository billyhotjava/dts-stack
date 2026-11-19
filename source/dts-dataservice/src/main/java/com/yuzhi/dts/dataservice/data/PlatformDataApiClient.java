package com.yuzhi.dts.dataservice.data;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import java.io.IOException;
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
 * Sprint110 F6: calls the dts-platform internal data API (catalog and queries) over HTTP only (ADR-2). The external
 * application has already passed token, IP, grant and rate checks here; platform runs the query and masking.
 */
@Component
public class PlatformDataApiClient {

    private static final Logger log = LoggerFactory.getLogger(PlatformDataApiClient.class);
    static final String SERVICE_HEADER = "X-DTS-Service";
    static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";
    static final String APP_CODE_HEADER = "X-DTS-App-Code";
    static final String APP_MAX_LEVEL_HEADER = "X-DTS-App-Max-Level";
    static final String BASE_PATH = "/api/internal/data-api/v1/";
    static final String SERVICE_NAME = "dts-dataservice";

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
    public record CatalogEntry(String code, String name, String classification, String description, java.util.UUID productId, String productCode) {}

    /** Platform answered with a 4xx: the API cannot run for this request. */
    public record Rejection(int status, String code) {}

    /** Outcome of a forwarded query: either the platform payload or a 4xx rejection. */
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
                    .body(body == null || body.length == 0 ? (batch ? "[]" : "{}").getBytes() : body)
                    .retrieve()
                    .body(String.class)
            );
            return new QueryOutcome(read(response, new TypeReference<Map<String, Object>>() {}), null);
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

    /** 403 is a rejection only when platform says why (LEVEL_NOT_ALLOWED); a bare 401/403 means our credential is wrong. */
    private boolean isPlatformRejection(RestClientResponseException ex) {
        return ex.getStatusCode().value() == 403 && errorCode(ex.getResponseBodyAsString()) != null;
    }

    private String errorCode(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            Object code = objectMapper.readValue(body, new TypeReference<Map<String, Object>>() {}).get("code");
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
