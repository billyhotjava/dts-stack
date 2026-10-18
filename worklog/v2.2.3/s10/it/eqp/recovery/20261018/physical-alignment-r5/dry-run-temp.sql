\set ON_ERROR_STOP on
BEGIN;
SET LOCAL statement_timeout='60s';
CREATE TEMP TABLE "ods_eqp_node_plan_import" (LIKE "public"."ods_eqp_node_plan_import" INCLUDING ALL) ON COMMIT DROP;
INSERT INTO "pg_temp"."ods_eqp_node_plan_import" OVERRIDING SYSTEM VALUE SELECT * FROM "public"."ods_eqp_node_plan_import";
CREATE TEMP TABLE "ods_eqp_payment_plan" (LIKE "public"."ods_eqp_payment_plan" INCLUDING ALL) ON COMMIT DROP;
INSERT INTO "pg_temp"."ods_eqp_payment_plan" OVERRIDING SYSTEM VALUE SELECT * FROM "public"."ods_eqp_payment_plan";
CREATE TEMP TABLE "ods_eqp_project_info" (LIKE "public"."ods_eqp_project_info" INCLUDING ALL) ON COMMIT DROP;
INSERT INTO "pg_temp"."ods_eqp_project_info" OVERRIDING SYSTEM VALUE SELECT * FROM "public"."ods_eqp_project_info";
SET LOCAL lock_timeout='5s';
SET LOCAL statement_timeout='60s';
DO $$ BEGIN IF current_database() <> 'biadmin' THEN RAISE EXCEPTION 'Expected biadmin'; END IF; END $$;
LOCK TABLE "pg_temp"."ods_eqp_node_plan_import", "pg_temp"."ods_eqp_payment_plan", "pg_temp"."ods_eqp_project_info" IN ACCESS EXCLUSIVE MODE;
DO $$ BEGIN IF (
 SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'identity',a.attidentity,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),'')) ORDER BY a.attnum)
 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE a.attrelid='"pg_temp"."ods_eqp_node_plan_import"'::regclass AND a.attnum>0 AND NOT a.attisdropped
 ) IS DISTINCT FROM '[{"name": "seq_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "node_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "plan_finish_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "actual_finish_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "_dts_source_system", "type": "character varying(200)", "default": "''ods_eqp_node_plan_import.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_table", "type": "character varying(300)", "default": "''ods_eqp_node_plan_import.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_import_time", "type": "timestamp without time zone", "default": "timezone(''Asia/Shanghai''::text, now())", "notNull": false, "identity": ""}, {"name": "_dts_batch_id", "type": "character varying(128)", "default": "''batch-task-2-0c10dfc3c8a54fb1baa836423634f275''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_execution_id", "type": "character varying(128)", "default": "''2''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_task_id", "type": "character varying(64)", "default": "''2''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_file", "type": "character varying(500)", "default": "''ods_eqp_node_plan_import.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_sheet", "type": "character varying(200)", "default": "''项目节点计划-导入''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_file_hash", "type": "character varying(128)", "default": "''1feea84785bfb7fd6ddb1baa4b6ae4ecf803cc06e29fe7cb7e39312f31678334''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_row_number", "type": "integer", "default": "", "notNull": false, "identity": ""}, {"name": "id", "type": "bigint", "default": "nextval(''ods_eqp_node_plan_import_id_seq''::regclass)", "notNull": true, "identity": ""}]'::jsonb OR EXISTS (
 SELECT 1 FROM pg_index WHERE indrelid='"pg_temp"."ods_eqp_node_plan_import"'::regclass AND indisprimary
 ) THEN RAISE EXCEPTION 'EQP schema changed; regenerate review: ods_eqp_node_plan_import'; END IF; END $$;
