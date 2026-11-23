package com.yuzhi.dts.platform.repository.modeling;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Recovery sidecar only; canonical definitions and append-only build history remain authoritative.
 */
@Repository
public class OdsRebuildRepository {
    private final JdbcTemplate jdbc;

    public OdsRebuildRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Job(
            UUID id,
            String tenant,
            UUID modelId,
            UUID targetId,
            UUID operation,
            String actor,
            String state,
            String phase,
            String plan,
            String result,
            String error,
            Instant leaseUntil,
            Instant createdAt) {}

    private static final org.springframework.jdbc.core.RowMapper<Job> MAPPER =
            (r, n) ->
                    new Job(
                            r.getObject("id", UUID.class),
                            r.getString("tenant_id"),
                            r.getObject("model_spec_id", UUID.class),
                            r.getObject("target_id", UUID.class),
                            r.getObject("operation_key", UUID.class),
                            r.getString("actor_id"),
                            r.getString("state"),
                            r.getString("phase"),
                            r.getString("plan_json"),
                            r.getString("result_json"),
                            r.getString("error_code"),
                            r.getTimestamp("lease_until") == null
                                    ? null
                                    : r.getTimestamp("lease_until").toInstant(),
                            r.getTimestamp("created_at").toInstant());

    public List<Job> list(String tenant, UUID model) {
        return jdbc.query(
                "select * from modeling_ods_rebuild where tenant_id=? and model_spec_id=? order by"
                    + " created_at desc limit 20",
                MAPPER,
                tenant,
                model);
    }

    public Job get(String tenant, UUID id) {
        return jdbc
                .query(
                        "select * from modeling_ods_rebuild where tenant_id=? and id=?",
                        MAPPER,
                        tenant,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("ODS_REBUILD_NOT_FOUND"));
    }

