WITH agg AS (
  SELECT
    SUM(CASE WHEN d.is_incomplete AND d.is_milestone_node THEN 1 ELSE 0 END) AS incomplete_milestone_cnt,
    SUM(CASE WHEN d.is_milestone_node AND d.is_on_time THEN 1 ELSE 0 END) AS milestone_on_time_cnt,
    SUM(CASE WHEN d.is_milestone_node AND d.is_overdue_completed THEN 1 ELSE 0 END) AS milestone_overdue_completed_cnt
  FROM biz_dwd_project_node_v2 d
  WHERE d.plan_month >= to_char({{dateFrom}}::date, 'YYYY-MM')
    AND d.plan_month <= to_char({{dateTo}}::date, 'YYYY-MM')
  [[AND d.dept = {{deptId}}]]
  [[AND d.project_no = {{projectNo}}]]
)
SELECT CASE
  WHEN (incomplete_milestone_cnt + milestone_on_time_cnt + milestone_overdue_completed_cnt) = 0 THEN 0
  ELSE ROUND(
    (milestone_on_time_cnt + milestone_overdue_completed_cnt)::numeric
      / (incomplete_milestone_cnt + milestone_on_time_cnt + milestone_overdue_completed_cnt)::numeric * 100, 2)
END AS "里程碑完成率"
FROM agg
