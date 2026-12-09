package com.yuzhi.dts.mdm.repository;

import com.yuzhi.dts.mdm.domain.MdmApproval.Provider;
import com.yuzhi.dts.mdm.domain.MdmApproval.Subject;
import com.yuzhi.dts.mdm.domain.MdmApproval.SubjectType;
import com.yuzhi.dts.mdm.domain.MdmApproval.Ticket;
import com.yuzhi.dts.mdm.domain.MdmApproval.TicketStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MdmApprovalTicketRepository {

    private static final String SELECT_TICKET = """
        SELECT t.*, coalesce(p.definition->>'name', d.definition->>'name', t.object_code) AS object_name, r.business_key
          FROM mdm_approval_ticket t
          LEFT JOIN mdm_object_definition_version p ON p.object_code = t.object_code AND p.status = 'PUBLISHED'
          LEFT JOIN mdm_object_definition_version d
                 ON t.subject_type = 'DEFINITION' AND d.object_code = t.object_code AND d.version = t.version
          LEFT JOIN mdm_business_record r ON r.id = t.record_id
          LEFT JOIN mdm_business_record_version rv ON rv.record_id = t.record_id AND rv.version = t.version
        """;

    private final NamedParameterJdbcTemplate jdbc;

    public MdmApprovalTicketRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Subject subject, long submittedRevision, Provider provider, String submitterId) {
        jdbc.update(
            """
            INSERT INTO mdm_approval_ticket (id, subject_type, domain_id, object_code, record_id, version,
                                             submitted_revision, provider, status, submitter_id)
            VALUES (:id, :subjectType, :domainId, :objectCode, :recordId, :version, :revision, :provider, 'PENDING', :submitter)
            """,
            subjectParams(subject).addValue("id", UUID.randomUUID()).addValue("revision", submittedRevision)
                .addValue("provider", provider.name()).addValue("submitter", submitterId)
        );
    }

    /** Locks the ticket of a submitted version. */
    public Optional<Ticket> lockBySubject(Subject subject) {
        String where = subject.type() == SubjectType.DEFINITION
            ? " WHERE t.subject_type = 'DEFINITION' AND t.object_code = :objectCode AND t.version = :version"
            : " WHERE t.subject_type = 'RECORD' AND t.record_id = :recordId AND t.version = :version";
        return jdbc.query(SELECT_TICKET + where + " FOR UPDATE OF t", subjectParams(subject), this::ticket).stream().findFirst();
    }

    public Optional<Ticket> findById(UUID ticketId) {
        return jdbc.query(SELECT_TICKET + " WHERE t.id = :id", new MapSqlParameterSource("id", ticketId), this::ticket).stream().findFirst();
    }

    public void decide(UUID ticketId, TicketStatus status, String decidedBy, String comment, String externalRef) {
        jdbc.update(
            """
            UPDATE mdm_approval_ticket
               SET status = :status, decided_by = :decidedBy, decision_comment = :comment,
                   external_ref = coalesce(:externalRef, external_ref), decided_at = CURRENT_TIMESTAMP
             WHERE id = :id AND status = 'PENDING'
            """,
            new MapSqlParameterSource("id", ticketId).addValue("status", status.name()).addValue("decidedBy", decidedBy)
                .addValue("comment", comment).addValue("externalRef", externalRef)
        );
    }

    /**
     * Pending tickets of one domain. Definitions need model review; records additionally follow the actor's
     * department and clearance, matching the record list visibility.
     */
    public List<Ticket> pendingForReviewer(UUID domainId, ReviewerFilter filter, int limit, boolean builtinOnly) {
        return jdbc.query(
            SELECT_TICKET + """
             WHERE t.domain_id = :domainId AND t.status = 'PENDING' AND t.submitter_id <> :actorId
               AND (NOT :builtinOnly OR t.provider = 'BUILTIN')
               AND ((t.subject_type = 'DEFINITION' AND :modelReview)
                 OR (t.subject_type = 'RECORD' AND :recordReview AND rv.classification <= :maxLevel
                     AND (:institutionWide OR r.owner_department_code = :departmentCode)))
             ORDER BY t.created_at, t.id
             LIMIT :limit
            """,
            filter.params().addValue("domainId", domainId).addValue("limit", limit).addValue("builtinOnly", builtinOnly),
            this::ticket
        );
    }

    public List<Ticket> submittedBy(UUID domainId, String actorId, int limit) {
        return jdbc.query(
            SELECT_TICKET + """
             WHERE t.domain_id = :domainId AND t.submitter_id = :actorId
             ORDER BY t.status = 'PENDING' DESC, coalesce(t.decided_at, t.created_at) DESC, t.id
             LIMIT :limit
            """,
            new MapSqlParameterSource("domainId", domainId).addValue("actorId", actorId).addValue("limit", limit),
            this::ticket
        );
    }

    /** Pending external tickets in submission order, after the given ticket when a cursor is supplied. */
    public List<Ticket> pendingExternal(UUID after, int limit) {
        String cursor = after == null ? "" : """
             AND (t.created_at, t.id) > (SELECT c.created_at, c.id FROM mdm_approval_ticket c WHERE c.id = :after)
            """;
        return jdbc.query(
            SELECT_TICKET + " WHERE t.provider = 'EXTERNAL' AND t.status = 'PENDING'" + cursor + " ORDER BY t.created_at, t.id LIMIT :limit",
            new MapSqlParameterSource("after", after).addValue("limit", limit),
            this::ticket
        );
    }

    public boolean exists(UUID ticketId) {
        Integer found = jdbc.queryForObject(
            "SELECT count(*) FROM mdm_approval_ticket WHERE id = :id", new MapSqlParameterSource("id", ticketId), Integer.class
        );
        return found != null && found > 0;
    }

    private static MapSqlParameterSource subjectParams(Subject subject) {
        return new MapSqlParameterSource("subjectType", subject.type().name()).addValue("domainId", subject.domainId())
            .addValue("objectCode", subject.objectCode()).addValue("recordId", subject.recordId())
            .addValue("version", subject.version());
    }

    private Ticket ticket(ResultSet rs, int row) throws SQLException {
        return new Ticket(
            rs.getObject("id", UUID.class),
            SubjectType.valueOf(rs.getString("subject_type")),
            rs.getObject("domain_id", UUID.class),
            rs.getString("object_code"),
            rs.getString("object_name"),
            rs.getObject("record_id", UUID.class),
            rs.getString("business_key"),
            rs.getInt("version"),
            rs.getLong("submitted_revision"),
            Provider.valueOf(rs.getString("provider")),
            TicketStatus.valueOf(rs.getString("status")),
            rs.getString("submitter_id"),
            rs.getString("decided_by"),
            rs.getString("decision_comment"),
            rs.getString("external_ref"),
            instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("decided_at"))
        );
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record ReviewerFilter(
        String actorId, boolean modelReview, boolean recordReview, int maxLevel, String departmentCode, boolean institutionWide
    ) {
        private MapSqlParameterSource params() {
            return new MapSqlParameterSource("actorId", actorId).addValue("modelReview", modelReview)
                .addValue("recordReview", recordReview).addValue("maxLevel", maxLevel)
                .addValue("departmentCode", departmentCode).addValue("institutionWide", institutionWide);
        }
    }
}
