package com.yuzhi.dts.admin.service.infra;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.PlatformIntegrationProperties;
import java.net.URI;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

/**
 * Internal proxy client from {@code dts-admin} to {@code dts-platform} {@code /api/internal/compute/**}.
 */
@Component
public class PlatformComputeClient {

    private static final Logger log = LoggerFactory.getLogger(PlatformComputeClient.class);
    static final String SERVICE_HEADER = "X-DTS-Service";
    static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";

    private final RestTemplate restTemplate;
    private final PlatformIntegrationProperties properties;
    private final ObjectMapper objectMapper;

    public PlatformComputeClient(
        RestTemplateBuilder builder,
        PlatformIntegrationProperties properties,
        ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.restTemplate = builder.setConnectTimeout(Duration.ofSeconds(5)).setReadTimeout(Duration.ofSeconds(30)).build();
    }

    public record ProxyResult(int httpStatus, JsonNode body, String errorMessage) {
        public boolean isSuccess() {
            return httpStatus >= 200 && httpStatus < 300;
        }
    }

    public ProxyResult exchange(HttpMethod method, String relativePath, Object requestBody) {
        if (!properties.isEnabled()) {
            return new ProxyResult(503, null, "平台集成未启用");
        }
        URI uri = buildInternalUri(relativePath);
        HttpHeaders headers = buildHeaders();
        HttpEntity<Object> entity = new HttpEntity<>(requestBody, headers);
        try {
            ResponseEntity<String> resp = restTemplate.exchange(uri, method, entity, String.class);
            JsonNode parsed = parseJsonSafe(resp.getBody());
            return new ProxyResult(resp.getStatusCode().value(), parsed, null);
        } catch (HttpStatusCodeException ex) {
            HttpStatusCode status = ex.getStatusCode();
            JsonNode parsed = parseJsonSafe(ex.getResponseBodyAsString());
            String message = parsed != null && parsed.hasNonNull("message")
                ? parsed.path("message").asText()
                : ("平台服务返回 HTTP " + status.value());
            log.warn("Platform compute call {} {} failed: status={} message={}", method, uri.getPath(), status.value(), message);
            return new ProxyResult(status.value(), parsed, message);
        } catch (Exception ex) {
            log.warn("Platform compute call {} {} error: {}", method, uri.getPath(), ex.getMessage());
            return new ProxyResult(502, null, "调用平台计算节点服务失败: " + ex.getMessage());
        }
    }

    private URI buildInternalUri(String relativePath) {
        String base = properties.getBaseUrl();
        if (!StringUtils.hasText(base)) {
            base = "http://dts-platform:8081";
        }
        String normalizedBase = base.replaceAll("/+$", "");
        String apiPath = properties.getApiPath();
        if (!StringUtils.hasText(apiPath)) {
            apiPath = "/api";
        }
        if (!apiPath.startsWith("/")) {
            apiPath = "/" + apiPath;
        }
        apiPath = apiPath.replaceAll("/+$", "");
        String suffix = relativePath == null ? "" : (relativePath.startsWith("/") ? relativePath : "/" + relativePath);
        return URI.create(normalizedBase + apiPath + "/internal/compute" + suffix);
    }

    private HttpHeaders buildHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (StringUtils.hasText(properties.getServiceName())) {
            headers.set(SERVICE_HEADER, properties.getServiceName().trim());
        } else {
            headers.set(SERVICE_HEADER, "dts-admin");
        }
        if (StringUtils.hasText(properties.getServiceToken())) {
            headers.set(SERVICE_TOKEN_HEADER, properties.getServiceToken().trim());
        }
        return headers;
    }

    private JsonNode parseJsonSafe(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ignored) {
            return null;
        }
    }
}
