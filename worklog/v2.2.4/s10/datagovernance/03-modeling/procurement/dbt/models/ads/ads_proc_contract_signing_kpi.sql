-- 采购合同签订进度 KPI 应用层（ADS）：保留 resp_dept_code 与全部合同份数及金额分子分母列，
-- 供合同签订进度驾驶舱在多部门权限 IN ({{deptCodes}}) 下实时精确重算签订率、按期签率与付款进度率。
select
    s.contract_year,
    s.contract_type_code,
    s.contract_type_label,
    s.resp_dept_code,
    s.resp_dept_name,
    s.total_contract_count,
    s.signed_contract_count,
    s.unsigned_contract_count,
    s.on_time_signed_count,
    s.overdue_unsigned_count,
    s.estimated_amount_wan,
    s.signed_amount_wan,
    s.paid_amount_wan,
    s.signing_completion_rate_pct,
    s.on_time_signing_rate_pct,
    s.payment_progress_rate_pct,
    dense_rank() over (
        partition by s.contract_year, s.contract_type_code
        order by s.signing_completion_rate_pct desc, s.signed_amount_wan desc
    ) as dept_signing_rank,
    s.etl_time
from {{ ref('dws_proc_contract_progress_by_dept') }} s
