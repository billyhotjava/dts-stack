package com.yuzhi.dts.platform.service.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Lightweight read-only State-Pull resolver for a dataset's best-known numeric data volume
 * (storage bytes or row count) from local catalog metadata tables.
 */
@Component
public class CatalogDatasetVolumeResolver {

    private static final Logger LOG = LoggerFactory.getLogger(CatalogDatasetVolumeResolver.class);

    private static final List<String> BYTE_KEYS = List.of(
        "sizeInByte",
        "size_in_byte",
        "sizeInBytes",
        "sizeBytes",
        "totalSize",
        "dataSize"
    );

    private static final List<String> ROW_KEYS = List.of(
        "rowCount",
        "row_count",
        "rows",
        "numRows"
    );

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    public CatalogDatasetVolumeResolver(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    public CatalogDatasetVolumeResolver(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new ObjectMapper());
    }

    public Long resolveVolume(CatalogDataset dataset) {
        return dataset == null ? null : resolveVolume(dataset.getId());
    }

    public Long resolveVolume(UUID datasetId) {
        if (datasetId == null || jdbcTemplate == null) {
            return null;
        }
        Long fromOm = resolveFromOpenMetadataCache(datasetId);
        if (fromOm != null) {
            return fromOm;
        }
        Long fromQuality = resolveFromQualityRun(datasetId);
        if (fromQuality != null) {
            return fromQuality;
        }
        Long fromQuery = resolveFromQueryExecution(datasetId);
        if (fromQuery != null) {
            return fromQuery;
        }
        Long fromLocalPg = resolveFromLocalPostgresStats(datasetId);
        if (fromLocalPg != null) {
            return fromLocalPg;
        }
        return resolveFromLatestLifecycleEvent(datasetId);
    }

    protected boolean tableExists(String tableName) {
        if (jdbcTemplate == null || !StringUtils.hasText(tableName)) {
            return false;
        }
        try {
            Boolean exists = jdbcTemplate.queryForObject(
                "select to_regclass(?) is not null",
                Boolean.class,
                tableName
            );
            return Boolean.TRUE.equals(exists);
        } catch (DataAccessException ex) {
            LOG.debug("Unable to verify existence of table {}: {}", tableName, ex.getMessage());
            return false;
        }
    }

    private Long resolveFromOpenMetadataCache(UUID datasetId) {
        if (!tableExists("om_asset_cache")) {
            return null;
        }
        if (tableExists("catalog_asset_extension")) {
            Long volume = queryOpenMetadataProfile(
                """
                select o.profile_json, o.raw_json
                  from catalog_asset_extension e
                  join om_asset_cache o on o.id = e.om_asset_id
                 where e.legacy_dataset_id = ?
                   and (o.profile_json is not null or o.raw_json is not null)
                 order by o.last_synced_at desc nulls last, o.last_modified_date desc nulls last, o.id desc
                 limit 1
                """,
                datasetId
            );
            if (volume != null) {
                return volume;
            }
        }
        if (tableExists("catalog_asset_mapping")) {
            Long volume = queryOpenMetadataProfile(
                """
                select o.profile_json, o.raw_json
                  from catalog_asset_mapping m
                  join om_asset_cache o on lower(o.fqn) = lower(m.fqn)
                 where m.legacy_dataset_id = ?
                   and (o.profile_json is not null or o.raw_json is not null)
                 order by o.last_synced_at desc nulls last, o.last_modified_date desc nulls last, o.id desc
                 limit 1
                """,
                datasetId
            );
            if (volume != null) {
                return volume;
            }
        }
        if (tableExists("catalog_dataset")) {
            return queryOpenMetadataProfile(
                """
                select o.profile_json, o.raw_json
                  from catalog_dataset d
                  join om_asset_cache o
                    on lower(coalesce(o.table_name, '')) = lower(coalesce(nullif(trim(d.hive_table), ''), d.name))
                   and (
                         nullif(trim(coalesce(d.hive_database, '')), '') is null
                         or lower(coalesce(o.schema_name, '')) = lower(trim(d.hive_database))
                         or lower(coalesce(o.database_name, '')) = lower(trim(d.hive_database))
                       )
                 where d.id = ?
                   and (o.profile_json is not null or o.raw_json is not null)
                 order by o.last_synced_at desc nulls last, o.last_modified_date desc nulls last, o.id desc
                 limit 1
                """,
                datasetId
            );
        }
        return null;
    }

