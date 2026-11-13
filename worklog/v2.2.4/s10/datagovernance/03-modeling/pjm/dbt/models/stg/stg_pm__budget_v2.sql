{{ config(materialized='view', tags=['project-management-v3', 'stg', 'budget']) }}

-- 预算 STG 结构化层：仅做类型转换与占位符收敛。
-- 已执行/剩余/超支等派生口径下沉 DWD。金额按源值解析，不做单位换算。

SELECT
  o.id::bigint AS source_row_id,
  'ods_budget_v2'::text AS source_table,
  COALESCE(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_system as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_system as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_system as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end, 'excel') AS source_system,
  o._dts_import_time AS imported_at,
  -- 源库定义为 date，经平台接入落地为 varchar；统一按日期解析，两种来源类型都能处理。
  public.dts_try_to_date(cast(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text)) AS snapshot_date,

  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS project_no,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.budget_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.budget_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.budget_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS budget_no,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.subtopic as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.subtopic as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.subtopic as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS subtopic,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS research_lab,

  (
  select case
    when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1'), ',', '')::numeric
        / case when v ~ '^[(]?[[:space:]]*[+-]?[¥￥].*[)]?$' then 10000::numeric else 1 end
    when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(regexp_replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1'), '[[:space:]]*(元|万|万元|亿|亿元)$', '', 'g'), ',', '')::numeric
        * case when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '(亿|亿元)$' then 100000000::numeric
               when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / 10000::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.budget_amount_adjusted as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.budget_amount_adjusted as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.budget_amount_adjusted as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::numeric AS budget_amount,
  (
  select case
    when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1'), ',', '')::numeric
        / case when v ~ '^[(]?[[:space:]]*[+-]?[¥￥].*[)]?$' then 10000::numeric else 1 end
    when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(regexp_replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1'), '[[:space:]]*(元|万|万元|亿|亿元)$', '', 'g'), ',', '')::numeric
        * case when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '(亿|亿元)$' then 100000000::numeric
               when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / 10000::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.prepaid_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.prepaid_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.prepaid_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::numeric        AS prepaid_amount,
  (
  select case
    when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1'), ',', '')::numeric
        / case when v ~ '^[(]?[[:space:]]*[+-]?[¥￥].*[)]?$' then 10000::numeric else 1 end
    when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(regexp_replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1'), '[[:space:]]*(元|万|万元|亿|亿元)$', '', 'g'), ',', '')::numeric
        * case when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '(亿|亿元)$' then 100000000::numeric
               when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / 10000::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.book_cost_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.book_cost_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.book_cost_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::numeric      AS book_cost_amount,
  (
  select case
    when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1'), ',', '')::numeric
        / case when v ~ '^[(]?[[:space:]]*[+-]?[¥￥].*[)]?$' then 10000::numeric else 1 end
    when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(regexp_replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1'), '[[:space:]]*(元|万|万元|亿|亿元)$', '', 'g'), ',', '')::numeric
        * case when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '(亿|亿元)$' then 100000000::numeric
               when regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '^([+-]?)[¥￥][[:space:]]*', '\1') ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / 10000::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.payable_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.payable_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.payable_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::numeric        AS payable_amount
FROM (with snapshot_source as (
  select * from {{ ref('ods_budget_v2') }}
),
scoped as (
  select o.*,
    coalesce(
      case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end
, '') as snapshot_scope_1,
    coalesce(
      case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end
, '') as snapshot_scope_2,
    coalesce(
      public.dts_try_to_date(cast(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text))::text
, '') as snapshot_scope_3,
    coalesce(
      nullif(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o._dts_execution_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o._dts_execution_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o._dts_execution_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end, 'package-fixture'),
      nullif(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o._dts_batch_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o._dts_batch_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o._dts_batch_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end, case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_file as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_file as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_file as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end),
      o._dts_import_time::text,
      '__legacy_unbatched__'
    ) as snapshot_batch
  from snapshot_source o
),
batches as (
  select snapshot_scope_1, snapshot_scope_2, snapshot_scope_3,     snapshot_batch, max(_dts_import_time) as imported_at, max(id) as last_row_id
  from scoped
  group by snapshot_scope_1, snapshot_scope_2, snapshot_scope_3,  snapshot_batch
),
ranked_batches as (
  select *, row_number() over (
    partition by snapshot_scope_1, snapshot_scope_2, snapshot_scope_3    order by imported_at desc nulls last, last_row_id desc
  ) as batch_rank
  from batches
)
select o.*
from snapshot_source o
where exists (
  select 1 from ranked_batches b
  where b.batch_rank = 1
    and b.snapshot_scope_1 = coalesce(
      case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end
, '')
    and b.snapshot_scope_2 = coalesce(
      case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end
, '')
    and b.snapshot_scope_3 = coalesce(
      public.dts_try_to_date(cast(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text))::text
, '')
    and b.snapshot_batch = coalesce(
      nullif(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o._dts_execution_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o._dts_execution_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o._dts_execution_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end, 'package-fixture'),
      nullif(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o._dts_batch_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o._dts_batch_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o._dts_batch_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end, case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_file as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_file as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_file as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end),
      o._dts_import_time::text,
      '__legacy_unbatched__'
    )
)) o
