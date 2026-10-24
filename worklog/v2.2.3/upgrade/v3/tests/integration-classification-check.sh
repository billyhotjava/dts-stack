#!/usr/bin/env bash
# Explicit integration test using an isolated, disposable PG. No ports, host data or deployment mounts.
set -euo pipefail
[[ ${DTS_RUN_PG_TEST:-} == 1 ]] || { echo 'Set DTS_RUN_PG_TEST=1 to run the isolated PostgreSQL test.'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d)
PG="dts-f2-classification-test-$$"
cleanup() { docker rm -fv "$PG" >/dev/null 2>&1 || true; rm -rf -- "$T"; }
trap cleanup EXIT
# Reuse the already loaded public PG image; no image pull or application containers.
docker image inspect postgres:17.6 >/dev/null
docker run -d --name "$PG" --network none --memory 512m --security-opt seccomp=unconfined --ulimit nproc=65535:65535 --tmpfs /var/lib/postgresql/data \
 -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_USER=postgres postgres:17.6 >/dev/null
ready=no
for ((n=0; n<30; n++)); do
 if docker exec "$PG" pg_isready -U postgres >/dev/null 2>&1; then ready=yes; break; fi
 sleep 1
done
[[ $ready == yes ]] || { docker logs "$PG"; exit 1; }
docker exec "$PG" createdb -U postgres dts_analytics
docker exec "$PG" createdb -U postgres dts_platform
docker exec -i "$PG" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d dts_analytics <<'SQL'
CREATE TABLE analytics_classification_migration_run(id int, idempotency_key text, status text,
 total_items int, applied_items int, failed_items int, last_error text);
CREATE TABLE analytics_classification_migration_item(run_id int, entity_type text, entity_id bigint,
 sequence_no bigint, status text, error_message text);
CREATE TABLE analytics_screen(id bigint, classification text, manual_classification_floor text,
 classification_snapshot_id text, classification_snapshot_version bigint, classification_evidence_json text,
 name text, archived boolean);
INSERT INTO analytics_classification_migration_run VALUES(1,'upgrade-v2.2.3-legacy-consumers','APPLY_COMPLETE',1,1,0,null);
INSERT INTO analytics_classification_migration_item VALUES(1,'SCREEN',1,1,'APPLIED',null);
INSERT INTO analytics_screen VALUES(1,'SECRET','SECRET','00000000-0000-0000-0000-000000000001',1,
 '{"legacyFloor":true}', 'original', false);
SQL
docker exec -i "$PG" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d dts_platform <<'SQL'
CREATE TABLE catalog_classification_migration_run(id int, idempotency_key text, status text,
 total_items int, eligible_items int, blocked_items int, applied_items int, last_error text);
CREATE TABLE catalog_classification_migration_item(run_id int, apply_status text, subject_type text,
 subject_key text, decision text, computed_effective_level text, legacy_level text);
CREATE TABLE catalog_classification_snapshot(id uuid, subject_type text, subject_key text,
 record_version bigint, effective_level text, propagation_status text);
CREATE TABLE catalog_classification_consumer_state(consumer_type text, consumer_key text, status text,
 snapshot_id uuid, snapshot_version bigint, effective_level text);
CREATE TABLE catalog_classification_dependency(consumer_type text, consumer_key text, upstream_subject_type text,
 upstream_subject_key text, upstream_snapshot_id uuid, upstream_snapshot_version bigint, upstream_effective_level text);
CREATE TABLE bi_report_link(classification text);
CREATE FUNCTION catalog_classification_level_rank(text) RETURNS int LANGUAGE sql IMMUTABLE AS
 $$SELECT CASE $1 WHEN 'PUBLIC' THEN 0 WHEN 'INTERNAL' THEN 1 WHEN 'SECRET' THEN 2 WHEN 'CONFIDENTIAL' THEN 3 ELSE -1 END$$;
INSERT INTO bi_report_link VALUES('SECRET');
INSERT INTO catalog_classification_migration_run VALUES(1,'upgrade-v2.2.3-legacy-catalog','APPLY_COMPLETE',1,1,0,1,null);
INSERT INTO catalog_classification_snapshot VALUES('00000000-0000-0000-0000-000000000001','ASSET','screen:1',1,'SECRET','PROPAGATED');
INSERT INTO catalog_classification_consumer_state VALUES('SCREEN','screen:1','CURRENT',
 '00000000-0000-0000-0000-000000000001',1,'SECRET');
SQL
source "$HERE/lib/classification-check.sh"
dts_classification_check "$PG" "$T/floor" 0 > "$T/floor.log"
grep -q $'1\tSECRET\tLEVEL_06PATCH' "$T/floor/screen-classification.tsv"
echo 'PASS real PG: legacy floor without dependencies is current'
docker exec -i "$PG" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d dts_platform <<'SQL'
INSERT INTO catalog_classification_snapshot VALUES('00000000-0000-0000-0000-000000000002','ASSET','table:1',2,'CONFIDENTIAL','PROPAGATED');
INSERT INTO catalog_classification_dependency VALUES('SCREEN','screen:1','ASSET','table:1',
 '00000000-0000-0000-0000-000000000002',1,'SECRET');
SQL
if dts_classification_check "$PG" "$T/stale" 0 > "$T/stale.log"; then echo 'FAIL stale upstream passed'; exit 1; fi
grep -q $'1\tSECRET\tSTALE' "$T/stale/screen-classification.tsv"
echo 'PASS real PG: changed upstream blocks the snapshot'
docker exec -i "$PG" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d dts_platform <<'SQL'
UPDATE catalog_classification_dependency SET upstream_snapshot_version=2, upstream_effective_level='CONFIDENTIAL';
SQL
dts_classification_check "$PG" "$T/fresh" 0 > "$T/fresh.log"
echo 'PASS real PG: matching upstream is current'
# A local stale id must also fail even when the platform consumer itself is current.
docker exec "$PG" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d dts_analytics \
 -c 'UPDATE analytics_screen SET classification_snapshot_version=0'
if dts_classification_check "$PG" "$T/version" 0 > "$T/version.log"; then echo 'FAIL stale local version passed'; exit 1; fi
grep -q 'snapshot/version/level differs' "$T/version/screen-classification.tsv"
echo 'PASS real PG: stale local version does not pass'
# Evidence the service cannot parse is reported for that screen; the check itself stays readable.
docker exec "$PG" psql -X -q -v ON_ERROR_STOP=1 -U postgres -d dts_analytics \
 -c "UPDATE analytics_screen SET classification_snapshot_version=1, classification_evidence_json='not json'"
if dts_classification_check "$PG" "$T/invalid" 0 > "$T/invalid.log"; then echo 'FAIL invalid evidence passed'; exit 1; else rc=$?; fi
[[ $rc == 1 ]] || { echo "FAIL invalid evidence made the check unreadable (rc=$rc)"; exit 1; }
grep -q $'1\tSECRET\tBLOCKED\t.*BLOCKED_INVALID_EVIDENCE' "$T/invalid/screen-classification.tsv"
echo 'PASS real PG: invalid evidence blocks only that screen'
