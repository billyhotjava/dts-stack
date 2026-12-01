-- 供应商履约评价 STG 清洗层：按 _dts_batch_id / _dts_ingested_at 选取最新有效入湖批次，
-- 保留交货与来料检验原始分子/分母数量、综合评分及规范部门编码 resp_dept_code。
with raw_source as (
    select
        o.*,
        coalesce(nullif(btrim(cast(o._dts_batch_id as text)), ''), cast(o._dts_ingested_at as text), '__legacy_unbatched__') as resolved_batch_id
    from {{ source('procurement_ods', 'ods_proc_supplier_perf') }} o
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
    {{ nullif_placeholder('r.eval_record_code') }} as eval_record_code,
    case
        when {{ nullif_placeholder('r.eval_year') }} ~ '^\d{4}$'
            then cast({{ nullif_placeholder('r.eval_year') }} as integer)
        else extract(year from coalesce(r._dts_ingested_at::date, current_date))::integer
    end as eval_year,
    coalesce({{ nullif_placeholder('r.eval_period') }}, 'UNKNOWN') as eval_period,
    {{ nullif_placeholder('r.supplier_code') }} as supplier_code,
    {{ nullif_placeholder('r.supplier_name') }} as supplier_name,
    coalesce({{ nullif_placeholder('r.supplier_category') }}, '其他') as supplier_category,
    upper(coalesce({{ nullif_placeholder('r.resp_dept_code') }}, 'UNASSIGNED')) as resp_dept_code,
    coalesce({{ nullif_placeholder('r.resp_dept_name') }}, '未分配部门') as resp_dept_name,
    coalesce(cast({{ parse_numeric_safe('r.total_delivery_orders') }} as integer), 0) as total_delivery_orders,
    coalesce(cast({{ parse_numeric_safe('r.on_time_delivery_orders') }} as integer), 0) as on_time_delivery_orders,
    coalesce(cast({{ parse_numeric_safe('r.total_inspected_batches') }} as integer), 0) as total_inspected_batches,
    coalesce(cast({{ parse_numeric_safe('r.quality_pass_batches') }} as integer), 0) as quality_pass_batches,
    coalesce(cast({{ parse_numeric_safe('r.quality_incident_count') }} as integer), 0) as quality_incident_count,
    {{ parse_numeric_safe('r.service_score') }} as service_score,
    {{ parse_numeric_safe('r.composite_score') }} as composite_score,
    {{ nullif_placeholder('r.supplier_grade') }} as supplier_grade_raw,
    {{ nullif_placeholder('r.risk_flag') }} as risk_flag_raw,
    coalesce({{ parse_numeric_safe('r.contract_amount_wan', '万元') }}, 0::numeric(18, 4)) as contract_amount_wan,
    {{ nullif_placeholder('r.eval_remark') }} as eval_remark,
    cast(r._dts_task_id as text) as _dts_task_id,
    cast(r._dts_batch_id as text) as _dts_batch_id,
    r._dts_ingested_at as _dts_ingested_at,
    cast(r._dts_source_system as text) as source_system,
    cast(r._dts_source_file as text) as source_file
from raw_source r
inner join latest_batch lb
    on r.resolved_batch_id = lb.resolved_batch_id
