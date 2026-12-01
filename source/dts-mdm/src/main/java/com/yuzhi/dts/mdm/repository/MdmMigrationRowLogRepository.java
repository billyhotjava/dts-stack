package com.yuzhi.dts.mdm.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.domain.MdmMigrationRowLog;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MdmMigrationRowLogRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public MdmMigrationRowLogRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public MdmMigrationRowLog upsertRowLog(
        String batchId,
        String entityType,
        String entityCode,
        String action,
        Map<String, Object> originalState,
        Map<String, Object> migratedState,
        Instant migratedAt
    ) {
        Instant ts = migratedAt != null ? migratedAt : Instant.now();
        return jdbc.queryForObject(
            "INSERT INTO mdm_migration_row_log (" +
            "batch_id, entity_type, entity_code, action, original_state_json, migrated_state_json, status, migrated_at" +
            ") VALUES (?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), 'APPLIED', ?) " +
            "ON CONFLICT (batch_id, entity_type, entity_code) DO UPDATE SET " +
            "action = EXCLUDED.action, original_state_json = EXCLUDED.original_state_json, " +
            "migrated_state_json = EXCLUDED.migrated_state_json, status = 'APPLIED', " +
            "migrated_at = EXCLUDED.migrated_at, rolled_back_at = NULL " +
            "RETURNING id, batch_id, entity_type, entity_code, action, original_state_json, migrated_state_json, status, migrated_at, rolled_back_at",
            this::mapRow,
            batchId,
            entityType,
            entityCode,
            action,
            toNullableJson(originalState),
            toJson(migratedState),
            Timestamp.from(ts)
        );
    }

    public List<MdmMigrationRowLog> findAppliedByBatchId(String batchId) {
        return jdbc.query(
            "SELECT id, batch_id, entity_type, entity_code, action, original_state_json, migrated_state_json, status, migrated_at, rolled_back_at " +
            "FROM mdm_migration_row_log WHERE batch_id = ? AND status = 'APPLIED' ORDER BY id DESC",
            this::mapRow,
            batchId
        );
    }

    public List<MdmMigrationRowLog> findAllByBatchId(String batchId) {
        return jdbc.query(
            "SELECT id, batch_id, entity_type, entity_code, action, original_state_json, migrated_state_json, status, migrated_at, rolled_back_at " +
            "FROM mdm_migration_row_log WHERE batch_id = ? ORDER BY id ASC",
            this::mapRow,
            batchId
        );
    }

    public void markStatus(long id, String status, Instant rolledBackAt) {
        jdbc.update(
            "UPDATE mdm_migration_row_log SET status = ?, rolled_back_at = ? WHERE id = ?",
            status,
            rolledBackAt == null ? null : Timestamp.from(rolledBackAt),
            id
        );
    }

    private MdmMigrationRowLog mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new MdmMigrationRowLog(
            rs.getLong("id"),
            rs.getString("batch_id"),
            rs.getString("entity_type"),
            rs.getString("entity_code"),
            rs.getString("action"),
            fromNullableJson(rs.getString("original_state_json")),
            fromNullableJson(rs.getString("migrated_state_json")),
            rs.getString("status"),
            toInstant(rs.getTimestamp("migrated_at")),
            toInstant(rs.getTimestamp("rolled_back_at"))
        );
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize migration row state", ex);
        }
    }

    private String toNullableJson(Map<String, Object> value) {
        return value == null ? null : toJson(value);
    }

    private Map<String, Object> fromNullableJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize migration row state", ex);
        }
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
