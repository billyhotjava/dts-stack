package com.yuzhi.dts.platform.repository.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateColumn;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateDiff;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateRevisionView;
import com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Repository
public class OdsTemplateRepository {

    private static final TypeReference<List<OdsTemplateColumn>> COLUMNS_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<String>> STRINGS_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final ObjectMapper objectMapper;

    public OdsTemplateRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.objectMapper = objectMapper;
    }

    public record StoredTemplate(
        OdsTemplateView view,
        String contentChecksum,
        String sourceDbtUniqueId
    ) {}

    public Optional<StoredTemplate> findByPackageAndTable(String tenantId, String packageKey, String tableName) {
        List<StoredTemplate> rows = jdbc.query(
            """
            select id, code, package_key, schema_name, table_name, display_name, description,
                   domain_id, domain_code, plan_id, owner_dept, tags_json, columns_json, primary_keys_json,
                   revision, content_checksum, source_origin, source_package_checksum, source_package_date,
                   source_dbt_unique_id, updated_at
              from modeling_ods_template
             where tenant_id = ? and package_key = ? and lower(table_name) = lower(?)
            """,
            (rs, n) -> mapStoredTemplate(rs),
            tenantId,
            packageKey,
            tableName
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public Optional<StoredTemplate> findById(String tenantId, UUID id) {
        List<StoredTemplate> rows = jdbc.query(
            """
            select id, code, package_key, schema_name, table_name, display_name, description,
                   domain_id, domain_code, plan_id, owner_dept, tags_json, columns_json, primary_keys_json,
                   revision, content_checksum, source_origin, source_package_checksum, source_package_date,
                   source_dbt_unique_id, updated_at
              from modeling_ods_template
             where tenant_id = ? and id = ?
            """,
            (rs, n) -> mapStoredTemplate(rs),
            tenantId,
            id
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public Optional<StoredTemplate> findByCodeOrTableName(String tenantId, String codeOrTableName) {
        if (!StringUtils.hasText(codeOrTableName)) {
            return Optional.empty();
        }
        String key = codeOrTableName.trim();
        try {
            UUID parsedId = UUID.fromString(key);
            Optional<StoredTemplate> byId = findById(tenantId, parsedId);
            if (byId.isPresent()) {
                return byId;
            }
        } catch (IllegalArgumentException ignored) {}

        List<StoredTemplate> byCode = jdbc.query(
            """
            select id, code, package_key, schema_name, table_name, display_name, description,
                   domain_id, domain_code, plan_id, owner_dept, tags_json, columns_json, primary_keys_json,
                   revision, content_checksum, source_origin, source_package_checksum, source_package_date,
                   source_dbt_unique_id, updated_at
              from modeling_ods_template
             where tenant_id = ? and lower(code) = lower(?)
             order by updated_at desc
             limit 1
            """,
            (rs, n) -> mapStoredTemplate(rs),
            tenantId,
            key
        );
        if (!byCode.isEmpty()) {
            return Optional.of(byCode.getFirst());
        }
        List<StoredTemplate> byTable = jdbc.query(
            """
            select id, code, package_key, schema_name, table_name, display_name, description,
                   domain_id, domain_code, plan_id, owner_dept, tags_json, columns_json, primary_keys_json,
                   revision, content_checksum, source_origin, source_package_checksum, source_package_date,
                   source_dbt_unique_id, updated_at
              from modeling_ods_template
             where tenant_id = ? and lower(table_name) = lower(?)
             order by updated_at desc
             limit 1
            """,
            (rs, n) -> mapStoredTemplate(rs),
            tenantId,
            key
        );
        return byTable.isEmpty() ? Optional.empty() : Optional.of(byTable.getFirst());
    }

    public List<OdsTemplateView> findByTableNames(String tenantId, Collection<String> tableNames) {
        if (tableNames == null || tableNames.isEmpty()) {
            return List.of();
        }
        List<String> normalized = tableNames.stream()
            .filter(StringUtils::hasText)
            .map(name -> name.trim().toLowerCase(Locale.ROOT))
            .distinct()
            .toList();
        if (normalized.isEmpty()) {
            return List.of();
        }
        Map<String, Object> params = Map.of("tenantId", tenantId, "tables", normalized);
        return namedJdbc.query(
            """
            select id, code, package_key, schema_name, table_name, display_name, description,
                   domain_id, domain_code, plan_id, owner_dept, tags_json, columns_json, primary_keys_json,
                   revision, content_checksum, source_origin, source_package_checksum, source_package_date,
                   source_dbt_unique_id, updated_at
              from modeling_ods_template
             where tenant_id = :tenantId and lower(table_name) in (:tables)
             order by updated_at desc
            """,
            params,
            (rs, n) -> mapStoredTemplate(rs).view()
        );
    }

    /** Finds the physical selectors that replaced retired ODS model revisions across all stored revisions. */
    public Map<ModelRevisionRef, String> findRetiredModelTables(String tenantId, Collection<UUID> modelSpecIds) {
        if (modelSpecIds.isEmpty()) {
            return Map.of();
        }
        return namedJdbc.query(
            """
            select spec.id, rev.revision, template.table_name
              from modeling_model_spec spec
              join modeling_model_spec_revision rev
                on rev.model_spec_id = spec.id
               and rev.tenant_id = spec.tenant_id
               and rev.contract_version = 2
              left join modeling_model_implementation implementation
                on implementation.model_spec_id = spec.id
               and implementation.tenant_id = spec.tenant_id
               and implementation.import_reset_id = spec.import_reset_id
               and implementation.status = 'ACTIVE'
              join modeling_ods_template template
                on template.tenant_id = spec.tenant_id
               and (
                   (implementation.ownership = 'DBT_MANAGED'
                    and template.package_key = lower(btrim(implementation.project_key))
                    and template.source_dbt_unique_id = implementation.dbt_unique_id)
                   or (template.package_key = 'platform_ods'
                       and template.source_dbt_unique_id is null
                       and template.table_name = lower(coalesce(
                           nullif(btrim(implementation.settings_json ->> 'targetPhysicalName'), ''),
                           spec.name
                       )))
               )
             where spec.tenant_id = :tenantId
               and spec.id in (:modelSpecIds)
               and spec.contract_version = 2
               and spec.status = 'RETIRED_TO_TEMPLATE'
               and spec.model_type = 'SOURCE'
               and spec.layer = 'ODS'
            """,
            Map.of("tenantId", tenantId, "modelSpecIds", modelSpecIds),
            rows -> {
                Map<ModelRevisionRef, String> tables = new HashMap<>();
                while (rows.next()) {
                    var ref = new ModelRevisionRef(rows.getObject("id", UUID.class), rows.getInt("revision"));
                    tables.put(ref, rows.getString("table_name"));
                }
                return Map.copyOf(tables);
            }
        );
    }

    public List<OdsTemplateView> list(
        String tenantId,
        String keyword,
        UUID domainId,
        String packageKey,
        boolean globalAccess,
        String userDept
    ) {
        StringBuilder sql = new StringBuilder(
            """
            select t.id, t.code, t.package_key, t.schema_name, t.table_name, t.display_name, t.description,
                   t.domain_id, t.domain_code, t.plan_id, t.owner_dept, t.tags_json, t.columns_json, t.primary_keys_json,
                   t.revision, t.content_checksum, t.source_origin, t.source_package_checksum, t.source_package_date,
                   t.source_dbt_unique_id, t.updated_at
              from modeling_ods_template t
             where t.tenant_id = :tenantId
            """
        );
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        if (StringUtils.hasText(keyword)) {
            sql.append(
                """
                 and (
                     lower(t.code) like :kw
                     or lower(t.table_name) like :kw
                     or lower(coalesce(t.display_name, '')) like :kw
                     or lower(coalesce(t.description, '')) like :kw
                     or lower(t.package_key) like :kw
                 )
                """
            );
            params.put("kw", "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%");
        }
        if (domainId != null) {
            sql.append(" and t.domain_id = :domainId ");
            params.put("domainId", domainId);
        }
        if (StringUtils.hasText(packageKey)) {
            sql.append(" and lower(t.package_key) = lower(:packageKey) ");
            params.put("packageKey", packageKey.trim());
        }
        if (!globalAccess) {
            if (StringUtils.hasText(userDept)) {
                sql.append(
                    """
                     and (
                         (t.owner_dept is null and t.plan_id is null)
                         or lower(coalesce(t.owner_dept, '')) = lower(:userDept)
                         or exists (
                             select 1 from modeling_warehouse_plan p
                              where p.id = t.plan_id and p.tenant_id = t.tenant_id
                                and lower(coalesce(p.owner_department_id, '')) = lower(:userDept)
                         )
                     )
                    """
                );
                params.put("userDept", userDept.trim());
            } else {
                sql.append(" and t.owner_dept is null and t.plan_id is null ");
            }
        }
        sql.append(" order by t.updated_at desc, t.table_name asc ");
        return namedJdbc.query(sql.toString(), params, (rs, n) -> mapStoredTemplate(rs).view());
    }

    public boolean canDepartmentRead(String tenantId, OdsTemplateView view, String userDept) {
        if (view == null) {
            return false;
        }
        if (!StringUtils.hasText(view.ownerDept()) && view.planId() == null) {
            return true;
        }
        if (!StringUtils.hasText(userDept)) {
            return false;
        }
        if (StringUtils.hasText(view.ownerDept()) && view.ownerDept().equalsIgnoreCase(userDept.trim())) {
            return true;
        }
        if (view.planId() != null) {
            Boolean allowed = jdbc.queryForObject(
                """
                select exists (
                    select 1 from modeling_warehouse_plan
                     where id = ? and tenant_id = ? and lower(coalesce(owner_department_id, '')) = lower(?)
                )
                """,
                Boolean.class,
                view.planId(),
                tenantId,
                userDept.trim()
            );
            return Boolean.TRUE.equals(allowed);
        }
        return false;
    }

    @Transactional
    public void insertTemplate(
        UUID id,
        String tenantId,
        String code,
        String packageKey,
        String schemaName,
        String tableName,
        String displayName,
        String description,
        UUID domainId,
        String domainCode,
        UUID planId,
        String ownerDept,
        List<String> tags,
        List<OdsTemplateColumn> columns,
        List<String> primaryKeys,
        int revision,
        String contentChecksum,
        String sourceOrigin,
        String sourcePackageChecksum,
        String sourcePackageDate,
        String sourceDbtUniqueId,
        String actor,
        Instant now
    ) {
        Timestamp ts = Timestamp.from(now);
        jdbc.update(
            """
            insert into modeling_ods_template (
                id, tenant_id, code, package_key, schema_name, table_name, display_name, description,
                domain_id, domain_code, plan_id, owner_dept, tags_json, columns_json, primary_keys_json,
                revision, content_checksum, source_origin, source_package_checksum, source_package_date,
                source_dbt_unique_id, created_by, created_at, updated_by, updated_at
            ) values (
                ?, ?, ?, ?, ?, ?, ?, ?,
                ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb), cast(? as jsonb),
                ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?
            )
            """,
            id,
            tenantId,
            code,
            packageKey,
            schemaName,
            tableName,
            displayName,
            description,
            domainId,
            domainCode,
            planId,
            ownerDept,
            toJson(tags == null ? List.of() : tags),
            toJson(columns == null ? List.of() : columns),
            toJson(primaryKeys == null ? List.of() : primaryKeys),
            revision,
            contentChecksum,
            sourceOrigin,
            sourcePackageChecksum,
            sourcePackageDate,
            sourceDbtUniqueId,
            actor,
            ts,
            actor,
            ts
        );
    }

    @Transactional
    public void updateTemplate(
        UUID id,
        String tenantId,
        String schemaName,
        String displayName,
        String description,
        UUID domainId,
        String domainCode,
        UUID planId,
        String ownerDept,
        List<String> tags,
        List<OdsTemplateColumn> columns,
        List<String> primaryKeys,
        int revision,
        String contentChecksum,
        String sourceOrigin,
        String sourcePackageChecksum,
        String sourcePackageDate,
        String sourceDbtUniqueId,
        String actor,
        Instant now
    ) {
        Timestamp ts = Timestamp.from(now);
        jdbc.update(
            """
            update modeling_ods_template
               set schema_name = ?,
                   display_name = ?,
                   description = ?,
                   domain_id = coalesce(?, domain_id),
                   domain_code = coalesce(?, domain_code),
                   plan_id = coalesce(?, plan_id),
                   owner_dept = coalesce(?, owner_dept),
                   tags_json = cast(? as jsonb),
                   columns_json = cast(? as jsonb),
                   primary_keys_json = cast(? as jsonb),
                   revision = ?,
                   content_checksum = ?,
                   source_origin = ?,
                   source_package_checksum = ?,
                   source_package_date = ?,
                   source_dbt_unique_id = coalesce(?, source_dbt_unique_id),
                   updated_by = ?,
                   updated_at = ?
             where id = ? and tenant_id = ?
            """,
            schemaName,
            displayName,
            description,
            domainId,
            domainCode,
            planId,
            ownerDept,
            toJson(tags == null ? List.of() : tags),
            toJson(columns == null ? List.of() : columns),
            toJson(primaryKeys == null ? List.of() : primaryKeys),
            revision,
            contentChecksum,
            sourceOrigin,
            sourcePackageChecksum,
            sourcePackageDate,
            sourceDbtUniqueId,
            actor,
            ts,
            id,
            tenantId
        );
    }

    @Transactional
    public void insertRevision(
        UUID id,
        String tenantId,
        UUID templateId,
        int revision,
        String contentChecksum,
        String schemaName,
        String tableName,
        String displayName,
        String description,
        List<OdsTemplateColumn> columns,
        List<String> primaryKeys,
        OdsTemplateDiff diff,
        String sourceOrigin,
        String sourcePackageChecksum,
        String sourcePackageDate,
        String actor,
        Instant now
    ) {
        jdbc.update(
            """
            insert into modeling_ods_template_revision (
                id, tenant_id, template_id, revision, content_checksum,
                schema_name, table_name, display_name, description,
                columns_json, primary_keys_json, diff_json,
                source_origin, source_package_checksum, source_package_date,
                created_by, created_at
            ) values (
                ?, ?, ?, ?, ?,
                ?, ?, ?, ?,
                cast(? as jsonb), cast(? as jsonb), cast(? as jsonb),
                ?, ?, ?,
                ?, ?
            )
            on conflict (template_id, revision) do nothing
            """,
            id,
            tenantId,
            templateId,
            revision,
            contentChecksum,
            schemaName,
            tableName,
            displayName,
            description,
            toJson(columns == null ? List.of() : columns),
            toJson(primaryKeys == null ? List.of() : primaryKeys),
            diff == null ? null : toJson(diff),
            sourceOrigin,
            sourcePackageChecksum,
            sourcePackageDate,
            actor,
            Timestamp.from(now)
        );
    }

    public List<OdsTemplateRevisionView> listRevisions(String tenantId, UUID templateId) {
        return jdbc.query(
            """
            select id, template_id, revision, content_checksum, schema_name, table_name,
                   display_name, description, columns_json, primary_keys_json, diff_json,
                   source_origin, source_package_checksum, source_package_date, created_by, created_at
              from modeling_ods_template_revision
             where tenant_id = ? and template_id = ?
             order by revision desc
            """,
            (rs, n) -> mapRevision(rs),
            tenantId,
            templateId
        );
    }

    public Optional<OdsTemplateRevisionView> findRevision(String tenantId, UUID templateId, int revision) {
        List<OdsTemplateRevisionView> rows = jdbc.query(
            """
            select id, template_id, revision, content_checksum, schema_name, table_name,
                   display_name, description, columns_json, primary_keys_json, diff_json,
                   source_origin, source_package_checksum, source_package_date, created_by, created_at
              from modeling_ods_template_revision
             where tenant_id = ? and template_id = ? and revision = ?
            """,
            (rs, n) -> mapRevision(rs),
            tenantId,
            templateId,
            revision
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    @Transactional
    public void upsertTableReadinessConfirmation(
        String tenantId,
        UUID dataSourceId,
        String databaseName,
        String schemaName,
        String tableName,
        Long objectId,
        String confirmedBy,
        Instant confirmedAt,
        String sourceNote
    ) {
        jdbc.update(
            """
            insert into modeling_ods_table_readiness_confirmation (
                id, tenant_id, data_source_id, database_name, schema_name, table_name,
                object_id, confirmed_by, confirmed_at, source_note, created_at
            ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, current_timestamp)
            on conflict (tenant_id, data_source_id, database_name, schema_name, table_name)
            do update set object_id = coalesce(excluded.object_id, modeling_ods_table_readiness_confirmation.object_id),
                          confirmed_by = excluded.confirmed_by,
                          confirmed_at = excluded.confirmed_at,
                          source_note = coalesce(excluded.source_note, modeling_ods_table_readiness_confirmation.source_note)
            """,
            UUID.randomUUID(),
            tenantId,
            dataSourceId,
            databaseName == null ? "" : databaseName.trim(),
            StringUtils.hasText(schemaName) ? schemaName.trim().toLowerCase(Locale.ROOT) : "public",
            tableName.trim().toLowerCase(Locale.ROOT),
            objectId,
            confirmedBy,
            Timestamp.from(confirmedAt == null ? Instant.now() : confirmedAt),
            sourceNote
        );
    }

    public boolean hasTableReadinessConfirmation(String tenantId, UUID dataSourceId, String schemaName, String tableName) {
        String normalizedSchema = StringUtils.hasText(schemaName) ? schemaName.trim().toLowerCase(Locale.ROOT) : "public";
        String normalizedTable = tableName == null ? "" : tableName.trim().toLowerCase(Locale.ROOT);
        Boolean exists = jdbc.queryForObject(
            """
            select exists (
                select 1 from modeling_ods_table_readiness_confirmation
                 where tenant_id = ?
                   and (? is null or data_source_id is null or data_source_id = ?)
                   and lower(schema_name) = ?
                   and lower(table_name) = ?
            )
            """,
            Boolean.class,
            tenantId,
            dataSourceId,
            dataSourceId,
            normalizedSchema,
            normalizedTable
        );
        return Boolean.TRUE.equals(exists);
    }

    private StoredTemplate mapStoredTemplate(ResultSet rs) throws SQLException {
        Timestamp updatedTs = rs.getTimestamp("updated_at");
        OdsTemplateView view = new OdsTemplateView(
            rs.getObject("id", UUID.class),
            rs.getString("code"),
            rs.getString("package_key"),
            rs.getString("schema_name"),
            rs.getString("table_name"),
            rs.getString("display_name"),
            rs.getString("description"),
            rs.getObject("domain_id", UUID.class),
            rs.getString("domain_code"),
            rs.getObject("plan_id", UUID.class),
            rs.getString("owner_dept"),
            rs.getInt("revision"),
            fromJson(rs.getString("columns_json"), COLUMNS_TYPE, List.of()),
            fromJson(rs.getString("primary_keys_json"), STRINGS_TYPE, List.of()),
            fromJson(rs.getString("tags_json"), STRINGS_TYPE, List.of()),
            rs.getString("source_origin"),
            rs.getString("source_package_checksum"),
            rs.getString("source_package_date"),
            updatedTs == null ? null : updatedTs.toInstant()
        );
        return new StoredTemplate(view, rs.getString("content_checksum"), rs.getString("source_dbt_unique_id"));
    }

    private OdsTemplateRevisionView mapRevision(ResultSet rs) throws SQLException {
        Timestamp createdTs = rs.getTimestamp("created_at");
        String diffJson = rs.getString("diff_json");
        OdsTemplateDiff diff = null;
        if (StringUtils.hasText(diffJson)) {
            try {
                diff = objectMapper.readValue(diffJson, OdsTemplateDiff.class);
            } catch (JsonProcessingException ignored) {}
        }
        return new OdsTemplateRevisionView(
            rs.getObject("id", UUID.class),
            rs.getObject("template_id", UUID.class),
            rs.getInt("revision"),
            rs.getString("content_checksum"),
            rs.getString("schema_name"),
            rs.getString("table_name"),
            rs.getString("display_name"),
            rs.getString("description"),
            fromJson(rs.getString("columns_json"), COLUMNS_TYPE, List.of()),
            fromJson(rs.getString("primary_keys_json"), STRINGS_TYPE, List.of()),
            diff,
            rs.getString("source_origin"),
            rs.getString("source_package_checksum"),
            rs.getString("source_package_date"),
            rs.getString("created_by"),
            createdTs == null ? null : createdTs.toInstant()
        );
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize ODS template JSON", ex);
        }
    }

    private <T> T fromJson(String json, TypeReference<T> type, T fallback) {
        if (!StringUtils.hasText(json)) {
            return fallback;
        }
        try {
            T parsed = objectMapper.readValue(json, type);
            return parsed == null ? fallback : parsed;
        } catch (JsonProcessingException ex) {
            return fallback;
        }
    }
}
