{{ config(severity='warn') }}
-- 核对三张 DWS 汇总表（按项目、按责任单位/部门、按责任单位/部门×检验类别）与 DWD 明细事实表的记录总数、未闭环数及经济损失总额严格守恒。
with dwd as (
    select
        count(*)::bigint as total_records,
        count(*) filter (where is_open)::bigint as open_records,
        round(coalesce(sum(economic_loss_wan), 0), 3) as total_loss
    from {{ ref('biz_dwd_quality_nonconforming') }}
),
by_proj as (
    select
        coalesce(sum(total_records), 0)::bigint as total_records,
        coalesce(sum(open_records), 0)::bigint as open_records,
        round(coalesce(sum(total_economic_loss_wan), 0), 3) as total_loss
    from {{ ref('biz_dws_quality_ncr_by_project') }}
),
by_unit as (
    select
        coalesce(sum(total_records), 0)::bigint as total_records,
        coalesce(sum(open_records), 0)::bigint as open_records,
        round(coalesce(sum(total_economic_loss_wan), 0), 3) as total_loss
    from {{ ref('biz_dws_quality_ncr_by_unit') }}
),
by_ui as (
    select
        coalesce(sum(total_records), 0)::bigint as total_records,
        coalesce(sum(open_records), 0)::bigint as open_records,
        round(coalesce(sum(total_economic_loss_wan), 0), 3) as total_loss
    from {{ ref('biz_dws_quality_ncr_by_unit_inspection') }}
)
select 'project_summary_mismatch' as check_name, dwd.total_records as expected_total, by_proj.total_records as actual_total,
       dwd.open_records as expected_open, by_proj.open_records as actual_open,
       dwd.total_loss as expected_loss, by_proj.total_loss as actual_loss
from dwd cross join by_proj
where dwd.total_records <> by_proj.total_records or dwd.open_records <> by_proj.open_records or dwd.total_loss <> by_proj.total_loss
union all
select 'unit_summary_mismatch', dwd.total_records, by_unit.total_records,
       dwd.open_records, by_unit.open_records, dwd.total_loss, by_unit.total_loss
from dwd cross join by_unit
where dwd.total_records <> by_unit.total_records or dwd.open_records <> by_unit.open_records or dwd.total_loss <> by_unit.total_loss
union all
select 'unit_inspection_summary_mismatch', dwd.total_records, by_ui.total_records,
       dwd.open_records, by_ui.open_records, dwd.total_loss, by_ui.total_loss
from dwd cross join by_ui
where dwd.total_records <> by_ui.total_records or dwd.open_records <> by_ui.open_records or dwd.total_loss <> by_ui.total_loss
