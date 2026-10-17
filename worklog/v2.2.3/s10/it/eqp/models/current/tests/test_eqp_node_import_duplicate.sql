{{ config(severity='warn') }}
-- 同一任务同一节点在"项目节点计划-导入"中出现多行（模型取最后一行）
SELECT task_no, milestone_code, import_row_cnt
FROM {{ ref('biz_dwd_eqp_milestone') }}
WHERE import_row_cnt > 1
