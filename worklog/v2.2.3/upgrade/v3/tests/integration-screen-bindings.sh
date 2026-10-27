#!/usr/bin/env bash
# Same isolated PG harness as integration-classification-check.sh: no application services or host data.
set -euo pipefail
[[ ${DTS_RUN_PG_TEST:-} == 1 ]] || { echo 'Set DTS_RUN_PG_TEST=1 to run the isolated PostgreSQL test.'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
PG=dts-screen-binding-test-$$
trap 'docker rm -fv "$PG" >/dev/null 2>&1 || true' EXIT
docker image inspect postgres:17.6 >/dev/null
docker run -d --name "$PG" --network none --memory 512m --security-opt seccomp=unconfined --ulimit nproc=65535:65535 --tmpfs /var/lib/postgresql/data \
 -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_USER=postgres postgres:17.6 >/dev/null
READY=no
for ((N=0;N<30;N++)); do if docker exec "$PG" pg_isready -U postgres >/dev/null 2>&1; then READY=yes; break; fi; sleep 1; done
[[ $READY == yes ]] || { docker logs "$PG"; exit 1; }
docker exec "$PG" createdb -U postgres dts_analytics
docker exec -i "$PG" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d dts_analytics <<'SQL'
CREATE TABLE analytics_database(id bigint PRIMARY KEY,name text,engine text,details_json text);
INSERT INTO analytics_database VALUES(1,'warehouse','postgres','{"platformDataSourceId":"a0000000-0000-0000-0000-000000000001"}');
CREATE TABLE analytics_screen(id bigint PRIMARY KEY,name text,archived boolean,classification text,
 manual_classification_floor text,classification_snapshot_id text,classification_snapshot_version bigint,
 classification_derived_at timestamp,classification_evidence_json text,updated_at timestamptz,
 components_json text,pages_json text,v2_spec_json text,variables_json text,carousel_json text);
INSERT INTO analytics_screen(id,name,archived,classification,updated_at,components_json)
 VALUES(32,'draft',false,'SECRET',now(),'[{"dataSource":{"sqlConfig":{"databaseId":"{{DATABASE_ID}}","query":"SELECT 1"}}}]'),
 (40,'published',false,'SECRET',now(),'[{"dataSource":{"sqlConfig":{"databaseId":"{{DATABASE_ID}}","query":"SELECT 1"}}}]');
CREATE TABLE analytics_screen_version(id bigint,screen_id bigint,current_published boolean,
 components_json text,pages_json text,v2_spec_json text,variables_json text,carousel_json text);
INSERT INTO analytics_screen_version(id,screen_id,current_published,components_json)
 SELECT 9,40,true,components_json FROM analytics_screen WHERE id=40;
CREATE TABLE analytics_screen_audit_log(id bigserial PRIMARY KEY,screen_id bigint,actor_id bigint,
 action text,before_json text,after_json text,request_id text,created_at timestamptz);
SQL
PYTHONDONTWRITEBYTECODE=1 python3 - "$HERE" "$PG" <<'PY'
import importlib.util,sys
from pathlib import Path
spec=importlib.util.spec_from_file_location('bindings',Path(sys.argv[1])/'screen-bindings.py')
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
pg=sys.argv[2]
plan=m.prepare(pg,Path('/isolated-test'),'isolated',[32,40],1)
assert plan['items'][1]['published_versions_requiring_republish']==[9]
# A concurrent edit to the SECOND screen must roll back the FIRST screen too.
m.query(pg,"UPDATE analytics_screen SET name='changed' WHERE id=40;",write=True)
try:
 m.query(pg,m.apply_sql(plan),write=True)
 raise AssertionError('Drift was accepted')
except RuntimeError as e:
 assert 'Screen content or classification changed' in str(e)
assert m.query(pg,"SELECT count(*) FROM analytics_screen WHERE components_json LIKE '%{{DATABASE_ID}}%';")==2
assert m.query(pg,"SELECT count(*) FROM analytics_screen_audit_log;")==0
plan=m.prepare(pg,Path('/isolated-test'),'isolated',[32,40],1)
after=m.query(pg,m.apply_sql(plan),write=True)
for item,row in zip(plan['items'],after):item['after']=row
assert m.query(pg,"SELECT count(*) FROM analytics_screen WHERE components_json LIKE '%{{DATABASE_ID}}%';")==0
assert m.query(pg,"SELECT count(*) FROM analytics_screen WHERE classification='SECRET';")==2
assert m.query(pg,"SELECT count(*) FROM analytics_screen_version WHERE components_json LIKE '%{{DATABASE_ID}}%';")==1
assert m.query(pg,"SELECT count(*) FROM analytics_screen_audit_log WHERE action='UPDATE';")==2
m.query(pg,"UPDATE analytics_screen SET classification='CONFIDENTIAL',classification_snapshot_id='derived' WHERE id=32;",write=True)
restored=m.query(pg,m.apply_sql(plan,True),write=True)
assert m.query(pg,"SELECT to_json(classification) FROM analytics_screen WHERE id=32;")== 'CONFIDENTIAL'
assert m.query(pg,"SELECT count(*) FROM analytics_screen WHERE components_json LIKE '%{{DATABASE_ID}}%';")==2
assert m.query(pg,"SELECT count(*) FROM analytics_screen_audit_log;")==4
plan=m.prepare(pg,Path('/isolated-test'),'isolated',[32,40],1)
after=m.query(pg,m.apply_sql(plan),write=True)
for item,row in zip(plan['items'],after):item['after']=row
m.query(pg,"UPDATE analytics_screen SET name='new user edit' WHERE id=32;",write=True)
try:
 m.query(pg,m.apply_sql(plan,True),write=True)
 raise AssertionError('Rollback overwrote an edit')
except RuntimeError as e:assert 'Screen content or classification changed' in str(e)
assert m.query(pg,"SELECT to_json(name) FROM analytics_screen WHERE id=32;")== 'new user edit'
print('PASS real PG: binding apply/rollback, full-transaction drift rejection, audit, classification floor and immutable publication')
PY
