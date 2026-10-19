{{ config(severity='warn') }}
-- 每个任务固定 7 个标准节点
SELECT task_no, count(*) AS milestone_cnt
FROM {{ ref('biz_dwd_eqp_milestone') }}
GROUP BY task_no
HAVING count(*) <> 7
