package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.sql.JdbcSqlExecutor;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** Opt-in adapter for PostgreSQL relations explicitly tagged as DTS-managed copies. */
@Component
@Order(10)
public class ManagedPostgresCopyDestructionAdapter implements CatalogManagedCopyDestructionAdapter {

    public static final String ADAPTER_CODE = "DTS_POSTGRES_MANAGED_COPY";
    public static final String DEFAULT_ALLOWED_SCHEMAS =
        "public,ods,dwd,dws,ads,dim,dm,analytics,mart,masked,masking,dts_masked";

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");
    private static final Set<String> SUPPORTED_DATASET_TYPES = Set.of("jdbc", "postgres", "postgresql", "pg");
    private static final Set<String> PG_FAMILY_TYPES = Set.of(
        "jdbc",
        "postgres",
        "postgresql",
        "pg",
        "kingbase",
        "kingbase8",
        "kingbasees",
        "opengauss"
    );
    private static final Set<String> FORBIDDEN_SYSTEM_SCHEMAS = Set.of("information_schema", "__dts_control");
    private static final Set<String> ALLOWED_RELKINDS = Set.of("r", "p", "v", "m");

    private final InfraDataSourceRepository dataSourceRepository;
    private final JdbcSqlExecutor jdbcSqlExecutor;
    private final boolean enabled;
    private final Set<String> allowedSchemas;

    public ManagedPostgresCopyDestructionAdapter(
        InfraDataSourceRepository dataSourceRepository,
        JdbcSqlExecutor jdbcSqlExecutor,
        boolean enabled
    ) {
        this(dataSourceRepository, jdbcSqlExecutor, enabled, DEFAULT_ALLOWED_SCHEMAS);
    }

    @Autowired
    public ManagedPostgresCopyDestructionAdapter(
        InfraDataSourceRepository dataSourceRepository,
        JdbcSqlExecutor jdbcSqlExecutor,
        @Value("${dts.lifecycle.destruction.postgres-enabled:false}") boolean enabled,
        @Value("${dts.lifecycle.destruction.allowed-schemas:" + DEFAULT_ALLOWED_SCHEMAS + "}") String allowedSchemasRaw
    ) {
        this.dataSourceRepository = Objects.requireNonNull(dataSourceRepository, "dataSourceRepository is required");
        this.jdbcSqlExecutor = Objects.requireNonNull(jdbcSqlExecutor, "jdbcSqlExecutor is required");
        this.enabled = enabled;
        this.allowedSchemas = parseAllowedSchemas(allowedSchemasRaw);
    }

    @Override
    public boolean supports(CatalogDataset dataset) {
        if (dataset == null || dataset.getType() == null || dataset.getTags() == null) {
            return false;
        }
        String type = dataset.getType().trim().toLowerCase(Locale.ROOT);
        return SUPPORTED_DATASET_TYPES.contains(type) && ManagedCopyTagSupport.hasManagedCopyTag(dataset.getTags());
    }

    @Override
    public DestructionResult destroy(CatalogDataset dataset, String actionRef) {
        return destroy(dataset, actionRef, ADAPTER_CODE);
    }

