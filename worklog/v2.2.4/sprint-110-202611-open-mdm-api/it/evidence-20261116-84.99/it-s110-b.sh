#!/usr/bin/env bash
# Sprint110 IT phase B on 84.99: IT-06 (admin+platform down), IT-07 (audit backlog resend), token revoke, app disable.
set -uo pipefail
cd /data/dts-stack
S=/var/tmp/s110/it; DS=dts-stack_dts-dataservice_1
API=$(grep '^HOST_API=' .env | cut -d= -f2-)
ID=$(cat $S/app_id); TID=$(cat $S/token_id); TOKEN=$(cat $S/token)
PASS=0; FAILN=0
ok()  { PASS=$((PASS+1)); echo "PASS $*"; }
bad() { FAILN=$((FAILN+1)); echo "FAIL $*"; }
expect() { [ "$2" = "$3" ] && ok "$1 ($3)" || bad "$1 expected=$2 actual=$3"; }
call() { curl -sS -k --noproxy '*' --resolve "$API:443:127.0.0.1" -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $1" "https://$API/openapi/mdm/v1/$2"; }
mgmt() { docker exec "$DS" curl -sS -o /dev/stdout -w '\n%{http_code}' -X "$1" -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' ${3:+--data "$3"} "http://127.0.0.1:8084$2"; }
dsq() { docker exec dts-stack_dts-pg_1 sh -c 'psql -U "$POSTGRES_USER" -d dts_dataservice -Atc "$1"' _ "$1"; }
adq() { docker exec dts-stack_dts-pg_1 sh -c 'psql -U "$POSTGRES_USER" -d dts_admin -Atc "$1"' _ "$1"; }
pending() { dsq "select count(*) from ds_audit_outbox where sent_at is null and coalesce(last_error,'') not like 'HTTP_4%'"; }
landed()  { adq "select count(*) from audit_entry where source_system='dataservice' and operation_code='OPEN_MDM_QUERY'"; }
wait_health() { for i in $(seq 1 40); do [ "$(docker inspect -f '{{.State.Health.Status}}' "$1")" = healthy ] && return 0; sleep 5; done; return 1; }

echo "== baseline: pending=$(pending) landed=$(landed)"
L0=$(landed)
sleep 2

echo "== IT-06 stop dts-admin + dts-platform"
T_STOP=$(date '+%F %T'); docker stop dts-stack_dts-admin_1 dts-stack_dts-platform_1 >/dev/null
docker ps --format '{{.Names}}' | grep -E 'dts-admin_|dts-platform_1' && bad "still running" || ok "admin and platform stopped at $T_STOP"
N=0
for i in 1 2 3 4 5; do
  expect "depts while admin/platform down #$i" 200 "$(call "$TOKEN" depts)"; N=$((N+1)); sleep 1
  expect "users while admin/platform down #$i" 200 "$(call "$TOKEN" users)"; N=$((N+1)); sleep 1
done
r=$(mgmt GET "/api/apps?size=5"); expect "management list while admin down" 200 "$(tail -n1 <<<"$r")"
sleep 8
P1=$(pending); echo "pending audit while admin down = $P1 (calls made: $N)"
[ "$P1" -ge "$N" ] && ok "audit kept in outbox while admin down" || bad "pending=$P1 < calls=$N"
docker logs --since 2m "$DS" 2>&1 | grep -E 'audit_forward_retry' | tail -2
sleep 20
expect "depts still served after 30s outage" 200 "$(call "$TOKEN" depts)"; N=$((N+1))

echo "== restart dts-admin + dts-platform"
docker start dts-stack_dts-admin_1 dts-stack_dts-platform_1 >/dev/null
wait_health dts-stack_dts-admin_1 && ok "admin healthy again" || bad "admin not healthy"
wait_health dts-stack_dts-platform_1 && ok "platform healthy again" || bad "platform not healthy"
T_UP=$(date '+%F %T')

echo "== IT-07 backlog resend (backoff may delay up to a few minutes)"
for i in $(seq 1 60); do p=$(pending); [ "$p" = 0 ] && break; sleep 10; done
expect "outbox drained" 0 "$(pending)"
L1=$(landed); echo "landed before=$L0 after=$L1 calls during outage=$N"
[ $((L1 - L0)) -ge "$N" ] && ok "outage-period audits delivered to admin" || bad "delivered $((L1-L0)) < $N"
adq "select to_char(occurred_at,'HH24:MI:SS'), result, client_ip, module_name, actor_name from audit_entry where source_system='dataservice' and occurred_at >= '$T_STOP'::timestamptz and occurred_at < '$T_UP'::timestamptz order by occurred_at limit 4"
adq "select count(*) from audit_entry where source_system='dataservice' and occurred_at >= '$T_STOP'::timestamptz and occurred_at < '$T_UP'::timestamptz"

echo "== IT-03 revoke token"
r=$(mgmt POST "/api/apps/$ID/tokens/$TID/revoke"); expect "revoke" 200 "$(tail -n1 <<<"$r")"
t=0; while c=$(call "$TOKEN" depts); [ "$c" != 401 ] && [ $t -lt 70 ]; do sleep 5; t=$((t+5)); done
expect "revoked token refused (after ${t}s)" 401 "$c"

echo "== IT-03 disable / enable app"
r=$(docker exec "$DS" curl -sS -X POST -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' --data '{"ttlDays":1}' "http://127.0.0.1:8084/api/apps/$ID/tokens")
T2=$(python3 -c 'import sys,json;print(json.loads(sys.argv[1])["data"]["token"])' "$r")
t=0; while c=$(call "$T2" depts); [ "$c" != 200 ] && [ $t -lt 70 ]; do sleep 5; t=$((t+5)); done
expect "second token works" 200 "$c"
APPN=$(mgmt GET "/api/apps/$ID" | sed '$d' | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["appName"])')
r=$(mgmt PUT "/api/apps/$ID" "{\"appName\":\"$APPN\",\"status\":\"DISABLED\",\"qpsLimit\":2}"); expect "disable app" 200 "$(tail -n1 <<<"$r")"
t=0; while c=$(call "$T2" depts); [ "$c" != 401 ] && [ $t -lt 70 ]; do sleep 5; t=$((t+5)); done
expect "disabled app refused (after ${t}s)" 401 "$c"
r=$(mgmt PUT "/api/apps/$ID" "{\"appName\":\"$APPN\",\"status\":\"ACTIVE\",\"qpsLimit\":2}"); expect "enable app" 200 "$(tail -n1 <<<"$r")"
t=0; while c=$(call "$T2" depts); [ "$c" != 200 ] && [ $t -lt 70 ]; do sleep 5; t=$((t+5)); done
expect "re-enabled app works (after ${t}s)" 200 "$c"
r=$(mgmt PUT "/api/apps/$ID" "{\"appName\":\"$APPN\",\"status\":\"DISABLED\",\"qpsLimit\":2}"); expect "leave test app disabled" 200 "$(tail -n1 <<<"$r")"
r=$(mgmt GET "/api/apps/$ID"); sed '$d' <<<"$r" | python3 -c 'import sys,json;d=json.load(sys.stdin)["data"];print("app status:",d.get("status"),"tokens:",[(t.get("tokenHint"),t.get("status")) for t in d.get("tokens",[])])'
echo "== RESULT pass=$PASS fail=$FAILN"
