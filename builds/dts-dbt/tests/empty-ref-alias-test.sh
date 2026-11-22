#!/usr/bin/env bash
# Structure builds run "dbt run --empty". dbt then renders each ref/source as
# "(select ... limit 0) _dbt_limit_subq_x", and a model that aliases its upstream
# ("ref('dim_x') t") fails with a syntax error. services/dts-dbt/macros/dts_platform/dts_empty_ref.sql
# drops dbt's own alias on PostgreSQL 16+. This test runs real dbt against disposable,
# network-isolated PostgreSQL containers and checks, per server:
#   - with the macro: --empty builds every model empty, a normal run fills them;
#   - without the macro: --empty fails on the aliased model (the reason the macro exists);
#   - a server below 16 (simulated): the macro keeps dbt's alias and the same failure.
# Usage: builds/dts-dbt/tests/empty-ref-alias-test.sh [dbt image] [postgres image ...]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
DBT_IMAGE="${1:-dts-dbt:1.10.0}"
shift || true
PG_IMAGES=("$@")
[ "${#PG_IMAGES[@]}" -gt 0 ] || PG_IMAGES=(postgres:17.6)
SEC=(--security-opt seccomp=unconfined)
WORK="$(mktemp -d "${TMPDIR:-/var/tmp}/dts-empty-ref.XXXXXX")"
chmod 0755 "$WORK"
NET="dts-empty-ref-$$"
PG=""
cleanup() {
  [ -n "$PG" ] && docker rm -f "$PG" >/dev/null 2>&1 || true
  docker network rm "$NET" >/dev/null 2>&1 || true
  rm -rf "$WORK"
}
trap cleanup EXIT
docker network create --internal "$NET" >/dev/null

mkdir -p "$WORK/proj/models" "$WORK/proj/macros" "$WORK/profiles"
cp "$ROOT/services/dts-dbt/macros/dts_platform/dts_empty_ref.sql" "$WORK/proj/macros/"
cat > "$WORK/proj/dbt_project.yml" <<'YAML'
name: empty_ref_qa
version: '1.0'
config-version: 2
profile: qa
YAML
cat > "$WORK/proj/models/sources.yml" <<'YAML'
version: 2
sources:
  - name: raw
    schema: public
    tables:
      - name: raw_patent
YAML
cat > "$WORK/proj/models/dim_type.sql" <<'SQL'
{{ config(materialized='table') }}
select * from (values ('发明', 'PT-INV'), ('实用新型', 'PT-UM')) as v(source_value, patent_type_code)
SQL
cat > "$WORK/proj/models/dwd_aliased.sql" <<'SQL'
{{ config(materialized='table') }}
select r.patent_no, t.patent_type_code
from {{ source('raw', 'raw_patent') }} r
left join {{ ref('dim_type') }} t on r.patent_type = t.source_value
left join {{ ref('dim_type') }} as t2 on r.patent_type = t2.source_value
SQL
cat > "$WORK/proj/models/dwd_plain.sql" <<'SQL'
{{ config(materialized='table') }}
select patent_type_code from {{ ref('dim_type') }} where patent_type_code is not null
SQL
cat > "$WORK/profiles/profiles.yml" <<'YAML'
qa:
  target: qa
  outputs:
    qa:
      type: postgres
      host: "{{ env_var('PGHOST') }}"
      user: postgres
      password: empty_ref_qa
      port: 5432
      dbname: postgres
      schema: public
      threads: 2
YAML
chmod -R a+rX "$WORK"

failures=0
check() { # label expected actual
  if [ "$2" = "$3" ]; then echo "  ok   $1: $3"; else echo "  FAIL $1: expected $2, got $3"; failures=$((failures + 1)); fi
}
dbt_run() { # project command -> prints "PASS=n ERROR=m"
  docker run --rm "${SEC[@]}" --network "$NET" -e PGHOST="$PG" -e DBT_SEND_ANONYMOUS_USAGE_STATS=false \
    -v "$1":/p -v "$WORK/profiles":/profiles:ro -w /p --entrypoint /bin/bash "$DBT_IMAGE" -lc \
    "dbt $2 --project-dir /p --profiles-dir /profiles" 2>&1 | sed 's/\x1b\[[0-9;]*m//g' \
    | grep -oE 'PASS=[0-9]+ WARN=[0-9]+ ERROR=[0-9]+' | tail -1 | sed 's/ WARN=[0-9]*//' || true
}
rows() {
  docker exec "$PG" psql -U postgres -Atc \
    "select (select count(*) from dim_type)||'/'||(select count(*) from dwd_aliased)||'/'||(select count(*) from dwd_plain)" 2>/dev/null || echo missing
}

for image in "${PG_IMAGES[@]}"; do
  for variant in macro no-macro old-server; do
    PG="dts-empty-ref-pg-$$-$variant"
    docker rm -f "$PG" >/dev/null 2>&1 || true
    docker run -d "${SEC[@]}" --name "$PG" --network "$NET" -e POSTGRES_PASSWORD=empty_ref_qa "$image" >/dev/null
    for _ in $(seq 1 60); do docker exec "$PG" pg_isready -U postgres >/dev/null 2>&1 && break; sleep 1; done
    sleep 2
    docker exec "$PG" psql -U postgres -qc \
      "create table public.raw_patent(patent_no text, patent_type text); insert into public.raw_patent values ('CN1','发明'),('CN2','外观');"
    version="$(docker exec "$PG" psql -U postgres -Atc 'show server_version_num')"
    project="$WORK/run-$variant"
    rm -rf "$project" && cp -r "$WORK/proj" "$project"
    case "$variant" in
      no-macro) rm "$project/macros/dts_empty_ref.sql" ;;
      old-server) sed -i 's/< 160000/< 990000/' "$project/macros/dts_empty_ref.sql" ;;
    esac
    echo "== $image (server $version), $variant"
    empty="$(dbt_run "$project" "run --empty --full-refresh")"
    if [ "$variant" = macro ] && [ "$version" -ge 160000 ]; then
      check "dbt run --empty" "PASS=3 ERROR=0" "$empty"
      check "rows after --empty (dim/aliased/plain)" "2/0/0" "$(rows)"
    else
      check "dbt run --empty" "PASS=2 ERROR=1" "$empty"
    fi
    check "dbt run" "PASS=3 ERROR=0" "$(dbt_run "$project" "run --full-refresh")"
    check "rows after run (dim/aliased/plain)" "2/2/2" "$(rows)"
    docker rm -f "$PG" >/dev/null
    PG=""
  done
done

if [ "$failures" -gt 0 ]; then
  echo "empty-ref-alias-test: $failures check(s) failed" >&2
  exit 1
fi
echo "empty-ref-alias-test: all checks passed"