    DestructionResult destroy(CatalogDataset dataset, String actionRef, String adapterCode) {
        if (!enabled) {
            return DestructionResult.blocked(
                adapterCode,
                "PostgreSQL managed-copy destruction is disabled by configuration"
            );
        }
        if (dataset == null) {
            return DestructionResult.blocked(adapterCode, "Target dataset is required");
        }
        if (!ManagedCopyTagSupport.hasManagedCopyTag(dataset.getTags())) {
            return DestructionResult.blocked(adapterCode, "Dataset is not tagged as a DTS-managed copy");
        }
        if (ManagedDbtCopyDestructionAdapter.ADAPTER_CODE.equals(adapterCode)) {
            if (!ManagedCopyTagSupport.hasDbtMaterializationTag(dataset.getTags())) {
                return DestructionResult.blocked(adapterCode, "Dataset is not tagged as a dbt materialization");
            }
        } else if (!supports(dataset)) {
            return DestructionResult.blocked(adapterCode, "Dataset type or tags are not supported for PostgreSQL destruction");
        }

        UUID sourceId = dataset.getSourceId();
        if (sourceId == null) {
            return DestructionResult.blocked(adapterCode, "Managed copy dataset has no bound sourceId");
        }
        InfraDataSource ds = dataSourceRepository.findById(sourceId).orElse(null);
        if (ds == null) {
            return DestructionResult.blocked(adapterCode, "Target data source does not exist: " + sourceId);
        }
        if (!isPostgresFamily(ds)) {
            return DestructionResult.blocked(
                adapterCode,
                "Target data source is not PostgreSQL-compatible: " + ds.getType()
            );
        }

        String schema;
        String table;
        try {
            schema = identifier(dataset.getHiveDatabase(), "schema");
            table = identifier(dataset.getHiveTable(), "table");
        } catch (IllegalArgumentException ex) {
            return DestructionResult.blocked(adapterCode, ex.getMessage());
        }

        String schemaLower = schema.toLowerCase(Locale.ROOT);
        if (schemaLower.startsWith("pg_") || FORBIDDEN_SYSTEM_SCHEMAS.contains(schemaLower)) {
            return DestructionResult.blocked(
                adapterCode,
                "Refusing to destroy object in system or control schema: " + schema
            );
        }
        if (!allowedSchemas.contains(schemaLower)) {
            return DestructionResult.blocked(
                adapterCode,
                "Schema is not in the managed destruction allowlist: " + schema
            );
        }

        try (Connection conn = jdbcSqlExecutor.getConnection(ds)) {
            verifyPostgresProduct(conn);
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                String relkind = findRelationKind(conn, schema, table);
                if (relkind == null) {
                    rollbackQuietly(conn);
                    return DestructionResult.blocked(
                        adapterCode,
                        "Target relation does not exist on source " + sourceId + ": " + schema + "." + table
                    );
                }
                if (!ALLOWED_RELKINDS.contains(relkind)) {
                    rollbackQuietly(conn);
                    return DestructionResult.blocked(
                        adapterCode,
                        "Unsupported PostgreSQL relation kind '" + relkind + "' for " + schema + "." + table
                    );
                }
                String qualified = quote(schema) + "." + quote(table);
                String dropSql = switch (relkind) {
                    case "v" -> "drop view " + qualified;
                    case "m" -> "drop materialized view " + qualified;
                    default -> "drop table " + qualified;
                };
                try (Statement stmt = conn.createStatement()) {
                    stmt.execute(dropSql);
                }
                String remaining = findRelationKind(conn, schema, table);
                if (remaining != null) {
                    rollbackQuietly(conn);
                    return DestructionResult.blocked(
                        adapterCode,
                        "Target relation still exists after DROP: " + schema + "." + table
                    );
                }
                conn.commit();
                return new DestructionResult(
                    true,
                    adapterCode,
                    List.of("postgres:" + sourceId + ":" + schema + "." + table),
                    false,
                    Map.of(
                        "sourceId", sourceId.toString(),
                        "relationKind", relkind,
                        "schema", schema,
                        "table", table,
                        "actionRef", actionRef == null ? "" : actionRef
                    ),
                    null
                );
            } catch (Exception failure) {
                rollbackQuietly(conn);
                return DestructionResult.blocked(adapterCode, failureMessage(failure));
            } finally {
                restoreAutoCommitQuietly(conn, originalAutoCommit);
            }
        } catch (Exception failure) {
            return DestructionResult.blocked(adapterCode, failureMessage(failure));
        }
    }

    private static Set<String> parseAllowedSchemas(String raw) {
        Set<String> parsed = new LinkedHashSet<>();
        String source = StringUtils.hasText(raw) ? raw : DEFAULT_ALLOWED_SCHEMAS;
        Arrays.stream(source.split(","))
            .map(String::trim)
            .filter(StringUtils::hasText)
            .map(item -> item.toLowerCase(Locale.ROOT))
            .filter(item -> !item.startsWith("pg_") && !FORBIDDEN_SYSTEM_SCHEMAS.contains(item))
            .forEach(parsed::add);
        return Set.copyOf(parsed);
    }

    private static boolean isPostgresFamily(InfraDataSource ds) {
        String url = ds.getJdbcUrl() != null ? ds.getJdbcUrl().trim().toLowerCase(Locale.ROOT) : "";
        String type = ds.getType() != null ? ds.getType().trim().toLowerCase(Locale.ROOT) : "";
        if (!StringUtils.hasText(url)) {
            return false;
        }
        if (url.startsWith("jdbc:postgresql:")) {
            return !StringUtils.hasText(type) || PG_FAMILY_TYPES.contains(type);
        }
        if (PG_FAMILY_TYPES.contains(type) && (url.startsWith("jdbc:kingbase") || url.startsWith("jdbc:opengauss"))) {
            return true;
        }
        return false;
    }

    private static void verifyPostgresProduct(Connection conn) throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        if (meta == null) {
            throw new IllegalStateException("Target connection metadata is unavailable");
        }
        String product = meta.getDatabaseProductName();
        if (!StringUtils.hasText(product)) {
            throw new IllegalStateException("Target database product name is unavailable");
        }
        String lower = product.trim().toLowerCase(Locale.ROOT);
        if (!lower.contains("postgres") && !lower.contains("kingbase") && !lower.contains("opengauss")) {
            throw new IllegalStateException("Target database product is not PostgreSQL-compatible: " + product);
        }
    }

    private static String findRelationKind(Connection conn, String schema, String table) throws SQLException {
        try (
            PreparedStatement ps = conn.prepareStatement(
                "select c.relkind::text from pg_class c join pg_namespace n on n.oid = c.relnamespace " +
                "where n.nspname = ? and c.relname = ?"
            )
        ) {
            ps.setString(1, schema);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static void rollbackQuietly(Connection conn) {
        try {
            if (!conn.getAutoCommit()) {
                conn.rollback();
            }
        } catch (SQLException ignored) {}
    }

    private static void restoreAutoCommitQuietly(Connection conn, boolean originalAutoCommit) {
        try {
            if (conn.getAutoCommit() != originalAutoCommit) {
                conn.setAutoCommit(originalAutoCommit);
            }
        } catch (SQLException ignored) {}
    }

    private static String failureMessage(Exception failure) {
        return StringUtils.hasText(failure.getMessage()) ? failure.getMessage() : failure.getClass().getSimpleName();
    }

    private static String identifier(String value, String label) {
        String normalized = value == null ? "" : value.trim();
        if (!IDENTIFIER.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Unsafe PostgreSQL " + label + " identifier");
        }
        return normalized;
    }

    private static String quote(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
}
