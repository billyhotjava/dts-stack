{{ config(materialized='view', tags=['equipment-v1', 'stg', 'eqp'],
  meta={'dts': {'layer': 'STG', 'technicalOnly': True}}) }}
-- Historical device identities locate each ledger row in its project/department.
-- Deduplicate lookup keys before parent joins; old full batches remain only in ODS.
with cleaned as (
  select o.id as source_row_id, o._dts_import_time as imported_at,
    {{ nullif_placeholder("o.device_no") }} as task_no,
    {{ nullif_placeholder("o.parent_device_no") }} as parent_task_no,
    {{ nullif_placeholder("o.resp_unit") }} as resp_unit
  from {{ ref('ods_eqp_project_info') }} o
),
ranked as (
  select *, row_number() over (
    partition by task_no order by imported_at desc nulls last, source_row_id desc
  ) as identity_rank
  from cleaned where task_no is not null
),
tasks as (
  select * from ranked where identity_rank = 1
)
select t.task_no, t.resp_unit,
  coalesce(p5.task_no, p4.task_no, p3.task_no, p2.task_no, p1.task_no, t.task_no) as project_scope
from tasks t
left join tasks p1 on p1.task_no = t.parent_task_no
left join tasks p2 on p2.task_no = p1.parent_task_no
left join tasks p3 on p3.task_no = p2.parent_task_no
left join tasks p4 on p4.task_no = p3.parent_task_no
left join tasks p5 on p5.task_no = p4.parent_task_no
