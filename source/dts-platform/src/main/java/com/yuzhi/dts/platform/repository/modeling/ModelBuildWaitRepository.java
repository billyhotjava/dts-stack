package com.yuzhi.dts.platform.repository.modeling;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Models whose trial build waits for ODS data (stage 5). At most one WAITING row per model and environment. */
@Repository
public class ModelBuildWaitRepository {

    public enum Status {
        WAITING,
        STARTED,
        DROPPED,
        CANCELLED,
    }

    public record NewWait(UUID modelSpecId, int modelRevision, int implementationRevision) {}

    public record Wait(
        UUID id,
        String tenantId,
        UUID planId,
        String environment,
        UUID modelSpecId,
        int modelRevision,
        int implementationRevision,
        String strategy,
        String requestedBy,
        UUID structureCandidateId,
        Status status,
        UUID candidateId,
        String waitingFor,
        String outcomeCode,
        String outcomeMessage,
        int attemptCount,
        Instant createdAt,
        Instant updatedAt
    ) {}

    public record Group(String tenantId, UUID planId, String environment) {
        String cursor() {
            return planId + "/" + environment + "/" + tenantId;
        }
    }

    private static final String COLUMNS = """
        id,tenant_id,plan_id,environment,model_spec_id,model_revision,implementation_revision,strategy,requested_by,
        structure_candidate_id,status,candidate_id,waiting_for,outcome_code,outcome_message,attempt_count,created_at,updated_at
        """;

    private final JdbcTemplate jdbc;

    public ModelBuildWaitRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A new request for the same model replaces the earlier wait: the latest requester and revision win. */
    public void register(
        String tenantId,
        UUID planId,
        String environment,
        String strategy,
        String requestedBy,
        UUID structureCandidateId,
        List<NewWait> waits
    ) {
        for (NewWait wait : waits) {
            jdbc.update(
                """
                insert into modeling_build_wait(id,tenant_id,plan_id,environment,model_spec_id,model_revision,
                 implementation_revision,strategy,requested_by,structure_candidate_id,status)
                values(?,?,?,?,?,?,?,?,?,?,'WAITING')
                on conflict (tenant_id,plan_id,environment,model_spec_id) where status='WAITING' do update set
                 id=excluded.id,model_revision=excluded.model_revision,implementation_revision=excluded.implementation_revision,
                 strategy=excluded.strategy,requested_by=excluded.requested_by,
                 structure_candidate_id=excluded.structure_candidate_id,waiting_for=null,outcome_code=null,
                 outcome_message=null,attempt_count=0,updated_at=current_timestamp
                """,
                UUID.randomUUID(),
                tenantId,
                planId,
                environment,
                wait.modelSpecId(),
                wait.modelRevision(),
                wait.implementationRevision(),
                strategy,
                requestedBy,
                structureCandidateId
            );
        }
    }

    /** Round-robin over plans that still have waiting models. */
    public Optional<Group> nextGroup(Group after) {
        List<Group> groups = jdbc.query(
            """
            select distinct tenant_id,plan_id,environment, plan_id::text||'/'||environment||'/'||tenant_id as cursor
              from modeling_build_wait where status='WAITING' and plan_id::text||'/'||environment||'/'||tenant_id > ?
             order by cursor limit 1
            """,
            (rs, n) -> new Group(rs.getString("tenant_id"), rs.getObject("plan_id", UUID.class), rs.getString("environment")),
            after == null ? "" : after.cursor()
        );
        return groups.stream().findFirst();
    }

    public List<Wait> waiting(Group group) {
        return jdbc.query(
            "select " + COLUMNS + " from modeling_build_wait where tenant_id=? and plan_id=? and environment=?" +
            " and status='WAITING' order by created_at,model_spec_id",
            ModelBuildWaitRepository::map,
            group.tenantId(),
            group.planId(),
            group.environment()
        );
    }

    /** Called inside the trial-start transaction, after taking the plan lock. Cancellation and replacement serialize here. */
    public Optional<Wait> lockWaiting(Group group, UUID id) {
        return jdbc.query(
            "select " + COLUMNS + " from modeling_build_wait where tenant_id=? and plan_id=? and environment=?" +
                " and id=? and status='WAITING' for update",
            ModelBuildWaitRepository::map, group.tenantId(), group.planId(), group.environment(), id
        ).stream().findFirst();
    }

