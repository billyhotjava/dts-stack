-- 不合格品按项目汇总：记录总数、未闭环数、已闭环数、闭环率及经济损失总额（万元，保留汇总精度）
select
    project_code,
    count(*)::bigint as total_records,
    count(*) filter (where is_open)::bigint as open_records,
    count(*) filter (where is_closed)::bigint as closed_records,
    round(100.0 * count(*) filter (where is_closed) / nullif(count(*), 0), 2)::numeric(10, 2) as closure_rate_pct,
    sum(economic_loss_wan) as total_economic_loss_wan,
    sum(nonconforming_qty) as total_nonconforming_qty,
    cast(now() AT TIME ZONE 'Asia/Shanghai' as timestamp) as etl_time
from {{ ref('biz_dwd_quality_nonconforming') }}
group by project_code
