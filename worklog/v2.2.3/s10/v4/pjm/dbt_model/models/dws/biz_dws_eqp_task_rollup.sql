{{ config(materialized='table', tags=['project-management-v3', 'biz', 'dws', 'eqp']) }}

-- 设备采购任务逐级汇总：每行一个任务，金额与节点计数为"本任务 + 全部下级"的汇总。
-- 金额从最小节点开始累加：1.1.1 + 1.1.2 → 1.1，1.1 + 1.2 → 1。五个金额各自独立计算：
--   节点值 = 只要有一个下级有值 → 下级值之和；下级都没有值 → 本节点填报值。
-- 等价实现（不用递归）：贡献节点 = 本节点有值且所有下级都没有值；任一节点汇总值 = 其子树（含自身）贡献节点之和。
-- 子树按 task_path 前缀判断。上级行自己也填了值时以下级汇总为准，填报值与差额另列，由测试告警。
-- 节点计数只统计需要的节点（有计划完成时间），上级行自己的节点与下级合并统计。
-- *_contrib 为本任务计入汇总的部分（贡献值），按任意条件筛选后对贡献值求和不会重复计数（大屏按责任单位筛选时使用）。

WITH t AS (
  SELECT * FROM {{ ref('biz_dwd_eqp_device') }}
  WHERE task_path IS NOT NULL
),
pairs AS (
  -- a = 汇总目标（祖先），d = 子树成员（含 a 自身）
  SELECT a.task_no AS anc_task_no, d.task_no AS member_task_no, (d.task_no = a.task_no) AS is_self
  FROM t a
  JOIN t d ON substr(d.task_path, 1, length(a.task_path)) = a.task_path
),
desc_flags AS (
  SELECT
    p.anc_task_no AS task_no,
    max(CASE WHEN NOT p.is_self AND m.approved_amount IS NOT NULL THEN 1 ELSE 0 END) AS has_desc_approved,
    max(CASE WHEN NOT p.is_self AND m.contract_amount IS NOT NULL THEN 1 ELSE 0 END) AS has_desc_contract,
    max(CASE WHEN NOT p.is_self AND m.paid_amount IS NOT NULL THEN 1 ELSE 0 END) AS has_desc_paid,
    max(CASE WHEN NOT p.is_self AND m.unpaid_amount IS NOT NULL THEN 1 ELSE 0 END) AS has_desc_unpaid,
    max(CASE WHEN NOT p.is_self AND m.deduction_amount IS NOT NULL THEN 1 ELSE 0 END) AS has_desc_deduction
  FROM pairs p
  JOIN t m ON m.task_no = p.member_task_no
  GROUP BY p.anc_task_no
),
contrib AS (
  SELECT
    t.task_no,
    t.is_leaf,
    CASE WHEN f.has_desc_approved = 0 THEN t.approved_amount END AS approved_contrib,
    CASE WHEN f.has_desc_contract = 0 THEN t.contract_amount END AS contract_contrib,
    CASE WHEN f.has_desc_paid = 0 THEN t.paid_amount END AS paid_contrib,
    CASE WHEN f.has_desc_unpaid = 0 THEN t.unpaid_amount END AS unpaid_contrib,
    CASE WHEN f.has_desc_deduction = 0 THEN t.deduction_amount END AS deduction_contrib
  FROM t
  JOIN desc_flags f ON f.task_no = t.task_no
),
ms_task AS (
  SELECT
    m.task_no,
    sum(CASE WHEN m.is_required THEN 1 ELSE 0 END) AS planned_milestone_cnt,
    sum(CASE WHEN m.is_completed THEN 1 ELSE 0 END) AS completed_milestone_cnt,
    sum(CASE WHEN m.status_code = 'OVERDUE' THEN 1 ELSE 0 END) AS overdue_milestone_cnt,
    sum(CASE WHEN m.status_code = 'DUE_SOON' THEN 1 ELSE 0 END) AS due_soon_milestone_cnt,
    sum(CASE WHEN m.status_code = 'DONE_LATE' THEN 1 ELSE 0 END) AS done_late_milestone_cnt,
    sum(CASE WHEN m.is_data_error THEN 1 ELSE 0 END) AS data_error_milestone_cnt
  FROM {{ ref('biz_dwd_eqp_milestone') }} m
  GROUP BY m.task_no
),
rolled AS (
  SELECT
    p.anc_task_no AS task_no,
    sum(CASE WHEN c.is_leaf THEN 1 ELSE 0 END) AS leaf_task_cnt,
    sum(c.approved_contrib) AS approved_amount,
    sum(c.contract_contrib) AS contract_amount,
    sum(c.paid_contrib) AS paid_amount,
    sum(c.unpaid_contrib) AS unpaid_amount,
    sum(c.deduction_contrib) AS deduction_amount,
    sum(COALESCE(ms.planned_milestone_cnt, 0)) AS planned_milestone_cnt,
    sum(COALESCE(ms.completed_milestone_cnt, 0)) AS completed_milestone_cnt,
    sum(COALESCE(ms.overdue_milestone_cnt, 0)) AS overdue_milestone_cnt,
    sum(COALESCE(ms.due_soon_milestone_cnt, 0)) AS due_soon_milestone_cnt,
    sum(COALESCE(ms.done_late_milestone_cnt, 0)) AS done_late_milestone_cnt,
    sum(COALESCE(ms.data_error_milestone_cnt, 0)) AS data_error_milestone_cnt
  FROM pairs p
  JOIN contrib c ON c.task_no = p.member_task_no
  LEFT JOIN ms_task ms ON ms.task_no = p.member_task_no
  GROUP BY p.anc_task_no
)

