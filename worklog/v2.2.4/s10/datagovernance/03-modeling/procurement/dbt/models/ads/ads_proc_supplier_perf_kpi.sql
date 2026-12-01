-- 供应商履约评价 KPI 应用层（ADS）：保留 resp_dept_code 与全部交货/质检/评分分子分母列，
-- 供供应商履约评价驾驶舱在多部门权限 IN ({{deptCodes}}) 下实时精确重算各项履约指标。
select
    s.eval_year,
    s.eval_period,
    s.supplier_category,
    s.resp_dept_code,
    s.resp_dept_name,
    s.evaluated_supplier_count,
    s.ab_grade_supplier_count,
    s.grade_a_count,
    s.grade_b_count,
    s.grade_c_count,
    s.grade_d_count,
    s.blacklist_count,
    s.risk_warn_supplier_count,
    s.total_delivery_orders,
    s.on_time_delivery_orders,
    s.total_inspected_batches,
    s.quality_pass_batches,
    s.quality_incident_count,
    s.composite_score_sum,
    s.contract_amount_wan,
    s.ab_grade_rate_pct,
    s.on_time_delivery_rate_pct,
    s.quality_pass_rate_pct,
    s.avg_composite_score,
    s.etl_time
from {{ ref('dws_proc_supplier_eval_summary') }} s
