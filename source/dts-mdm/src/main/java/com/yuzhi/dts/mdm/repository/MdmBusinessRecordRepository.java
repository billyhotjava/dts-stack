package com.yuzhi.dts.mdm.repository;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Operator.NOT_EMPTY;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Actor;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Operation;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordStatus;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.RecordSummary;
import com.yuzhi.dts.mdm.domain.MdmBusinessRecord.Version;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Rule;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MdmBusinessRecordRepository {

    private static final String VISIBLE_WORKFLOW = """
        (
            (:canEdit AND v.author_id = :actorId)
            OR (:canReview AND v.status IN ('IN_REVIEW', 'APPROVED', 'REJECTED'))
            OR (:canPublish AND v.status = 'APPROVED')
        )
        """;

    private static final String VISIBLE_RECORDS = """
        FROM mdm_business_record r
        LEFT JOIN mdm_business_record_version c ON c.record_id = r.id AND c.version = r.current_version
        LEFT JOIN LATERAL (
            SELECT v.version, v.status, v.classification FROM mdm_business_record_version v
            WHERE v.record_id = r.id AND v.version > COALESCE(r.current_version, 0)
                AND v.classification <= :maxLevel AND
        """ + VISIBLE_WORKFLOW + """
            ORDER BY v.version DESC LIMIT 1
        ) w ON TRUE
        WHERE r.object_code = :objectCode AND (:institutionWide OR r.owner_department_code = :departmentCode)
            AND (c.version IS NULL OR c.classification <= :maxLevel)
            AND (c.version IS NOT NULL OR w.version IS NOT NULL)
            AND (:keyword = '' OR position(:keyword in r.business_key) > 0)
        """;

    private static final String UPDATE_VERSION = """
        WHERE record_id = :recordId AND version = :version AND revision = :revision RETURNING *
        """;

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public MdmBusinessRecordRepository(NamedParameterJdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public boolean hasObject(UUID domainId, String objectCode, boolean forWrite) {
        String sql = "SELECT object_code FROM mdm_object_definition WHERE object_code = :objectCode AND domain_id = :domainId";
        return !jdbc.queryForList(
            forWrite ? sql + " FOR SHARE" : sql,
            new MapSqlParameterSource("domainId", domainId).addValue("objectCode", objectCode),
            String.class
        ).isEmpty();
    }

    public List<RecordSummary> list(String objectCode, Scope scope, int offset, int limit, String keyword) {
        return jdbc.query(
            """
            SELECT r.id, r.business_key, r.owner_department_code, r.current_version, c.change_kind AS current_kind,
                COALESCE(c.classification, w.classification) AS classification,
                w.version AS workflow_version, w.status AS workflow_status
            """ + VISIBLE_RECORDS + " ORDER BY r.business_key LIMIT :limit OFFSET :offset",
            scope.params().addValue("objectCode", objectCode).addValue("keyword", keyword).addValue("limit", limit).addValue("offset", offset),
            (rs, row) -> {
                Integer current = rs.getObject("current_version", Integer.class);
                String workflowStatus = rs.getString("workflow_status");
                return new RecordSummary(
                    rs.getObject("id", UUID.class), rs.getString("business_key"), rs.getString("owner_department_code"),
                    level(rs.getInt("classification")).code(), current,
                    recordStatus(current, rs.getString("current_kind")), rs.getObject("workflow_version", Integer.class),
                    workflowStatus == null ? null : Status.valueOf(workflowStatus)
                );
            }
        );
    }

    public long count(String objectCode, Scope scope, String keyword) {
        return jdbc.queryForObject(
            "SELECT count(*) " + VISIBLE_RECORDS,
            scope.params().addValue("objectCode", objectCode).addValue("keyword", keyword),
            Long.class
        );
    }

    public Optional<Identity> find(String objectCode, UUID recordId, Scope scope, boolean forWrite) {
        String sql = """
            SELECT r.*, c.classification AS current_classification, c.change_kind AS current_kind
            FROM mdm_business_record r
            LEFT JOIN mdm_business_record_version c ON c.record_id = r.id AND c.version = r.current_version
            WHERE r.id = :recordId AND r.object_code = :objectCode
              AND (:institutionWide OR r.owner_department_code = :departmentCode)
              AND (c.version IS NULL OR c.classification <= :maxLevel)
            """;
        return jdbc.query(
            forWrite ? sql + " FOR UPDATE OF r" : sql,
            scope.params().addValue("recordId", recordId).addValue("objectCode", objectCode),
            (rs, row) -> new Identity(
                rs.getObject("id", UUID.class),
                rs.getString("object_code"),
                rs.getString("business_key"),
                rs.getString("owner_department_code"),
                rs.getObject("current_version", Integer.class),
                rs.getObject("current_classification", Integer.class),
                recordStatus(rs.getObject("current_version", Integer.class), rs.getString("current_kind"))
            )
        ).stream().findFirst();
    }

    public List<Version> visibleVersions(UUID recordId, Scope scope) {
        return jdbc.query(
            """
            SELECT v.* FROM mdm_business_record_version v
            WHERE v.record_id = :recordId AND v.classification <= :maxLevel
                AND (v.status IN ('PUBLISHED', 'SUPERSEDED') OR
            """ + VISIBLE_WORKFLOW + ") ORDER BY v.version DESC",
            scope.params().addValue("recordId", recordId),
            (rs, row) -> version(rs)
        );
    }

    public Optional<StoredVersion> findByRequest(String objectCode, UUID requestId) {
        return jdbc.query(
            "SELECT * FROM mdm_business_record_version WHERE object_code = :objectCode AND request_id = :requestId",
            new MapSqlParameterSource("objectCode", objectCode).addValue("requestId", requestId),
            (rs, row) -> storedVersion(rs)
        ).stream().findFirst();
    }

    public void lockAutomaticCreateRequest(String objectCode, UUID requestId) {
        jdbc.queryForObject(
            "SELECT true FROM pg_advisory_xact_lock(hashtextextended('mdm-auto-create:' || :objectCode || ':' || CAST(:requestId AS text), 0))",
            new MapSqlParameterSource("objectCode", objectCode).addValue("requestId", requestId), Boolean.class
        );
    }

    public Optional<Long> nextBusinessCodeSerial(String objectCode, long maxSerial) {
        return jdbc.queryForList(
            """
            INSERT INTO mdm_business_code_counter (object_code, last_serial)
            VALUES (:objectCode, 1)
            ON CONFLICT (object_code) DO UPDATE
                SET last_serial = mdm_business_code_counter.last_serial + 1
                WHERE mdm_business_code_counter.last_serial < :maxSerial
            RETURNING last_serial
            """,
            new MapSqlParameterSource("objectCode", objectCode).addValue("maxSerial", maxSerial), Long.class
        ).stream().findFirst();
    }

    public Optional<StoredVersion> findVersion(UUID recordId, int version) {
        return jdbc.query(
            "SELECT * FROM mdm_business_record_version WHERE record_id = :recordId AND version = :version",
            new MapSqlParameterSource("recordId", recordId).addValue("version", version),
            (rs, row) -> storedVersion(rs)
        ).stream().findFirst();
    }

    public Optional<StoredVersion> latestVersion(UUID recordId) {
        return jdbc.query(
            "SELECT * FROM mdm_business_record_version WHERE record_id = :recordId ORDER BY version DESC LIMIT 1",
            new MapSqlParameterSource("recordId", recordId),
            (rs, row) -> storedVersion(rs)
        ).stream().findFirst();
    }

    public boolean hasOpenVersion(UUID recordId) {
        return !jdbc.queryForList(
            "SELECT version FROM mdm_business_record_version WHERE record_id = :recordId AND status IN ('DRAFT', 'IN_REVIEW', 'APPROVED')",
            new MapSqlParameterSource("recordId", recordId),
            Integer.class
        ).isEmpty();
    }

    public void lockUniquePublication(String objectCode) {
        jdbc.queryForObject(
            "SELECT true FROM pg_advisory_xact_lock(hashtextextended('mdm-business-record-unique:' || :objectCode, 0))",
            new MapSqlParameterSource("objectCode", objectCode), Boolean.class
        );
    }

    public boolean hasCurrentUniqueConflict(String objectCode, UUID recordId, Rule rule, JsonNode value) {
        var condition = rule.when();
        var target = mapper.createObjectNode();
        target.set(rule.field(), value);
        return Boolean.TRUE.equals(jdbc.queryForObject(
            """
            SELECT EXISTS (
                SELECT 1 FROM mdm_business_record r
                JOIN mdm_business_record_version v ON v.record_id = r.id AND v.version = r.current_version
                WHERE r.object_code = :objectCode AND r.id IS DISTINCT FROM CAST(:recordId AS uuid)
                  AND v.status = 'PUBLISHED' AND v.change_kind <> 'RETIRE'
                  AND v.record_data @> CAST(:target AS jsonb)
                  AND CASE WHEN :notEmpty THEN
                      coalesce(v.record_data -> CAST(:condition AS text), 'null'::jsonb) NOT IN ('null'::jsonb, '""'::jsonb)
                  ELSE
                      v.record_data -> CAST(:condition AS text) IN (SELECT jsonb_array_elements(CAST(:matches AS jsonb)))
                  END
            )
            """,
            new MapSqlParameterSource("objectCode", objectCode).addValue("recordId", recordId)
                .addValue("target", target.toString()).addValue("condition", condition.field())
                .addValue("notEmpty", condition.op() == NOT_EMPTY).addValue("matches", mapper.valueToTree(condition.values()).toString()),
            Boolean.class
        ));
    }

    public boolean insertRecord(UUID id, String objectCode, String businessKey, String ownerDepartmentCode) {
        return jdbc.update(
            """
            INSERT INTO mdm_business_record (id, object_code, business_key, owner_department_code)
            VALUES (:id, :objectCode, :businessKey, :department)
            ON CONFLICT (object_code, business_key) DO NOTHING
            """,
            new MapSqlParameterSource("id", id).addValue("objectCode", objectCode)
                .addValue("businessKey", businessKey).addValue("department", ownerDepartmentCode)
        ) == 1;
    }

    public Optional<Version> insertDraft(NewVersion version) {
        return jdbc.query(
            """
            INSERT INTO mdm_business_record_version
                (record_id, object_code, version, definition_version, based_on_version, request_id, request_fingerprint,
                 status, change_kind, target_version, record_data, classification, author_id, change_comment)
            SELECT :recordId, :objectCode, COALESCE(max(version), 0) + 1, :definitionVersion, :baseVersion, :requestId, :fingerprint,
                'DRAFT', :operation, :targetVersion, CAST(:data AS jsonb), :classification, :authorId, :comment
            FROM mdm_business_record_version WHERE record_id = :recordId
            ON CONFLICT (object_code, request_id) DO NOTHING RETURNING *
            """,
            new MapSqlParameterSource("recordId", version.recordId()).addValue("objectCode", version.objectCode())
                .addValue("definitionVersion", version.definitionVersion()).addValue("baseVersion", version.baseVersion())
                .addValue("requestId", version.requestId()).addValue("fingerprint", version.fingerprint())
                .addValue("operation", version.operation().name())
                .addValue("targetVersion", version.targetVersion()).addValue("data", version.values().toString())
                .addValue("classification", version.level()).addValue("authorId", version.authorId()).addValue("comment", version.comment()),
            (rs, row) -> version(rs)
        ).stream().findFirst();
    }

    public Version updateDraft(Version current, JsonNode values, int classification, int definitionVersion) {
        return update(
            "record_data = CAST(:data AS jsonb), classification = :classification, definition_version = :definitionVersion",
            versionParams(current).addValue("data", values.toString()).addValue("classification", classification)
                .addValue("definitionVersion", definitionVersion)
        );
    }

    public Version submit(Version current, JsonNode values, int definitionVersion, String comment) {
        return update(
            "status = 'IN_REVIEW', submitted_at = CURRENT_TIMESTAMP, submit_comment = :comment, "
                + "definition_version = :definitionVersion, record_data = CAST(:data AS jsonb)",
            versionParams(current).addValue("comment", comment).addValue("definitionVersion", definitionVersion)
                .addValue("data", values.toString())
        );
    }

    public Version review(Version current, Status status, String reviewer, String comment) {
        return update(
            "status = :status, reviewed_at = CURRENT_TIMESTAMP, reviewer_id = :actorId, review_comment = :comment",
            versionParams(current).addValue("status", status.name()).addValue("actorId", reviewer).addValue("comment", comment)
        );
    }

    public Version publish(Version current, JsonNode values, int definitionVersion, Integer previousVersion, String publisher, String comment) {
        if (previousVersion != null) {
            jdbc.update(
                """
                UPDATE mdm_business_record_version SET status = 'SUPERSEDED', updated_at = CURRENT_TIMESTAMP
                WHERE record_id = :recordId AND version = :previousVersion
                """,
                new MapSqlParameterSource("recordId", current.recordId()).addValue("previousVersion", previousVersion)
            );
        }
        Version result = update(
            "status = 'PUBLISHED', published_at = CURRENT_TIMESTAMP, publisher_id = :actorId, publish_comment = :comment, "
                + "definition_version = :definitionVersion, record_data = CAST(:data AS jsonb)",
            versionParams(current).addValue("actorId", publisher).addValue("comment", comment).addValue("definitionVersion", definitionVersion)
                .addValue("data", values.toString())
        );
        jdbc.update(
            "UPDATE mdm_business_record SET current_version = :version WHERE id = :recordId",
            new MapSqlParameterSource("recordId", result.recordId()).addValue("version", result.version())
        );
        return result;
    }

    private Version update(String assignments, MapSqlParameterSource params) {
        return jdbc.queryForObject(
            "UPDATE mdm_business_record_version SET revision = revision + 1, updated_at = CURRENT_TIMESTAMP, " + assignments + " " + UPDATE_VERSION,
            params,
            (rs, row) -> version(rs)
        );
    }

    private static MapSqlParameterSource versionParams(Version version) {
        return new MapSqlParameterSource("recordId", version.recordId()).addValue("version", version.version())
            .addValue("revision", version.revision());
    }

    private StoredVersion storedVersion(ResultSet rs) throws SQLException {
        return new StoredVersion(
            version(rs), rs.getString("request_fingerprint"), rs.getString("submit_comment"), rs.getString("publish_comment")
        );
    }

    private Version version(ResultSet rs) throws SQLException {
        return new Version(
            rs.getObject("record_id", UUID.class), rs.getInt("version"), rs.getLong("revision"),
            Status.valueOf(rs.getString("status")), Operation.valueOf(rs.getString("change_kind")),
            rs.getInt("definition_version"), level(rs.getInt("classification")).code(), parseValues(rs.getString("record_data")),
            rs.getString("author_id"), rs.getString("reviewer_id"), rs.getString("publisher_id"), rs.getString("review_comment"),
            instant(rs, "created_at"), instant(rs, "updated_at"), instant(rs, "submitted_at"), instant(rs, "reviewed_at"),
            instant(rs, "published_at"), rs.getObject("based_on_version", Integer.class),
            rs.getObject("target_version", Integer.class), rs.getString("change_comment")
        );
    }

    private JsonNode parseValues(String data) {
        try {
            return mapper.readTree(data);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot read stored master data record", ex);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static DataSecurityLevel level(int number) {
        return DataSecurityLevel.fromNumber(number);
    }

    private static RecordStatus recordStatus(Integer current, String operation) {
        return current == null ? null : Operation.RETIRE.name().equals(operation) ? RecordStatus.RETIRED : RecordStatus.ACTIVE;
    }

    public record Scope(Actor actor, int maxLevel, String departmentCode) {
        private MapSqlParameterSource params() {
            return new MapSqlParameterSource("actorId", actor.id()).addValue("maxLevel", maxLevel)
                .addValue("departmentCode", departmentCode).addValue("institutionWide", actor.institutionWide())
                .addValue("canEdit", actor.edit()).addValue("canReview", actor.review()).addValue("canPublish", actor.publish());
        }
    }

    public record Identity(
        UUID id,
        String objectCode,
        String businessKey,
        String ownerDepartmentCode,
        Integer currentVersion,
        Integer currentClassification,
        RecordStatus status
    ) {}

    public record StoredVersion(
        Version version,
        String requestFingerprint,
        String submitComment,
        String publishComment
    ) {}

    public record NewVersion(
        UUID recordId,
        String objectCode,
        int definitionVersion,
        Integer baseVersion,
        UUID requestId,
        String fingerprint,
        Operation operation,
        Integer targetVersion,
        JsonNode values,
        int level,
        String authorId,
        String comment
    ) {}
}
