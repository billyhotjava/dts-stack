\set ON_ERROR_STOP on
-- Run in the project warehouse as its owner. Supply all four psql variables.
-- registry_schema can contain project-scoped foreign relations for a separate registry DB.
BEGIN;
CREATE SCHEMA cepri_res_input;
REVOKE ALL ON SCHEMA cepri_res_input FROM PUBLIC;

CREATE VIEW cepri_res_input.res_effective_revision AS
SELECT e.case_id, e.case_key, e.revision_id, e.revision_no, e.source_file_name,
       nullif(btrim(e.review->>'condition'), '') AS confirmed_condition,
       e.template_version, e.dictionary_version, e.task_id, e.execution_id,
       e.file_id, e.file_sha256, e.batch_id, e.start_time_s, e.end_time_s, e.row_count,
       CASE WHEN jsonb_typeof(q.profile->'channels') = 'array' THEN (
           SELECT count(*)::integer
           FROM jsonb_array_elements(q.profile->'channels') AS channel
           WHERE (channel->>'count')::integer > 0
             AND (channel->>'zeros')::integer = (channel->>'count')::integer
       ) END AS all_zero_channels
FROM :"registry_schema".wind_res_effective_revision e
JOIN :"registry_schema".wind_res_quality_report q ON q.revision_id = e.revision_id
WHERE e.target_datasource_id = :'source_id'::uuid
  AND e.target_table = (:'target_schema' || '.' || :'target_table')
  AND e.template_version = 'RES-01' AND e.dictionary_version = 'RES-01-v1';

CREATE VIEW cepri_res_input.res_series AS
SELECT revision_id, time_s, source_line, _dts_task_id, _dts_execution_id,
       _dts_file_id, _dts_file_sha256, _dts_batch_id,
       wind1velx, genpwr, rtspeed, twrbsmyt, twrbsmxt,
       rootmyb1, rootmyb2, rootmyb3, lsshftmxa, gentq
FROM :"target_schema".:"target_table";

REVOKE ALL ON cepri_res_input.res_effective_revision, cepri_res_input.res_series FROM PUBLIC;
COMMIT;
