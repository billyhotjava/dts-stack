package com.yuzhi.dts.platform.repository.modeling;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * F15 K3: durable handoff from a confirmed build to catalog asset registration. One row per release
 * candidate; a rebuild of the same candidate re-queues it. Timestamps are timestamptz (UTC).
 */
@Repository
public class ModelAssetRegistrationTaskRepository {

    public enum State {
        PENDING,
        SUCCEEDED,
        FAILED,
    }

    public enum RegistrationPhase { PHYSICAL_DISCOVERY, PUBLICATION }

    public record TaskView(
        UUID id,
        String tenantId,
        UUID candidateId,
        int builtCandidateVersion,
        UUID planId,
        String environment,
        State state,
        int attempts,
        String lastErrorCode,
        String lastErrorMessage,
        Instant nextAttemptAt,
        Instant succeededAt,
        Instant lastModifiedDate,
        RegistrationPhase registrationPhase
    ) {}

    private static final String SELECTION = """
        select id, tenant_id, candidate_id, built_candidate_version, plan_id, environment, state, attempts,
               last_error_code, last_error_message, next_attempt_at, succeeded_at, last_modified_date,
               case when publication_payload is null then 'PHYSICAL_DISCOVERY' else 'PUBLICATION' end as registration_phase
          from modeling_model_asset_registration_task
        """;

    private final JdbcTemplate jdbcTemplate;

    public ModelAssetRegistrationTaskRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Queues (or re-queues after a rebuild) registration for a candidate that has just become BUILT. Joins the
     * BUILT transaction when there is one; the quality reconciler calls it without one, and the pool does not
     * auto-commit.
     */
    @Transactional
    public void enqueue(String tenantId, UUID candidateId, int builtCandidateVersion, UUID planId, String environment, Instant now) {
        Timestamp at = Timestamp.from(now);
        jdbcTemplate.update(
            """
            insert into modeling_model_asset_registration_task (
                id, tenant_id, candidate_id, built_candidate_version, plan_id, environment, state, attempts,
                next_attempt_at, created_date, last_modified_date
            ) values (?, ?, ?, ?, ?, ?, 'PENDING', 0, ?, ?, ?)
            on conflict (tenant_id, candidate_id) do update
               set built_candidate_version = excluded.built_candidate_version,
                   plan_id = excluded.plan_id,
                   environment = excluded.environment,
                   state = 'PENDING',
                   publication_payload = null,
                   attempts = 0,
                   last_error_code = null,
                   last_error_message = null,
                   next_attempt_at = excluded.next_attempt_at,
                   succeeded_at = null,
                   last_modified_date = excluded.last_modified_date
             where modeling_model_asset_registration_task.built_candidate_version < excluded.built_candidate_version
            """,
            UUID.randomUUID(), tenantId, candidateId, builtCandidateVersion, planId, environment, at, at, at
        );
    }

    /** The final publication supersedes its earlier physical-discovery task, using a new CAS identity. */
    @Transactional
    public void enqueuePublication(String tenantId, UUID candidateId, int candidateVersion, UUID planId,
        String environment, String payload, Instant now) {
        int written = jdbcTemplate.update("""
            insert into modeling_model_asset_registration_task (
                id, tenant_id, candidate_id, built_candidate_version, plan_id, environment, state, attempts,
                next_attempt_at, created_date, last_modified_date, publication_payload
            ) values (?, ?, ?, ?, ?, ?, 'PENDING', 0, ?, ?, ?, cast(? as jsonb))
            on conflict (tenant_id, candidate_id) do update
               set id = excluded.id, built_candidate_version = excluded.built_candidate_version,
                   plan_id = excluded.plan_id, environment = excluded.environment,
                   state = 'PENDING', attempts = 0, last_error_code = null, last_error_message = null,
                   next_attempt_at = excluded.next_attempt_at, succeeded_at = null,
                   last_modified_date = excluded.last_modified_date,
                   publication_payload = excluded.publication_payload
             where modeling_model_asset_registration_task.built_candidate_version < excluded.built_candidate_version
            """, UUID.randomUUID(), tenantId, candidateId, candidateVersion, planId, environment,
            Timestamp.from(now), Timestamp.from(now), Timestamp.from(now), payload);
        if (written == 0 && !jdbcTemplate.queryForObject("""
            select exists(select 1 from modeling_model_asset_registration_task
                where tenant_id=? and candidate_id=? and built_candidate_version=?
                  and publication_payload=cast(? as jsonb))
            """, Boolean.class, tenantId, candidateId, candidateVersion, payload)) {
            throw new IllegalStateException("Publication registration task has a conflicting fixed version");
        }
    }

