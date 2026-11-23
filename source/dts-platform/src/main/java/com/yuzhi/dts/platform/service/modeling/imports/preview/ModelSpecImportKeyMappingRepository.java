package com.yuzhi.dts.platform.service.modeling.imports.preview;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Operator-confirmed mappings from package-local grouping keys to target objects (S106 F2-T01). */
@Repository
public class ModelSpecImportKeyMappingRepository {

    private final JdbcTemplate jdbcTemplate;

    public ModelSpecImportKeyMappingRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Returns key type → (package key → target id). */
    public Map<String, Map<String, String>> find(String tenantId, UUID planId, String projectKey) {
        Map<String, Map<String, String>> result = new LinkedHashMap<>();
        jdbcTemplate.query(
            """
            select key_type, package_key, target_id
              from modeling_model_import_key_mapping
             where tenant_id = ? and plan_id = ? and project_key = ?
             order by key_type, package_key
            """,
            row -> {
                result
                    .computeIfAbsent(row.getString("key_type"), ignored -> new TreeMap<>())
                    .put(row.getString("package_key"), row.getObject("target_id", UUID.class).toString());
            },
            tenantId,
            planId,
            projectKey
        );
        return result;
    }

    @Transactional
    public void upsert(
        String tenantId,
        UUID planId,
        String projectKey,
        String keyType,
        String packageKey,
        UUID targetId,
        String actorId,
        Instant confirmedAt
    ) {
        jdbcTemplate.update(
            """
            insert into modeling_model_import_key_mapping
                (tenant_id, plan_id, project_key, key_type, package_key, target_id, confirmed_by, confirmed_at)
            values (?, ?, ?, ?, ?, ?, ?, ?)
            on conflict (tenant_id, plan_id, project_key, key_type, package_key)
            do update set target_id = excluded.target_id,
                          confirmed_by = excluded.confirmed_by,
                          confirmed_at = excluded.confirmed_at
             where modeling_model_import_key_mapping.target_id is distinct from excluded.target_id
            """,
            tenantId,
            planId,
            projectKey,
            keyType,
            packageKey,
            targetId,
            actorId,
            Timestamp.from(confirmedAt)
        );
    }
}
