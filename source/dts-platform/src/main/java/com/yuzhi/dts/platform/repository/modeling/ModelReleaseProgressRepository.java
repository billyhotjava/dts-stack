package com.yuzhi.dts.platform.repository.modeling;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Per-model lookups for the release progress view: which candidate and which structure build each model is in. */
@Repository
public class ModelReleaseProgressRepository {

    /** A model's open candidate first, then its published one, then the latest closed one. */
    private static final String DATA_PRIORITY =
        "case when c.status not in ('PUBLISHED','REJECTED','ROLLED_BACK','CANCELLED','STALE','STRUCTURE_READY','STRUCTURE_FAILED')" +
        " then 0 when c.status = 'PUBLISHED' then 1 else 2 end";

    public record StructureBuild(UUID candidateId, String status, String message) {}

    private final JdbcTemplate jdbc;

    public ModelReleaseProgressRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<UUID, UUID> latestDataCandidates(String tenantId, UUID planId, String environment, List<UUID> modelIds) {
        Map<UUID, UUID> result = new LinkedHashMap<>();
        if (modelIds.isEmpty()) return result;
        jdbc.query(
            "select distinct on (e.model_spec_id) e.model_spec_id, c.id from modeling_model_release_candidate c" +
            " join modeling_model_release_candidate_entry e on e.candidate_id = c.id" +
            " where c.tenant_id = ? and c.plan_id = ? and c.environment = ? and c.origin not in ('SCHEMA_ONLY_INTENT', 'STRUCTURE_BUILD')" +
            " and e.model_spec_id in (" + placeholders(modelIds) + ")" +
            " and not (coalesce(c.review_excluded_model_ids, '[]'::jsonb) @> jsonb_build_array(e.model_spec_id::text))" +
            " order by e.model_spec_id, " + DATA_PRIORITY + ", c.last_modified_date desc, c.id",
            row -> {
                result.put(row.getObject(1, UUID.class), row.getObject(2, UUID.class));
            },
            arguments(tenantId, planId, environment, modelIds)
        );
        return result;
    }

