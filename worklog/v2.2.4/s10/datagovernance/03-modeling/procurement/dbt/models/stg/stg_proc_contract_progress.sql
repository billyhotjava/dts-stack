-- 采购合同签订进度 STG 清洗层：按业务主键（优先 contract_req_code，缺省 contract_no）窗口函数去重保留最新记录（保留多部门/多来源跨批次数据），
-- 规范部门编码 resp_dept_code，安全解析预计/签订/已付金额及目标/实际签订日期。
with ranked_source as (
    select
        o.*,
        row_number() over (
            partition by coalesce(
                {{ nullif_placeholder('o.contract_req_code') }},
                {{ nullif_placeholder('o.contract_no') }},
                '__ods_' || o.id::text
            )
            order by o._dts_ingested_at desc nulls last, cast(o._dts_batch_id as text) desc nulls last, o.id desc
        ) as _rn
    from {{ source('procurement_ods', 'ods_proc_contract_progress') }} o
)
select
    r.id::bigint as ods_id,
    {{ nullif_placeholder('r.contract_req_code') }} as contract_req_code,
    {{ nullif_placeholder('r.contract_no') }} as contract_no,
    {{ nullif_placeholder('r.contract_name') }} as contract_name,
    {{ nullif_placeholder('r.plan_code') }} as plan_code,
    coalesce({{ nullif_placeholder('r.project_code') }}, 'UNASSIGNED_PROJECT') as project_code,
    case
        when {{ nullif_placeholder('r.contract_year') }} ~ '^\d{4}$'
            then cast({{ nullif_placeholder('r.contract_year') }} as integer)
        else extract(year from coalesce({{ parse_date_safe('r.target_sign_date') }}, r._dts_ingested_at::date))::integer
    end as contract_year,
    {{ nullif_placeholder('r.contract_type') }} as contract_type_raw,
    {{ nullif_placeholder('r.signing_stage') }} as signing_stage_raw,
    {{ nullif_placeholder('r.supplier_code') }} as supplier_code,
    coalesce({{ nullif_placeholder('r.supplier_name') }}, '待定供应商') as supplier_name,
    upper(coalesce({{ nullif_placeholder('r.resp_dept_code') }}, 'UNASSIGNED')) as resp_dept_code,
    coalesce({{ nullif_placeholder('r.resp_dept_name') }}, '未分配部门') as resp_dept_name,
    {{ nullif_placeholder('r.resp_person') }} as resp_person,
    coalesce({{ parse_numeric_safe('r.estimated_amount_wan', '万元') }}, 0::numeric(18, 4)) as estimated_amount_wan,
    coalesce({{ parse_numeric_safe('r.signed_amount_wan', '万元') }}, 0::numeric(18, 4)) as signed_amount_wan,
    coalesce({{ parse_numeric_safe('r.paid_amount_wan', '万元') }}, 0::numeric(18, 4)) as paid_amount_wan,
    {{ parse_date_safe('r.submit_date') }} as submit_date,
    {{ parse_date_safe('r.target_sign_date') }} as target_sign_date,
    {{ parse_date_safe('r.actual_sign_date') }} as actual_sign_date,
    {{ nullif_placeholder('r.delay_reason') }} as delay_reason,
    cast(r._dts_task_id as text) as _dts_task_id,
    cast(r._dts_batch_id as text) as _dts_batch_id,
    r._dts_ingested_at as _dts_ingested_at,
    cast(r._dts_source_system as text) as source_system,
    cast(r._dts_source_file as text) as source_file
from ranked_source r
where r._rn = 1