DO $$ BEGIN IF (
 SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'identity',a.attidentity,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),'')) ORDER BY a.attnum)
 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE a.attrelid='"pg_temp"."ods_eqp_payment_plan"'::regclass AND a.attnum>0 AND NOT a.attisdropped
 ) IS DISTINCT FROM '[{"name": "seq_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "payment_node_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "payment_condition", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "payment_ratio", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "plan_payment_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "actual_payment_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "_dts_source_system", "type": "character varying(200)", "default": "''ods_eqp_payment_plan.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_table", "type": "character varying(300)", "default": "''ods_eqp_payment_plan.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_import_time", "type": "timestamp without time zone", "default": "timezone(''Asia/Shanghai''::text, now())", "notNull": false, "identity": ""}, {"name": "_dts_batch_id", "type": "character varying(128)", "default": "''batch-task-3-44313de298e9453db01da9813b8c53cf''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_execution_id", "type": "character varying(128)", "default": "''3''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_task_id", "type": "character varying(64)", "default": "''3''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_file", "type": "character varying(500)", "default": "''ods_eqp_payment_plan.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_sheet", "type": "character varying(200)", "default": "''项目付款计划''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_file_hash", "type": "character varying(128)", "default": "''0d438eec77021e9b8cecf09fc06fa5481d5b0844a0d9c91bf5a7fc5abeccdbd0''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_row_number", "type": "integer", "default": "", "notNull": false, "identity": ""}, {"name": "id", "type": "bigint", "default": "nextval(''ods_eqp_payment_plan_id_seq''::regclass)", "notNull": true, "identity": ""}]'::jsonb OR EXISTS (
 SELECT 1 FROM pg_index WHERE indrelid='"pg_temp"."ods_eqp_payment_plan"'::regclass AND indisprimary
 ) THEN RAISE EXCEPTION 'EQP schema changed; regenerate review: ods_eqp_payment_plan'; END IF; END $$;