    /** Verify the pins actually reserved by the build, rather than a current-version read made before it started. */
    public boolean matchesBuild(Wait wait, UUID candidateId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "select exists(select 1 from modeling_model_release_candidate_entry where tenant_id=? and candidate_id=?" +
                " and model_spec_id=? and revision=? and implementation_revision=?)",
            Boolean.class, wait.tenantId(), candidateId, wait.modelSpecId(), wait.modelRevision(), wait.implementationRevision()
        ));
    }

    /** The latest wait of each model in the plan: open ones, and closed ones from the last seven days. */
    public List<Wait> latest(String tenantId, UUID planId, String environment) {
        return jdbc.query(
            "select distinct on (model_spec_id) " + COLUMNS + " from modeling_build_wait where tenant_id=? and plan_id=?" +
            " and environment=? and (status='WAITING' or updated_at > current_timestamp - interval '7 days')" +
            " order by model_spec_id, updated_at desc, created_at desc",
            ModelBuildWaitRepository::map,
            tenantId,
            planId,
            environment
        );
    }

    public String structureStatus(String tenantId, UUID candidateId) {
        List<String> status = jdbc.queryForList(
            "select status from modeling_model_release_candidate where tenant_id=? and id=?",
            String.class,
            tenantId,
            candidateId
        );
        return status.isEmpty() ? null : status.getFirst();
    }

    public void noteWaiting(Collection<UUID> ids, String waitingFor) {
        for (UUID id : ids) {
            jdbc.update(
                "update modeling_build_wait set waiting_for=?,outcome_code=null,outcome_message=null,updated_at=current_timestamp" +
                " where id=? and status='WAITING' and waiting_for is distinct from ?",
                waitingFor,
                id,
                waitingFor
            );
        }
    }

    /** A temporary failure keeps the wait; the attempt count lets the job give up after repeated failures. */
    public void noteAttempt(Collection<UUID> ids, String code, String message) {
        for (UUID id : ids) {
            jdbc.update(
                "update modeling_build_wait set attempt_count=attempt_count+1,outcome_code=?,outcome_message=?," +
                "updated_at=current_timestamp where id=? and status='WAITING'",
                code,
                truncate(message),
                id
            );
        }
    }

    public int markStarted(Collection<UUID> ids, UUID candidateId) {
        int changed = 0;
        for (UUID id : ids) {
            changed += jdbc.update(
                "update modeling_build_wait set status='STARTED',candidate_id=?,waiting_for=null,outcome_code=null," +
                "outcome_message=null,updated_at=current_timestamp where id=? and status='WAITING'",
                candidateId,
                id
            );
        }
        return changed;
    }

    public int markDropped(Collection<UUID> ids, String code, String message) {
        int changed = 0;
        for (UUID id : ids) {
            changed += jdbc.update(
                "update modeling_build_wait set status='DROPPED',outcome_code=?,outcome_message=?,updated_at=current_timestamp" +
                " where id=? and status='WAITING'",
                code,
                truncate(message),
                id
            );
        }
        return changed;
    }

    public int cancel(String tenantId, UUID planId, String environment, Collection<UUID> modelSpecIds, String actorId) {
        int changed = 0;
        for (UUID model : modelSpecIds) {
            changed += jdbc.update(
                "update modeling_build_wait set status='CANCELLED',outcome_code='CANCELLED_BY_USER',outcome_message=?," +
                "updated_at=current_timestamp where tenant_id=? and plan_id=? and environment=? and model_spec_id=?" +
                " and status='WAITING'",
                truncate("由 " + actorId + " 取消等待"),
                tenantId,
                planId,
                environment,
                model
            );
        }
        return changed;
    }

    private static String truncate(String value) {
        if (value == null) return null;
        return value.length() <= 1000 ? value : value.substring(0, 1000);
    }

    private static Wait map(ResultSet rs, int row) throws SQLException {
        Timestamp created = rs.getTimestamp("created_at");
        Timestamp updated = rs.getTimestamp("updated_at");
        return new Wait(
            rs.getObject("id", UUID.class),
            rs.getString("tenant_id"),
            rs.getObject("plan_id", UUID.class),
            rs.getString("environment"),
            rs.getObject("model_spec_id", UUID.class),
            rs.getInt("model_revision"),
            rs.getInt("implementation_revision"),
            rs.getString("strategy"),
            rs.getString("requested_by"),
            rs.getObject("structure_candidate_id", UUID.class),
            Status.valueOf(rs.getString("status")),
            rs.getObject("candidate_id", UUID.class),
            rs.getString("waiting_for"),
            rs.getString("outcome_code"),
            rs.getString("outcome_message"),
            rs.getInt("attempt_count"),
            created == null ? null : created.toInstant(),
            updated == null ? null : updated.toInstant()
        );
    }
}
