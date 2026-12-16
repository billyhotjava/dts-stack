-- Optional administrative provisioning of a reviewed mapping in the ingestion metadata database.
-- Access is evaluated by DTS. This script does not grant rights.
-- Required psql -v variables: project_id, project_name, datasource_id, target_table.
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO wind_res_project_target AS existing(project_id,project_name,target_datasource_id,target_table)
SELECT :'project_id'::uuid, trim(:'project_name'), :'datasource_id'::uuid, :'target_table'
WHERE trim(:'project_name') <> ''
  AND :'target_table' ~ '^[a-z_][a-z_0-9]{0,62}[.][a-z_][a-z0-9_]{0,62}$'
ON CONFLICT (project_id) DO UPDATE SET project_name = excluded.project_name
WHERE existing.project_name = excluded.project_name
  AND existing.target_datasource_id = excluded.target_datasource_id
  AND existing.target_table = excluded.target_table
-- \gset requires exactly one row. Invalid input or a different binding aborts the transaction.
RETURNING project_id AS bound_project_id
\gset
COMMIT;
