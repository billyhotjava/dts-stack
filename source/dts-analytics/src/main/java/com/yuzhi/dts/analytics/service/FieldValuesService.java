package com.yuzhi.dts.analytics.service;

import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.service.analysis.AnalysisForbiddenException;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
public class FieldValuesService {

    private final ExternalDatabaseDataSourceRegistry dataSourceRegistry;
    private final PlatformPermissionClient platformPermissionClient;
    private final AnalyticsDatabaseRepository databaseRepository;
    private final ScreenComplianceService screenComplianceService;
    private final boolean platformSourceEnabled;
    private AnalyticsSessionService sessionService;

    public FieldValuesService(ExternalDatabaseDataSourceRegistry dataSourceRegistry) {
        this(dataSourceRegistry, null, null, null, false);
    }

    @Autowired
    public FieldValuesService(
            ExternalDatabaseDataSourceRegistry dataSourceRegistry,
            @Nullable PlatformPermissionClient platformPermissionClient,
            @Nullable AnalyticsDatabaseRepository databaseRepository,
            @Nullable ScreenComplianceService screenComplianceService,
            @Value("${dts.analytics.screen-permission.platform-source-enabled:true}") boolean platformSourceEnabled) {
        this.dataSourceRegistry = dataSourceRegistry;
        this.platformPermissionClient = platformPermissionClient;
        this.databaseRepository = databaseRepository;
        this.screenComplianceService = screenComplianceService;
        this.platformSourceEnabled = platformSourceEnabled;
    }

    @Autowired(required = false)
    void setSessionService(AnalyticsSessionService sessionService) {
        this.sessionService = sessionService;
    }

