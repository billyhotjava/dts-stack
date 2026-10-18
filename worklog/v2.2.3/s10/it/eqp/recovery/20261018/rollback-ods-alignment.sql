-- Default is a read-only preflight. Execute only after reviewing the prepared scope.
-- psql -X -v ON_ERROR_STOP=1 -v apply_changes=true -d biadmin -f this-file.sql
\set ON_ERROR_STOP on
\if :{?apply_changes}
\else
\set apply_changes false
\endif
\if :apply_changes
BEGIN;
\else
BEGIN READ ONLY;
\endif
SET LOCAL lock_timeout='5s';
SET LOCAL statement_timeout='30s';
SELECT set_config('dts.eqp_alignment.apply', :'apply_changes', true);
DO $alignment$
DECLARE actual_shape jsonb; actual_rows bigint; actual_hash text;
BEGIN
IF current_database()<>'biadmin' THEN RAISE EXCEPTION 'Wrong database: expected biadmin'; END IF;
IF current_setting('dts.eqp_alignment.apply')::boolean THEN
LOCK TABLE public.ods_eqp_node_plan_import IN ACCESS EXCLUSIVE MODE;
LOCK TABLE public.ods_eqp_payment_plan IN ACCESS EXCLUSIVE MODE;
LOCK TABLE public.ods_eqp_project_info IN ACCESS EXCLUSIVE MODE;
END IF;
SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),''),'identity',a.attidentity) ORDER BY a.attnum) INTO actual_shape FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum WHERE a.attrelid='public.ods_eqp_node_plan_import'::regclass AND a.attnum>0 AND NOT a.attisdropped;
IF actual_shape IS DISTINCT FROM '[{"name":"seq_no","type":"text","default":"","notNull":false,"identity":""},{"name":"device_no","type":"text","default":"","notNull":false,"identity":""},{"name":"device_name","type":"text","default":"","notNull":false,"identity":""},{"name":"node_name","type":"text","default":"","notNull":false,"identity":""},{"name":"plan_finish_date","type":"text","default":"","notNull":false,"identity":""},{"name":"actual_finish_date","type":"text","default":"","notNull":false,"identity":""},{"name":"_dts_source_system","type":"text","default":"''excel''::text","notNull":false,"identity":""},{"name":"_dts_source_table","type":"text","default":"''ods_eqp_node_plan_import.xlsx''::character varying","notNull":false,"identity":""},{"name":"_dts_import_time","type":"timestamp without time zone","default":"timezone(''Asia/Shanghai''::text, now())","notNull":false,"identity":""},{"name":"_dts_batch_id","type":"text","default":"''batch-task-3-efadc5ed85974ed8b01b7c895d288ba7''::character varying","notNull":false,"identity":""},{"name":"_dts_execution_id","type":"text","default":"''3''::character varying","notNull":false,"identity":""},{"name":"_dts_task_id","type":"text","default":"''3''::character varying","notNull":false,"identity":""},{"name":"_dts_source_file","type":"text","default":"''ods_eqp_node_plan_import.xlsx''::character varying","notNull":false,"identity":""},{"name":"_dts_source_sheet","type":"text","default":"''项目节点计划-导入''::character varying","notNull":false,"identity":""},{"name":"_dts_file_hash","type":"text","default":"''1feea84785bfb7fd6ddb1baa4b6ae4ecf803cc06e29fe7cb7e39312f31678334''::character varying","notNull":false,"identity":""},{"name":"_dts_row_number","type":"integer","default":"","notNull":false,"identity":""},{"name":"id","type":"bigint","default":"nextval(''ods_eqp_node_plan_import_id_seq''::regclass)","notNull":true,"identity":""}]'::jsonb THEN RAISE EXCEPTION 'Structure drift: ods_eqp_node_plan_import'; END IF;
SELECT count(*),md5(coalesce(string_agg(md5(to_jsonb(t)::text),'' ORDER BY id),'')) INTO actual_rows,actual_hash FROM public.ods_eqp_node_plan_import t;
IF actual_rows<>83 OR actual_hash<>'0dcc17be8e34d6db1f8b2479d49d110b' THEN RAISE EXCEPTION 'Data drift: ods_eqp_node_plan_import'; END IF;
RAISE NOTICE 'Preflight passed: % (rows=%)', 'ods_eqp_node_plan_import', actual_rows;
SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),''),'identity',a.attidentity) ORDER BY a.attnum) INTO actual_shape FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum WHERE a.attrelid='public.ods_eqp_payment_plan'::regclass AND a.attnum>0 AND NOT a.attisdropped;
IF actual_shape IS DISTINCT FROM '[{"name":"seq_no","type":"text","default":"","notNull":false,"identity":""},{"name":"device_no","type":"text","default":"","notNull":false,"identity":""},{"name":"device_name","type":"text","default":"","notNull":false,"identity":""},{"name":"payment_node_name","type":"text","default":"","notNull":false,"identity":""},{"name":"payment_condition","type":"text","default":"","notNull":false,"identity":""},{"name":"payment_ratio","type":"text","default":"","notNull":false,"identity":""},{"name":"plan_payment_date","type":"text","default":"","notNull":false,"identity":""},{"name":"actual_payment_date","type":"text","default":"","notNull":false,"identity":""},{"name":"_dts_source_system","type":"text","default":"''excel''::text","notNull":false,"identity":""},{"name":"_dts_source_table","type":"text","default":"''ods_eqp_payment_plan.xlsx''::character varying","notNull":false,"identity":""},{"name":"_dts_import_time","type":"timestamp without time zone","default":"timezone(''Asia/Shanghai''::text, now())","notNull":false,"identity":""},{"name":"_dts_batch_id","type":"text","default":"''batch-task-2-557a0513e2044cadb3e37e29e10f1e63''::character varying","notNull":false,"identity":""},{"name":"_dts_execution_id","type":"text","default":"''2''::character varying","notNull":false,"identity":""},{"name":"_dts_task_id","type":"text","default":"''2''::character varying","notNull":false,"identity":""},{"name":"_dts_source_file","type":"text","default":"''ods_eqp_payment_plan.xlsx''::character varying","notNull":false,"identity":""},{"name":"_dts_source_sheet","type":"text","default":"''项目付款计划''::character varying","notNull":false,"identity":""},{"name":"_dts_file_hash","type":"text","default":"''0d438eec77021e9b8cecf09fc06fa5481d5b0844a0d9c91bf5a7fc5abeccdbd0''::character varying","notNull":false,"identity":""},{"name":"_dts_row_number","type":"integer","default":"","notNull":false,"identity":""},{"name":"id","type":"bigint","default":"nextval(''ods_eqp_payment_plan_id_seq''::regclass)","notNull":true,"identity":""}]'::jsonb THEN RAISE EXCEPTION 'Structure drift: ods_eqp_payment_plan'; END IF;
SELECT count(*),md5(coalesce(string_agg(md5(to_jsonb(t)::text),'' ORDER BY id),'')) INTO actual_rows,actual_hash FROM public.ods_eqp_payment_plan t;
IF actual_rows<>48 OR actual_hash<>'048f24ab187f7fafea8c0fac973de258' THEN RAISE EXCEPTION 'Data drift: ods_eqp_payment_plan'; END IF;
RAISE NOTICE 'Preflight passed: % (rows=%)', 'ods_eqp_payment_plan', actual_rows;
SELECT jsonb_agg(jsonb_build_object('name',a.attname,'type',format_type(a.atttypid,a.atttypmod),'notNull',a.attnotnull,'default',coalesce(pg_get_expr(d.adbin,d.adrelid),''),'identity',a.attidentity) ORDER BY a.attnum) INTO actual_shape FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum WHERE a.attrelid='public.ods_eqp_project_info'::regclass AND a.attnum>0 AND NOT a.attisdropped;
IF actual_shape IS DISTINCT FROM '[{"name":"seq_no","type":"text","default":"","notNull":false,"identity":""},{"name":"parent_device_no","type":"text","default":"","notNull":false,"identity":""},{"name":"device_no","type":"text","default":"","notNull":false,"identity":""},{"name":"device_name","type":"text","default":"","notNull":false,"identity":""},{"name":"resp_unit","type":"text","default":"","notNull":false,"identity":""},{"name":"resp_person","type":"text","default":"","notNull":false,"identity":""},{"name":"capability_deadline","type":"text","default":"","notNull":false,"identity":""},{"name":"approved_amount","type":"text","default":"","notNull":false,"identity":""},{"name":"contract_amount","type":"text","default":"","notNull":false,"identity":""},{"name":"paid_amount","type":"text","default":"","notNull":false,"identity":""},{"name":"unpaid_amount","type":"text","default":"","notNull":false,"identity":""},{"name":"deduction_amount","type":"text","default":"","notNull":false,"identity":""},{"name":"_dts_source_system","type":"text","default":"''excel''::text","notNull":false,"identity":""},{"name":"_dts_source_table","type":"text","default":"''ods_eqp_project_info.xlsx''::character varying","notNull":false,"identity":""},{"name":"_dts_import_time","type":"timestamp without time zone","default":"timezone(''Asia/Shanghai''::text, now())","notNull":false,"identity":""},{"name":"_dts_batch_id","type":"text","default":"''batch-task-1-916b2eab88b34d67a6a135348a6e2ebd''::character varying","notNull":false,"identity":""},{"name":"_dts_execution_id","type":"text","default":"''1''::character varying","notNull":false,"identity":""},{"name":"_dts_task_id","type":"text","default":"''1''::character varying","notNull":false,"identity":""},{"name":"_dts_source_file","type":"text","default":"''ods_eqp_project_info.xlsx''::character varying","notNull":false,"identity":""},{"name":"_dts_source_sheet","type":"text","default":"''项目基本信息''::character varying","notNull":false,"identity":""},{"name":"_dts_file_hash","type":"text","default":"''fca7f399ed37f5a2242b2008dcd78d5348d7432460008cf2b1060aafc471347f''::character varying","notNull":false,"identity":""},{"name":"_dts_row_number","type":"integer","default":"","notNull":false,"identity":""},{"name":"id","type":"bigint","default":"nextval(''ods_eqp_project_info_id_seq''::regclass)","notNull":true,"identity":""}]'::jsonb THEN RAISE EXCEPTION 'Structure drift: ods_eqp_project_info'; END IF;
SELECT count(*),md5(coalesce(string_agg(md5(to_jsonb(t)::text),'' ORDER BY id),'')) INTO actual_rows,actual_hash FROM public.ods_eqp_project_info t;
IF actual_rows<>20 OR actual_hash<>'8d9ce887fc3a8722b8b813502f82390b' THEN RAISE EXCEPTION 'Data drift: ods_eqp_project_info'; END IF;
RAISE NOTICE 'Preflight passed: % (rows=%)', 'ods_eqp_project_info', actual_rows;
IF current_setting('dts.eqp_alignment.apply')::boolean THEN
ALTER TABLE public.ods_eqp_node_plan_import DROP CONSTRAINT eqp_align_20261018_ods_eqp_node_plan_import_pk;
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "seq_no" TYPE character varying(500);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "device_no" TYPE character varying(500);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "device_name" TYPE character varying(500);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "node_name" TYPE character varying(500);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "plan_finish_date" TYPE character varying(500);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "actual_finish_date" TYPE character varying(500);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "_dts_source_system" TYPE character varying(200);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN _dts_source_system SET DEFAULT 'ods_eqp_node_plan_import.xlsx'::character varying;
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "_dts_source_table" TYPE character varying(300);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "_dts_batch_id" TYPE character varying(128);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "_dts_execution_id" TYPE character varying(128);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "_dts_task_id" TYPE character varying(64);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "_dts_source_file" TYPE character varying(500);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "_dts_source_sheet" TYPE character varying(200);
ALTER TABLE public.ods_eqp_node_plan_import ALTER COLUMN "_dts_file_hash" TYPE character varying(128);
SELECT count(*),md5(coalesce(string_agg(md5(to_jsonb(t)::text),'' ORDER BY id),'')) INTO actual_rows,actual_hash FROM public.ods_eqp_node_plan_import t;
IF actual_rows<>83 OR actual_hash<>'0dcc17be8e34d6db1f8b2479d49d110b' THEN RAISE EXCEPTION 'Data changed unexpectedly: ods_eqp_node_plan_import'; END IF;
ALTER TABLE public.ods_eqp_payment_plan DROP CONSTRAINT eqp_align_20261018_ods_eqp_payment_plan_pk;
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "seq_no" TYPE character varying(500);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "device_no" TYPE character varying(500);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "device_name" TYPE character varying(500);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "payment_node_name" TYPE character varying(500);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "payment_condition" TYPE character varying(500);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "payment_ratio" TYPE character varying(500);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "plan_payment_date" TYPE character varying(500);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "actual_payment_date" TYPE character varying(500);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "_dts_source_system" TYPE character varying(200);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN _dts_source_system SET DEFAULT 'ods_eqp_payment_plan.xlsx'::character varying;
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "_dts_source_table" TYPE character varying(300);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "_dts_batch_id" TYPE character varying(128);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "_dts_execution_id" TYPE character varying(128);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "_dts_task_id" TYPE character varying(64);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "_dts_source_file" TYPE character varying(500);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "_dts_source_sheet" TYPE character varying(200);
ALTER TABLE public.ods_eqp_payment_plan ALTER COLUMN "_dts_file_hash" TYPE character varying(128);
SELECT count(*),md5(coalesce(string_agg(md5(to_jsonb(t)::text),'' ORDER BY id),'')) INTO actual_rows,actual_hash FROM public.ods_eqp_payment_plan t;
IF actual_rows<>48 OR actual_hash<>'048f24ab187f7fafea8c0fac973de258' THEN RAISE EXCEPTION 'Data changed unexpectedly: ods_eqp_payment_plan'; END IF;
ALTER TABLE public.ods_eqp_project_info DROP CONSTRAINT eqp_align_20261018_ods_eqp_project_info_pk;
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "seq_no" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "parent_device_no" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "device_no" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "device_name" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "resp_unit" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "resp_person" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "capability_deadline" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "approved_amount" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "contract_amount" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "paid_amount" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "unpaid_amount" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "deduction_amount" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "_dts_source_system" TYPE character varying(200);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN _dts_source_system SET DEFAULT 'ods_eqp_project_info.xlsx'::character varying;
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "_dts_source_table" TYPE character varying(300);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "_dts_batch_id" TYPE character varying(128);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "_dts_execution_id" TYPE character varying(128);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "_dts_task_id" TYPE character varying(64);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "_dts_source_file" TYPE character varying(500);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "_dts_source_sheet" TYPE character varying(200);
ALTER TABLE public.ods_eqp_project_info ALTER COLUMN "_dts_file_hash" TYPE character varying(128);
SELECT count(*),md5(coalesce(string_agg(md5(to_jsonb(t)::text),'' ORDER BY id),'')) INTO actual_rows,actual_hash FROM public.ods_eqp_project_info t;
IF actual_rows<>20 OR actual_hash<>'8d9ce887fc3a8722b8b813502f82390b' THEN RAISE EXCEPTION 'Data changed unexpectedly: ods_eqp_project_info'; END IF;
END IF;
END $alignment$;
COMMIT;
