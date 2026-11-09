-- 06patch 财务 ODS 扩展；只补可空字段，保留原始数据、ID、默认值和依赖视图。
-- 执行前按升级说明备份 biadmin 与 dts_platform，并暂停本域接入、调度和等待试算。
-- psql -X -v ON_ERROR_STOP=1 -d biadmin -f tools/model-import/finance-06patch-expand.sql
BEGIN;
SET LOCAL lock_timeout = '2s';
SET LOCAL statement_timeout = '30s';
DO $$
BEGIN
    IF current_database() <> 'biadmin' THEN
        RAISE EXCEPTION 'Expected database biadmin, got %', current_database();
    END IF;
END $$;

ALTER TABLE public.ods_finance_budget
    ADD COLUMN IF NOT EXISTS cycle_start varchar(500),
    ADD COLUMN IF NOT EXISTS cycle_end varchar(500);
ALTER TABLE public.ods_finance_research_fund
    ADD COLUMN IF NOT EXISTS cycle_start varchar(500),
    ADD COLUMN IF NOT EXISTS cycle_end varchar(500);

-- 重跑允许已存在的相同定义；类型或可空性不同必须停止，不能静默视为成功。
DO $$
BEGIN
    IF (SELECT count(*) FROM information_schema.columns
        WHERE table_schema = 'public'
          AND table_name IN ('ods_finance_budget', 'ods_finance_research_fund')
          AND column_name IN ('cycle_start', 'cycle_end')
          AND data_type = 'character varying' AND character_maximum_length = 500
          AND is_nullable = 'YES') <> 4 THEN
        RAISE EXCEPTION 'Finance cycle columns must be nullable varchar(500); transaction rolled back';
    END IF;
END $$;
COMMIT;
