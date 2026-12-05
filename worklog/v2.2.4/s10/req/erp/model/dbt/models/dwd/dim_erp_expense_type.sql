{{ config(materialized='table', tags=['erp', 'dim', 'dwd', 'finance']) }}

-- 经费类型维度表（遵循 dim-code-design 规范：所有源值与别名收敛至稳定 ASCII standard_code）
SELECT
  code,
  standard_code,
  label,
  sort_order
FROM (
  VALUES
    ('课题',         'EXP-TOPIC',   '课题',   1),
    ('科研课题',     'EXP-TOPIC',   '课题',   1),
    ('TOPIC',        'EXP-TOPIC',   '课题',   1),
    ('EXP-TOPIC',    'EXP-TOPIC',   '课题',   1),
    ('项目',         'EXP-PROJECT', '项目',   2),
    ('科研项目',     'EXP-PROJECT', '项目',   2),
    ('PROJECT',      'EXP-PROJECT', '项目',   2),
    ('EXP-PROJECT',  'EXP-PROJECT', '项目',   2),
    ('',             'EXP-UNKNOWN', '未分类', 9),
    ('未分类',       'EXP-UNKNOWN', '未分类', 9),
    ('UNKNOWN',      'EXP-UNKNOWN', '未分类', 9),
    ('EXP-UNKNOWN',  'EXP-UNKNOWN', '未分类', 9)
) AS t(code, standard_code, label, sort_order)
