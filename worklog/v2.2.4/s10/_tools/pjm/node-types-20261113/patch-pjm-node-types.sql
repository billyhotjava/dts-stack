-- 来自已交付 r3 的五段 compiled_code，已逐字校对当前未改变的下游源 SQL。
\set ON_ERROR_STOP on
BEGIN ISOLATION LEVEL REPEATABLE READ;
SET LOCAL lock_timeout='10s';
SET LOCAL statement_timeout='120s';
DO $$ BEGIN IF current_database()<>'biadmin' THEN RAISE EXCEPTION 'WRONG_DATABASE'; END IF; END $$;
CREATE TEMP TABLE _pjm_expected_types ON COMMIT DROP AS
SELECT node_type_id, code, label, is_general, is_important, is_major, is_milestone, severity_rank
FROM (
  VALUES
    ('node_type_general', '一般节点', '一般节点', true,  false, false, false, 1),
    ('node_type_important', '重要节点', '重要节点', false, true,  false, false, 2),
    ('node_type_major', '重大节点', '重大节点', false, false, true,  false, 3),
    ('node_type_milestone', '里程碑节点', '里程碑节点', false, false, false, true,  4),
    -- 新增独立类型：计入总节点和非一般节点，不归入原四类专属计数；严重程度暂未分级。
    ('node_type_temporary', '临时增加节点', '临时增加节点', false, false, false, false, 0),
    ('node_type_task_force', '突击队节点', '突击队节点', false, false, false, false, 0)
) AS t(node_type_id, code, label, is_general, is_important, is_major, is_milestone, severity_rank);
CREATE TEMP TABLE _pjm_expected_aliases ON COMMIT DROP AS
SELECT alias_raw, canonical_code
FROM (VALUES
  ('一般',        '一般节点'),
  ('一般节点',     '一般节点'),
  ('重要',        '重要节点'),
  ('重要节点',     '重要节点'),
  ('重大',        '重大节点'),
  ('重大节点',     '重大节点'),
  ('里程碑',       '里程碑节点'),
  ('里程碑节点',   '里程碑节点'),
  ('临时增加',     '临时增加节点'),
  ('临时增加节点', '临时增加节点'),
  ('突击队',       '突击队节点'),
  ('突击队节点',   '突击队节点')
) AS t(alias_raw, canonical_code);
CREATE TEMP TABLE _pjm_columns(model text,column_name text,data_type text) ON COMMIT DROP;
INSERT INTO _pjm_columns VALUES
('dim_node_type_v2','node_type_id','text'),
('dim_node_type_v2','code','text'),
('dim_node_type_v2','label','text'),
('dim_node_type_v2','is_general','boolean'),
('dim_node_type_v2','is_important','boolean'),
('dim_node_type_v2','is_major','boolean'),
('dim_node_type_v2','is_milestone','boolean'),
('dim_node_type_v2','severity_rank','integer'),
('dim_node_type_alias','alias_raw','text'),
('dim_node_type_alias','canonical_code','text'),
('biz_dwd_project_node_v2','node_id','text'),
('biz_dwd_project_node_v2','source_row_id','bigint'),
('biz_dwd_project_node_v2','source_table','text'),
('biz_dwd_project_node_v2','source_system','text'),
('biz_dwd_project_node_v2','source_imported_at','timestamp without time zone'),
('biz_dwd_project_node_v2','project_no','text'),
('biz_dwd_project_node_v2','subsystem','text'),
('biz_dwd_project_node_v2','node_task','text'),
('biz_dwd_project_node_v2','owner','text'),
('biz_dwd_project_node_v2','dept','text'),
('biz_dwd_project_node_v2','dept_leader','text'),
('biz_dwd_project_node_v2','collab_dept','text'),
('biz_dwd_project_node_v2','supervisor_dept','text'),
('biz_dwd_project_node_v2','incomplete_reason','text'),
('biz_dwd_project_node_v2','risk_content','text'),
('biz_dwd_project_node_v2','delay_impact','text'),
('biz_dwd_project_node_v2','institute_leader','text'),
('biz_dwd_project_node_v2','project_manager','text'),
('biz_dwd_project_node_v2','filled_by','text'),
('biz_dwd_project_node_v2','highlight','text'),
('biz_dwd_project_node_v2','deliverable','text'),
('biz_dwd_project_node_v2','completion_status_raw','text'),
('biz_dwd_project_node_v2','completion_status','text'),
('biz_dwd_project_node_v2','completion_status_id','text'),
('biz_dwd_project_node_v2','completion_status_label','text'),
('biz_dwd_project_node_v2','is_completed','boolean'),
('biz_dwd_project_node_v2','is_on_time','boolean'),
('biz_dwd_project_node_v2','is_overdue_completed','boolean'),
('biz_dwd_project_node_v2','is_incomplete','boolean'),
('biz_dwd_project_node_v2','is_pending_normal','boolean'),
('biz_dwd_project_node_v2','is_abnormal_pending','boolean'),
('biz_dwd_project_node_v2','is_overdue_unchanged','boolean'),
('biz_dwd_project_node_v2','is_overdue_changed','boolean'),
('biz_dwd_project_node_v2','is_overdue_done_unchanged','boolean'),
('biz_dwd_project_node_v2','is_overdue_done_changed','boolean'),
('biz_dwd_project_node_v2','is_overdue_completed_effective','boolean'),
('biz_dwd_project_node_v2','is_overdue_incomplete_effective','boolean'),
('biz_dwd_project_node_v2','node_type_raw','text'),
('biz_dwd_project_node_v2','node_type','text'),
('biz_dwd_project_node_v2','node_type_id','text'),
('biz_dwd_project_node_v2','node_type_label','text'),
('biz_dwd_project_node_v2','is_general_node','boolean'),
('biz_dwd_project_node_v2','is_important_node','boolean'),
('biz_dwd_project_node_v2','is_major_node','boolean'),
('biz_dwd_project_node_v2','is_milestone_node','boolean'),
('biz_dwd_project_node_v2','risk_level_raw','text'),
('biz_dwd_project_node_v2','risk_level','text'),
('biz_dwd_project_node_v2','risk_level_id','text'),
('biz_dwd_project_node_v2','risk_level_label','text'),
('biz_dwd_project_node_v2','is_high_risk','boolean'),
('biz_dwd_project_node_v2','is_mid_risk','boolean'),
('biz_dwd_project_node_v2','is_low_risk','boolean'),
('biz_dwd_project_node_v2','data_source','text'),
('biz_dwd_project_node_v2','delay_applied_raw','text'),
('biz_dwd_project_node_v2','delay_applied','text'),
('biz_dwd_project_node_v2','plan_date_raw','text'),
('biz_dwd_project_node_v2','plan_start_date','date'),
('biz_dwd_project_node_v2','plan_date','date'),
('biz_dwd_project_node_v2','actual_start_date','date'),
('biz_dwd_project_node_v2','actual_date','date'),
('biz_dwd_project_node_v2','delay_expected_date','date'),
('biz_dwd_project_node_v2','original_plan_date','date'),
('biz_dwd_project_node_v2','last_update_time','date'),
('biz_dwd_project_node_v2','plan_week','integer'),
('biz_dwd_project_node_v2','actual_week','integer'),
('biz_dwd_project_node_v2','last_update_week','integer'),
('biz_dwd_project_node_v2','plan_year','integer'),
('biz_dwd_project_node_v2','plan_quarter','integer'),
('biz_dwd_project_node_v2','plan_month','text'),
('biz_dwd_project_node_v2','actual_year','integer'),
('biz_dwd_project_node_v2','actual_month','text'),
('biz_dwd_project_node_v2','last_update_month','text'),
('biz_dwd_project_node_v2','as_of_date','date'),
('biz_dwd_project_node_v2','as_of_month','text'),
('biz_dwd_project_node_v2','delay_days','integer'),
('biz_dwd_project_node_v2','is_due','boolean'),
('biz_dwd_project_node_v2','etl_time','timestamp without time zone'),
('biz_dws_progress_monthly_v2','plan_year','integer'),
('biz_dws_progress_monthly_v2','plan_quarter','integer'),
('biz_dws_progress_monthly_v2','plan_month','text'),
('biz_dws_progress_monthly_v2','project_no','text'),
('biz_dws_progress_monthly_v2','total_cnt','bigint'),
('biz_dws_progress_monthly_v2','pending_normal_cnt','bigint'),
('biz_dws_progress_monthly_v2','due_cnt','bigint'),
('biz_dws_progress_monthly_v2','outside_completed_cnt','bigint'),
('biz_dws_progress_monthly_v2','incomplete_cnt','bigint'),
('biz_dws_progress_monthly_v2','on_time_cnt','bigint'),
('biz_dws_progress_monthly_v2','overdue_completed_cnt','bigint'),
('biz_dws_progress_monthly_v2','overdue_completed_unchanged_cnt','bigint'),
('biz_dws_progress_monthly_v2','completed_total_cnt','bigint'),
('biz_dws_progress_monthly_v2','abnormal_pending_non_general_cnt','bigint'),
('biz_dws_progress_monthly_v2','overdue_incomplete_unchanged_non_general_cnt','bigint'),
('biz_dws_progress_monthly_v2','overdue_incomplete_changed_non_general_cnt','bigint'),
('biz_dws_progress_monthly_v2','overdue_completed_unchanged_non_general_cnt','bigint'),
('biz_dws_progress_monthly_v2','incomplete_high_risk_cnt','bigint'),
('biz_dws_progress_monthly_v2','incomplete_mid_risk_cnt','bigint'),
('biz_dws_progress_monthly_v2','incomplete_milestone_cnt','bigint'),
('biz_dws_progress_monthly_v2','incomplete_major_cnt','bigint'),
('biz_dws_progress_monthly_v2','incomplete_important_cnt','bigint'),
('biz_dws_progress_monthly_v2','milestone_on_time_cnt','bigint'),
('biz_dws_progress_monthly_v2','milestone_overdue_completed_cnt','bigint'),
('biz_dws_progress_monthly_v2','milestone_pending_cnt','bigint'),
('biz_dws_progress_monthly_v2','high_risk_cnt','bigint'),
('biz_dws_progress_monthly_v2','mid_risk_cnt','bigint'),
('biz_dws_progress_monthly_v2','milestone_total_cnt','bigint'),
('biz_dws_progress_monthly_v2','major_total_cnt','bigint'),
('biz_dws_progress_monthly_v2','important_total_cnt','bigint'),
('biz_dws_progress_monthly_v2','on_time_cnt_v2','bigint'),
('biz_dws_progress_monthly_v2','pending_normal_cnt_v2','bigint'),
('biz_dws_progress_monthly_v2','overdue_completed_effective_cnt','bigint'),
('biz_dws_progress_monthly_v2','overdue_incomplete_effective_cnt','bigint'),
('biz_ads_progress_kpi_v2','plan_year','integer'),
('biz_ads_progress_kpi_v2','plan_month','text'),
('biz_ads_progress_kpi_v2','project_total_cnt','bigint'),
('biz_ads_progress_kpi_v2','project_active_cnt','bigint'),
('biz_ads_progress_kpi_v2','project_delay_cnt','bigint'),
('biz_ads_progress_kpi_v2','total_cnt','numeric'),
('biz_ads_progress_kpi_v2','pending_normal_cnt','numeric'),
('biz_ads_progress_kpi_v2','due_cnt','numeric'),
('biz_ads_progress_kpi_v2','outside_completed_cnt','numeric'),
('biz_ads_progress_kpi_v2','incomplete_cnt','numeric'),
('biz_ads_progress_kpi_v2','on_time_cnt','numeric'),
('biz_ads_progress_kpi_v2','overdue_completed_cnt','numeric'),
('biz_ads_progress_kpi_v2','overdue_completed_unchanged_cnt','numeric'),
('biz_ads_progress_kpi_v2','completed_total_cnt','numeric'),
('biz_ads_progress_kpi_v2','completion_rate','numeric'),
('biz_ads_progress_kpi_v2','on_time_rate','numeric'),
('biz_ads_progress_kpi_v2','overdue_completion_rate','numeric'),
('biz_ads_progress_kpi_v2','abnormal_pending_non_general_cnt','numeric'),
('biz_ads_progress_kpi_v2','overdue_incomplete_unchanged_non_general_cnt','numeric'),
('biz_ads_progress_kpi_v2','overdue_incomplete_changed_non_general_cnt','numeric'),
('biz_ads_progress_kpi_v2','overdue_completed_unchanged_non_general_cnt','numeric'),
('biz_ads_progress_kpi_v2','abnormal_rate_numerator','numeric'),
('biz_ads_progress_kpi_v2','overdue_rate_numerator','numeric'),
('biz_ads_progress_kpi_v2','abnormal_rate','numeric'),
('biz_ads_progress_kpi_v2','overdue_rate','numeric'),
('biz_ads_progress_kpi_v2','incomplete_high_risk_cnt','numeric'),
('biz_ads_progress_kpi_v2','incomplete_mid_risk_cnt','numeric'),
('biz_ads_progress_kpi_v2','incomplete_milestone_cnt','numeric'),
('biz_ads_progress_kpi_v2','incomplete_major_cnt','numeric'),
('biz_ads_progress_kpi_v2','incomplete_important_cnt','numeric'),
('biz_ads_progress_kpi_v2','milestone_on_time_cnt','numeric'),
('biz_ads_progress_kpi_v2','milestone_overdue_completed_cnt','numeric'),
('biz_ads_progress_kpi_v2','milestone_pending_cnt','numeric'),
('biz_ads_progress_kpi_v2','milestone_completion_rate','numeric'),
('biz_ads_progress_kpi_v2','high_risk_cnt','numeric'),
('biz_ads_progress_kpi_v2','mid_risk_cnt','numeric'),
('biz_ads_progress_kpi_v2','milestone_total_cnt','numeric'),
('biz_ads_progress_kpi_v2','major_total_cnt','numeric'),
('biz_ads_progress_kpi_v2','important_total_cnt','numeric'),
('biz_ads_progress_kpi_v2','milestone_on_time_rate','numeric'),
('biz_ads_progress_kpi_v2','milestone_overdue_rate','numeric'),
('biz_ads_progress_derived_v2','plan_year','integer'),
('biz_ads_progress_derived_v2','plan_month','text'),
('biz_ads_progress_derived_v2','pjm_prog_on_time_rate','numeric'),
('biz_ads_progress_derived_v2','pjm_prog_overdue_rate','numeric'),
('biz_ads_progress_derived_v2','pjm_prog_abnormal_rate','numeric'),
('biz_ads_progress_derived_v2','pjm_prog_milestone_on_time_rate','numeric'),
('biz_ads_progress_derived_v2','pjm_prog_high_risk_incomplete_ratio','numeric'),
('biz_ads_progress_derived_v2','pjm_prog_health_score','numeric'),
('biz_ads_progress_derived_v2','warn_on_time_rate','boolean'),
('biz_ads_progress_derived_v2','warn_overdue_rate','boolean'),
('biz_ads_progress_derived_v2','warn_milestone_rate','boolean'),
('biz_ads_composite_derived_v2','period_year','integer'),
('biz_ads_composite_derived_v2','period_month','text'),
('biz_ads_composite_derived_v2','pjm_prog_health_score','numeric'),
('biz_ads_composite_derived_v2','pjm_qual_health_score','numeric'),
('biz_ads_composite_derived_v2','pjm_tech_health_score','numeric'),
('biz_ads_composite_derived_v2','pjm_composite_health','numeric'),
('biz_ads_composite_derived_v2','pjm_risk_warning_index','numeric'),
('biz_ads_composite_derived_v2','health_warning_level','text'),
('biz_ads_composite_derived_v2','risk_warning_level','text');
DO $$ DECLARE name text; BEGIN
 FOR name IN SELECT DISTINCT model FROM _pjm_columns LOOP
  IF NOT EXISTS(SELECT 1 FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
   WHERE n.nspname='public' AND c.relname=name AND c.relkind='r')
  THEN RAISE EXCEPTION 'TARGET_TABLE_REQUIRED: % must already be an ordinary table',name; END IF;
 END LOOP;
