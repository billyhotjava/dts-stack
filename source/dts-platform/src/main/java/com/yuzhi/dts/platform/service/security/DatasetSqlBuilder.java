package com.yuzhi.dts.platform.service.security;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.security.policy.DataLevel;
import com.yuzhi.dts.platform.security.policy.DataLevelSqlHelper;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 负责构建带有行级密级过滤的样例查询 SQL，确保与人员密级判定一致。
 */
@Component
public class DatasetSqlBuilder {

    private static final int LIMIT_MIN = 1;
    private static final int LIMIT_MAX = 500;

    private static final Set<String> DOUBLE_QUOTE_TYPES = Set.of(
        "POSTGRES",
        "POSTGRESQL",
        "PG",
        "DM",
        "DAMENG",
        "ORACLE",
        "KINGBASE",
        "KINGBASE8",
        "KINGBASEES",
        "OPENGAUSS",
        "GAUSSDB",
        "H2"
    );

    private static final Set<String> BRACKET_QUOTE_TYPES = Set.of("SQLSERVER", "MSSQL");

    private static final Set<String> BACKTICK_QUOTE_TYPES = Set.of("MYSQL", "MARIADB", "HIVE", "SPARK", "CLICKHOUSE");

    private final AccessChecker accessChecker;
    private final DatasetSecurityMetadataResolver metadataResolver;

    public DatasetSqlBuilder(
        AccessChecker accessChecker,
        DatasetSecurityMetadataResolver metadataResolver
    ) {
        this.accessChecker = accessChecker;
        this.metadataResolver = metadataResolver;
    }

    /**
     * 基于数据集信息构造带密级过滤的预览 SQL，直接访问底表并附带权限约束。
     */
    public String buildSampleQuery(CatalogDataset dataset, int requestedLimit) {
        if (dataset == null) {
            throw new IllegalArgumentException("dataset must not be null");
        }
        int limit = sanitizeLimit(requestedLimit);
        QuoteDialect dialect = resolveDialect(dataset);
        String schema = resolveText(dataset.getHiveDatabase());
        String table = resolveText(dataset.getHiveTable());
        if (table == null) {
            table = resolveText(dataset.getName());
        }
        if (table == null) {
            throw new IllegalStateException("数据集未配置表名");
        }
        String qualified = qualifyTable(schema, table, dialect);
        if (dialect == QuoteDialect.BRACKET) {
            return "SELECT TOP " + limit + " * FROM " + qualified;
        }
        return "SELECT * FROM " + qualified + " LIMIT " + limit;
    }

    /**
     * 供其他组件复用的密级过滤条件（结合别名，例如 {@code t}）。
     */
    public Optional<String> resolveDataLevelPredicate(CatalogDataset dataset, String tableAlias) {
        QuoteDialect dialect = resolveDialect(dataset);
        return resolveDataLevelPredicate(dataset, tableAlias, dialect);
    }

    public Optional<String> resolveDeptPredicate(CatalogDataset dataset, String tableAlias, String deptCode) {
        if (!StringUtils.hasText(deptCode)) {
            return Optional.empty();
        }
        QuoteDialect dialect = resolveDialect(dataset);
        Optional<String> columnOpt = metadataResolver.findDeptColumn(dataset);
        if (columnOpt.isEmpty()) {
            return Optional.empty();
        }
        String columnName = columnOpt.orElseThrow();
        String quoted = quoteIdentifier(columnName, dialect);
        String columnExpression;
        if (StringUtils.hasText(tableAlias)) {
            columnExpression = tableAlias + "." + quoted;
        } else {
            columnExpression = quoted;
        }
        String normalizedDept = deptCode.trim();
        if (normalizedDept.isEmpty()) {
            return Optional.empty();
        }
        String escaped = normalizedDept.replace("'", "''").toUpperCase(Locale.ROOT);
        return Optional.of("UPPER(TRIM(" + columnExpression + ")) = '" + escaped + "'");
    }

    public String quoteColumn(CatalogDataset dataset, String columnName) {
        if (!StringUtils.hasText(columnName)) {
            return columnName;
        }
        return quoteIdentifier(columnName, resolveDialect(dataset));
    }

    private int sanitizeLimit(int limit) {
        if (limit <= 0) {
            return LIMIT_MIN;
        }
        return Math.min(limit, LIMIT_MAX);
    }

    private String resolveType(CatalogDataset dataset) {
        if (dataset == null || !StringUtils.hasText(dataset.getType())) {
            return "";
        }
        return dataset.getType().trim().toUpperCase(Locale.ROOT);
    }

    private Optional<String> resolveDataLevelPredicate(CatalogDataset dataset, String tableAlias, QuoteDialect dialect) {
        List<DataLevel> allowedLevels = accessChecker.resolveAllowedDataLevels();
        if (allowedLevels == null || allowedLevels.isEmpty()) {
            return Optional.empty();
        }
        Optional<DatasetSecurityMetadataResolver.ResolvedColumn> columnOpt = metadataResolver.findDataLevelColumnInfo(dataset);
        if (columnOpt.isEmpty() || !StringUtils.hasText(columnOpt.orElseThrow().name())) {
            return Optional.empty();
        }
        DatasetSecurityMetadataResolver.ResolvedColumn columnInfo = columnOpt.orElseThrow();
        String columnName = columnInfo.name();
        String quoted = quoteIdentifier(columnName, dialect);
        String columnExpression;
        if (StringUtils.hasText(tableAlias)) {
            columnExpression = tableAlias + "." + quoted;
        } else {
            columnExpression = quoted;
        }
        return Optional.ofNullable(DataLevelSqlHelper.buildPredicate(columnExpression, allowedLevels, columnInfo.numeric()));
    }

    private String qualifyTable(String schema, String table, QuoteDialect dialect) {
        String tableName = quoteIdentifier(table, dialect);
        if (StringUtils.hasText(schema)) {
            return quoteIdentifier(schema.trim(), dialect) + "." + tableName;
        }
        return tableName;
    }

    private String quoteIdentifier(String identifier, QuoteDialect dialect) {
        if (!StringUtils.hasText(identifier)) {
            return identifier;
        }
        String trimmed = identifier.trim();
        return switch (dialect) {
            case BACKTICK -> "`" + trimmed.replace("`", "``") + "`";
            case DOUBLE_QUOTE -> "\"" + trimmed.replace("\"", "\"\"") + "\"";
            case BRACKET -> "[" + trimmed.replace("]", "]]") + "]";
        };
    }

    private String resolveText(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private QuoteDialect resolveDialect(CatalogDataset dataset) {
        String type = resolveType(dataset);
        if (DOUBLE_QUOTE_TYPES.contains(type)) {
            return QuoteDialect.DOUBLE_QUOTE;
        }
        if (BRACKET_QUOTE_TYPES.contains(type)) {
            return QuoteDialect.BRACKET;
        }
        if (BACKTICK_QUOTE_TYPES.contains(type)) {
            return QuoteDialect.BACKTICK;
        }
        return QuoteDialect.BACKTICK;
    }

    private enum QuoteDialect {
        BACKTICK,
        DOUBLE_QUOTE,
        BRACKET
    }
}
