package com.yuzhi.dts.platform.security;

import com.yuzhi.dts.platform.config.PlatformInboundServiceAuthProperties;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.services.SvcTokenAuthService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpMethod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Injects an authenticated service principal when trusted services call platform APIs.
 * <p>
 * 注入逻辑:
 * <ol>
 *   <li>X-DTS-Service header 必须在 trustedServices Map keys 内,否则拒绝;</li>
 *   <li>X-DTS-Service-Token header 必须存在,且与 trustedServices.get(serviceName) 完全相等,
 *       或者通过 {@link SvcTokenAuthService#authenticateService} 命中数据库中动态颁发的 svc_token,缺一不注入。</li>
 * </ol>
 * 认证通过后只授予服务专用 authority,具体端点再按 service principal 收敛授权。
 */
public class ServiceDependencyAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ServiceDependencyAuthenticationFilter.class);
    private static final String SERVICE_HEADER = "X-DTS-Service";
    private static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";
    private static final String AIRFLOW_PLAN_EXECUTION_PREFIX = "/api/internal/modeling/execution-bindings/";
    private static final String UUID_PATH_SEGMENT = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern AIRFLOW_PLAN_RUN_READ_PATH = Pattern.compile(
        AIRFLOW_PLAN_EXECUTION_PREFIX + "run-groups/" + UUID_PATH_SEGMENT + "(?:/control|/recovery/" + UUID_PATH_SEGMENT + ")"
    );

    private final PlatformInboundServiceAuthProperties authProperties;
    private final SvcTokenAuthService svcTokenAuthService;

    public ServiceDependencyAuthenticationFilter(PlatformInboundServiceAuthProperties authProperties) {
        this(authProperties, null);
    }

    public ServiceDependencyAuthenticationFilter(
        PlatformInboundServiceAuthProperties authProperties,
        SvcTokenAuthService svcTokenAuthService
    ) {
        this.authProperties = authProperties;
        this.svcTokenAuthService = svcTokenAuthService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
        throws ServletException, IOException {
        Authentication current = SecurityContextHolder.getContext().getAuthentication();
        boolean authenticated = current != null && current.isAuthenticated() && !(current instanceof AnonymousAuthenticationToken);
        if (!authenticated) {
            String serviceName = resolveServiceName(request);
            if (serviceName != null) {
                UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                    "service:" + serviceName,
                    null,
                    List.of(new SimpleGrantedAuthority(AuthoritiesConstants.SERVICE_INTERNAL))
                );
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
                log.debug("Authenticated internal service call as {}", serviceName);
            }
        }
        filterChain.doFilter(request, response);
    }

    private String resolveServiceName(HttpServletRequest request) {
        if (authProperties == null || !authProperties.isEnabled()) {
            return null;
        }
        String declared = request.getHeader(SERVICE_HEADER);
        if (!StringUtils.hasText(declared)) {
            return null;
        }
        if (!authProperties.isTrustedServiceName(declared)) {
            log.warn("event=service_auth_denied service={} reason=service_unknown", declared.trim());
            return null;
        }
        String canonical = authProperties.canonicalServiceName(declared);
        if (!isServicePathAllowed(canonical, request)) {
            log.warn(
                "event=service_auth_denied service={} method={} path={} reason=endpoint_not_allowed",
                canonical,
                request.getMethod(),
                request.getRequestURI()
            );
            return null;
        }

        String suppliedToken = request.getHeader(SERVICE_TOKEN_HEADER);
        if (!StringUtils.hasText(suppliedToken)) {
            log.warn("event=service_auth_denied service={} reason=token_missing", canonical);
            return null;
        }
        String trimmedToken = suppliedToken.trim();
        String expected = authProperties.resolveExpectedToken(canonical);
        if (StringUtils.hasText(expected) && expected.trim().equals(trimmedToken)) {
            return canonical;
        }
        if (svcTokenAuthService != null && svcTokenAuthService.authenticateService(trimmedToken, canonical) != null) {
            return canonical;
        }
        log.warn("event=service_auth_denied service={} reason=token_mismatch", canonical);
        return null;
    }

    private boolean isServicePathAllowed(String serviceName, HttpServletRequest request) {
        if (!StringUtils.hasText(serviceName) || request == null) {
            return false;
        }
        String method = request.getMethod();
        String path = request.getRequestURI();
        String service = serviceName.trim().toLowerCase(java.util.Locale.ROOT);
        if ("dts-ingestion".equals(service)) {
            return isGetRuntimeDetail(method, path)
                || isGetOdsTemplate(method, path)
                || isPost(method, path, "/api/internal/modeling/model-specs/existence")
                || ("DELETE".equals(method) && path.matches("/api/catalog/lineage/ingestion-tasks/[1-9][0-9]*/receipt"))
                || isPost(method, path, "/api/internal/modeling/ingestion-targets/validate")
                || isPost(method, path, "/api/internal/modeling/ingestion-targets/resolve-current")
                || isPost(method, path, "/api/internal/modeling/ingestion-targets/structure-policy")
                || isPost(method, path, "/api/internal/rollback-invalidation/completions")
                || isPost(method, path, "/api/governance/quality/pre-check")
                || isPost(method, path, "/api/governance/quality/runs")
                || isPost(method, path, "/api/catalog/lineage/ingestion-executions")
                || isPost(method, path, "/api/internal/lineage/openlineage");
        }
        if ("dts-analytics".equals(service)) {
            return isGet(method, path, "/api/infra/data-sources")
                || isGet(method, path, "/api/infra/data-source-selections")
                || isGetInfraDataSourceDetail(method, path)
                || isGetRuntimeDetail(method, path)
                || isAnalyticsDatasetContract(method, path)
                || isPost(method, path, "/api/internal/indicators/plan")
                || isPut(method, path, "/api/internal/reports/registrations")
                || isAnalyticsAssetPermission(method, path)
                || isAnalyticsClassificationConsumer(method, path);
        }
        if ("dts-airflow".equals(service)) {
            return isAirflowProfileLease(method, path)
                || isAirflowMaterializationRunGroup(method, path)
                || isAirflowPlanExecution(method, path)
                || isPost(method, path, "/api/etl/dbt/models/sync")
                || isPost(
                    method,
                    path,
                    "/api/internal/modeling/materialization/runtime-specs/consume"
                );
        }
        if ("dts-dataservice".equals(service)) {
            return isGet(method, path, DATA_API_PREFIX + "catalog")
                || isDataApiQuery(method, path)
                || isInternalMetadataQuery(method, path)
                || isInternalDictQuery(method, path)
                || isPut(method, path, "/api/internal/workbench/external-todos")
                || isGet(method, path, "/api/internal/workbench/external-todos");
        }
        if ("dts-admin".equals(service)) {
            return isPost(method, path, "/api/internal/asset-permission/sessions/revoke-user")
                || isGet(method, path, "/api/internal/modeling/ods-template-migrations/preview")
                || isPost(method, path, "/api/internal/modeling/ods-template-migrations/execute")
                || isGet(method, path, "/api/internal/modeling/ods-template-migrations/verify")
                || isInternalBackupCallback(method, path)
                || isPut(method, path, "/api/internal/workbench/external-todos")
                || isInternalComputePath(method, path);
        }
        if ("dts-jupyterhub".equals(service)) {
            return isPost(method, path, "/api/internal/notebooks/allocations/verify");
        }
        return false;
    }

    private boolean isInternalComputePath(String method, String path) {
        if (path == null || !path.startsWith("/api/internal/compute/")) {
            return false;
        }
        return HttpMethod.GET.matches(method) || HttpMethod.POST.matches(method) || HttpMethod.PUT.matches(method);
    }

    private static final String DATA_API_PREFIX = "/api/internal/data-api/v1/";

    /** {@code POST /api/internal/data-api/v1/<code>/query|batch|write}. */
    private boolean isDataApiQuery(String method, String path) {
        if (!HttpMethod.POST.matches(method) || path == null || !path.startsWith(DATA_API_PREFIX)) {
            return false;
        }
        String remainder = path.substring(DATA_API_PREFIX.length());
        int slash = remainder.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        String action = remainder.substring(slash + 1);
        return "query".equals(action) || "batch".equals(action) || "write".equals(action);
    }

    private boolean isInternalMetadataQuery(String method, String path) {
        if (!HttpMethod.GET.matches(method) || path == null) {
            return false;
        }
        if ("/api/internal/metadata/v1/assets".equals(path)) {
            return true;
        }
        return path.matches("/api/internal/metadata/v1/assets/" + UUID_PATH_SEGMENT + "/columns");
    }

    private boolean isInternalDictQuery(String method, String path) {
        if (!HttpMethod.GET.matches(method) || path == null) {
            return false;
        }
        if ("/api/internal/dict/v1/codes".equals(path)) {
            return true;
        }
        if (!path.startsWith("/api/internal/dict/v1/codes/") || !path.endsWith("/items")) {
            return false;
        }
        String middle = path.substring("/api/internal/dict/v1/codes/".length(), path.length() - "/items".length());
        return !middle.isEmpty() && !middle.contains("/");
    }

    private boolean isInternalBackupCallback(String method, String path) {
        return HttpMethod.POST.matches(method)
            && path != null
            && path.matches("/api/internal/security/backups/plans/" + UUID_PATH_SEGMENT + "/runs");
    }

    private boolean isAirflowProfileLease(String method, String path) {
        String prefix =
            "/api/internal/modeling/materialization/profile-leases/";
        if (path == null || !path.startsWith(prefix)) {
            return false;
        }
        String remainder = path.substring(prefix.length());
        String leaseId;
        if (HttpMethod.POST.matches(method)) {
            String action = remainder.endsWith("/consume")
                ? "/consume"
                : remainder.endsWith("/renew")
                    ? "/renew"
                    : null;
            if (action == null) {
                return false;
            }
            leaseId = remainder.substring(
                0,
                remainder.length() - action.length()
            );
        } else if (HttpMethod.DELETE.matches(method)) {
            leaseId = remainder;
        } else {
            return false;
        }
        if (leaseId.contains("/")) {
            return false;
        }
        try {
            return java.util.UUID
                .fromString(leaseId)
                .toString()
                .equals(leaseId);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private boolean isAirflowPlanExecution(
        String method,
        String path
    ) {
        if (path == null) {
            return false;
        }
        if (HttpMethod.GET.matches(method)) {
            return AIRFLOW_PLAN_RUN_READ_PATH.matcher(path).matches();
        }
        if (!HttpMethod.POST.matches(method)) {
            return false;
        }
        if (
            path.equals(
                AIRFLOW_PLAN_EXECUTION_PREFIX + "runtime-specs/consume"
            )
        ) {
            return true;
        }
        if (!path.startsWith(AIRFLOW_PLAN_EXECUTION_PREFIX)) return false;
        String remainder = path.substring(AIRFLOW_PLAN_EXECUTION_PREFIX.length());
        String id;
        if (remainder.startsWith("run-groups/")) {
            String runRemainder = remainder.substring(
                "run-groups/".length()
            );
            int runSeparator = runRemainder.indexOf('/');
            if (
                runSeparator < 1 ||
                runSeparator != runRemainder.lastIndexOf('/')
            ) {
                return false;
            }
            id = runRemainder.substring(0, runSeparator);
            String action = runRemainder.substring(runSeparator + 1);
            if (
                !"sync-probe".equals(action) &&
                !"finalize".equals(action)
            ) {
                return false;
            }
        } else {
            String suffix = "/scheduled-runs/open";
            if (!remainder.endsWith(suffix)) return false;
            id = remainder.substring(
                0,
                remainder.length() - suffix.length()
            );
            if (id.isEmpty() || id.contains("/")) return false;
        }
        try {
            java.util.UUID.fromString(id);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private boolean isAirflowMaterializationRunGroup(
        String method,
        String path
    ) {
        if (!HttpMethod.POST.matches(method) || path == null) {
            return false;
        }
        String prefix =
            "/api/internal/modeling/materialization/run-groups/";
        if (!path.startsWith(prefix)) {
            return false;
        }
        String remainder = path.substring(prefix.length());
        int separator = remainder.indexOf('/');
        if (
            separator < 1 ||
            separator != remainder.lastIndexOf('/')
        ) {
            return false;
        }
        String groupId = remainder.substring(0, separator);
        String action = remainder.substring(separator + 1);
        if (
            !"sync-probe".equals(action) &&
            !"finalize".equals(action)
        ) {
            return false;
        }
        try {
            java.util.UUID.fromString(groupId);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private boolean isAnalyticsAssetPermission(String method, String path) {
        return isPost(method, path, "/api/internal/asset-permission/check")
            || isPost(method, path, "/api/internal/v1/asset-permission/policy")
            || isPost(method, path, "/api/internal/asset-permission/batch-check")
            || isPost(method, path, "/api/internal/asset-permission/accessible-ids")
            || isPost(method, path, "/api/internal/asset-permission/ownership")
            || isPost(method, path, "/api/internal/asset-permission/screen-scope")
            || isGet(method, path, "/api/internal/asset-permission/grants")
            || isPost(method, path, "/api/internal/asset-permission/grants")
            || isDelete(method, path, "/api/internal/asset-permission/grants/by-asset")
            || isDeleteAnalyticsGrant(method, path);
    }

    private boolean isAnalyticsClassificationConsumer(String method, String path) {
        return isPost(method, path, "/api/catalog/classifications/consumers/derive")
            || isPost(method, path, "/api/catalog/classifications/consumers/sql-sources")
            || isGet(method, path, "/api/catalog/classifications/consumers/guard")
            || isPost(method, path, "/api/catalog/classifications/consumers/access-bindings")
            || isGet(method, path, "/api/catalog/classifications/consumers/access-bindings/guard")
            || isPost(method, path, "/api/catalog/classifications/consumers/exports/seal");
    }

    private boolean isAnalyticsDatasetContract(String method, String path) {
        if (!HttpMethod.GET.matches(method) || path == null) {
            return false;
        }
        String prefix = "/api/internal/analysis-datasets/";
        if (!path.startsWith(prefix)) {
            return false;
        }
        String[] segments = path.substring(prefix.length()).split("/", -1);
        if (segments.length != 3 || !"versions".equals(segments[1])) {
            return false;
        }
        try {
            java.util.UUID datasetId = java.util.UUID.fromString(segments[0]);
            if (!datasetId.toString().equalsIgnoreCase(segments[0]) || !segments[2].matches("[1-9][0-9]*")) {
                return false;
            }
            return Long.parseLong(segments[2]) > 0;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private boolean isDeleteAnalyticsGrant(String method, String path) {
        return HttpMethod.DELETE.matches(method)
            && path != null
            && path.startsWith("/api/internal/asset-permission/grants/")
            && !path.endsWith("/by-asset");
    }

    private boolean isGetRuntimeDetail(String method, String path) {
        return HttpMethod.GET.matches(method)
            && path != null
            && path.startsWith("/api/infra/data-sources/")
            && path.endsWith("/runtime-detail");
    }

    private boolean isGetOdsTemplate(String method, String path) {
        if (!HttpMethod.GET.matches(method) || path == null) {
            return false;
        }
        String base = "/api/internal/modeling/ods-templates";
        if (base.equals(path)) {
            return true;
        }
        if (!path.startsWith(base + "/")) {
            return false;
        }
        String remainder = path.substring(base.length() + 1);
        if (remainder.isEmpty()) {
            return false;
        }
        if (remainder.endsWith("/diff")) {
            String key = remainder.substring(0, remainder.length() - "/diff".length());
            return !key.isEmpty() && !key.contains("/");
        }
        return !remainder.contains("/");
    }

    private boolean isGetInfraDataSourceDetail(String method, String path) {
        return HttpMethod.GET.matches(method)
            && path != null
            && path.startsWith("/api/infra/data-sources/")
            && path.endsWith("/detail");
    }

    private boolean isGet(String method, String path, String expectedPath) {
        return HttpMethod.GET.matches(method) && expectedPath.equals(path);
    }

    private boolean isPost(String method, String path, String expectedPath) {
        return HttpMethod.POST.matches(method) && expectedPath.equals(path);
    }

    private boolean isPut(String method, String path, String expectedPath) {
        return HttpMethod.PUT.matches(method) && expectedPath.equals(path);
    }

    private boolean isDelete(String method, String path, String expectedPath) {
        return HttpMethod.DELETE.matches(method) && expectedPath.equals(path);
    }
}