SELECT
  t.task_no,
  t.task_name,
  t.parent_task_no,
  t.level_no,
  t.is_leaf,
  t.task_path,
  t.root_task_no,
  t.root_task_name,
  t.display_order,
  r.leaf_task_cnt,

  r.approved_amount,
  r.contract_amount,
  r.paid_amount,
  r.unpaid_amount,
  r.deduction_amount,
  CASE WHEN COALESCE(r.contract_amount, 0) = 0 THEN NULL
       ELSE round(COALESCE(r.paid_amount, 0) / r.contract_amount * 100, 2) END AS payment_rate,
  CASE WHEN COALESCE(r.approved_amount, 0) = 0 OR r.contract_amount IS NULL THEN NULL
       ELSE round(r.contract_amount / r.approved_amount * 100, 2) END AS contract_to_approved_rate,
  c.approved_contrib,
  c.contract_contrib,
  c.paid_contrib,
  c.unpaid_contrib,
  c.deduction_contrib,

  -- 上级行自己也填了金额时的填报值与差额（填报 − 汇总）；叶子和未填的上级为空
  CASE WHEN f.has_desc_approved = 1 THEN t.approved_amount END AS approved_amount_reported,
  CASE WHEN f.has_desc_contract = 1 THEN t.contract_amount END AS contract_amount_reported,
  CASE WHEN f.has_desc_paid = 1 THEN t.paid_amount END AS paid_amount_reported,
  CASE WHEN f.has_desc_unpaid = 1 THEN t.unpaid_amount END AS unpaid_amount_reported,
  CASE WHEN f.has_desc_deduction = 1 THEN t.deduction_amount END AS deduction_amount_reported,
  CASE WHEN f.has_desc_approved = 1 THEN t.approved_amount - r.approved_amount END AS approved_amount_diff,
  CASE WHEN f.has_desc_contract = 1 THEN t.contract_amount - r.contract_amount END AS contract_amount_diff,
  CASE WHEN f.has_desc_paid = 1 THEN t.paid_amount - r.paid_amount END AS paid_amount_diff,
  CASE WHEN f.has_desc_unpaid = 1 THEN t.unpaid_amount - r.unpaid_amount END AS unpaid_amount_diff,
  CASE WHEN f.has_desc_deduction = 1 THEN t.deduction_amount - r.deduction_amount END AS deduction_amount_diff,
  COALESCE(
    abs(CASE WHEN f.has_desc_approved = 1 THEN t.approved_amount - r.approved_amount END) > 0.005
    OR abs(CASE WHEN f.has_desc_contract = 1 THEN t.contract_amount - r.contract_amount END) > 0.005
    OR abs(CASE WHEN f.has_desc_paid = 1 THEN t.paid_amount - r.paid_amount END) > 0.005
    OR abs(CASE WHEN f.has_desc_unpaid = 1 THEN t.unpaid_amount - r.unpaid_amount END) > 0.005
    OR abs(CASE WHEN f.has_desc_deduction = 1 THEN t.deduction_amount - r.deduction_amount END) > 0.005,
    false
  ) AS has_amount_conflict,

  r.planned_milestone_cnt,
  r.completed_milestone_cnt,
  r.overdue_milestone_cnt,
  r.due_soon_milestone_cnt,
  r.done_late_milestone_cnt,
  r.data_error_milestone_cnt,
  CASE WHEN r.planned_milestone_cnt = 0 THEN NULL
       ELSE round(r.completed_milestone_cnt::numeric / r.planned_milestone_cnt * 100, 1) END AS milestone_progress_rate,
  current_date AS as_of_date
FROM t
JOIN rolled r ON r.task_no = t.task_no
JOIN desc_flags f ON f.task_no = t.task_no
JOIN contrib c ON c.task_no = t.task_no
