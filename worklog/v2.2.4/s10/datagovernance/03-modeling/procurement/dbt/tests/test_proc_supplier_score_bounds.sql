-- 供应商履约评价边界与分子分母一致性测试：
-- 校验综合评分/服务评分严格在 [0, 100]，按期订单数 <= 应交货总数，合格批次数 <= 送检总批次数，且 ADS 与 DWD 对账一致。
with dwd_violations as (
    select
        eval_key as record_id,
        'DWD_SCORE_OR_NUMERATOR_OUT_OF_BOUNDS' as violation_type
    from {{ ref('dwd_proc_supplier_fulfillment_detail') }}
    where composite_score < 0
       or composite_score > 100
       or service_score < 0
       or service_score > 100
       or on_time_delivery_orders < 0
       or on_time_delivery_orders > total_delivery_orders
       or quality_pass_batches < 0
       or quality_pass_batches > total_inspected_batches
),
reconcile_violations as (
    select
        coalesce(d.resp_dept_code, a.resp_dept_code) as record_id,
        'ADS_DWD_SUPPLIER_RECONCILE_MISMATCH' as violation_type
    from (
        select
            eval_year,
            resp_dept_code,
            count(*) as evaluated_supplier_count,
            sum(on_time_delivery_orders) as on_time_delivery_orders,
            sum(total_delivery_orders) as total_delivery_orders,
            sum(quality_pass_batches) as quality_pass_batches,
            sum(total_inspected_batches) as total_inspected_batches,
            sum(composite_score) as composite_score_sum
        from {{ ref('dwd_proc_supplier_fulfillment_detail') }}
        group by eval_year, resp_dept_code
    ) d
    full outer join (
        select
            eval_year,
            resp_dept_code,
            sum(evaluated_supplier_count) as evaluated_supplier_count,
            sum(on_time_delivery_orders) as on_time_delivery_orders,
            sum(total_delivery_orders) as total_delivery_orders,
            sum(quality_pass_batches) as quality_pass_batches,
            sum(total_inspected_batches) as total_inspected_batches,
            sum(composite_score_sum) as composite_score_sum
        from {{ ref('ads_proc_supplier_perf_kpi') }}
        group by eval_year, resp_dept_code
    ) a
        on d.eval_year = a.eval_year
       and d.resp_dept_code = a.resp_dept_code
    where coalesce(d.evaluated_supplier_count, -1) <> coalesce(a.evaluated_supplier_count, -1)
       or coalesce(d.on_time_delivery_orders, -1) <> coalesce(a.on_time_delivery_orders, -1)
       or coalesce(d.total_delivery_orders, -1) <> coalesce(a.total_delivery_orders, -1)
       or coalesce(d.quality_pass_batches, -1) <> coalesce(a.quality_pass_batches, -1)
       or coalesce(d.total_inspected_batches, -1) <> coalesce(a.total_inspected_batches, -1)
       or abs(coalesce(d.composite_score_sum, 0) - coalesce(a.composite_score_sum, 0)) > 0.01
)
select * from dwd_violations
union all
select * from reconcile_violations
