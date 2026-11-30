{{ config(materialized='view', tags=['STG','quality','domain:QUALITY']) }}
-- 每批为指定年度跨部门全量台账，导入成功后原子可见。宏按年度取最近非空执行批次。
with snapshot as (
  {{ dts_latest_snapshot(ref('ods_quality_goal'), ['report_year']) }}
), cleaned as (
select
  id as ods_id,
  case when trim(report_year) ~ '^[0-9]{4}$' then trim(report_year)::integer end as report_year,
  goal_name as goal_name_raw,
  {{ nullif_placeholder('goal_name') }} as goal_name,
  {{ nullif_placeholder('goal_content') }} as goal_content,
  {{ nullif_placeholder('department_name') }} as department_name,
  {{ nullif_placeholder('goal_level') }} as goal_level,
  {{ nullif_placeholder('frequency_raw') }} as frequency_raw,
  case trim(frequency_raw)
    when '季度' then 'QTR' when '1季度/次' then 'QTR'
    when '半年' then 'HALF' when '2次/年' then 'HALF'
    when '年度' then 'YEAR' else 'UNKNOWN'
  end as frequency_code,
  q1_status, q2_status, q3_status, q4_status, fy_status,
  _dts_source_file as source_file, _dts_source_sheet as source_sheet,
  _dts_row_number as source_row, _dts_batch_id as batch_id,
  _dts_execution_id as execution_id, _dts_import_time as imported_at
from snapshot
)
select c.*,
       md5(report_year::text || '/' || length(goal_level)::text || ':' || goal_level || goal_name) as goal_standard_key
from cleaned c
