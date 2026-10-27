#!/usr/bin/env bash
# Exercise the actual Bash entry/JSON/transactions with isolated PG and no host Python/jq.
set -euo pipefail
[[ ${DTS_RUN_PG_TEST:-} == 1 ]] || { echo 'Set DTS_RUN_PG_TEST=1 to run the isolated PostgreSQL test.'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d); PG=dts-screen-binding-test-$$
DTS_TEST_DOCKER=$(command -v docker); export DTS_TEST_DOCKER
trap 'RC=$?; if ((RC)); then find "$T" -name operation.stderr -exec tail -n 15 {} \; >&2; fi; "$DTS_TEST_DOCKER" rm -fv "$PG" >/dev/null 2>&1 || true; rm -rf -- "$T"' EXIT
mkdir -p "$T/bin" "$T/deploy"
export DTS_TEST_TARGET=$T/deploy DTS_FORBIDDEN_LOG=$T/forbidden
# The only stub is the expected persistent mount identity: the test PG actually uses tmpfs, never site data.
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
if [[ $1 == inspect && ${@: -1} == *'range .Mounts'* ]]; then
 if [[ ${DTS_TEST_BAD_MOUNT:-} == yes ]]; then echo /wrong/data; else echo "$DTS_TEST_TARGET/services/dts-pg/data"; fi
else exec "$DTS_TEST_DOCKER" "$@"; fi
MOCK
for TOOL in python python3 jq; do
 cat > "$T/bin/$TOOL" <<'BLOCK'
#!/usr/bin/env bash
printf '%s\n' "$0" >> "$DTS_FORBIDDEN_LOG"
exit 99
BLOCK
 chmod +x "$T/bin/$TOOL"
done
chmod +x "$T/bin/docker"
export PATH="$T/bin:$PATH"
docker image inspect postgres:17.6 >/dev/null
docker run -d --name "$PG" --network none --memory 512m --security-opt seccomp=unconfined --ulimit nproc=65535:65535 --tmpfs /var/lib/postgresql/data \
 --label com.docker.compose.project=binding-isolated --label com.docker.compose.service=dts-pg \
 --label "com.docker.compose.project.working_dir=$T/deploy" \
 -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_USER=postgres postgres:17.6 >/dev/null
READY=no
for ((N=0;N<30;N++)); do if docker exec "$PG" pg_isready -U postgres >/dev/null 2>&1; then READY=yes; break; fi; sleep 1; done
[[ $READY == yes ]] || { docker logs "$PG"; exit 1; }
docker exec "$PG" createdb -U postgres dts_analytics
psql_test() { docker exec -i "$PG" psql -X -qAt -v ON_ERROR_STOP=1 -U postgres -d dts_analytics; }
psql_test <<'SQL'
CREATE TABLE analytics_database(id bigint PRIMARY KEY,name text,engine text,details_json text);
INSERT INTO analytics_database VALUES(1,'warehouse','postgres','{"platformDataSourceId":"a0000000-0000-0000-0000-000000000001"}');
CREATE TABLE analytics_screen(id bigint PRIMARY KEY,name text,archived boolean,classification text,
 manual_classification_floor text,classification_snapshot_id text,classification_snapshot_version bigint,
 classification_derived_at timestamp,classification_evidence_json text,updated_at timestamptz,
 components_json text,pages_json text,v2_spec_json text,variables_json text,carousel_json text);
INSERT INTO analytics_screen(id,name,archived,classification,manual_classification_floor,updated_at,components_json,pages_json,v2_spec_json,variables_json)
 VALUES(32,'draft',false,'SECRET','SECRET',now(),
 '[{"dataSource":{"sqlConfig":{"databaseId":"{{DATABASE_ID}}","query":"SELECT ''{{DATABASE_ID}}''::text"}},"other":"{{DATABASE_ID}}"},{"databaseId":2}]',
 '[{"database_id":"{{DATABASE_ID}}"}]','{"x/y~z":{"databaseId":"{{DATABASE_ID}}"}}','[{"databaseId":"{{DATABASE_ID}}"}]'),
 (40,'published',false,'SECRET','SECRET',now(),'[{"dataSource":{"sqlConfig":{"databaseId":"{{DATABASE_ID}}","query":"SELECT 1"}}}]',NULL,NULL,NULL),
 (99,'archived',true,'SECRET','SECRET',now(),'[{"databaseId":"{{DATABASE_ID}}"}]',NULL,NULL,NULL);
