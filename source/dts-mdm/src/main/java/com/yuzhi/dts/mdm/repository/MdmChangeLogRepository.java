package com.yuzhi.dts.mdm.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.domain.MdmChangeLogEntry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MdmChangeLogRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public MdmChangeLogRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public long append(String entityType, String entityCode, String changeType, Map<String, Object> payload, Instant changedAt) {
        Instant ts = changedAt != null ? changedAt : Instant.now();
        Long seq = jdbc.queryForObject(
            "INSERT INTO mdm_change_log (entity_type, entity_code, change_type, payload_json, changed_at) " +
            "VALUES (?, ?, ?, CAST(? AS jsonb), ?) RETURNING change_seq",
            Long.class,
            entityType,
            entityCode,
            changeType,
            toJson(payload),
            Timestamp.from(ts)
        );
        return seq == null ? 0L : seq;
    }

    public long latestSeq() {
        Long seq = jdbc.queryForObject("SELECT COALESCE(MAX(change_seq), 0) FROM mdm_change_log", Long.class);
        return seq == null ? 0L : seq;
    }

    public List<MdmChangeLogEntry> findAfterSeq(long afterSeq, String entityType, int limit) {
        if (entityType != null && !entityType.isBlank()) {
            return jdbc.query(
                "SELECT change_seq, entity_type, entity_code, change_type, payload_json, changed_at " +
                "FROM mdm_change_log WHERE change_seq > ? AND entity_type = ? ORDER BY change_seq ASC LIMIT ?",
                this::mapRow,
                afterSeq,
                entityType.trim().toUpperCase(java.util.Locale.ROOT),
                limit
            );
        }
        return jdbc.query(
            "SELECT change_seq, entity_type, entity_code, change_type, payload_json, changed_at " +
            "FROM mdm_change_log WHERE change_seq > ? ORDER BY change_seq ASC LIMIT ?",
            this::mapRow,
            afterSeq,
            limit
        );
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
