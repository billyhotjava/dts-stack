-- Approved 2026-10-18. Database biadmin. Preserves all 151 reviewed rows.
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout='5s';
SET LOCAL statement_timeout='60s';
DO $$ BEGIN IF current_database() <> 'biadmin' THEN RAISE EXCEPTION 'Expected biadmin'; END IF; END $$;
LOCK TABLE "public"."ods_eqp_node_plan_import", "public"."ods_eqp_payment_plan", "public"."ods_eqp_project_info" IN ACCESS EXCLUSIVE MODE;
DO $$ BEGIN IF (
 SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'identity',a.attidentity,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),'')) ORDER BY a.attnum)
 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE a.attrelid='"public"."ods_eqp_node_plan_import"'::regclass AND a.attnum>0 AND NOT a.attisdropped
 ) IS DISTINCT FROM '[{"name": "seq_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "node_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "plan_finish_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "actual_finish_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "_dts_source_system", "type": "character varying(200)", "default": "''ods_eqp_node_plan_import.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_table", "type": "character varying(300)", "default": "''ods_eqp_node_plan_import.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_import_time", "type": "timestamp without time zone", "default": "timezone(''Asia/Shanghai''::text, now())", "notNull": false, "identity": ""}, {"name": "_dts_batch_id", "type": "character varying(128)", "default": "''batch-task-2-0c10dfc3c8a54fb1baa836423634f275''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_execution_id", "type": "character varying(128)", "default": "''2''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_task_id", "type": "character varying(64)", "default": "''2''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_file", "type": "character varying(500)", "default": "''ods_eqp_node_plan_import.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_sheet", "type": "character varying(200)", "default": "''项目节点计划-导入''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_file_hash", "type": "character varying(128)", "default": "''1feea84785bfb7fd6ddb1baa4b6ae4ecf803cc06e29fe7cb7e39312f31678334''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_row_number", "type": "integer", "default": "", "notNull": false, "identity": ""}, {"name": "id", "type": "bigint", "default": "nextval(''ods_eqp_node_plan_import_id_seq''::regclass)", "notNull": true, "identity": ""}]'::jsonb OR EXISTS (
 SELECT 1 FROM pg_index WHERE indrelid='"public"."ods_eqp_node_plan_import"'::regclass AND indisprimary
 ) THEN RAISE EXCEPTION 'EQP schema changed; regenerate review: ods_eqp_node_plan_import'; END IF; END $$;
DO $$ BEGIN IF (
 SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'identity',a.attidentity,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),'')) ORDER BY a.attnum)
 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE a.attrelid='"public"."ods_eqp_payment_plan"'::regclass AND a.attnum>0 AND NOT a.attisdropped
 ) IS DISTINCT FROM '[{"name": "seq_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "payment_node_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "payment_condition", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "payment_ratio", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "plan_payment_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "actual_payment_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "_dts_source_system", "type": "character varying(200)", "default": "''ods_eqp_payment_plan.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_table", "type": "character varying(300)", "default": "''ods_eqp_payment_plan.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_import_time", "type": "timestamp without time zone", "default": "timezone(''Asia/Shanghai''::text, now())", "notNull": false, "identity": ""}, {"name": "_dts_batch_id", "type": "character varying(128)", "default": "''batch-task-3-44313de298e9453db01da9813b8c53cf''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_execution_id", "type": "character varying(128)", "default": "''3''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_task_id", "type": "character varying(64)", "default": "''3''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_file", "type": "character varying(500)", "default": "''ods_eqp_payment_plan.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_sheet", "type": "character varying(200)", "default": "''项目付款计划''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_file_hash", "type": "character varying(128)", "default": "''0d438eec77021e9b8cecf09fc06fa5481d5b0844a0d9c91bf5a7fc5abeccdbd0''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_row_number", "type": "integer", "default": "", "notNull": false, "identity": ""}, {"name": "id", "type": "bigint", "default": "nextval(''ods_eqp_payment_plan_id_seq''::regclass)", "notNull": true, "identity": ""}]'::jsonb OR EXISTS (
 SELECT 1 FROM pg_index WHERE indrelid='"public"."ods_eqp_payment_plan"'::regclass AND indisprimary
 ) THEN RAISE EXCEPTION 'EQP schema changed; regenerate review: ods_eqp_payment_plan'; END IF; END $$;
