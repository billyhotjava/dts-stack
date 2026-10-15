{{ config(severity='warn') }}
-- 客户 Excel 数据异常：节点没有计划完成时间却有实际完成时间
SELECT task_no, milestone_label, actual_finish_date
FROM {{ ref('biz_dwd_eqp_milestone') }}
WHERE is_data_error
