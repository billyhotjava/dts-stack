-- 供应商履约评价明细事实表（DWD）：每行一条供应商周期评价记录。
-- 遵循 dim-code-design 规范输出稳定 ASCII 标准码，保留 resp_dept_code 及交货/质量/评分分子分母列。
with normalized as (
    select
        s.*,
        upper(btrim(translate(
            regexp_replace(coalesce(s.supplier_grade_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as supplier_grade_norm,
        upper(btrim(translate(
            regexp_replace(coalesce(s.risk_flag_raw, ''), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
            '（）　', '() '
        ))) as risk_flag_norm,
        least(greatest(coalesce(s.composite_score, 0::numeric(18, 2)), 0::numeric(18, 2)), 100::numeric(18, 2))::numeric(5, 2) as bounded_composite_score,
        least(greatest(coalesce(s.service_score, 0::numeric(18, 2)), 0::numeric(18, 2)), 100::numeric(18, 2))::numeric(5, 2) as bounded_service_score
    from {{ ref('stg_proc_supplier_perf') }} s
),
mapped as (
    select
        n.*,
        case
            when n.supplier_grade_norm in ('SG-A', 'A', 'A级', '优秀') then 'SG-A'
            when n.supplier_grade_norm in ('SG-B', 'B', 'B级', '良好') then 'SG-B'
            when n.supplier_grade_norm in ('SG-C', 'C', 'C级', '合格', '一般') then 'SG-C'
            when n.supplier_grade_norm in ('SG-D', 'D', 'D级', '不合格', '整改') then 'SG-D'
            when n.supplier_grade_norm in ('SG-BLACKLIST', '黑名单', '禁用', '暂停合作', 'BLACKLIST') then 'SG-BLACKLIST'
            when n.bounded_composite_score >= 90 then 'SG-A'
            when n.bounded_composite_score >= 80 then 'SG-B'
            when n.bounded_composite_score >= 60 then 'SG-C'
            else 'SG-D'
        end as supplier_grade_code,
        case
            when n.risk_flag_norm in ('SR-SUSPEND', '暂停', '清退', '禁入', '暂停/清退', 'SUSPEND') then 'SR-SUSPEND'
            when n.risk_flag_norm in ('SR-WARN', '预警', '高风险', '中风险', 'WARN', 'HIGH') then 'SR-WARN'
            when n.risk_flag_norm in ('SR-WATCH', '关注', '低风险', 'WATCH') then 'SR-WATCH'
            when n.risk_flag_norm in ('SR-NORMAL', '正常', '无风险', 'NORMAL', 'LOW') then 'SR-NORMAL'
            when n.bounded_composite_score < 60 then 'SR-WARN'
            when n.bounded_composite_score < 75 then 'SR-WATCH'
            else 'SR-NORMAL'
        end as risk_flag_code,
        greatest(n.total_delivery_orders, 0) as clean_total_delivery_orders,
        least(greatest(n.on_time_delivery_orders, 0), greatest(n.total_delivery_orders, 0)) as clean_on_time_delivery_orders,
        greatest(n.total_inspected_batches, 0) as clean_total_inspected_batches,
        least(greatest(n.quality_pass_batches, 0), greatest(n.total_inspected_batches, 0)) as clean_quality_pass_batches
    from normalized n
)
select
    coalesce(m.eval_record_code, 'SUP-EVAL-' || m.ods_id::text) as eval_key,
    m.ods_id,
    coalesce(m.eval_record_code, 'SUP-EVAL-' || m.ods_id::text) as eval_record_code,
    m.eval_year,
    m.eval_period,
    coalesce(m.supplier_code, 'SUP-' || m.ods_id::text) as supplier_code,
    coalesce(m.supplier_name, '未命名供应商') as supplier_name,
    m.supplier_category,
    m.resp_dept_code,
    m.resp_dept_name,
    m.clean_total_delivery_orders as total_delivery_orders,
    m.clean_on_time_delivery_orders as on_time_delivery_orders,
    m.clean_total_inspected_batches as total_inspected_batches,
    m.clean_quality_pass_batches as quality_pass_batches,
    greatest(m.quality_incident_count, 0) as quality_incident_count,
    m.bounded_service_score as service_score,
    m.bounded_composite_score as composite_score,
    m.supplier_grade_code,
    case m.supplier_grade_code
        when 'SG-A' then 'A级（优秀）'
        when 'SG-B' then 'B级（良好）'
        when 'SG-C' then 'C级（合格）'
        when 'SG-D' then 'D级（预警整改）'
        when 'SG-BLACKLIST' then '暂停合作/黑名单'
        else 'C级（合格）'
    end as supplier_grade_label,
    m.risk_flag_code,
    case m.risk_flag_code
        when 'SR-NORMAL' then '正常'
        when 'SR-WATCH' then '关注'
        when 'SR-WARN' then '预警'
        when 'SR-SUSPEND' then '暂停/清退'
        else '正常'
    end as risk_flag_label,
    (m.supplier_grade_code in ('SG-A', 'SG-B')) as is_ab_grade,
    (m.risk_flag_code in ('SR-WARN', 'SR-SUSPEND') or m.supplier_grade_code in ('SG-D', 'SG-BLACKLIST')) as is_risk_warn,
    greatest(m.contract_amount_wan, 0::numeric(18, 4)) as contract_amount_wan,
    case
        when m.clean_total_delivery_orders = 0 then null
        else round(m.clean_on_time_delivery_orders::numeric / m.clean_total_delivery_orders * 100, 2)
    end as on_time_delivery_rate_pct,
    case
        when m.clean_total_inspected_batches = 0 then null
        else round(m.clean_quality_pass_batches::numeric / m.clean_total_inspected_batches * 100, 2)
    end as quality_pass_rate_pct,
    m.eval_remark,
    m._dts_task_id,
    m._dts_batch_id,
    m._dts_ingested_at,
    cast(now() at time zone 'Asia/Shanghai' as timestamp) as etl_time
from mapped m