    /** The latest structure build of each model's current revision; a null environment means any environment. */
    public Map<UUID, StructureBuild> latestStructureBuilds(String tenantId, UUID planId, String environment, List<UUID> modelIds) {
        Map<UUID, StructureBuild> result = new LinkedHashMap<>();
        if (modelIds.isEmpty()) return result;
        boolean anyEnvironment = environment == null || environment.isBlank();
        jdbc.query(
            """
            with evidence as (
                select l.model_spec_id, l.candidate_id, l.candidate_status, p.status as run_status,
                       p.message as run_message, o.error_code, checked.verified,
                       coalesce(p.created_date, l.last_modified_date) as attempted_at
                  from (
                    select e.model_spec_id, e.revision, e.checksum, e.implementation_revision, e.implementation_checksum,
                           c.id as candidate_id, c.tenant_id, c.status as candidate_status, c.origin, c.adapter, c.last_modified_date
                      from modeling_model_release_candidate c
                      join modeling_model_release_candidate_entry e
                        on e.candidate_id = c.id and e.tenant_id = c.tenant_id and e.plan_id = c.plan_id
                      join modeling_model_spec s
                        on s.id = e.model_spec_id and s.tenant_id = e.tenant_id and s.plan_id = e.plan_id
                       and e.revision = s.revision and e.checksum = s.current_checksum
                      join modeling_model_implementation i
                        on i.tenant_id = s.tenant_id and i.model_spec_id = s.id and i.status = 'ACTIVE'
                       and i.model_revision = s.revision and i.model_checksum = s.current_checksum
                       and i.implementation_revision = e.implementation_revision
                       and i.current_implementation_checksum = e.implementation_checksum
                       and i.ownership = e.implementation_mode
                     where c.tenant_id = ? and c.plan_id = ?%s
                       and e.model_spec_id in (%s)
                  ) l
                  left join lateral (
                       select p.* from modeling_pipeline_run p
                        where p.tenant_id = l.tenant_id and p.release_candidate_id = l.candidate_id
                          and p.model_spec_id = l.model_spec_id and p.model_revision = l.revision and p.model_checksum = l.checksum
                          and p.implementation_revision = l.implementation_revision
                          and p.implementation_checksum = l.implementation_checksum and p.run_purpose = 'RELEASE_BUILD'
                        order by p.attempt desc, p.created_date desc, p.id desc limit 1
                  ) p on true
                  left join lateral (
                       select o.* from modeling_physical_relation_observation o
                        where o.tenant_id = l.tenant_id and o.pipeline_run_id = p.id
                        order by o.observation_attempt desc, o.created_date desc, o.id desc limit 1
                  ) o on true
                  left join lateral (
                       select coalesce(
                           p.status in ('DBT_SUCCEEDED', 'BUILT', 'PUBLISHED') and o.verified and o.relation_exists
                           and o.release_candidate_id = p.release_candidate_id
                           and o.release_candidate_version = p.release_candidate_version
                           and o.pipeline_run_group_id = p.pipeline_run_group_id
                           and o.model_spec_id = p.model_spec_id and o.model_revision = p.model_revision
                           and o.model_checksum = p.model_checksum and o.implementation_revision = p.implementation_revision
                           and o.implementation_checksum = p.implementation_checksum
                           and o.dbt_invocation_id = p.dbt_invocation_id and o.scoped_bundle_checksum = p.scoped_bundle_checksum
                           and o.run_purpose = p.run_purpose and o.identifier = p.target and o.adapter = l.adapter,
                           false) as verified
                  ) checked on true
                 where l.origin = 'STRUCTURE_BUILD' or (p.status in ('BUILT', 'PUBLISHED') and checked.verified)
            )
            select distinct on (model_spec_id) model_spec_id, candidate_id,
                   case when verified then 'STRUCTURE_READY'
                        when run_status = 'SKIPPED_DEPENDENCY_FAILED' then 'SKIPPED_DEPENDENCY_FAILED'
                        when run_status in ('FAILED', 'FAILED_STALE', 'DBT_SUCCEEDED', 'BUILT', 'PUBLISHED') then 'STRUCTURE_FAILED'
                        when candidate_status in ('DRAFT', 'BUILDING') then candidate_status
                        else 'STRUCTURE_FAILED' end as structure_status,
                   case when verified then null
                        when run_status = 'SKIPPED_DEPENDENCY_FAILED' then '上游失败，本模型未执行'
                        when run_status in ('FAILED', 'FAILED_STALE') then nullif(run_message, '')
                        when error_code is not null then '结构核验未通过：' || error_code
                        when run_status in ('DBT_SUCCEEDED', 'BUILT', 'PUBLISHED') then '建表已执行，结构尚未核验'
                        else null end as structure_message
              from evidence
             order by model_spec_id, attempted_at desc, candidate_id desc
            """.formatted(anyEnvironment ? "" : " and c.environment = ?", placeholders(modelIds)),
            row -> {
                result.put(row.getObject("model_spec_id", UUID.class), new StructureBuild(
                    row.getObject("candidate_id", UUID.class), row.getString("structure_status"), row.getString("structure_message")));
            },
            anyEnvironment ? arguments(tenantId, planId, modelIds) : arguments(tenantId, planId, environment, modelIds)
        );
        return result;
    }

    /** A model revision with a live release in one environment and execution target. */
    public record PublishedRevision(UUID modelSpecId, int revision, String executionTargetKey) {}

    /**
     * The model revisions publication accepts as upstreams: the same RELEASE/PUBLISHED lifecycle events with a physical
     * asset that the publication commit requires (see CandidatePublicationRepository#requirePublishedAssetId).
     */
    public Set<PublishedRevision> publishedRevisions(String tenantId, String environment, Collection<UUID> modelIds) {
        Set<PublishedRevision> result = new HashSet<>();
        List<UUID> ids = modelIds == null ? List.of() : List.copyOf(new LinkedHashSet<>(modelIds));
        if (ids.isEmpty() || environment == null || environment.isBlank()) return result;
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.addAll(ids);
        args.add(environment.trim());
        jdbc.query(
            "select distinct event.model_spec_id, event.model_revision, event.details_json ->> 'executionTargetKey'" +
            " from modeling_model_lifecycle_event event" +
            " where event.tenant_id = ? and event.model_spec_id in (" + placeholders(ids) + ")" +
            " and event.event_type = 'RELEASE' and event.status = 'PUBLISHED'" +
            " and upper(event.details_json ->> 'environment') = upper(?)" +
            " and nullif(btrim(event.details_json ->> 'physicalAssetId'), '') is not null",
            row -> {
                result.add(new PublishedRevision(row.getObject(1, UUID.class), row.getInt(2), row.getString(3)));
            },
            args.toArray()
        );
        return result;
    }

    private static String placeholders(List<UUID> ids) {
        return String.join(",", Collections.nCopies(ids.size(), "?"));
    }

    private static Object[] arguments(String tenantId, UUID planId, List<UUID> ids) {
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(planId);
        args.addAll(ids);
        return args.toArray();
    }

    private static Object[] arguments(String tenantId, UUID planId, String environment, List<UUID> ids) {
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(planId);
        args.add(environment);
        args.addAll(ids);
        return args.toArray();
    }
}