DO $$ BEGIN IF (
 SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'identity',a.attidentity,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),'')) ORDER BY a.attnum)
 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE a.attrelid='"pg_temp"."ods_eqp_project_info"'::regclass AND a.attnum>0 AND NOT a.attisdropped
 ) IS DISTINCT FROM '[{"name": "seq_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "parent_device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "resp_unit", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "resp_person", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "capability_deadline", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "approved_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "contract_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "paid_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "unpaid_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "deduction_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "_dts_source_system", "type": "character varying(200)", "default": "''ods_eqp_project_info.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_table", "type": "character varying(300)", "default": "''ods_eqp_project_info.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_import_time", "type": "timestamp without time zone", "default": "timezone(''Asia/Shanghai''::text, now())", "notNull": false, "identity": ""}, {"name": "_dts_batch_id", "type": "character varying(128)", "default": "''batch-task-1-695e67f4a3b7455ba9e51060f137e72e''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_execution_id", "type": "character varying(128)", "default": "''1''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_task_id", "type": "character varying(64)", "default": "''1''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_file", "type": "character varying(500)", "default": "''ods_eqp_project_info.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_sheet", "type": "character varying(200)", "default": "''项目基本信息''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_file_hash", "type": "character varying(128)", "default": "''fca7f399ed37f5a2242b2008dcd78d5348d7432460008cf2b1060aafc471347f''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_row_number", "type": "integer", "default": "", "notNull": false, "identity": ""}, {"name": "id", "type": "bigint", "default": "nextval(''ods_eqp_project_info_id_seq''::regclass)", "notNull": true, "identity": ""}]'::jsonb OR EXISTS (
 SELECT 1 FROM pg_index WHERE indrelid='"pg_temp"."ods_eqp_project_info"'::regclass AND indisprimary
 ) THEN RAISE EXCEPTION 'EQP schema changed; regenerate review: ods_eqp_project_info'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "pg_temp"."ods_eqp_node_plan_import") <> 83 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "pg_temp"."ods_eqp_node_plan_import" t) <> '5661fe96d093ce33d551c24125ee9417' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_node_plan_import'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "pg_temp"."ods_eqp_payment_plan") <> 48 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "pg_temp"."ods_eqp_payment_plan" t) <> '077e056362c9149cb94dbe68235f2977' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_payment_plan'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "pg_temp"."ods_eqp_project_info") <> 20 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "pg_temp"."ods_eqp_project_info" t) <> '24f855024651fb559dafc9b5325c5b6f' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_project_info'; END IF; END $$;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "seq_no" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "device_no" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "device_name" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "node_name" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "plan_finish_date" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "actual_finish_date" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_system" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_table" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_batch_id" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_execution_id" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_task_id" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_file" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_sheet" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_file_hash" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "seq_no" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "device_no" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "device_name" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "payment_node_name" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "payment_condition" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "payment_ratio" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "plan_payment_date" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "actual_payment_date" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_system" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_table" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_batch_id" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_execution_id" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_task_id" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_file" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_sheet" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_file_hash" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "seq_no" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "parent_device_no" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "device_no" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "device_name" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "resp_unit" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "resp_person" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "capability_deadline" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "approved_amount" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "contract_amount" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "paid_amount" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "unpaid_amount" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "deduction_amount" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_system" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_table" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_batch_id" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_execution_id" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_task_id" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_file" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_sheet" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_file_hash" TYPE text;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_system" SET DEFAULT 'excel';
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_system" SET DEFAULT 'excel';
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_system" SET DEFAULT 'excel';
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ADD CONSTRAINT "eqp_recovery_20261018_ods_eqp_node_plan_import_pk" PRIMARY KEY (id);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ADD CONSTRAINT "eqp_recovery_20261018_ods_eqp_payment_plan_pk" PRIMARY KEY (id);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ADD CONSTRAINT "eqp_recovery_20261018_ods_eqp_project_info_pk" PRIMARY KEY (id);
DO $$ BEGIN IF (SELECT count(*) FROM "pg_temp"."ods_eqp_node_plan_import") <> 83 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "pg_temp"."ods_eqp_node_plan_import" t) <> '5661fe96d093ce33d551c24125ee9417' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_node_plan_import'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "pg_temp"."ods_eqp_payment_plan") <> 48 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "pg_temp"."ods_eqp_payment_plan" t) <> '077e056362c9149cb94dbe68235f2977' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_payment_plan'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "pg_temp"."ods_eqp_project_info") <> 20 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "pg_temp"."ods_eqp_project_info" t) <> '24f855024651fb559dafc9b5325c5b6f' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_project_info'; END IF; END $$;
SET LOCAL lock_timeout='5s';
SET LOCAL statement_timeout='60s';
DO $$ BEGIN IF current_database() <> 'biadmin' THEN RAISE EXCEPTION 'Expected biadmin'; END IF; END $$;
LOCK TABLE "pg_temp"."ods_eqp_node_plan_import", "pg_temp"."ods_eqp_payment_plan", "pg_temp"."ods_eqp_project_info" IN ACCESS EXCLUSIVE MODE;
DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='pg_temp.ods_eqp_node_plan_import'::regclass AND conname='eqp_recovery_20261018_ods_eqp_node_plan_import_pk' AND contype='p') THEN RAISE EXCEPTION 'Alignment primary key missing: ods_eqp_node_plan_import'; END IF; END $$;
DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='pg_temp.ods_eqp_payment_plan'::regclass AND conname='eqp_recovery_20261018_ods_eqp_payment_plan_pk' AND contype='p') THEN RAISE EXCEPTION 'Alignment primary key missing: ods_eqp_payment_plan'; END IF; END $$;
DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='pg_temp.ods_eqp_project_info'::regclass AND conname='eqp_recovery_20261018_ods_eqp_project_info_pk' AND contype='p') THEN RAISE EXCEPTION 'Alignment primary key missing: ods_eqp_project_info'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("seq_no")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import.seq_no'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("device_no")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import.device_no'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("device_name")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import.device_name'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("node_name")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import.node_name'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("plan_finish_date")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import.plan_finish_date'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("actual_finish_date")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import.actual_finish_date'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("_dts_source_system")>200) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import._dts_source_system'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("_dts_source_table")>300) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import._dts_source_table'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("_dts_batch_id")>128) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import._dts_batch_id'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("_dts_execution_id")>128) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import._dts_execution_id'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("_dts_task_id")>64) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import._dts_task_id'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("_dts_source_file")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import._dts_source_file'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("_dts_source_sheet")>200) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import._dts_source_sheet'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_node_plan_import" WHERE char_length("_dts_file_hash")>128) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_node_plan_import._dts_file_hash'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("seq_no")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan.seq_no'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("device_no")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan.device_no'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("device_name")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan.device_name'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("payment_node_name")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan.payment_node_name'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("payment_condition")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan.payment_condition'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("payment_ratio")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan.payment_ratio'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("plan_payment_date")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan.plan_payment_date'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("actual_payment_date")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan.actual_payment_date'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("_dts_source_system")>200) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan._dts_source_system'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("_dts_source_table")>300) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan._dts_source_table'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("_dts_batch_id")>128) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan._dts_batch_id'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("_dts_execution_id")>128) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan._dts_execution_id'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("_dts_task_id")>64) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan._dts_task_id'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("_dts_source_file")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan._dts_source_file'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("_dts_source_sheet")>200) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan._dts_source_sheet'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_payment_plan" WHERE char_length("_dts_file_hash")>128) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_payment_plan._dts_file_hash'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("seq_no")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.seq_no'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("parent_device_no")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.parent_device_no'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("device_no")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.device_no'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("device_name")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.device_name'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("resp_unit")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.resp_unit'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("resp_person")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.resp_person'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("capability_deadline")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.capability_deadline'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("approved_amount")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.approved_amount'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("contract_amount")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.contract_amount'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("paid_amount")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.paid_amount'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("unpaid_amount")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.unpaid_amount'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("deduction_amount")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info.deduction_amount'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("_dts_source_system")>200) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info._dts_source_system'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("_dts_source_table")>300) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info._dts_source_table'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("_dts_batch_id")>128) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info._dts_batch_id'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("_dts_execution_id")>128) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info._dts_execution_id'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("_dts_task_id")>64) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info._dts_task_id'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("_dts_source_file")>500) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info._dts_source_file'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("_dts_source_sheet")>200) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info._dts_source_sheet'; END IF; END $$;
DO $$ BEGIN IF EXISTS (SELECT 1 FROM "pg_temp"."ods_eqp_project_info" WHERE char_length("_dts_file_hash")>128) THEN RAISE EXCEPTION 'Rollback would truncate ods_eqp_project_info._dts_file_hash'; END IF; END $$;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" DROP CONSTRAINT "eqp_recovery_20261018_ods_eqp_node_plan_import_pk";
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" DROP CONSTRAINT "eqp_recovery_20261018_ods_eqp_payment_plan_pk";
ALTER TABLE "pg_temp"."ods_eqp_project_info" DROP CONSTRAINT "eqp_recovery_20261018_ods_eqp_project_info_pk";
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_system" SET DEFAULT 'ods_eqp_node_plan_import.xlsx'::character varying;
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_system" SET DEFAULT 'ods_eqp_payment_plan.xlsx'::character varying;
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_system" SET DEFAULT 'ods_eqp_project_info.xlsx'::character varying;
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "seq_no" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "device_no" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "device_name" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "node_name" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "plan_finish_date" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "actual_finish_date" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_system" TYPE character varying(200);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_table" TYPE character varying(300);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_batch_id" TYPE character varying(128);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_execution_id" TYPE character varying(128);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_task_id" TYPE character varying(64);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_file" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_source_sheet" TYPE character varying(200);
ALTER TABLE "pg_temp"."ods_eqp_node_plan_import" ALTER COLUMN "_dts_file_hash" TYPE character varying(128);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "seq_no" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "device_no" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "device_name" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "payment_node_name" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "payment_condition" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "payment_ratio" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "plan_payment_date" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "actual_payment_date" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_system" TYPE character varying(200);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_table" TYPE character varying(300);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_batch_id" TYPE character varying(128);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_execution_id" TYPE character varying(128);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_task_id" TYPE character varying(64);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_file" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_source_sheet" TYPE character varying(200);
ALTER TABLE "pg_temp"."ods_eqp_payment_plan" ALTER COLUMN "_dts_file_hash" TYPE character varying(128);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "seq_no" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "parent_device_no" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "device_no" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "device_name" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "resp_unit" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "resp_person" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "capability_deadline" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "approved_amount" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "contract_amount" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "paid_amount" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "unpaid_amount" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "deduction_amount" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_system" TYPE character varying(200);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_table" TYPE character varying(300);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_batch_id" TYPE character varying(128);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_execution_id" TYPE character varying(128);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_task_id" TYPE character varying(64);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_file" TYPE character varying(500);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_source_sheet" TYPE character varying(200);
ALTER TABLE "pg_temp"."ods_eqp_project_info" ALTER COLUMN "_dts_file_hash" TYPE character varying(128);
DO $$ BEGIN IF (
 SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'identity',a.attidentity,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),'')) ORDER BY a.attnum)
 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE a.attrelid='"pg_temp"."ods_eqp_node_plan_import"'::regclass AND a.attnum>0 AND NOT a.attisdropped
 ) IS DISTINCT FROM '[{"name": "seq_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "node_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "plan_finish_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "actual_finish_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "_dts_source_system", "type": "character varying(200)", "default": "''ods_eqp_node_plan_import.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_table", "type": "character varying(300)", "default": "''ods_eqp_node_plan_import.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_import_time", "type": "timestamp without time zone", "default": "timezone(''Asia/Shanghai''::text, now())", "notNull": false, "identity": ""}, {"name": "_dts_batch_id", "type": "character varying(128)", "default": "''batch-task-2-0c10dfc3c8a54fb1baa836423634f275''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_execution_id", "type": "character varying(128)", "default": "''2''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_task_id", "type": "character varying(64)", "default": "''2''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_file", "type": "character varying(500)", "default": "''ods_eqp_node_plan_import.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_sheet", "type": "character varying(200)", "default": "''项目节点计划-导入''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_file_hash", "type": "character varying(128)", "default": "''1feea84785bfb7fd6ddb1baa4b6ae4ecf803cc06e29fe7cb7e39312f31678334''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_row_number", "type": "integer", "default": "", "notNull": false, "identity": ""}, {"name": "id", "type": "bigint", "default": "nextval(''ods_eqp_node_plan_import_id_seq''::regclass)", "notNull": true, "identity": ""}]'::jsonb OR EXISTS (
 SELECT 1 FROM pg_index WHERE indrelid='"pg_temp"."ods_eqp_node_plan_import"'::regclass AND indisprimary
 ) THEN RAISE EXCEPTION 'EQP schema changed; regenerate review: ods_eqp_node_plan_import'; END IF; END $$;
