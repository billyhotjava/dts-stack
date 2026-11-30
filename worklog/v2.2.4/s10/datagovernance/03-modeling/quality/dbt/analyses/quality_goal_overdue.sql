-- 可选参数由调用者提供。指定同年度、同一期间、共同截止日的检查范围。
-- 若各任务截止日不同，按责任项和期间关联已批准日历后逐条判断。
-- as_of_date 应为当前状态快照的业务观察日；早期历史比较须选择当时的快照。
-- 默认无参数时列出各期的待判定记录，不伪造日期，不把未检查直接计作逾期。
with parameters as (
  select nullif('{{ var("report_year", "") | string | replace("'", "''") }}','')::integer as report_year,
         nullif('{{ var("period_code", "") | replace("'", "''") }}','') as period_code,
         nullif('{{ var("due_date", "") | string | replace("'", "''") }}','')::date as due_date,
         nullif('{{ var("as_of_date", "") | string | replace("'", "''") }}','')::date as as_of_date
)
select e.*, p.due_date, p.as_of_date,
       case when p.due_date is null or p.as_of_date is null or p.report_year is null or p.period_code is null
              then '待判定'
            when p.as_of_date > p.due_date then '逾期未检查' else '未到期' end as deadline_status
from {{ ref('biz_ads_quality_goal_exception') }} e
cross join parameters p
where e.status_code in ('UNCHECKED','PENDING')
  and (p.report_year is null or e.report_year = p.report_year)
  and (p.period_code is null or e.period_code = p.period_code)
