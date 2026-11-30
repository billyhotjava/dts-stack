{{ config(materialized='view', tags=['DWD','quality','domain:QUALITY']) }}
with expanded as (
  select g.ods_id, g.report_year, g.goal_standard_key, g.goal_name_raw, g.goal_name, g.goal_level, g.department_name, g.goal_content,
         g.frequency_raw, g.frequency_code, g.source_file, g.source_sheet, g.source_row,
         g.batch_id, g.execution_id, g.imported_at, p.period_code,
         case p.period_code when 'Q1' then g.q1_status when 'Q2' then g.q2_status
           when 'Q3' then g.q3_status when 'Q4' then g.q4_status when 'FY' then g.fy_status
         end as raw_status,
         -- 频次仅用于识别缺填项。半年按样例假定 Q2/Q4，年度考核列 FY。
         case g.frequency_code
           when 'QTR' then p.period_code <> 'FY'
           when 'HALF' then p.period_code in ('Q2','Q4')
           when 'YEAR' then p.period_code = 'FY'
         end as expected_by_frequency
  from {{ ref('stg_quality__goal') }} g
  cross join (values ('Q1'),('Q2'),('Q3'),('Q4'),('FY')) p(period_code)
), normalized as (
  select e.*, trim(replace(raw_status, '　', ' ')) as entered_status from expanded e
), classified as (
  select e.*,
    case entered_status
      when '已完成' then 'DONE'
      when '未完成' then 'FAILED'
      when '未检查' then 'UNCHECKED'
      when '待检查' then 'PENDING'
      else case when upper(entered_status) = 'NAN' and expected_by_frequency is false
                then 'NOT_APPLICABLE' else 'REVIEW' end
    end as status_code
  from normalized e
)
select c.*,
       status_code in ('DONE','FAILED','UNCHECKED','PENDING') as is_applicable,
       status_code in ('DONE','FAILED') as is_checked,
       status_code = 'DONE' as is_completed
from classified c
