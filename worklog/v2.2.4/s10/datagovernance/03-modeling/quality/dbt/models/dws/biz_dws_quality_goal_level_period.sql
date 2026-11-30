{{ config(tags=['DWS','quality','domain:QUALITY']) }}
-- 年度内同级按目标名去重。每条责任项有五个期间格，故每期都保留台账目标数。
{{ quality_goal_period_summary(ref('biz_dwd_quality_goal_period')) }}
