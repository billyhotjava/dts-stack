-- 06patch 财务 ODS 扩展；只补可空字段，保留原始数据、ID、默认值和依赖视图。
-- 执行前按升级说明备份业务库与平台库，并暂停本域接入、调度和等待试算。
-- 库名和 schema 不写死，从部署目录当前配置取值后用 -v 传入（业务库名见 .env 的 PG_DB_BIADMIN，
-- schema 为平台 ODS 表所在 schema）：
--   psql -X -v ON_ERROR_STOP=1 -v target_db="$PG_DB_BIADMIN" -v ods_schema=<ODS schema> \
--        -d "$PG_DB_BIADMIN" -f tools/model-import/finance-06patch-expand.sql
-- 没有传 target_db 或 ods_schema 时，下面的 set_config 语句无法解析，整笔中止，不会改任何表。
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '30s';
SELECT set_config('dts_expand.target_db', :'target_db', true) AS target_db,
       set_config('dts_expand.ods_schema', :'ods_schema', true) AS ods_schema;
DO $$
BEGIN
    IF current_database() <> current_setting('dts_expand.target_db') THEN
        RAISE EXCEPTION 'Expected database %, got %', current_setting('dts_expand.target_db'), current_database();
    END IF;
END $$;

ALTER TABLE :"ods_schema".ods_finance_budget
    ADD COLUMN IF NOT EXISTS cycle_start varchar(500),
    ADD COLUMN IF NOT EXISTS cycle_end varchar(500);
ALTER TABLE :"ods_schema".ods_finance_research_fund
    ADD COLUMN IF NOT EXISTS cycle_start varchar(500),
    ADD COLUMN IF NOT EXISTS cycle_end varchar(500);

-- 重跑允许已存在的相同定义；类型或可空性不同必须停止，不能静默视为成功。
DO $$
BEGIN
    IF (SELECT count(*) FROM information_schema.columns
        WHERE table_schema = current_setting('dts_expand.ods_schema')
          AND table_name IN ('ods_finance_budget', 'ods_finance_research_fund')
          AND column_name IN ('cycle_start', 'cycle_end')
          AND data_type = 'character varying' AND character_maximum_length = 500
          AND is_nullable = 'YES') <> 4 THEN
        RAISE EXCEPTION 'Finance cycle columns must be nullable varchar(500); transaction rolled back';
    END IF;
END $$;
COMMIT;
