-- 采购域跨批次多部门保留校验测试（GAP-01/05/06/28/29）：
-- 1) 校验确定性跨批次回归样例：部门 A（批次 1，金额 100，含同主键旧快照 50）+ 部门 B（批次 2，金额 200）按业务主键窗口去重后合计严格等于 300 且两部门均保留；
-- 2) 校验真实 ODS -> STG 转换不会因新批次入湖而丢弃早期批次的其他业务主键记录。
with synthetic_ods as (
    select
        1::bigint as id,
        'PP-DEPT-A-001'::text as plan_code,
        'DEPT_A'::text as resp_dept_code,
        50.00::numeric(18, 2) as planned_amount_wan,
        'BATCH-000'::text as _dts_batch_id,
        timestamp '2026-12-01 08:00:00' as _dts_ingested_at
    union all
    select
        2::bigint as id,
        'PP-DEPT-A-001'::text as plan_code,
        'DEPT_A'::text as resp_dept_code,
        100.00::numeric(18, 2) as planned_amount_wan,
        'BATCH-001'::text as _dts_batch_id,
        timestamp '2026-12-01 09:00:00' as _dts_ingested_at
    union all
    select
        3::bigint as id,
        'PP-DEPT-B-001'::text as plan_code,
        'DEPT_B'::text as resp_dept_code,
        200.00::numeric(18, 2) as planned_amount_wan,
        'BATCH-002'::text as _dts_batch_id,
        timestamp '2026-12-01 10:00:00' as _dts_ingested_at
),
synthetic_dedup as (
    select
        plan_code,
        resp_dept_code,
        planned_amount_wan
    from (
        select
            o.*,
            row_number() over (
                partition by o.plan_code
                order by o._dts_ingested_at desc nulls last, o._dts_batch_id desc nulls last, o.id desc
            ) as _rn
        from synthetic_ods o
    ) ranked
    where _rn = 1
),
synthetic_check as (
    select
        'SYNTHETIC_CROSS_BATCH_TOTAL_MISMATCH'::text as violation_type,
        'expected=300.00,actual=' || coalesce(sum(planned_amount_wan)::text, 'null')
            || ',depts=' || count(distinct resp_dept_code)::text as detail
    from synthetic_dedup
    having abs(coalesce(sum(planned_amount_wan), 0) - 300.00) > 0.0001
        or count(*) <> 2
        or count(distinct resp_dept_code) <> 2
),
ods_plan_keys as (
    select distinct coalesce({{ nullif_placeholder('plan_code') }}, '__ods_' || id::text) as biz_key
    from {{ source('procurement_ods', 'ods_proc_purchase_plan') }}
),
stg_plan_keys as (
    select coalesce(plan_code, '__ods_' || ods_id::text) as biz_key, count(*) as row_cnt
    from {{ ref('stg_proc_purchase_plan') }}
    group by 1
),
plan_retention_violations as (
    select
        'STG_PURCHASE_PLAN_CROSS_BATCH_KEY_DROPPED_OR_DUP'::text as violation_type,
        coalesce(o.biz_key, s.biz_key) as detail
    from ods_plan_keys o
    full outer join stg_plan_keys s
        on o.biz_key = s.biz_key
    where o.biz_key is null
       or s.biz_key is null
       or s.row_cnt <> 1
),
ods_supplier_keys as (
    select distinct coalesce(
        {{ nullif_placeholder('eval_record_code') }},
        case
            when {{ nullif_placeholder('supplier_code') }} is not null
                then concat_ws(
                    '|',
                    {{ nullif_placeholder('supplier_code') }},
                    case
                        when {{ nullif_placeholder('eval_year') }} ~ '^\d{4}$'
                            then {{ nullif_placeholder('eval_year') }}
                        else extract(year from coalesce(_dts_ingested_at::date, current_date))::integer::text
                    end,
                    coalesce({{ nullif_placeholder('eval_period') }}, 'UNKNOWN'),
                    upper(coalesce({{ nullif_placeholder('resp_dept_code') }}, 'UNASSIGNED'))
                )
            else '__ods_' || id::text
        end
    ) as biz_key
    from {{ source('procurement_ods', 'ods_proc_supplier_perf') }}
),
stg_supplier_keys as (
    select coalesce(
        eval_record_code,
        case
            when supplier_code is not null
                then concat_ws('|', supplier_code, coalesce(eval_year::text, ''), coalesce(eval_period, 'UNKNOWN'), resp_dept_code)
            else '__ods_' || ods_id::text
        end
    ) as biz_key, count(*) as row_cnt
    from {{ ref('stg_proc_supplier_perf') }}
    group by 1
),
supplier_retention_violations as (
    select
        'STG_SUPPLIER_PERF_CROSS_BATCH_KEY_DROPPED_OR_DUP'::text as violation_type,
        coalesce(o.biz_key, s.biz_key) as detail
    from ods_supplier_keys o
    full outer join stg_supplier_keys s
        on o.biz_key = s.biz_key
    where o.biz_key is null
       or s.biz_key is null
       or s.row_cnt <> 1
),
ods_contract_keys as (
    select distinct coalesce(
        {{ nullif_placeholder('contract_req_code') }},
        {{ nullif_placeholder('contract_no') }},
        '__ods_' || id::text
    ) as biz_key
    from {{ source('procurement_ods', 'ods_proc_contract_progress') }}
),
stg_contract_keys as (
    select coalesce(contract_req_code, contract_no, '__ods_' || ods_id::text) as biz_key, count(*) as row_cnt
    from {{ ref('stg_proc_contract_progress') }}
    group by 1
),
contract_retention_violations as (
    select
        'STG_CONTRACT_PROGRESS_CROSS_BATCH_KEY_DROPPED_OR_DUP'::text as violation_type,
        coalesce(o.biz_key, s.biz_key) as detail
    from ods_contract_keys o
    full outer join stg_contract_keys s
        on o.biz_key = s.biz_key
    where o.biz_key is null
       or s.biz_key is null
       or s.row_cnt <> 1
)
select * from synthetic_check
union all
select * from plan_retention_violations
union all
select * from supplier_retention_violations
union all
select * from contract_retention_violations
