{{ config(materialized='view', tags=['project-management-v3', 'stg', 'risk-measure']) }}

SELECT
  o.id::bigint AS source_row_id,
  'ods_risk_measure_v2'::text AS source_table,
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
      regexp_replace(cast(o.risk_name as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.risk_name as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.risk_name as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS risk_name,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.subsystem as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.subsystem as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.subsystem as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS subsystem,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.belonging_unit as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.belonging_unit as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.belonging_unit as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS belonging_unit,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.risk_description as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.risk_description as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.risk_description as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS risk_description,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.risk_phase as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.risk_phase as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.risk_phase as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS risk_phase,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.risk_category as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.risk_category as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.risk_category as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS risk_category,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.risk_level as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.risk_level as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.risk_level as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS risk_level,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.impact_scope as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.impact_scope as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.impact_scope as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS impact_scope,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.response_measure as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.response_measure as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.response_measure as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS response_measure,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.monthly_control_plan as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.monthly_control_plan as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.monthly_control_plan as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS monthly_control_plan,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.weekly_release_plan as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.weekly_release_plan as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.weekly_release_plan as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS weekly_release_plan,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.release_plan_synced as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.release_plan_synced as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.release_plan_synced as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS release_plan_synced,
  (
  select case
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, ',', '')::numeric
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '[[:space:]]*(%|天|个|项|条|笔|周)$', '', 'g'), ',', '')::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.new_plan_count as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.new_plan_count as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.new_plan_count as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::int AS new_plan_count,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.progress_situation as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.progress_situation as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.progress_situation as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS progress_situation,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.response_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.response_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.response_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS response_owner,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.control_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.control_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.control_owner as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS control_owner,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.dept as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.dept as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.dept as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS dept,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.risk_status as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.risk_status as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.risk_status as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS risk_status,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.project_manager as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.project_manager as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.project_manager as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS project_manager,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.measure_category as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.measure_category as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.measure_category as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS measure_category,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.measure_title as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.measure_title as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.measure_title as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS measure_title,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.follow_up_person as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.follow_up_person as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.follow_up_person as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS follow_up_person,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.main_recipient as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.main_recipient as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.main_recipient as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS main_recipient,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.cc_recipient as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.cc_recipient as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.cc_recipient as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS cc_recipient,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.closure_status as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.closure_status as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.closure_status as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS closure_status,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.closure_deliverable_type as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.closure_deliverable_type as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.closure_deliverable_type as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS closure_deliverable_type,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.closure_deliverable as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.closure_deliverable as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.closure_deliverable as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS closure_deliverable,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.risk_content as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.risk_content as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.risk_content as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS risk_content,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.remark as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.remark as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.remark as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS remark,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.filled_by as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.filled_by as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.filled_by as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS filled_by,

  public.dts_try_to_date(cast(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.risk_submit_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.risk_submit_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.risk_submit_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text)) AS risk_submit_date,
  public.dts_try_to_date(cast(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.final_release_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.final_release_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.final_release_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text)) AS final_release_date,
  public.dts_try_to_date(cast(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.progress_stat_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.progress_stat_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.progress_stat_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text)) AS progress_stat_date,
  public.dts_try_to_date(cast(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.follow_up_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.follow_up_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.follow_up_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text)) AS follow_up_date,
  public.dts_try_to_date(cast(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.final_closure_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.final_closure_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.final_closure_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text)) AS final_closure_date,
  public.dts_try_to_date(cast(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.last_update_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.last_update_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.last_update_time as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text)) AS last_update_time,
  (
  select case
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, ',', '')::numeric
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '[[:space:]]*(%|天|个|项|条|笔|周)$', '', 'g'), ',', '')::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.risk_submit_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.risk_submit_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.risk_submit_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::int AS risk_submit_week,
  (
  select case
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, ',', '')::numeric
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '[[:space:]]*(%|天|个|项|条|笔|周)$', '', 'g'), ',', '')::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.progress_stat_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.progress_stat_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.progress_stat_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::int AS progress_stat_week,
  (
  select case
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, ',', '')::numeric
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '[[:space:]]*(%|天|个|项|条|笔|周)$', '', 'g'), ',', '')::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.follow_up_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.follow_up_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.follow_up_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::int AS follow_up_week,
  (
  select case
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, ',', '')::numeric
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '[[:space:]]*(%|天|个|项|条|笔|周)$', '', 'g'), ',', '')::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.final_closure_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.final_closure_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.final_closure_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::int AS final_closure_week,
  (
  select case
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$'
      then replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, ',', '')::numeric
    when btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
 ~ '^[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
, '[[:space:]]*(%|天|个|项|条|笔|周)$', '', 'g'), ',', '')::numeric
    else null
  end
  from (
    select translate(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.last_update_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.last_update_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.last_update_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::int AS last_update_week
FROM (with snapshot_source as (
  select * from {{ ref('ods_risk_measure_v2') }}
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
      regexp_replace(cast(o.dept as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.dept as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.dept as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end
, '') as snapshot_scope_2,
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
  select snapshot_scope_1, snapshot_scope_2,     snapshot_batch, max(_dts_import_time) as imported_at, max(id) as last_row_id
  from scoped
  group by snapshot_scope_1, snapshot_scope_2,  snapshot_batch
),
ranked_batches as (
  select *, row_number() over (
    partition by snapshot_scope_1, snapshot_scope_2    order by imported_at desc nulls last, last_row_id desc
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
      regexp_replace(cast(o.dept as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.dept as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.dept as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end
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