END $$;
\if :pjm_apply
LOCK TABLE public.dim_node_type_v2,public.dim_node_type_alias,
 public.biz_dwd_project_node_v2,public.biz_dws_progress_monthly_v2,
 public.biz_ads_progress_kpi_v2,public.biz_ads_progress_derived_v2,
 public.biz_ads_composite_derived_v2 IN SHARE ROW EXCLUSIVE MODE;
\endif
DO $$ DECLARE problem text; BEGIN
 SELECT e.model||'.'||e.column_name INTO problem FROM _pjm_columns e
 LEFT JOIN pg_attribute a ON a.attrelid=to_regclass('public.'||e.model)
  AND a.attname=e.column_name AND a.attnum>0 AND NOT a.attisdropped
 WHERE a.attname IS NULL OR format_type(a.atttypid,a.atttypmod)<>e.data_type LIMIT 1;
 IF problem IS NOT NULL THEN RAISE EXCEPTION 'TARGET_SCHEMA_MISMATCH: %',problem; END IF;
 IF EXISTS(SELECT 1 FROM (SELECT DISTINCT model FROM _pjm_columns) t
 WHERE (SELECT count(*) FROM pg_attribute a WHERE a.attrelid=to_regclass('public.'||t.model)
 AND a.attnum>0 AND NOT a.attisdropped)<>(SELECT count(*) FROM _pjm_columns e WHERE e.model=t.model))
 THEN RAISE EXCEPTION 'TARGET_SCHEMA_MISMATCH: extra columns'; END IF;
 IF EXISTS(SELECT 1 FROM public.dim_node_type_v2 GROUP BY node_type_id HAVING count(*)>1)
 OR EXISTS(SELECT 1 FROM public.dim_node_type_v2 GROUP BY code HAVING count(*)>1)
 OR EXISTS(SELECT 1 FROM public.dim_node_type_alias GROUP BY alias_raw HAVING count(*)>1)
 THEN RAISE EXCEPTION 'DUPLICATE_DICTIONARY_KEY'; END IF;
 IF EXISTS(SELECT 1 FROM public.dim_node_type_v2 d JOIN _pjm_expected_types e
 ON d.node_type_id=e.node_type_id OR d.code=e.code WHERE to_jsonb(d) IS DISTINCT FROM to_jsonb(e))
 THEN RAISE EXCEPTION 'NODE_TYPE_CONFLICT'; END IF;
 IF (SELECT count(*) FROM public.dim_node_type_v2 d JOIN _pjm_expected_types e USING(node_type_id)
 WHERE e.node_type_id NOT IN('node_type_temporary','node_type_task_force'))<>4
 THEN RAISE EXCEPTION 'BASE_DICTIONARY_REQUIRED: build original four types first'; END IF;
 IF EXISTS(SELECT 1 FROM public.dim_node_type_alias a JOIN _pjm_expected_aliases e USING(alias_raw)
 WHERE a.canonical_code IS DISTINCT FROM e.canonical_code)
 THEN RAISE EXCEPTION 'ALIAS_CONFLICT'; END IF;
 IF NOT EXISTS(SELECT 1 FROM public.stg_pm__project_subject_domain_v2
 WHERE project_no IS NOT NULL AND plan_date IS NOT NULL)
 THEN RAISE EXCEPTION 'ODS_DATA_REQUIRED: old results have been preserved'; END IF;
