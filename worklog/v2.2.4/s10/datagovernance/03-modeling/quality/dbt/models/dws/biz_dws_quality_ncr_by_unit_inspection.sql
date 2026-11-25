-- 不合格品按责任单位（部门） × 检验类别汇总：记录总数、未闭环数、已闭环数及经济损失总额（万元，3位小数）
select
    'QNCR-UI-' || md5(concat_ws('|', resp_unit, inspection_type_code)) as unit_inspection_key,
    resp_unit,
    inspection_type_code,
    inspection_type_name,
    inspection_type_order,
    count(*)::bigint as total_records,
    count(*) filter (where is_open)::bigint as open_records,
    count(*) filter (where is_closed)::bigint as closed_records,
    round(coalesce(sum(economic_loss_wan), 0), 3)::numeric(18, 3) as total_economic_loss_wan,
    cast(now() AT TIME ZONE 'Asia/Shanghai' as timestamp) as etl_time
from {{ ref('biz_dwd_quality_nonconforming') }}
group by resp_unit, inspection_type_code, inspection_type_name, inspection_type_order
