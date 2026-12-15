-- Run with psql in the ingestion metadata database, using the reviewed project and login.
-- Required -v variables: project_id, project_name, datasource_id, target_table, member_login.
-- Refuse to rebind an existing project or reuse another project's target.
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO wind_res_project_target(project_id,project_name,target_datasource_id,target_table)
VALUES (:'project_id'::uuid, :'project_name', :'datasource_id'::uuid, :'target_table')
ON CONFLICT (project_id) DO NOTHING;

INSERT INTO wind_res_project_member(project_id,login)
VALUES (
    (SELECT project_id FROM wind_res_project_target
      WHERE project_id=:'project_id'::uuid AND project_name=:'project_name' AND trim(project_name)<>''
        AND target_datasource_id=:'datasource_id'::uuid AND target_table=:'target_table'
        AND target_table ~ '^[a-z_][a-z_0-9]{0,62}[.]ods_wind_res_series(_accept)?$'
        AND trim(:'member_login')<>''),
    :'member_login'
)
ON CONFLICT (project_id,login) DO NOTHING;
COMMIT;
