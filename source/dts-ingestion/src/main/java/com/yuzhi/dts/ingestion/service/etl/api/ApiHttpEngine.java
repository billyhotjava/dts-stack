package com.yuzhi.dts.ingestion.service.etl.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.domain.IngestionExecution;
import com.yuzhi.dts.ingestion.service.etl.connector.ExecutionPlan;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.client5.http.ssl.SSLConnectionSocketFactoryBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.util.unit.DataSize;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class ApiHttpEngine {

    private static final Logger LOG = LoggerFactory.getLogger(ApiHttpEngine.class);
    private static final String PINNED_PRIVATE_ORIGIN = "pinnedPrivateOrigin";
    // Tailscale infrastructure (including Quad100) and the EC2 IPv6 metadata endpoint.
    private static final List<IpAddressMatcher> RESERVED_INTERNAL_TARGETS = List.of(
        "100.100.0.0/24", "100.100.100.0/24", "100.115.92.0/23", "100.101.102.103",
        "fd7a:115c:a1e0::53", "fd00:ec2::254"
    ).stream().map(IpAddressMatcher::new).toList();

    private static final Duration DEFAULT_JWT_TOKEN_TTL = Duration.ofMinutes(30);
    private static final Duration JWT_REFRESH_SKEW = Duration.ofSeconds(60);
    private static final long MAX_TOKEN_TTL_SECONDS = Duration.ofHours(24).toSeconds();
    private static final long EPOCH_SECONDS_THRESHOLD = 1_000_000_000L;
    private static final long EPOCH_MILLIS_THRESHOLD = 1_000_000_000_000L;
    static final int MAX_DIAGNOSTIC_MESSAGE_LENGTH = 512;
    private static final List<String> DIAGNOSTIC_MESSAGE_FIELDS = List.of(
        "message",
        "msg",
        "errorMessage",
        "errMsg",
        "error_description"
    );
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Pattern SECRET_QUERY_VALUE = Pattern.compile("\\{\\{(?:secrets|secretRefs)\\.([A-Za-z0-9_.-]+)}}");
    private static final Pattern ENCODED_QUERY_VALUE = Pattern.compile("(?:[A-Za-z0-9._~-]|%[0-9A-Fa-f]{2})+");
    private static final Pattern OPM_SIGNATURE = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern DECIMAL_BUSINESS_CODE = Pattern.compile("[0-9]{1,12}");
    private static final Pattern TOKEN_EXPIRED_MESSAGE = Pattern.compile(
        "(?i)(?:token|令牌).{0,16}(?:失效|过期|无效|已超时|重新获取|expired|invalid|revoked|unauthorized)"
            + "|(?:invalid|expired|revoked).{0,16}(?:access[_-]?token|token)"
    );
    private static final Pattern TOKEN_EXPIRED_CODE = Pattern.compile(
        "(?i)^(?:401|TOKEN[_-]?(?:EXPIRED|INVALID)|(?:INVALID|EXPIRED)[_-]?TOKEN)$"
    );
    private static final List<String> SUPPORTED_AUTH_PROVIDERS = List.of(
        "none",
        "apiKey",
        "bearerToken",
        "basic",
        "oauth2ClientCredentials",
        "jwtLogin"
    );

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    @FunctionalInterface
    interface HostAddressResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    record ResolvedTarget(String host, InetAddress[] addresses) {
        ResolvedTarget {
            if (!StringUtils.hasText(host) || addresses == null || addresses.length == 0) {
                throw new IllegalArgumentException("Resolved target requires a host and addresses");
            }
            addresses = addresses.clone();
        }

        @Override
        public InetAddress[] addresses() {
            return addresses.clone();
        }
    }

    static final class PinnedDnsResolver implements DnsResolver {

        private final ResolvedTarget target;

        PinnedDnsResolver(ResolvedTarget target) {
            this.target = target;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            if (!target.host().equalsIgnoreCase(host)) {
                throw new UnknownHostException("Unvalidated host: " + host);
            }
            return target.addresses();
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            resolve(host);
            return target.host();
        }
    }

    private record PinnedHttpResponse(
        int statusCode,
        Map<String, List<String>> headers,
        byte[] body,
        CachedToken jwt,
        List<String> sentHeaderNames,
        String reqContentType,
        int requestBodyBytes,
        boolean hasOpmSig,
        String sigSource,
        String reqBodySha8,
        String authProvider,
        String tokenSource
    ) {

        PinnedHttpResponse(int statusCode, Map<String, List<String>> headers, byte[] body) {
            this(statusCode, headers, body, null, List.of(), "-", 0, false, "none", "-", "none", "NONE");
        }

        PinnedHttpResponse(int statusCode, Map<String, List<String>> headers, byte[] body, CachedToken jwt) {
            this(statusCode, headers, body, jwt, List.of(), "-", 0, false, "none", "-", "none", "NONE");
        }

        Optional<String> firstHeader(String name) {
            if (!StringUtils.hasText(name)) {
                return Optional.empty();
            }
            return headers.entrySet().stream()
                .filter(entry -> name.equalsIgnoreCase(entry.getKey()))
                .flatMap(entry -> entry.getValue().stream())
                .findFirst();
        }
    }

    public record ApiHttpResult(
        String resourceId,
        URI uri,
        int statusCode,
        Map<String, List<String>> headers,
        byte[] body,
        int attempts,
        int pageNo,
        List<JsonNode> records,
        String cursorValue,
        Long declaredTotal
    ) {
        public ApiHttpResult(
            String resourceId, URI uri, int statusCode, Map<String, List<String>> headers, byte[] body,
            int attempts, int pageNo, List<JsonNode> records, String cursorValue
        ) {
            this(resourceId, uri, statusCode, headers, body, attempts, pageNo, records, cursorValue, null);
        }

        public String bodyText() {
            return new String(body == null ? new byte[0] : body, StandardCharsets.UTF_8);
        }
    }

    private final Sleeper sleeper;
    private final ConcurrentMap<String, RateGate> rateGates = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Semaphore> concurrencyGates = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, CachedToken> jwtTokenCache = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, CachedToken> oauth2TokenCache = new ConcurrentHashMap<>();
    private final CursorTracker cursorTracker = new CursorTracker();
    private final ApiProperties apiProperties;
    private final HostAddressResolver hostAddressResolver;
    private final boolean allowNonGlobalTargetsForTests;

    public ApiHttpEngine() {
        this(defaultSleeper(), new ApiProperties());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ApiHttpEngine(ApiProperties apiProperties) {
        this(defaultSleeper(), apiProperties);
    }

    ApiHttpEngine(Sleeper sleeper) {
        this(sleeper, new ApiProperties());
    }

    ApiHttpEngine(Sleeper sleeper, ApiProperties apiProperties) {
        this(sleeper, apiProperties, InetAddress::getAllByName, false);
    }

    ApiHttpEngine(
        Sleeper sleeper,
        ApiProperties apiProperties,
        HostAddressResolver hostAddressResolver,
        boolean allowNonGlobalTargetsForTests
    ) {
        this.sleeper = sleeper == null ? duration -> {} : sleeper;
        this.apiProperties = apiProperties == null ? new ApiProperties() : apiProperties;
        this.hostAddressResolver = hostAddressResolver == null ? InetAddress::getAllByName : hostAddressResolver;
        this.allowNonGlobalTargetsForTests = allowNonGlobalTargetsForTests;
    }

    public static List<String> supportedAuthProviders() {
        return SUPPORTED_AUTH_PROVIDERS;
    }

    private static Sleeper defaultSleeper() {
        return duration -> {
            if (!duration.isNegative() && !duration.isZero()) {
                Thread.sleep(duration.toMillis());
            }
        };
    }

    public List<ApiHttpResult> execute(ExecutionPlan plan) {
        return execute(plan, null);
    }

    public List<ApiHttpResult> execute(ExecutionPlan plan, IngestionExecution execution) {
        return execute(plan, execution, Map.of());
    }

    public List<ApiHttpResult> execute(ExecutionPlan plan, IngestionExecution execution, Map<String, String> checkpoints) {
        List<ApiHttpResult> results = new ArrayList<>();
        execute(plan, execution, checkpoints, results::add);
        return List.copyOf(results);
    }

    /** Production consumers finish each page before the next response is fetched. */
    public void execute(ExecutionPlan plan, IngestionExecution execution, Map<String, String> checkpoints,
        Consumer<ApiHttpResult> pageConsumer) {
        execute(plan, execution, checkpoints, pageConsumer, null);
    }

    @FunctionalInterface
    interface SnapshotBody {
        void read(ApiHttpResult page, InputStream body, int maxResponseBytes) throws IOException;
    }

    void execute(ExecutionPlan plan, IngestionExecution execution, Map<String, String> checkpoints,
        Consumer<ApiHttpResult> pageConsumer, SnapshotBody snapshotBody) {
        java.util.Objects.requireNonNull(pageConsumer, "pageConsumer");
        if (plan == null || !"api-http".equalsIgnoreCase(plan.engine())) {
            throw new IllegalArgumentException("API HTTP 执行计划无效");
        }
        Map<String, Object> payload = safeMap(plan.payload());
        Map<String, Object> sourceConfig = safeMap(payload.get("sourceConfig"));
        if (StringUtils.hasText(firstText(payload, "sourceDataSourceId"))) {
            sourceConfig.put("sourceDataSourceId", firstText(payload, "sourceDataSourceId"));
        }
        String baseUrl = text(sourceConfig.get("baseUrl"));
        if (!StringUtils.hasText(baseUrl)) {
            throw new IllegalArgumentException("API baseUrl 不能为空");
        }
        List<Map<String, Object>> resources = extractResources(sourceConfig);
        if (resources.isEmpty()) {
            throw new IllegalArgumentException("API resource 配置不能为空");
        }

        boolean probe = plan.observabilityTags() != null && "true".equals(plan.observabilityTags().get("probe"));
        String dataSourceId = firstText(sourceConfig, "sourceDataSourceId");
        String previousDataSourceId = MDC.get(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY);
        boolean bindDataSourceMdc = StringUtils.hasText(dataSourceId);
        if (bindDataSourceMdc) {
            MDC.put(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY, dataSourceId);
        }
        try {
            for (Map<String, Object> resource : resources) {
                executeResource(baseUrl, sourceConfig, resource, execution, checkpoints, pageConsumer, snapshotBody, probe);
            }
        } finally {
            if (bindDataSourceMdc) {
                if (previousDataSourceId == null) {
                    MDC.remove(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY);
                } else {
                    MDC.put(ApiDiagnosticEventBuffer.DATA_SOURCE_ID_MDC_KEY, previousDataSourceId);
                }
            }
        }
    }

    private void executeResource(
        String baseUrl,
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        IngestionExecution execution,
        Map<String, String> checkpoints,
        Consumer<ApiHttpResult> pageConsumer,
        SnapshotBody snapshotBody,
        boolean firstPageOnly
    ) {
        Map<String, Object> requestPolicy = mergedPolicy(sourceConfig, resource, "requestPolicy");
        Map<String, Object> retryPolicy = mergedPolicy(sourceConfig, resource, "retryPolicy");
        Map<String, Object> rateLimit = mergedPolicy(sourceConfig, resource, "rateLimit");
        Map<String, Object> tlsPolicy = mergedPolicy(sourceConfig, resource, "tls");
        Map<String, Object> pagination = safeMap(resource.get("pagination"));
        Map<String, Object> cursor = safeMap(resource.get("cursor"));
        String resourceId = firstText(resource, "resourceId", "id", "name");
        if (!StringUtils.hasText(resourceId)) {
            resourceId = normalizeResourceId(firstText(resource, "path"));
        }
        String checkpointValue = checkpoints == null ? null : checkpoints.get(resourceId);
        Map<String, Object> query = initialQuery(sourceConfig, resource, pagination, cursor, execution, checkpointValue);
        URI uri = buildUri(baseUrl, firstText(resource, "path"), query);
        String method = Optional.ofNullable(firstText(resource, "method")).orElse("GET").trim().toUpperCase(Locale.ROOT);
        int maxPages = Math.min(positiveInt(pagination.get("maxPages"), apiProperties.getMaxPages()), apiProperties.getMaxPages());
        int pageNo = 1;
        int consecutiveEmptyPages = 0;
        boolean explicitNextDriven = false;
        while (pageNo <= maxPages) {
            if (Thread.currentThread().isInterrupted())
                throw new ApiHttpException("API_RUNTIME_CANCELLED", "API 采集已请求停止", null, 0);
            ApiHttpResult result = executePage(
                uri,
                method,
                resourceId,
                sourceConfig,
                resource,
                requestPolicy,
                tlsPolicy,
                retryPolicy,
                rateLimit,
                cursor,
                pageNo,
                snapshotBody,
                firstPageOnly
            );
            if (snapshotBody != null) return; // The one-page snapshot has already been staged.
            if (firstPageOnly) {
                pageConsumer.accept(result);
                return;
            }
            consecutiveEmptyPages = result.records().isEmpty() ? consecutiveEmptyPages + 1 : 0;
            NextPage nextPage = nextPage(
                baseUrl,
                sourceConfig,
                resource,
                pagination,
                cursor,
                execution,
                checkpointValue,
                result,
                pageNo,
                consecutiveEmptyPages,
                explicitNextDriven,
                requestPolicy
            );
            pageConsumer.accept(result);
            if (nextPage == null) {
                break;
            }
            explicitNextDriven = nextPage.explicitNextDriven();
            uri = nextPage.uri();
            pageNo++;
        }
        if (pageNo > maxPages) {
            throw new ApiHttpException("API_RUNTIME_PAGINATION", "API 翻页超过最大页数: " + maxPages, null, 1);
        }
    }

    private ApiHttpResult executePage(
        URI uri,
        String method,
        String resourceId,
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        Map<String, Object> requestPolicy,
        Map<String, Object> tlsPolicy,
        Map<String, Object> retryPolicy,
        Map<String, Object> rateLimit,
        Map<String, Object> cursor,
        int pageNo,
        SnapshotBody snapshotBody,
        boolean probe
    ) {
        boolean retryAllowed = ApiRequestReplayPolicy.retryAllowed(resource, sourceConfig);
        int maxRetries = retryAllowed
            ? nonNegativeInt(retryPolicy.get("maxRetries"), apiProperties.getRetry().getMaxRetries())
            : 0;
        int attempts = 0;
        int retries = 0;
        int redirects = 0;
        boolean jwtTokenRefreshedAfterAuthFailure = false;
        URI requestUri = uri;
        validateUri(requestUri, requestPolicy);
        while (true) {
            attempts++;
            long attemptStartNanos = System.nanoTime();
            String safeEndpoint = ApiDiagnosticLogSupport.safeEndpoint(requestUri);
            String queryKeys = ApiDiagnosticLogSupport.safeQueryKeys(requestUri);
            AtomicReference<AuthenticatedRequest> lastPrepared = new AtomicReference<>();
            try {
                Semaphore semaphore = concurrencyGate(resourceId, rateLimit);
                Integer retryStatus = null;
                Optional<String> retryAfter = Optional.empty();
                semaphore.acquire();
                try {
                    applyRateLimit(resourceId, rateLimit);
                    PinnedHttpResponse response;
                    try {
                        response = executePinned(
                            requestUri,
                            method,
                            sourceConfig,
                            resource,
                            requestPolicy,
                            tlsPolicy,
                            positiveBytes(requestPolicy.get("maxResponseBytes"), apiProperties.maxResponseBytesAsInt()),
                            attempts, resourceId, pageNo, snapshotBody, lastPrepared
                        );
                    } catch (ApiHttpException ex) {
                        if (ex.isRetryableTokenFailure() && isJwtLogin(sourceConfig) && !jwtTokenRefreshedAfterAuthFailure) {
                            LOG.warn(
                                "event=api_jwt_token_refresh_retry resource={} page={} attempt={} method={} endpoint={} trigger_status={} elapsed_ms={} reason=streaming_token_expired",
                                resourceId,
                                pageNo,
                                attempts,
                                method,
                                safeEndpoint,
                                ex.getStatusCode(),
                                elapsedMillis(attemptStartNanos)
                            );
                            jwtTokenRefreshedAfterAuthFailure = true;
                            continue;
                        }
                        throw ex;
                    }
                    long elapsedMs = elapsedMillis(attemptStartNanos);
                    byte[] body = response.body();
                    int status = response.statusCode();
                    String serverHeader = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Server");
                    String viaHeader = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Via");
                    String contentType = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Content-Type");
                    String contentEncoding = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Content-Encoding");
                    String contentLength = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Content-Length");
                    String traceId = ApiDiagnosticLogSupport.extractTraceId(response.headers());
                    String respDate = ApiDiagnosticLogSupport.extractHttpDate(response.headers());
                    int respBytes = body == null ? 0 : body.length;
                    if (isRedirect(status)) {
                        String location = response.firstHeader("Location").orElse(null);
                        boolean followRedirects = bool(requestPolicy.get("followRedirects"), false);
                        LOG.warn(
                            "event=api_http_call_redirect resource={} page={} attempt={} method={} endpoint={} query_keys={} status={} elapsed_ms={} follow_redirects={} location_target={} server={} via={} content_encoding={} content_length={} trace_id={}",
                            resourceId,
                            pageNo,
                            attempts,
                            method,
                            safeEndpoint,
                            queryKeys,
                            status,
                            elapsedMs,
                            followRedirects,
                            ApiDiagnosticLogSupport.safeLocation(requestUri, location),
                            serverHeader,
                            viaHeader,
                            contentEncoding,
                            contentLength,
                            traceId
                        );
                        if (!followRedirects) {
                            throw new ApiHttpException("API_RUNTIME_REDIRECT", "API 重定向默认关闭", status, attempts);
                        }
                        int maxRedirects = Math.min(10, positiveInt(requestPolicy.get("maxRedirects"), 5));
                        if (redirects >= maxRedirects) {
                            throw new ApiHttpException("API_RUNTIME_REDIRECT", "API 重定向超过最大跳数", status, attempts);
                        }
                        if (!StringUtils.hasText(location)) {
                            throw new ApiHttpException("API_RUNTIME_REDIRECT", "API 重定向缺少 Location", status, attempts);
                        }
                        URI redirected = requestUri.resolve(location);
                        requestUri = guardRelatedUri(
                            requestUri.toString(),
                            redirected,
                            requestPolicy,
                            "API 重定向 URL 不允许跨源: "
                        );
                        redirects++;
                        continue;
                    }
                    if (status >= 200 && status < 300) {
                        if (snapshotBody != null) {
                            LOG.info(
                                "event=api_http_call_ok resource={} page={} attempt={} method={} endpoint={} query_keys={} auth={} auth_source={} sent_headers={} req_content_type={} req_body_bytes={} has_opm_sig={} sig_source={} req_body_sha8={} status={} elapsed_ms={} mode=snapshot_stream server={} via={} content_type={} content_encoding={} content_length={} trace_id={}",
                                resourceId,
                                pageNo,
                                attempts,
                                method,
                                safeEndpoint,
                                queryKeys,
                                response.authProvider(),
                                response.tokenSource(),
                                ApiDiagnosticLogSupport.safeHeaderNames(response.sentHeaderNames()),
                                response.reqContentType(),
                                response.requestBodyBytes(),
                                response.hasOpmSig(),
                                response.sigSource(),
                                response.reqBodySha8(),
                                status,
                                elapsedMs,
                                serverHeader,
                                viaHeader,
                                contentType,
                                contentEncoding,
                                contentLength,
                                traceId
                            );
                            return new ApiHttpResult(resourceId, requestUri, status, response.headers(), null, attempts, pageNo, List.of(), null);
                        }
                        CheckedResponse checked;
                        try {
                            checked = checkResponse(body, sourceConfig, resource, status, attempts, contentType, probe);
                        } catch (ApiHttpException ex) {
                            LOG.warn(
                                "event=api_http_call_validation_failed resource={} page={} attempt={} method={} endpoint={} query_keys={} auth={} auth_source={} sent_headers={} req_content_type={} req_body_bytes={} has_opm_sig={} sig_source={} req_body_sha8={} status={} elapsed_ms={} resp_bytes={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={} resp_date=\"{}\" error_code={} retryable_auth_failure={} message={}",
                                resourceId,
                                pageNo,
                                attempts,
                                method,
                                safeEndpoint,
                                queryKeys,
                                response.authProvider(),
                                response.tokenSource(),
                                ApiDiagnosticLogSupport.safeHeaderNames(response.sentHeaderNames()),
                                response.reqContentType(),
                                response.requestBodyBytes(),
                                response.hasOpmSig(),
                                response.sigSource(),
                                response.reqBodySha8(),
                                status,
                                elapsedMs,
                                respBytes,
                                serverHeader,
                                viaHeader,
                                contentType,
                                contentEncoding,
                                contentLength,
                                traceId,
                                respDate,
                                ex.getCode(),
                                ex.isRetryableTokenFailure(),
                                ex.getMessage()
                            );
                            if (ex.isRetryableTokenFailure()) {
                                if (response.jwt() != null) {
                                    invalidateJwtToken(sourceConfig, response.jwt());
                                }
                                if (isJwtLogin(sourceConfig) && !jwtTokenRefreshedAfterAuthFailure) {
                                    LOG.warn(
                                        "event=api_jwt_token_refresh_retry resource={} page={} attempt={} method={} endpoint={} trigger_status={} elapsed_ms={} reason=http200_token_expired",
                                        resourceId,
                                        pageNo,
                                        attempts,
                                        method,
                                        safeEndpoint,
                                        status,
                                        elapsedMs
                                    );
                                    jwtTokenRefreshedAfterAuthFailure = true;
                                    continue;
                                }
                            }
                            throw ex;
                        }
                        List<JsonNode> records = checked.records();
                        LOG.info(
                            "event=api_http_call_ok resource={} page={} attempt={} method={} endpoint={} query_keys={} auth={} auth_source={} sent_headers={} req_content_type={} req_body_bytes={} has_opm_sig={} sig_source={} req_body_sha8={} status={} elapsed_ms={} resp_bytes={} records={} declared_total={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={}",
                            resourceId,
                            pageNo,
                            attempts,
                            method,
                            safeEndpoint,
                            queryKeys,
                            response.authProvider(),
                            response.tokenSource(),
                            ApiDiagnosticLogSupport.safeHeaderNames(response.sentHeaderNames()),
                            response.reqContentType(),
                            response.requestBodyBytes(),
                            response.hasOpmSig(),
                            response.sigSource(),
                            response.reqBodySha8(),
                            status,
                            elapsedMs,
                            respBytes,
                            records.size(),
                            checked.declaredTotal(),
                            serverHeader,
                            viaHeader,
                            contentType,
                            contentEncoding,
                            contentLength,
                            traceId
                        );
                        String cursorValue = cursorTracker.advance(records, cursor);
                        return new ApiHttpResult(
                            resourceId,
                            requestUri,
                            status,
                            response.headers(),
                            body,
                            attempts,
                            pageNo,
                            records,
                            cursorValue,
                            checked.declaredTotal()
                        );
                    }
                    boolean willRefreshJwt = status == 401 && isJwtLogin(sourceConfig) && !jwtTokenRefreshedAfterAuthFailure;
                    boolean willRetry = willRefreshJwt || (shouldRetry(status) && retries < maxRetries);
                    LOG.warn(
                        "event=api_http_call_http_error resource={} page={} attempt={} method={} endpoint={} query_keys={} auth={} auth_source={} sent_headers={} req_content_type={} req_body_bytes={} has_opm_sig={} sig_source={} req_body_sha8={} status={} elapsed_ms={} resp_bytes={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={} resp_date=\"{}\" will_retry={} response_summary={}",
                        resourceId,
                        pageNo,
                        attempts,
                        method,
                        safeEndpoint,
                        queryKeys,
                        response.authProvider(),
                        response.tokenSource(),
                        ApiDiagnosticLogSupport.safeHeaderNames(response.sentHeaderNames()),
                        response.reqContentType(),
                        response.requestBodyBytes(),
                        response.hasOpmSig(),
                        response.sigSource(),
                        response.reqBodySha8(),
                        status,
                        elapsedMs,
                        respBytes,
                        serverHeader,
                        viaHeader,
                        contentType,
                        contentEncoding,
                        contentLength,
                        traceId,
                        respDate,
                        willRetry,
                        summarizeRawResponse(body, contentType)
                    );
                    if (willRefreshJwt) {
                        LOG.warn(
                            "event=api_jwt_token_refresh_retry resource={} page={} attempt={} method={} endpoint={} trigger_status={} elapsed_ms={} reason=http401",
                            resourceId,
                            pageNo,
                            attempts,
                            method,
                            safeEndpoint,
                            status,
                            elapsedMs
                        );
                        jwtTokenRefreshedAfterAuthFailure = true;
                        continue;
                    }
                    if (shouldRetry(status) && retries < maxRetries) {
                        retries++;
                        retryStatus = status;
                        retryAfter = response.firstHeader("Retry-After");
                    } else {
                        throw statusException(status, attempts);
                    }
                } finally {
                    semaphore.release();
                }
                if (retryStatus != null) {
                    sleepBeforeRetry(retryStatus, retryAfter, attempts, retryPolicy);
                    continue;
                }
            } catch (ApiHttpException ex) {
                throw ex;
            } catch (IOException ex) {
                boolean willRetry = retries < maxRetries;
                AuthenticatedRequest prepared = lastPrepared.get();
                LOG.warn(
                    "event=api_http_call_io_error resource={} page={} attempt={} method={} endpoint={} query_keys={} auth={} auth_source={} sent_headers={} req_content_type={} req_body_bytes={} has_opm_sig={} sig_source={} req_body_sha8={} elapsed_ms={} error_type={} will_retry={}",
                    resourceId,
                    pageNo,
                    attempts,
                    method,
                    safeEndpoint,
                    queryKeys,
                    prepared == null ? Optional.ofNullable(firstText(normalizedAuth(sourceConfig), "provider")).orElse("none") : prepared.authProvider(),
                    prepared == null ? "NONE" : prepared.tokenSource(),
                    prepared == null ? "[]" : ApiDiagnosticLogSupport.safeHeaderNames(prepared.sentHeaderNames()),
                    prepared == null ? "-" : prepared.reqContentType(),
                    prepared == null ? 0 : prepared.requestBodyBytes(),
                    prepared != null && prepared.hasOpmSig(),
                    prepared == null ? "none" : prepared.sigSource(),
                    prepared == null ? "-" : prepared.reqBodySha8(),
                    elapsedMillis(attemptStartNanos),
                    ApiDiagnosticLogSupport.exceptionTypeSummary(ex),
                    willRetry
                );
                if (willRetry) {
                    retries++;
                    try {
                        sleepBeforeRetry(null, Optional.empty(), attempts, retryPolicy);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new ApiHttpException("API_RUNTIME_NETWORK", "API 调用被中断", null, attempts, interrupted);
                    }
                    continue;
                }
                throw new ApiHttpException("API_RUNTIME_NETWORK", "API 网络调用失败: " + ex.getMessage(), null, attempts, ex);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new ApiHttpException("API_RUNTIME_NETWORK", "API 调用被中断", null, attempts, ex);
            }
        }
    }

    private Map<String, Object> initialQuery(
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        Map<String, Object> pagination,
        Map<String, Object> cursor,
        IngestionExecution execution,
        String checkpointValue
    ) {
        Map<String, Object> query = baseQuery(sourceConfig, resource, cursor, execution, checkpointValue);
        String type = firstText(pagination, "type");
        int pageSize = positiveInt(pagination.get("pageSize"), 0);
        if ("page".equalsIgnoreCase(type)) {
            query.putIfAbsent(Optional.ofNullable(firstText(pagination, "pageParam")).orElse("page"), 1);
            putPageSize(query, pagination, pageSize);
        } else if ("offset".equalsIgnoreCase(type)) {
            query.putIfAbsent(Optional.ofNullable(firstText(pagination, "offsetParam")).orElse("offset"), 0);
            putPageSize(query, pagination, pageSize);
        } else if ("token".equalsIgnoreCase(type)) {
            putPageSize(query, pagination, pageSize);
        }
        query.putAll(authQueryParameters(sourceConfig));
        return query;
    }

    private Map<String, Object> baseQuery(
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        Map<String, Object> cursor,
        IngestionExecution execution,
        String checkpointValue
    ) {
        Map<String, Object> query = new LinkedHashMap<>(safeMap(resource.get("query")));
        if (cursor == null || cursor.isEmpty()) {
            return query;
        }
        String injectInto = firstText(cursor, "injectInto");
        if (StringUtils.hasText(injectInto) && !"query".equalsIgnoreCase(injectInto)) {
            return query;
        }
        String parameterName = cursorStartParameter(cursor);
        if (isBackfillExecution(execution)) {
            if (StringUtils.hasText(parameterName)) {
                query.put(parameterName, execution.getBackfillWindowStart().toString());
            }
            String endParameterName = firstText(cursor, "endParameterName", "parameterEndName", "upperParameterName", "endParam");
            if (StringUtils.hasText(endParameterName)) {
                query.put(endParameterName, execution.getBackfillWindowEnd().toString());
            }
            return query;
        }
        String startValue = cursorTracker.startValue(cursor, checkpointValue);
        if (StringUtils.hasText(parameterName) && StringUtils.hasText(startValue)) {
            query.putIfAbsent(parameterName, startValue);
        }
        return query;
    }

    private String cursorStartParameter(Map<String, Object> cursor) {
        return Optional.ofNullable(firstText(cursor, "startParameterName"))
            .orElse(Optional.ofNullable(firstText(cursor, "parameterName")).orElse(firstText(cursor, "field")));
    }

    private boolean isBackfillExecution(IngestionExecution execution) {
        return execution != null && execution.getBackfillWindowStart() != null && execution.getBackfillWindowEnd() != null;
    }

    private NextPage nextPage(
        String baseUrl,
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        Map<String, Object> pagination,
        Map<String, Object> cursor,
        IngestionExecution execution,
        String checkpointValue,
        ApiHttpResult result,
        int pageNo,
        int consecutiveEmptyPages,
        boolean explicitNextDriven,
        Map<String, Object> requestPolicy
    ) {
        if (pagination == null || pagination.isEmpty()) {
            return null;
        }
        String nextUrlPath = firstText(pagination, "nextUrlPath");
        JsonNode body = null;
        if (StringUtils.hasText(nextUrlPath)) {
            body = parseBody(result.body(), result.attempts());
            String nextUrl = text(JsonPathLite.read(body, nextUrlPath).asText(null));
            if (StringUtils.hasText(nextUrl)) {
                URI nextUri = guardContinuationUri(baseUrl, uriFromNext(baseUrl, nextUrl), requestPolicy);
                return new NextPage(appendQueryParameters(nextUri, authQueryParameters(sourceConfig)), true);
            }
        }
        Optional<URI> linkNext = linkNextUri(result.headers());
        if (linkNext.isPresent()) {
            URI nextUri = guardContinuationUri(baseUrl, linkNext.get(), requestPolicy);
            return new NextPage(appendQueryParameters(nextUri, authQueryParameters(sourceConfig)), true);
        }
        if (explicitNextDriven) {
            return null;
        }

        String type = firstText(pagination, "type");
        if ("token".equalsIgnoreCase(type)) {
            if (body == null) {
                body = parseBody(result.body(), result.attempts());
            }
            String token = text(JsonPathLite.read(body, firstText(pagination, "nextTokenPath")).asText(null));
            if (!StringUtils.hasText(token)) {
                return null;
            }
            Map<String, Object> query = baseQuery(sourceConfig, resource, cursor, execution, checkpointValue);
            String tokenParam = Optional.ofNullable(firstText(pagination, "tokenParam")).orElse("pageToken");
            query.put(tokenParam, token);
            putPageSize(query, pagination, positiveInt(pagination.get("pageSize"), 0));
            query.putAll(authQueryParameters(sourceConfig));
            return new NextPage(buildUri(baseUrl, firstText(resource, "path"), query), false);
        }

        int emptyPageLimit = positiveInt(pagination.get("emptyPageLimit"), 1);
        if (consecutiveEmptyPages >= emptyPageLimit) {
            return null;
        }
        if ("page".equalsIgnoreCase(type)) {
            Map<String, Object> query = baseQuery(sourceConfig, resource, cursor, execution, checkpointValue);
            query.put(Optional.ofNullable(firstText(pagination, "pageParam")).orElse("page"), pageNo + 1);
            putPageSize(query, pagination, positiveInt(pagination.get("pageSize"), 0));
            query.putAll(authQueryParameters(sourceConfig));
            return new NextPage(buildUri(baseUrl, firstText(resource, "path"), query), false);
        }
        if ("offset".equalsIgnoreCase(type)) {
            int pageSize = positiveInt(pagination.get("pageSize"), 100);
            Map<String, Object> query = baseQuery(sourceConfig, resource, cursor, execution, checkpointValue);
            query.put(Optional.ofNullable(firstText(pagination, "offsetParam")).orElse("offset"), pageNo * pageSize);
            putPageSize(query, pagination, pageSize);
            query.putAll(authQueryParameters(sourceConfig));
            return new NextPage(buildUri(baseUrl, firstText(resource, "path"), query), false);
        }
        return null;
    }

    private CheckedResponse checkResponse(
        byte[] body,
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        int status,
        int attempts,
        String contentType,
        boolean probe
    ) {
        if (!resource.containsKey("responsePolicy")) {
            String recordPath = firstText(resource, "recordPath");
            if (!StringUtils.hasText(recordPath)) {
                if (probe) {
                    return new CheckedResponse(List.of(), null);
                }
                return extractRecordsWithoutRecordPath(body, sourceConfig, status, attempts);
            }
            JsonNode root = parseBody(body, attempts);
            if (isJwtLogin(sourceConfig) && isExplicitFailureEnvelope(root) && hasTokenExpiredHint(root)) {
                LOG.warn(
                    "event=api_response_token_expired_detected status={} attempt={} envelope={}",
                    status,
                    attempts,
                    ApiDiagnosticLogSupport.safeEnvelopeSummary(root)
                );
                throw ApiHttpException.tokenExpired(status, attempts);
            }
            return new CheckedResponse(JsonPathLite.readRecords(root, recordPath), null);
        }
        Map<String, Object> policy = safeMap(resource.get("responsePolicy"));
        if (policy.isEmpty()) {
            throw new ApiHttpException("API_RUNTIME_RESPONSE_POLICY", "API 响应校验配置必须是非空对象", status, attempts);
        }

        JsonNode root;
        try {
            root = OBJECT_MAPPER.reader()
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readTree(body);
        } catch (IOException ex) {
            LOG.warn(
                "event=api_response_parse_failed status={} attempt={} reason=invalid_json error_type={} body_summary={}",
                status,
                attempts,
                ApiDiagnosticLogSupport.exceptionTypeSummary(ex),
                ApiDiagnosticLogSupport.nonJsonBodySummary(body, contentType)
            );
            throw new ApiHttpException("API_RUNTIME_RESPONSE_PARSE", "API 响应不是有效的 JSON", status, attempts);
        }
        Long total = validateResponsePolicy(root, policy, status, attempts, hasTokenExpiredHint(root), List.of(), null, null, null, false);
        String recordPath = firstText(resource, "recordPath");
        if (!StringUtils.hasText(recordPath)) {
            if (root.isArray()) {
                return new CheckedResponse(JsonPathLite.readRecords(root, "$"), total);
            }
            throw new ApiHttpException(
                "API_RUNTIME_RESPONSE_PARSE",
                "API 响应为 JSON 对象但未配置记录路径（recordPath），无法提取数据记录；请在资源配置中填写 recordPath（例如 data.datas 或 $.data.items）",
                status,
                attempts
            );
        }
        JsonNode rows = JsonPathLite.read(root, recordPath);
        if (!rows.isArray()) {
            LOG.warn(
                "event=api_response_parse_failed status={} attempt={} reason=record_path_not_array record_path={} actual_type={} envelope={}",
                status,
                attempts,
                recordPath,
                ApiDiagnosticLogSupport.jsonTypeLabel(rows),
                ApiDiagnosticLogSupport.safeEnvelopeSummary(root)
            );
            throw new ApiHttpException("API_RUNTIME_RESPONSE_PARSE", "API 记录字段必须是 JSON 数组", status, attempts);
        }
        return new CheckedResponse(JsonPathLite.readRecords(root, recordPath), total);
    }

    private CheckedResponse extractRecordsWithoutRecordPath(
        byte[] body,
        Map<String, Object> sourceConfig,
        int status,
        int attempts
    ) {
        byte firstNonWhitespace = firstNonWhitespaceByte(body);
        if (firstNonWhitespace != '{' && firstNonWhitespace != '[') {
            return new CheckedResponse(List.of(), null);
        }
        JsonNode root;
        try {
            root = OBJECT_MAPPER.reader()
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readTree(body);
        } catch (IOException ex) {
            return new CheckedResponse(List.of(), null);
        }
        if (root == null || root.isMissingNode() || root.isNull()) {
            return new CheckedResponse(List.of(), null);
        }
        if (root.isArray()) {
            return new CheckedResponse(JsonPathLite.readRecords(root, "$"), null);
        }
        if (root.isObject()) {
            if (isJwtLogin(sourceConfig) && isExplicitFailureEnvelope(root) && hasTokenExpiredHint(root)) {
                throw ApiHttpException.tokenExpired(status, attempts);
            }
            throw new ApiHttpException(
                "API_RUNTIME_RESPONSE_PARSE",
                "API 响应为 JSON 对象但未配置记录路径（recordPath），无法提取数据记录；请在资源配置中填写 recordPath（例如 data.datas 或 $.data.items），若需将根对象作为单条记录入库请填写 $",
                status,
                attempts
            );
        }
        return new CheckedResponse(List.of(), null);
    }

    private static byte firstNonWhitespaceByte(byte[] body) {
        if (body == null) {
            return 0;
        }
        int start = 0;
        if (body.length >= 3 && (body[0] & 0xFF) == 0xEF && (body[1] & 0xFF) == 0xBB && (body[2] & 0xFF) == 0xBF) {
            start = 3;
        }
        for (int i = start; i < body.length; i++) {
            byte b = body[i];
            if (b != ' ' && b != '\t' && b != '\r' && b != '\n') {
                return b;
            }
        }
        return 0;
    }

    static Long validateResponsePolicy(JsonNode root, Map<String, Object> policy, int status, int attempts) {
        return validateResponsePolicy(root, policy, status, attempts, hasTokenExpiredHint(root), List.of(), null, null, null, false);
    }

    static Long validateResponsePolicy(
        JsonNode root,
        Map<String, Object> policy,
        int status,
        int attempts,
        boolean tokenExpiredHint
    ) {
        return validateResponsePolicy(root, policy, status, attempts, tokenExpiredHint, List.of(), null, null, null, false);
    }

    static Long validateResponsePolicy(
        JsonNode root,
        Map<String, Object> policy,
        int status,
        int attempts,
        boolean tokenExpiredHint,
        List<String> extraTopKeys,
        String extraCode,
        String extraMsgField,
        String extraMsgHint,
        boolean extraHasErrorStack
    ) {
        return validateResponsePolicy(
            root,
            policy,
            status,
            attempts,
            tokenExpiredHint,
            extraTopKeys,
            extraCode,
            extraMsgField,
            extraMsgHint,
            List.of(),
            extraHasErrorStack
        );
    }

    static Long validateResponsePolicy(
        JsonNode root,
        Map<String, Object> policy,
        int status,
        int attempts,
        boolean tokenExpiredHint,
        List<String> extraTopKeys,
        String extraCode,
        String extraMsgField,
        String extraMsgHint,
        List<String> extraMsgClues,
        boolean extraHasErrorStack
    ) {
        checkResponseValue(
            root,
            policy,
            "successPath",
            "successValue",
            status,
            attempts,
            tokenExpiredHint,
            extraTopKeys,
            extraCode,
            extraMsgField,
            extraMsgHint,
            extraMsgClues,
            extraHasErrorStack
        );
        checkResponseValue(
            root,
            policy,
            "codePath",
            "successCode",
            status,
            attempts,
            tokenExpiredHint,
            extraTopKeys,
            extraCode,
            extraMsgField,
            extraMsgHint,
            extraMsgClues,
            extraHasErrorStack
        );
        Long total = null;
        String totalPath = java.util.Objects.toString(policy.get("totalPath"), "").trim();
        if (policy.containsKey("totalPath")) {
            JsonNode declared = JsonPathLite.read(root, totalPath);
            if (!declared.isIntegralNumber() || !declared.canConvertToLong() || declared.longValue() < 0) {
                LOG.warn(
                    "event=api_response_parse_failed status={} attempt={} reason=invalid_total total_path={} actual_type={} actual_val={} envelope={}",
                    status,
                    attempts,
                    totalPath,
                    ApiDiagnosticLogSupport.jsonTypeLabel(declared),
                    ApiDiagnosticLogSupport.safeScalarPreview(declared),
                    ApiDiagnosticLogSupport.safeEnvelopeSummary(
                        root,
                        extraTopKeys,
                        extraCode,
                        extraMsgField,
                        extraMsgHint,
                        extraMsgClues,
                        extraHasErrorStack
                    )
                );
                throw new ApiHttpException("API_RUNTIME_RESPONSE_PARSE", "API 声明总数必须是非负整数", status, attempts);
            }
            total = declared.longValue();
        }
        return total;
    }

    private static void checkResponseValue(
        JsonNode root,
        Map<String, Object> policy,
        String pathKey,
        String valueKey,
        int status,
        int attempts,
        boolean tokenExpiredHint,
        List<String> extraTopKeys,
        String extraCode,
        String extraMsgField,
        String extraMsgHint,
        List<String> extraMsgClues,
        boolean extraHasErrorStack
    ) {
        if (!policy.containsKey(pathKey) && !policy.containsKey(valueKey)) {
            return;
        }
        String path = java.util.Objects.toString(policy.get(pathKey), "").trim();
        Object expected = policy.get(valueKey);
        if (!StringUtils.hasText(path) || !(expected instanceof String || expected instanceof Boolean || expected instanceof Number)) {
            throw new ApiHttpException("API_RUNTIME_RESPONSE_POLICY", "API 响应校验字段和期望值必须成对配置", status, attempts);
        }
        JsonNode actual = JsonPathLite.read(root, path);
        boolean matches = expected instanceof Boolean flag
            ? actual.isBoolean() && actual.booleanValue() == flag
            : (actual.isTextual() || actual.isNumber()) && actual.asText().equals(String.valueOf(expected));
        if (!matches) {
            String check = "successPath".equals(pathKey) ? "成功标识" : "业务状态码";
            LOG.warn(
                "event=api_response_validation_failed check={} status={} attempt={} path={} expected_type={} expected_val={} actual_type={} actual_val={} auth_expired_hint={} envelope={}",
                pathKey,
                status,
                attempts,
                path,
                expected.getClass().getSimpleName(),
                expected instanceof Boolean ? expected : ApiDiagnosticLogSupport.sanitizeCodeValue(String.valueOf(expected)),
                ApiDiagnosticLogSupport.jsonTypeLabel(actual),
                ApiDiagnosticLogSupport.safeScalarPreview(actual),
                tokenExpiredHint,
                ApiDiagnosticLogSupport.safeEnvelopeSummary(
                    root,
                    extraTopKeys,
                    extraCode,
                    extraMsgField,
                    extraMsgHint,
                    extraMsgClues,
                    extraHasErrorStack
                )
            );
            if (tokenExpiredHint) {
                throw ApiHttpException.tokenExpired(status, attempts);
            }
            throw new ApiHttpException("API_RUNTIME_BUSINESS_ERROR", businessFailureMessage(root, policy, check), status, attempts);
        }
    }

    private static boolean isExplicitFailureEnvelope(JsonNode root) {
        if (root == null || !root.isObject()) {
            return false;
        }
        JsonNode success = root.path("success");
        return (success.isBoolean() && !success.booleanValue())
            || (success.isTextual() && "false".equalsIgnoreCase(success.textValue()));
    }

    static boolean isDiagnosticMessageField(String fieldName) {
        return fieldName != null && DIAGNOSTIC_MESSAGE_FIELDS.contains(fieldName);
    }

    static boolean isTokenExpiredMessage(String text) {
        return StringUtils.hasText(text)
            && text.length() <= MAX_DIAGNOSTIC_MESSAGE_LENGTH
            && TOKEN_EXPIRED_MESSAGE.matcher(text).find();
    }

    static boolean isTokenExpiredCode(String code) {
        return StringUtils.hasText(code) && code.length() <= 64 && TOKEN_EXPIRED_CODE.matcher(code.trim()).matches();
    }

    static boolean hasTokenExpiredHint(JsonNode root) {
        if (root == null || !root.isObject()) {
            return false;
        }
        for (String field : DIAGNOSTIC_MESSAGE_FIELDS) {
            JsonNode node = root.path(field);
            if (node.isTextual() && isTokenExpiredMessage(node.textValue())) {
                return true;
            }
        }
        for (String codeField : List.of("code", "errorCode")) {
            JsonNode codeNode = root.path(codeField);
            if ((codeNode.isTextual() || codeNode.isIntegralNumber()) && isTokenExpiredCode(codeNode.asText())) {
                return true;
            }
        }
        return false;
    }

    private static String businessFailureMessage(JsonNode root, Map<String, Object> policy, String check) {
        String message = "API 返回业务失败，" + check + "与配置不符";
        if (!isTopLevelField(policy.get("successPath"), "success") || !isTopLevelField(policy.get("codePath"), "code")) {
            return message;
        }
        // Only report bounded status values from this envelope. Other response fields can contain credentials or business data.
        JsonNode success = JsonPathLite.read(root, "success");
        if (success.isBoolean()) {
            message += "，success 为布尔值 " + success.booleanValue();
        } else if (success.isTextual() && ("true".equals(success.textValue()) || "false".equals(success.textValue()))) {
            message += "，success 为字符串 \"" + success.textValue() + "\"";
        }
        JsonNode code = JsonPathLite.read(root, "code");
        if ((code.isTextual() || code.isIntegralNumber()) && DECIMAL_BUSINESS_CODE.matcher(code.asText()).matches()) {
            message += "，code=" + code.asText();
        }
        return message;
    }

    private static boolean isTopLevelField(Object path, String field) {
        String value = java.util.Objects.toString(path, "").trim();
        return field.equals(value) || ("$." + field).equals(value) || ("." + field).equals(value);
    }

    private record CheckedResponse(List<JsonNode> records, Long declaredTotal) {}

    private JsonNode parseBody(byte[] body, int attempts) {
        try {
            return OBJECT_MAPPER.readTree(body == null ? new byte[0] : body);
        } catch (IOException ex) {
            LOG.warn(
                "event=api_response_parse_failed attempt={} reason=invalid_json error_type={} body_summary={}",
                attempts,
                ApiDiagnosticLogSupport.exceptionTypeSummary(ex),
                ApiDiagnosticLogSupport.nonJsonBodySummary(body, "-")
            );
            throw new ApiHttpException(
                "API_RUNTIME_RESPONSE_PARSE",
                "API 响应 JSON 解析失败: " + ex.getMessage(),
                null,
                attempts,
                ex
            );
        }
    }

    private Optional<URI> linkNextUri(Map<String, List<String>> headers) {
        if (headers == null || headers.isEmpty()) {
            return Optional.empty();
        }
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (!"link".equalsIgnoreCase(entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            for (String value : entry.getValue()) {
                Optional<URI> next = parseLinkNext(value);
                if (next.isPresent()) {
                    return next;
                }
            }
        }
        return Optional.empty();
    }

    private Optional<URI> parseLinkNext(String linkHeader) {
        if (!StringUtils.hasText(linkHeader)) {
            return Optional.empty();
        }
        for (String part : linkHeader.split(",")) {
            String value = part.trim();
            int start = value.indexOf('<');
            int end = value.indexOf('>');
            if (start >= 0 && end > start && value.toLowerCase(Locale.ROOT).contains("rel=\"next\"")) {
                return Optional.of(URI.create(value.substring(start + 1, end)));
            }
        }
        return Optional.empty();
    }

    private URI uriFromNext(String baseUrl, String nextUrl) {
        if (nextUrl.startsWith("http://") || nextUrl.startsWith("https://")) {
            return URI.create(nextUrl);
        }
        return buildUri(baseUrl, nextUrl, Map.of());
    }

    private URI guardContinuationUri(String baseUrl, URI uri, Map<String, Object> requestPolicy) {
        return guardRelatedUri(baseUrl, uri, requestPolicy, "API 翻页 URL 不允许跨源: ");
    }

    private URI guardAuthUri(String baseUrl, URI uri, Map<String, Object> requestPolicy) {
        return guardRelatedUri(baseUrl, uri, requestPolicy, "API 鉴权 URL 不允许跨源: ");
    }

    private URI guardRelatedUri(String baseUrl, URI uri, Map<String, Object> requestPolicy, String messagePrefix) {
        Map<String, Object> policy = safeMap(requestPolicy);
        validateUri(uri, policy);
        if (sameOrigin(baseUrl, uri) || (!isApprovedPrivateTarget(URI.create(baseUrl)) && allowedByPolicy(uri.getHost(), policy))) {
            return uri;
        }
        LOG.warn(
            "event=api_url_blocked endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=cross_origin message={}",
            ApiDiagnosticLogSupport.safeEndpoint(uri),
            messagePrefix + uri.getHost()
        );
        throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", messagePrefix + uri.getHost(), null, 0);
    }

    private boolean sameOrigin(String baseUrl, URI uri) {
        if (!StringUtils.hasText(baseUrl) || uri == null) {
            return false;
        }
        try {
            URI base = URI.create(baseUrl);
            return sameText(base.getScheme(), uri.getScheme())
                && sameText(base.getHost(), uri.getHost())
                && effectivePort(base) == effectivePort(uri);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean allowedByPolicy(String host, Map<String, Object> requestPolicy) {
        List<String> allowedHosts = allowedHosts(safeMap(requestPolicy).get("allowedHosts"));
        if (allowedHosts.isEmpty()) {
            allowedHosts = apiProperties.getAllowedHosts();
        }
        return !allowedHosts.isEmpty() && hostAllowed(host, allowedHosts);
    }

    private boolean sameText(String left, String right) {
        return StringUtils.hasText(left) && StringUtils.hasText(right) && left.equalsIgnoreCase(right);
    }

    private int effectivePort(URI uri) {
        if (uri == null) {
            return -1;
        }
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        String scheme = uri.getScheme();
        if ("http".equalsIgnoreCase(scheme)) {
            return 80;
        }
        if ("https".equalsIgnoreCase(scheme)) {
            return 443;
        }
        return -1;
    }

    private URI appendQueryParameters(URI uri, Map<String, Object> query) {
        if (uri == null || query == null || query.isEmpty()) {
            return uri;
        }
        String rawQuery = uri.getRawQuery();
        List<String> pairs = new ArrayList<>();
        query.forEach((key, value) -> {
            if (!StringUtils.hasText(key) || value == null) {
                return;
            }
            String encodedKey = urlEncode(key);
            if (rawQuery != null && rawQuery.contains(encodedKey + "=")) {
                return;
            }
            pairs.add(encodedKey + "=" + urlEncode(String.valueOf(value)));
        });
        if (pairs.isEmpty()) {
            return uri;
        }
        String value = uri.toString();
        String fragment = "";
        int fragmentIndex = value.indexOf('#');
        if (fragmentIndex >= 0) {
            fragment = value.substring(fragmentIndex);
            value = value.substring(0, fragmentIndex);
        }
        value += (uri.getRawQuery() == null ? "?" : "&") + String.join("&", pairs);
        return URI.create(value + fragment);
    }

    private void putPageSize(Map<String, Object> query, Map<String, Object> pagination, int pageSize) {
        if (pageSize <= 0) {
            return;
        }
        query.putIfAbsent(Optional.ofNullable(firstText(pagination, "sizeParam")).orElse("size"), pageSize);
    }

    private PinnedHttpResponse executePinned(
        URI uri,
        String method,
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        Map<String, Object> requestPolicy,
        Map<String, Object> tlsPolicy,
        int maxResponseBytes,
        int attempts, String resourceId, int pageNo, SnapshotBody snapshotBody,
        AtomicReference<AuthenticatedRequest> preparedCapture
    ) throws IOException {
        validateUri(uri, requestPolicy);
        ResolvedTarget target = resolveTarget(uri, sourceConfig);
        requireVerifiedPrivateTls(uri, target, tlsPolicy);
        // This map belongs to one execution. Bind its login, redirects and subsequent pages
        // to the same origin and DNS snapshot as the private business request.
        if (!allowNonGlobalTargetsForTests && isPrivateUnicast(target.addresses()[0])) {
            sourceConfig.put(PINNED_PRIVATE_ORIGIN, target);
        }
        AuthenticatedRequest prepared = buildRequest(uri, method, sourceConfig, resource, requestPolicy);
        if (preparedCapture != null) {
            preparedCapture.set(prepared);
        }
        try (CloseableHttpClient client = buildClient(requestPolicy, tlsPolicy, sourceConfig, target)) {
            return client.execute(prepared.request(), response -> {
                if (response.getCode() == 401 && prepared.jwt() != null) {
                    invalidateJwtToken(sourceConfig, prepared.jwt());
                }
                HttpEntity entity = response.getEntity();
                if (snapshotBody != null && response.getCode() >= 200 && response.getCode() < 300) {
                    Map<String, List<String>> headers = responseHeaders(response.getHeaders());
                    var page = new ApiHttpResult(resourceId, uri, response.getCode(), headers, null, attempts, pageNo, List.of(), null);
                    try {
                        snapshotBody.read(page, entity == null ? InputStream.nullInputStream() : entity.getContent(), maxResponseBytes);
                    } catch (ApiHttpException ex) {
                        LOG.warn(
                            "event=api_http_call_validation_failed resource={} page={} attempt={} method={} endpoint={} query_keys={} auth={} auth_source={} sent_headers={} req_content_type={} req_body_bytes={} has_opm_sig={} sig_source={} req_body_sha8={} status={} mode=snapshot_stream server={} via={} content_type={} content_encoding={} content_length={} trace_id={} resp_date=\"{}\" error_code={} retryable_auth_failure={} message={}",
                            resourceId,
                            pageNo,
                            attempts,
                            method,
                            ApiDiagnosticLogSupport.safeEndpoint(uri),
                            ApiDiagnosticLogSupport.safeQueryKeys(uri),
                            prepared.authProvider(),
                            prepared.tokenSource(),
                            ApiDiagnosticLogSupport.safeHeaderNames(prepared.sentHeaderNames()),
                            prepared.reqContentType(),
                            prepared.requestBodyBytes(),
                            prepared.hasOpmSig(),
                            prepared.sigSource(),
                            prepared.reqBodySha8(),
                            page.statusCode(),
                            ApiDiagnosticLogSupport.firstHeader(headers, "Server"),
                            ApiDiagnosticLogSupport.firstHeader(headers, "Via"),
                            ApiDiagnosticLogSupport.firstHeader(headers, "Content-Type"),
                            ApiDiagnosticLogSupport.firstHeader(headers, "Content-Encoding"),
                            ApiDiagnosticLogSupport.firstHeader(headers, "Content-Length"),
                            ApiDiagnosticLogSupport.extractTraceId(headers),
                            ApiDiagnosticLogSupport.extractHttpDate(headers),
                            ex.getCode(),
                            ex.isRetryableTokenFailure(),
                            ex.getMessage()
                        );
                        if (ex.isRetryableTokenFailure() && prepared.jwt() != null) {
                            invalidateJwtToken(sourceConfig, prepared.jwt());
                        }
                        throw ex;
                    }
                    return new PinnedHttpResponse(
                        page.statusCode(),
                        headers,
                        null,
                        prepared.jwt(),
                        prepared.sentHeaderNames(),
                        prepared.reqContentType(),
                        prepared.requestBodyBytes(),
                        prepared.hasOpmSig(),
                        prepared.sigSource(),
                        prepared.reqBodySha8(),
                        prepared.authProvider(),
                        prepared.tokenSource()
                    );
                }
                byte[] body = entity == null
                    ? new byte[0]
                    : readBody(entity.getContent(), maxResponseBytes, attempts);
                return new PinnedHttpResponse(
                    response.getCode(),
                    responseHeaders(response.getHeaders()),
                    body,
                    prepared.jwt(),
                    prepared.sentHeaderNames(),
                    prepared.reqContentType(),
                    prepared.requestBodyBytes(),
                    prepared.hasOpmSig(),
                    prepared.sigSource(),
                    prepared.reqBodySha8(),
                    prepared.authProvider(),
                    prepared.tokenSource()
                );
            });
        }
    }

    private PinnedHttpResponse executeRawPinned(
        URI uri,
        String method,
        Map<String, String> headers,
        String body,
        Map<String, Object> requestPolicy,
        Map<String, Object> tlsPolicy,
        Map<String, Object> sourceConfig,
        int maxResponseBytes,
        int attempts
    ) throws IOException {
        validateUri(uri, requestPolicy);
        ResolvedTarget target = resolveTarget(uri, sourceConfig);
        requireVerifiedPrivateTls(uri, target, tlsPolicy);
        HttpUriRequestBase request = new HttpUriRequestBase(method, uri);
        headers.forEach(request::setHeader);
        if (!("GET".equals(method) || "HEAD".equals(method) || "DELETE".equals(method))) {
            ContentType contentType = ContentType.parse(
                headers.entrySet().stream()
                    .filter(entry -> "Content-Type".equalsIgnoreCase(entry.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse("application/octet-stream")
            );
            request.setEntity(new ByteArrayEntity((body == null ? "" : body).getBytes(StandardCharsets.UTF_8), contentType));
        }
        try (CloseableHttpClient client = buildClient(requestPolicy, tlsPolicy, sourceConfig, target)) {
            return client.execute(request, response -> {
                HttpEntity entity = response.getEntity();
                byte[] responseBody = entity == null
                    ? new byte[0]
                    : readBody(entity.getContent(), maxResponseBytes, attempts);
                return new PinnedHttpResponse(response.getCode(), responseHeaders(response.getHeaders()), responseBody);
            });
        }
    }

    private void requireVerifiedPrivateTls(URI uri, ResolvedTarget target, Map<String, Object> tlsPolicy) {
        if ("https".equalsIgnoreCase(uri.getScheme())
            && Arrays.stream(target.addresses()).allMatch(this::isPrivateUnicast)
            && !bool(tlsPolicy.get("verifyTls"), true)) {
            LOG.warn(
                "event=api_tls_blocked endpoint={} error_code=API_RUNTIME_TLS message=私网 HTTPS 必须验证服务端证书",
                ApiDiagnosticLogSupport.safeEndpoint(uri)
            );
            throw new ApiHttpException("API_RUNTIME_TLS", "私网 HTTPS 必须验证服务端证书", null, 0);
        }
    }

    private CloseableHttpClient buildClient(
        Map<String, Object> requestPolicy,
        Map<String, Object> tlsPolicy,
        Map<String, Object> sourceConfig,
        ResolvedTarget target
    ) {
        Timeout connectTimeout = Timeout.ofMilliseconds(
            durationMillis(requestPolicy.get("connectTimeoutMillis"), apiProperties.getConnectTimeout())
        );
        Timeout readTimeout = Timeout.ofMilliseconds(
            durationMillis(requestPolicy.get("readTimeoutMillis"), apiProperties.getReadTimeout())
        );
        var connectionManagerBuilder = PoolingHttpClientConnectionManagerBuilder.create()
            .setDnsResolver(new PinnedDnsResolver(target))
            .setDefaultConnectionConfig(
                ConnectionConfig.custom()
                    .setConnectTimeout(connectTimeout)
                    .setSocketTimeout(readTimeout)
                    .build()
            );
        Map<String, Object> safeTlsPolicy = safeMap(tlsPolicy);
        if (!bool(safeTlsPolicy.get("verifyTls"), true)) {
            connectionManagerBuilder.setSSLSocketFactory(
                SSLConnectionSocketFactoryBuilder.create()
                    .setSslContext(insecureSslContext())
                    .setHostnameVerifier(NoopHostnameVerifier.INSTANCE)
                    .build()
            );
        } else {
            String caPem = tlsCaPem(safeTlsPolicy, sourceConfig);
            if (StringUtils.hasText(caPem)) {
                connectionManagerBuilder.setSSLSocketFactory(
                    SSLConnectionSocketFactoryBuilder.create()
                        .setSslContext(customCaSslContext(caPem))
                        .build()
                );
            }
        }
        RequestConfig requestConfig = RequestConfig.custom()
            .setRedirectsEnabled(false)
            .setConnectTimeout(connectTimeout)
            .setResponseTimeout(readTimeout)
            .build();
        return HttpClients.custom()
            .setConnectionManager(connectionManagerBuilder.build())
            .setDefaultRequestConfig(requestConfig)
            .disableRedirectHandling()
            .disableAutomaticRetries()
            .disableCookieManagement()
            .build();
    }

    private AuthenticatedRequest buildRequest(
        URI uri,
        String method,
        Map<String, Object> sourceConfig,
        Map<String, Object> resource,
        Map<String, Object> requestPolicy
    ) {
        validateUri(uri, requestPolicy);
        HttpUriRequestBase request = new HttpUriRequestBase(method, uri);
        Map<String, Object> defaultHeaders = safeMap(sourceConfig.get("defaultHeaders"));
        Map<String, Object> resourceHeaders = safeMap(resource.get("headers"));
        Map<String, Object> headers = new LinkedHashMap<>(defaultHeaders);
        headers.putAll(resourceHeaders);
        // Which configuration supplied the OPM signature header; the value itself is never logged.
        String sigSource = resourceHeaders.keySet().stream().anyMatch("signature"::equalsIgnoreCase) ? "resource_headers"
            : defaultHeaders.keySet().stream().anyMatch("signature"::equalsIgnoreCase) ? "default_headers" : "none";
        if (resource.get("opmBodySignature") != null) {
            Object signature = resource.get("opmBodySignature");
            if (!"POST".equals(method) || !(resource.get("bodyTemplate") instanceof String)
                || !(signature instanceof String value) || !OPM_SIGNATURE.matcher(value).matches()) {
                throw new ApiHttpException("API_RUNTIME_CONFIG", "用友业务签名需要与 POST 请求体原文一同配置", null, 0);
            }
            headers.keySet().removeIf("signature"::equalsIgnoreCase);
            headers.put("signature", value);
            sigSource = "opm_body_signature";
        }
        String authProvider = Optional.ofNullable(firstText(normalizedAuth(sourceConfig), "provider")).orElse("none");
        ResolvedToken resolvedToken = applyAuth(headers, sourceConfig);
        List<String> sentHeaderNames = new ArrayList<>();
        headers.forEach((key, value) -> {
            if (StringUtils.hasText(key) && value != null) {
                request.setHeader(key, String.valueOf(value));
                sentHeaderNames.add(key);
            }
        });
        boolean hasOpmSig = sentHeaderNames.stream().anyMatch("signature"::equalsIgnoreCase);

        int requestBodyBytes = 0;
        String reqBodySha8 = "-";
        String reqContentType = "-";
        Object bodyTemplate = resource.get("bodyTemplate");
        if (!("GET".equals(method) || "HEAD".equals(method) || "DELETE".equals(method))) {
            boolean structuredBody = bodyTemplate instanceof Map<?, ?> || bodyTemplate instanceof List<?>;
            byte[] body;
            try {
                body = structuredBody
                    ? OBJECT_MAPPER.writeValueAsBytes(bodyTemplate)
                    : (bodyTemplate == null ? "" : String.valueOf(bodyTemplate)).getBytes(StandardCharsets.UTF_8);
            } catch (JsonProcessingException ex) {
                throw new ApiHttpException("API_RUNTIME_REQUEST_BODY", "API 请求体无法序列化为 JSON", null, 0);
            }
            requestBodyBytes = body.length;
            reqBodySha8 = sha256Hex(body).substring(0, 8);
            ContentType defaultContentType = structuredBody ? ContentType.APPLICATION_JSON : ContentType.APPLICATION_OCTET_STREAM;
            ContentType effectiveContentType = requestContentType(headers, defaultContentType);
            reqContentType = ApiDiagnosticLogSupport.sanitizeHeaderValue(effectiveContentType.toString());
            request.setEntity(new ByteArrayEntity(body, effectiveContentType));
        }
        return new AuthenticatedRequest(
            request,
            resolvedToken == null ? null : resolvedToken.token(),
            List.copyOf(sentHeaderNames),
            reqContentType,
            requestBodyBytes,
            hasOpmSig,
            sigSource,
            reqBodySha8,
            authProvider,
            resolvedToken == null ? "NONE" : resolvedToken.source()
        );
    }

    private ContentType requestContentType(Map<String, Object> headers, ContentType defaultContentType) {
        String value = headers.entrySet().stream()
            .filter(entry -> "Content-Type".equalsIgnoreCase(entry.getKey()))
            .map(Map.Entry::getValue)
            .filter(java.util.Objects::nonNull)
            .map(String::valueOf)
            .findFirst()
            .orElse(null);
        if (value == null) {
            return defaultContentType;
        }
        try {
            return ContentType.parse(value);
        } catch (RuntimeException ignored) {
            return ContentType.APPLICATION_OCTET_STREAM;
        }
    }

    private Map<String, List<String>> responseHeaders(Header[] headers) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (headers != null) {
            for (Header header : headers) {
                result.computeIfAbsent(header.getName(), ignored -> new ArrayList<>()).add(header.getValue());
            }
        }
        Map<String, List<String>> immutable = new LinkedHashMap<>();
        result.forEach((name, values) -> immutable.put(name, List.copyOf(values)));
        return Map.copyOf(immutable);
    }

    private SSLContext insecureSslContext() {
        try {
            TrustManager[] trustManagers = new TrustManager[] {
                new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {}

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) {}

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                },
            };
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, trustManagers, new SecureRandom());
            return sslContext;
        } catch (Exception ex) {
            throw new ApiHttpException("API_RUNTIME_TLS", "API TLS 策略初始化失败: " + ex.getMessage(), null, 0, ex);
        }
    }

    private String tlsCaPem(Map<String, Object> tlsPolicy, Map<String, Object> sourceConfig) {
        String inlinePem = firstText(tlsPolicy, "caPem", "customCaPem", "caCertificatePem");
        if (StringUtils.hasText(inlinePem)) {
            return inlinePem;
        }
        String secretRef = firstText(tlsPolicy, "caSecretRef", "customCaSecretRef", "caPemSecretRef", "caCertificateSecretRef");
        Map<String, Object> secrets = safeMap(sourceConfig == null ? null : sourceConfig.get("secrets"));
        if (StringUtils.hasText(secretRef)) {
            String resolved = text(secrets.get(secretRef));
            if (StringUtils.hasText(resolved)) {
                return resolved;
            }
        }
        return firstText(secrets, "caPem", "customCaPem", "caCertificatePem");
    }

    private SSLContext customCaSslContext(String caPem) {
        try {
            CertificateFactory certificateFactory = CertificateFactory.getInstance("X.509");
            Collection<? extends Certificate> certificates = certificateFactory.generateCertificates(
                new ByteArrayInputStream(caPem.getBytes(StandardCharsets.UTF_8))
            );
            if (certificates.isEmpty()) {
                throw new ApiHttpException("API_RUNTIME_TLS", "API TLS CA 证书为空", null, 0);
            }
            KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
            trustStore.load(null, null);
            int index = 0;
            for (Certificate certificate : certificates) {
                trustStore.setCertificateEntry("api-ca-" + index++, certificate);
            }
            TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trustManagerFactory.init(trustStore);
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, trustManagerFactory.getTrustManagers(), null);
            return sslContext;
        } catch (ApiHttpException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ApiHttpException("API_RUNTIME_TLS", "API TLS CA 证书加载失败: " + ex.getMessage(), null, 0, ex);
        }
    }

    private ResolvedToken applyAuth(Map<String, Object> headers, Map<String, Object> sourceConfig) {
        Map<String, Object> auth = normalizedAuth(sourceConfig);
        String provider = firstText(auth, "provider");
        if (!StringUtils.hasText(provider) || "none".equalsIgnoreCase(provider)) {
            return null;
        }
        if (SUPPORTED_AUTH_PROVIDERS.stream().noneMatch(supported -> supported.equalsIgnoreCase(provider))) {
            throw unsupportedAuthProvider(provider);
        }
        Map<String, Object> secrets = safeMap(sourceConfig.get("secrets"));
        if ("bearerToken".equalsIgnoreCase(provider)) {
            String token = resolveSecret(secrets, firstText(auth, "tokenRef"), "token");
            if (!StringUtils.hasText(token)) {
                throw new ApiHttpException("API_RUNTIME_AUTH", "Bearer token 密钥缺失", null, 0);
            }
            headers.put("Authorization", "Bearer " + token);
        } else if ("apiKey".equalsIgnoreCase(provider) && !"query".equalsIgnoreCase(firstText(auth, "location"))) {
            String name = firstText(auth, "name");
            String value = resolveSecret(secrets, firstText(auth, "valueRef"), "value");
            if (!StringUtils.hasText(name) || !StringUtils.hasText(value)) {
                throw new ApiHttpException("API_RUNTIME_AUTH", "API Key 配置不完整", null, 0);
            }
            headers.put(name, value);
        } else if ("basic".equalsIgnoreCase(provider)) {
            String username = firstText(auth, "username");
            String password = resolveSecret(secrets, firstText(auth, "passwordRef"), "password");
            if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
                throw new ApiHttpException("API_RUNTIME_AUTH", "Basic Auth 配置不完整", null, 0);
            }
            String encoded = Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
            headers.put("Authorization", "Basic " + encoded);
        } else if ("jwtLogin".equalsIgnoreCase(provider)) {
            ResolvedToken resolved = resolveJwtToken(sourceConfig, auth, secrets);
            if ("header".equalsIgnoreCase(firstText(auth, "tokenPlacement"))) {
                String headerName = firstText(auth, "tokenHeaderName");
                if (!StringUtils.hasText(headerName)) {
                    throw new ApiHttpException("API_RUNTIME_AUTH", "JWT token header 名称缺失", null, 0);
                }
                headers.put(headerName, resolved.token().token());
            } else {
                headers.put("Authorization", "Bearer " + resolved.token().token());
            }
            return resolved;
        } else if ("oauth2ClientCredentials".equalsIgnoreCase(provider)) {
            ResolvedToken resolved = resolveOAuth2Token(sourceConfig, auth, secrets);
            headers.put("Authorization", "Bearer " + resolved.token().token());
            return resolved;
        }
        return null;
    }

    private ApiHttpException unsupportedAuthProvider(String provider) {
        return new ApiHttpException("API_RUNTIME_AUTH_UNSUPPORTED", "API 鉴权方式暂未开放: " + provider, null, 0);
    }

    private Map<String, Object> normalizedAuth(Map<String, Object> sourceConfig) {
        Map<String, Object> auth = new LinkedHashMap<>(safeMap(sourceConfig.get("auth")));
        Map<String, Object> config = safeMap(auth.get("config"));
        config.forEach(auth::putIfAbsent);
        Map<String, Object> secretRefs = safeMap(auth.get("secretRefs"));
        secretRefs.forEach((fieldName, secretRef) -> {
            if (!StringUtils.hasText(fieldName) || secretRef == null) {
                return;
            }
            String refKey = fieldName.endsWith("Ref") ? fieldName : fieldName + "Ref";
            auth.putIfAbsent(refKey, secretRef);
        });
        return auth;
    }

    private ResolvedToken resolveJwtToken(Map<String, Object> sourceConfig, Map<String, Object> auth, Map<String, Object> secrets) {
        String loginUrl = firstText(auth, "loginUrl");
        String tokenPath = firstText(auth, "tokenPath");
        if (!StringUtils.hasText(loginUrl) || !StringUtils.hasText(tokenPath)) {
            throw new ApiHttpException("API_RUNTIME_AUTH", "JWT 登录配置不完整", null, 0);
        }
        String cacheKey = jwtCacheKey(sourceConfig, auth, secrets);
        CachedToken cached = jwtTokenCache.get(cacheKey);
        Instant now = Instant.now();
        if (cached != null && cached.expiresAt().isAfter(now.plus(JWT_REFRESH_SKEW))) {
            return new ResolvedToken(cached, "CACHE");
        }
        boolean[] loggedIn = new boolean[1];
        CachedToken resolved = jwtTokenCache.compute(cacheKey, (key, current) -> {
            Instant refreshTime = Instant.now();
            if (current != null && current.expiresAt().isAfter(refreshTime.plus(JWT_REFRESH_SKEW))) {
                return current;
            }
            loggedIn[0] = true;
            return loginForJwtToken(sourceConfig, auth, secrets, refreshTime);
        });
        return new ResolvedToken(resolved, loggedIn[0] ? "LOGIN" : "CACHE");
    }

    private boolean isJwtLogin(Map<String, Object> sourceConfig) {
        return "jwtLogin".equalsIgnoreCase(firstText(normalizedAuth(sourceConfig), "provider"));
    }

    private void invalidateJwtToken(Map<String, Object> sourceConfig, CachedToken rejected) {
        Map<String, Object> auth = normalizedAuth(sourceConfig);
        if (StringUtils.hasText(firstText(auth, "loginUrl")) && StringUtils.hasText(firstText(auth, "tokenPath"))) {
            jwtTokenCache.remove(jwtCacheKey(sourceConfig, auth, safeMap(sourceConfig.get("secrets"))), rejected);
        }
    }

    /** Drops this connection's cached JWT so the next call performs a real login (used by connection diagnosis). */
    public void evictJwtToken(Map<String, Object> sourceConfig) {
        Map<String, Object> auth = normalizedAuth(sourceConfig);
        if (StringUtils.hasText(firstText(auth, "loginUrl")) && StringUtils.hasText(firstText(auth, "tokenPath"))) {
            jwtTokenCache.remove(jwtCacheKey(sourceConfig, auth, safeMap(sourceConfig.get("secrets"))));
        }
    }

    /** Drops cached JWT and OAuth2 tokens for this connection so the next diagnosis call performs a real login. */
    public void evictCachedTokens(Map<String, Object> sourceConfig) {
        evictJwtToken(sourceConfig);
        Map<String, Object> auth = normalizedAuth(sourceConfig);
        String tokenUrl = firstText(auth, "tokenUrl");
        String clientId = firstText(auth, "clientId");
        if (StringUtils.hasText(tokenUrl) && StringUtils.hasText(clientId)) {
            String cacheKey = firstText(sourceConfig, "baseUrl") + "|" + tokenUrl + "|" + clientId + "|" + firstText(auth, "scope");
            oauth2TokenCache.remove(cacheKey);
        }
    }

    /** Short body fingerprint so a site can compare the sent body with the body a signature was computed for. */
    private static String sha256Hex(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private String jwtCacheKey(Map<String, Object> sourceConfig, Map<String, Object> auth, Map<String, Object> secrets) {
        try {
            byte[] configuration = OBJECT_MAPPER.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .writeValueAsBytes(List.of(
                    Optional.ofNullable(firstText(sourceConfig, "sourceDataSourceId")).orElse(""),
                    Optional.ofNullable(firstText(sourceConfig, "baseUrl")).orElse(""),
                    auth, secrets
                ));
            return sha256Hex(configuration);
        } catch (JsonProcessingException ex) {
            throw new ApiHttpException("API_RUNTIME_AUTH", "JWT 登录配置无效", null, 0);
        }
    }

    private ResolvedToken resolveOAuth2Token(Map<String, Object> sourceConfig, Map<String, Object> auth, Map<String, Object> secrets) {
        String tokenUrl = firstText(auth, "tokenUrl");
        String clientId = firstText(auth, "clientId");
        String clientSecret = resolveSecret(secrets, firstText(auth, "clientSecretRef"), "clientSecret");
        if (!StringUtils.hasText(tokenUrl) || !StringUtils.hasText(clientId) || !StringUtils.hasText(clientSecret)) {
            throw new ApiHttpException("API_RUNTIME_AUTH", "OAuth2 client_credentials 配置不完整", null, 0);
        }
        String cacheKey = firstText(sourceConfig, "baseUrl") + "|" + tokenUrl + "|" + clientId + "|" + firstText(auth, "scope");
        CachedToken cached = oauth2TokenCache.get(cacheKey);
        Instant now = Instant.now();
        if (cached != null && cached.expiresAt().isAfter(now.plus(JWT_REFRESH_SKEW))) {
            return new ResolvedToken(cached, "CACHE");
        }
        CachedToken refreshed = requestOAuth2Token(sourceConfig, auth, clientSecret, now);
        oauth2TokenCache.put(cacheKey, refreshed);
        return new ResolvedToken(refreshed, "LOGIN");
    }

    private CachedToken requestOAuth2Token(
        Map<String, Object> sourceConfig,
        Map<String, Object> auth,
        String clientSecret,
        Instant now
    ) {
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("grant_type", "client_credentials");
        form.put("client_id", firstText(auth, "clientId"));
        form.put("client_secret", clientSecret);
        String scope = firstText(auth, "scope");
        if (StringUtils.hasText(scope)) {
            form.put("scope", scope);
        }
        String body = formEncoded(form);
        URI uri = buildAuthUri(sourceConfig, firstText(auth, "tokenUrl"));
        String safeEndpoint = ApiDiagnosticLogSupport.safeEndpoint(uri);
        String queryKeys = ApiDiagnosticLogSupport.safeQueryKeys(uri);
        long startNanos = System.nanoTime();
        try {
            PinnedHttpResponse response = executeRawPinned(
                uri,
                "POST",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                body,
                safeMap(sourceConfig.get("requestPolicy")),
                safeMap(sourceConfig.get("tls")),
                sourceConfig,
                apiProperties.maxResponseBytesAsInt(),
                1
            );
            long elapsedMs = elapsedMillis(startNanos);
            byte[] bodyBytes = response.body();
            String serverHeader = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Server");
            String viaHeader = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Via");
            String contentType = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Content-Type");
            String contentEncoding = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Content-Encoding");
            String contentLength = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Content-Length");
            String traceId = ApiDiagnosticLogSupport.extractTraceId(response.headers());
            String respDate = ApiDiagnosticLogSupport.extractHttpDate(response.headers());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOG.warn(
                    "event=api_oauth2_token_http_error endpoint={} query_keys={} status={} elapsed_ms={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={} resp_date=\"{}\" resp_bytes={} response_summary={}",
                    safeEndpoint,
                    queryKeys,
                    response.statusCode(),
                    elapsedMs,
                    serverHeader,
                    viaHeader,
                    contentType,
                    contentEncoding,
                    contentLength,
                    traceId,
                    respDate,
                    bodyBytes == null ? 0 : bodyBytes.length,
                    summarizeRawResponse(bodyBytes, contentType)
                );
                throw new ApiHttpException(
                    "API_RUNTIME_AUTH",
                    "OAuth2 token endpoint 失败: HTTP " + response.statusCode(),
                    response.statusCode(),
                    1
                );
            }
            JsonNode json;
            try {
                json = OBJECT_MAPPER.readTree(bodyBytes);
            } catch (JsonProcessingException ex) {
                LOG.warn(
                    "event=api_oauth2_token_parse_error endpoint={} query_keys={} status={} elapsed_ms={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={} resp_bytes={} error_type={} body_summary={}",
                    safeEndpoint,
                    queryKeys,
                    response.statusCode(),
                    elapsedMs,
                    serverHeader,
                    viaHeader,
                    contentType,
                    contentEncoding,
                    contentLength,
                    traceId,
                    bodyBytes == null ? 0 : bodyBytes.length,
                    ApiDiagnosticLogSupport.exceptionTypeSummary(ex),
                    ApiDiagnosticLogSupport.nonJsonBodySummary(bodyBytes, contentType)
                );
                throw new ApiHttpException("API_RUNTIME_AUTH", "OAuth2 token endpoint 调用失败", null, 1, ex);
            }
            String token = text(json.path("access_token").asText(null));
            if (!StringUtils.hasText(token)) {
                LOG.warn(
                    "event=api_oauth2_token_missing_token endpoint={} query_keys={} status={} elapsed_ms={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={} resp_date=\"{}\" envelope={}",
                    safeEndpoint,
                    queryKeys,
                    response.statusCode(),
                    elapsedMs,
                    serverHeader,
                    viaHeader,
                    contentType,
                    contentEncoding,
                    contentLength,
                    traceId,
                    respDate,
                    ApiDiagnosticLogSupport.safeEnvelopeSummary(json)
                );
                throw new ApiHttpException("API_RUNTIME_AUTH", "OAuth2 响应未包含 access_token", response.statusCode(), 1);
            }
            Instant expiresAt = resolveTokenExpiresAt(json, "$.expires_in", token, now);
            LOG.info(
                "event=api_oauth2_token_ok endpoint={} query_keys={} status={} elapsed_ms={} auth_len={} ttl_sec={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={}",
                safeEndpoint,
                queryKeys,
                response.statusCode(),
                elapsedMs,
                token.length(),
                Math.max(0L, Duration.between(now, expiresAt).toSeconds()),
                serverHeader,
                viaHeader,
                contentType,
                contentEncoding,
                contentLength,
                traceId
            );
            return new CachedToken(token, expiresAt);
        } catch (ApiHttpException ex) {
            throw ex;
        } catch (IOException ex) {
            LOG.warn(
                "event=api_oauth2_token_io_error endpoint={} query_keys={} elapsed_ms={} error_type={}",
                safeEndpoint,
                queryKeys,
                elapsedMillis(startNanos),
                ApiDiagnosticLogSupport.exceptionTypeSummary(ex)
            );
            throw new ApiHttpException("API_RUNTIME_AUTH", "OAuth2 token endpoint 调用失败", null, 1, ex);
        }
    }

    private String formEncoded(Map<String, Object> form) {
        List<String> parts = new ArrayList<>();
        form.forEach((key, value) -> {
            if (StringUtils.hasText(key) && value != null) {
                parts.add(urlEncode(key) + "=" + urlEncode(String.valueOf(value)));
            }
        });
        return String.join("&", parts);
    }

    private CachedToken loginForJwtToken(
        Map<String, Object> sourceConfig,
        Map<String, Object> auth,
        Map<String, Object> secrets,
        Instant now
    ) {
        String loginUrl = firstText(auth, "loginUrl");
        String loginMethod = Optional.ofNullable(firstText(auth, "loginMethod")).orElse("POST").trim().toUpperCase(Locale.ROOT);
        String body = renderSecretTemplate(firstText(auth, "loginBodyTemplate"), secrets);
        URI uri = jwtLoginUri(sourceConfig, loginUrl, secrets);
        String safeEndpoint = ApiDiagnosticLogSupport.safeEndpoint(uri);
        String queryKeys = ApiDiagnosticLogSupport.safeQueryKeys(uri);
        String tokenPath = firstText(auth, "tokenPath");
        String expiresInPath = firstText(auth, "expiresInPath");
        String loginContentType = jwtLoginContentType(auth);
        long startNanos = System.nanoTime();
        try {
            PinnedHttpResponse response = executeRawPinned(
                uri,
                loginMethod,
                Map.of("Content-Type", loginContentType),
                body,
                safeMap(sourceConfig.get("requestPolicy")),
                safeMap(sourceConfig.get("tls")),
                sourceConfig,
                apiProperties.maxResponseBytesAsInt(),
                1
            );
            long elapsedMs = elapsedMillis(startNanos);
            byte[] bodyBytes = response.body();
            String serverHeader = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Server");
            String viaHeader = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Via");
            String contentType = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Content-Type");
            String contentEncoding = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Content-Encoding");
            String contentLength = ApiDiagnosticLogSupport.firstHeader(response.headers(), "Content-Length");
            String traceId = ApiDiagnosticLogSupport.extractTraceId(response.headers());
            String respDate = ApiDiagnosticLogSupport.extractHttpDate(response.headers());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOG.warn(
                    "event=api_jwt_login_http_error method={} endpoint={} query_keys={} req_content_type={} status={} elapsed_ms={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={} resp_date=\"{}\" resp_bytes={} response_summary={}",
                    loginMethod,
                    safeEndpoint,
                    queryKeys,
                    loginContentType,
                    response.statusCode(),
                    elapsedMs,
                    serverHeader,
                    viaHeader,
                    contentType,
                    contentEncoding,
                    contentLength,
                    traceId,
                    respDate,
                    bodyBytes == null ? 0 : bodyBytes.length,
                    summarizeRawResponse(bodyBytes, contentType)
                );
                throw new ApiHttpException("API_RUNTIME_AUTH", "JWT 登录失败: HTTP " + response.statusCode(), response.statusCode(), 1);
            }
            JsonNode json;
            try {
                json = OBJECT_MAPPER.readTree(bodyBytes);
            } catch (JsonProcessingException ex) {
                LOG.warn(
                    "event=api_jwt_login_parse_error method={} endpoint={} query_keys={} status={} elapsed_ms={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={} resp_bytes={} error_type={} body_summary={}",
                    loginMethod,
                    safeEndpoint,
                    queryKeys,
                    response.statusCode(),
                    elapsedMs,
                    serverHeader,
                    viaHeader,
                    contentType,
                    contentEncoding,
                    contentLength,
                    traceId,
                    bodyBytes == null ? 0 : bodyBytes.length,
                    ApiDiagnosticLogSupport.exceptionTypeSummary(ex),
                    ApiDiagnosticLogSupport.nonJsonBodySummary(bodyBytes, contentType)
                );
                throw new ApiHttpException("API_RUNTIME_AUTH", "JWT 登录调用失败", null, 1);
            }
            String token = text(jsonAt(json, tokenPath).asText(null));
            if (!StringUtils.hasText(token)) {
                LOG.warn(
                    "event=api_jwt_login_missing_token method={} endpoint={} query_keys={} status={} elapsed_ms={} auth_extract_path={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={} resp_date=\"{}\" envelope={}",
                    loginMethod,
                    safeEndpoint,
                    queryKeys,
                    response.statusCode(),
                    elapsedMs,
                    tokenPath,
                    serverHeader,
                    viaHeader,
                    contentType,
                    contentEncoding,
                    contentLength,
                    traceId,
                    respDate,
                    ApiDiagnosticLogSupport.safeEnvelopeSummary(json)
                );
                throw new ApiHttpException("API_RUNTIME_AUTH", "JWT 登录响应未包含 token", response.statusCode(), 1);
            }
            JsonNode expiresInNode = StringUtils.hasText(expiresInPath) ? jsonAt(json, expiresInPath) : MissingNode.getInstance();
            Instant expiresAt = resolveTokenExpiresAt(json, expiresInPath, token, now);
            LOG.info(
                "event=api_jwt_login_ok method={} endpoint={} query_keys={} status={} elapsed_ms={} auth_len={} expires_in_path={} expires_in_type={} expires_in_raw={} ttl_sec={} server={} via={} content_type={} content_encoding={} content_length={} trace_id={} envelope={}",
                loginMethod,
                safeEndpoint,
                queryKeys,
                response.statusCode(),
                elapsedMs,
                token.length(),
                StringUtils.hasText(expiresInPath) ? expiresInPath : "-",
                ApiDiagnosticLogSupport.jsonTypeLabel(expiresInNode),
                ApiDiagnosticLogSupport.safeScalarPreview(expiresInNode),
                Math.max(0L, Duration.between(now, expiresAt).toSeconds()),
                serverHeader,
                viaHeader,
                contentType,
                contentEncoding,
                contentLength,
                traceId,
                ApiDiagnosticLogSupport.safeEnvelopeSummary(json)
            );
            return new CachedToken(token, expiresAt);
        } catch (ApiHttpException ex) {
            throw ex;
        } catch (IOException ex) {
            // The response or failing request can include the access token or expanded login URL.
            // Log ONLY exception class names (never ex.getMessage() or expanded URL).
            LOG.warn(
                "event=api_jwt_login_io_error method={} endpoint={} query_keys={} elapsed_ms={} error_type={}",
                loginMethod,
                safeEndpoint,
                queryKeys,
                elapsedMillis(startNanos),
                ApiDiagnosticLogSupport.exceptionTypeSummary(ex)
            );
            throw new ApiHttpException("API_RUNTIME_AUTH", "JWT 登录调用失败", null, 1);
        }
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static String summarizeRawResponse(byte[] body, String contentType) {
        if (body == null || body.length == 0) {
            return ApiDiagnosticLogSupport.nonJsonBodySummary(body, contentType);
        }
        try {
            JsonNode parsed = OBJECT_MAPPER.readTree(body);
            return ApiDiagnosticLogSupport.safeEnvelopeSummary(parsed);
        } catch (IOException ignored) {
            return ApiDiagnosticLogSupport.nonJsonBodySummary(body, contentType);
        }
    }

    private String jwtLoginContentType(Map<String, Object> auth) {
        String configured = firstText(auth, "loginContentType");
        if (!StringUtils.hasText(configured) || "application/json".equalsIgnoreCase(configured)) {
            return "application/json";
        }
        if ("application/x-www-form-urlencoded".equalsIgnoreCase(configured)) {
            return "application/x-www-form-urlencoded";
        }
        throw new ApiHttpException("API_RUNTIME_AUTH", "JWT 登录请求 Content-Type 配置无效", null, 0);
    }

    private URI jwtLoginUri(Map<String, Object> sourceConfig, String template, Map<String, Object> secrets) {
        try {
            if (!template.contains("{{") && !template.contains("}}")) {
                return buildAuthUri(sourceConfig, template);
            }

            int queryStart = template.indexOf('?');
            if (queryStart < 0 || template.substring(0, queryStart).contains("{{") || template.contains("#")) {
                throw invalidLoginUri();
            }
            String[] parameters = template.substring(queryStart + 1).split("&", -1);
            for (int i = 0; i < parameters.length; i++) {
                String parameter = parameters[i];
                if (!parameter.contains("{{") && !parameter.contains("}}")) {
                    continue;
                }
                int equals = parameter.indexOf('=');
                if (equals <= 0 || parameter.substring(0, equals).contains("{{")) {
                    throw invalidLoginUri();
                }
                var placeholder = SECRET_QUERY_VALUE.matcher(parameter.substring(equals + 1));
                if (!placeholder.matches()) {
                    throw invalidLoginUri();
                }
                String secret = text(secrets.get(placeholder.group(1)));
                if (!StringUtils.hasText(secret) || !ENCODED_QUERY_VALUE.matcher(secret).matches()) {
                    throw new ApiHttpException("API_RUNTIME_AUTH", "JWT 登录地址引用的托管密钥缺失或未经 URL 编码", null, 0);
                }
                parameters[i] = parameter.substring(0, equals + 1) + secret;
            }
            URI uri = buildAuthUri(sourceConfig, template.substring(0, queryStart + 1) + String.join("&", parameters));
            if (!sameOrigin(firstText(sourceConfig, "baseUrl"), uri)) {
                throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "JWT 登录地址引用托管密钥时必须与连接基础地址同源", null, 0);
            }
            return uri;
        } catch (IllegalArgumentException ex) {
            // URI parsing errors can echo query parameters. Keep the diagnostic free of credentials.
            throw invalidLoginUri();
        }
    }

    private ApiHttpException invalidLoginUri() {
        return new ApiHttpException("API_RUNTIME_AUTH", "JWT 登录地址无效；托管密钥占位符必须是完整的查询参数值", null, 0);
    }

    private String renderSecretTemplate(String template, Map<String, Object> secrets) {
        if (template == null) {
            return "";
        }
        String rendered = template;
        for (Map.Entry<String, Object> entry : secrets.entrySet()) {
            String value = entry.getValue() == null ? "" : String.valueOf(entry.getValue());
            rendered = rendered.replace("{{secretRefs." + entry.getKey() + "}}", value);
            rendered = rendered.replace("{{secrets." + entry.getKey() + "}}", value);
        }
        return rendered;
    }

    private URI buildAuthUri(Map<String, Object> sourceConfig, String loginUrl) {
        String baseUrl = firstText(sourceConfig, "baseUrl");
        URI uri;
        if (loginUrl.startsWith("http://") || loginUrl.startsWith("https://")) {
            uri = URI.create(loginUrl);
        } else {
            uri = buildUri(baseUrl, loginUrl, Map.of());
        }
        return guardAuthUri(baseUrl, uri, safeMap(sourceConfig.get("requestPolicy")));
    }

    private Instant resolveTokenExpiresAt(JsonNode json, String expiresInPath, String token, Instant now) {
        if (StringUtils.hasText(expiresInPath)) {
            JsonNode expiresIn = jsonAt(json, expiresInPath);
            if (expiresIn.isNumber()) {
                return resolveDeclaredExpiresAt(expiresIn.asLong(), now);
            }
            if (expiresIn.isTextual() && StringUtils.hasText(expiresIn.asText())) {
                try {
                    return resolveDeclaredExpiresAt(Long.parseLong(expiresIn.asText().trim()), now);
                } catch (NumberFormatException ignored) {
                    // fall through to default TTL
                }
            }
        }
        Optional<Instant> jwtExpiresAt = jwtExpiresAt(token);
        if (jwtExpiresAt.isPresent()) {
            return jwtExpiresAt.get();
        }
        return now.plus(DEFAULT_JWT_TOKEN_TTL);
    }

    static Instant resolveDeclaredExpiresAt(long rawValue, Instant now) {
        if (rawValue <= 0L) {
            return now;
        }
        Instant maxExpiresAt = now.plusSeconds(MAX_TOKEN_TTL_SECONDS);
        if (rawValue >= EPOCH_MILLIS_THRESHOLD) {
            Instant candidate = Instant.ofEpochMilli(rawValue);
            return candidate.isAfter(maxExpiresAt) ? maxExpiresAt : candidate;
        }
        if (rawValue >= EPOCH_SECONDS_THRESHOLD) {
            Instant candidate = Instant.ofEpochSecond(rawValue);
            return candidate.isAfter(maxExpiresAt) ? maxExpiresAt : candidate;
        }
        long ttlSeconds = rawValue > MAX_TOKEN_TTL_SECONDS ? rawValue / 1000L : rawValue;
        return now.plusSeconds(Math.min(MAX_TOKEN_TTL_SECONDS, Math.max(0L, ttlSeconds)));
    }

    private Optional<Instant> jwtExpiresAt(String token) {
        if (!StringUtils.hasText(token)) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length < 2 || !StringUtils.hasText(parts[1])) {
            return Optional.empty();
        }
        try {
            byte[] payloadBytes = Base64.getUrlDecoder().decode(paddedBase64Url(parts[1]));
            JsonNode payload = OBJECT_MAPPER.readTree(payloadBytes);
            JsonNode exp = payload.path("exp");
            Long epochSeconds = null;
            if (exp.isNumber()) {
                epochSeconds = exp.asLong();
            } else if (exp.isTextual() && StringUtils.hasText(exp.asText())) {
                epochSeconds = Long.parseLong(exp.asText().trim());
            }
            return epochSeconds != null && epochSeconds > 0 ? Optional.of(Instant.ofEpochSecond(epochSeconds)) : Optional.empty();
        } catch (IOException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private String paddedBase64Url(String value) {
        int padding = (4 - (value.length() % 4)) % 4;
        return padding == 0 ? value : value + "=".repeat(padding);
    }

    private JsonNode jsonAt(JsonNode root, String path) {
        if (root == null || !StringUtils.hasText(path)) {
            return MissingNode.getInstance();
        }
        String normalized = path.trim();
        if (normalized.startsWith("$.")) {
            normalized = normalized.substring(2);
        } else if (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        JsonNode cursor = root;
        for (String part : normalized.split("\\.")) {
            if (!StringUtils.hasText(part)) {
                continue;
            }
            cursor = cursor.path(part);
        }
        return cursor;
    }

    private Map<String, Object> authQueryParameters(Map<String, Object> sourceConfig) {
        Map<String, Object> auth = normalizedAuth(sourceConfig);
        if (!"apiKey".equalsIgnoreCase(firstText(auth, "provider")) || !"query".equalsIgnoreCase(firstText(auth, "location"))) {
            return Map.of();
        }
        String name = firstText(auth, "name");
        String value = resolveSecret(safeMap(sourceConfig.get("secrets")), firstText(auth, "valueRef"), "value");
        if (!StringUtils.hasText(name) || !StringUtils.hasText(value)) {
            throw new ApiHttpException("API_RUNTIME_AUTH", "API Key 配置不完整", null, 0);
        }
        return Map.of(name, value);
    }

    private String resolveSecret(Map<String, Object> secrets, String secretRef, String fallbackField) {
        if (StringUtils.hasText(secretRef)) {
            String direct = text(secrets.get(secretRef));
            if (StringUtils.hasText(direct)) {
                return direct;
            }
        }
        return text(secrets.get(fallbackField));
    }

    private byte[] readBody(InputStream inputStream, int maxResponseBytes, int attempts) throws IOException {
        try (InputStream in = inputStream; ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxResponseBytes, 8192))) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxResponseBytes) {
                    LOG.warn(
                        "event=api_response_too_large mode=buffered attempt={} bytes={} limit_bytes={} error_code=API_RUNTIME_RESPONSE_TOO_LARGE",
                        attempts,
                        total,
                        maxResponseBytes
                    );
                    throw new ApiHttpException(
                        "API_RUNTIME_RESPONSE_TOO_LARGE",
                        "API 响应超过最大字节限制: " + maxResponseBytes,
                        null,
                        attempts
                    );
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private void sleepBeforeRetry(Integer status, Optional<String> retryAfter, int attempts, Map<String, Object> retryPolicy)
        throws InterruptedException {
        Duration duration = status != null && status == 429
            ? parseRetryAfter(retryAfter).orElse(backoff(attempts, retryPolicy))
            : backoff(attempts, retryPolicy);
        sleeper.sleep(duration);
    }

    private Duration backoff(int attempts, Map<String, Object> retryPolicy) {
        long baseMillis = durationMillis(retryPolicy.get("baseBackoffMillis"), apiProperties.getRetry().getBaseBackoff());
        long maxMillis = durationMillis(
            firstPresent(retryPolicy, "maxBackoffMillis", "backoffCapMillis", "backoffCap"),
            apiProperties.getRetry().getBackoffCap()
        );
        long multiplier = Math.max(1L, 1L << Math.max(0, attempts - 1));
        return Duration.ofMillis(Math.min(maxMillis, baseMillis * multiplier));
    }

    private Optional<Duration> parseRetryAfter(Optional<String> retryAfter) {
        if (retryAfter.isEmpty() || !StringUtils.hasText(retryAfter.get())) {
            return Optional.empty();
        }
        try {
            long seconds = Long.parseLong(retryAfter.get().trim());
            return Optional.of(Duration.ofSeconds(Math.max(0L, seconds)));
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }

    private void applyRateLimit(String resourceId, Map<String, Object> rateLimit) throws InterruptedException {
        int requestsPerSecond = nonNegativeInt(rateLimit.get("requestsPerSecond"), apiProperties.getRateLimit().getDefaultRps());
        if (requestsPerSecond <= 0) {
            return;
        }
        int defaultBurst = Math.max(1, requestsPerSecond * apiProperties.getRateLimit().getBurstMultiplier());
        int burst = positiveInt(rateLimit.get("burst"), defaultBurst);
        String gateKey = resourceId + "|" + requestsPerSecond + "|" + burst;
        RateGate gate = rateGates.computeIfAbsent(gateKey, ignored -> new RateGate(requestsPerSecond, burst));
        Duration wait = gate.reserve();
        if (!wait.isZero() && !wait.isNegative()) {
            sleeper.sleep(wait);
        }
    }

    private Semaphore concurrencyGate(String resourceId, Map<String, Object> rateLimit) {
        int maxConcurrency = positiveInt(rateLimit.get("maxConcurrency"), apiProperties.getRateLimit().getMaxConcurrency());
        return concurrencyGates.computeIfAbsent(resourceId + "|" + maxConcurrency, ignored -> new Semaphore(maxConcurrency));
    }

    private URI buildUri(String baseUrl, String path, Map<String, Object> query) {
        String safeBase = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String safePath = StringUtils.hasText(path) ? path.trim() : "/";
        if (!safePath.startsWith("/")) {
            safePath = "/" + safePath;
        }
        StringBuilder uri = new StringBuilder(safeBase).append(safePath);
        if (query != null && !query.isEmpty()) {
            List<String> pairs = new ArrayList<>();
            query.forEach((key, value) -> {
                if (StringUtils.hasText(key) && value != null) {
                    pairs.add(urlEncode(key) + "=" + urlEncode(String.valueOf(value)));
                }
            });
            if (!pairs.isEmpty()) {
                uri.append(uri.indexOf("?") >= 0 ? "&" : "?").append(String.join("&", pairs));
            }
        }
        return URI.create(uri.toString());
    }

    private String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private boolean shouldRetry(int status) {
        return status == 429 || status >= 500;
    }

    private boolean isRedirect(int status) {
        return status >= 300 && status < 400;
    }

    private ApiHttpException statusException(int status, int attempts) {
        if (status == 401 || status == 403) {
            return new ApiHttpException("API_RUNTIME_AUTH", "API 鉴权失败: HTTP " + status, status, attempts);
        }
        if (status == 429) {
            return new ApiHttpException("API_RUNTIME_RATE_LIMIT", "API 触发限流: HTTP 429", status, attempts);
        }
        if (status >= 400 && status < 500) {
            return new ApiHttpException("API_RUNTIME_CLIENT", "API 客户端错误: HTTP " + status, status, attempts);
        }
        return new ApiHttpException("API_RUNTIME_SERVER", "API 服务端错误: HTTP " + status, status, attempts);
    }

    private List<Map<String, Object>> extractResources(Map<String, Object> sourceConfig) {
        Object raw = sourceConfig.get("resources");
        List<Map<String, Object>> resources = new ArrayList<>();
        if (raw instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                Map<String, Object> resource = safeMap(item);
                if (!resource.isEmpty()) {
                    resources.add(resource);
                }
            }
        }
        if (!resources.isEmpty()) {
            return resources;
        }
        Map<String, Object> single = safeMap(sourceConfig.get("resource"));
        if (!single.isEmpty()) {
            return List.of(single);
        }
        if (StringUtils.hasText(firstText(sourceConfig, "path"))) {
            return List.of(sourceConfig);
        }
        return List.of();
    }

    private Map<String, Object> mergedPolicy(Map<String, Object> sourceConfig, Map<String, Object> resource, String key) {
        Map<String, Object> merged = new LinkedHashMap<>(safeMap(sourceConfig.get(key)));
        merged.putAll(safeMap(resource.get(key)));
        return merged;
    }

    private void validateUri(URI uri, Map<String, Object> requestPolicy) {
        if (uri == null || !StringUtils.hasText(uri.getScheme()) || !StringUtils.hasText(uri.getHost())) {
            LOG.warn("event=api_url_blocked endpoint=- error_code=API_RUNTIME_BLOCKED_URL reason=invalid_uri");
            throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "API URL 无效", null, 0);
        }
        Map<String, Object> policy = safeMap(requestPolicy);
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            LOG.warn(
                "event=api_url_blocked endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=disallowed_scheme scheme={}",
                ApiDiagnosticLogSupport.safeEndpoint(uri),
                scheme
            );
            throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "API URL 仅允许 http/https", null, 0);
        }
        boolean allowHttp = bool(policy.get("allowHttp"), apiProperties.isAllowHttp());
        if ("http".equals(scheme) && !allowHttp) {
            LOG.warn(
                "event=api_url_blocked endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=http_disabled",
                ApiDiagnosticLogSupport.safeEndpoint(uri)
            );
            throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "API 明文 HTTP 默认禁止，请配置 allow-http", null, 0);
        }
        List<String> allowedHosts = allowedHosts(policy.get("allowedHosts"));
        if (allowedHosts.isEmpty()) {
            allowedHosts = apiProperties.getAllowedHosts();
        }
        if (!allowedHosts.isEmpty() && !hostAllowed(uri.getHost(), allowedHosts)) {
            LOG.warn(
                "event=api_url_blocked endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=host_not_allowed host={}",
                ApiDiagnosticLogSupport.safeEndpoint(uri),
                uri.getHost()
            );
            throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "API host 不在允许列表: " + uri.getHost(), null, 0);
        }
    }

    ResolvedTarget resolveTarget(String host) {
        return resolveTarget(host, null, Map.of());
    }

    ResolvedTarget resolveTarget(URI uri, Map<String, Object> sourceConfig) {
        return resolveTarget(uri.getHost(), uri, sourceConfig);
    }

    private ResolvedTarget resolveTarget(String host, URI uri, Map<String, Object> sourceConfig) {
        String safeEndpoint = ApiDiagnosticLogSupport.safeEndpoint(uri);
        if (!StringUtils.hasText(host)) {
            LOG.warn("event=api_target_resolve_failed host=- endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=empty_host", safeEndpoint);
            throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "API host 无效", null, 0);
        }
        if (sourceConfig.get(PINNED_PRIVATE_ORIGIN) instanceof ResolvedTarget pinned) {
            if (!sameOrigin(firstText(sourceConfig, "baseUrl"), uri)) {
                LOG.warn(
                    "event=api_target_resolve_failed host={} endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=private_cross_origin",
                    host,
                    safeEndpoint
                );
                throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "私网请求必须与托管连接的基础地址同源", null, 0);
            }
            return pinned;
        }
        final InetAddress[] addresses;
        try {
            addresses = hostAddressResolver.resolve(host);
        } catch (IOException ex) {
            LOG.warn(
                "event=api_target_resolve_failed host={} endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=dns_failed error_type={}",
                host,
                safeEndpoint,
                ApiDiagnosticLogSupport.exceptionTypeSummary(ex)
            );
            throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "API host DNS 解析失败", null, 0, ex);
        }
        if (addresses == null || addresses.length == 0) {
            LOG.warn("event=api_target_resolve_failed host={} endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=dns_empty", host, safeEndpoint);
            throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "API host DNS 未返回地址", null, 0);
        }
        if (!allowNonGlobalTargetsForTests) {
            boolean allPrivate = Arrays.stream(addresses).allMatch(this::isPrivateUnicast);
            boolean managedPrivate = allPrivate && apiProperties.getPrivateTargets().isEmpty()
                && StringUtils.hasText(firstText(sourceConfig, "sourceDataSourceId"));
            if (uri != null && (isApprovedPrivateTarget(uri) || managedPrivate)) {
                if (!allPrivate || !sameOrigin(firstText(sourceConfig, "baseUrl"), uri)) {
                    LOG.warn(
                        "event=api_target_resolve_failed host={} endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=private_origin_or_mixed_ip",
                        host,
                        safeEndpoint
                    );
                    throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "私网目标必须与连接同源且只解析到可用内网地址", null, 0);
                }
                if ("http".equalsIgnoreCase(uri.getScheme())
                    && !bool(safeMap(sourceConfig.get("requestPolicy")).get("allowHttp"), false)) {
                    LOG.warn(
                        "event=api_target_resolve_failed host={} endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=private_http_not_enabled",
                        host,
                        safeEndpoint
                    );
                    throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "私网明文 HTTP 必须在托管连接中启用", null, 0);
                }
            } else if (!Arrays.stream(addresses).allMatch(this::isGlobalUnicast)) {
                LOG.warn(
                    "event=api_target_resolve_failed host={} endpoint={} error_code=API_RUNTIME_BLOCKED_URL reason=unapproved_non_global_ip",
                    host,
                    safeEndpoint
                );
                throw new ApiHttpException("API_RUNTIME_BLOCKED_URL", "API host 解析到未经批准的非公网地址", null, 0);
            }
        }
        return new ResolvedTarget(host, addresses);
    }

    private boolean isApprovedPrivateTarget(URI uri) {
        String authority = uri.getHost() + ":" + effectivePort(uri);
        return apiProperties.getPrivateTargets().stream().anyMatch(authority::equalsIgnoreCase);
    }

    private boolean isPrivateUnicast(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length == 4 && address.isSiteLocalAddress()) {
            return true;
        }
        boolean sharedIpv4 = bytes.length == 4 && bytes[0] == 100 && (bytes[1] & 0xc0) == 0x40;
        boolean uniqueLocalIpv6 = bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
        if (!sharedIpv4 && !uniqueLocalIpv6) {
            return false;
        }
        String ip = address.getHostAddress();
        return RESERVED_INTERNAL_TARGETS.stream().noneMatch(reserved -> reserved.matches(ip));
    }

    private List<String> allowedHosts(Object raw) {
        List<String> hosts = new ArrayList<>();
        if (raw instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                String host = text(item);
                if (StringUtils.hasText(host)) {
                    hosts.add(host.toLowerCase(Locale.ROOT));
                }
            }
        } else {
            String text = text(raw);
            if (StringUtils.hasText(text)) {
                for (String item : text.split(",")) {
                    String host = item.trim();
                    if (StringUtils.hasText(host)) {
                        hosts.add(host.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        return List.copyOf(hosts);
    }

    private boolean hostAllowed(String host, List<String> allowedHosts) {
        if (!StringUtils.hasText(host)) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        for (String allowedHost : allowedHosts) {
            if (!StringUtils.hasText(allowedHost)) {
                continue;
            }
            String allowed = allowedHost.trim().toLowerCase(Locale.ROOT);
            if (allowed.equals(normalized)) {
                return true;
            }
            if (allowed.startsWith("*.") && normalized.endsWith(allowed.substring(1))) {
                return true;
            }
        }
        return false;
    }

    private boolean isGlobalUnicast(InetAddress address) {
        if (address == null
            || address.isAnyLocalAddress()
            || address.isLoopbackAddress()
            || address.isLinkLocalAddress()
            || address.isSiteLocalAddress()
            || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = Byte.toUnsignedInt(bytes[0]);
            int second = Byte.toUnsignedInt(bytes[1]);
            int third = Byte.toUnsignedInt(bytes[2]);
            if (first == 0 || first == 10 || first == 127 || first >= 224) {
                return false;
            }
            if (first == 100 && second >= 64 && second <= 127) {
                return false;
            }
            if (first == 169 && second == 254) {
                return false;
            }
            if (first == 172 && second >= 16 && second <= 31) {
                return false;
            }
            if (first == 192
                && ((second == 0 && third == 0)
                    || (second == 0 && third == 2)
                    || (second == 88 && third == 99)
                    || second == 168)) {
                return false;
            }
            if (first == 198 && (second == 18 || second == 19 || (second == 51 && third == 100))) {
                return false;
            }
            return !(first == 203 && second == 0 && third == 113);
        }
        if (bytes.length == 16) {
            int first = Byte.toUnsignedInt(bytes[0]);
            int second = Byte.toUnsignedInt(bytes[1]);
            // Unique-local addresses follow the private target policy.
            if ((first & 0xfe) == 0xfc) {
                return false;
            }
            // Only IPv6 global-unicast 2000::/3 is eligible. Exclude the
            // documentation-only 2001:db8::/32 range as well.
            if ((first & 0xe0) != 0x20) {
                return false;
            }
            return !(first == 0x20
                && second == 0x01
                && Byte.toUnsignedInt(bytes[2]) == 0x0d
                && Byte.toUnsignedInt(bytes[3]) == 0xb8);
        }
        return false;
    }

    private Object firstPresent(Map<String, Object> map, String... keys) {
        if (map == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            if (map.containsKey(key)) {
                return map.get(key);
            }
        }
        return null;
    }

    private Map<String, Object> safeMap(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null) {
                result.put(String.valueOf(key), item);
            }
        });
        return result;
    }

    private String firstText(Map<String, Object> map, String... keys) {
        if (map == null) {
            return null;
        }
        for (String key : keys) {
            String value = text(map.get(key));
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private boolean bool(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private int positiveInt(Object value, int defaultValue) {
        if (value instanceof Number number) {
            return number.intValue() > 0 ? number.intValue() : defaultValue;
        }
        if (value != null) {
            try {
                int parsed = Integer.parseInt(String.valueOf(value));
                return parsed > 0 ? parsed : defaultValue;
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    private int nonNegativeInt(Object value, int defaultValue) {
        if (value instanceof Number number) {
            return number.intValue() >= 0 ? number.intValue() : defaultValue;
        }
        if (value != null) {
            try {
                int parsed = Integer.parseInt(String.valueOf(value));
                return parsed >= 0 ? parsed : defaultValue;
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    private long durationMillis(Object value, Duration defaultValue) {
        long defaultMillis = defaultValue == null ? 1L : Math.max(1L, defaultValue.toMillis());
        if (value instanceof Number number) {
            return number.longValue() > 0 ? number.longValue() : defaultMillis;
        }
        if (value != null) {
            String text = String.valueOf(value).trim();
            try {
                long parsed = Long.parseLong(text);
                return parsed > 0 ? parsed : defaultMillis;
            } catch (NumberFormatException ignored) {
                try {
                    Duration parsed = Duration.parse(text);
                    return parsed.toMillis() > 0 ? parsed.toMillis() : defaultMillis;
                } catch (RuntimeException ignoredDuration) {
                    return defaultMillis;
                }
            }
        }
        return defaultMillis;
    }

    private int positiveBytes(Object value, int defaultValue) {
        if (value instanceof Number number) {
            return number.intValue() > 0 ? number.intValue() : defaultValue;
        }
        if (value != null) {
            String text = String.valueOf(value).trim();
            try {
                int parsed = Integer.parseInt(text);
                return parsed > 0 ? parsed : defaultValue;
            } catch (NumberFormatException ignored) {
                try {
                    long bytes = DataSize.parse(text).toBytes();
                    return bytes > 0 && bytes <= Integer.MAX_VALUE ? (int) bytes : defaultValue;
                } catch (RuntimeException ignoredDataSize) {
                    return defaultValue;
                }
            }
        }
        return defaultValue;
    }

    private String normalizeResourceId(String value) {
        if (!StringUtils.hasText(value)) {
            return "api_resource";
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
        return StringUtils.hasText(normalized) ? normalized : "api_resource";
    }

    private static final class RateGate {
        private final int requestsPerSecond;
        private final int burst;
        private double tokens;
        private long lastNanos;

        private RateGate(int requestsPerSecond, int burst) {
            this.requestsPerSecond = Math.max(1, requestsPerSecond);
            this.burst = Math.max(1, burst);
            this.tokens = this.burst;
            this.lastNanos = System.nanoTime();
        }

        private synchronized Duration reserve() {
            long now = System.nanoTime();
            if (now > lastNanos) {
                double refill = ((now - lastNanos) / 1_000_000_000D) * requestsPerSecond;
                tokens = Math.min(burst, tokens + refill);
                lastNanos = now;
            }
            if (tokens >= 1D) {
                tokens -= 1D;
                return Duration.ZERO;
            }
            double missing = 1D - tokens;
            long waitNanos = (long) Math.ceil((missing / requestsPerSecond) * 1_000_000_000D);
            tokens = 0D;
            lastNanos = now + waitNanos;
            return Duration.ofNanos(waitNanos);
        }
    }

    private record AuthenticatedRequest(
        HttpUriRequestBase request,
        CachedToken jwt,
        List<String> sentHeaderNames,
        String reqContentType,
        int requestBodyBytes,
        boolean hasOpmSig,
        String sigSource,
        String reqBodySha8,
        String authProvider,
        String tokenSource
    ) {}

    private record ResolvedToken(CachedToken token, String source) {}

    private record CachedToken(String token, Instant expiresAt) {}

    private record NextPage(URI uri, boolean explicitNextDriven) {}
}
