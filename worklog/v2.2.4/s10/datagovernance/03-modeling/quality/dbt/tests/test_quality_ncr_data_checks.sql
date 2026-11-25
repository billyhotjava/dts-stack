{{ config(severity='warn') }}
-- 核对不合格品明细中是否存在日期格式无效、枚举未识别、负经济损失或不合格品数量大于送检数等异常项。
select ncr_key, product_name, project_code, quality_issue
from {{ ref('biz_dwd_quality_nonconforming') }}
where is_quality_issue