DO $$ BEGIN IF (
 SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'identity',a.attidentity,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),'')) ORDER BY a.attnum)
 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE a.attrelid='"public"."ods_eqp_project_info"'::regclass AND a.attnum>0 AND NOT a.attisdropped
 ) IS DISTINCT FROM '[{"name": "seq_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "parent_device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "resp_unit", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "resp_person", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "capability_deadline", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "approved_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "contract_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "paid_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "unpaid_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "deduction_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "_dts_source_system", "type": "character varying(200)", "default": "''ods_eqp_project_info.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_table", "type": "character varying(300)", "default": "''ods_eqp_project_info.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_import_time", "type": "timestamp without time zone", "default": "timezone(''Asia/Shanghai''::text, now())", "notNull": false, "identity": ""}, {"name": "_dts_batch_id", "type": "character varying(128)", "default": "''batch-task-1-695e67f4a3b7455ba9e51060f137e72e''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_execution_id", "type": "character varying(128)", "default": "''1''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_task_id", "type": "character varying(64)", "default": "''1''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_file", "type": "character varying(500)", "default": "''ods_eqp_project_info.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_sheet", "type": "character varying(200)", "default": "''项目基本信息''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_file_hash", "type": "character varying(128)", "default": "''fca7f399ed37f5a2242b2008dcd78d5348d7432460008cf2b1060aafc471347f''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_row_number", "type": "integer", "default": "", "notNull": false, "identity": ""}, {"name": "id", "type": "bigint", "default": "nextval(''ods_eqp_project_info_id_seq''::regclass)", "notNull": true, "identity": ""}]'::jsonb OR EXISTS (
 SELECT 1 FROM pg_index WHERE indrelid='"public"."ods_eqp_project_info"'::regclass AND indisprimary
 ) THEN RAISE EXCEPTION 'EQP schema changed; regenerate review: ods_eqp_project_info'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "public"."ods_eqp_node_plan_import") <> 83 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "public"."ods_eqp_node_plan_import" t) <> '5661fe96d093ce33d551c24125ee9417' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_node_plan_import'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "public"."ods_eqp_payment_plan") <> 48 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "public"."ods_eqp_payment_plan" t) <> '077e056362c9149cb94dbe68235f2977' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_payment_plan'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "public"."ods_eqp_project_info") <> 20 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "public"."ods_eqp_project_info" t) <> '24f855024651fb559dafc9b5325c5b6f' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_project_info'; END IF; END $$;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "seq_no" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "device_no" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "device_name" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "node_name" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "plan_finish_date" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "actual_finish_date" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_system" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_table" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_batch_id" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_execution_id" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_task_id" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_file" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_sheet" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_file_hash" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "seq_no" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "device_no" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "device_name" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "payment_node_name" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "payment_condition" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "payment_ratio" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "plan_payment_date" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "actual_payment_date" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_system" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_table" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "_dts_batch_id" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "_dts_execution_id" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "_dts_task_id" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_file" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_sheet" TYPE text;
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "_dts_file_hash" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "seq_no" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "parent_device_no" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "device_no" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "device_name" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "resp_unit" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "resp_person" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "capability_deadline" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "approved_amount" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "contract_amount" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "paid_amount" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "unpaid_amount" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "deduction_amount" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "_dts_source_system" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "_dts_source_table" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "_dts_batch_id" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "_dts_execution_id" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "_dts_task_id" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "_dts_source_file" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "_dts_source_sheet" TYPE text;
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "_dts_file_hash" TYPE text;
ALTER TABLE "public"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_system" SET DEFAULT 'excel';
ALTER TABLE "public"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_system" SET DEFAULT 'excel';
ALTER TABLE "public"."ods_eqp_project_info" ALTER COLUMN "_dts_source_system" SET DEFAULT 'excel';
ALTER TABLE "public"."ods_eqp_node_plan_import" ADD CONSTRAINT "eqp_recovery_20261018_ods_eqp_node_plan_import_pk" PRIMARY KEY (id);
ALTER TABLE "public"."ods_eqp_payment_plan" ADD CONSTRAINT "eqp_recovery_20261018_ods_eqp_payment_plan_pk" PRIMARY KEY (id);
ALTER TABLE "public"."ods_eqp_project_info" ADD CONSTRAINT "eqp_recovery_20261018_ods_eqp_project_info_pk" PRIMARY KEY (id);
DO $$ BEGIN IF (SELECT count(*) FROM "public"."ods_eqp_node_plan_import") <> 83 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "public"."ods_eqp_node_plan_import" t) <> '5661fe96d093ce33d551c24125ee9417' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_node_plan_import'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "public"."ods_eqp_payment_plan") <> 48 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "public"."ods_eqp_payment_plan" t) <> '077e056362c9149cb94dbe68235f2977' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_payment_plan'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "public"."ods_eqp_project_info") <> 20 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "public"."ods_eqp_project_info" t) <> '24f855024651fb559dafc9b5325c5b6f' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_project_info'; END IF; END $$;
COMMIT;
