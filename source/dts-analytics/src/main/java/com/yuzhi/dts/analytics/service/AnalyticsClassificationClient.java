package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.config.AnalyticsOutboundPlatformProperties;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class AnalyticsClassificationClient {

    public static final String SOURCE_CLASSIFICATION_MISSING =
        "CONSUMER_CLASSIFICATION_SOURCE_MISSING";

    private static final String SQL_SOURCE_CODE_PREFIX = "CONSUMER_SQL_SOURCE_";
    private static final String SERVICE_HEADER = "X-DTS-Service";
    private static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";
    private static final String LEGACY_SOURCE_CLASSIFICATION_MISSING_DETAIL =
        "Consumer source classification is missing or pending:";

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final AnalyticsOutboundPlatformProperties properties;

    public AnalyticsClassificationClient(
        RestTemplateBuilder builder,
        ObjectMapper objectMapper,
        AnalyticsOutboundPlatformProperties properties
    ) {
        Duration timeout = Duration.ofSeconds(Math.max(1L, properties.getTimeoutSeconds()));
        this.restTemplate = builder.setConnectTimeout(timeout).setReadTimeout(timeout).build();
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public ClassificationResult derive(
        String consumerType,
        String consumerKey,
        String manualFloor,
        List<SubjectRef> upstreams,
        String originRef
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("consumerType", consumerType);
        body.put("consumerKey", consumerKey);
        if (StringUtils.hasText(manualFloor)) {
            body.put("manualFloor", manualFloor.trim());
        }
        body.put("upstreams", upstreams);
        body.put("originRef", originRef);
        return result(post("/api/catalog/classifications/consumers/derive", body));
    }

    public record SqlSource(java.util.UUID sourceId, String sql) {}

    public List<SubjectRef> resolveSqlSources(List<SqlSource> sources) {
        Object resolved = post("/api/catalog/classifications/consumers/sql-sources", Map.of("sources", sources)).get("data");
        if (!(resolved instanceof List<?>)) {
            throw new ClassificationContractException("SQL 数据来源解析未返回资产列表");
        }
        return objectMapper.convertValue(resolved,
            new com.fasterxml.jackson.core.type.TypeReference<List<SubjectRef>>() {});
    }

    public ClassificationResult requireCurrent(String consumerType, String consumerKey) {
        URI uri = UriComponentsBuilder.fromUri(uri("/api/catalog/classifications/consumers/guard"))
            .queryParam("consumerType", consumerType)
            .queryParam("consumerKey", consumerKey)
            .build(true)
            .toUri();
        return result(exchange(uri, HttpMethod.GET, null));
    }

    public AccessBinding bind(
        String bindingType,
        String bindingKey,
        String consumerType,
        String consumerKey,
        Instant validTo
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("bindingType", bindingType);
        body.put("bindingKey", bindingKey);
        body.put("consumerType", consumerType);
        body.put("consumerKey", consumerKey);
        if (validTo != null) {
            body.put("validTo", validTo.toString());
        }
        Map<String, Object> data = data(post("/api/catalog/classifications/consumers/access-bindings", body));
        return objectMapper.convertValue(data, AccessBinding.class);
    }

    public AccessBinding requireCurrentBinding(String bindingType, String bindingKey) {
        URI uri = UriComponentsBuilder.fromUri(uri("/api/catalog/classifications/consumers/access-bindings/guard"))
            .queryParam("bindingType", bindingType)
            .queryParam("bindingKey", bindingKey)
            .build(true)
            .toUri();
        return objectMapper.convertValue(data(exchange(uri, HttpMethod.GET, null)), AccessBinding.class);
    }

    public ExportSeal sealExport(String fileSubjectKey, List<SubjectRef> upstreams, String originRef) {
        Map<String, Object> body = Map.of(
            "fileSubjectKey",
            fileSubjectKey,
            "upstreams",
            upstreams,
            "originRef",
            originRef
        );
        JsonNode seal = objectMapper.valueToTree(data(post("/api/catalog/classifications/consumers/exports/seal", body)));
        String sealId = seal.path("sealId").textValue();
        String subjectKey = seal.path("subjectKey").textValue();
        String effectiveLevel = seal.path("effectiveLevel").textValue();
        JsonNode version = seal.path("snapshotVersion");
        DataSecurityLevel level = DataSecurityLevel.parse(effectiveLevel);
        if (!StringUtils.hasText(sealId) || !fileSubjectKey.trim().equals(subjectKey)
            || level == null || !level.code().equals(effectiveLevel)
            || !version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 0) {
            throw new ClassificationContractException("Platform returned an incomplete or mismatched export seal");
        }
        try {
            if (!UUID.fromString(sealId).toString().equalsIgnoreCase(sealId)) {
                throw new ClassificationContractException("Platform returned an invalid export seal ID");
            }
        } catch (IllegalArgumentException ex) {
            throw new ClassificationContractException("Platform returned an invalid export seal ID", ex);
        }
        return new ExportSeal(sealId, subjectKey, effectiveLevel, version.longValue());
    }

    private Map<String, Object> post(String path, Map<String, Object> body) {
        return exchange(uri(path), HttpMethod.POST, body);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> exchange(URI uri, HttpMethod method, Map<String, Object> body) {
        if (!properties.isEnabled()) {
            throw new ClassificationContractException("Platform classification contract is disabled");
        }
        try {
            Object raw = restTemplate.exchange(
                uri,
                method,
                new HttpEntity<>(body, headers()),
                Map.class
            ).getBody();
            if (!(raw instanceof Map<?, ?> response)) {
                throw new ClassificationContractException("Platform classification contract returned an empty response");
            }
            return (Map<String, Object>) response;
        } catch (ClassificationContractException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ClassificationContractException("Platform classification contract call failed", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(Map<String, Object> response) {
        Object raw = response.get("data");
        if (raw instanceof Map<?, ?> data) {
            return (Map<String, Object>) data;
        }
        if (response.containsKey("consumerType") || response.containsKey("bindingType")) {
            return response;
        }
        throw new ClassificationContractException("Platform classification contract response has no data");
    }

    private ClassificationResult result(Map<String, Object> response) {
        return objectMapper.convertValue(data(response), ClassificationResult.class);
    }

    private URI uri(String path) {
        String baseUrl = StringUtils.hasText(properties.getBaseUrl())
            ? properties.getBaseUrl().trim()
            : "http://dts-platform:8081";
        return UriComponentsBuilder.fromHttpUrl(baseUrl).path(path).build(true).toUri();
    }

    private HttpHeaders headers() {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(
            SERVICE_HEADER,
            StringUtils.hasText(properties.getServiceName())
                ? properties.getServiceName().trim()
                : "dts-analytics"
        );
        if (StringUtils.hasText(properties.getServiceToken())) {
            headers.set(SERVICE_TOKEN_HEADER, properties.getServiceToken().trim());
        }
        return headers;
    }

    public record SubjectRef(String subjectType, String subjectKey) {}

    public record ClassificationResult(
        String consumerType,
        String consumerKey,
        String effectiveLevel,
        String snapshotId,
        Long snapshotVersion,
        List<ResolvedSource> upstreams,
        String manualFloor,
        List<String> blockers
    ) {}

    public record ResolvedSource(
        String subjectType,
        String subjectKey,
        String snapshotId,
        Long snapshotVersion,
        String effectiveLevel
    ) {}

    public record AccessBinding(
        String bindingType,
        String bindingKey,
        String consumerType,
        String consumerKey,
        String snapshotId,
        Long snapshotVersion,
        String effectiveLevel,
        String status,
        Instant validTo
    ) {}

    public record ExportSeal(String snapshotId, String subjectKey, String effectiveLevel, Long snapshotVersion) {}

    public static class ClassificationContractException extends RuntimeException {

        private static final ObjectMapper BODY_READER = new ObjectMapper();

        private final boolean sourceClassificationMissing;
        private final int platformStatus;
        private final String platformCode;
        private final String platformMessage;
        private final Integer platformSourceIndex;

        public ClassificationContractException(String message) {
            super(message);
            this.sourceClassificationMissing = false;
            this.platformStatus = 0;
            this.platformCode = null;
            this.platformMessage = null;
            this.platformSourceIndex = null;
        }

        public ClassificationContractException(String message, Throwable cause) {
            super(message, cause);
            this.sourceClassificationMissing = containsSourceClassificationMissing(cause);
            RestClientResponseException response = response(cause);
            JsonNode body = response == null ? null : body(response);
            this.platformStatus = response == null ? 0 : response.getStatusCode().value();
            this.platformCode = body == null ? null : text(body.path("code"));
            this.platformMessage = body == null ? null : firstText(text(body.path("detail")), text(body.path("message")));
            JsonNode index = body == null ? null : body.path("data").path("sourceIndex");
            this.platformSourceIndex = index != null && index.canConvertToInt() ? index.asInt() : null;
        }

        public boolean isSourceClassificationMissing() {
            return sourceClassificationMissing;
        }

        /** The platform could not map one SQL source to exactly one catalog asset. */
        public boolean isSqlSourceRejected() {
            return platformCode != null && platformCode.startsWith(SQL_SOURCE_CODE_PREFIX);
        }

        /** No platform answer at all (disabled, timeout, connection refused) or a gateway/server outage. */
        public boolean isPlatformUnavailable() {
            return platformStatus == 0 || platformStatus == 502 || platformStatus == 503 || platformStatus == 504;
        }

        /** The message with what the platform answered, for logs and migration records. */
        public String describe() {
            StringBuilder text = new StringBuilder(getMessage() == null ? "Platform classification contract call failed" : getMessage());
            if (platformStatus != 0) {
                text.append(": HTTP ").append(platformStatus);
            }
            if (platformCode != null) {
                text.append(' ').append(platformCode);
            }
            if (platformMessage != null) {
                text.append(": ").append(platformMessage);
            } else if (platformStatus == 0 && getCause() != null) {
                text.append(": ").append(getCause().getClass().getSimpleName());
                if (StringUtils.hasText(getCause().getMessage())) {
                    text.append(' ').append(getCause().getMessage());
                }
            }
            return text.toString();
        }

        public String getPlatformMessage() {
            return platformMessage;
        }

        public Integer getPlatformSourceIndex() {
            return platformSourceIndex;
        }

        private static RestClientResponseException response(Throwable cause) {
            Throwable current = cause;
            while (current != null) {
                if (current instanceof RestClientResponseException response) {
                    return response;
                }
                current = current.getCause();
            }
            return null;
        }

        private static JsonNode body(RestClientResponseException response) {
            String raw = response.getResponseBodyAsString();
            if (!StringUtils.hasText(raw)) {
                return null;
            }
            try {
                return BODY_READER.readTree(raw);
            } catch (Exception notJson) {
                return null;
            }
        }

        private static String text(JsonNode node) {
            return node != null && node.isTextual() && StringUtils.hasText(node.asText()) ? node.asText() : null;
        }

        private static String firstText(String first, String second) {
            return first != null ? first : second;
        }

        private static boolean containsSourceClassificationMissing(Throwable cause) {
            RestClientResponseException response = response(cause);
            if (response == null) {
                return false;
            }
            String body = response.getResponseBodyAsString();
            return (
                StringUtils.hasText(body) &&
                (
                    body.contains(SOURCE_CLASSIFICATION_MISSING) ||
                    body.contains(LEGACY_SOURCE_CLASSIFICATION_MISSING_DETAIL)
                )
            );
        }
    }
}
