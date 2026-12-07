package com.yuzhi.dts.platform.service.mdm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tech.jhipster.web.rest.errors.ProblemDetailWithCause.ProblemDetailWithCauseBuilder;

@Component
public class ProjectArchiveMdmClient {

    private static final String INTERNAL_PATH = "/api/internal/mdm/v2/object-definitions/project-archive";
    private static final String BUSINESS_PATH = "/api/internal/mdm/v2/business-domains/{domainCode}/objects";
    private static final String UNAVAILABLE = "主数据服务暂不可用，请稍后重试";
    private static final Pattern BUSINESS_ERROR = Pattern.compile("MDM_(BUSINESS|RECORD|OBJECT|DOMAIN)_[A-Z_]{1,48}");
    private static final Map<String, BusinessError> BUSINESS_ERRORS = Map.of(
        "PARAM_INVALID", new BusinessError(HttpStatus.BAD_REQUEST, "项目档案对象请求参数无效"),
        "DUPLICATE_KEY", new BusinessError(HttpStatus.CONFLICT, "对象定义已被修改，请刷新后重试"),
        "MDM_OBJECT_INVALID_DEFINITION", new BusinessError(HttpStatus.BAD_REQUEST, "请检查对象定义、字段约束和关联设置"),
        "MDM_OBJECT_VERSION_NOT_FOUND", new BusinessError(HttpStatus.NOT_FOUND, "项目档案对象版本不存在"),
        "MDM_OBJECT_VERSION_CONFLICT", new BusinessError(HttpStatus.CONFLICT, "版本已更新，请刷新。若发布版本已变更，可基于当前发布版本新建草稿"),
        "MDM_OBJECT_INVALID_STATE", new BusinessError(HttpStatus.CONFLICT, "当前版本状态无法执行该操作"),
        "MDM_OBJECT_INCOMPATIBLE_DEFINITION", new BusinessError(HttpStatus.CONFLICT, "对象定义与当前发布版本不兼容"),
        "MDM_OBJECT_AUTHOR_REQUIRED", new BusinessError(HttpStatus.FORBIDDEN, "只有版本维护人可以执行该操作"),
        "MDM_OBJECT_SELF_REVIEW", new BusinessError(HttpStatus.FORBIDDEN, "版本维护人不能审批自己的变更")
    );

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final URI baseUrl;
    private final String token;

    @Autowired
    public ProjectArchiveMdmClient(
        RestClient.Builder restClientBuilder,
        ObjectMapper objectMapper,
        @Value("${dts.mdm.project-base-url:}") String baseUrl,
        @Value("${dts.mdm.project-service-token:}") String token
    ) {
        this(boundedClient(restClientBuilder), objectMapper, baseUrl, token);
    }