CREATE TABLE analytics_screen_version(id bigint,screen_id bigint,current_published boolean,
 components_json text,pages_json text,v2_spec_json text,variables_json text,carousel_json text);
INSERT INTO analytics_screen_version(id,screen_id,current_published,components_json)
 SELECT id, id,true,components_json FROM analytics_screen WHERE id IN (40,99);
CREATE TABLE analytics_screen_audit_log(id bigserial PRIMARY KEY,screen_id bigint,actor_id bigint,
 action text,before_json text,after_json text,request_id text,created_at timestamptz);
SQL
BASE=(--target "$T/deploy" --project binding-isolated)
ENTRY=(bash "$HERE/fix-platform-ingestion.sh" bindings)
"${ENTRY[@]}" preview "${BASE[@]}" --screen 32 --screen 40 --database-id 1 --output "$T/preview" > "$T/preview.log"
grep -q 'screen=32 database=1 bindings=4' "$T/preview.log"
grep -q '/v2_spec_json/x~1y~0z/databaseId' "$T/preview/plan.json"
grep -q 'republish_versions=\[40\]' "$T/preview.log"
# No writes before confirmation; one row's later edit rejects the whole transaction including preceding rows.
psql_test <<< "UPDATE analytics_screen SET name='changed' WHERE id=40;"
if "${ENTRY[@]}" apply "${BASE[@]}" --from-evidence "$T/preview" --output "$T/drift" --yes > "$T/drift.log" 2>&1; then exit 1; fi
grep -q 'Screen content or classification changed' "$T/drift/operation.stderr"
[[ $(psql_test <<< 'SELECT count(*) FROM analytics_screen_audit_log;') == 0 ]]
[[ $(psql_test <<< "SELECT components_json::jsonb#>>'{0,dataSource,sqlConfig,databaseId}' FROM analytics_screen WHERE id=32;") == '{{DATABASE_ID}}' ]]
"${ENTRY[@]}" preview "${BASE[@]}" --screen 32 --screen 40 --database-id 1 --output "$T/fresh" > "$T/fresh.log"
mkdir -m 700 "$T/tampered"; cp "$T/fresh/plan.json"* "$T/tampered/"; printf 'x' >> "$T/tampered/plan.json"
if "${ENTRY[@]}" apply "${BASE[@]}" --from-evidence "$T/tampered" --output "$T/tamper-out" --yes > "$T/tamper.log" 2>&1; then exit 1; fi
grep -q 'checksum mismatch' "$T/tamper.log"
if DTS_TEST_BAD_MOUNT=yes "${ENTRY[@]}" apply "${BASE[@]}" --from-evidence "$T/fresh" --output "$T/mount-out" --yes > "$T/mount.log" 2>&1; then exit 1; fi
grep -q 'mount mismatch' "$T/mount.log"
# A checksum-valid forged plan cannot request arbitrary column changes.
mkdir -m 700 "$T/forged"
PLAN64=$(base64 -w0 "$T/fresh/plan.json")
psql_test <<SQL > "$T/forged/plan.json"
SELECT jsonb_pretty(jsonb_set(convert_from(decode('$PLAN64','base64'),'UTF8')::jsonb,
 '{items,0,fields,name}',to_jsonb('"arbitrary"'::text)));
SQL
sha256sum "$T/forged/plan.json" | cut -d ' ' -f1 > "$T/forged/plan.json.sha256"
chmod 600 "$T/forged/"*
if "${ENTRY[@]}" apply "${BASE[@]}" --from-evidence "$T/forged" --output "$T/forged-out" --yes > "$T/forged.log" 2>&1; then exit 1; fi
grep -q 'Plan mapping is invalid' "$T/forged-out/operation.stderr"
[[ $(psql_test <<< 'SELECT count(*) FROM analytics_screen_audit_log;') == 0 ]]
# Read the schema-1 evidence already produced by the former implementation: compact JSON and reordered paths.
mkdir -m 700 "$T/legacy-format"
psql_test <<SQL > "$T/legacy-format/plan.json"
WITH p AS (SELECT convert_from(decode('$PLAN64','base64'),'UTF8')::jsonb value),
 changed AS (SELECT jsonb_set(value,'{items,0,fields,pages_json}',to_jsonb('[{"database_id":1}]'::text)) value FROM p)
