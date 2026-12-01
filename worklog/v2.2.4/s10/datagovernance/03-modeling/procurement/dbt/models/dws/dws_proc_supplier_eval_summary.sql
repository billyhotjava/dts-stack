-- 供应商履约评价按部门汇总层（DWS）：按评价年度、评价周期及归口部门 resp_dept_code 聚合。
-- 完整保留交货订单、来料批次及评分分子分母列，支持多部门组合筛选精确重算。
select
    d.eval_year,
    d.eval_period,
    d.supplier_category,
    d.resp_dept_code,
    d.resp_dept_name,
    count(*)::bigint as evaluated_supplier_count,
    count(*) filter (where d.is_ab_grade)::bigint as ab_grade_supplier_count,
    count(*) filter (where d.supplier_grade_code = 'SG-A')::bigint as grade_a_count,
    count(*) filter (where d.supplier_grade_code = 'SG-B')::bigint as grade_b_count,
    count(*) filter (where d.supplier_grade_code = 'SG-C')::bigint as grade_c_count,
    count(*) filter (where d.supplier_grade_code = 'SG-D')::bigint as grade_d_count,
    count(*) filter (where d.supplier_grade_code = 'SG-BLACKLIST')::bigint as blacklist_count,
    count(*) filter (where d.is_risk_warn)::bigint as risk_warn_supplier_count,
    coalesce(sum(d.total_delivery_orders), 0)::bigint as total_delivery_orders,
    coalesce(sum(d.on_time_delivery_orders), 0)::bigint as on_time_delivery_orders,
    coalesce(sum(d.total_inspected_batches), 0)::bigint as total_inspected_batches,
    coalesce(sum(d.quality_pass_batches), 0)::bigint as quality_pass_batches,
    coalesce(sum(d.quality_incident_count), 0)::bigint as quality_incident_count,
    coalesce(sum(d.composite_score), 0::numeric(18, 2)) as composite_score_sum,
    coalesce(sum(d.contract_amount_wan), 0::numeric(18, 4)) as contract_amount_wan,
    case
        when count(*) = 0 then 0::numeric(6, 2)
        else round((count(*) filter (where d.is_ab_grade))::numeric / count(*) * 100, 2)::numeric(6, 2)
    end as ab_grade_rate_pct,
    case
        when coalesce(sum(d.total_delivery_orders), 0) = 0 then 0::numeric(6, 2)
        else round(sum(d.on_time_delivery_orders)::numeric / sum(d.total_delivery_orders) * 100, 2)::numeric(6, 2)
    end as on_time_delivery_rate_pct,
    case
        when coalesce(sum(d.total_inspected_batches), 0) = 0 then 0::numeric(6, 2)
        else round(sum(d.quality_pass_batches)::numeric / sum(d.total_inspected_batches) * 100, 2)::numeric(6, 2)
    end as quality_pass_rate_pct,
    case
        when count(*) = 0 then 0::numeric(5, 2)
        else round(sum(d.composite_score) / count(*), 2)::numeric(5, 2)
    end as avg_composite_score,
    cast(now() at time zone 'Asia/Shanghai' as timestamp) as etl_time
from {{ ref('dwd_proc_supplier_fulfillment_detail') }} d
group by
    d.eval_year,
    d.eval_period,
    d.supplier_category,
    d.resp_dept_code,
    d.resp_dept_name
