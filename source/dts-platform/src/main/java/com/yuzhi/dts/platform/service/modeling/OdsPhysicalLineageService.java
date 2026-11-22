package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Physical-table-identity lineage connector between ODS tables and downstream models (F3/S16/T02).
 * Connects ingestion -> physical ODS table -> downstream models by canonical physical table identity
 * {@code (dataSourceId, schemaName, tableName)} without requiring a SOURCE/ODS ModelSpec.
 */
@Service
public class OdsPhysicalLineageService {

    private final JdbcTemplate jdbc;
    private final DbtConfigService dbtConfigService;

    @Autowired
    public OdsPhysicalLineageService(JdbcTemplate jdbc, DbtConfigService dbtConfigService) {
        this.jdbc = jdbc;
        this.dbtConfigService = dbtConfigService;
    }

    public record PhysicalTableIdentity(UUID dataSourceId, String schemaName, String tableName) {
        public String canonicalKey() {
            String ds = dataSourceId == null ? "default-lake" : dataSourceId.toString();
            return ds + ":" + schemaName + "." + tableName;
        }
    }

    public record DownstreamLineageEdge(
        PhysicalTableIdentity upstreamPhysicalTable,
        UUID downstreamModelSpecId,
        String downstreamModelName,
        String downstreamLayer
    ) {}

    @Transactional(readOnly = true)
    public List<DownstreamLineageEdge> findDownstreamModelsForPhysicalTable(String tenantId, String schemaName, String tableName) {
        if (!StringUtils.hasText(tableName)) {
            return List.of();
        }
        String normalizedTable = tableName.trim().toLowerCase(Locale.ROOT);
        String normalizedSchema = StringUtils.hasText(schemaName)
            ? schemaName.trim().toLowerCase(Locale.ROOT)
            : resolveRuntimeSchema();
        UUID dataSourceId = resolveRuntimeDataSourceId();
        PhysicalTableIdentity identity = new PhysicalTableIdentity(dataSourceId, normalizedSchema, normalizedTable);

        List<DownstreamLineageEdge> edges = new ArrayList<>();
        Set<UUID> seen = new LinkedHashSet<>();
        jdbc.query(
            """
            select distinct m.id, m.name, coalesce(m.layer, m.model_type, 'MODEL') as layer
              from modeling_dbt_artifact a
              join modeling_model_spec m on m.id = a.model_spec_id
             where m.tenant_id = ?
               and upper(coalesce(m.status, '')) <> 'DELETED'
               and not (upper(coalesce(m.model_type, '')) = 'SOURCE' and upper(coalesce(m.layer, '')) = 'ODS')
               and a.artifact_type = 'SQL'
               and (
                   lower(a.content) like ?
                   or lower(a.content) like ?
                   or lower(a.content) like ?
                   or lower(a.content) like ?
               )
             order by m.name
            """,
            rs -> {
                UUID id = rs.getObject("id", UUID.class);
                if (id != null && seen.add(id)) {
                    edges.add(new DownstreamLineageEdge(
                        identity,
                        id,
                        rs.getString("name"),
                        rs.getString("layer")
                    ));
                }
            },
            tenantId,
            "%ref('" + normalizedTable + "')%",
            "%ref(\"" + normalizedTable + "\")%",
            "%'" + normalizedTable + "')%",
            "%\"" + normalizedTable + "\")%"
        );
        return List.copyOf(edges);
    }

    @Transactional(readOnly = true)
    public Map<String, List<PhysicalTableIdentity>> findUpstreamPhysicalTablesForModels(String tenantId, List<UUID> modelSpecIds) {
        if (modelSpecIds == null || modelSpecIds.isEmpty()) {
            return Map.of();
        }
        String schema = resolveRuntimeSchema();
        UUID dataSourceId = resolveRuntimeDataSourceId();
        Map<String, List<PhysicalTableIdentity>> result = new LinkedHashMap<>();
        for (UUID modelSpecId : modelSpecIds) {
            if (modelSpecId == null) continue;
            List<String> sqls = jdbc.queryForList(
                """
                select a.content
                  from modeling_dbt_artifact a
                  join modeling_model_spec m on m.id = a.model_spec_id
                 where m.tenant_id = ? and a.model_spec_id = ? and a.artifact_type = 'SQL'
                """,
                String.class,
                tenantId,
                modelSpecId
            );
            Set<String> refNames = new LinkedHashSet<>();
            for (String sql : sqls) {
                refNames.addAll(OdsPhysicalTablePrecheckService.extractRefNames(sql));
            }
            if (refNames.isEmpty()) continue;
            List<String> matchedTemplates = jdbc.queryForList(
                """
                select distinct lower(table_name)
                  from modeling_ods_template
                 where tenant_id = ? and lower(table_name) = any(?)
                """,
                String.class,
                tenantId,
                refNames.toArray(String[]::new)
            );
            List<PhysicalTableIdentity> identities = matchedTemplates.stream()
                .map(t -> new PhysicalTableIdentity(dataSourceId, schema, t))
                .toList();
            if (!identities.isEmpty()) {
                result.put(modelSpecId.toString(), identities);
            }
        }
        return result;
    }

    private String resolveRuntimeSchema() {
        if (dbtConfigService != null) {
            try {
                var cfg = dbtConfigService.loadRuntimeConfig();
                if (cfg != null && StringUtils.hasText(cfg.schema())) {
                    return cfg.schema().trim().toLowerCase(Locale.ROOT);
                }
            } catch (RuntimeException ignored) {}
        }
        return "public";
    }

    private UUID resolveRuntimeDataSourceId() {
        if (dbtConfigService != null) {
            try {
                var cfg = dbtConfigService.loadRuntimeConfig();
                if (cfg != null) {
                    return cfg.targetDataSourceId();
                }
            } catch (RuntimeException ignored) {}
        }
        return null;
    }
}
