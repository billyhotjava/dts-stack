package com.yuzhi.dts.admin.service.infra;

import com.yuzhi.dts.admin.config.IngestionIntegrationProperties;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import com.yuzhi.dts.admin.security.AuthoritiesConstants;
import com.yuzhi.dts.admin.security.SecurityUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

@Component
public class IngestionInfraClient {

    private final String serviceToken;
    private static final String SERVICE_HEADER = "X-DTS-Service";
    private static final ParameterizedTypeReference<IngestionApiResponse<Map<String, Object>>> MAP_RESPONSE_TYPE =
        new ParameterizedTypeReference<>() {};

    private final RestTemplate restTemplate;
    private final IngestionIntegrationProperties properties;

    public IngestionInfraClient(RestTemplateBuilder builder, IngestionIntegrationProperties properties,
                                @Value("${DTS_ADMIN_TO_INGESTION_TOKEN:}") String serviceToken) {
        this.serviceToken = serviceToken;
        this.properties = properties;
        this.restTemplate = builder.setConnectTimeout(Duration.ofSeconds(5)).setReadTimeout(Duration.ofSeconds(10)).build();
    }

    public Map<String, Object> getServiceSettings(String service) {
        return fetchServiceSettings(service, null);
    }

    public Map<String, Object> updateServiceSettings(String service, Map<String, Object> settings) {
        return fetchServiceSettings(service, settings);
    }

    public Map<String, Object> testServiceSettings(String service, Map<String, Object> settings) {
        return request(service, "/test", HttpMethod.POST, settings);
    }

    private URI buildInfraUri(String suffix) {
        String base = properties.getBaseUrl();
        if (!StringUtils.hasText(base)) {
            base = "http://dts-ingestion:8083";
        }
        String normalizedBase = base.replaceAll("/+$", "");
        String path = properties.getInfraApiPath();
        if (!StringUtils.hasText(path)) {
            path = "/api/infra";
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        String tail = suffix == null ? "" : suffix;
        return URI.create(normalizedBase + path + tail);
    }

    private Map<String, Object> fetchServiceSettings(String service, Map<String, Object> settings) {
        return request(service, "", settings == null ? HttpMethod.GET : HttpMethod.POST, settings);
    }

    private Map<String, Object> request(String service, String suffix, HttpMethod method, Map<String, Object> settings) {
        if (!properties.isEnabled() || !StringUtils.hasText(serviceToken)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "尚未配置接入服务连接");
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || authentication.getAuthorities().stream()
                .noneMatch(role -> AuthoritiesConstants.SYS_ADMIN.equals(role.getAuthority()))) {
            throw new AccessDeniedException("需要系统管理员权限");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(SERVICE_HEADER, properties.getServiceName());
        headers.set("X-DTS-Service-Token", serviceToken);
        headers.set("X-DTS-User", SecurityUtils.getCurrentUserLogin().orElseThrow(() -> new AccessDeniedException("缺少登录身份")));
        headers.set("X-DTS-Roles", AuthoritiesConstants.SYS_ADMIN);
        if (!java.util.Set.of("platform", "addax", "airflow", "openmetadata", "dbt").contains(service)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "暂不支持该服务");
        }
        URI uri = buildInfraUri("/settings/" + service + suffix);
        var response = restTemplate.exchange(uri, method, new HttpEntity<>(settings, headers), MAP_RESPONSE_TYPE).getBody();
        if (response == null || response.getStatus() != 200 || response.getData() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                response == null ? "接入服务未返回配置结果" : response.getMessage());
        }
        return response.getData();
    }

    static class IngestionApiResponse<T> {
        private int status;
        private String message;
        private String code;
        private T data;

        public int getStatus() {
            return status;
        }

        public void setStatus(int status) {
            this.status = status;
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }

        public T getData() {
            return data;
        }

        public void setData(T data) {
            this.data = data;
        }
    }
}