END $$;
SELECT '待补类型='||count(*) FROM _pjm_expected_types e WHERE NOT EXISTS(
 SELECT 1 FROM public.dim_node_type_v2 d WHERE d.node_type_id=e.node_type_id);
SELECT '待补映射='||count(*) FROM _pjm_expected_aliases e WHERE NOT EXISTS(
 SELECT 1 FROM public.dim_node_type_alias a WHERE a.alias_raw=e.alias_raw);
\if :pjm_apply
INSERT INTO public.dim_node_type_v2(node_type_id,code,label,is_general,is_important,is_major,is_milestone,severity_rank)
 SELECT node_type_id,code,label,is_general,is_important,is_major,is_milestone,severity_rank FROM _pjm_expected_types e
 WHERE NOT EXISTS(SELECT 1 FROM public.dim_node_type_v2 d WHERE d.node_type_id=e.node_type_id);
INSERT INTO public.dim_node_type_alias(alias_raw,canonical_code)
 SELECT alias_raw,canonical_code FROM _pjm_expected_aliases e
 WHERE NOT EXISTS(SELECT 1 FROM public.dim_node_type_alias a WHERE a.alias_raw=e.alias_raw);

-- biz_dwd_project_node_v2
CREATE TEMP TABLE _pjm_result_0 ON COMMIT DROP AS
WITH stg AS (
  SELECT * FROM "biadmin"."public"."stg_pm__project_subject_domain_v2"
  WHERE project_no IS NOT NULL
    AND plan_date IS NOT NULL
),
normalized AS (
  SELECT
    s.*,
    s.completion_status_raw AS completion_status,
    nta.canonical_code AS node_type,
    rla.canonical_code AS risk_level,
    ba.canonical_code AS delay_applied
  FROM stg s
  LEFT JOIN "biadmin"."public"."dim_node_type_alias" nta
    ON nta.alias_raw = s.node_type_raw
  LEFT JOIN "biadmin"."public"."dim_risk_level_alias" rla
    ON rla.alias_raw = s.risk_level_raw
  LEFT JOIN "biadmin"."public"."dim_boolean_alias" ba
    ON ba.alias_raw = upper(s.delay_applied_raw)
),
derived AS (
  SELECT
    n.*,
    to_char(n.plan_date, 'YYYY-MM') AS plan_month,
    to_char(n.actual_date, 'YYYY-MM') AS actual_month,
    to_char(n.last_update_time, 'YYYY-MM') AS last_update_month,
    EXTRACT(YEAR FROM n.plan_date)::int AS plan_year,
    EXTRACT(QUARTER FROM n.plan_date)::int AS plan_quarter,
    EXTRACT(YEAR FROM n.actual_date)::int AS actual_year,
    COALESCE(n.last_update_time, current_date) AS as_of_date,
    CASE
      WHEN n.actual_date IS NOT NULL
        THEN (n.actual_date - n.plan_date)::int
      WHEN n.plan_date < COALESCE(n.last_update_time, current_date)
        THEN (COALESCE(n.last_update_time, current_date) - n.plan_date)::int
    END AS delay_days,
    (n.plan_date <= COALESCE(n.last_update_time, current_date)) AS is_due
  FROM normalized n
)

