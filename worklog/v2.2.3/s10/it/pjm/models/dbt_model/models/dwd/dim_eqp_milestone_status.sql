{{ config(materialized='table', tags=['project-management-v3', 'dim', 'dwd', 'eqp']) }}

-- 节点执行状态：按计划/实际完成时间与基准日判定，供事实表、甘特图与图例共用。
-- 没有计划完成时间 = 该任务不需要此节点（不参与统计和甘特）；没有计划却有实际完成 = 客户 Excel 数据异常。
SELECT status_id, code, label, is_completed, is_overdue, status_rank, color_hint
FROM (
  VALUES
    ('eqp_st_done_on_time', 'DONE_ON_TIME', '按期完成',   true,  false, 1, 'green'),
    ('eqp_st_done_late',    'DONE_LATE',    '逾期完成',   true,  true,  2, 'amber'),
    ('eqp_st_overdue',      'OVERDUE',      '逾期未完成', false, true,  5, 'red'),
    ('eqp_st_due_soon',     'DUE_SOON',     '临期未完成', false, false, 4, 'amber'),
    ('eqp_st_pending',      'PENDING',      '未到期',     false, false, 3, 'blue'),
    ('eqp_st_not_required', 'NOT_REQUIRED', '不需要',     false, false, 0, 'gray'),
    ('eqp_st_data_error',   'DATA_ERROR',   '数据异常',   false, false, 6, 'purple')
) AS t(status_id, code, label, is_completed, is_overdue, status_rank, color_hint)
