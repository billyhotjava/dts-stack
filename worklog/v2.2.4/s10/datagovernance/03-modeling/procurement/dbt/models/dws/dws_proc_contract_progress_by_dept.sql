-- 采购合同签订进度按部门汇总层（DWS）：按合同年度、合同类型及责任部门 resp_dept_code 聚合。
-- 完整保留份数与金额分子分母列，支持多部门权限交集下的精确重算。
select
    d.contract_year,
    d.contract_type_code,
    d.contract_type_label,
    d.resp_dept_code,
    d.resp_dept_name,
    count(*) filter (where d.is_effective_contract)::bigint as total_contract_count,
    count(*) filter (where d.is_effective_contract and d.is_signed)::bigint as signed_contract_count,
    count(*) filter (where d.is_effective_contract and not d.is_signed)::bigint as unsigned_contract_count,
    count(*) filter (where d.is_effective_contract and d.is_on_time_signed)::bigint as on_time_signed_count,
    count(*) filter (where d.is_effective_contract and d.is_overdue_unsigned)::bigint as overdue_unsigned_count,
    coalesce(sum(d.estimated_amount_wan) filter (where d.is_effective_contract), 0::numeric(18, 4)) as estimated_amount_wan,
    coalesce(sum(d.signed_amount_wan) filter (where d.is_effective_contract), 0::numeric(18, 4)) as signed_amount_wan,
    coalesce(sum(d.paid_amount_wan) filter (where d.is_effective_contract), 0::numeric(18, 4)) as paid_amount_wan,
    case
        when count(*) filter (where d.is_effective_contract) = 0 then 0::numeric(6, 2)
        else round(
            (count(*) filter (where d.is_effective_contract and d.is_signed))::numeric
            / count(*) filter (where d.is_effective_contract) * 100,
            2
        )::numeric(6, 2)
    end as signing_completion_rate_pct,
    case
        when count(*) filter (where d.is_effective_contract and d.is_signed) = 0 then 0::numeric(6, 2)
        else round(
            (count(*) filter (where d.is_effective_contract and d.is_on_time_signed))::numeric
            / count(*) filter (where d.is_effective_contract and d.is_signed) * 100,
            2
        )::numeric(6, 2)
    end as on_time_signing_rate_pct,
    case
        when coalesce(sum(d.signed_amount_wan) filter (where d.is_effective_contract), 0) = 0 then 0::numeric(6, 2)
        else round(
            coalesce(sum(d.paid_amount_wan) filter (where d.is_effective_contract), 0)
            / sum(d.signed_amount_wan) filter (where d.is_effective_contract) * 100,
            2
        )::numeric(6, 2)
    end as payment_progress_rate_pct,
    cast(now() at time zone 'Asia/Shanghai' as timestamp) as etl_time
from {{ ref('dwd_proc_contract_signing_detail') }} d
group by
    d.contract_year,
    d.contract_type_code,
    d.contract_type_label,
    d.resp_dept_code,
    d.resp_dept_name
