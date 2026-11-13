{{ config(materialized='table', tags=['finance', 'biz', 'dws', 'research-fund']) }}

-- 科研经费渠道汇总：一行 = 一个经费渠道。

SELECT
  coalesce(d.channel, '未填写') AS channel,
  count(*) AS project_count,
  sum(d.total_fund) AS total_fund,
  sum(d.total_spent) AS total_spent,
  sum(d.received_fund) AS received_fund,
  sum(d.arrears_fund) AS arrears_fund,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_research_fund') }} d
GROUP BY coalesce(d.channel, '未填写')
