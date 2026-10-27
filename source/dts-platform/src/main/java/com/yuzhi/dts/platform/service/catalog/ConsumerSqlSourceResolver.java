package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogConsumerClassificationService.SubjectRef;
import com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Maps read-only consumer SQL to physical catalog assets without executing it.
 *
 * <p>Query execution accepts {@code FROM table} through the connection's default schema, so an
 * unqualified name is resolved against the catalog of the same data source. It is accepted only when
 * exactly one enabled schema holds that table; otherwise the request is rejected instead of guessing.
 */
@Service
@Transactional(readOnly = true)
public class ConsumerSqlSourceResolver {

    public static final String SQL_SOURCE_INVALID = "CONSUMER_SQL_SOURCE_INVALID";
    public static final String SQL_SOURCE_AMBIGUOUS = "CONSUMER_SQL_SOURCE_AMBIGUOUS";

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*[A-Za-z_][A-Za-z0-9_]*\\s*}}");

    private final CatalogDatasetRepository datasetRepository;

    public ConsumerSqlSourceResolver(CatalogDatasetRepository datasetRepository) {
        this.datasetRepository = datasetRepository;
    }

    public List<SubjectRef> resolve(int sourceIndex, UUID sourceId, String rawSql) {
        String sql = PLACEHOLDER.matcher(rawSql.replace("[[", "").replace("]]", "")).replaceAll("NULL");
        Set<String> tables;
        try {
            tables = QualitySqlScopeValidator.consumerReadTables(sql);
        } catch (IllegalArgumentException unparsable) {
            throw new SqlSourceException(SQL_SOURCE_INVALID, sourceIndex, null, "SQL 无法解析为单条只读查询，无法确定数据来源：" + unparsable.getMessage());
        }
        var subjects = new LinkedHashSet<SubjectRef>();
        for (String table : tables) {
            String name = table.replace("\"", "").replace("`", "");
            String[] parts = name.split("\\.", -1);
            if (parts.length == 2 && IDENTIFIER.matcher(parts[0]).matches() && IDENTIFIER.matcher(parts[1]).matches()) {
                subjects.add(asset(sourceId, parts[0], parts[1]));
            } else if (parts.length == 1 && IDENTIFIER.matcher(name).matches()) {
                subjects.add(resolveUnqualified(sourceIndex, sourceId, name));
            } else {
                throw new SqlSourceException(SQL_SOURCE_INVALID, sourceIndex, table, "SQL 数据来源需要明确的库表名称：" + table);
            }
        }
        return List.copyOf(subjects);
    }

    private SubjectRef resolveUnqualified(int sourceIndex, UUID sourceId, String table) {
        // Group by schema case-insensitively; one schema may be catalogued under several dataset rows.
        Map<String, CatalogDataset> bySchema = new TreeMap<>();
        for (CatalogDataset dataset : datasetRepository.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(sourceId, table)) {
            if (dataset.getHiveDatabase() != null && !dataset.getHiveDatabase().isBlank()) {
                bySchema.putIfAbsent(dataset.getHiveDatabase().toLowerCase(Locale.ROOT), dataset);
            }
        }
        if (bySchema.isEmpty()) {
            throw new SqlSourceException(
                SQL_SOURCE_INVALID,
                sourceIndex,
                table,
                "SQL 数据来源 " + table + " 未写库名，且数据目录中找不到这张表；请写成 schema.表名，或先同步数据目录"
            );
        }
        if (bySchema.size() > 1) {
            throw new SqlSourceException(
                SQL_SOURCE_AMBIGUOUS,
                sourceIndex,
                table,
                "SQL 数据来源 " + table + " 在多个库中同名（" + String.join(", ", bySchema.keySet()) + "），请写成 schema.表名"
            );
        }
        CatalogDataset dataset = bySchema.values().iterator().next();
        return asset(sourceId, dataset.getHiveDatabase(), dataset.getHiveTable());
    }

    private static SubjectRef asset(UUID sourceId, String schema, String table) {
        return new SubjectRef("ASSET", CatalogAssetKey.dataset(sourceId, null, schema, table, null));
    }

    /** A source that cannot be mapped to exactly one asset; {@code sourceIndex} points back into the request. */
    public static class SqlSourceException extends CatalogClassificationException {

        private final int sourceIndex;
        private final String table;

        public SqlSourceException(String code, int sourceIndex, String table, String message) {
            super(code, message);
            this.sourceIndex = sourceIndex;
            this.table = table;
        }

        public int getSourceIndex() {
            return sourceIndex;
        }

        public String getTable() {
            return table;
        }
    }
}