    public boolean active(String tenant, UUID model) {
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        """
select exists(select 1 from modeling_ods_generation_fence f join modeling_ods_rebuild j on j.id=f.job_id
 where f.tenant_id=? and f.model_spec_id=? and j.state='ACTIVE')
""",
                        Boolean.class,
                        tenant,
                        model));
    }

    /**
     * Bounded reverse closure; exceeding depth/size is blocked rather than silently truncating
     * impact.
     */
    public List<UUID> impact(String tenant, UUID model) {
        var rows =
                jdbc.query(
                        """
with recursive links as (
 select s.id,dep.value->>'modelSpecId' as upstream
 from modeling_model_spec s join modeling_model_spec_revision r on r.model_spec_id=s.id and r.revision=s.revision
 cross join lateral jsonb_array_elements(
   coalesce(r.snapshot_json->'dependsOn','[]'::jsonb)||coalesce(r.snapshot_json->'dimensionRefs','[]'::jsonb)) dep
 where s.tenant_id=?),
affected(id,depth) as (
 select ?::uuid,0
 union select l.id,a.depth+1 from affected a join links l on l.upstream=a.id::text
 where a.depth<33)
select distinct id,depth from affected limit 2001
""",
                        (r, n) -> new Object[] {r.getObject("id", UUID.class), r.getInt("depth")},
                        tenant,
                        model);
        if (rows.size() > 2000 || rows.stream().anyMatch(r -> (int) r[1] > 32))
            throw new IllegalStateException("ODS_REBUILD_IMPACT_LIMIT");
        var result = rows.stream().map(r -> (UUID) r[0]).distinct().toList();
        if (result.size() > 500) throw new IllegalStateException("ODS_REBUILD_IMPACT_LIMIT");
        return result;
    }

    @Transactional
    public Job create(
            String tenant,
            UUID id,
            UUID model,
            UUID target,
            UUID operation,
            String actor,
            String plan,
            List<UUID> affected,
            String executionKey) {
        jdbc.execute("set local lock_timeout='2s'");
        // Serializes begin with competing jobs; checks running materializations before acquiring
        // any business-table lock.
        jdbc.queryForObject(
                "select id from modeling_ods_target where id=? for update", UUID.class, target);
        var previous =
                jdbc.query(
                        "select * from modeling_ods_rebuild where tenant_id=? and operation_key=?",
                        MAPPER,
                        tenant,
                        operation);
        if (!previous.isEmpty()) {
            if (!previous.getFirst().modelId().equals(model))
                throw new IllegalStateException("ODS_REBUILD_OPERATION_REUSED");
            return previous.getFirst();
        }
        if (active(tenant, model)) throw new IllegalStateException("ODS_REBUILD_ACTIVE");
        for (UUID affectedId : affected) {
            Boolean running =
                    jdbc.queryForObject(
                            """
select exists(select 1 from modeling_model_release_candidate_entry e
 join modeling_materialization_dispatch d on d.candidate_id=e.candidate_id and d.tenant_id=e.tenant_id
 where e.tenant_id=? and e.model_spec_id=? and d.status not in ('COMPLETED','FAILED','CANCELLED','BLOCKED'))
""",
                            Boolean.class,
                            tenant,
                            affectedId);
            if (Boolean.TRUE.equals(running))
                throw new IllegalStateException("ODS_REBUILD_BUILD_RUNNING");
        }
        jdbc.update(
                """
insert into modeling_ods_rebuild(id,tenant_id,model_spec_id,target_id,operation_key,actor_id,plan_json)
values(?,?,?,?,?,?,?::jsonb)
""",
                id,
                tenant,
                model,
                target,
                operation,
                actor,
                plan);
        for (UUID affectedId : affected)
            jdbc.update(
                    """
insert into modeling_ods_generation_fence(job_id,tenant_id,model_spec_id,execution_target_key)
values(?,?,?,?)
""",
                    id,
                    tenant,
                    affectedId,
                    executionKey);
        return get(tenant, id);
    }

    @Transactional
    public UUID lease(UUID job) {
        UUID token = UUID.randomUUID();
        if (jdbc.update(
                        """
update modeling_ods_rebuild set lease_token=?,lease_until=current_timestamp+interval '5 minutes',error_code=null
 where id=? and state='ACTIVE' and (lease_until is null or lease_until<current_timestamp)
""",
                        token,
                        job)
                != 1) throw new IllegalStateException("ODS_REBUILD_BUSY");
        return token;
    }

    @Transactional
    public void phase(UUID id, UUID token, String phase, String result) {
        if (jdbc.update(
                        """
update modeling_ods_rebuild set phase=?,result_json=?::jsonb,updated_at=current_timestamp
where id=? and lease_token=? and state='ACTIVE' and lease_until>current_timestamp
""",
                        phase,
                        result,
                        id,
                        token)
                != 1) throw new IllegalStateException("ODS_REBUILD_LEASE_LOST");
        jdbc.update(
                "update modeling_ods_generation_fence set invalidated_before=current_timestamp"
                    + " where job_id=?",
                id);
    }

    @Transactional
    public void finish(UUID id, UUID token, String state, boolean changed) {
        if (jdbc.update(
                        """
update modeling_ods_rebuild set state=?,lease_token=null,lease_until=null,updated_at=current_timestamp
where id=? and lease_token=? and state='ACTIVE' and lease_until>current_timestamp
""",
                        state,
                        id,
                        token)
                != 1) throw new IllegalStateException("ODS_REBUILD_LEASE_LOST");
        if (changed)
            jdbc.update(
                    """
update modeling_ods_generation_fence set suspended=false,invalidated_before=current_timestamp where job_id=?
""",
                    id);
        else jdbc.update("delete from modeling_ods_generation_fence where job_id=?", id);
    }

    @Transactional
    public void release(UUID id, UUID token, String error) {
        jdbc.update(
                """
update modeling_ods_rebuild set lease_token=null,lease_until=null,error_code=?,updated_at=current_timestamp
 where id=? and lease_token=? and state='ACTIVE'
""",
                error,
                id,
                token);
    }
}