DO $$ BEGIN IF (
 SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'identity',a.attidentity,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),'')) ORDER BY a.attnum)
 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE a.attrelid='"pg_temp"."ods_eqp_payment_plan"'::regclass AND a.attnum>0 AND NOT a.attisdropped
 ) IS DISTINCT FROM '[{"name": "seq_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "payment_node_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "payment_condition", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "payment_ratio", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "plan_payment_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "actual_payment_date", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "_dts_source_system", "type": "character varying(200)", "default": "''ods_eqp_payment_plan.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_table", "type": "character varying(300)", "default": "''ods_eqp_payment_plan.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_import_time", "type": "timestamp without time zone", "default": "timezone(''Asia/Shanghai''::text, now())", "notNull": false, "identity": ""}, {"name": "_dts_batch_id", "type": "character varying(128)", "default": "''batch-task-3-44313de298e9453db01da9813b8c53cf''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_execution_id", "type": "character varying(128)", "default": "''3''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_task_id", "type": "character varying(64)", "default": "''3''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_file", "type": "character varying(500)", "default": "''ods_eqp_payment_plan.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_sheet", "type": "character varying(200)", "default": "''项目付款计划''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_file_hash", "type": "character varying(128)", "default": "''0d438eec77021e9b8cecf09fc06fa5481d5b0844a0d9c91bf5a7fc5abeccdbd0''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_row_number", "type": "integer", "default": "", "notNull": false, "identity": ""}, {"name": "id", "type": "bigint", "default": "nextval(''ods_eqp_payment_plan_id_seq''::regclass)", "notNull": true, "identity": ""}]'::jsonb OR EXISTS (
 SELECT 1 FROM pg_index WHERE indrelid='"pg_temp"."ods_eqp_payment_plan"'::regclass AND indisprimary
 ) THEN RAISE EXCEPTION 'EQP schema changed; regenerate review: ods_eqp_payment_plan'; END IF; END $$;
