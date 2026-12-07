package com.yuzhi.dts.mdm.repository;

import static com.yuzhi.dts.mdm.domain.MdmObjectDefinition.RuleType.UNIQUE_WHEN;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Definition;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.ObjectSummary;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Status;
import com.yuzhi.dts.mdm.domain.MdmObjectDefinition.Version;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MdmObjectDefinitionRepository {

    private static final String VERSION_COLS = """
        version, based_on_version, revision, status, definition, author_id, reviewer_id, publisher_id,
        review_comment, created_at, updated_at, submitted_at, reviewed_at, published_at
        """;
    private static final String SELECT_VERSION = "SELECT " + VERSION_COLS + " FROM mdm_object_definition_version";
    private static final String RETURN_VERSION = " WHERE object_code = ? AND version = ? AND revision = ? RETURNING " + VERSION_COLS;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public MdmObjectDefinitionRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public Optional<ObjectIdentity> identity(UUID domainId, String objectCode) {
        return jdbc.query(
            "SELECT domain_code FROM mdm_object_definition WHERE domain_id = ? AND object_code = ?",
            (rs, row) -> new ObjectIdentity(rs.getString("domain_code")),
            domainId, objectCode
        ).stream().findFirst();
    }

    public List<ObjectSummary> summaries(UUID domainId, boolean includeUnpublished) {
        return jdbc.query(
            """
            SELECT o.object_code, o.domain_code, p.version AS current_version, p.definition AS published_definition,
                   coalesce(p.definition->>'name', recent.object_name, o.object_code) AS object_name
              FROM mdm_object_definition o
              LEFT JOIN mdm_object_definition_version p ON p.object_code = o.object_code AND p.status = 'PUBLISHED'
              LEFT JOIN LATERAL (
                  SELECT v.definition->>'name' AS object_name
                    FROM mdm_object_definition_version v WHERE v.object_code = o.object_code
                   ORDER BY v.version DESC LIMIT 1
              ) recent ON ?
             WHERE o.domain_id = ?
               AND (? OR p.version IS NOT NULL)
             ORDER BY o.object_code
            """,
            (rs, row) -> {
                String publishedDefinition = rs.getString("published_definition");
                return new ObjectSummary(
                    rs.getString("object_code"), rs.getString("domain_code"), rs.getString("object_name"), rs.getObject("current_version", Integer.class),
                    publishedDefinition == null ? null : parseDefinition(publishedDefinition)
                );
            },
            includeUnpublished, domainId, includeUnpublished
        );
    }

    public boolean register(String objectCode, String domainCode, UUID domainId) {
        return jdbc.update(
            "INSERT INTO mdm_object_definition (object_code, domain_code, domain_id) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
            objectCode, domainCode, domainId
        ) == 1;
    }

    public boolean lockObject(UUID domainId, String objectCode) {
        return !jdbc.queryForList("SELECT object_code FROM mdm_object_definition WHERE domain_id = ? AND object_code = ? FOR UPDATE",
            String.class, domainId, objectCode).isEmpty();
    }

    public boolean hasConflictingOwnerValues(String objectCode, String fieldCode) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            """
            SELECT EXISTS (
                SELECT 1 FROM mdm_business_record r
                JOIN mdm_business_record_version v ON v.record_id = r.id
                CROSS JOIN LATERAL (SELECT v.record_data ->> CAST(? AS text) AS code) owner
                WHERE r.object_code = ? AND owner.code IS NOT NULL
                  AND upper(btrim(owner.code) COLLATE "C") <> r.owner_department_code
            )
            """,
            Boolean.class, fieldCode, objectCode
        ));
    }

    public List<String> recordOwnerDepartments(String objectCode) {
        return jdbc.queryForList(
            "SELECT DISTINCT owner_department_code FROM mdm_business_record WHERE object_code = ?", String.class, objectCode
        );
    }

    public List<Version> versions(String objectCode, boolean includeUnpublished) {
        String publicStatuses = includeUnpublished ? "" : " AND status IN ('PUBLISHED', 'SUPERSEDED')";
        return jdbc.query(SELECT_VERSION + " WHERE object_code = ?" + publicStatuses + " ORDER BY version DESC", this::mapVersion, objectCode);
    }

    public Optional<Version> published(String objectCode) {
        return jdbc
            .query(SELECT_VERSION + " WHERE object_code = ? AND status = 'PUBLISHED'", this::mapVersion, objectCode)
            .stream()
            .findFirst();
    }

    public Optional<StoredVersion> findVersion(String objectCode, int version) {
        return jdbc
            .query(
                SELECT_VERSION + " WHERE object_code = ? AND version = ?",
                (rs, rowNum) -> new StoredVersion(mapVersion(rs, rowNum), rs.getObject("based_on_version", Integer.class)),
                objectCode,
                version
            )
            .stream()
            .findFirst();
    }

    public Version insert(String objectCode, Integer basedOnVersion, Definition definition, String authorId) {
        return jdbc.queryForObject(
            """
                INSERT INTO mdm_object_definition_version (object_code, version, based_on_version, status, definition, author_id)
                SELECT ?, COALESCE(max(version), 0) + 1, ?, 'DRAFT', CAST(? AS jsonb), ?
                  FROM mdm_object_definition_version WHERE object_code = ?
                RETURNING
                """ + VERSION_COLS,
            this::mapVersion,
            objectCode,
            basedOnVersion,
            definitionJson(definition),
            authorId,
            objectCode
        );
    }

    public Version updateDraft(String objectCode, Version current, Definition definition) {
        return jdbc.queryForObject(
            """
                UPDATE mdm_object_definition_version
                   SET definition = CAST(? AS jsonb), revision = revision + 1, updated_at = CURRENT_TIMESTAMP
                """ + RETURN_VERSION,
            this::mapVersion,
            definitionJson(definition),
            objectCode,
            current.version(),
            current.revision()
        );
    }

    public Version submit(String objectCode, Version current, String comment) {
        return jdbc.queryForObject(
            """
                UPDATE mdm_object_definition_version
                   SET status = 'IN_REVIEW', submit_comment = ?, submitted_at = CURRENT_TIMESTAMP,
                       revision = revision + 1, updated_at = CURRENT_TIMESTAMP
                """ + RETURN_VERSION,
            this::mapVersion,
            comment,
            objectCode,
            current.version(),
            current.revision()
        );
    }

    public Version review(String objectCode, Version current, Status status, String reviewerId, String comment) {
        return jdbc.queryForObject(
            """
                UPDATE mdm_object_definition_version
                   SET status = ?, reviewer_id = ?, review_comment = ?, reviewed_at = CURRENT_TIMESTAMP,
                       revision = revision + 1, updated_at = CURRENT_TIMESTAMP
                """ + RETURN_VERSION,
            this::mapVersion,
            status.name(),
            reviewerId,
            comment,
            objectCode,
            current.version(),
            current.revision()
        );
    }

    public void supersede(String objectCode, Version current) {
        jdbc.update(
            """
            UPDATE mdm_object_definition_version
               SET status = 'SUPERSEDED', revision = revision + 1, updated_at = CURRENT_TIMESTAMP
             WHERE object_code = ? AND version = ? AND revision = ?
            """,
            objectCode,
            current.version(),
            current.revision()
        );
    }

    public Version publish(String objectCode, Version current, String publisherId, String comment) {
        return jdbc.queryForObject(
            """
                UPDATE mdm_object_definition_version
                   SET status = 'PUBLISHED', publisher_id = ?, publish_comment = ?, published_at = CURRENT_TIMESTAMP,
                       revision = revision + 1, updated_at = CURRENT_TIMESTAMP
                """ + RETURN_VERSION,
            this::mapVersion,
            publisherId,
            comment,
            objectCode,
            current.version(),
            current.revision()
        );
    }

    private Version mapVersion(ResultSet rs, int rowNum) throws SQLException {
        return new Version(
            rs.getInt("version"),
            rs.getLong("revision"),
            Status.valueOf(rs.getString("status")),
            parseDefinition(rs.getString("definition")),
            rs.getString("author_id"),
            rs.getString("reviewer_id"),
            rs.getString("publisher_id"),
            rs.getString("review_comment"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"),
            instant(rs, "submitted_at"),
            instant(rs, "reviewed_at"),
            instant(rs, "published_at")
        );
    }

    private String definitionJson(Definition definition) {
        try {
            if (definition.rules().stream().anyMatch(rule -> rule.type() == UNIQUE_WHEN)) {
                // The earlier runtime can still read the original rules array after an application rollback.
                ObjectNode stored = mapper.valueToTree(definition);
                ArrayNode recordRules = mapper.createArrayNode();
                ArrayNode uniqueRules = stored.putArray("uniqueRules");
                stored.withArray("rules").forEach(rule -> {
                    (UNIQUE_WHEN.name().equals(rule.path("type").asText()) ? uniqueRules : recordRules).add(rule);
                });
                stored.set("rules", recordRules);
                return mapper.writeValueAsString(stored);
            }
            return mapper.writeValueAsString(definition);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize the validated object definition", ex);
        }
    }

    private Definition parseDefinition(String json) {
        try {
            ObjectNode stored = mapper.readValue(json, ObjectNode.class);
            var uniqueRules = stored.remove("uniqueRules");
            if (uniqueRules instanceof ArrayNode unique) {
                stored.withArray("rules").addAll(unique);
            } else if (uniqueRules != null) {
                throw new IllegalStateException("Stored object definition uniqueRules must be an array");
            }
            return mapper.treeToValue(stored, Definition.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot read the stored object definition", ex);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    public record StoredVersion(Version version, Integer basedOnVersion) {}

    public record ObjectIdentity(String domainCode) {}
}
