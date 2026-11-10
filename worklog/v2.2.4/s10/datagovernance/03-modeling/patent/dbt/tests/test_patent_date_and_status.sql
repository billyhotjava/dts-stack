{{ config(severity='warn') }}
-- 可复现的数据待核对项，不修正原表，也不把业务 WARN 当成核对通过。
select patent_key, quality_issue
from {{ ref('biz_dwd_patent_register') }}
where is_quality_issue