    /** Serialize asset consumers without holding the warehouse-plan lock used by modeling commands. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockPublicationScope(TaskView task) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
            "select pg_try_advisory_xact_lock(hashtextextended(?, 0))", Boolean.class,
            "model-publication-assets:" + task.tenantId() + ":" + task.planId() + ":" + task.environment()));
    }

    /** Busy is a waiting condition, so release the claim without consuming a registration attempt. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void deferBusyPublication(TaskView task, int attempt, Instant now) {
        jdbcTemplate.update("""
            update modeling_model_asset_registration_task
               set attempts=attempts-1, next_attempt_at=?, last_modified_date=?
             where id=? and tenant_id=? and built_candidate_version=? and attempts=? and state <> 'SUCCEEDED'
            """, Timestamp.from(now.plusSeconds(10)), Timestamp.from(now), task.id(), task.tenantId(),
            task.builtCandidateVersion(), attempt);
    }

    public Optional<String> publicationPayload(TaskView task) {
        return jdbcTemplate.query("""
            select publication_payload::text from modeling_model_asset_registration_task
             where id=? and tenant_id=? and built_candidate_version=?
            """, (row, index) -> row.getString(1), task.id(), task.tenantId(), task.builtCandidateVersion())
            .stream().filter(java.util.Objects::nonNull).findFirst();
    }

    public Optional<TaskView> findByCandidate(String tenantId, UUID candidateId) {
        return jdbcTemplate
            .query(SELECTION + " where tenant_id = ? and candidate_id = ?", ModelAssetRegistrationTaskRepository::map, tenantId, candidateId)
            .stream()
            .findFirst();
    }

    public Optional<TaskView> findById(String tenantId, UUID id) {
        return jdbcTemplate.query(SELECTION + " where tenant_id = ? and id = ?", ModelAssetRegistrationTaskRepository::map, tenantId, id)
            .stream().findFirst();
    }

    public List<TaskView> pendingPage(String tenantId, int offset, int size) {
        return jdbcTemplate.query(SELECTION + " where tenant_id = ? and state <> 'SUCCEEDED' order by created_date desc, id limit ? offset ?",
            ModelAssetRegistrationTaskRepository::map, tenantId, size, offset);
    }

    /** A manual retry gets a new attempt identity, so an expired worker cannot complete it. */
    public boolean retry(TaskView expected, Instant now) {
        return jdbcTemplate.update("""
            update modeling_model_asset_registration_task
               set id = ?, state = 'PENDING', attempts = 0, next_attempt_at = ?, last_modified_date = ?,
                   last_error_code = null, last_error_message = null
             where id = ? and tenant_id = ? and built_candidate_version = ? and state <> 'SUCCEEDED'
            """, UUID.randomUUID(), Timestamp.from(now), Timestamp.from(now), expected.id(), expected.tenantId(),
            expected.builtCandidateVersion()) == 1;
    }

    /**
     * The candidate version at which a person started the build that became BUILT. BUILT itself is recorded by
     * the Airflow service callback, so registration runs under the build initiator's modeling authorization.
     */
    public Optional<Integer> findBuildInitiatorVersion(String tenantId, UUID candidateId, int builtCandidateVersion) {
        return Optional.ofNullable(
            jdbcTemplate.queryForObject(
                """
                select max(candidate_version)
                  from modeling_model_release_candidate_command
                 where tenant_id = ? and candidate_id = ? and to_status = 'BUILDING' and candidate_version < ?
                """,
                Integer.class,
                tenantId, candidateId, builtCandidateVersion
            )
        );
    }

    public List<TaskView> findDue(Instant now, int maxAttempts, int limit) {
        return jdbcTemplate.query(
            SELECTION + " where state <> 'SUCCEEDED' and (last_error_code is null or last_error_code <> 'MODEL_ASSET_PUBLICATION_SUPERSEDED') and attempts < ? and next_attempt_at <= ? order by next_attempt_at, id limit ?",
            ModelAssetRegistrationTaskRepository::map,
            maxAttempts, Timestamp.from(now), limit
        );
    }

