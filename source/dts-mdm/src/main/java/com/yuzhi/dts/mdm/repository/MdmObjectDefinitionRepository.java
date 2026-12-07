package com.yuzhi.dts.mdm.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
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

    public String domainCode(String objectCode) {
        return jdbc.queryForObject("SELECT domain_code FROM mdm_object_definition WHERE object_code = ?", String.class, objectCode);
    }

    public Optional<ObjectIdentity> identity(String objectCode) {
        return jdbc.query(
            "SELECT domain_code, domain_id FROM mdm_object_definition WHERE object_code = ?",
            (rs, row) -> new ObjectIdentity(rs.getString("domain_code"), rs.getObject("domain_id", UUID.class)),
            objectCode
        ).stream().findFirst();
    }

    public List<ObjectSummary> summaries(UUID domainId, String domainCode, boolean includeUnpublished) {
        return jdbc.query(
            """
            SELECT o.object_code, p.version AS current_version, p.definition AS published_definition,
                   coalesce(p.definition->>'name', recent.object_name, o.object_code) AS object_name
              FROM mdm_object_definition o
              LEFT JOIN mdm_object_definition_version p ON p.object_code = o.object_code AND p.status = 'PUBLISHED'
              LEFT JOIN LATERAL (
                  SELECT v.definition->>'name' AS object_name
                    FROM mdm_object_definition_version v WHERE v.object_code = o.object_code
                   ORDER BY v.version DESC LIMIT 1
              ) recent ON ?
             WHERE (o.domain_id = ? OR (o.domain_id IS NULL AND o.object_code = 'PROJECT_ARCHIVE' AND lower(o.domain_code) = lower(?)))
               AND (? OR p.version IS NOT NULL)
             ORDER BY o.object_code
            """,
            (rs, row) -> {
                String publishedDefinition = rs.getString("published_definition");
                return new ObjectSummary(
                    rs.getString("object_code"), domainCode, rs.getString("object_name"), rs.getObject("current_version", Integer.class),
                    publishedDefinition == null ? null : parseDefinition(publishedDefinition)
                );
            },
            includeUnpublished, domainId, domainCode, includeUnpublished
        );
    }

    public boolean register(String objectCode, String domainCode, UUID domainId) {
        return jdbc.update(
            "INSERT INTO mdm_object_definition (object_code, domain_code, domain_id) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
            objectCode, domainCode, domainId
        ) == 1;
    }

    public void pinProjectDomain(String objectCode, UUID domainId) {
        jdbc.update("UPDATE mdm_object_definition SET domain_id = ? WHERE object_code = ? AND domain_id IS NULL", domainId, objectCode);
    }

    public void lockObject(String objectCode) {
        jdbc.queryForObject("SELECT object_code FROM mdm_object_definition WHERE object_code = ? FOR UPDATE", String.class, objectCode);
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
            return mapper.writeValueAsString(definition);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize the validated object definition", ex);
        }
    }

    private Definition parseDefinition(String json) {
        try {
            return mapper.readValue(json, Definition.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot read the stored object definition", ex);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    public record StoredVersion(Version version, Integer basedOnVersion) {}

    public record ObjectIdentity(String domainCode, UUID domainId) {}
}