SELECT
  concat('project_node:', d.source_row_id) AS node_id,

  d.source_row_id,
  d.source_table,
  d.source_system,
  d.imported_at AS source_imported_at,

  d.project_no,
  d.subsystem,
  d.node_task,
  d.owner,
  d.dept,
  d.dept_leader,
  d.collab_dept,
  d.supervisor_dept,
  d.incomplete_reason,
  d.risk_content,
  d.delay_impact,
  d.institute_leader,
  d.project_manager,
  d.filled_by,
  d.highlight,
  d.deliverable,

  d.completion_status_raw,
  d.completion_status,
  cs.completion_status_id,
  cs.label AS completion_status_label,
  COALESCE(cs.is_completed, false) AS is_completed,
  COALESCE(cs.is_on_time, false) AS is_on_time,
  COALESCE(cs.is_overdue_completed, false) AS is_overdue_completed,
  COALESCE(cs.is_incomplete, false) AS is_incomplete,
  COALESCE(cs.is_pending_normal, false) AS is_pending_normal,
  COALESCE(cs.is_abnormal_pending, false) AS is_abnormal_pending,
  COALESCE(cs.is_overdue_unchanged, false) AS is_overdue_unchanged,
  COALESCE(cs.is_overdue_changed, false) AS is_overdue_changed,
  COALESCE(cs.is_overdue_done_unchanged, false) AS is_overdue_done_unchanged,
  COALESCE(cs.is_overdue_done_changed, false) AS is_overdue_done_changed,
  COALESCE(cs.is_overdue_completed_effective, false) AS is_overdue_completed_effective,
  COALESCE(cs.is_overdue_incomplete_effective, false) AS is_overdue_incomplete_effective,

  d.node_type_raw,
  d.node_type,
  nt.node_type_id,
  nt.label AS node_type_label,
  COALESCE(nt.is_general, false) AS is_general_node,
  COALESCE(nt.is_important, false) AS is_important_node,
  COALESCE(nt.is_major, false) AS is_major_node,
  COALESCE(nt.is_milestone, false) AS is_milestone_node,

  d.risk_level_raw,
  d.risk_level,
  rl.risk_level_id,
  rl.label AS risk_level_label,
  COALESCE(rl.is_high, false) AS is_high_risk,
  COALESCE(rl.is_mid, false) AS is_mid_risk,
  COALESCE(rl.is_low, false) AS is_low_risk,

  d.data_source,
  d.delay_applied_raw,
  COALESCE(d.delay_applied, d.delay_applied_raw) AS delay_applied,

  d.plan_date_raw,
  d.plan_start_date,
  d.plan_date,
  d.actual_start_date,
  d.actual_date,
  d.delay_expected_date,
  d.original_plan_date,
  d.last_update_time,

  d.plan_week,
  d.actual_week,
  d.last_update_week,

  d.plan_year,
  d.plan_quarter,
  d.plan_month,
  d.actual_year,
  d.actual_month,
  d.last_update_month,
  d.as_of_date,
  to_char(d.as_of_date, 'YYYY-MM') AS as_of_month,

  d.delay_days,
  d.is_due,

  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM derived d
LEFT JOIN "biadmin"."public"."dim_completion_status_v2" cs
  ON cs.code = d.completion_status
LEFT JOIN "biadmin"."public"."dim_node_type_v2" nt
  ON nt.code = d.node_type
LEFT JOIN "biadmin"."public"."dim_risk_level_v2" rl
  ON rl.code = d.risk_level;
DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM _pjm_result_0) THEN RAISE EXCEPTION 'EMPTY_RESULT: biz_dwd_project_node_v2'; END IF; END $$;
DELETE FROM public.biz_dwd_project_node_v2;
INSERT INTO public.biz_dwd_project_node_v2("node_id","source_row_id","source_table","source_system","source_imported_at","project_no","subsystem","node_task","owner","dept","dept_leader","collab_dept","supervisor_dept","incomplete_reason","risk_content","delay_impact","institute_leader","project_manager","filled_by","highlight","deliverable","completion_status_raw","completion_status","completion_status_id","completion_status_label","is_completed","is_on_time","is_overdue_completed","is_incomplete","is_pending_normal","is_abnormal_pending","is_overdue_unchanged","is_overdue_changed","is_overdue_done_unchanged","is_overdue_done_changed","is_overdue_completed_effective","is_overdue_incomplete_effective","node_type_raw","node_type","node_type_id","node_type_label","is_general_node","is_important_node","is_major_node","is_milestone_node","risk_level_raw","risk_level","risk_level_id","risk_level_label","is_high_risk","is_mid_risk","is_low_risk","data_source","delay_applied_raw","delay_applied","plan_date_raw","plan_start_date","plan_date","actual_start_date","actual_date","delay_expected_date","original_plan_date","last_update_time","plan_week","actual_week","last_update_week","plan_year","plan_quarter","plan_month","actual_year","actual_month","last_update_month","as_of_date","as_of_month","delay_days","is_due","etl_time") SELECT "node_id","source_row_id","source_table","source_system","source_imported_at","project_no","subsystem","node_task","owner","dept","dept_leader","collab_dept","supervisor_dept","incomplete_reason","risk_content","delay_impact","institute_leader","project_manager","filled_by","highlight","deliverable","completion_status_raw","completion_status","completion_status_id","completion_status_label","is_completed","is_on_time","is_overdue_completed","is_incomplete","is_pending_normal","is_abnormal_pending","is_overdue_unchanged","is_overdue_changed","is_overdue_done_unchanged","is_overdue_done_changed","is_overdue_completed_effective","is_overdue_incomplete_effective","node_type_raw","node_type","node_type_id","node_type_label","is_general_node","is_important_node","is_major_node","is_milestone_node","risk_level_raw","risk_level","risk_level_id","risk_level_label","is_high_risk","is_mid_risk","is_low_risk","data_source","delay_applied_raw","delay_applied","plan_date_raw","plan_start_date","plan_date","actual_start_date","actual_date","delay_expected_date","original_plan_date","last_update_time","plan_week","actual_week","last_update_week","plan_year","plan_quarter","plan_month","actual_year","actual_month","last_update_month","as_of_date","as_of_month","delay_days","is_due","etl_time" FROM _pjm_result_0;
SELECT 'biz_dwd_project_node_v2 重算行数='||count(*) FROM public.biz_dwd_project_node_v2;

-- biz_dws_progress_monthly_v2
CREATE TEMP TABLE _pjm_result_1 ON COMMIT DROP AS
-- 进度域月度汇总：对齐原始指标大表 #1-33
-- 粒度: project_no × plan_month
-- 存储分子/分母原始值，支持跨月 SUM(分子)/SUM(分母) 重算比率

WITH base AS (
  SELECT * FROM "biadmin"."public"."biz_dwd_project_node_v2"
  WHERE plan_month IS NOT NULL
),

