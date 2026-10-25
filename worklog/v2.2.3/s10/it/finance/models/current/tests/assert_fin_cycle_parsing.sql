{{ config(severity='warn') }}
-- 研制周期解析（fin_cycle_start / fin_cycle_end）。返回的每一行都是一个解析错误。
-- 测试 Excel 与 Jira 一致，只有“研制周期”一列，ODS 预留的研制开始/研制结束（cycle_start/cycle_end）为空；
-- 以后 Excel 改成两个字段时走单独列这条路径，这里用字面量覆盖。
WITH cases (label, cycle, start_raw, end_raw, expected_start, expected_end) AS (
  VALUES
    ('月份区间',           '2025.01-2026.12',        CAST(NULL AS text), CAST(NULL AS text), DATE '2025-01-01', DATE '2026-12-31'),
    ('中文月份',           '2026年1月~2027年6月',     NULL,               NULL,               DATE '2026-01-01', DATE '2027-06-30'),
    ('中文至',             '2026年3月至2028年2月',    NULL,               NULL,               DATE '2026-03-01', DATE '2028-02-29'),
    ('带日区间',           '2026-01-01至2027-12-31',  NULL,               NULL,               DATE '2026-01-01', DATE '2027-12-31'),
    ('点分带日',           '2026.02.01—2028.01.31',   NULL,               NULL,               DATE '2026-02-01', DATE '2028-01-31'),
    ('单独列-日期',        NULL,                      '2026-01-01',       '2027-12-31',       DATE '2026-01-01', DATE '2027-12-31'),
    ('单独列-月份',        NULL,                      '2026.05',          '2027.04',          DATE '2026-05-01', DATE '2027-04-30'),
    ('单独列-六位月份',    NULL,                      '202605',           '202704',           DATE '2026-05-01', DATE '2027-04-30'),
    ('单独列-Excel日期',   NULL,                      '46023',            '46752',            DATE '2026-01-01', DATE '2027-12-31'),
    ('单独列优先于周期',   '2020.01-2020.12',         '2026-01-01',       '2027-12-31',       DATE '2026-01-01', DATE '2027-12-31'),
    ('周期缺失',           NULL,                      NULL,               NULL,               CAST(NULL AS date), CAST(NULL AS date))
),
parts AS (
  SELECT
    c.*,
    {{ fin_cycle_part('c.cycle', '1') }} AS cycle_text_start,
    {{ fin_cycle_part('c.cycle', '2') }} AS cycle_text_end
  FROM cases c
),
parsed AS (
  SELECT
    p.*,
    {{ fin_cycle_start('p.cycle_text_start', 'p.start_raw') }} AS actual_start,
    {{ fin_cycle_end('p.cycle_text_end', 'p.end_raw') }} AS actual_end
  FROM parts p
)
SELECT *
FROM parsed
WHERE actual_start IS DISTINCT FROM expected_start
   OR actual_end IS DISTINCT FROM expected_end
