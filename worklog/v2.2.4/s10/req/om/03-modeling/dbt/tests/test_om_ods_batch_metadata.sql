select 'ods_om_ticket' as source_table, id from {{ ref('ods_om_ticket') }}
where nullif(btrim(_dts_execution_id), '') is null and nullif(btrim(_dts_batch_id), '') is null and _dts_import_time is null
union all
select 'ods_om_build_milestone', id from {{ ref('ods_om_build_milestone') }}
where nullif(btrim(_dts_execution_id), '') is null and nullif(btrim(_dts_batch_id), '') is null and _dts_import_time is null
union all
select 'ods_om_build_empower', id from {{ ref('ods_om_build_empower') }}
where nullif(btrim(_dts_execution_id), '') is null and nullif(btrim(_dts_batch_id), '') is null and _dts_import_time is null
union all
select 'ods_om_security_log', id from {{ ref('ods_om_security_log') }}
where nullif(btrim(_dts_execution_id), '') is null and nullif(btrim(_dts_batch_id), '') is null and _dts_import_time is null
union all
select 'ods_om_ops_ledger', id from {{ ref('ods_om_ops_ledger') }}
where nullif(btrim(_dts_execution_id), '') is null and nullif(btrim(_dts_batch_id), '') is null and _dts_import_time is null
union all
select 'ods_om_research_task', id from {{ ref('ods_om_research_task') }}
where nullif(btrim(_dts_execution_id), '') is null and nullif(btrim(_dts_batch_id), '') is null and _dts_import_time is null
union all
select 'ods_om_team_governance', id from {{ ref('ods_om_team_governance') }}
where nullif(btrim(_dts_execution_id), '') is null and nullif(btrim(_dts_batch_id), '') is null and _dts_import_time is null
