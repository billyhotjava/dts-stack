-- 校验建设里程碑、科研阶段任务与月度趋势表的年末累计值完全一致，且建设与科研节点不存在逾期偏差
with build_chk as (
    select
        (select count(*) from {{ ref('biz_ads_om_build_milestone') }}) as milestone_cnt,
        (select max(cum_build_total_cnt) from {{ ref('biz_ads_om_monthly_trend') }}) as trend_cum_build,
        (select count(*) from {{ ref('biz_ads_om_build_milestone') }} where plan_end_date < plan_start_date or actual_end_date < actual_start_date) as invalid_build_dates
),
res_chk as (
    select
        (select count(*) from {{ ref('biz_ads_om_research_task') }}) as task_cnt,
        (select max(cum_research_task_cnt) from {{ ref('biz_ads_om_monthly_trend') }}) as trend_cum_task,
        (select count(*) filter (where has_deliverable) from {{ ref('biz_ads_om_research_task') }}) as deliv_cnt,
        (select max(cum_research_deliverable_cnt) from {{ ref('biz_ads_om_monthly_trend') }}) as trend_cum_deliv
)
select 'BUILD_RECON_MISMATCH' as violation
from build_chk
where milestone_cnt > 0 and (milestone_cnt <> trend_cum_build or invalid_build_dates > 0)
union all
select 'RESEARCH_RECON_MISMATCH' as violation
from res_chk
where task_cnt > 0 and (task_cnt <> trend_cum_task or deliv_cnt <> trend_cum_deliv)
