package com.yuzhi.dts.mdm.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.domain.MdmChangeLogEntry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class MdmChangeLogRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final String PG_VISIBILITY_GUARD = "created_xid < pg_snapshot_xmin(pg_current_snapshot())";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private volatile Boolean postgresDatabase;

    public MdmChangeLogRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public long append(String entityType, String entityCode, String changeType, Map<String, Object> payload, Instant changedAt) {
        Instant ts = changedAt != null ? changedAt : Instant.now();
        String json = toJson(payload);
        if (isPostgresDatabase()) {
            Long seq = jdbc.queryForObject(
                "INSERT INTO mdm_change_log (entity_type, entity_code, change_type, payload_json, changed_at, created_xid) " +
                "VALUES (?, ?, ?, CAST(? AS jsonb), ?, pg_current_xact_id()) RETURNING change_seq",
                Long.class,
                entityType,
                entityCode,
                changeType,
                json,
                Timestamp.from(ts)
            );
            return seq == null ? 0L : seq;
        }
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(conn -> {
            PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO mdm_change_log (entity_type, entity_code, change_type, payload_json, changed_at) VALUES (?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS
            );
            ps.setString(1, entityType);
            ps.setString(2, entityCode);
            ps.setString(3, changeType);
            ps.setString(4, json);
            ps.setTimestamp(5, Timestamp.from(ts));
            return ps;
        }, keys);
        Number key = keys.getKey();
        return key == null ? 0L : key.longValue();
    }

    public long latestSeq() {
        Long seq = jdbc.queryForObject("SELECT COALESCE(MAX(change_seq), 0) FROM mdm_change_log", Long.class);
        return seq == null ? 0L : seq;
    }

    /**
     * Highest {@code change_seq} committed by transactions completely visible to all snapshots,
     * preventing out-of-order concurrent commits from jumping past an uncommitted lower {@code change_seq}.
     */
    public long latestVisibleSeq() {
        if (!isPostgresDatabase()) {
            return latestSeq();
        }
        Long seq = jdbc.queryForObject(
            "SELECT COALESCE(MAX(change_seq), 0) FROM mdm_change_log WHERE " + PG_VISIBILITY_GUARD,
            Long.class
        );
        return seq == null ? 0L : seq;
    }

    public List<MdmChangeLogEntry> findAfterSeq(long afterSeq, String entityType, int limit) {
        String visibilityClause = isPostgresDatabase() ? " AND " + PG_VISIBILITY_GUARD : "";
        if (entityType != null && !entityType.isBlank()) {
            return jdbc.query(
                "SELECT change_seq, entity_type, entity_code, change_type, payload_json, changed_at " +
                "FROM mdm_change_log WHERE change_seq > ?" + visibilityClause + " AND entity_type = ? ORDER BY change_seq ASC LIMIT ?",
                this::mapRow,
                afterSeq,
                entityType.trim().toUpperCase(Locale.ROOT),
                limit
            );
        }
        return jdbc.query(
            "SELECT change_seq, entity_type, entity_code, change_type, payload_json, changed_at " +
            "FROM mdm_change_log WHERE change_seq > ?" + visibilityClause + " ORDER BY change_seq ASC LIMIT ?",
            this::mapRow,
            afterSeq,
            limit
        );
    }

    private boolean isPostgresDatabase() {
        Boolean cached = this.postgresDatabase;
        if (cached != null) {
            return cached;
        }
        boolean detected = true;
        DataSource dataSource = jdbc.getDataSource();
        if (dataSource != null) {
            try (Connection conn = dataSource.getConnection()) {
                String product = conn.getMetaData().getDatabaseProductName();
                detected = product != null && product.toLowerCase(Locale.ROOT).contains("postgresql");
            } catch (SQLException ignored) {
                detected = true;
            }
        }
        this.postgresDatabase = detected;
        return detected;
    }

    private MdmChangeLogEntry mapRow(ResultSet rs, int rowNum) throws SQLException {
        Timestamp ts = rs.getTimestamp("changed_at");
        return new MdmChangeLogEntry(
            rs.getLong("change_seq"),
            rs.getString("entity_type"),
            rs.getString("entity_code"),
            rs.getString("change_type"),
            fromJson(rs.getString("payload_json")),
            ts == null ? null : ts.toInstant()
        );
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize change log payload", ex);
        }
    }

    private Map<String, Object> fromJson(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (JsonProcessingException ex) {
            return new LinkedHashMap<>();
        }
    }
}
