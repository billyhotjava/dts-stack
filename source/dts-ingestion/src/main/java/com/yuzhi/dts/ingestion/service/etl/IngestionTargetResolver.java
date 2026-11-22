package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.etl.api.ApiConnectorTypes;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Unified target-table identity resolver across Database, API and File ingestion tasks.
 */
@Component
public class IngestionTargetResolver {

    public static final String DEFAULT_SCHEMA = "public";
    public static final String DEFAULT_DATASOURCE = "default";
    public static final String FORBIDDEN_SYSTEM_CODE = "INGESTION_TARGET_FORBIDDEN_SYSTEM";
    public static final String FORBIDDEN_DERIVED_CODE = "INGESTION_TARGET_FORBIDDEN_DERIVED";

    private static final Set<String> FORBIDDEN_SCHEMAS = Set.of(
        "pg_catalog",
        "information_schema",
        "pg_toast",
        "pg_temp",
        "dts_platform",
        "dts_ingestion",
        "dts_admin",
        "airflow",
        "openmetadata",
        "keycloak"
    );

    private static final Set<String> FORBIDDEN_INTERNAL_TABLES = Set.of(
        "dts_api_ingestion_checkpoint",
        "dts_api_commit_receipt",
        "dts_file_scope_ledger"
    );

    private static final Pattern API_SLUG_NON_ALNUM = Pattern.compile("[^a-z0-9_]+");

    private final PlatformInfraClient platformInfraClient;

    public IngestionTargetResolver() {
        this(null);
    }

    @Autowired
    public IngestionTargetResolver(PlatformInfraClient platformInfraClient) {
        this.platformInfraClient = platformInfraClient;
    }

