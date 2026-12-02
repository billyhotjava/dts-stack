package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.security.DepartmentUtils;
import com.yuzhi.dts.platform.service.catalog.dto.AssetRef;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Read-only adapter over the existing business owners. It deliberately does not create another
 * asset master table or copy lifecycle state into the catalog.
 */
@Service
public class CatalogAssetDirectoryReadAdapter {

    private static final int MAX_OWNER_SCAN_ROWS = 5_001;
    public static final int MAX_TAG_KEY_IN_CLAUSE = 2_000;
    private static final List<CatalogAssetType> OWNER_FAMILIES_IN_ORDER = List.of(
        CatalogAssetType.SEMANTIC_MODEL,
        CatalogAssetType.GOV_INDICATOR,
        CatalogAssetType.BI_DATASET,
        CatalogAssetType.SCREEN,
        CatalogAssetType.DATA_PRODUCT,
        CatalogAssetType.API_SERVICE
    );

    private final JdbcTemplate jdbcTemplate;
    private final Map<CatalogAssetType, FamilySpec> familySpecs;

    public CatalogAssetDirectoryReadAdapter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.familySpecs = buildFamilySpecs();
    }

    /**
     * Legacy bounded unscoped load kept for backward compatibility with existing callers
     * (such as model import impact preview) and tests. Delegates to filtered {@link #loadPage}
     * with an empty filter.
     */
    public List<OwnerAsset> load(Set<CatalogAssetType> requestedTypes) {
        if (requestedTypes == null || requestedTypes.isEmpty()) {
            return List.of();
        }
        OwnerQueryFilter emptyFilter = OwnerQueryFilter.empty();
        List<OwnerAsset> assets = new ArrayList<>();
        for (CatalogAssetType family : OWNER_FAMILIES_IN_ORDER) {
            if (requestedTypes.contains(family) && hasRemainingRows(assets)) {
                assets.addAll(loadPage(family, emptyFilter, remainingRows(assets)));
            }
        }
        return List.copyOf(assets);
    }

    /**
     * Counts matching owner assets for a single family with all filters, visibility constraints,
     * and tag bindings pushed down to SQL.
     */
    public long count(CatalogAssetType family, OwnerQueryFilter filter) {
        FamilySpec spec = family == null ? null : familySpecs.get(family);
        if (spec == null) {
            return 0L;
        }
        WhereClause where = buildWhere(spec, filter == null ? OwnerQueryFilter.empty() : filter);
        if (where.impossible()) {
            return 0L;
        }
        String sql = "select count(*) from " + spec.fromClause() + " where " + where.sql();
        Long total = jdbcTemplate.queryForObject(sql, Long.class, where.params().toArray());
        return total == null ? 0L : Math.max(0L, total);
    }

    /**
     * Loads the top {@code limit} deterministically ordered owner assets for one family with
     * SQL filter and visibility pushdown.
     */
    public List<OwnerAsset> loadPage(CatalogAssetType family, OwnerQueryFilter filter, int limit) {
        return loadPage(family, filter, 0L, limit);
    }

    /**
     * Loads a deterministically ordered page of owner assets for one family with SQL filter,
     * visibility, and {@code LIMIT/OFFSET} pushdown.
     */
    public List<OwnerAsset> loadPage(CatalogAssetType family, OwnerQueryFilter filter, long offset, int limit) {
        FamilySpec spec = family == null ? null : familySpecs.get(family);
        if (spec == null || limit <= 0 || offset < 0L) {
            return List.of();
        }
        WhereClause where = buildWhere(spec, filter == null ? OwnerQueryFilter.empty() : filter);
        if (where.impossible()) {
            return List.of();
        }
        List<Object> params = new ArrayList<>(where.params().size() + 2);
        params.addAll(where.params());
        params.add(limit);
        StringBuilder sql = new StringBuilder()
            .append("select ")
            .append(spec.selectColumns())
            .append("\n  from ")
            .append(spec.fromClause())
            .append("\n where ")
            .append(where.sql())
            .append("\n order by ")
            .append(spec.orderByClause())
            .append("\n limit ?");
        if (offset > 0L) {
            sql.append(" offset ?");
            params.add(offset);
        }
        List<OwnerAsset> rows = jdbcTemplate.query(sql.toString(), spec.rowMapper(), params.toArray());
        return rows == null ? List.of() : List.copyOf(rows);
    }

    /**
     * Pre-resolves matching canonical asset keys from {@code catalog_asset_tag} for one family so
     * unrelated rows can be excluded via SQL {@code IN (...)} pushdown before counting or paging.
     *
     * <p>Returns {@link Optional#empty()} when more than {@link #MAX_TAG_KEY_IN_CLAUSE} keys match,
     * allowing callers to fall back to a parameterized SQL {@code EXISTS} subquery via
     * {@link OwnerQueryFilter#tagIds()} without hitting JDBC parameter limits or a 5,000 cap.
     */
    public Optional<Set<String>> findTaggedAssetKeys(CatalogAssetType family, List<UUID> tagIds) {
        if (family == null || !familySpecs.containsKey(family) || tagIds == null || tagIds.isEmpty()) {
            return Optional.of(Set.of());
        }
        List<UUID> uniqueTagIds = new ArrayList<>(new LinkedHashSet<>(tagIds));
        List<Object> params = new ArrayList<>(uniqueTagIds.size() + 3);
        params.add(family.name());
        params.addAll(uniqueTagIds);
        params.add((long) uniqueTagIds.size());
        params.add(MAX_TAG_KEY_IN_CLAUSE + 1);
        String sql =
            "select t.asset_key\n"
                + "  from catalog_asset_tag t\n"
                + " where t.asset_type = ?\n"
                + "   and t.tag_id in ("
                + placeholders(uniqueTagIds.size())
                + ")\n"
                + " group by t.asset_key\n"
                + "having count(distinct t.tag_id) = ?\n"
                + " order by t.asset_key\n"
                + " limit ?";
        List<String> keys = jdbcTemplate.queryForList(sql, String.class, params.toArray());
        if (keys == null) {
            return Optional.of(Set.of());
        }
        if (keys.size() > MAX_TAG_KEY_IN_CLAUSE) {
            return Optional.empty();
        }
        return Optional.of(Set.copyOf(new LinkedHashSet<>(keys)));
    }

    private boolean hasRemainingRows(List<OwnerAsset> assets) {
        return assets.size() < MAX_OWNER_SCAN_ROWS;
    }

    private int remainingRows(List<OwnerAsset> assets) {
        return MAX_OWNER_SCAN_ROWS - assets.size();
    }

    private Map<CatalogAssetType, FamilySpec> buildFamilySpecs() {
        Map<CatalogAssetType, FamilySpec> specs = new EnumMap<>(CatalogAssetType.class);
        specs.put(
            CatalogAssetType.SEMANTIC_MODEL,
            new FamilySpec(
                CatalogAssetType.SEMANTIC_MODEL,
                "m.id, m.name, m.description, m.model_type, coalesce(m.subject_domain_id, m.domain_id) as domain_id,\n"
                    + "       coalesce(m.warehouse_layer_code, m.layer) as warehouse_layer, m.status, m.last_modified_date",
                "modeling_model_spec m",
                // ADR-97-07: a model becomes a catalog asset only through publication or serving projection evidence.
                "(\n"
                    + "        upper(coalesce(m.status, '')) = 'PUBLISHED'\n"
                    + "        or exists (\n"
                    + "            select 1\n"
                    + "              from modeling_catalog_model_serving_projection p\n"
                    + "             where p.tenant_id = m.tenant_id and p.model_spec_id = m.id\n"
                    + "        )\n"
                    + "   )",
                "m.last_modified_date desc nulls last, lower(m.name) asc nulls last, m.name asc nulls last, m.id asc",
                "m.id",
                "semantic-model:",
                "'semantic-model:' || lower(m.id::text)",
                List.of("数据建模"),
                List.of("m.name", "m.description", "m.model_type", "'semantic-model:' || lower(m.id::text)"),
                "coalesce(m.subject_domain_id, m.domain_id)",
                null,
                "coalesce(m.warehouse_layer_code, m.layer)",
                null,
                "m.status",
                null,
                null,
                "UNKNOWN",
                this::mapSemanticModel
            )
        );
        String indicatorKeyExpr = sqlCodeAssetKey("gov_indicator", "code");
        specs.put(
            CatalogAssetType.GOV_INDICATOR,
            new FamilySpec(
                CatalogAssetType.GOV_INDICATOR,
                "id, code, name, definition, metric_type, data_domain_id, data_level, source_layer,\n"
                    + "       owner, owner_dept, status, last_validation_status, last_modified_date",
                "gov_indicator_definition",
                "(code is not null and btrim(code) <> '')",
                "last_modified_date desc nulls last, lower(name) asc nulls last, name asc nulls last, lower(btrim(code)) asc, id asc",
                "id",
                null,
                indicatorKeyExpr,
                List.of("指标管理"),
                List.of("name", "definition", "metric_type", "code", indicatorKeyExpr),
                "data_domain_id",
                "data_level",
                "source_layer",
                "owner_dept",
                "status",
                null,
                "last_validation_status",
                null,
                this::mapIndicator
            )
        );
        specs.put(
            CatalogAssetType.BI_DATASET,
            new FamilySpec(
                CatalogAssetType.BI_DATASET,
                "id, name, description, source_datasource_name, owner_dept, status, last_modified_date",
                "query_dataset_asset",
                "(enabled = true)",
                "last_modified_date desc nulls last, lower(name) asc nulls last, name asc nulls last, id asc",
                "id",
                "bi-dataset:",
                "'bi-dataset:' || lower(id::text)",
                List.of("analytic_dataset"),
                List.of("name", "description", "source_datasource_name", "'bi-dataset:' || lower(id::text)"),
                null,
                null,
                null,
                "owner_dept",
                "status",
                null,
                null,
                "UNKNOWN",
                this::mapBiDataset
            )
        );
        String screenKeyExpr = "'screen:' || " + sqlSegment("substring(code from 8)");
        specs.put(
            CatalogAssetType.SCREEN,
            new FamilySpec(
                CatalogAssetType.SCREEN,
                "id, code, title, report_type, dept_codes, classification, enabled, url, last_modified_date",
                "bi_report_link",
                "(upper(coalesce(report_type, '')) = 'SCREEN' and lower(code) like 'screen-%' and enabled = true)",
                "last_modified_date desc nulls last, lower(title) asc nulls last, title asc nulls last, lower(btrim(code)) asc, id asc",
                "id",
                null,
                screenKeyExpr,
                List.of("商业智能应用"),
                List.of("title", "report_type", "code", screenKeyExpr),
                null,
                "classification",
                null,
                "dept_codes",
                null,
                "GOVERNED",
                null,
                "UNKNOWN",
                this::mapScreen
            )
        );
        String dataProductKeyExpr = sqlCodeAssetKey("data_product", "code");
        specs.put(
            CatalogAssetType.DATA_PRODUCT,
            new FamilySpec(
                CatalogAssetType.DATA_PRODUCT,
                "id, code, name, description, owner_dept, classification, status, last_modified_date",
                "catalog_data_product",
                "(code is not null and btrim(code) <> '')",
                "last_modified_date desc nulls last, lower(name) asc nulls last, name asc nulls last, lower(btrim(code)) asc, id asc",
                "id",
                null,
                dataProductKeyExpr,
                List.of("data_product", "数据产品"),
                List.of("name", "description", "code", dataProductKeyExpr),
                null,
                "classification",
                null,
                "owner_dept",
                "status",
                null,
                null,
                "UNKNOWN",
                this::mapDataProduct
            )
        );
        String apiServiceKeyExpr = sqlCodeAssetKey("api_service", "code");
        specs.put(
            CatalogAssetType.API_SERVICE,
            new FamilySpec(
                CatalogAssetType.API_SERVICE,
                "id, code, name, description, method, path, classification, status,\n"
                    + "       coalesce(last_published_at, last_modified_date) as updated_at",
                "svc_api",
                "(code is not null and btrim(code) <> '')",
                "coalesce(last_published_at, last_modified_date) desc nulls last, lower(name) asc nulls last, name asc nulls last, lower(btrim(code)) asc, id asc",
                "id",
                null,
                apiServiceKeyExpr,
                List.of(),
                List.of("name", "description", "coalesce(nullif(btrim(method), ''), 'API')", "path", "code", apiServiceKeyExpr),
                null,
                "classification",
                null,
                null,
                "status",
                null,
                null,
                "UNKNOWN",
                this::mapApiService
            )
        );
        return specs;
    }

    private WhereClause buildWhere(FamilySpec spec, OwnerQueryFilter filter) {
        if (filter.visibilityRestricted() && !filter.departmentPrivileged()) {
            return WhereClause.alwaysFalse();
        }
        if (filter.visibilityRestricted() && spec.classificationColumn() == null) {
            return WhereClause.alwaysFalse();
        }
        if (filter.domainId() != null && filter.domainUnassigned()) {
            return WhereClause.alwaysFalse();
        }
        if (filter.domainId() != null && spec.domainExpr() == null) {
            return WhereClause.alwaysFalse();
        }
        if (Boolean.TRUE.equals(filter.unclassified()) && (filter.classification() != null || filter.visibilityRestricted())) {
            return WhereClause.alwaysFalse();
        }
        if (filter.classification() != null && spec.classificationColumn() == null) {
            return WhereClause.alwaysFalse();
        }
        if (filter.warehouseLayer() != null && spec.warehouseLayerExpr() == null) {
            return WhereClause.alwaysFalse();
        }
        if (filter.ownerDept() != null && spec.ownerDeptColumn() == null) {
            return WhereClause.alwaysFalse();
        }
        if (filter.governanceStatus() != null) {
            String expectedGov = filter.governanceStatus().toUpperCase(Locale.ROOT);
            if (!"GOVERNED".equals(expectedGov) && !"INCOMPLETE".equals(expectedGov)) {
                return WhereClause.alwaysFalse();
            }
            if (spec.constantGovernanceStatus() != null && !spec.constantGovernanceStatus().equals(expectedGov)) {
                return WhereClause.alwaysFalse();
            }
        }
        if (filter.qualityStatus() != null) {
            String expectedQuality = filter.qualityStatus().toUpperCase(Locale.ROOT);
            if (spec.constantQualityStatus() != null && !spec.constantQualityStatus().equals(expectedQuality)) {
                return WhereClause.alwaysFalse();
            }
            if (
                spec.qualityColumn() != null &&
                !"PASSED".equals(expectedQuality) &&
                !"FAILED".equals(expectedQuality) &&
                !"UNKNOWN".equals(expectedQuality)
            ) {
                return WhereClause.alwaysFalse();
            }
        }
        if (filter.tagAssetKeys() != null && filter.tagAssetKeys().isEmpty()) {
            return WhereClause.alwaysFalse();
        }

        List<String> conditions = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        conditions.add(spec.baseWhereClause());

        if (filter.keyword() != null) {
            String needle = filter.keyword().toLowerCase(Locale.ROOT);
            if (!matchesAnyConstant(spec.constantSearchTexts(), needle)) {
                String pattern = "%" + escapeLike(needle) + "%";
                List<String> keywordClauses = new ArrayList<>(spec.keywordSearchExprs().size());
                for (String expr : spec.keywordSearchExprs()) {
                    keywordClauses.add("lower(coalesce(" + expr + ", '')) like ? escape '!'");
                    params.add(pattern);
                }
                conditions.add("(" + String.join(" or ", keywordClauses) + ")");
            }
        }

        if (filter.domainId() != null) {
            conditions.add(spec.domainExpr() + " = ?");
            params.add(filter.domainId());
        } else if (filter.domainUnassigned() && spec.domainExpr() != null) {
            conditions.add(spec.domainExpr() + " is null");
        }

        if (Boolean.TRUE.equals(filter.unclassified()) && spec.classificationColumn() != null) {
            conditions.add("(" + spec.classificationColumn() + " is null or btrim(" + spec.classificationColumn() + ") = '')");
        }

        if (filter.classification() != null) {
            String col = spec.classificationColumn();
            conditions.add(
                "(case upper(btrim(coalesce("
                    + col
                    + ", ''))) when 'DATA_PUBLIC' then 'PUBLIC' when 'DATA_INTERNAL' then 'INTERNAL' "
                    + "when 'DATA_SECRET' then 'SECRET' when 'DATA_CONFIDENTIAL' then 'CONFIDENTIAL' "
                    + "else upper(btrim(coalesce("
                    + col
                    + ", ''))) end) = ?"
            );
            params.add(filter.classification().toUpperCase(Locale.ROOT));
        }

        if (filter.warehouseLayer() != null) {
            conditions.add("upper(btrim(coalesce(" + spec.warehouseLayerExpr() + ", ''))) = ?");
            params.add(filter.warehouseLayer().toUpperCase(Locale.ROOT));
        }

        if (filter.ownerDept() != null) {
            conditions.add("upper(btrim(coalesce(" + spec.ownerDeptColumn() + ", ''))) = ?");
            params.add(filter.ownerDept().toUpperCase(Locale.ROOT));
        }

        if (filter.governanceStatus() != null && spec.statusColumn() != null) {
            String expectedGov = filter.governanceStatus().toUpperCase(Locale.ROOT);
            if ("GOVERNED".equals(expectedGov)) {
                conditions.add(
                    "upper(btrim(coalesce(" + spec.statusColumn() + ", ''))) in ('PUBLISHED', 'CURRENT', 'ONLINE', 'ACTIVE')"
                );
            } else {
                conditions.add(
                    "upper(btrim(coalesce(" + spec.statusColumn() + ", ''))) not in ('PUBLISHED', 'CURRENT', 'ONLINE', 'ACTIVE')"
                );
            }
        }

        if (filter.qualityStatus() != null && spec.qualityColumn() != null) {
            String expectedQuality = filter.qualityStatus().toUpperCase(Locale.ROOT);
            switch (expectedQuality) {
                case "PASSED" -> conditions.add(
                    "upper(btrim(coalesce(" + spec.qualityColumn() + ", ''))) in ('PASSED', 'SUCCESS')"
                );
                case "FAILED" -> conditions.add(
                    "upper(btrim(coalesce(" + spec.qualityColumn() + ", ''))) in ('FAILED', 'FAILURE')"
                );
                default -> conditions.add(
                    "upper(btrim(coalesce(" + spec.qualityColumn() + ", ''))) not in ('PASSED', 'SUCCESS', 'FAILED', 'FAILURE')"
                );
            }
        }

        if (filter.visibilityRestricted()) {
            String col = spec.classificationColumn();
            conditions.add("(" + col + " is not null and btrim(" + col + ") <> '')");
            if (!filter.disallowedClassifications().isEmpty()) {
                List<String> disallowed = filter.disallowedClassifications().stream().sorted().toList();
                conditions.add(
                    "replace(replace(upper(btrim(" + col + ")), '-', '_'), ' ', '_') not in (" + placeholders(disallowed.size()) + ")"
                );
                params.addAll(disallowed);
            }
            if (spec.ownerDeptColumn() != null) {
                appendDepartmentVisibility(spec.ownerDeptColumn(), filter, conditions, params);
            }
        }

        if (filter.tagAssetKeys() != null) {
            if (spec.uuidKeyPrefix() != null) {
                List<UUID> matchedIds = extractPrefixedUuids(filter.tagAssetKeys(), spec.uuidKeyPrefix());
                if (matchedIds.isEmpty()) {
                    return WhereClause.alwaysFalse();
                }
                conditions.add(spec.idColumn() + " in (" + placeholders(matchedIds.size()) + ")");
                params.addAll(matchedIds);
            } else {
                List<String> sortedKeys = filter.tagAssetKeys().stream().sorted().toList();
                conditions.add(spec.assetKeyExpr() + " in (" + placeholders(sortedKeys.size()) + ")");
                params.addAll(sortedKeys);
            }
        } else if (!filter.tagIds().isEmpty()) {
            List<UUID> uniqueTagIds = new ArrayList<>(new LinkedHashSet<>(filter.tagIds()));
            conditions.add(
                "exists (select 1 from catalog_asset_tag t where t.asset_type = ? and t.asset_key = "
                    + spec.assetKeyExpr()
                    + " and t.tag_id in ("
                    + placeholders(uniqueTagIds.size())
                    + ") group by t.asset_key having count(distinct t.tag_id) = ?)"
            );
            params.add(spec.assetType().name());
            params.addAll(uniqueTagIds);
            params.add((long) uniqueTagIds.size());
        }

        return new WhereClause(false, String.join("\n   and ", conditions), List.copyOf(params));
    }

    private void appendDepartmentVisibility(
        String column,
        OwnerQueryFilter filter,
        List<String> conditions,
        List<Object> params
    ) {
        String normalizedActiveDept = DepartmentUtils.normalize(filter.visibleActiveDept());
        List<String> sortedRoots = filter
            .visibleRootDepts()
            .stream()
            .filter(StringUtils::hasText)
            .map(String::trim)
            .distinct()
            .sorted()
            .toList();
        String tokenSplit = "regexp_split_to_table(translate(coalesce(" + column + ", ''), '[]\"', '   '), '[,;]')";
        List<String> tokenMatches = new ArrayList<>();
        tokenMatches.add(normalizeDepartmentSql("dept_split.dept_tok") + " = ''");
        if (!normalizedActiveDept.isEmpty()) {
            tokenMatches.add(normalizeDepartmentSql("dept_split.dept_tok") + " = ?");
            params.add(normalizedActiveDept);
        }
        if (!sortedRoots.isEmpty()) {
            tokenMatches.add("btrim(dept_split.dept_tok) in (" + placeholders(sortedRoots.size()) + ")");
            params.addAll(sortedRoots);
        }
        conditions.add(
            "("
                + column
                + " is null or btrim("
                + column
                + ") = ''"
                + " or not exists (select 1 from "
                + tokenSplit
                + " as dept_split(dept_tok) where btrim(dept_split.dept_tok) <> '')"
                + " or exists (select 1 from "
                + tokenSplit
                + " as dept_split(dept_tok) where btrim(dept_split.dept_tok) <> '' and ("
                + String.join(" or ", tokenMatches)
                + "))"
                + ")"
        );
    }

    private static String normalizeDepartmentSql(String tokenExpr) {
        return "ltrim(regexp_replace(regexp_replace(regexp_replace(upper(btrim("
            + tokenExpr
            + ")), '[[:space:]_]+', '', 'g'), '^DEPT', ''), '^D([[:alnum:]])', '\\1'), '-')";
    }

    private static String sqlCodeAssetKey(String normalizedTypeName, String codeExpr) {
        return "'tenant:default/env:prod/dialect:generic/" + normalizedTypeName + ":' || " + sqlSegment(codeExpr);
    }

    private static String sqlSegment(String expr) {
        return "regexp_replace(regexp_replace(regexp_replace(lower(btrim(coalesce("
            + expr
            + ", ''))), '[^a-z0-9_.:-]+', '_', 'g'), '_+', '_', 'g'), '^_+|_+$', '', 'g')";
    }

    private static boolean matchesAnyConstant(List<String> constants, String needle) {
        for (String constant : constants) {
            if (constant != null && constant.toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String escapeLike(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static String placeholders(int count) {
        if (count <= 0) {
            return "";
        }
        return String.join(", ", Collections.nCopies(count, "?"));
    }

    private static List<UUID> extractPrefixedUuids(Set<String> assetKeys, String prefix) {
        List<UUID> uuids = new ArrayList<>();
        for (String key : assetKeys) {
            if (key != null && key.startsWith(prefix)) {
                try {
                    uuids.add(UUID.fromString(key.substring(prefix.length())));
                } catch (IllegalArgumentException ignored) {
                    // Non-UUID key cannot match a UUID primary key column.
                }
            }
        }
        uuids.sort(Comparator.comparing(UUID::toString));
        return uuids;
    }

    private OwnerAsset mapSemanticModel(ResultSet rs, int rowNum) throws SQLException {
        return new OwnerAsset(
            uuid(rs, "id"),
            CatalogAssetType.SEMANTIC_MODEL,
            CatalogAssetKey.semanticModel(rs.getString("id")),
            rs.getString("name"),
            rs.getString("description"),
            rs.getString("model_type"),
            "数据建模",
            uuid(rs, "domain_id"),
            null,
            rs.getString("warehouse_layer"),
            null,
            null,
            rs.getString("status"),
            governanceStatus(rs.getString("status")),
            "UNKNOWN",
            instant(rs, "last_modified_date"),
            "/modeling/models/" + rs.getString("id")
        );
    }

    private OwnerAsset mapIndicator(ResultSet rs, int rowNum) throws SQLException {
        return new OwnerAsset(
            uuid(rs, "id"),
            CatalogAssetType.GOV_INDICATOR,
            CatalogAssetKey.codeAsset(CatalogAssetType.GOV_INDICATOR, "default", rs.getString("code")),
            rs.getString("name"),
            rs.getString("definition"),
            rs.getString("metric_type"),
            "指标管理",
            uuid(rs, "data_domain_id"),
            normalizeClassification(rs.getString("data_level")),
            rs.getString("source_layer"),
            rs.getString("owner"),
            rs.getString("owner_dept"),
            rs.getString("status"),
            governanceStatus(rs.getString("status")),
            reliableValidationStatus(rs.getString("last_validation_status")),
            instant(rs, "last_modified_date"),
            "/governance/indicators/dictionary"
        );
    }

    private OwnerAsset mapBiDataset(ResultSet rs, int rowNum) throws SQLException {
        return new OwnerAsset(
            uuid(rs, "id"),
            CatalogAssetType.BI_DATASET,
            CatalogAssetKey.biDataset(uuid(rs, "id")),
            rs.getString("name"),
            rs.getString("description"),
            "ANALYTIC_DATASET",
            rs.getString("source_datasource_name"),
            null,
            null,
            null,
            null,
            rs.getString("owner_dept"),
            rs.getString("status"),
            governanceStatus(rs.getString("status")),
            "UNKNOWN",
            instant(rs, "last_modified_date"),
            "/bi/virtual-datasets/" + rs.getString("id")
        );
    }

    private OwnerAsset mapScreen(ResultSet rs, int rowNum) throws SQLException {
        String screenId = screenId(rs.getString("code"));
        return new OwnerAsset(
            uuid(rs, "id"),
            CatalogAssetType.SCREEN,
            CatalogAssetKey.screen(screenId),
            rs.getString("title"),
            null,
            rs.getString("report_type"),
            "商业智能应用",
            null,
            normalizeClassification(rs.getString("classification")),
            null,
            null,
            rs.getString("dept_codes"),
            rs.getBoolean("enabled") ? "ONLINE" : "OFFLINE",
            rs.getBoolean("enabled") ? "GOVERNED" : "INCOMPLETE",
            "UNKNOWN",
            instant(rs, "last_modified_date"),
            StringUtils.hasText(rs.getString("url")) ? rs.getString("url") : "/bi/screens/" + screenId + "/preview"
        );
    }

    private OwnerAsset mapDataProduct(ResultSet rs, int rowNum) throws SQLException {
        return new OwnerAsset(
            uuid(rs, "id"),
            CatalogAssetType.DATA_PRODUCT,
            CatalogAssetKey.codeAsset(CatalogAssetType.DATA_PRODUCT, "default", rs.getString("code")),
            rs.getString("name"),
            rs.getString("description"),
            "DATA_PRODUCT",
            "数据产品",
            null,
            normalizeClassification(rs.getString("classification")),
            null,
            null,
            rs.getString("owner_dept"),
            rs.getString("status"),
            governanceStatus(rs.getString("status")),
            "UNKNOWN",
            instant(rs, "last_modified_date"),
            "/catalog/data-products"
        );
    }

    private OwnerAsset mapApiService(ResultSet rs, int rowNum) throws SQLException {
        return new OwnerAsset(
            uuid(rs, "id"),
            CatalogAssetType.API_SERVICE,
            CatalogAssetKey.codeAsset(CatalogAssetType.API_SERVICE, "default", rs.getString("code")),
            rs.getString("name"),
            rs.getString("description"),
            firstText(rs.getString("method"), "API"),
            rs.getString("path"),
            null,
            normalizeClassification(rs.getString("classification")),
            null,
            null,
            null,
            rs.getString("status"),
            governanceStatus(rs.getString("status")),
            "UNKNOWN",
            instant(rs, "updated_at"),
            "/services/apis"
        );
    }

    public Map<AssetRef, List<AssetRelationship>> loadRelationships(List<AssetRef> requestedAssets) {
        LinkedHashSet<AssetRef> requested = new LinkedHashSet<>(requestedAssets == null ? List.of() : requestedAssets);
        if (requested.isEmpty()) {
            return Map.of();
        }
        Map<AssetRef, List<AssetRelationship>> result = new LinkedHashMap<>();
        requested.forEach(asset -> result.put(asset, new ArrayList<>()));
        Map<CatalogAssetType, Set<String>> keysByType = groupKeys(requested);
        hydrateModelDatasetRelations(result, keysByType);
        hydrateBiDatasetModelRelations(result, keysByType);
        hydrateScreenDatasetRelations(result, keysByType);
        hydrateApiDatasetRelations(result, keysByType);
        hydrateIndicatorDatasetRelations(result, keysByType);
        Map<AssetRef, List<AssetRelationship>> immutable = new LinkedHashMap<>();
        result.forEach((asset, relations) -> immutable.put(asset, List.copyOf(new LinkedHashSet<>(relations))));
        return Collections.unmodifiableMap(immutable);
    }

    private void hydrateModelDatasetRelations(
        Map<AssetRef, List<AssetRelationship>> result,
        Map<CatalogAssetType, Set<String>> keysByType
    ) {
        Set<String> modelKeys = keysByType.getOrDefault(CatalogAssetType.SEMANTIC_MODEL, Set.of());
        Set<String> datasetKeys = keysByType.getOrDefault(CatalogAssetType.DATASET, Set.of());
        if (modelKeys.isEmpty() && datasetKeys.isEmpty()) {
            return;
        }
        jdbcTemplate.query(
            """
            select p.model_spec_id, semantics.asset_key as dataset_asset_key,
                   semantics.resource_id::text as dataset_id, m.name as model_name,
                   coalesce(dataset.name, semantics.asset_key) as dataset_name
              from modeling_catalog_model_serving_projection p
              join modeling_model_spec m
                on m.tenant_id = p.tenant_id and m.id = p.model_spec_id
              join catalog_asset_semantic_projection semantics
                on semantics.asset_type = 'DATASET'
               and semantics.resource_id = case
                     when p.serving_ref ->> 'physicalAssetId'
                          ~ '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'
                     then (p.serving_ref ->> 'physicalAssetId')::uuid
                     else null
                   end
              left join catalog_dataset dataset on dataset.id = semantics.resource_id
             where p.catalog_asset_type = 'SEMANTIC_MODEL'
               and p.serving_ref is not null
            """,
            rs -> {
                String modelKey = CatalogAssetKey.semanticModel(rs.getString("model_spec_id"));
                String datasetKey = rs.getString("dataset_asset_key");
                String datasetId = rs.getString("dataset_id");
                AssetRef model = ref(CatalogAssetType.SEMANTIC_MODEL, modelKey);
                AssetRef dataset = ref(CatalogAssetType.DATASET, datasetKey);
                if (modelKeys.contains(modelKey)) {
                    add(
                        result,
                        model,
                        relationship(
                            "MATERIALIZES_TO",
                            "OUTGOING",
                            dataset,
                            rs.getString("dataset_name"),
                            "/catalog/datasets/" + datasetId
                        )
                    );
                }
                if (datasetKeys.contains(datasetKey)) {
                    add(result, dataset, relationship("MATERIALIZED_FROM", "INCOMING", model, rs.getString("model_name"), "/modeling/models/" + rs.getString("model_spec_id")));
                }
            }
        );
    }

    private void hydrateBiDatasetModelRelations(
        Map<AssetRef, List<AssetRelationship>> result,
        Map<CatalogAssetType, Set<String>> keysByType
    ) {
        Set<String> modelKeys = keysByType.getOrDefault(CatalogAssetType.SEMANTIC_MODEL, Set.of());
        Set<String> biDatasetKeys = keysByType.getOrDefault(CatalogAssetType.BI_DATASET, Set.of());
        if (modelKeys.isEmpty() && biDatasetKeys.isEmpty()) {
            return;
        }
        jdbcTemplate.query(
            """
            select d.id, d.name, d.source_model_spec_id, m.name as model_name
              from query_dataset_asset d
              join modeling_model_spec m on m.id = d.source_model_spec_id
             where d.enabled = true and d.source_model_spec_id is not null
            """,
            rs -> {
                String biKey = CatalogAssetKey.biDataset(uuid(rs, "id"));
                String modelKey = CatalogAssetKey.semanticModel(rs.getString("source_model_spec_id"));
                AssetRef biDataset = ref(CatalogAssetType.BI_DATASET, biKey);
                AssetRef model = ref(CatalogAssetType.SEMANTIC_MODEL, modelKey);
                if (biDatasetKeys.contains(biKey)) {
                    add(result, biDataset, relationship("DERIVED_FROM", "OUTGOING", model, rs.getString("model_name"), "/modeling/models/" + rs.getString("source_model_spec_id")));
                }
                if (modelKeys.contains(modelKey)) {
                    add(result, model, relationship("SERVES_BI_DATASET", "INCOMING", biDataset, rs.getString("name"), "/bi/virtual-datasets/" + rs.getString("id")));
                }
            }
        );
    }

    private void hydrateScreenDatasetRelations(
        Map<AssetRef, List<AssetRelationship>> result,
        Map<CatalogAssetType, Set<String>> keysByType
    ) {
        Set<String> screenKeys = keysByType.getOrDefault(CatalogAssetType.SCREEN, Set.of());
        Set<String> biDatasetKeys = keysByType.getOrDefault(CatalogAssetType.BI_DATASET, Set.of());
        if (screenKeys.isEmpty() && biDatasetKeys.isEmpty()) {
            return;
        }
        jdbcTemplate.query(
            """
            select r.code, r.title, r.url, r.query_dataset_id, d.name as dataset_name
              from bi_report_link r
              join query_dataset_asset d on d.id = r.query_dataset_id
             where r.enabled = true and upper(coalesce(r.report_type, '')) = 'SCREEN'
               and lower(r.code) like 'screen-%'
            """,
            rs -> {
                String screenId = screenId(rs.getString("code"));
                String screenKey = CatalogAssetKey.screen(screenId);
                String biKey = CatalogAssetKey.biDataset(uuid(rs, "query_dataset_id"));
                AssetRef screen = ref(CatalogAssetType.SCREEN, screenKey);
                AssetRef biDataset = ref(CatalogAssetType.BI_DATASET, biKey);
                if (screenKeys.contains(screenKey)) {
                    add(result, screen, relationship("VISUALIZES", "OUTGOING", biDataset, rs.getString("dataset_name"), "/bi/virtual-datasets/" + rs.getString("query_dataset_id")));
                }
                if (biDatasetKeys.contains(biKey)) {
                    add(result, biDataset, relationship("VISUALIZED_BY", "INCOMING", screen, rs.getString("title"), rs.getString("url")));
                }
            }
        );
    }

    private void hydrateApiDatasetRelations(
        Map<AssetRef, List<AssetRelationship>> result,
        Map<CatalogAssetType, Set<String>> keysByType
    ) {
        Set<String> apiKeys = keysByType.getOrDefault(CatalogAssetType.API_SERVICE, Set.of());
        Set<String> datasetKeys = keysByType.getOrDefault(CatalogAssetType.DATASET, Set.of());
        if (apiKeys.isEmpty() && datasetKeys.isEmpty()) {
            return;
        }
        jdbcTemplate.query(
            """
            select a.code, a.name as api_name, a.dataset_id, d.name as dataset_name, d.source_id,
                   d.hive_database, d.hive_table
              from svc_api a
              join catalog_dataset d on d.id = a.dataset_id
             where a.dataset_id is not null
            """,
            rs -> {
                String apiKey = CatalogAssetKey.codeAsset(CatalogAssetType.API_SERVICE, "default", rs.getString("code"));
                String datasetKey = CatalogAssetKey.dataset(uuid(rs, "source_id"), rs.getString("hive_database"), rs.getString("hive_database"), rs.getString("hive_table"), rs.getString("dataset_name"));
                AssetRef api = ref(CatalogAssetType.API_SERVICE, apiKey);
                AssetRef dataset = ref(CatalogAssetType.DATASET, datasetKey);
                if (apiKeys.contains(apiKey)) {
                    add(result, api, relationship("SERVES", "OUTGOING", dataset, rs.getString("dataset_name"), "/catalog/datasets/" + rs.getString("dataset_id")));
                }
                if (datasetKeys.contains(datasetKey)) {
                    add(result, dataset, relationship("SERVED_BY", "INCOMING", api, rs.getString("api_name"), "/services/apis"));
                }
            }
        );
    }

    private void hydrateIndicatorDatasetRelations(
        Map<AssetRef, List<AssetRelationship>> result,
        Map<CatalogAssetType, Set<String>> keysByType
    ) {
        Set<String> indicatorKeys = keysByType.getOrDefault(CatalogAssetType.GOV_INDICATOR, Set.of());
        Set<String> datasetKeys = keysByType.getOrDefault(CatalogAssetType.DATASET, Set.of());
        if (indicatorKeys.isEmpty() && datasetKeys.isEmpty()) {
            return;
        }
        jdbcTemplate.query(
            """
            select i.code, i.name as indicator_name, d.id as dataset_id, d.name as dataset_name,
                   d.source_id, d.hive_database, d.hive_table
              from gov_indicator_definition i
              join catalog_dataset d on d.id::text = i.dataset_id
             where i.dataset_id is not null
            """,
            rs -> {
                String indicatorKey = CatalogAssetKey.codeAsset(CatalogAssetType.GOV_INDICATOR, "default", rs.getString("code"));
                String datasetKey = CatalogAssetKey.dataset(uuid(rs, "source_id"), rs.getString("hive_database"), rs.getString("hive_database"), rs.getString("hive_table"), rs.getString("dataset_name"));
                AssetRef indicator = ref(CatalogAssetType.GOV_INDICATOR, indicatorKey);
                AssetRef dataset = ref(CatalogAssetType.DATASET, datasetKey);
                if (indicatorKeys.contains(indicatorKey)) {
                    add(result, indicator, relationship("CALCULATED_FROM", "OUTGOING", dataset, rs.getString("dataset_name"), "/catalog/datasets/" + rs.getString("dataset_id")));
                }
                if (datasetKeys.contains(datasetKey)) {
                    add(result, dataset, relationship("SUPPORTS_INDICATOR", "INCOMING", indicator, rs.getString("indicator_name"), "/governance/indicators/dictionary"));
                }
            }
        );
    }

    private Map<CatalogAssetType, Set<String>> groupKeys(Set<AssetRef> assets) {
        Map<CatalogAssetType, Set<String>> result = new EnumMap<>(CatalogAssetType.class);
        for (AssetRef asset : assets) {
            CatalogAssetType type = CatalogAssetType.from(asset.assetType());
            result.computeIfAbsent(type, ignored -> new LinkedHashSet<>()).add(asset.assetKey());
        }
        return result;
    }

    private void add(Map<AssetRef, List<AssetRelationship>> result, AssetRef source, AssetRelationship relation) {
        List<AssetRelationship> relations = result.get(source);
        if (relations != null) {
            relations.add(relation);
        }
    }

    private AssetRelationship relationship(
        String relationType,
        String direction,
        AssetRef target,
        String displayName,
        String detailRoute
    ) {
        return new AssetRelationship(relationType, direction, target.assetType(), target.assetKey(), displayName, detailRoute);
    }

    private AssetRef ref(CatalogAssetType type, String key) {
        return new AssetRef(type.name(), key);
    }

    private String screenId(String code) {
        if (!StringUtils.hasText(code) || !code.toLowerCase(Locale.ROOT).startsWith("screen-") || code.length() <= 7) {
            throw new IllegalStateException("看板缺少规范 screen-* 编码");
        }
        return code.substring(7);
    }

    private UUID uuid(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) {
            return null;
        }
        return value instanceof UUID uuid ? uuid : UUID.fromString(value.toString());
    }

    private Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private String governanceStatus(String lifecycleStatus) {
        String normalized = lifecycleStatus == null ? "" : lifecycleStatus.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "PUBLISHED", "CURRENT", "ONLINE", "ACTIVE" -> "GOVERNED";
            default -> "INCOMPLETE";
        };
    }

    private String reliableValidationStatus(String status) {
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "PASSED", "SUCCESS" -> "PASSED";
            case "FAILED", "FAILURE" -> "FAILED";
            default -> "UNKNOWN";
        };
    }

    private String normalizeClassification(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "DATA_PUBLIC" -> "PUBLIC";
            case "DATA_INTERNAL" -> "INTERNAL";
            case "DATA_SECRET" -> "SECRET";
            case "DATA_CONFIDENTIAL" -> "CONFIDENTIAL";
            default -> value.trim().toUpperCase(Locale.ROOT);
        };
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private record FamilySpec(
        CatalogAssetType assetType,
        String selectColumns,
        String fromClause,
        String baseWhereClause,
        String orderByClause,
        String idColumn,
        String uuidKeyPrefix,
        String assetKeyExpr,
        List<String> constantSearchTexts,
        List<String> keywordSearchExprs,
        String domainExpr,
        String classificationColumn,
        String warehouseLayerExpr,
        String ownerDeptColumn,
        String statusColumn,
        String constantGovernanceStatus,
        String qualityColumn,
        String constantQualityStatus,
        RowMapper<OwnerAsset> rowMapper
    ) {}

    private record WhereClause(boolean impossible, String sql, List<Object> params) {
        private static final WhereClause IMPOSSIBLE = new WhereClause(true, "1 = 0", List.of());

        static WhereClause alwaysFalse() {
            return IMPOSSIBLE;
        }
    }

    /**
     * Immutable filter & visibility pushdown descriptor for per-family owner queries.
     *
     * <p>{@code tagAssetKeys == null} means no pre-resolved key IN-clause filter is applied
     * (either no tag filter was requested, or {@code tagIds} is used as an {@code EXISTS} subquery
     * fallback). A non-null empty {@code tagAssetKeys} set indicates the tag filter matched zero
     * assets for the family and immediately short-circuits the query.
     */
    public record OwnerQueryFilter(
        String keyword,
        UUID domainId,
        boolean domainUnassigned,
        String classification,
        Boolean unclassified,
        String warehouseLayer,
        String ownerDept,
        String governanceStatus,
        String qualityStatus,
        boolean visibilityRestricted,
        boolean departmentPrivileged,
        Set<String> disallowedClassifications,
        String visibleActiveDept,
        Set<String> visibleRootDepts,
        Set<String> tagAssetKeys,
        List<UUID> tagIds
    ) {
        public OwnerQueryFilter {
            keyword = trimToNull(keyword);
            classification = trimToNull(classification);
            warehouseLayer = trimToNull(warehouseLayer);
            ownerDept = trimToNull(ownerDept);
            governanceStatus = trimToNull(governanceStatus);
            qualityStatus = trimToNull(qualityStatus);
            disallowedClassifications = disallowedClassifications == null ? Set.of() : Set.copyOf(disallowedClassifications);
            visibleActiveDept = trimToNull(visibleActiveDept);
            visibleRootDepts = visibleRootDepts == null ? Set.of() : Set.copyOf(visibleRootDepts);
            tagAssetKeys = tagAssetKeys == null ? null : Set.copyOf(tagAssetKeys);
            tagIds = tagIds == null ? List.of() : List.copyOf(tagIds);
        }

        public static OwnerQueryFilter empty() {
            return new OwnerQueryFilter(
                null,
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                false,
                Set.of(),
                null,
                Set.of(),
                null,
                List.of()
            );
        }

        public OwnerQueryFilter withTagFilter(Set<String> resolvedAssetKeys, List<UUID> requestedTagIds) {
            return new OwnerQueryFilter(
                keyword,
                domainId,
                domainUnassigned,
                classification,
                unclassified,
                warehouseLayer,
                ownerDept,
                governanceStatus,
                qualityStatus,
                visibilityRestricted,
                departmentPrivileged,
                disallowedClassifications,
                visibleActiveDept,
                visibleRootDepts,
                resolvedAssetKeys,
                requestedTagIds
            );
        }
    }

    public record OwnerAsset(
        UUID resourceId,
        CatalogAssetType assetType,
        String assetKey,
        String displayName,
        String description,
        String subtype,
        String service,
        UUID domainId,
        String classification,
        String warehouseLayer,
        String owner,
        String ownerDept,
        String lifecycleStatus,
        String governanceStatus,
        String qualityStatus,
        Instant updatedAt,
        String detailRoute
    ) {}

    public record AssetRelationship(
        String relationType,
        String direction,
        String assetType,
        String assetKey,
        String displayName,
        String detailRoute
    ) {}
}