    public List<String> distinctValues(long databaseId, String schema, String table, String column, int maxResults, @Nullable String search) throws SQLException {
        List<String> rlsPredicates = List.of();
        String maskingStrategy = null;
        if (platformSourceEnabled) {
            HttpServletRequest request = currentHttpRequest();
            String username = resolveUsername(request);
            if (platformPermissionClient == null || username == null) {
                throw new AnalysisForbiddenException("Access denied by platform dataset policy");
            }
            PlatformContext platformContext = request == null
                    ? new PlatformContext(null, null, null)
                    : PlatformContext.from(request);
            UUID platformSourceId = resolvePlatformSourceId(databaseId);
            PlatformPermissionClient.SourcePolicy policy = pullPolicyForTable(
                    username,
                    platformContext,
                    platformSourceId,
                    schema,
                    table);
            if (policy == null || !policy.authorized()) {
                throw new AnalysisForbiddenException(
                        "Access denied by platform dataset policy for table " + table);
            }
            if (!policy.bypassed() && policy.applyRls() && !policy.predicates().isEmpty()) {
                List<String> safePredicates = new ArrayList<>();
                for (String predicate : policy.predicates()) {
                    if (predicate == null || predicate.isBlank()) {
                        continue;
                    }
                    String safe = sanitizePredicate(predicate);
                    if (safe == null) {
                        throw new AnalysisForbiddenException("Unsafe RLS predicate rejected");
                    }
                    safePredicates.add(safe);
                }
                rlsPredicates = safePredicates;
            }
            maskingStrategy = ScreenComplianceService.resolvePlatformStrategy(policy, column);
            if ("NULL".equals(maskingStrategy)) {
                return List.of();
            }
        }

        String qualifiedTable = qualifyTable(schema, table);
        String col = quoteIdentifier(column);

        boolean hasSearch = search != null && !search.isBlank();

        StringBuilder sqlBuilder = new StringBuilder();
        sqlBuilder.append("SELECT DISTINCT ").append(col).append(" AS v FROM ").append(qualifiedTable)
                .append(" WHERE ").append(col).append(" IS NOT NULL");
        if (hasSearch) {
            sqlBuilder.append(" AND LOWER(CAST(").append(col).append(" AS VARCHAR)) LIKE LOWER(?)");
        }
        if (!rlsPredicates.isEmpty()) {
            sqlBuilder.append(" AND (").append(String.join(") AND (", rlsPredicates)).append(")");
        }
        String sql = sqlBuilder.toString();

        HikariDataSource dataSource = dataSourceRegistry.get(databaseId);
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            if (maxResults > 0) {
                statement.setMaxRows(maxResults);
            }
            if (hasSearch) {
                statement.setString(1, "%" + search.trim() + "%");
            }
            try (ResultSet rs = statement.executeQuery()) {
                LinkedHashSet<String> out = new LinkedHashSet<>();
                while (rs.next()) {
                    Object raw = rs.getObject(1);
                    if (raw == null) {
                        continue;
                    }
                    Object effective = maskingStrategy == null
                            ? raw
                            : (screenComplianceService != null
                                    ? screenComplianceService.applyPlatformStrategy(raw, maskingStrategy)
                                    : ScreenComplianceService.maskPlatformValue(raw, maskingStrategy));
                    if (effective == null) {
                        continue;
                    }
                    String v = effective.toString();
                    if (!v.isBlank()) {
                        out.add(v);
                    }
                }
                return new ArrayList<>(out);
            }
        }
    }

    private PlatformPermissionClient.SourcePolicy pullPolicyForTable(
            String username,
            PlatformContext platformContext,
            @Nullable UUID platformSourceId,
            @Nullable String schema,
            String tableName) {
        if (platformSourceId != null && schema != null && !schema.isBlank()) {
            String canonicalKey = "source:" + platformSourceId
                    + "/schema:" + normalizeAssetSegment(schema)
                    + "/table:" + normalizeAssetSegment(tableName);
            PlatformPermissionClient.SourcePolicy policy = platformPermissionClient.sourceReadPolicy(
                    username,
                    platformContext.roles(),
                    platformContext.dept(),
                    platformContext.classification(),
                    canonicalKey,
                    null);
            if (policy != null && !"NOT_RESOLVED".equals(policy.status())) {
                return policy;
            }
        }
        return platformPermissionClient.sourceReadPolicy(
                username,
                platformContext.roles(),
                platformContext.dept(),
                platformContext.classification(),
                tableName,
                null);
    }

    private UUID resolvePlatformSourceId(long databaseId) {
        if (databaseRepository == null || databaseId <= 0) {
            return null;
        }
        return databaseRepository.findById(databaseId)
                .map(AnalyticsDatabase::getPlatformDataSourceId)
                .orElse(null);
    }

    private String resolveUsername(@Nullable HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String headerUser = trimToNull(request.getHeader("X-DTS-User"));
        if (headerUser != null) {
            return headerUser;
        }
        if (sessionService != null) {
            AnalyticsUser user = sessionService.resolveUser(request).orElse(null);
            if (user != null) {
                String platformUsername = trimToNull(user.getPlatformUsername());
                if (platformUsername != null) {
                    return platformUsername;
                }
                return trimToNull(user.getEmail());
            }
        }
        return null;
    }

    private static HttpServletRequest currentHttpRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest();
        }
        return null;
    }

    private static String sanitizePredicate(@Nullable String expression) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        String trimmed = expression.trim();
        if (trimmed.contains(";") || trimmed.contains("--") || trimmed.contains("/*") || trimmed.contains("*/")) {
            return null;
        }
        return trimmed;
    }

    private static String normalizeAssetSegment(String value) {
        return value.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_.:-]+", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
    }

    private static String trimToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String qualifyTable(String schema, String table) {
        String t = quoteIdentifier(table);
        if (schema == null || schema.isBlank()) {
            return t;
        }
        return quoteIdentifier(schema) + "." + t;
    }

    private static String quoteIdentifier(String identifier) {
        if (identifier == null) {
            throw new IllegalArgumentException("Identifier cannot be null");
        }
        String escaped = identifier.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }
}