    private Long queryOpenMetadataProfile(String sql, UUID datasetId) {
        try {
            List<ProfilePair> rows = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new ProfilePair(rs.getString("profile_json"), rs.getString("raw_json")),
                datasetId
            );
            for (ProfilePair row : rows) {
                Long volume = extractVolumeFromJson(row.profileJson());
                if (volume != null) {
                    return volume;
                }
                volume = extractVolumeFromJson(row.rawJson());
                if (volume != null) {
                    return volume;
                }
            }
        } catch (DataAccessException ex) {
            LOG.debug("Failed reading OpenMetadata profile volume for dataset {}: {}", datasetId, ex.getMessage());
        }
        return null;
    }

    private Long resolveFromQualityRun(UUID datasetId) {
        if (!tableExists("gov_quality_run")) {
            return null;
        }
        return queryFirstNonNegativeLong(
            """
            select rows_total::bigint as volume
              from gov_quality_run
             where dataset_id = ?
               and rows_total is not null
               and rows_total >= 0
             order by coalesce(finished_at, created_date) desc nulls last, id desc
             limit 1
            """,
            datasetId
        );
    }

    private Long resolveFromQueryExecution(UUID datasetId) {
        if (!tableExists("query_execution")) {
            return null;
        }
        return queryFirstNonNegativeLong(
            """
            select coalesce(nullif(bytes_processed, 0), nullif(row_count, 0), bytes_processed, row_count) as volume
              from query_execution
             where dataset_id = ?
               and (bytes_processed is not null or row_count is not null)
               and coalesce(bytes_processed, row_count) >= 0
             order by coalesce(finished_at, created_date) desc nulls last, id desc
             limit 1
            """,
            datasetId
        );
    }

    private Long resolveFromLocalPostgresStats(UUID datasetId) {
        if (!tableExists("catalog_dataset")) {
            return null;
        }
        boolean hasTableSchema = tableExists("catalog_table_schema");
        String sql = hasTableSchema
            ? """
            select case
                       when pg_total_relation_size(c.oid) > 0 then pg_total_relation_size(c.oid)::bigint
                       when coalesce(s.n_live_tup, 0) > 0 then s.n_live_tup::bigint
                       when c.reltuples >= 0 then c.reltuples::bigint
                       else null
                   end as volume,
                   d.type as dataset_type,
                   d.tags as dataset_tags
              from catalog_dataset d
              left join lateral (
                   select t.name as table_name
                     from catalog_table_schema t
                    where t.dataset_id = d.id
                    order by t.last_modified_date desc nulls last, t.id desc
                    limit 1
              ) ts on true
              join pg_namespace n
                on lower(n.nspname) = lower(coalesce(nullif(trim(d.hive_database), ''), 'public'))
               and n.nspname not in ('pg_catalog', 'information_schema')
              join pg_class c
                on c.relnamespace = n.oid
               and c.relkind in ('r', 'p', 'm')
               and lower(c.relname) = lower(coalesce(nullif(trim(d.hive_table), ''), nullif(trim(ts.table_name), ''), d.name))
              left join pg_stat_user_tables s
                on s.relid = c.oid
             where d.id = ?
             limit 1
            """
            : """
            select case
                       when pg_total_relation_size(c.oid) > 0 then pg_total_relation_size(c.oid)::bigint
                       when coalesce(s.n_live_tup, 0) > 0 then s.n_live_tup::bigint
                       when c.reltuples >= 0 then c.reltuples::bigint
                       else null
                   end as volume,
                   d.type as dataset_type,
                   d.tags as dataset_tags
              from catalog_dataset d
              join pg_namespace n
                on lower(n.nspname) = lower(coalesce(nullif(trim(d.hive_database), ''), 'public'))
               and n.nspname not in ('pg_catalog', 'information_schema')
              join pg_class c
                on c.relnamespace = n.oid
               and c.relkind in ('r', 'p', 'm')
               and lower(c.relname) = lower(coalesce(nullif(trim(d.hive_table), ''), d.name))
              left join pg_stat_user_tables s
                on s.relid = c.oid
             where d.id = ?
             limit 1
            """;
        return queryLocalPostgresStatsVolume(sql, datasetId);
    }

    private Long queryLocalPostgresStatsVolume(String sql, UUID datasetId) {
        try {
            List<LocalPostgresVolumeRow> rows = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    long value = rs.getLong("volume");
                    Long volume = rs.wasNull() ? null : value;
                    return new LocalPostgresVolumeRow(
                        volume,
                        rs.getString("dataset_type"),
                        rs.getString("dataset_tags")
                    );
                },
                datasetId
            );
            for (LocalPostgresVolumeRow row : rows) {
                if (row.volume() != null && row.volume() >= 0L && isPostgresOrManagedCopy(row.type(), row.tags())) {
                    return row.volume();
                }
            }
        } catch (DataAccessException ex) {
            LOG.debug("Volume lookup query skipped for dataset {}: {}", datasetId, ex.getMessage());
        }
        return null;
    }

    private boolean isPostgresOrManagedCopy(String type, String tags) {
        if (StringUtils.hasText(type)) {
            String normalized = type.trim().toLowerCase(Locale.ROOT);
            if ("postgresql".equals(normalized) || "postgres".equals(normalized) || "pg".equals(normalized)) {
                return true;
            }
        }
        return ManagedCopyTagSupport.hasManagedCopyTag(tags);
    }

    private Long resolveFromLatestLifecycleEvent(UUID datasetId) {
        if (!tableExists("catalog_lifecycle_event")) {
            return null;
        }
        return queryFirstNonNegativeLong(
            """
            select data_volume as volume
              from catalog_lifecycle_event
             where dataset_id = ?
               and data_volume is not null
               and data_volume >= 0
             order by occurred_at desc, id desc
             limit 1
            """,
            datasetId
        );
    }

    private Long queryFirstNonNegativeLong(String sql, UUID datasetId) {
        try {
            List<Long> values = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> {
                    long value = rs.getLong("volume");
                    return rs.wasNull() ? null : value;
                },
                datasetId
            );
            for (Long value : values) {
                if (value != null && value >= 0L) {
                    return value;
                }
            }
        } catch (DataAccessException ex) {
            LOG.debug("Volume lookup query skipped for dataset {}: {}", datasetId, ex.getMessage());
        }
        return null;
    }

    Long extractVolumeFromJson(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            if (root == null || !root.isObject()) {
                return null;
            }
            List<JsonNode> scopes = new ArrayList<>(3);
            scopes.add(root);
            JsonNode profile = root.get("profile");
            if (profile != null && profile.isObject()) {
                scopes.add(profile);
            }
            JsonNode tableProfile = root.get("tableProfile");
            if (tableProfile != null && tableProfile.isObject()) {
                scopes.add(tableProfile);
            }
            Long zeroFallback = null;
            for (JsonNode scope : scopes) {
                Long bytes = findNonNegativeLong(scope, BYTE_KEYS);
                if (bytes != null && bytes > 0L) {
                    return bytes;
                }
                if (bytes != null && zeroFallback == null) {
                    zeroFallback = bytes;
                }
            }
            for (JsonNode scope : scopes) {
                Long rows = findNonNegativeLong(scope, ROW_KEYS);
                if (rows != null && rows > 0L) {
                    return rows;
                }
                if (rows != null && zeroFallback == null) {
                    zeroFallback = rows;
                }
            }
            return zeroFallback;
        } catch (Exception ex) {
            LOG.debug("Unable to parse volume JSON: {}", ex.getMessage());
            return null;
        }
    }

    private Long findNonNegativeLong(JsonNode node, List<String> keys) {
        for (String key : keys) {
            JsonNode value = node.get(key);
            if (value == null || value.isNull()) {
                continue;
            }
            if (value.isIntegralNumber() || value.isFloatingPointNumber()) {
                long candidate = value.asLong(-1L);
                if (candidate >= 0L) {
                    return candidate;
                }
            } else if (value.isTextual()) {
                String text = value.asText().trim();
                if (!text.isEmpty()) {
                    try {
                        long candidate = Long.parseLong(text);
                        if (candidate >= 0L) {
                            return candidate;
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore non-numeric text
                    }
                }
            }
        }
        return null;
    }

    private record ProfilePair(String profileJson, String rawJson) {}

    private record LocalPostgresVolumeRow(Long volume, String type, String tags) {}
}
