package com.yuzhi.dts.ingestion.security;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Code-owned least-privilege policy for pairwise service credentials.
 *
 * <p>A configured token proves which service is calling; it does not grant that
 * service access to every authenticated endpoint. New service-to-service routes
 * must therefore be added here deliberately and reviewed together with their
 * controller authorization.</p>
 */
final class InternalServiceRequestPolicy {

    private static final Set<String> PLATFORM_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Pattern MODEL_INPUT_FACTS = Pattern.compile("^/internal/modeling/input-facts/[1-9][0-9]{0,18}$");
    private static final Pattern AIRFLOW_EXECUTION_READ = Pattern.compile(
        "^/internal/api-ingestion/executions/[A-Za-z0-9._:-]{1,128}$"
    );
    private static final Pattern AIRFLOW_SUBMISSION_CANCEL = Pattern.compile(
        "^/internal/api-ingestion/submissions/[1-9][0-9]{0,18}/cancel$"
    );

    private InternalServiceRequestPolicy() {}

    static Grant authorize(String serviceName, String method, String requestPath) {
        String service = normalizeService(serviceName);
        String verb = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        String path = normalizePath(requestPath);
        if (service == null || path == null) {
            return Grant.denied();
        }
        if (path.startsWith("/api/ingestion/internal/model-deletions")) {
            return "dts-platform".equals(service) && "POST".equals(verb) && "/api/ingestion/internal/model-deletions".equals(path)
                ? new Grant(true,service,false) : Grant.denied();
        }
        if (path.startsWith("/api/ingestion/internal/ods-migration")) {
            boolean validMigrationRoute =
                "/api/ingestion/internal/ods-migration/preview".equals(path) ||
                "/api/ingestion/internal/ods-migration/execute".equals(path) ||
                "/api/ingestion/internal/ods-migration/verify".equals(path);
            return "dts-platform".equals(service) && "POST".equals(verb) && validMigrationRoute
                ? new Grant(true, service, false)
                : Grant.denied();
        }
        if ("dts-platform".equals(service) && "GET".equals(verb) && MODEL_INPUT_FACTS.matcher(path).matches()) {
            return new Grant(true, service, false);
        }
        if (
            "dts-platform".equals(service) &&
            PLATFORM_METHODS.contains(verb) &&
            ("/api/ingestion".equals(path) || path.startsWith("/api/ingestion/"))
        ) {
            return new Grant(true, service, true);
        }
        if ("dts-admin".equals(service)) {
            boolean settings = path.matches("/api/infra/settings/(platform|addax|airflow|openmetadata|dbt)");
            boolean test = path.matches("/api/infra/settings/(platform|addax|airflow|openmetadata|dbt)/test");
            return (settings && ("GET".equals(verb) || "POST".equals(verb))) || (test && "POST".equals(verb))
                ? new Grant(true, service, true) : Grant.denied();
        }
        if ("dts-airflow".equals(service)) {
            boolean allowed =
                ("POST".equals(verb) && "/internal/api-ingestion/executions".equals(path)) ||
                ("POST".equals(verb) && "/internal/api-ingestion/scheduled-executions".equals(path)) ||
                ("POST".equals(verb) && "/internal/api-ingestion/submissions".equals(path)) ||
                ("POST".equals(verb) && AIRFLOW_SUBMISSION_CANCEL.matcher(path).matches()) ||
                ("GET".equals(verb) && AIRFLOW_EXECUTION_READ.matcher(path).matches());
            return allowed ? new Grant(true, service, false) : Grant.denied();
        }
        return Grant.denied();
    }

    private static String normalizeService(String serviceName) {
        if (serviceName == null || serviceName.isBlank()) {
            return null;
        }
        String normalized = serviceName.trim().toLowerCase(Locale.ROOT);
        return normalized.matches("[a-z0-9][a-z0-9-]{0,63}") ? normalized : null;
    }

    private static String normalizePath(String requestPath) {
        if (requestPath == null || requestPath.isBlank()) {
            return null;
        }
        String path = requestPath.trim();
        if (
            !path.startsWith("/") ||
            path.contains("//") ||
            path.contains("..") ||
            path.indexOf(';') >= 0 ||
            path.indexOf('\\') >= 0 ||
            path.indexOf('%') >= 0
        ) {
            return null;
        }
        return path;
    }

    record Grant(boolean allowed, String serviceName, boolean forwardedIdentityAllowed) {
        static Grant denied() {
            return new Grant(false, null, false);
        }
    }
}