DO $$ BEGIN IF (
 SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'identity',a.attidentity,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),'')) ORDER BY a.attnum)
 FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE a.attrelid='"pg_temp"."ods_eqp_project_info"'::regclass AND a.attnum>0 AND NOT a.attisdropped
 ) IS DISTINCT FROM '[{"name": "seq_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "parent_device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_no", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "device_name", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "resp_unit", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "resp_person", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "capability_deadline", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "approved_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "contract_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "paid_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "unpaid_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "deduction_amount", "type": "character varying(500)", "default": "", "notNull": false, "identity": ""}, {"name": "_dts_source_system", "type": "character varying(200)", "default": "''ods_eqp_project_info.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_table", "type": "character varying(300)", "default": "''ods_eqp_project_info.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_import_time", "type": "timestamp without time zone", "default": "timezone(''Asia/Shanghai''::text, now())", "notNull": false, "identity": ""}, {"name": "_dts_batch_id", "type": "character varying(128)", "default": "''batch-task-1-695e67f4a3b7455ba9e51060f137e72e''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_execution_id", "type": "character varying(128)", "default": "''1''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_task_id", "type": "character varying(64)", "default": "''1''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_file", "type": "character varying(500)", "default": "''ods_eqp_project_info.xlsx''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_source_sheet", "type": "character varying(200)", "default": "''项目基本信息''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_file_hash", "type": "character varying(128)", "default": "''fca7f399ed37f5a2242b2008dcd78d5348d7432460008cf2b1060aafc471347f''::character varying", "notNull": false, "identity": ""}, {"name": "_dts_row_number", "type": "integer", "default": "", "notNull": false, "identity": ""}, {"name": "id", "type": "bigint", "default": "nextval(''ods_eqp_project_info_id_seq''::regclass)", "notNull": true, "identity": ""}]'::jsonb OR EXISTS (
 SELECT 1 FROM pg_index WHERE indrelid='"pg_temp"."ods_eqp_project_info"'::regclass AND indisprimary
 ) THEN RAISE EXCEPTION 'EQP schema changed; regenerate review: ods_eqp_project_info'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "pg_temp"."ods_eqp_node_plan_import") <> 83 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "pg_temp"."ods_eqp_node_plan_import" t) <> '5661fe96d093ce33d551c24125ee9417' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_node_plan_import'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "pg_temp"."ods_eqp_payment_plan") <> 48 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "pg_temp"."ods_eqp_payment_plan" t) <> '077e056362c9149cb94dbe68235f2977' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_payment_plan'; END IF; END $$;
DO $$ BEGIN IF (SELECT count(*) FROM "pg_temp"."ods_eqp_project_info") <> 20 OR (SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text) FROM "pg_temp"."ods_eqp_project_info" t) <> '24f855024651fb559dafc9b5325c5b6f' THEN RAISE EXCEPTION 'EQP data changed; regenerate review: ods_eqp_project_info'; END IF; END $$;
SELECT jsonb_build_object('result','PASS','scope','TEMP_TABLES_ONLY','rows',151,'forwardAndRollback',true,'exactFinalScripts',true);
ROLLBACK;
