WITH period AS (
  SELECT {{dateFrom}}::date AS date_from, {{dateTo}}::date AS date_to
), counts AS (
  SELECT
    COUNT(*) FILTER (
      WHERE d.plan_date BETWEEN p.date_from AND p.date_to
        AND (d.is_on_time OR d.is_overdue_completed)
    ) AS period_completed,
    COUNT(*) FILTER (
      WHERE d.plan_date BETWEEN p.date_from AND p.date_to
        AND NOT d.is_pending_normal
    ) AS period_due,
    COUNT(*) FILTER (
      WHERE d.is_completed
        AND d.actual_date BETWEEN p.date_from AND p.date_to
        AND (d.plan_date < p.date_from OR d.plan_date > p.date_to)
    ) AS outside_completed
  FROM public.biz_dwd_project_node_v2 d
  CROSS JOIN period p
  WHERE (
    d.plan_date BETWEEN p.date_from AND p.date_to
    OR (d.is_completed AND d.actual_date BETWEEN p.date_from AND p.date_to)
  )
  [[AND d.dept = {{deptId}}]]
  [[AND d.project_no = {{projectNo}}]]
)
SELECT ROUND(
  (period_completed + outside_completed)::numeric
    / NULLIF(period_due + outside_completed, 0)::numeric * 100, 2
) AS "完成率"
FROM counts
