#!/bin/bash
# Disposable PostgreSQL with the finance integrated package built from the 58 fixture rows.
set -e
NET=s10-fin-screen-net
PG=s10-fin-screen-pg
IT=/opt/prod/s10/v2.2.3/worklog/v2.2.3/s10/it
docker network inspect $NET >/dev/null 2>&1 || docker network create $NET >/dev/null
docker rm -f $PG >/dev/null 2>&1 || true
docker run -d --security-opt seccomp=unconfined --name $PG --network $NET -e POSTGRES_PASSWORD=qa -e POSTGRES_DB=fin postgres:17.6 >/dev/null
for i in $(seq 1 60); do docker exec $PG pg_isready -U postgres -d fin >/dev/null 2>&1 && break; sleep 1; done
PGIP=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' $PG)
rm -rf /tmp/s10-fin-db
mkdir -p /tmp/s10-fin-db/profiles
cp -r $IT/finance/models/current /tmp/s10-fin-db/project
cat > /tmp/s10-fin-db/profiles/profiles.yml <<YML
dts:
  target: qa
  outputs:
    qa:
      type: postgres
      host: $PGIP
      port: 5432
      user: postgres
      password: qa
      dbname: fin
      schema: public
      threads: 4
YML
dbt() { docker run --rm --security-opt seccomp=unconfined --network $NET -e DBT_STATIC_PARSER=false -e DBT_SEND_ANONYMOUS_USAGE_STATS=false -v /tmp/s10-fin-db:/w -w /w/project dts-dbt:1.11.2 "$@" --project-dir /w/project --profiles-dir /w/profiles --no-partial-parse; }
dbt build > /tmp/s10-fin-db/build-create.log 2>&1 || { tail -30 /tmp/s10-fin-db/build-create.log; exit 1; }
python3 - <<'PY' > /tmp/s10-fin-db/load.sh
import json
for t in json.load(open("/tmp/s10-fin-db/project/ods-tables.json"))["tables"]:
    cols = ",".join(t["businessColumns"])
    print(f'docker exec -i s10-fin-screen-pg psql -q -U postgres -d fin -c "\\\\copy public.{t["name"]}({cols}) FROM STDIN WITH (FORMAT csv, HEADER true)" < /opt/prod/s10/v2.2.3/worklog/v2.2.3/s10/it/finance/testdata/{t["name"]}.csv')
PY
bash /tmp/s10-fin-db/load.sh
dbt build > /tmp/s10-fin-db/build-downstream.log 2>&1 || { tail -30 /tmp/s10-fin-db/build-downstream.log; exit 1; }
grep -E "Done\. PASS" /tmp/s10-fin-db/build-create.log /tmp/s10-fin-db/build-downstream.log
docker exec $PG psql -U postgres -d fin -At -c "select table_name || ' ' || (xpath('/row/c/text()', query_to_xml('select count(*) as c from public.' || table_name, false, true, '')))[1]::text from information_schema.tables where table_schema='public' and table_name like any (array['ods_%','biz_%']) order by 1"
