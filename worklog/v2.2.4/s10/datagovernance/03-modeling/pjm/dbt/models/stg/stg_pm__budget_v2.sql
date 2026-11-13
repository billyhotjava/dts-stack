{{ config(materialized='view', tags=['project-management-v3', 'stg', 'budget']) }}

-- 预算 STG 结构化层：仅做类型转换与占位符收敛。
-- 已执行/剩余/超支等派生口径下沉 DWD。金额按源值解析，不做单位换算。

SELECT
  o.id::bigint AS source_row_id,
  'ods_budget_v2'::text AS source_table,
  COALESCE((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_system as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
), 'excel') AS source_system,
  o._dts_import_time AS imported_at,
  -- 源库定义为 date，经平台接入落地为 varchar；统一按日期解析，两种来源类型都能处理。
  public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text)) AS snapshot_date,

  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS project_no,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.budget_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS budget_no,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.subtopic as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS subtopic,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS research_lab,




(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric
         / case when has_currency then 10000::numeric else 1 end

    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric
        * case when n ~ '(亿|亿元)$' then 100000000::numeric
               when n ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / 10000::numeric

    else null
  end
  from (
    select

      regexp_replace(s, '^([+-]?)[¥￥][[:space:]]*', '\1') as n,
      s ~ '^[+-]?[¥￥]' as has_currency

    from (
      select case when v ~ '^\(.*\)$'
                  then '-' || btrim(substring(v from 2 for length(v)-2))
                  else v end as s
      from (
        select translate((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.budget_amount_adjusted as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::numeric AS budget_amount,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric
         / case when has_currency then 10000::numeric else 1 end

    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric
        * case when n ~ '(亿|亿元)$' then 100000000::numeric
               when n ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / 10000::numeric

    else null
  end
  from (
    select

      regexp_replace(s, '^([+-]?)[¥￥][[:space:]]*', '\1') as n,
      s ~ '^[+-]?[¥￥]' as has_currency

    from (
      select case when v ~ '^\(.*\)$'
                  then '-' || btrim(substring(v from 2 for length(v)-2))
                  else v end as s
      from (
        select translate((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.prepaid_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::numeric        AS prepaid_amount,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric
         / case when has_currency then 10000::numeric else 1 end

    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric
        * case when n ~ '(亿|亿元)$' then 100000000::numeric
               when n ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / 10000::numeric

    else null
  end
  from (
    select

      regexp_replace(s, '^([+-]?)[¥￥][[:space:]]*', '\1') as n,
      s ~ '^[+-]?[¥￥]' as has_currency

    from (
      select case when v ~ '^\(.*\)$'
                  then '-' || btrim(substring(v from 2 for length(v)-2))
                  else v end as s
      from (
        select translate((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.book_cost_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::numeric      AS book_cost_amount,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric
         / case when has_currency then 10000::numeric else 1 end

    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric
        * case when n ~ '(亿|亿元)$' then 100000000::numeric
               when n ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / 10000::numeric

    else null
  end
  from (
    select

      regexp_replace(s, '^([+-]?)[¥￥][[:space:]]*', '\1') as n,
      s ~ '^[+-]?[¥￥]' as has_currency

    from (
      select case when v ~ '^\(.*\)$'
                  then '-' || btrim(substring(v from 2 for length(v)-2))
                  else v end as s
      from (
        select translate((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.payable_amount as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::numeric        AS payable_amount
FROM (
with snapshot_source as (
  select * from {{ ref('ods_budget_v2') }}
),
scoped as (
  select o.*,

    coalesce(

      (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
)
      , '') as snapshot_scope_1,

    coalesce(

      (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
)
      , '') as snapshot_scope_2,

    coalesce(

      public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text))::text
      , '') as snapshot_scope_3,

    coalesce(
      nullif((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o._dts_execution_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
), 'package-fixture'),
      nullif((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o._dts_batch_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
), (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_file as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
)),
      o._dts_import_time::text,
      '__legacy_unbatched__'
    ) as snapshot_batch
  from snapshot_source o
),
batches as (
  select snapshot_scope_1, snapshot_scope_2, snapshot_scope_3,
    snapshot_batch, max(_dts_import_time) as imported_at, max(id) as last_row_id
  from scoped
  group by snapshot_scope_1, snapshot_scope_2, snapshot_scope_3,  snapshot_batch
),
ranked_batches as (
  select *, row_number() over (
    partition by snapshot_scope_1, snapshot_scope_2, snapshot_scope_3
    order by imported_at desc nulls last, last_row_id desc
  ) as batch_rank
  from batches
)
select o.*
from snapshot_source o
where exists (
  select 1 from ranked_batches b
  where b.batch_rank = 1

    and b.snapshot_scope_1 = coalesce(

      (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.project_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
)
      , '')

    and b.snapshot_scope_2 = coalesce(

      (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.research_lab as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
)
      , '')

    and b.snapshot_scope_3 = coalesce(

      public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.snapshot_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text))::text
      , '')

    and b.snapshot_batch = coalesce(
      nullif((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o._dts_execution_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
), 'package-fixture'),
      nullif((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o._dts_batch_id as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
), (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_file as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
)),
      o._dts_import_time::text,
      '__legacy_unbatched__'
    )
)) o
