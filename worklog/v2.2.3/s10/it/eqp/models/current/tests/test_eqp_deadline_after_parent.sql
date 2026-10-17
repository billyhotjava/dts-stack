{{ config(severity='warn') }}
-- 下级任务的后墙时间晚于上级
SELECT task_no, capability_deadline, parent_capability_deadline
FROM {{ ref('biz_dwd_eqp_device') }}
WHERE is_deadline_after_parent