    public record ResolvedTarget(
        String effectiveDataSourceId,
        String database,
        String effectiveSchema,
        String tableName
    ) {
        public String qualifiedName() {
            return effectiveSchema + "." + tableName;
        }

        public String physicalKey() {
            return effectiveDataSourceId + "|" + effectiveSchema + "." + tableName;
        }

        public UUID dataSourceUuid() {
            if (!StringUtils.hasText(effectiveDataSourceId)) {
                return null;
            }
            try {
                return UUID.fromString(effectiveDataSourceId.trim());
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
    }

    public List<ResolvedTarget> resolveTaskTargets(IngestionTask task) {
        if (task == null) {
            return List.of();
        }
        return resolveTargets(
            task.getSourceType(),
            task.getSourceConfig(),
            task.getDestinationConfig(),
            task.getTableMapping(),
            null
        );
    }

    public List<ResolvedTarget> resolveSnapshotTargets(JsonNode taskSnapshot) {
        if (taskSnapshot == null || !taskSnapshot.isObject()) {
            return List.of();
        }
        return resolveTargets(
            taskSnapshot.path("sourceType").asText(null),
            taskSnapshot.get("sourceConfig"),
            taskSnapshot.get("destinationConfig"),
            taskSnapshot.get("tableMapping"),
            null
        );
    }

    public List<ResolvedTarget> resolveTargets(
        String sourceType,
        JsonNode sourceConfig,
        JsonNode destinationConfig,
        JsonNode tableMapping,
        String overrideDataSourceId
    ) {
        String effectiveDs = resolveEffectiveDataSourceId(destinationConfig, overrideDataSourceId);
        String defaultSchema = resolveEffectiveSchema(destinationConfig);
        String database = resolveDatabaseName(destinationConfig);

        Set<ResolvedTarget> targets = new LinkedHashSet<>();

        // 1. Legacy modelTarget binding (read-only fallback during upgrade transition)
        if (destinationConfig != null && destinationConfig.path("modelTarget").isObject()) {
            JsonNode bound = destinationConfig.path("modelTarget");
            String boundDs = firstText(bound, "dataSourceId");
            String boundDb = firstText(bound, "databaseName");
            String boundSchema = normalizeIdentifier(firstText(bound, "schemaName"), defaultSchema);
            String boundTable = normalizeIdentifier(firstText(bound, "tableName"), null);
            if (StringUtils.hasText(boundTable)) {
                targets.add(new ResolvedTarget(
                    StringUtils.hasText(boundDs) ? boundDs : effectiveDs,
                    StringUtils.hasText(boundDb) ? boundDb : database,
                    boundSchema,
                    boundTable
                ));
            }
        }

        // 2. Managed file landing target
        if (sourceConfig != null && sourceConfig.path("_fileLanding").isObject()) {
            addParsedTarget(targets, effectiveDs, database, defaultSchema,
                sourceConfig.path("_fileLanding").path("targetTable").asText(null));
        }

        // 3. Explicit tableMapping
        if (tableMapping != null && tableMapping.isArray()) {
            for (JsonNode item : tableMapping) {
                if (item != null && item.isObject()) {
                    addParsedTarget(targets, effectiveDs, database, defaultSchema, item.path("target").asText(null));
                }
            }
        }

        // 4. API source resources
        if (isApiSource(sourceType, sourceConfig) && sourceConfig != null) {
            extractApiTargets(targets, effectiveDs, database, defaultSchema, sourceConfig);
        }

        // 5. destinationConfig.table & destinationConfig.connection[].table
        if (destinationConfig != null && destinationConfig.isObject()) {
            addNodeTargets(targets, effectiveDs, database, defaultSchema, destinationConfig.get("table"));
            JsonNode connection = destinationConfig.get("connection");
            if (connection != null) {
                if (connection.isArray()) {
                    for (JsonNode conn : connection) {
                        addNodeTargets(targets, effectiveDs, database, defaultSchema, conn.get("table"));
                    }
                } else if (connection.isObject()) {
                    addNodeTargets(targets, effectiveDs, database, defaultSchema, connection.get("table"));
                }
            }
        }

        return List.copyOf(targets);
    }

    public ResolvedTarget resolveExplicitTarget(
        String rawTarget,
        String explicitSchema,
        String explicitDatabase,
        String explicitDataSourceId,
        JsonNode destinationConfig
    ) {
        String effectiveDs = resolveEffectiveDataSourceId(destinationConfig, explicitDataSourceId);
        String defaultSchema = StringUtils.hasText(explicitSchema)
            ? normalizeIdentifier(explicitSchema, DEFAULT_SCHEMA)
            : resolveEffectiveSchema(destinationConfig);
        String database = StringUtils.hasText(explicitDatabase)
            ? explicitDatabase.trim()
            : resolveDatabaseName(destinationConfig);
        return parseQualifiedTarget(rawTarget, effectiveDs, database, defaultSchema);
    }

    public ResolvedTarget parseQualifiedTarget(
        String rawTarget,
        String effectiveDataSourceId,
        String database,
        String defaultSchema
    ) {
        if (!StringUtils.hasText(rawTarget)) {
            return null;
        }
        String trimmed = rawTarget.trim();
        if (trimmed.contains("${")) {
            return null;
        }
        String[] split = splitQualifiedTable(trimmed);
        String schema;
        String table;
        if (split.length >= 2) {
            schema = normalizeIdentifier(split[split.length - 2], defaultSchema);
            table = normalizeIdentifier(split[split.length - 1], null);
        } else {
            schema = normalizeIdentifier(defaultSchema, DEFAULT_SCHEMA);
            table = normalizeIdentifier(split[0], null);
        }
        if (!StringUtils.hasText(table)) {
            return null;
        }
        return new ResolvedTarget(
            StringUtils.hasText(effectiveDataSourceId) ? effectiveDataSourceId.trim() : resolveDefaultDataSourceId(),
            database,
            StringUtils.hasText(schema) ? schema : DEFAULT_SCHEMA,
            table
        );
    }

    public String resolveEffectiveDataSourceId(JsonNode destinationConfig, String overrideDataSourceId) {
        if (StringUtils.hasText(overrideDataSourceId)) {
            return overrideDataSourceId.trim();
        }
        if (destinationConfig != null && destinationConfig.isObject()) {
            for (String key : List.of("targetDataSourceId", "destinationDataSourceId", "dataSourceId")) {
                String value = firstText(destinationConfig, key);
                if (StringUtils.hasText(value)) {
                    return value;
                }
            }
            if (destinationConfig.path("modelTarget").isObject()) {
                String boundDs = firstText(destinationConfig.path("modelTarget"), "dataSourceId");
                if (StringUtils.hasText(boundDs)) {
                    return boundDs;
                }
            }
        }
        String defaultLake = resolveDefaultDataSourceId();
        if (!DEFAULT_DATASOURCE.equals(defaultLake)) {
            return defaultLake;
        }
        if (destinationConfig != null && destinationConfig.isObject()) {
            String jdbcUrl = firstText(destinationConfig, "jdbcUrl");
            if (StringUtils.hasText(jdbcUrl)) {
                return "jdbc:" + sha256Hex(jdbcUrl.split("[?;]", 2)[0].toLowerCase(Locale.ROOT)).substring(0, 16);
            }
        }
        return DEFAULT_DATASOURCE;
    }

    public String resolveDefaultDataSourceId() {
        if (platformInfraClient != null) {
            String resolved = platformInfraClient.resolveDefaultLakeDataSourceId();
            if (StringUtils.hasText(resolved)) {
                return resolved.trim();
            }
        }
        return DEFAULT_DATASOURCE;
    }

    public static String resolveEffectiveSchema(JsonNode destinationConfig) {
        if (destinationConfig != null && destinationConfig.isObject()) {
            String schema = firstText(destinationConfig, "schema");
            if (StringUtils.hasText(schema)) {
                return normalizeIdentifier(schema, DEFAULT_SCHEMA);
            }
        }
        return DEFAULT_SCHEMA;
    }

    public static String resolveDatabaseName(JsonNode destinationConfig) {
        if (destinationConfig != null && destinationConfig.isObject()) {
            String db = firstText(destinationConfig, "database", "db");
            if (StringUtils.hasText(db)) {
                return db;
            }
            String jdbcUrl = firstText(destinationConfig, "jdbcUrl");
            if (StringUtils.hasText(jdbcUrl)) {
                return extractDatabaseFromJdbcUrl(jdbcUrl);
            }
        }
        return null;
    }

    public static String extractDatabaseFromJdbcUrl(String jdbcUrl) {
        if (!StringUtils.hasText(jdbcUrl)) {
            return null;
        }
        String withoutParams = jdbcUrl.trim().split("[?;]", 2)[0];
        int slash = withoutParams.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < withoutParams.length()) {
            String db = withoutParams.substring(slash + 1).trim();
            return StringUtils.hasText(db) ? db : null;
        }
        return null;
    }

    /**
     * PostgreSQL identifier normalization: unquoted identifiers fold to lowercase; double-quoted
     * identifiers preserve case with outer quotes unescaped.
     */
    public static String normalizeIdentifier(String raw, String fallback) {
        if (!StringUtils.hasText(raw)) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            String unquoted = trimmed.substring(1, trimmed.length() - 1).replace("\"\"", "\"");
            return StringUtils.hasText(unquoted) ? unquoted : fallback;
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    public static boolean isForbiddenSystemOrInternal(String schema, String table) {
        String normalizedSchema = normalizeIdentifier(schema, DEFAULT_SCHEMA);
        String lowerSchema = normalizedSchema == null ? DEFAULT_SCHEMA : normalizedSchema.toLowerCase(Locale.ROOT);
        if (FORBIDDEN_SCHEMAS.contains(lowerSchema)
            || lowerSchema.startsWith("pg_temp_")
            || lowerSchema.startsWith("pg_toast_temp_")) {
            return true;
        }
        String normalizedTable = normalizeIdentifier(table, null);
        if (!StringUtils.hasText(normalizedTable)) {
            return false;
        }
        String lowerTable = normalizedTable.toLowerCase(Locale.ROOT);
        return lowerTable.startsWith("_dts_")
            || lowerTable.startsWith("dbt_")
            || FORBIDDEN_INTERNAL_TABLES.contains(lowerTable);
    }

    public static String forbiddenSystemOrInternalReason(String schema, String table) {
        String qualified = normalizeIdentifier(schema, DEFAULT_SCHEMA) + "." + normalizeIdentifier(table, table);
        return FORBIDDEN_SYSTEM_CODE + "：目标表 " + qualified + " 属于系统 Schema 或平台内部表，不能作为接入落地目标";
    }

    public static void requireNotSystemOrInternal(String schema, String table) {
        if (isForbiddenSystemOrInternal(schema, table)) {
            throw new IllegalStateException(forbiddenSystemOrInternalReason(schema, table));
        }
    }

    public static String forbiddenDerivedReason(String schema, String table) {
        String qualified = normalizeIdentifier(schema, DEFAULT_SCHEMA) + "." + normalizeIdentifier(table, table);
        return FORBIDDEN_DERIVED_CODE + "：目标表 " + qualified + " 由模型构建产生，不能作为接入落地目标";
    }

    public static String resolveSourceKind(String sourceType, JsonNode sourceConfig) {
        if (isApiSource(sourceType, sourceConfig)) {
            return "API";
        }
        if (isFileSource(sourceType, sourceConfig)) {
            return "FILE";
        }
        return "DATABASE";
    }

    public static boolean isApiSource(String sourceType, JsonNode sourceConfig) {
        if (ApiConnectorTypes.isApiSourceType(sourceType)) {
            return true;
        }
        if (sourceConfig != null && sourceConfig.isObject()) {
            String connector = firstText(sourceConfig, "connectorType", "readerType");
            return ApiConnectorTypes.isApiSourceType(connector);
        }
        return false;
    }

    public static boolean isFileSource(String sourceType, JsonNode sourceConfig) {
        if (sourceConfig != null && sourceConfig.path("_fileLanding").isObject()) {
            return true;
        }
        if (!StringUtils.hasText(sourceType)) {
            return false;
        }
        String lower = sourceType.trim().toLowerCase(Locale.ROOT);
        return lower.contains("file") || lower.contains("excel") || lower.contains("csv")
            || lower.contains("txt") || lower.contains("jsonreader");
    }

    private void extractApiTargets(
        Set<ResolvedTarget> out,
        String effectiveDs,
        String database,
        String defaultSchema,
        JsonNode sourceConfig
    ) {
        String prefix = firstText(sourceConfig, "tablePrefix");
        String sourceSystem = firstText(sourceConfig, "sourceSystem");
        JsonNode resources = sourceConfig.get("resources");
        if (resources == null || !resources.isArray()) {
            return;
        }
        for (JsonNode res : resources) {
            if (res == null) continue;
            if (res.isTextual()) {
                String resId = res.asText();
                addParsedTarget(out, effectiveDs, database, defaultSchema,
                    defaultApiTargetTable(sourceSystem, prefix, resId));
                continue;
            }
            if (!res.isObject()) continue;
            String explicit = firstText(res, "targetTable", "target_table", "table");
            if (StringUtils.hasText(explicit)) {
                addParsedTarget(out, effectiveDs, database, defaultSchema, explicit);
            } else {
                String resId = firstText(res, "id", "resourceId", "name");
                if (StringUtils.hasText(resId)) {
                    addParsedTarget(out, effectiveDs, database, defaultSchema,
                        defaultApiTargetTable(sourceSystem, prefix, resId));
                }
            }
        }
    }

    private static String defaultApiTargetTable(String sourceSystem, String prefix, String resourceId) {
        if (!StringUtils.hasText(resourceId)) {
            return null;
        }
        String resSlug = sanitizeSlug(resourceId);
        if (StringUtils.hasText(prefix)) {
            return sanitizeSlug(prefix) + resSlug;
        }
        if (StringUtils.hasText(sourceSystem)) {
            return "ods_api_" + sanitizeSlug(sourceSystem) + "_" + resSlug;
        }
        return "ods_api_" + resSlug;
    }

    private static String sanitizeSlug(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        String collapsed = API_SLUG_NON_ALNUM.matcher(lower).replaceAll("_");
        return collapsed.replaceAll("^_+|_+$", "");
    }

    private void addNodeTargets(
        Set<ResolvedTarget> out,
        String effectiveDs,
        String database,
        String defaultSchema,
        JsonNode node
    ) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                addNodeTargets(out, effectiveDs, database, defaultSchema, item);
            }
        } else if (node.isTextual()) {
            addParsedTarget(out, effectiveDs, database, defaultSchema, node.asText());
        }
    }

    private void addParsedTarget(
        Set<ResolvedTarget> out,
        String effectiveDs,
        String database,
        String defaultSchema,
        String rawTable
    ) {
        ResolvedTarget resolved = parseQualifiedTarget(rawTable, effectiveDs, database, defaultSchema);
        if (resolved != null) {
            out.add(resolved);
        }
    }

    private static String[] splitQualifiedTable(String input) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '"') {
                if (inQuotes && i + 1 < input.length() && input.charAt(i + 1) == '"') {
                    current.append("\"\"");
                    i++;
                } else {
                    inQuotes = !inQuotes;
                    current.append(c);
                }
            } else if (c == '.' && !inQuotes) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(current.toString());
        return parts.toArray(String[]::new);
    }

    private static String firstText(JsonNode node, String... keys) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String key : keys) {
            JsonNode value = node.get(key);
            if (value != null && value.isValueNode() && !value.isNull()) {
                String text = value.asText();
                if (StringUtils.hasText(text)) {
                    return text.trim();
                }
            }
        }
        return null;
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static boolean sameTarget(ResolvedTarget left, ResolvedTarget right) {
        if (left == null || right == null) {
            return false;
        }
        return Objects.equals(left.effectiveDataSourceId(), right.effectiveDataSourceId())
            && Objects.equals(left.effectiveSchema(), right.effectiveSchema())
            && Objects.equals(left.tableName(), right.tableName());
    }
}
