-- 供应商履约评价 STG 清洗层：按业务主键（优先 eval_record_code，缺省 supplier_code + eval_year + eval_period + resp_dept_code）
-- 窗口函数去重保留最新记录（保留多部门/多来源跨批次数据），保留交货与来料检验原始分子/分母数量、综合评分及规范部门编码 resp_dept_code。
with ranked_source as (
    select
        o.*,
        row_number() over (
            partition by coalesce(
                {{ nullif_placeholder('o.eval_record_code') }},
                case
                    when {{ nullif_placeholder('o.supplier_code') }} is not null
                        then concat_ws(
                            '|',
                            {{ nullif_placeholder('o.supplier_code') }},
                            case
                                when {{ nullif_placeholder('o.eval_year') }} ~ '^\d{4}$'
                                    then {{ nullif_placeholder('o.eval_year') }}
                                else extract(year from coalesce(o._dts_ingested_at::date, current_date))::integer::text
                            end,
                            coalesce({{ nullif_placeholder('o.eval_period') }}, 'UNKNOWN'),
                            upper(coalesce({{ nullif_placeholder('o.resp_dept_code') }}, 'UNASSIGNED'))
                        )
                    else '__ods_' || o.id::text
                end
            )
            order by o._dts_ingested_at desc nulls last, cast(o._dts_batch_id as text) desc nulls last, o.id desc
        ) as _rn
    from {{ source('procurement_ods', 'ods_proc_supplier_perf') }} o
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
from ranked_source r
where r._rn = 1
