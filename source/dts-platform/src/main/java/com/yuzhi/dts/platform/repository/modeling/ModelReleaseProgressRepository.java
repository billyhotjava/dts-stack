package com.yuzhi.dts.platform.repository.modeling;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Current structure-build evidence; data runs are projected from the operational run ledger. */
@Repository
public class ModelReleaseProgressRepository {

    public record StructureBuild(UUID candidateId, String status, String message) {}

    private final JdbcTemplate jdbc;

    public ModelReleaseProgressRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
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
                       l.review_mode, p.message as run_message, o.error_code, checked.verified,
                       p.id is not null and dispatch.id is null as missing_dispatch,
                       p.id is not null and dispatch.id is not null and not dispatch_check.dispatch_valid as invalid_dispatch,
                       coalesce(p.created_date, l.last_modified_date) as attempted_at
                  from (
                    select e.model_spec_id, e.revision, e.checksum, e.implementation_revision, e.implementation_checksum,
                           case when e.reviewed_table is not null then coalesce(e.reviewed_table->>'mode', 'REUSE') end as review_mode,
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
                  left join modeling_materialization_dispatch dispatch
                    on dispatch.tenant_id = p.tenant_id
                   and dispatch.id = p.pipeline_run_group_id
                   and dispatch.candidate_id = p.release_candidate_id
                   and dispatch.candidate_version = p.release_candidate_version
                   and dispatch.scoped_bundle_checksum = p.scoped_bundle_checksum
                  left join lateral (
                       select o.* from modeling_physical_relation_observation o
                        where o.tenant_id = l.tenant_id and o.pipeline_run_id = p.id
                        order by o.observation_attempt desc, o.created_date desc, o.id desc limit 1
                  ) o on true
                  left join lateral (
                       select coalesce(
                           dispatch.id is not null
                           and l.candidate_status not in (
                               'DRAFT', 'BUILDING', 'BUILD_FAILED', 'STALE', 'CANCELLED', 'REJECTED', 'ROLLED_BACK'
                           )
                           and (
                               (p.status in ('BUILT', 'PUBLISHED') and dispatch.status = 'COMPLETED')
                               or (
                                   l.origin = 'STRUCTURE_BUILD'
                                   and l.candidate_status = 'STRUCTURE_FAILED'
                                   and p.status = 'DBT_SUCCEEDED'
                                   and dispatch.status = 'FAILED'
                               )
                           ),
                           false) as dispatch_valid
                  ) dispatch_check on true
                  left join lateral (
                       select coalesce(
                           dispatch_check.dispatch_valid and o.verified and o.relation_exists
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
                   case when verified and review_mode = 'RECREATE' then '本次结构构建已重建为空表，数据计算需另行运行'
                        when verified and review_mode = 'REUSE' then '已核验并复用现有表，原有数据已保留'
                        when verified then null
                        when run_status = 'SKIPPED_DEPENDENCY_FAILED' then '上游失败，本模型未执行'
                        when run_status in ('FAILED', 'FAILED_STALE') then nullif(run_message, '')
                        when missing_dispatch and run_status in ('DBT_SUCCEEDED', 'BUILT', 'PUBLISHED')
                            then '构建批次记录缺失或与本次执行不匹配，请点击「创建表结构」重新核验目标表'
                        when error_code is not null then '结构核验未通过：' || error_code
                        when invalid_dispatch and run_status in ('DBT_SUCCEEDED', 'BUILT', 'PUBLISHED')
                            then '构建批次状态未完成或已失效，请点击「创建表结构」重新核验目标表'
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
