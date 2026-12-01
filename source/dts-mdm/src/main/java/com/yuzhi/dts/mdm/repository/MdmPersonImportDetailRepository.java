package com.yuzhi.dts.mdm.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.domain.MdmPersonImportDetail;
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
public class MdmPersonImportDetailRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public MdmPersonImportDetailRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public MdmPersonImportDetail insert(MdmPersonImportDetail detail) {
        Instant importedAt = detail.importedAt() != null ? detail.importedAt() : Instant.now();
        return jdbc.queryForObject(
            "INSERT INTO mdm_person_import_detail (" +
            "batch_id, person_code, external_id, dept_code, grade, raw_security_level, partner_codes, source_type, " +
            "payload_json, attributes_json, imported_at" +
            ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), ?) " +
            "RETURNING id, batch_id, person_code, external_id, dept_code, grade, raw_security_level, partner_codes, " +
            "source_type, payload_json, attributes_json, imported_at",
            this::mapRow,
            detail.batchId(),
            detail.personCode(),
            detail.externalId(),
            detail.deptCode(),
            detail.grade(),
            detail.rawSecurityLevel(),
            detail.partnerCodes(),
            detail.sourceType(),
            toJson(detail.payload()),
            toJson(detail.attributes()),
            Timestamp.from(importedAt)
        );
    }

    /** Returns the latest MDM import detail per person_code using a single PostgreSQL DISTINCT ON query. */
    public List<MdmPersonImportDetail> findLatestByPersonCode() {
        return jdbc.query(
            "SELECT DISTINCT ON (person_code) " +
            "id, batch_id, person_code, external_id, dept_code, grade, raw_security_level, partner_codes, " +
            "source_type, payload_json, attributes_json, imported_at " +
            "FROM mdm_person_import_detail " +
            "ORDER BY person_code, imported_at DESC, id DESC",
            this::mapRow
        );
    }

    public List<MdmPersonImportDetail> findByBatchId(String batchId) {
        return jdbc.query(
            "SELECT id, batch_id, person_code, external_id, dept_code, grade, raw_security_level, partner_codes, " +
            "source_type, payload_json, attributes_json, imported_at " +
            "FROM mdm_person_import_detail WHERE batch_id = ? ORDER BY id ASC",
            this::mapRow,
            batchId
        );
    }

    public int deleteByBatchId(String batchId) {
        return jdbc.update("DELETE FROM mdm_person_import_detail WHERE batch_id = ?", batchId);
    }

    private MdmPersonImportDetail mapRow(ResultSet rs, int rowNum) throws SQLException {
        Timestamp ts = rs.getTimestamp("imported_at");
        return new MdmPersonImportDetail(
            rs.getLong("id"),
            rs.getString("batch_id"),
            rs.getString("person_code"),
            rs.getString("external_id"),
            rs.getString("dept_code"),
            rs.getString("grade"),
            rs.getString("raw_security_level"),
            rs.getString("partner_codes"),
            rs.getString("source_type"),
            fromJson(rs.getString("payload_json")),
            fromJson(rs.getString("attributes_json")),
            ts == null ? null : ts.toInstant()
        );
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize import detail JSON", ex);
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
