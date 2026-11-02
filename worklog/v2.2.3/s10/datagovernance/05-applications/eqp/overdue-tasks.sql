SELECT o.task_name AS "设备", o.item AS "逾期事项",
       to_char(o.due_date, 'YYYY-MM-DD') AS "应完成",
       o.delay_days AS "逾期天数", o.resp_unit AS "责任单位", o.resp_person AS "责任人"
FROM (
  SELECT m.display_order, m.milestone_seq AS item_seq, m.task_name,
         m.milestone_label AS item, m.plan_finish_date AS due_date,
         CURRENT_DATE - m.plan_finish_date AS delay_days, m.resp_unit, m.resp_person
  FROM public.biz_dwd_eqp_milestone m
  JOIN public.biz_ads_eqp_tracking_board b ON b.task_no = m.task_no
  WHERE m.is_required AND m.actual_finish_date IS NULL AND m.plan_finish_date < CURRENT_DATE
    [[AND m.root_task_no = {{rootDeviceNo}}]]
    [[AND m.resp_unit = {{respUnit}}]]
    [[AND b.health_label = {{healthLabel}}]]
  UNION ALL
  SELECT b.display_order, 99 AS item_seq, b.task_name,
         '后墙到期未验收' AS item, b.capability_deadline AS due_date,
         CURRENT_DATE - b.capability_deadline AS delay_days, b.resp_unit, b.resp_person
  FROM public.biz_ads_eqp_tracking_board b
  WHERE b.is_leaf AND b.capability_deadline < CURRENT_DATE AND b.accept_actual_date IS NULL
    AND NOT EXISTS (
      SELECT 1 FROM public.biz_dwd_eqp_milestone m
      WHERE m.task_no = b.task_no AND m.is_required
        AND m.actual_finish_date IS NULL AND m.plan_finish_date < CURRENT_DATE
    )
    [[AND b.root_task_no = {{rootDeviceNo}}]]
    [[AND b.resp_unit = {{respUnit}}]]
    [[AND b.health_label = {{healthLabel}}]]
) o
ORDER BY o.delay_days DESC, o.display_order, o.item_seq
