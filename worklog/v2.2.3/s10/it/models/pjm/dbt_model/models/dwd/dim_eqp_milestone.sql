{{ config(materialized='table', tags=['project-management-v3', 'dim', 'dwd', 'eqp']) }}

-- 设备采购 7 个标准节点（客户原始表的节点口径），稳定 ID + 中文标签 + 阶段。每个任务固定这 7 个节点，按顺序首尾相接。
SELECT milestone_id, code, label, milestone_seq, stage_code, stage_label, is_contract_gate, is_delivery_gate
FROM (
  VALUES
    ('eqp_ms_publish',  'PUBLISH',  '发布公示',         1, 'PROCUREMENT', '采购阶段', false, false),
    ('eqp_ms_bid',      'BID',      '完成招标',         2, 'PROCUREMENT', '采购阶段', false, false),
    ('eqp_ms_contract', 'CONTRACT', '合同签署',         3, 'PROCUREMENT', '采购阶段', true,  false),
    ('eqp_ms_arrival',  'ARRIVAL',  '设备到货',         4, 'DELIVERY',    '交付阶段', false, true),
    ('eqp_ms_test',     'TEST',     '设备测试投入使用', 5, 'DELIVERY',    '交付阶段', false, true),
    ('eqp_ms_accept',   'ACCEPT',   '设备验收',         6, 'ACCEPTANCE',  '验收归档', false, false),
    ('eqp_ms_archive',  'ARCHIVE',  '档案归档',         7, 'ACCEPTANCE',  '验收归档', false, false)
) AS t(milestone_id, code, label, milestone_seq, stage_code, stage_label, is_contract_gate, is_delivery_gate)
