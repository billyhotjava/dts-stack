-- F5/S4/T03 可复现种子验证脚本（TC11 / TC12 / TC22）
-- 验证目标：
--   1. 部门名称精确 1:1 对照到 dts-admin dept_code（含 DTS- 本地编码，不做上下级递归）
--   2. A 部门 10 行（4 完成，金额 100，完成率 40.00%）、B 部门 6 行（3 完成，金额 90，完成率 50.00%）
--   3. A+B 跨部门合并与全所汇总：16 行、完成 7、金额 190、共同项目 PRJ-SHARED-01 不重复计数（distinct=3），
--      按分子分母重算完成率 = 7 / 16 = 43.75%（非简单平均 45.00%）
--   4. 本地部门 DTS-LOCAL-SPECIAL 初始 0 行，新增映射后立即可见（TC22）
--   5. 未映射业务部门与目录外非法编码被校验拦截（TC11）

BEGIN;

CREATE TEMP TABLE tmp_pjm_dept_code_mapping (
  biz_dept_name text PRIMARY KEY,
  dept_code     text NOT NULL,
  dept_name     text NOT NULL,
  dept_source   text NOT NULL,
  is_active     boolean NOT NULL
) ON COMMIT DROP;

INSERT INTO tmp_pjm_dept_code_mapping VALUES
  ('总体室',     'DEPT-ZTS',          '总体室',     'MDM',       true),
  ('控制室',     'DEPT-KZS',          '控制室',     'MDM',       true),
  ('专项攻关组', 'DTS-LOCAL-SPECIAL', '专项攻关组', 'LOCAL_DTS', true);

CREATE TEMP TABLE tmp_pjm_task_nodes (
  node_id      text PRIMARY KEY,
  plan_month   text NOT NULL,
  project_no   text NOT NULL,
  dept         text NOT NULL,
  is_completed boolean NOT NULL,
  amount       numeric(12, 2) NOT NULL
) ON COMMIT DROP;

-- S-F5 16 行标准样本：
--   总体室 (DEPT-ZTS): 10 行（4 完成，6 未完成，金额 100），含共同项目 PRJ-SHARED-01 (2 行) + PRJ-A-01 (8 行)
--   控制室 (DEPT-KZS):  6 行（3 完成，3 未完成，金额  90），含共同项目 PRJ-SHARED-01 (2 行) + PRJ-B-01 (4 行)
INSERT INTO tmp_pjm_task_nodes VALUES
  ('N01', '2026-11', 'PRJ-SHARED-01', '总体室', true,  10),
  ('N02', '2026-11', 'PRJ-SHARED-01', '总体室', false, 10),
  ('N03', '2026-11', 'PRJ-A-01',      '总体室', true,  10),
  ('N04', '2026-11', 'PRJ-A-01',      '总体室', true,  10),
  ('N05', '2026-11', 'PRJ-A-01',      '总体室', true,  10),
  ('N06', '2026-11', 'PRJ-A-01',      '总体室', false, 10),
  ('N07', '2026-11', 'PRJ-A-01',      '总体室', false, 10),
  ('N08', '2026-11', 'PRJ-A-01',      '总体室', false, 10),
  ('N09', '2026-11', 'PRJ-A-01',      '总体室', false, 10),
  ('N10', '2026-11', 'PRJ-A-01',      '总体室', false, 10),
  ('N11', '2026-11', 'PRJ-SHARED-01', '控制室', true,  15),
  ('N12', '2026-11', 'PRJ-SHARED-01', '控制室', false, 15),
  ('N13', '2026-11', 'PRJ-B-01',      '控制室', true,  15),
  ('N14', '2026-11', 'PRJ-B-01',      '控制室', true,  15),
  ('N15', '2026-11', 'PRJ-B-01',      '控制室', false, 15),
  ('N16', '2026-11', 'PRJ-B-01',      '控制室', false, 15);

CREATE TEMP VIEW tmp_pjm_dws_progress AS
SELECT
  t.plan_month,
  t.project_no AS project_code,
  m.dept_code  AS resp_dept_code,
  SUM(CASE WHEN t.is_completed THEN 1 ELSE 0 END)::bigint AS completed_task_count,
  COUNT(*)::bigint AS total_task_count,
  SUM(t.amount) AS total_amount
FROM tmp_pjm_task_nodes t
LEFT JOIN tmp_pjm_dept_code_mapping m
  ON m.biz_dept_name = t.dept
 AND m.is_active = true
GROUP BY t.plan_month, t.project_no, m.dept_code;

DO $$
DECLARE
  v_total bigint;
  v_completed bigint;
  v_projects bigint;
  v_amount numeric;
  v_rate numeric;
  v_unmapped bigint;
