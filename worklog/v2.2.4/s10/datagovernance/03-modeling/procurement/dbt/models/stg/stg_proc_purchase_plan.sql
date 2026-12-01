-- 全口径采购计划执行 STG 清洗层：按 _dts_batch_id / _dts_ingested_at 选取最新有效入湖批次，
-- 规范部门编码 resp_dept_code，清洗占位符并安全解析金额（万元）与日期字段。
with raw_source as (
    select
        o.*,
        coalesce(nullif(btrim(cast(o._dts_batch_id as text)), ''), cast(o._dts_ingested_at as text), '__legacy_unbatched__') as resolved_batch_id
    from {{ source('procurement_ods', 'ods_proc_purchase_plan') }} o
),
latest_batch as (
    select resolved_batch_id
    from raw_source
    group by resolved_batch_id
    order by max(_dts_ingested_at) desc nulls last, max(id) desc
    limit 1
)
select
    r.id::bigint as ods_id,
    {{ nullif_placeholder('r.plan_code') }} as plan_code,
    {{ nullif_placeholder('r.plan_name') }} as plan_name,
    case
        when {{ nullif_placeholder('r.plan_year') }} ~ '^\d{4}$'
            then cast({{ nullif_placeholder('r.plan_year') }} as integer)
        else extract(year from coalesce({{ parse_date_safe('r.planned_finish_date') }}, r._dts_ingested_at::date))::integer
    end as plan_year,
    upper(coalesce({{ nullif_placeholder('r.plan_quarter') }}, 'UNKNOWN')) as plan_quarter,
    {{ nullif_placeholder('r.plan_category') }} as plan_category_raw,
    {{ nullif_placeholder('r.procurement_method') }} as procurement_method,
    coalesce({{ nullif_placeholder('r.project_code') }}, 'UNASSIGNED_PROJECT') as project_code,
    upper(coalesce({{ nullif_placeholder('r.resp_dept_code') }}, 'UNASSIGNED')) as resp_dept_code,
    coalesce({{ nullif_placeholder('r.resp_dept_name') }}, '未分配部门') as resp_dept_name,
    {{ nullif_placeholder('r.resp_person') }} as resp_person,
    {{ parse_numeric_safe('r.planned_amount_wan', '万元') }} as planned_amount_wan,
    {{ parse_numeric_safe('r.executed_amount_wan', '万元') }} as executed_amount_wan,
    {{ nullif_placeholder('r.plan_status') }} as plan_status_raw,
    {{ parse_date_safe('r.planned_finish_date') }} as planned_finish_date,
    {{ parse_date_safe('r.actual_finish_date') }} as actual_finish_date,
    {{ nullif_placeholder('r.is_major_project') }} as is_major_project_raw,
    {{ nullif_placeholder('r.remark') }} as remark,
    cast(r._dts_task_id as text) as _dts_task_id,
    cast(r._dts_batch_id as text) as _dts_batch_id,
    r._dts_ingested_at as _dts_ingested_at,
    cast(r._dts_source_system as text) as source_system,
    cast(r._dts_source_file as text) as source_file
from raw_source r
inner join latest_batch lb
    on r.resolved_batch_id = lb.resolved_batch_id
