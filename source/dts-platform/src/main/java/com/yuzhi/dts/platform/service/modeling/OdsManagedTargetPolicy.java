package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Internal read-only target classification policy (F2/S14/T01):
 * determines whether requested physical tables/views belong to model-derived outputs (DWD/DWS/ADS/DIM/STG).
 * The ordinary ingestion policy also reports ownership evidence for destructive file rebuilds.
 */
@Service
public class OdsManagedTargetPolicy {

    public static final int MAX_TARGETS = 1000;
    public static final String CATEGORY_MODEL_DERIVED = "MODEL_DERIVED";
    public static final String CATEGORY_INGESTION_ALLOWED = "INGESTION_ALLOWED";

    private final NamedParameterJdbcTemplate jdbc;
    private final DbtConfigService config;
    private final ModelMaterializationProperties properties;

    public OdsManagedTargetPolicy(JdbcTemplate jdbc, DbtConfigService config, ModelMaterializationProperties properties) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.config = config;
        this.properties = properties;
    }

    /** Rebuild requests carry the OID observed under the lock on the original relation. */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Target(
        @Size(max = 128) String database,
        @Pattern(regexp = "|[A-Za-z_][A-Za-z0-9_]{0,62}") String schema,
        @NotBlank @Pattern(regexp = "[A-Za-z_][A-Za-z0-9_]{0,62}") String table,
        @Positive Long objectId
    ) {
        public Target(String database, String schema, String table) {
            this(database, schema, table, null);
        }
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Request(
        UUID dataSourceId,
        @NotEmpty @Size(max = MAX_TARGETS) List<@NotNull @Valid Target> targets,
        Long taskId
    ) {
        public Request(UUID dataSourceId, List<Target> targets) {
            this(dataSourceId, targets, null);
        }
    }

    public record DownstreamModelSummary(String modelName, String layer, String ownerDept) {
        public DownstreamModelSummary(String modelName, String layer) {
            this(modelName, layer, null);
        }
    }

    public record TargetDecision(
        String database,
        String schema,
        String table,
        String category,
        boolean ingestionAllowed,
        boolean structureMutationAllowed,
        List<DownstreamModelSummary> downstreamModels,
        boolean managedStg,
        Boolean modelOwnedOds,
        @JsonInclude(JsonInclude.Include.ALWAYS) Long objectId
    ) {
        public TargetDecision {
            downstreamModels = downstreamModels == null ? List.of() : List.copyOf(downstreamModels);
        }
    }

    public record Decision(
        String category,
        boolean ingestionAllowed,
        boolean structureMutationAllowed,
        Long compatibleWriteObjectId,
        List<DownstreamModelSummary> downstreamModels,
        List<TargetDecision> items
    ) {
        public Decision {
            downstreamModels = downstreamModels == null ? List.of() : List.copyOf(downstreamModels);
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public Decision inspect(Request request) {
        if (request == null || request.targets() == null || request.targets().isEmpty() || request.targets().size() > MAX_TARGETS) {
            throw new IllegalArgumentException("ODS_TARGET_IDENTITY_REQUIRED");
        }
        DbtConfigService.DbtWorkspaceConfig runtime = loadRuntimeConfig();
        UUID runtimeSource = runtime == null ? null : runtime.targetDataSourceId();
        boolean matchesRuntimeLake = request.dataSourceId() == null || request.dataSourceId().equals(runtimeSource);

        List<NormalizedTarget> normalized = new ArrayList<>(request.targets().size());
        for (Target t : request.targets()) {
            normalized.add(new NormalizedTarget(
                t.database() == null ? "" : t.database().trim(),
                StringUtils.hasText(t.schema()) ? t.schema().trim() : "public",
                t.table().trim(),
                t.objectId()
            ));
        }

        Map<String, TargetRegistration> registrations = findTargetRegistrations(request.dataSourceId(), matchesRuntimeLake, runtime, normalized);
        Set<String> allowedTableNames = new LinkedHashSet<>();
        for (NormalizedTarget nt : normalized) {
            if (!registrations.getOrDefault(nt.key(), TargetRegistration.UNREGISTERED).modelDerived()) {
                allowedTableNames.add(nt.table().toLowerCase(Locale.ROOT));
            }
        }
        Map<String, List<DownstreamModelSummary>> downstreamByTable = matchesRuntimeLake
            ? findDownstreamModelSummaries(allowedTableNames)
            : Map.of();

        List<TargetDecision> items = new ArrayList<>(normalized.size());
        boolean anyDerived = false;
        LinkedHashSet<DownstreamModelSummary> aggregatedDownstream = new LinkedHashSet<>();
        for (NormalizedTarget nt : normalized) {
            TargetRegistration registration = registrations.getOrDefault(nt.key(), TargetRegistration.UNREGISTERED);
            if (registration.modelDerived()) {
                anyDerived = true;
                items.add(new TargetDecision(
                    nt.database(),
                    nt.schema(),
                    nt.table(),
                    CATEGORY_MODEL_DERIVED,
                    false,
                    false,
                    List.of(),
                    registration.managedStg(),
                    registration.modelOwnedOds(),
                    nt.objectId()
                ));
            } else {
                List<DownstreamModelSummary> refs = downstreamByTable.getOrDefault(nt.table().toLowerCase(Locale.ROOT), List.of());
                aggregatedDownstream.addAll(refs);
                items.add(new TargetDecision(
                    nt.database(),
                    nt.schema(),
                    nt.table(),
                    CATEGORY_INGESTION_ALLOWED,
                    true,
                    true,
                    refs,
                    false,
                    registration.modelOwnedOds(),
                    nt.objectId()
                ));
            }
        }
        String topCategory = anyDerived ? CATEGORY_MODEL_DERIVED : CATEGORY_INGESTION_ALLOWED;
        boolean allowed = !anyDerived;
        return new Decision(
            topCategory,
            allowed,
            allowed,
            null,
            List.copyOf(aggregatedDownstream),
            List.copyOf(items)
        );
    }

    private Map<String, TargetRegistration> findTargetRegistrations(
        UUID dataSourceId,
        boolean matchesRuntimeLake,
        DbtConfigService.DbtWorkspaceConfig runtime,
        List<NormalizedTarget> targets
    ) {
        if (targets.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> params = new HashMap<>();
        params.put("source", dataSourceId);
        params.put("execution", properties.getExecutionTargetKey());
        params.put("matchesRuntime", matchesRuntimeLake);
        params.put("runtimeSchema", runtime != null && StringUtils.hasText(runtime.schema()) ? runtime.schema().trim() : "public");
        params.put("runtimeDatabase", runtime != null && StringUtils.hasText(runtime.database()) ? runtime.database().trim() : null);
        List<String> rows = new ArrayList<>(targets.size());
        for (int i = 0; i < targets.size(); i++) {
            NormalizedTarget t = targets.get(i);
            params.put("d" + i, t.database());
            params.put("s" + i, t.schema());
            params.put("t" + i, t.table());
            params.put("o" + i, t.objectId());
            rows.add("(cast(:d" + i + " as text),cast(:s" + i + " as text),cast(:t" + i + " as text),cast(:o" + i + " as bigint))");
        }
        String valuesClause = String.join(",", rows);
        List<Map.Entry<String, TargetRegistration>> matched = jdbc.query(
            """
            with requested(database_name, schema_name, identifier, object_id) as (values %s),
            classified as (
                select r.*, (:matchesRuntime and exists (
                    select 1
                      from modeling_dbt_artifact a
                      join modeling_model_spec m on m.id = a.model_spec_id and a.revision = m.revision
                     where a.node_kind = 'STG'
                       and upper(coalesce(m.status, '')) not in ('DELETED', 'RETIRED_TO_TEMPLATE')
                       and m.import_reset_id is null
                       and lower(cast(:runtimeSchema as text)) = lower(r.schema_name)
                       and lower(split_part(a.dbt_unique_id, '.', 3)) = lower(r.identifier)
                )) as stg_artifact
                  from requested r
            )
            select distinct r.database_name || '|' || r.schema_name || '|' || r.identifier
                       || coalesce('|' || cast(r.object_id as text), '') as target_key,
                   (
                       :matchesRuntime and cast(:source as uuid) is not null and r.database_name <> ''
                       and (cast(:runtimeDatabase as text) is null or cast(:runtimeDatabase as text) = r.database_name)
                       and (
                           (r.stg_artifact and cast(:runtimeSchema as text) = r.schema_name and exists (
                               select 1
                                 from modeling_dbt_artifact a
                                 join modeling_model_spec m on m.id = a.model_spec_id and a.revision = m.revision
                                 join modeling_model_implementation i
                                   on i.model_spec_id = m.id and i.tenant_id = m.tenant_id and i.status = 'ACTIVE'
                                where a.node_kind = 'STG'
                                  and a.artifact_type in ('SQL', 'STG_SQL')
                                  and a.status in ('IMPORTED', 'COMPILED')
                                  and lower(a.materialization) = 'view'
                                  and upper(coalesce(m.status, '')) not in ('DELETED', 'RETIRED_TO_TEMPLATE')
                                  and m.import_reset_id is null
                                  and i.model_revision = m.revision
                                  and i.model_checksum = m.current_checksum and a.model_checksum = m.current_checksum
                                  and a.implementation_revision = i.implementation_revision
                                  and split_part(a.dbt_unique_id, '.', 3) = r.identifier
                           ))
                           or exists (
                               select 1
                                 from modeling_physical_relation_observation o
                                 join modeling_model_spec m on m.id = o.model_spec_id and m.tenant_id = o.tenant_id
                                 join modeling_model_implementation i
                                   on i.model_spec_id = m.id and i.tenant_id = m.tenant_id and i.status = 'ACTIVE'
                                where upper(m.layer) = 'STG'
                                  and upper(coalesce(m.status, '')) not in ('DELETED', 'RETIRED_TO_TEMPLATE')
                                  and m.import_reset_id is null
                                  and o.verified and o.relation_exists and lower(o.actual_type) = 'view'
                                  and o.model_revision = m.revision and o.model_checksum = m.current_checksum
                                  and i.model_revision = m.revision and i.model_checksum = m.current_checksum
                                  and o.implementation_revision = i.implementation_revision
                                  and o.implementation_checksum = i.current_implementation_checksum
                                  and o.data_source_id = cast(:source as uuid)
                                  and o.database_name = r.database_name and o.schema_name = r.schema_name and o.identifier = r.identifier
                           )
                       )
                   ) as managed_stg,
                   case when owned.confirmed then true
                        when owned.has_registration or cast(:source as uuid) is null or r.database_name = '' then null
                        else false end as model_owned_ods,
                   (
                       r.stg_artifact
                       or exists (
                           select 1
                             from modeling_physical_relation_observation o
                             join modeling_model_spec m on m.id = o.model_spec_id and m.tenant_id = o.tenant_id
                            where o.verified = true
                              and o.relation_exists = true
                              and upper(coalesce(m.status, '')) not in ('DELETED', 'RETIRED_TO_TEMPLATE')
                              and m.import_reset_id is null
                              and not (upper(coalesce(m.model_type, '')) = 'SOURCE' and upper(coalesce(m.layer, '')) = 'ODS')
                              and lower(o.schema_name) = lower(r.schema_name)
                              and lower(o.identifier) = lower(r.identifier)
                              and (r.database_name = '' or lower(o.database_name) = lower(r.database_name))
                              and (
                                  (cast(:source as uuid) is not null and o.data_source_id = cast(:source as uuid))
                                  or (:matchesRuntime and (o.data_source_id is null or cast(:source as uuid) is null))
                              )
                       )
                       or (:matchesRuntime and exists (
                           select 1
                             from modeling_model_implementation i
                             join modeling_model_spec m on m.id = i.model_spec_id and m.tenant_id = i.tenant_id
                            where i.status = 'ACTIVE'
                              and upper(coalesce(m.status, '')) not in ('DELETED', 'RETIRED_TO_TEMPLATE')
                              and m.import_reset_id is null
                              and not (upper(coalesce(m.model_type, '')) = 'SOURCE' and upper(coalesce(m.layer, '')) = 'ODS')
                              and lower(coalesce(nullif(i.settings_json->>'targetSchema', ''), cast(:runtimeSchema as text))) = lower(r.schema_name)
                              and lower(coalesce(i.settings_json->>'targetPhysicalName', '')) = lower(r.identifier)
                       ))
                   ) as model_derived
              from classified r
              cross join lateral (
                  select count(*) > 0 as has_registration,
                         coalesce(bool_or(t.data_source_id = cast(:source as uuid) or t.object_id = r.object_id), false) as confirmed
                    from modeling_ods_target t
                   where t.database_name = r.database_name and t.schema_name = r.schema_name and t.identifier = r.identifier
              ) owned
            """.formatted(valuesClause),
            params,
            (rs, n) -> Map.entry(rs.getString("target_key"), new TargetRegistration(
                rs.getBoolean("model_derived"), rs.getBoolean("managed_stg"), rs.getObject("model_owned_ods", Boolean.class)
            ))
        );
        return matched.stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /**
     * Read-only summary of downstream non-ODS models referencing the requested physical tables.
     * Includes ownerDept so dts-ingestion can mask cross-department model names per viewer visibility.
     */
    private Map<String, List<DownstreamModelSummary>> findDownstreamModelSummaries(Set<String> tableNames) {
        if (tableNames == null || tableNames.isEmpty()) {
            return Map.of();
        }
        Map<String, LinkedHashSet<DownstreamModelSummary>> byTable = new LinkedHashMap<>();
        List<String> lowerTables = tableNames.stream().map(t -> t.toLowerCase(Locale.ROOT)).toList();
        Map<String, Object> params = Map.of("tables", lowerTables);
        jdbc.query(
            """
            with requested_tables(table_name) as (select unnest(ARRAY[ :tables ]::text[]))
            select distinct rt.table_name,
                            m.name as model_name,
                            coalesce(m.layer, m.model_type, 'MODEL') as layer,
                            p.owner_department_id as owner_dept
              from requested_tables rt
              join modeling_model_spec m
                on upper(coalesce(m.status, '')) not in ('DELETED', 'RETIRED_TO_TEMPLATE')
               and m.import_reset_id is null
               and not (upper(coalesce(m.model_type, '')) = 'SOURCE' and upper(coalesce(m.layer, '')) = 'ODS')
              left join modeling_warehouse_plan p
                on p.id = m.plan_id and p.tenant_id = m.tenant_id
              left join modeling_model_implementation i
                on i.model_spec_id = m.id and i.tenant_id = m.tenant_id and i.status = 'ACTIVE'
              join modeling_dbt_artifact a
                on a.model_spec_id = m.id
               and a.revision = m.revision
               and (i.id is null or a.implementation_revision = i.implementation_revision)
               and a.artifact_type = 'SQL'
               and position('ref(' in lower(a.content)) > 0
               and (
                   lower(a.content) like '%ref(''' || rt.table_name || ''')%'
                   or lower(a.content) like '%ref("' || rt.table_name || '")%'
                   or lower(a.content) like '%,''' || rt.table_name || ''')%'
                   or lower(a.content) like '%,"' || rt.table_name || '")%'
                   or lower(a.content) like '%, ''' || rt.table_name || ''')%'
                   or lower(a.content) like '%, "' || rt.table_name || '")%'
               )
             order by rt.table_name, m.name
            """,
            params,
            rs -> {
                String tbl = rs.getString("table_name");
                String modelName = rs.getString("model_name");
                String layer = rs.getString("layer");
                String ownerDept = rs.getString("owner_dept");
                if (StringUtils.hasText(tbl) && StringUtils.hasText(modelName)) {
                    byTable
                        .computeIfAbsent(tbl.toLowerCase(Locale.ROOT), ignored -> new LinkedHashSet<>())
                        .add(new DownstreamModelSummary(modelName, layer, ownerDept));
                }
            }
        );
        Map<String, List<DownstreamModelSummary>> result = new LinkedHashMap<>();
        byTable.forEach((k, v) -> result.put(k, List.copyOf(v)));
        return result;
    }

    private DbtConfigService.DbtWorkspaceConfig loadRuntimeConfig() {
        if (config == null) {
            return null;
        }
        try {
            return config.loadRuntimeConfig();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private record NormalizedTarget(String database, String schema, String table, Long objectId) {
        String key() {
            return database + "|" + schema + "|" + table + (objectId == null ? "" : "|" + objectId);
        }
    }

    private record TargetRegistration(boolean modelDerived, boolean managedStg, Boolean modelOwnedOds) {
        private static final TargetRegistration UNREGISTERED = new TargetRegistration(false, false, null);
    }
}