-- 周期内节点统计 (#1-11)
period_stats AS (
  SELECT
    plan_year,
    plan_quarter,
    plan_month,
    project_no,

    -- #1 项目本周期节点总数
    COUNT(*)                                                                         AS total_cnt,
    -- #2 正常待完成
    SUM(CASE WHEN is_pending_normal THEN 1 ELSE 0 END)                               AS pending_normal_cnt,
    -- #3 已到时间节点总数 = 总数 - 正常待完成
    COUNT(*) - SUM(CASE WHEN is_pending_normal THEN 1 ELSE 0 END)                    AS due_cnt,
    -- #5 未完成总数
    SUM(CASE WHEN is_incomplete THEN 1 ELSE 0 END)                                   AS incomplete_cnt,
    -- #6 按时完成数
    SUM(CASE WHEN is_on_time THEN 1 ELSE 0 END)                                      AS on_time_cnt,
    -- #7 超期完成数
    SUM(CASE WHEN is_overdue_completed THEN 1 ELSE 0 END)                            AS overdue_completed_cnt,
    -- 超期已完成未变更
    SUM(CASE WHEN is_overdue_done_unchanged THEN 1 ELSE 0 END)                       AS overdue_completed_unchanged_cnt,

    -- #12 不正常待变更（排除一般节点）
    SUM(CASE WHEN is_abnormal_pending AND NOT is_general_node
             THEN 1 ELSE 0 END)                                                      AS abnormal_pending_non_general_cnt,
    -- #13 超期未完成未变更（排除一般节点）
    SUM(CASE WHEN is_overdue_unchanged AND NOT is_general_node
             THEN 1 ELSE 0 END)                                                      AS overdue_incomplete_unchanged_non_general_cnt,
    -- #14 超期未完成已变更（排除一般节点）
    SUM(CASE WHEN is_overdue_changed AND NOT is_general_node
             THEN 1 ELSE 0 END)                                                      AS overdue_incomplete_changed_non_general_cnt,
    -- #15 超期已完成未变更（排除一般节点）
    SUM(CASE WHEN is_overdue_done_unchanged AND NOT is_general_node
             THEN 1 ELSE 0 END)                                                      AS overdue_completed_unchanged_non_general_cnt,

    -- #18-22 未完成节点按风险/类型分类（字典派生布尔）
    SUM(CASE WHEN is_incomplete AND is_high_risk      THEN 1 ELSE 0 END)             AS incomplete_high_risk_cnt,
    SUM(CASE WHEN is_incomplete AND is_mid_risk       THEN 1 ELSE 0 END)             AS incomplete_mid_risk_cnt,
    SUM(CASE WHEN is_incomplete AND is_milestone_node THEN 1 ELSE 0 END)             AS incomplete_milestone_cnt,
    SUM(CASE WHEN is_incomplete AND is_major_node     THEN 1 ELSE 0 END)             AS incomplete_major_cnt,
    SUM(CASE WHEN is_incomplete AND is_important_node THEN 1 ELSE 0 END)             AS incomplete_important_cnt,

    -- #23-25 里程碑节点完成情况
    SUM(CASE WHEN is_milestone_node AND is_on_time THEN 1 ELSE 0 END)                AS milestone_on_time_cnt,
    SUM(CASE WHEN is_milestone_node AND is_overdue_completed THEN 1 ELSE 0 END)      AS milestone_overdue_completed_cnt,
    SUM(CASE WHEN is_milestone_node AND is_pending_normal THEN 1 ELSE 0 END)         AS milestone_pending_cnt,

    -- 业务 4 大分类（gpmc-overview-v4 口径：不正常待变更合并入"超期未完成"）
    SUM(CASE WHEN is_on_time                      THEN 1 ELSE 0 END)                 AS on_time_cnt_v2,
    SUM(CASE WHEN is_pending_normal               THEN 1 ELSE 0 END)                 AS pending_normal_cnt_v2,
    SUM(CASE WHEN is_overdue_completed_effective  THEN 1 ELSE 0 END)                 AS overdue_completed_effective_cnt,
    SUM(CASE WHEN is_overdue_incomplete_effective THEN 1 ELSE 0 END)                 AS overdue_incomplete_effective_cnt,

    -- #27-28 风险节点数（全量）
    SUM(CASE WHEN is_high_risk THEN 1 ELSE 0 END)                                    AS high_risk_cnt,
    SUM(CASE WHEN is_mid_risk  THEN 1 ELSE 0 END)                                    AS mid_risk_cnt,

    -- #29-31 各类型节点总数
    SUM(CASE WHEN is_milestone_node THEN 1 ELSE 0 END)                               AS milestone_total_cnt,
    SUM(CASE WHEN is_major_node     THEN 1 ELSE 0 END)                               AS major_total_cnt,
    SUM(CASE WHEN is_important_node THEN 1 ELSE 0 END)                               AS important_total_cnt

  FROM base
  GROUP BY plan_year, plan_quarter, plan_month, project_no
),

-- #4 周期以外完成节点（actual_month 在本月但 plan_month 不在本月）
outside_completed AS (
  SELECT
    actual_year  AS plan_year,
    actual_month AS plan_month,
    project_no,
    COUNT(*)     AS outside_completed_cnt
  FROM base
  WHERE is_completed = true
    AND actual_month IS NOT NULL
    AND (plan_year != actual_year OR plan_month != actual_month)
  GROUP BY actual_year, actual_month, project_no
)

SELECT
  COALESCE(p.plan_year, oc.plan_year) AS plan_year,
  COALESCE(p.plan_quarter, EXTRACT(QUARTER FROM to_date(oc.plan_month || '-01', 'YYYY-MM-DD'))::int) AS plan_quarter,
  COALESCE(p.plan_month, oc.plan_month) AS plan_month,
  COALESCE(p.project_no, oc.project_no) AS project_no,

  -- 周期内指标 (#1-7)
  COALESCE(p.total_cnt, 0) AS total_cnt,
  COALESCE(p.pending_normal_cnt, 0) AS pending_normal_cnt,
  COALESCE(p.due_cnt, 0) AS due_cnt,
  COALESCE(oc.outside_completed_cnt, 0)                                    AS outside_completed_cnt,
  COALESCE(p.incomplete_cnt, 0) AS incomplete_cnt,
  COALESCE(p.on_time_cnt, 0) AS on_time_cnt,
  COALESCE(p.overdue_completed_cnt, 0) AS overdue_completed_cnt,
  COALESCE(p.overdue_completed_unchanged_cnt, 0) AS overdue_completed_unchanged_cnt,

  -- #8 完成总数（含周期外）
  (COALESCE(p.on_time_cnt, 0) + COALESCE(p.overdue_completed_cnt, 0) + COALESCE(oc.outside_completed_cnt, 0)) AS completed_total_cnt,

  -- 排除一般节点 (#12-15)
  COALESCE(p.abnormal_pending_non_general_cnt, 0) AS abnormal_pending_non_general_cnt,
  COALESCE(p.overdue_incomplete_unchanged_non_general_cnt, 0) AS overdue_incomplete_unchanged_non_general_cnt,
  COALESCE(p.overdue_incomplete_changed_non_general_cnt, 0) AS overdue_incomplete_changed_non_general_cnt,
  COALESCE(p.overdue_completed_unchanged_non_general_cnt, 0) AS overdue_completed_unchanged_non_general_cnt,

  -- 未完成风险/类型分类 (#18-22)
  COALESCE(p.incomplete_high_risk_cnt, 0) AS incomplete_high_risk_cnt,
  COALESCE(p.incomplete_mid_risk_cnt, 0) AS incomplete_mid_risk_cnt,
  COALESCE(p.incomplete_milestone_cnt, 0) AS incomplete_milestone_cnt,
  COALESCE(p.incomplete_major_cnt, 0) AS incomplete_major_cnt,
  COALESCE(p.incomplete_important_cnt, 0) AS incomplete_important_cnt,

  -- 里程碑统计 (#23-25)
  COALESCE(p.milestone_on_time_cnt, 0) AS milestone_on_time_cnt,
  COALESCE(p.milestone_overdue_completed_cnt, 0) AS milestone_overdue_completed_cnt,
  COALESCE(p.milestone_pending_cnt, 0) AS milestone_pending_cnt,

  -- 风险节点 (#27-28)
  COALESCE(p.high_risk_cnt, 0) AS high_risk_cnt,
  COALESCE(p.mid_risk_cnt, 0) AS mid_risk_cnt,

  -- 节点类型总数 (#29-31)
  COALESCE(p.milestone_total_cnt, 0) AS milestone_total_cnt,
  COALESCE(p.major_total_cnt, 0) AS major_total_cnt,
  COALESCE(p.important_total_cnt, 0) AS important_total_cnt,

  -- 业务 4 大分类（对齐 gpmc-overview-v4 口径）
  COALESCE(p.on_time_cnt_v2, 0) AS on_time_cnt_v2,
  COALESCE(p.pending_normal_cnt_v2, 0) AS pending_normal_cnt_v2,
  COALESCE(p.overdue_completed_effective_cnt, 0) AS overdue_completed_effective_cnt,
  COALESCE(p.overdue_incomplete_effective_cnt, 0) AS overdue_incomplete_effective_cnt

-- 保留仅有周期外完成记录的项目月份；该月份的计划类计数为 0。
FROM period_stats p
FULL OUTER JOIN outside_completed oc
  ON oc.plan_year = p.plan_year
 AND oc.plan_month = p.plan_month
 AND oc.project_no = p.project_no;
DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM _pjm_result_1) THEN RAISE EXCEPTION 'EMPTY_RESULT: biz_dws_progress_monthly_v2'; END IF; END $$;
DELETE FROM public.biz_dws_progress_monthly_v2;
INSERT INTO public.biz_dws_progress_monthly_v2("plan_year","plan_quarter","plan_month","project_no","total_cnt","pending_normal_cnt","due_cnt","outside_completed_cnt","incomplete_cnt","on_time_cnt","overdue_completed_cnt","overdue_completed_unchanged_cnt","completed_total_cnt","abnormal_pending_non_general_cnt","overdue_incomplete_unchanged_non_general_cnt","overdue_incomplete_changed_non_general_cnt","overdue_completed_unchanged_non_general_cnt","incomplete_high_risk_cnt","incomplete_mid_risk_cnt","incomplete_milestone_cnt","incomplete_major_cnt","incomplete_important_cnt","milestone_on_time_cnt","milestone_overdue_completed_cnt","milestone_pending_cnt","high_risk_cnt","mid_risk_cnt","milestone_total_cnt","major_total_cnt","important_total_cnt","on_time_cnt_v2","pending_normal_cnt_v2","overdue_completed_effective_cnt","overdue_incomplete_effective_cnt") SELECT "plan_year","plan_quarter","plan_month","project_no","total_cnt","pending_normal_cnt","due_cnt","outside_completed_cnt","incomplete_cnt","on_time_cnt","overdue_completed_cnt","overdue_completed_unchanged_cnt","completed_total_cnt","abnormal_pending_non_general_cnt","overdue_incomplete_unchanged_non_general_cnt","overdue_incomplete_changed_non_general_cnt","overdue_completed_unchanged_non_general_cnt","incomplete_high_risk_cnt","incomplete_mid_risk_cnt","incomplete_milestone_cnt","incomplete_major_cnt","incomplete_important_cnt","milestone_on_time_cnt","milestone_overdue_completed_cnt","milestone_pending_cnt","high_risk_cnt","mid_risk_cnt","milestone_total_cnt","major_total_cnt","important_total_cnt","on_time_cnt_v2","pending_normal_cnt_v2","overdue_completed_effective_cnt","overdue_incomplete_effective_cnt" FROM _pjm_result_1;
SELECT 'biz_dws_progress_monthly_v2 重算行数='||count(*) FROM public.biz_dws_progress_monthly_v2;

-- biz_ads_progress_kpi_v2
CREATE TEMP TABLE _pjm_result_2 ON COMMIT DROP AS
-- 进度域原始指标 ADS：对齐原始指标大表 #1-33，并提供项目级看板计数
-- 粒度: plan_month（跨项目聚合）
-- 存储分子/分母，支持跨月 SUM 重算

SELECT
  s.plan_year,
  s.plan_month,

  -- 项目级看板计数：在月粒度内按稳定项目编号去重
  COUNT(DISTINCT s.project_no) AS project_total_cnt,
  COUNT(DISTINCT CASE
    WHEN s.incomplete_cnt > 0 THEN s.project_no
  END) AS project_active_cnt,
  COUNT(DISTINCT CASE
    WHEN (s.overdue_incomplete_unchanged_non_general_cnt
        + s.overdue_incomplete_changed_non_general_cnt) > 0
    THEN s.project_no
  END) AS project_delay_cnt,

  -- #1-7 周期内基础计数
  SUM(s.total_cnt)                           AS total_cnt,
  SUM(s.pending_normal_cnt)                  AS pending_normal_cnt,
  SUM(s.due_cnt)                             AS due_cnt,
  SUM(s.outside_completed_cnt)               AS outside_completed_cnt,
  SUM(s.incomplete_cnt)                      AS incomplete_cnt,
  SUM(s.on_time_cnt)                         AS on_time_cnt,
  SUM(s.overdue_completed_cnt)               AS overdue_completed_cnt,
  SUM(s.overdue_completed_unchanged_cnt)     AS overdue_completed_unchanged_cnt,

  -- #8 完成总数
  SUM(s.completed_total_cnt)                 AS completed_total_cnt,

  -- #9 完成百分比（分子/分母形式）
  CASE WHEN (SUM(s.due_cnt) + SUM(s.outside_completed_cnt)) = 0 THEN 0
       ELSE ROUND(SUM(s.completed_total_cnt)::numeric
                / (SUM(s.due_cnt) + SUM(s.outside_completed_cnt))::numeric, 4)
  END AS completion_rate,

  -- #10 按时完成百分比
  CASE WHEN (SUM(s.due_cnt) + SUM(s.outside_completed_cnt)) = 0 THEN 0
       ELSE ROUND(SUM(s.on_time_cnt)::numeric
                / (SUM(s.due_cnt) + SUM(s.outside_completed_cnt))::numeric, 4)
  END AS on_time_rate,

  -- #11 超期完成百分比
  CASE WHEN (SUM(s.total_cnt) + SUM(s.outside_completed_cnt)) = 0 THEN 0
       ELSE ROUND((SUM(s.overdue_completed_cnt) + SUM(s.outside_completed_cnt))::numeric
                / (SUM(s.total_cnt) + SUM(s.outside_completed_cnt))::numeric, 4)
  END AS overdue_completion_rate,

  -- #12-15 排除一般节点
  SUM(s.abnormal_pending_non_general_cnt)                AS abnormal_pending_non_general_cnt,
  SUM(s.overdue_incomplete_unchanged_non_general_cnt)    AS overdue_incomplete_unchanged_non_general_cnt,
  SUM(s.overdue_incomplete_changed_non_general_cnt)      AS overdue_incomplete_changed_non_general_cnt,
  SUM(s.overdue_completed_unchanged_non_general_cnt)     AS overdue_completed_unchanged_non_general_cnt,

  -- #16 异常率分子（不正常待变更 + 超期未完成未变更）
  SUM(s.abnormal_pending_non_general_cnt)
    + SUM(s.overdue_incomplete_unchanged_non_general_cnt) AS abnormal_rate_numerator,
  -- #17 超期率分子（超期未完成未变更 + 超期未完成已变更）
  SUM(s.overdue_incomplete_unchanged_non_general_cnt)
    + SUM(s.overdue_incomplete_changed_non_general_cnt)   AS overdue_rate_numerator,

  -- #16-17 比率（分母 = due_cnt）
  CASE WHEN SUM(s.due_cnt) = 0 THEN 0
       ELSE ROUND((SUM(s.abnormal_pending_non_general_cnt)
                  + SUM(s.overdue_incomplete_unchanged_non_general_cnt))::numeric
                / SUM(s.due_cnt)::numeric, 4)
  END AS abnormal_rate,

  CASE WHEN SUM(s.due_cnt) = 0 THEN 0
       ELSE ROUND((SUM(s.overdue_incomplete_unchanged_non_general_cnt)
                  + SUM(s.overdue_incomplete_changed_non_general_cnt))::numeric
                / SUM(s.due_cnt)::numeric, 4)
  END AS overdue_rate,

  -- #18-22 未完成风险/类型分类
  SUM(s.incomplete_high_risk_cnt)            AS incomplete_high_risk_cnt,
  SUM(s.incomplete_mid_risk_cnt)             AS incomplete_mid_risk_cnt,
  SUM(s.incomplete_milestone_cnt)            AS incomplete_milestone_cnt,
  SUM(s.incomplete_major_cnt)                AS incomplete_major_cnt,
  SUM(s.incomplete_important_cnt)            AS incomplete_important_cnt,

  -- #23-25 里程碑完成情况
  SUM(s.milestone_on_time_cnt)               AS milestone_on_time_cnt,
  SUM(s.milestone_overdue_completed_cnt)     AS milestone_overdue_completed_cnt,
  SUM(s.milestone_pending_cnt)               AS milestone_pending_cnt,

  -- #26 里程碑完成总百分比
  CASE WHEN (SUM(s.incomplete_milestone_cnt) + SUM(s.milestone_on_time_cnt)
           + SUM(s.milestone_overdue_completed_cnt)) = 0 THEN 0
       ELSE ROUND((SUM(s.milestone_on_time_cnt) + SUM(s.milestone_overdue_completed_cnt))::numeric
                / (SUM(s.incomplete_milestone_cnt) + SUM(s.milestone_on_time_cnt)
                 + SUM(s.milestone_overdue_completed_cnt))::numeric, 4)
  END AS milestone_completion_rate,

  -- #27-28 风险节点
  SUM(s.high_risk_cnt)                       AS high_risk_cnt,
  SUM(s.mid_risk_cnt)                        AS mid_risk_cnt,

  -- #29-31 节点类型总数
  SUM(s.milestone_total_cnt)                 AS milestone_total_cnt,
  SUM(s.major_total_cnt)                     AS major_total_cnt,
  SUM(s.important_total_cnt)                 AS important_total_cnt,

  -- #32 里程碑按时完成率
  CASE WHEN SUM(s.milestone_total_cnt) = 0 THEN 0
       ELSE ROUND(SUM(s.milestone_on_time_cnt)::numeric
                / SUM(s.milestone_total_cnt)::numeric, 4)
  END AS milestone_on_time_rate,

  -- #33 里程碑超期完成率
  CASE WHEN SUM(s.milestone_total_cnt) = 0 THEN 0
       ELSE ROUND(SUM(s.milestone_overdue_completed_cnt)::numeric
                / SUM(s.milestone_total_cnt)::numeric, 4)
  END AS milestone_overdue_rate

FROM "biadmin"."public"."biz_dws_progress_monthly_v2" s
GROUP BY s.plan_year, s.plan_month
ORDER BY s.plan_year, s.plan_month;
DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM _pjm_result_2) THEN RAISE EXCEPTION 'EMPTY_RESULT: biz_ads_progress_kpi_v2'; END IF; END $$;
DELETE FROM public.biz_ads_progress_kpi_v2;
INSERT INTO public.biz_ads_progress_kpi_v2("plan_year","plan_month","project_total_cnt","project_active_cnt","project_delay_cnt","total_cnt","pending_normal_cnt","due_cnt","outside_completed_cnt","incomplete_cnt","on_time_cnt","overdue_completed_cnt","overdue_completed_unchanged_cnt","completed_total_cnt","completion_rate","on_time_rate","overdue_completion_rate","abnormal_pending_non_general_cnt","overdue_incomplete_unchanged_non_general_cnt","overdue_incomplete_changed_non_general_cnt","overdue_completed_unchanged_non_general_cnt","abnormal_rate_numerator","overdue_rate_numerator","abnormal_rate","overdue_rate","incomplete_high_risk_cnt","incomplete_mid_risk_cnt","incomplete_milestone_cnt","incomplete_major_cnt","incomplete_important_cnt","milestone_on_time_cnt","milestone_overdue_completed_cnt","milestone_pending_cnt","milestone_completion_rate","high_risk_cnt","mid_risk_cnt","milestone_total_cnt","major_total_cnt","important_total_cnt","milestone_on_time_rate","milestone_overdue_rate") SELECT "plan_year","plan_month","project_total_cnt","project_active_cnt","project_delay_cnt","total_cnt","pending_normal_cnt","due_cnt","outside_completed_cnt","incomplete_cnt","on_time_cnt","overdue_completed_cnt","overdue_completed_unchanged_cnt","completed_total_cnt","completion_rate","on_time_rate","overdue_completion_rate","abnormal_pending_non_general_cnt","overdue_incomplete_unchanged_non_general_cnt","overdue_incomplete_changed_non_general_cnt","overdue_completed_unchanged_non_general_cnt","abnormal_rate_numerator","overdue_rate_numerator","abnormal_rate","overdue_rate","incomplete_high_risk_cnt","incomplete_mid_risk_cnt","incomplete_milestone_cnt","incomplete_major_cnt","incomplete_important_cnt","milestone_on_time_cnt","milestone_overdue_completed_cnt","milestone_pending_cnt","milestone_completion_rate","high_risk_cnt","mid_risk_cnt","milestone_total_cnt","major_total_cnt","important_total_cnt","milestone_on_time_rate","milestone_overdue_rate" FROM _pjm_result_2;
SELECT 'biz_ads_progress_kpi_v2 重算行数='||count(*) FROM public.biz_ads_progress_kpi_v2;

-- biz_ads_progress_derived_v2
CREATE TEMP TABLE _pjm_result_3 ON COMMIT DROP AS
-- 进度域二次指标：对齐二次指标大表 #1-6
-- 依赖: biz_ads_progress_kpi_v2

SELECT
  k.plan_year,
  k.plan_month,

  -- #1 pjm_prog_on_time_rate: 节点按时完成率 (预警 <80%)
  CASE WHEN k.due_cnt = 0 THEN 0
       ELSE ROUND(k.on_time_cnt::numeric / k.due_cnt::numeric * 100, 2)
  END AS pjm_prog_on_time_rate,

  -- #2 pjm_prog_overdue_rate: 节点超期率 (预警 >15%)
  CASE WHEN k.due_cnt = 0 THEN 0
       ELSE ROUND((k.overdue_incomplete_unchanged_non_general_cnt
                  + k.overdue_incomplete_changed_non_general_cnt)::numeric
                / k.due_cnt::numeric * 100, 2)
  END AS pjm_prog_overdue_rate,

  -- #3 pjm_prog_abnormal_rate: 节点不正常率 (预警 >20%)
  CASE WHEN k.due_cnt = 0 THEN 0
       ELSE ROUND((k.abnormal_pending_non_general_cnt
                  + k.overdue_incomplete_unchanged_non_general_cnt)::numeric
                / k.due_cnt::numeric * 100, 2)
  END AS pjm_prog_abnormal_rate,

  -- #4 pjm_prog_milestone_on_time_rate: 里程碑按时完成率 (预警 <90%)
  CASE WHEN k.milestone_total_cnt = 0 THEN 0
       ELSE ROUND(k.milestone_on_time_cnt::numeric
                / k.milestone_total_cnt::numeric * 100, 2)
  END AS pjm_prog_milestone_on_time_rate,

  -- #5 pjm_prog_high_risk_incomplete_ratio: 高风险未完成占比 (预警 >30%)
  CASE WHEN k.incomplete_cnt = 0 THEN 0
       ELSE ROUND(k.incomplete_high_risk_cnt::numeric
                / k.incomplete_cnt::numeric * 100, 2)
  END AS pjm_prog_high_risk_incomplete_ratio,

  -- #6 pjm_prog_health_score: 进度健康度 (预警 <70)
  -- 公式: 按时完成率×0.4 + 里程碑按时率×0.3 + (100-不正常率)×0.3
  ROUND(
    (CASE WHEN k.due_cnt = 0 THEN 0
          ELSE k.on_time_cnt::numeric / k.due_cnt::numeric * 100
     END) * 0.4
    +
    (CASE WHEN k.milestone_total_cnt = 0 THEN 0
          ELSE k.milestone_on_time_cnt::numeric / k.milestone_total_cnt::numeric * 100
     END) * 0.3
    +
    (100 - CASE WHEN k.due_cnt = 0 THEN 0
                ELSE (k.abnormal_pending_non_general_cnt
                    + k.overdue_incomplete_unchanged_non_general_cnt)::numeric
                   / k.due_cnt::numeric * 100
           END) * 0.3
  , 2) AS pjm_prog_health_score,

  -- 预警标志
  CASE WHEN k.due_cnt > 0
        AND k.on_time_cnt::numeric / k.due_cnt::numeric * 100 < 80
       THEN true ELSE false
  END AS warn_on_time_rate,

  CASE WHEN k.due_cnt > 0
        AND (k.overdue_incomplete_unchanged_non_general_cnt
           + k.overdue_incomplete_changed_non_general_cnt)::numeric
           / k.due_cnt::numeric * 100 > 15
       THEN true ELSE false
  END AS warn_overdue_rate,

  CASE WHEN k.milestone_total_cnt > 0
        AND k.milestone_on_time_cnt::numeric / k.milestone_total_cnt::numeric * 100 < 90
       THEN true ELSE false
  END AS warn_milestone_rate

FROM "biadmin"."public"."biz_ads_progress_kpi_v2" k
ORDER BY k.plan_year, k.plan_month;
DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM _pjm_result_3) THEN RAISE EXCEPTION 'EMPTY_RESULT: biz_ads_progress_derived_v2'; END IF; END $$;
DELETE FROM public.biz_ads_progress_derived_v2;
INSERT INTO public.biz_ads_progress_derived_v2("plan_year","plan_month","pjm_prog_on_time_rate","pjm_prog_overdue_rate","pjm_prog_abnormal_rate","pjm_prog_milestone_on_time_rate","pjm_prog_high_risk_incomplete_ratio","pjm_prog_health_score","warn_on_time_rate","warn_overdue_rate","warn_milestone_rate") SELECT "plan_year","plan_month","pjm_prog_on_time_rate","pjm_prog_overdue_rate","pjm_prog_abnormal_rate","pjm_prog_milestone_on_time_rate","pjm_prog_high_risk_incomplete_ratio","pjm_prog_health_score","warn_on_time_rate","warn_overdue_rate","warn_milestone_rate" FROM _pjm_result_3;
SELECT 'biz_ads_progress_derived_v2 重算行数='||count(*) FROM public.biz_ads_progress_derived_v2;

-- biz_ads_composite_derived_v2
CREATE TEMP TABLE _pjm_result_4 ON COMMIT DROP AS
-- 综合域二次指标：对齐二次指标大表 #17-18
-- 依赖: 3 个 derived 表 + progress kpi 表

SELECT
  p.plan_year                                AS period_year,
  p.plan_month                               AS period_month,

  -- 三域健康度评分（来自 derived 表）
  pd.pjm_prog_health_score,
  qd.pjm_qual_health_score,
  td.pjm_tech_health_score,

  -- #17 pjm_composite_health: 项目综合健康度 (<70 红警, <80 黄警)
  -- 公式: 进度×0.4 + 质量×0.3 + 技术状态×0.3
  ROUND(
    COALESCE(pd.pjm_prog_health_score, 0) * 0.4
    + COALESCE(qd.pjm_qual_health_score, 0) * 0.3
    + COALESCE(td.pjm_tech_health_score, 0) * 0.3
  , 2) AS pjm_composite_health,

  -- #18 pjm_risk_warning_index: 风险预警指数 (>10 黄警, >20 红警)
  -- 公式: 里程碑未完成×3 + 高风险未完成×2 + 超期未完成×1
  COALESCE(p.incomplete_milestone_cnt, 0) * 3
    + COALESCE(p.incomplete_high_risk_cnt, 0) * 2
    + COALESCE(p.overdue_incomplete_unchanged_non_general_cnt, 0) * 1
  AS pjm_risk_warning_index,

  -- 预警标志
  CASE WHEN ROUND(
         COALESCE(pd.pjm_prog_health_score, 0) * 0.4
         + COALESCE(qd.pjm_qual_health_score, 0) * 0.3
         + COALESCE(td.pjm_tech_health_score, 0) * 0.3, 2) < 70
       THEN 'red'
       WHEN ROUND(
         COALESCE(pd.pjm_prog_health_score, 0) * 0.4
         + COALESCE(qd.pjm_qual_health_score, 0) * 0.3
         + COALESCE(td.pjm_tech_health_score, 0) * 0.3, 2) < 80
       THEN 'yellow'
       ELSE 'green'
  END AS health_warning_level,

  CASE WHEN (COALESCE(p.incomplete_milestone_cnt, 0) * 3
           + COALESCE(p.incomplete_high_risk_cnt, 0) * 2
           + COALESCE(p.overdue_incomplete_unchanged_non_general_cnt, 0) * 1) > 20
       THEN 'red'
       WHEN (COALESCE(p.incomplete_milestone_cnt, 0) * 3
           + COALESCE(p.incomplete_high_risk_cnt, 0) * 2
           + COALESCE(p.overdue_incomplete_unchanged_non_general_cnt, 0) * 1) > 10
       THEN 'yellow'
       ELSE 'green'
  END AS risk_warning_level

FROM "biadmin"."public"."biz_ads_progress_kpi_v2" p
LEFT JOIN "biadmin"."public"."biz_ads_progress_derived_v2" pd
  ON pd.plan_year = p.plan_year AND pd.plan_month = p.plan_month
LEFT JOIN "biadmin"."public"."biz_ads_quality_derived_v2" qd
  ON qd.period_year = p.plan_year AND qd.period_month = p.plan_month
LEFT JOIN "biadmin"."public"."biz_ads_tech_state_derived_v2" td
  ON td.period_year = p.plan_year AND td.period_month = p.plan_month
ORDER BY p.plan_year, p.plan_month;
DO $$ BEGIN IF NOT EXISTS(SELECT 1 FROM _pjm_result_4) THEN RAISE EXCEPTION 'EMPTY_RESULT: biz_ads_composite_derived_v2'; END IF; END $$;
DELETE FROM public.biz_ads_composite_derived_v2;
INSERT INTO public.biz_ads_composite_derived_v2("period_year","period_month","pjm_prog_health_score","pjm_qual_health_score","pjm_tech_health_score","pjm_composite_health","pjm_risk_warning_index","health_warning_level","risk_warning_level") SELECT "period_year","period_month","pjm_prog_health_score","pjm_qual_health_score","pjm_tech_health_score","pjm_composite_health","pjm_risk_warning_index","health_warning_level","risk_warning_level" FROM _pjm_result_4;
SELECT 'biz_ads_composite_derived_v2 重算行数='||count(*) FROM public.biz_ads_composite_derived_v2;
DO $$ BEGIN
 IF EXISTS(SELECT 1 FROM _pjm_expected_types e WHERE NOT EXISTS(
 SELECT 1 FROM public.dim_node_type_v2 d WHERE to_jsonb(d)=to_jsonb(e)))
 OR EXISTS(SELECT 1 FROM _pjm_expected_aliases e WHERE NOT EXISTS(
 SELECT 1 FROM public.dim_node_type_alias a WHERE to_jsonb(a)=to_jsonb(e)))
 THEN RAISE EXCEPTION 'PATCH_VERIFICATION_FAILED'; END IF;
 IF EXISTS(SELECT 1 FROM public.biz_dwd_project_node_v2
 WHERE node_type_raw IN('临时增加','临时增加节点','突击队','突击队节点') AND node_type_id IS NULL)
 THEN RAISE EXCEPTION 'NEW_NODE_MAPPING_FAILED'; END IF;
END $$;
SELECT node_type_raw,node_type,node_type_id,count(*) FROM public.biz_dwd_project_node_v2
 GROUP BY node_type_raw,node_type,node_type_id ORDER BY node_type_raw;
\endif
COMMIT;
\if :pjm_apply
\echo 'APPLY PASS：维表、映射和五个下游表已在同一事务提交；ODS、表结构、平台构建历史未修改。'
\else
\echo 'CHECK PASS：检查通过，业务数据未修改。执行 apply 才会补数并重算。'
\endif
