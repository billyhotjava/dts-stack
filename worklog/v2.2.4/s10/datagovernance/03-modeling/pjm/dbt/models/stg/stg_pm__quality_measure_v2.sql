{{ config(materialized='view', tags=['project-management-v3', 'stg', 'quality-measure']) }}

SELECT
  o.id::bigint AS source_row_id,
  COALESCE(case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_table as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_table as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o._dts_source_table as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end, 'ods_quality_measure_v2') AS source_table,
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
      regexp_replace(cast(o.issue_name as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.issue_name as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.issue_name as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS issue_name,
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
      regexp_replace(cast(o.team_leader as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.team_leader as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.team_leader as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS team_leader,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.dept_leader as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.dept_leader as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.dept_leader as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS dept_leader,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.issue_summary as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.issue_summary as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.issue_summary as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS issue_summary,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.issue_category as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.issue_category as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.issue_category as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS issue_category,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.zero_plan as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.zero_plan as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.zero_plan as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS zero_plan,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.zero_plan_synced as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.zero_plan_synced as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.zero_plan_synced as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS zero_plan_synced,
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
      regexp_replace(cast(o.status as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.status as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.status as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS issue_status,
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast(o.current_progress as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.current_progress as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.current_progress as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end AS current_progress,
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
      regexp_replace(cast(o.issue_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.issue_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.issue_date as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end as text)) AS issue_date,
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
      regexp_replace(cast(o.issue_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast(o.issue_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast(o.issue_week as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end,
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)::int AS issue_week,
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
  select * from {{ ref('ods_quality_measure_v2') }}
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
