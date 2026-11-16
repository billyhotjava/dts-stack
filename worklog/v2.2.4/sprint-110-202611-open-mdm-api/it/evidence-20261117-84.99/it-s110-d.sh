#!/usr/bin/env bash
# Sprint110 IT phase D on 84.99 (review fixes): resent audits keep the call time; rejected audits stop retrying.
set -uo pipefail
cd /data/dts-stack
S=/var/tmp/s110/it; DS=dts-stack_dts-dataservice_1; ADMIN=dts-stack_dts-admin_1
API=$(grep '^HOST_API=' .env | cut -d= -f2-); SEEN=$(cat $S/seen_ip); ID=$(cat $S/app2_id)
PASS=0; FAILN=0
ok()  { PASS=$((PASS+1)); echo "PASS $*"; }
bad() { FAILN=$((FAILN+1)); echo "FAIL $*"; }
expect() { [ "$2" = "$3" ] && ok "$1 ($3)" || bad "$1 expected=$2 actual=$3"; }
mgmt() { docker exec "$DS" curl -sS -o /dev/stdout -w '\n%{http_code}' -X "$1" -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' ${3:+--data "$3"} "http://127.0.0.1:8084$2"; }
dsq() { docker exec dts-stack_dts-pg_1 sh -c 'psql -U "$POSTGRES_USER" -d dts_dataservice -Atc "$1"' _ "$1"; }
adq() { docker exec dts-stack_dts-pg_1 sh -c 'psql -U "$POSTGRES_USER" -d dts_admin -Atc "$1"' _ "$1"; }
health() { docker exec "$DS" curl -s http://127.0.0.1:8084/management/health; }
wait_health() { for i in $(seq 1 40); do [ "$(docker inspect -f '{{.State.Health.Status}}' "$1")" = healthy ] && return 0; sleep 5; done; return 1; }

echo "== images: $(docker inspect -f '{{.Config.Image}} {{.Image}}' $ADMIN) | $(docker inspect -f '{{.Config.Image}} {{.Image}}' $DS)"

echo "== rejected audits are no longer retried"
R0=$(dsq "select count(*) || ':' || coalesce(sum(attempts),0) from ds_audit_outbox where stage='REJECTED'")
echo "rejected rows:attempts before = $R0"
health | python3 -c 'import sys,json;d=json.load(sys.stdin)["components"]["dataservice"]["details"];print("health auditBacklog=",d["auditBacklog"],"auditRejected=",d.get("auditRejected"))'
[ "$(health | python3 -c 'import sys,json;print(json.load(sys.stdin)["components"]["dataservice"]["details"]["auditBacklog"])')" = 0 ] && ok "rejected rows not counted as backlog" || bad "backlog not 0"

echo "== resend after admin outage keeps the call time"
APPN=$(mgmt GET "/api/apps/$ID" | sed '$d' | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["appName"])')
r=$(mgmt PUT "/api/apps/$ID" "{\"appName\":\"$APPN\",\"status\":\"ACTIVE\"}"); expect "enable test app" 200 "$(tail -n1 <<<"$r")"
TOKEN=$(docker exec "$DS" curl -sS -X POST -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' --data '{"ttlDays":1}' "http://127.0.0.1:8084/api/apps/$ID/tokens" | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["token"])')
call() { curl -sS -k --noproxy '*' --resolve "$API:443:127.0.0.1" -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $TOKEN" "https://$API/openapi/mdm/v1/$1"; }
sleep 6
docker stop $ADMIN >/dev/null; T_STOP=$(date '+%F %T'); echo "admin stopped at $T_STOP"
for i in 1 2 3; do expect "depts while admin down #$i" 200 "$(call depts)"; sleep 2; done
sleep 30
docker start $ADMIN >/dev/null
wait_health $ADMIN && ok "admin healthy again at $(date '+%T')" || bad "admin not healthy"
for i in $(seq 1 60); do p=$(dsq "select count(*) from ds_audit_outbox where sent_at is null and stage <> 'REJECTED'"); [ "$p" = 0 ] && break; sleep 10; done
expect "outbox drained" 0 "$p"
echo "outbox payload time | admin occurred_at | admin created_at:"
rows=$(dsq "select payload->>'eventId', payload->>'occurredAt' from ds_audit_outbox where action='OPEN_MDM_QUERY' and created_at >= '$T_STOP'::timestamptz order by created_at")
n=0; okn=0
while IFS='|' read -r eid occ; do
  [ -n "$eid" ] || continue; n=$((n+1))
  got=$(adq "select to_char(occurred_at at time zone 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS.US') || '|' || to_char(created_at,'HH24:MI:SS') from audit_entry where ingest_event_id='$eid'")
  echo "  $occ | ${got%|*} | ${got#*|}"
  [ "${occ:0:23}" = "${got:0:23}" ] && okn=$((okn+1))
done <<<"$rows"
[ "$n" -ge 3 ] && [ "$okn" = "$n" ] && ok "admin occurred_at equals call time for $okn/$n resent audits" || bad "occurred_at matches $okn/$n"

echo "== leave test app disabled"
r=$(mgmt PUT "/api/apps/$ID" "{\"appName\":\"$APPN\",\"status\":\"DISABLED\"}"); expect "disable test app" 200 "$(tail -n1 <<<"$r")"
sleep 8
echo "new rejected events from this run (probe actor), checked again later:"
dsq "select action, stage, attempts, last_error from ds_audit_outbox where stage='REJECTED' and created_at >= '$T_STOP'::timestamptz - interval '2 minutes' order by created_at"
echo "$R0" > $S/rejected_before
echo "== RESULT pass=$PASS fail=$FAILN"