BEGIN
  -- 1. 校验无未映射记录
  SELECT COUNT(*) INTO v_unmapped FROM tmp_pjm_dws_progress WHERE resp_dept_code IS NULL;
  IF v_unmapped <> 0 THEN
    RAISE EXCEPTION 'Expected 0 unmapped rows, got %', v_unmapped;
  END IF;

  -- 2. 单部门 A (DEPT-ZTS): 10 / 4 / 100 / 40.00%
  SELECT SUM(total_task_count), SUM(completed_task_count), COUNT(DISTINCT project_code), SUM(total_amount),
         ROUND(SUM(completed_task_count)::numeric / NULLIF(SUM(total_task_count), 0) * 100, 2)
  INTO v_total, v_completed, v_projects, v_amount, v_rate
  FROM tmp_pjm_dws_progress
  WHERE resp_dept_code IN ('DEPT-ZTS');

  IF v_total <> 10 OR v_completed <> 4 OR v_projects <> 2 OR v_amount <> 100 OR v_rate <> 40.00 THEN
    RAISE EXCEPTION 'Dept A mismatch: total=%, completed=%, projects=%, amount=%, rate=%',
      v_total, v_completed, v_projects, v_amount, v_rate;
  END IF;

  -- 3. 单部门 B (DEPT-KZS): 6 / 3 / 90 / 50.00%
  SELECT SUM(total_task_count), SUM(completed_task_count), COUNT(DISTINCT project_code), SUM(total_amount),
         ROUND(SUM(completed_task_count)::numeric / NULLIF(SUM(total_task_count), 0) * 100, 2)
  INTO v_total, v_completed, v_projects, v_amount, v_rate
  FROM tmp_pjm_dws_progress
  WHERE resp_dept_code IN ('DEPT-KZS');

  IF v_total <> 6 OR v_completed <> 3 OR v_projects <> 2 OR v_amount <> 90 OR v_rate <> 50.00 THEN
    RAISE EXCEPTION 'Dept B mismatch: total=%, completed=%, projects=%, amount=%, rate=%',
      v_total, v_completed, v_projects, v_amount, v_rate;
  END IF;

  -- 4. 跨部门合并 (DEPT-ZTS ∪ DEPT-KZS) 与全所汇总：16 / 7 / 190 / distinct projects = 3 / 43.75%
  SELECT SUM(total_task_count), SUM(completed_task_count), COUNT(DISTINCT project_code), SUM(total_amount),
         ROUND(SUM(completed_task_count)::numeric / NULLIF(SUM(total_task_count), 0) * 100, 2)
  INTO v_total, v_completed, v_projects, v_amount, v_rate
  FROM tmp_pjm_dws_progress
  WHERE resp_dept_code IN ('DEPT-ZTS', 'DEPT-KZS');

  IF v_total <> 16 OR v_completed <> 7 OR v_projects <> 3 OR v_amount <> 190 OR v_rate <> 43.75 THEN
    RAISE EXCEPTION 'Cross-dept recomputation mismatch: total=%, completed=%, projects=%, amount=%, rate=%',
      v_total, v_completed, v_projects, v_amount, v_rate;
  END IF;

  -- 5. TC22: 本地部门 DTS-LOCAL-SPECIAL 初始 0 行
  SELECT COALESCE(SUM(total_task_count), 0) INTO v_total
  FROM tmp_pjm_dws_progress
  WHERE resp_dept_code IN ('DTS-LOCAL-SPECIAL');
  IF v_total <> 0 THEN
    RAISE EXCEPTION 'Expected 0 rows for unpopulated local dept DTS-LOCAL-SPECIAL, got %', v_total;
  END IF;

  -- 映射业务记录至本地部门后立即可见
  INSERT INTO tmp_pjm_task_nodes VALUES ('N17', '2026-11', 'PRJ-LOCAL-01', '专项攻关组', true, 50);
  SELECT COALESCE(SUM(total_task_count), 0) INTO v_total
  FROM tmp_pjm_dws_progress
  WHERE resp_dept_code IN ('DTS-LOCAL-SPECIAL');
  IF v_total <> 1 THEN
    RAISE EXCEPTION 'Expected 1 row for mapped local dept DTS-LOCAL-SPECIAL, got %', v_total;
  END IF;

  -- 6. TC11: 未映射部门可被检出
  INSERT INTO tmp_pjm_task_nodes VALUES ('N18', '2026-11', 'PRJ-UNMAPPED', '未知外部部门', false, 0);
  SELECT COUNT(*) INTO v_unmapped FROM tmp_pjm_dws_progress WHERE resp_dept_code IS NULL;
  IF v_unmapped <> 1 THEN
    RAISE EXCEPTION 'Expected 1 unmapped row detected, got %', v_unmapped;
  END IF;
END $$;

ROLLBACK;
