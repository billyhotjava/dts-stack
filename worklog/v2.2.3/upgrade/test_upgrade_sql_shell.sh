#!/usr/bin/env bash
# Developer SQL regression. Uses session TEMP tables, never persistent business writes.
set -euo pipefail
DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
PG="${DTS_UPGRADE_PG_TEST_CONTAINER:?Set an authorized development PG container}"
T="$(mktemp -d)"; trap 'rm -rf -- "$T"' EXIT
cat > "$T/fixture.sql" <<'SQL'
\set ON_ERROR_STOP on
CREATE TEMP TABLE analytics_screen (
 id bigint,name text,creator_id bigint,archived boolean,description text,
 width integer,height integer,background_color text,background_image text,components_json text);
CREATE TEMP TABLE analytics_screen_version (
 id bigint,screen_id bigint,version_no integer,status text,current_published boolean,
 name text,description text,width integer,height integer,creator_id bigint,
 background_color text,background_image text,components_json text);
CREATE TEMP TABLE analytics_screen_access (
 id bigint,screen_id bigint,grantee_type text,grantee_id text,permission text);
INSERT INTO analytics_screen VALUES
 (42,'screen',7,false,'description',1920,1080,'black','image','[{"type":"chart"}]');
INSERT INTO analytics_screen_version VALUES
 (43,42,1,'PUBLISHED',true,'screen','description',1920,1080,7,'black','image','[]');
INSERT INTO analytics_screen_access VALUES (44,42,'USER','7','read');
SQL
query() {
 local label=$1 change=$2
 {
  cat "$T/fixture.sql"
  printf '%s\n' "$change"
  sed 's/public\.analytics_/pg_temp.analytics_/g' "$DIR/screen-inventory-tsv.sql"
 } | docker exec -i "$PG" sh -c \
  'exec psql -X -q -A -t -U "$POSTGRES_USER" -d dts_analytics -v ON_ERROR_STOP=1' > "$T/$label.tsv" 2>"$T/$label.stderr"
}
count=0
same() {
 "$DIR/run-ops.sh" compare-screens --before "$T/$1.tsv" --after "$T/$2.tsv" --output "$T/$2-same.txt" >/dev/null
 count=$((count+1))
}
different() {
 local code=0
 "$DIR/run-ops.sh" compare-screens --before "$T/base.tsv" --after "$T/$1.tsv" --output "$T/$1-diff.txt" >/dev/null 2>&1 || code=$?
 [[ $code == 3 ]] || { echo "Expected record differences: $1 (exit $code)" >&2; exit 1; }
 count=$((count+1))
}
query base ''
query repeat ''
same base repeat
query nullable 'ALTER TABLE analytics_screen ADD COLUMN future_field text;'
same base nullable
query definition "UPDATE analytics_screen SET components_json='changed';"
different definition
query publication 'UPDATE analytics_screen_version SET current_published=false;'
different publication
query access "UPDATE analytics_screen_access SET permission='write';"
different access
query v2 "ALTER TABLE analytics_screen ADD COLUMN v2_spec_json text; UPDATE analytics_screen SET v2_spec_json='changed';"
different v2
query empty 'DELETE FROM analytics_screen; DELETE FROM analytics_screen_version; DELETE FROM analytics_screen_access;'
same empty empty
if query missing 'DROP TABLE analytics_screen_version;'; then echo 'Missing required table accepted' >&2;exit 1;fi
count=$((count+1))
printf 'PASS %s PostgreSQL cases; session TEMP tables only; no persistent writes.\n' "$count"
