package com.yuzhi.dts.mdm.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.yuzhi.dts.mdm.service.MdmApiException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MdmSnapshotRepository {

    private static final int MAX_RECORDS = 500;
    private static final int MAX_PROJECTED_BYTES = 4 * 1024 * 1024;
    private static final int FETCH_SIZE = 16;
    private static final int QUERY_TIMEOUT_SECONDS = 5;
    private static final String SNAPSHOT = """
        SELECT permitted.record_id, permitted.version,
               COALESCE((
                   SELECT jsonb_object_agg(entry.key, entry.value)
                   FROM jsonb_each(permitted.record_data) AS entry(key, value)
                   WHERE entry.key IN (:fields) AND jsonb_typeof(entry.value) IN ('string', 'number', 'boolean', 'null')
               ), '{}'::jsonb)::text AS projected_values
        FROM (
            SELECT r.id AS record_id, v.version, v.record_data
            FROM mdm_business_record r
            JOIN mdm_object_definition o ON o.object_code = r.object_code
            JOIN mdm_business_record_version v ON v.record_id = r.id AND v.version = r.current_version
            WHERE o.domain_id = :domainId AND o.object_code = :objectCode
              AND r.owner_department_code IN (:departmentCodes) AND v.classification <= :maxLevel
              AND v.status = 'PUBLISHED' AND v.change_kind <> 'RETIRE'
            ORDER BY r.id LIMIT :probeLimit
        ) AS permitted
        ORDER BY permitted.record_id
        """;

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectReader valuesReader;

    public MdmSnapshotRepository(NamedParameterJdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.valuesReader = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    /** Read within the service transaction to keep the view consistent and enable the PostgreSQL JDBC cursor. */
    public List<SnapshotRecord> findSnapshot(UUID domainId, String objectCode, List<String> departmentCodes, int maxLevel, List<String> fields) {
        var params = new MapSqlParameterSource("domainId", domainId).addValue("objectCode", objectCode)
            .addValue("departmentCodes", departmentCodes).addValue("maxLevel", maxLevel)
            .addValue("fields", fields).addValue("probeLimit", MAX_RECORDS + 1);
        return jdbc.execute(SNAPSHOT, params, statement -> {
            statement.setFetchSize(FETCH_SIZE);
            int transactionTimeout = statement.getQueryTimeout();
            statement.setQueryTimeout(transactionTimeout == 0 ? QUERY_TIMEOUT_SECONDS : Math.min(transactionTimeout, QUERY_TIMEOUT_SECONDS));
            List<SnapshotRecord> records = new ArrayList<>();
            long projectedBytes = 0;
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String values = rows.getString("projected_values");
                    projectedBytes += values.getBytes(StandardCharsets.UTF_8).length;
                    if (records.size() == MAX_RECORDS || projectedBytes > MAX_PROJECTED_BYTES) {
                        throw MdmApiException.conflict("MDM_SNAPSHOT_LIMIT_EXCEEDED", "主数据快照超过单次读取上限");
                    }
                    records.add(new SnapshotRecord(rows.getObject("record_id", UUID.class), rows.getInt("version"), parseValues(values)));
                }
            }
            return List.copyOf(records);
        });
    }

    private JsonNode parseValues(String values) {
        try {
            return valuesReader.readTree(values);
        } catch (JsonProcessingException cause) {
            throw new DataRetrievalFailureException("Cannot read projected master data snapshot values", cause);
        }
    }

    public record SnapshotRecord(UUID recordId, int version, JsonNode values) {}
}
