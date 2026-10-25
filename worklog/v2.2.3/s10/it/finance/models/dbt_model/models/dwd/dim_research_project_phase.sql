{{ config(materialized='table', tags=['finance', 'dim', 'dwd']) }}

-- 科研项目阶段。经费 Excel 没有项目状态列，按研制周期与当前日期推算（见 biz_ads_research_fund_status）。
SELECT project_phase_id, code, label, sort_order
FROM (
  VALUES
    ('phase_closed_prior_year', 'CLOSED_PRIOR_YEAR', '截止上一年度已结题', 1),
    ('phase_closed_this_year', 'CLOSED_THIS_YEAR', '本年度已结题', 2),
    ('phase_active', 'ACTIVE', '在研', 3),
    ('phase_not_started', 'NOT_STARTED', '未开始', 4),
    ('phase_unknown', 'UNKNOWN', '研制周期未知', 5)
) AS t(project_phase_id, code, label, sort_order)
