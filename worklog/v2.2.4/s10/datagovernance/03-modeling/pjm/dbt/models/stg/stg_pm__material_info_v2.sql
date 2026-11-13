{{ config(materialized='view', tags=['project-management-v3', 'stg', 'material']) }}

SELECT
  o.id::bigint AS source_row_id,
  COALESCE((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_table as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
), 'ods_material_info_v2') AS source_table,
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
      regexp_replace(cast(o.subsystem as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS subsystem,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.pbs_no as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS pbs_no,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.pbs_name as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS pbs_name,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.self_or_outsource as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS self_or_outsource,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.supplier_name as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS supplier_name,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.is_long_cycle as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS is_long_cycle_raw,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.dept_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS dept_owner,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.control_dept_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS control_dept_owner,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.weekly_progress as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS weekly_progress,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.affects_major_node as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS affects_major_node_raw,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.risk_level as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS risk_level_raw,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.risk_content as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS risk_content,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.delay_impact as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS delay_impact,
  (
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.remark as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) AS remark,

  public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.contract_negotiation_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text)) AS contract_negotiation_date,
  public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.contract_delivery_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text)) AS contract_delivery_date,
  public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.actual_delivery_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text)) AS actual_delivery_date,
  public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.plan_inspect_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text)) AS plan_inspect_date,
  public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.complete_inspect_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text)) AS complete_inspect_date,
  public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.install_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text)) AS install_date,
  public.dts_try_to_date(cast((
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast(o.last_update_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
) as text)) AS last_update_time,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric


    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric

    else null
  end
  from (
    select

      s as n, false as has_currency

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
      regexp_replace(cast(o.contract_negotiation_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::int AS contract_negotiation_week,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric


    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric

    else null
  end
  from (
    select

      s as n, false as has_currency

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
      regexp_replace(cast(o.contract_delivery_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::int AS contract_delivery_week,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric


    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric

    else null
  end
  from (
    select

      s as n, false as has_currency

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
      regexp_replace(cast(o.actual_delivery_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::int AS actual_delivery_week,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric


    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric

    else null
  end
  from (
    select

      s as n, false as has_currency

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
      regexp_replace(cast(o.plan_inspect_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::int AS plan_inspect_week,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric


    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric

    else null
  end
  from (
    select

      s as n, false as has_currency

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
      regexp_replace(cast(o.complete_inspect_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::int AS complete_inspect_week,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric


    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric

    else null
  end
  from (
    select

      s as n, false as has_currency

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
      regexp_replace(cast(o.install_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::int AS install_week,



(
  select case
    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(n, ',', '')::numeric


    when n ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(substring(n from '^([+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?)'), ',', '')::numeric

    else null
  end
  from (
    select

      s as n, false as has_currency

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
      regexp_replace(cast(o.last_update_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
),
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)::int AS last_update_week
FROM (
with snapshot_source as (
  select * from {{ ref('ods_material_info_v2') }}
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
      regexp_replace(cast(o.dept_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
)
      , '') as snapshot_scope_2,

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
  select snapshot_scope_1, snapshot_scope_2,
    snapshot_batch, max(_dts_import_time) as imported_at, max(id) as last_row_id
  from scoped
  group by snapshot_scope_1, snapshot_scope_2,  snapshot_batch
),
ranked_batches as (
  select *, row_number() over (
    partition by snapshot_scope_1, snapshot_scope_2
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
      regexp_replace(cast(o.dept_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
)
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