    /**
     * Claims one attempt by pushing its next attempt out by the lease. Returns false if another worker or a
     * manual registration got there first, so an attempt runs at most once per lease.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claim(TaskView expected, Instant now, Instant leaseUntil) {
        return jdbcTemplate.update(
            """
            update modeling_model_asset_registration_task
               set attempts = attempts + 1, next_attempt_at = ?, last_modified_date = ?
             where id = ? and built_candidate_version = ? and attempts = ?
               and state <> 'SUCCEEDED' and attempts < 5 and next_attempt_at <= ?
               and (last_error_code is null or last_error_code <> 'MODEL_ASSET_PUBLICATION_SUPERSEDED')
            """,
            Timestamp.from(leaseUntil), Timestamp.from(now), expected.id(), expected.builtCandidateVersion(), expected.attempts(), Timestamp.from(now)
        ) == 1;
    }

    public boolean markSucceeded(TaskView expected, int attempt, Instant now) {
        return jdbcTemplate.update(
            """
            update modeling_model_asset_registration_task
               set state = 'SUCCEEDED', succeeded_at = ?, last_error_code = null, last_error_message = null, last_modified_date = ?
             where id = ? and tenant_id = ? and built_candidate_version = ? and attempts = ?
            """,
            Timestamp.from(now), Timestamp.from(now), expected.id(), expected.tenantId(), expected.builtCandidateVersion(), attempt
        ) == 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(TaskView expected, int attempt, String errorCode, String errorMessage, Instant nextAttemptAt, Instant now) {
        jdbcTemplate.update(
            """
            update modeling_model_asset_registration_task
               set state = 'FAILED', last_error_code = ?, last_error_message = ?, next_attempt_at = ?, last_modified_date = ?
             where id = ? and built_candidate_version = ? and attempts = ? and state <> 'SUCCEEDED'
            """,
            errorCode, truncate(errorMessage), Timestamp.from(nextAttemptAt), Timestamp.from(now), expected.id(), expected.builtCandidateVersion(), attempt
        );
    }

    /** Supersession is permanent; keep the failure visible for review without automatic retry. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSuperseded(TaskView expected, int attempt, Instant now) {
        jdbcTemplate.update("""
            update modeling_model_asset_registration_task
               set state='FAILED', last_error_code='MODEL_ASSET_PUBLICATION_SUPERSEDED',
                   last_error_message='待登记的发布版本已撤回或被新版本替代', last_modified_date=?
             where id=? and tenant_id=? and built_candidate_version=? and attempts=? and state <> 'SUCCEEDED'
            """, Timestamp.from(now), expected.id(), expected.tenantId(), expected.builtCandidateVersion(), attempt);
    }

    /** Caller holds the matching publication-scope or legacy plan lock before locking the attempt. */
    public boolean lockAttempt(TaskView expected, int attempt) {
        return !jdbcTemplate.queryForList("""
            select id from modeling_model_asset_registration_task
             where id = ? and tenant_id = ? and built_candidate_version = ? and attempts = ? and state <> 'SUCCEEDED'
             for update
            """, UUID.class, expected.id(), expected.tenantId(), expected.builtCandidateVersion(), attempt).isEmpty();
    }

    private static String truncate(String value) {
        if (value == null) return null;
        return value.length() <= 1000 ? value : value.substring(0, 1000);
    }

    private static TaskView map(ResultSet row, int rowNumber) throws SQLException {
        return new TaskView(
            row.getObject("id", UUID.class),
            row.getString("tenant_id"),
            row.getObject("candidate_id", UUID.class),
            row.getInt("built_candidate_version"),
            row.getObject("plan_id", UUID.class),
            row.getString("environment"),
            State.valueOf(row.getString("state")),
            row.getInt("attempts"),
            row.getString("last_error_code"),
            row.getString("last_error_message"),
            instant(row.getTimestamp("next_attempt_at")),
            instant(row.getTimestamp("succeeded_at")),
            instant(row.getTimestamp("last_modified_date")),
            RegistrationPhase.valueOf(row.getString("registration_phase"))
        );
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
