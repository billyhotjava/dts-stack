-- 全口径采购计划执行 KPI 应用层（ADS）：保留 resp_dept_code 与全部金额/项数分子分母列，
-- 供领导驾驶舱在多部门权限 IN ({{deptCodes}}) 下实时精确重算各类执行率与按期完成率。
select
    s.plan_year,
    s.plan_category_code,
    s.plan_category_label,
    s.resp_dept_code,
    s.resp_dept_name,
    s.total_plan_count,
    s.completed_plan_count,
    s.due_plan_count,
    s.on_time_completed_count,
    s.overdue_plan_count,
    s.major_project_plan_count,
    s.planned_amount_wan,
    s.executed_amount_wan,
    s.remaining_amount_wan,
    s.amount_exec_rate_pct,
    s.count_completion_rate_pct,
    s.on_time_completion_rate_pct,
    dense_rank() over (
        partition by s.plan_year, s.plan_category_code
        order by s.amount_exec_rate_pct desc, s.executed_amount_wan desc
    ) as dept_exec_rank,
    s.etl_time
from {{ ref('dws_proc_plan_exec_by_dept') }} s
