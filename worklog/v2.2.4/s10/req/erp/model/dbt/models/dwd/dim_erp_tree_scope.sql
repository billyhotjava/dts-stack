{{ config(materialized='table', tags=['erp', 'dim', 'dwd', 'finance']) }}

-- 预算归集节点所属树域维度表（遵循 dim-code-design 规范）
SELECT
  code,
  standard_code,
  label,
  sort_order
FROM (
  VALUES
    ('PROJECT',     'TS-PROJECT',  '项目档案树',       1),
    ('TS-PROJECT',  'TS-PROJECT',  '项目档案树',       1),
    ('PBS',         'TS-PBS',      'PBS档案树',        2),
    ('TS-PBS',      'TS-PBS',      'PBS档案树',        2),
    ('BOTH',        'TS-BOTH',     '两树同时匹配',     3),
    ('TS-BOTH',     'TS-BOTH',     '两树同时匹配',     3),
    ('UNMAPPED',    'TS-UNMAPPED', '未匹配档案树',     9),
    ('TS-UNMAPPED', 'TS-UNMAPPED', '未匹配档案树',     9)
) AS t(code, standard_code, label, sort_order)