    ProjectArchiveMdmClient(RestClient restClient, ObjectMapper objectMapper, String baseUrl, String token) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.baseUrl = parseBaseUrl(baseUrl);
        this.token = token.strip();
    }

    public ObjectNode call(HttpMethod method, String path, Scope scope, Object body) {
        return (ObjectNode) exchange(method, URI.create(INTERNAL_PATH + path), scope, body, false);
    }

    public JsonNode callBusiness(HttpMethod method, String domainCode, String path, Scope scope, Object body) {
        return callBusiness(method, domainCode, path, scope, body, Map.of());
    }

    public JsonNode callBusiness(HttpMethod method, String domainCode, String path, Scope scope, Object body, Map<String, ?> query) {
        var uri = UriComponentsBuilder.fromPath(BUSINESS_PATH + path);
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("domainCode", domainCode);
        query.forEach((name, value) -> {
            uri.queryParam(name, "{" + name + "}");
            variables.put(name, value);
        });
        return exchange(method, uri.encode().buildAndExpand(variables).toUri(), scope, body, true);
    }

    private JsonNode exchange(HttpMethod method, URI path, Scope scope, Object body, boolean business) {
        if (baseUrl == null || token.isBlank()) {
            throw unavailable(null);
        }
        var request = restClient.method(method)
            .uri(baseUrl.resolve(path))
            .accept(MediaType.APPLICATION_JSON)
            .header("X-DTS-Service", "dts-platform")
            .header("X-DTS-Service-Token", token)
            .header("X-DTS-MDM-Actor", scope.actorId())
            .header("X-DTS-MDM-Access", scope.capabilities())
            .header("X-DTS-MDM-Domain-Id", scope.domainId().toString());
        if (business) {
            request.header("X-DTS-MDM-Max-Data-Level", scope.maxDataLevel());
            request.header("X-DTS-MDM-Institute-Wide", Boolean.toString(scope.instituteWide()));
            if (scope.department() != null) request.header("X-DTS-MDM-Department", scope.department());
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).body(body);
        }
        try {
            var response = request.retrieve().toEntity(JsonNode.class);
            JsonNode envelope = response.getBody();
            JsonNode payload = envelope == null ? null : envelope.get("data");
            if (response.getStatusCode().is2xxSuccessful() && envelope != null && envelope.path("status").asInt() == 200
                && payload != null && (payload.isObject() || (business && payload.isArray()))) {
                return payload;
            }
            throw unavailable(null);
        } catch (RestClientResponseException ex) {
            throw translateError(ex, business);
        } catch (RestClientException ex) {
            throw unavailable(ex);
        }
    }

    private ErrorResponseException translateError(RestClientResponseException failure, boolean business) {
        if (!failure.getStatusCode().is4xxClientError()) {
            return unavailable(failure);
        }
        try {
            JsonNode body = objectMapper.readTree(failure.getResponseBodyAsByteArray());
            String code = body == null ? "" : body.path("code").asText("");
            BusinessError known = BUSINESS_ERRORS.get(code);
            if (known != null && known.status().value() == failure.getStatusCode().value()) {
                return problem(known.status(), code, known.detail(), failure);
            }
            if (business && BUSINESS_ERROR.matcher(code).matches()) {
                HttpStatus status = HttpStatus.resolve(failure.getStatusCode().value());
                if (status == HttpStatus.BAD_REQUEST && "MDM_RECORD_INVALID_VALUES".equals(code)) {
                    // The record service builds this reason from definition labels and constraints, never field values.
                    String guidance = body.path("message").asText("").strip();
                    if (!guidance.isEmpty() && guidance.length() <= 256 && guidance.chars().noneMatch(Character::isISOControl)) {
                        return problem(status, code, guidance, failure);
                    }
                }
                String detail = switch (status) {
                    case BAD_REQUEST, UNPROCESSABLE_ENTITY -> "主数据输入未通过校验，请检查业务字段和密级";
                    case FORBIDDEN -> "当前账号无权访问这条主数据或执行该操作";
                    case NOT_FOUND -> "主数据对象、记录或版本不存在";
                    case CONFLICT -> "主数据状态或业务标识发生冲突，请刷新后重试";
                    case null, default -> null;
                };
                if (detail != null) return problem(status, code, detail, failure);
            }
        } catch (IOException ignored) {
            // A non-JSON upstream failure still reports the original HTTP error as the cause.
        }
        return unavailable(failure);
    }

    private static RestClient boundedClient(RestClient.Builder builder) {
        HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        var factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(5));
        return builder.requestFactory(factory).build();
    }

    private static URI parseBaseUrl(String configuredUrl) {
        try {
            URI url = URI.create(configuredUrl.strip());
            if (("http".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme())) && url.getHost() != null
                && url.getUserInfo() == null && url.getRawQuery() == null && url.getRawFragment() == null
                && (url.getRawPath().isEmpty() || "/".equals(url.getRawPath()))) {
                return url;
            }
        } catch (IllegalArgumentException ignored) {
            // Keep platform startup independent of the MDM service.
        }
        return null;
    }

    private static ErrorResponseException unavailable(Throwable cause) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "MDM_PROJECT_SERVICE_UNAVAILABLE", UNAVAILABLE, cause);
    }

    private static ErrorResponseException problem(HttpStatus status, String code, String detail, Throwable cause) {
        return new ErrorResponseException(
            status,
            ProblemDetailWithCauseBuilder.instance().withStatus(status.value()).withDetail(detail).withProperty("code", code).build(),
            cause
        );
    }

    private record BusinessError(HttpStatus status, String detail) {}

    public record Scope(UUID domainId, String actorId, String capabilities, String maxDataLevel, String department, boolean instituteWide) {}
}
