{{ config(severity='warn') }}
-- 节点导入里的设备编号在"项目基本信息"中不存在，这些行不会进入模型
SELECT n.task_no, n.node_name, n.source_row_num
FROM {{ ref('stg_eqp__node_plan') }} n
LEFT JOIN {{ ref('stg_eqp__project_info') }} t ON t.task_no = n.task_no
WHERE n.task_no IS NOT NULL AND t.task_no IS NULL