SELECT jsonb_pretty(jsonb_set(value,'{items,0,paths}',
 (SELECT jsonb_agg(e ORDER BY ord DESC) FROM jsonb_array_elements(value#>'{items,0,paths}') WITH ORDINALITY a(e,ord)))) FROM changed;
SQL
sha256sum "$T/legacy-format/plan.json" | cut -d ' ' -f1 > "$T/legacy-format/plan.json.sha256"
chmod 600 "$T/legacy-format/"*
"${ENTRY[@]}" apply "${BASE[@]}" --from-evidence "$T/legacy-format" --output "$T/applied" --yes > "$T/apply.log"
[[ $(psql_test <<< "SELECT count(*) FROM analytics_screen WHERE id IN (32,40) AND classification='SECRET' AND manual_classification_floor='SECRET' AND classification_snapshot_id IS NULL;") == 2 ]]
[[ $(psql_test <<< "SELECT components_json::jsonb#>>'{0,dataSource,sqlConfig,databaseId}' FROM analytics_screen WHERE id=32;") == 1 ]]
[[ $(psql_test <<< "SELECT components_json::jsonb#>>'{1,databaseId}' FROM analytics_screen WHERE id=32;") == 2 ]]
[[ $(psql_test <<< "SELECT components_json::jsonb#>>'{0,other}' FROM analytics_screen WHERE id=32;") == '{{DATABASE_ID}}' ]]
[[ $(psql_test <<< "SELECT components_json::jsonb#>>'{0,dataSource,sqlConfig,query}' FROM analytics_screen WHERE id=32;") == "SELECT '{{DATABASE_ID}}'::text" ]]
[[ $(psql_test <<< 'SELECT count(*) FROM analytics_screen_audit_log;') == 2 ]]
[[ $(psql_test < "$HERE/sql/screen-published-bindings.sql") == $'40|40|1' ]]
psql_test <<< "UPDATE analytics_screen SET classification='CONFIDENTIAL',classification_snapshot_id='derived' WHERE id=32;"
"${ENTRY[@]}" rollback "${BASE[@]}" --from-evidence "$T/applied" --output "$T/rolled-back" --yes > "$T/rollback.log"
[[ $(psql_test <<< "SELECT classification FROM analytics_screen WHERE id=32;") == CONFIDENTIAL ]]
[[ $(psql_test <<< "SELECT components_json::jsonb#>>'{0,dataSource,sqlConfig,databaseId}' FROM analytics_screen WHERE id=32;") == '{{DATABASE_ID}}' ]]
[[ $(psql_test <<< 'SELECT count(*) FROM analytics_screen_audit_log;') == 4 ]]
"${ENTRY[@]}" preview "${BASE[@]}" --screen 32 --screen 40 --database-id 1 --output "$T/repreview" > /dev/null
"${ENTRY[@]}" apply "${BASE[@]}" --from-evidence "$T/repreview" --output "$T/reapplied" --yes > /dev/null
psql_test <<< "UPDATE analytics_screen SET name='new user edit' WHERE id=32;"
if "${ENTRY[@]}" rollback "${BASE[@]}" --from-evidence "$T/reapplied" --output "$T/user-drift" --yes > "$T/user-drift.log" 2>&1; then exit 1; fi
grep -q 'Screen content or classification changed' "$T/user-drift/operation.stderr"
[[ $(psql_test <<< 'SELECT count(*) FROM analytics_screen_audit_log;') == 6 ]]
[[ ! -e $DTS_FORBIDDEN_LOG ]]
printf 'PASS real PG + no Python/jq: v3 entry preview/apply/rollback, JSON scope, atomic drift rejection, audit, classification floor, immutable publication\n'
