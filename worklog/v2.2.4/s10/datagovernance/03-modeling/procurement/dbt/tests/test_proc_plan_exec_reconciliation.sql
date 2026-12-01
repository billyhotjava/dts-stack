-- 采购计划执行分层对账测试：校验 DWD 有效计划总额/项数与 ADS 汇总严格一致，且分子不超过分母。
with dwd_agg as (
    select
        plan_year,
        resp_dept_code,
        count(*) filter (where is_effective_plan) as total_plan_count,
        count(*) filter (where is_effective_plan and is_completed) as completed_plan_count,
        coalesce(sum(planned_amount_wan) filter (where is_effective_plan), 0) as planned_amount_wan,
        coalesce(sum(executed_amount_wan) filter (where is_effective_plan), 0) as executed_amount_wan
    from {{ ref('dwd_proc_plan_exec_detail') }}
    group by plan_year, resp_dept_code
),
ads_agg as (
    select
        plan_year,
        resp_dept_code,
        sum(total_plan_count) as total_plan_count,
        sum(completed_plan_count) as completed_plan_count,
        sum(on_time_completed_count) as on_time_completed_count,
        sum(due_plan_count) as due_plan_count,
        sum(planned_amount_wan) as planned_amount_wan,
        sum(executed_amount_wan) as executed_amount_wan
    from {{ ref('ads_proc_plan_exec_kpi') }}
    group by plan_year, resp_dept_code
)
select
    coalesce(d.plan_year, a.plan_year) as plan_year,
    coalesce(d.resp_dept_code, a.resp_dept_code) as resp_dept_code
from dwd_agg d
full outer join ads_agg a
    on d.plan_year = a.plan_year
   and d.resp_dept_code = a.resp_dept_code
where coalesce(d.total_plan_count, -1) <> coalesce(a.total_plan_count, -1)
   or coalesce(d.completed_plan_count, -1) <> coalesce(a.completed_plan_count, -1)
   or abs(coalesce(d.planned_amount_wan, 0) - coalesce(a.planned_amount_wan, 0)) > 0.0001
   or abs(coalesce(d.executed_amount_wan, 0) - coalesce(a.executed_amount_wan, 0)) > 0.0001
   or coalesce(a.completed_plan_count, 0) > coalesce(a.total_plan_count, 0)
   or coalesce(a.on_time_completed_count, 0) > coalesce(a.due_plan_count, 0)
