{{ config(severity='warn') }}
-- 节点顺序异常：计划完成早于上一需要节点，或上一节点未完成而本节点已完成
SELECT task_no, milestone_label, plan_start_date, plan_finish_date, is_plan_order_anomaly, is_sequence_anomaly
FROM {{ ref('biz_dwd_eqp_milestone') }}
WHERE is_plan_order_anomaly OR is_sequence_anomaly
