{{ config(materialized='table', tags=['equipment-v1', 'dim', 'dwd', 'eqp']) }}

-- 设备风险完成状态（S10DC-191）：按管控完成时间、实际完成时间与基准日判定，供事实表、大屏筛选与配色共用。
-- 客户没有“释放”的说法，统一按“完成”表述：已完成 3 种、未完成 4 种；status_rank 越大越需要关注。
SELECT status_id, code, label, status_group, is_completed, is_overdue, status_rank, color_hint
FROM (
  VALUES
    ('eqp_risk_st_done_on_time',   'DONE_ON_TIME',   '按期完成',             '已完成', true,  false, 1, 'green'),
    ('eqp_risk_st_done_late',      'DONE_LATE',      '逾期完成',             '已完成', true,  true,  2, 'amber'),
    ('eqp_risk_st_done_unplanned', 'DONE_UNPLANNED', '已完成（无管控时间）', '已完成', true,  false, 3, 'gray'),
    ('eqp_risk_st_pending',        'PENDING',        '未到期',               '未完成', false, false, 4, 'blue'),
    ('eqp_risk_st_no_plan',        'NO_PLAN',        '未定管控时间',         '未完成', false, false, 5, 'purple'),
    ('eqp_risk_st_due_soon',       'DUE_SOON',       '临期未完成',           '未完成', false, false, 6, 'amber'),
    ('eqp_risk_st_overdue',        'OVERDUE',        '逾期未完成',           '未完成', false, true,  7, 'red')
) AS t(status_id, code, label, status_group, is_completed, is_overdue, status_rank, color_hint)
