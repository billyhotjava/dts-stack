-- 采购计划执行按部门汇总层（DWS）：按计划年度、类别及责任部门 resp_dept_code 聚合。
-- 完整保留金额与项数分子分母列，支持多部门权限交集下的精确重算。
select
    d.plan_year,
    d.plan_category_code,
    d.plan_category_label,
    d.resp_dept_code,
    d.resp_dept_name,
    count(*) filter (where d.is_effective_plan)::bigint as total_plan_count,
    count(*) filter (where d.is_effective_plan and d.is_completed)::bigint as completed_plan_count,
    count(*) filter (where d.is_effective_plan and d.is_due)::bigint as due_plan_count,
    count(*) filter (where d.is_effective_plan and d.is_on_time_completed)::bigint as on_time_completed_count,
    count(*) filter (where d.is_effective_plan and d.is_overdue)::bigint as overdue_plan_count,
    count(*) filter (where d.is_effective_plan and d.is_major_project)::bigint as major_project_plan_count,
    coalesce(sum(d.planned_amount_wan) filter (where d.is_effective_plan), 0::numeric(18, 4)) as planned_amount_wan,
    coalesce(sum(d.executed_amount_wan) filter (where d.is_effective_plan), 0::numeric(18, 4)) as executed_amount_wan,
    coalesce(sum(d.remaining_amount_wan) filter (where d.is_effective_plan), 0::numeric(18, 4)) as remaining_amount_wan,
    case
        when coalesce(sum(d.planned_amount_wan) filter (where d.is_effective_plan), 0) = 0 then 0::numeric(6, 2)
        else round(
            coalesce(sum(d.executed_amount_wan) filter (where d.is_effective_plan), 0)
            / sum(d.planned_amount_wan) filter (where d.is_effective_plan) * 100,
            2
        )::numeric(6, 2)
    end as amount_exec_rate_pct,
    case
        when count(*) filter (where d.is_effective_plan) = 0 then 0::numeric(6, 2)
        else round(
            (count(*) filter (where d.is_effective_plan and d.is_completed))::numeric
            / count(*) filter (where d.is_effective_plan) * 100,
            2
        )::numeric(6, 2)
    end as count_completion_rate_pct,
    case
        when count(*) filter (where d.is_effective_plan and d.is_due) = 0 then 0::numeric(6, 2)
        else round(
            (count(*) filter (where d.is_effective_plan and d.is_on_time_completed))::numeric
            / count(*) filter (where d.is_effective_plan and d.is_due) * 100,
            2
        )::numeric(6, 2)
    end as on_time_completion_rate_pct,
    cast(now() at time zone 'Asia/Shanghai' as timestamp) as etl_time
from {{ ref('dwd_proc_plan_exec_detail') }} d
group by
    d.plan_year,
    d.plan_category_code,
    d.plan_category_label,
    d.resp_dept_code,
    d.resp_dept_name
