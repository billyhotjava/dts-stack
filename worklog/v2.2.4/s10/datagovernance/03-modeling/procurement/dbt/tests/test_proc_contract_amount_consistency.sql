-- 采购合同签订金额与份数一致性测试：
-- 校验非负金额、已签份数 <= 总份数、按期签份数 <= 已签份数，且 ADS 与 DWD 汇总严格对账。
with dwd_violations as (
    select
        contract_key as record_id,
        'DWD_CONTRACT_AMOUNT_INVALID' as violation_type
    from {{ ref('dwd_proc_contract_signing_detail') }}
    where estimated_amount_wan < 0
       or signed_amount_wan < 0
       or paid_amount_wan < 0
       or (not is_signed and signed_amount_wan > 0)
),
reconcile_violations as (
    select
        coalesce(d.resp_dept_code, a.resp_dept_code) as record_id,
        'ADS_DWD_CONTRACT_RECONCILE_MISMATCH' as violation_type
    from (
        select
            contract_year,
            resp_dept_code,
            count(*) filter (where is_effective_contract) as total_contract_count,
            count(*) filter (where is_effective_contract and is_signed) as signed_contract_count,
            coalesce(sum(signed_amount_wan) filter (where is_effective_contract), 0) as signed_amount_wan,
            coalesce(sum(paid_amount_wan) filter (where is_effective_contract), 0) as paid_amount_wan
        from {{ ref('dwd_proc_contract_signing_detail') }}
        group by contract_year, resp_dept_code
    ) d
    full outer join (
        select
            contract_year,
            resp_dept_code,
            sum(total_contract_count) as total_contract_count,
            sum(signed_contract_count) as signed_contract_count,
            sum(on_time_signed_count) as on_time_signed_count,
            sum(signed_amount_wan) as signed_amount_wan,
            sum(paid_amount_wan) as paid_amount_wan
        from {{ ref('ads_proc_contract_signing_kpi') }}
        group by contract_year, resp_dept_code
    ) a
        on d.contract_year = a.contract_year
       and d.resp_dept_code = a.resp_dept_code
    where coalesce(d.total_contract_count, -1) <> coalesce(a.total_contract_count, -1)
       or coalesce(d.signed_contract_count, -1) <> coalesce(a.signed_contract_count, -1)
       or abs(coalesce(d.signed_amount_wan, 0) - coalesce(a.signed_amount_wan, 0)) > 0.0001
       or abs(coalesce(d.paid_amount_wan, 0) - coalesce(a.paid_amount_wan, 0)) > 0.0001
       or coalesce(a.signed_contract_count, 0) > coalesce(a.total_contract_count, 0)
       or coalesce(a.on_time_signed_count, 0) > coalesce(a.signed_contract_count, 0)
)
select * from dwd_violations
union all
select * from reconcile_violations
