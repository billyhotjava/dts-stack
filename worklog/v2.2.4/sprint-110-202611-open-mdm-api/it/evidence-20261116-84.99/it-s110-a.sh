#!/usr/bin/env bash
# Sprint110 IT on 84.99, phase A: open API chain through Traefik + management API + internal-path deny.
# Management calls go to dts-dataservice inside its container with the identity headers Traefik would
# inject after platform-forward-auth (probe operator "it-s110-probe"); the Traefik/forward-auth part of the
# management route is checked separately (unauthenticated + spoofed headers must be refused).
set -uo pipefail
cd /data/dts-stack
S=/var/tmp/s110/it; mkdir -p "$S"; chmod 700 "$S"
DS=dts-stack_dts-dataservice_1
API=$(grep '^HOST_API=' .env | cut -d= -f2-)
UI=$(grep '^HOST_PLATFORM_UI=' .env | cut -d= -f2-)
ADM=$(grep '^HOST_ADMIN_UI=' .env | cut -d= -f2-)
DSDB=$(grep '^PG_DB_DATASERVICE=' .env | cut -d= -f2-)
PASS=0; FAILN=0
ok()   { PASS=$((PASS+1)); echo "PASS $*"; }
bad()  { FAILN=$((FAILN+1)); echo "FAIL $*"; }
expect() { # name expected actual
  if [ "$2" = "$3" ]; then ok "$1 ($3)"; else bad "$1 expected=$2 actual=$3"; fi; }
mgmt() { # method path [json] -> body\nstatus
  docker exec "$DS" curl -sS -o /dev/stdout -w '\n%{http_code}' -X "$1" \
    -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' \
    ${3:+--data "$3"} "http://127.0.0.1:8084$2"; }
open_api() { # path [extra curl args...] -> body\nstatus ; via Traefik on this host
  local p="$1"; shift
  curl -sS -k --noproxy '*' --resolve "$API:443:127.0.0.1" -o /dev/stdout -w '\n%{http_code}' "$@" "https://$API$p"; }
code() { tail -n1 <<<"$1"; }
body() { sed '$d' <<<"$1"; }
dsql() { docker exec dts-stack_dts-pg_1 sh -c 'psql -U "$POSTGRES_USER" -d "$1" -Atc "$2"' _ "$DSDB" "$1"; }

echo "== IT target: HEAD $(git -C /opt/prod/s10/v2.2.4 rev-parse --short HEAD); images:"
docker ps --format '{{.Names}} {{.Image}} {{.Status}}' | grep -E 'dts-admin_|dts-platform|dataservice'

echo "== ping (no token)"
r=$(open_api /openapi/mdm/v1/ping); expect "ping" 200 "$(code "$r")"; body "$r" | head -c 300; echo

echo "== IT-03 create app"
APP="it-s110-$(date +%H%M%S)"
r=$(mgmt POST /api/apps "{\"appCode\":\"$APP\",\"appName\":\"S110 集成测试\",\"ownerUnit\":\"测试\",\"qpsLimit\":2}")
expect "create app" 201 "$(code "$r")"
ID=$(body "$r" | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["id"])')
echo "appId=$ID appCode=$APP"; echo "$ID" > "$S/app_id"

echo "== IT-05 no token / bad token"
r=$(open_api /openapi/mdm/v1/depts); expect "no token -> 401" 401 "$(code "$r")"; body "$r"; echo
r=$(open_api /openapi/mdm/v1/depts -H 'Authorization: Bearer nope'); expect "bad token -> 401" 401 "$(code "$r")"

echo "== IT-03 issue token"
r=$(docker exec "$DS" curl -sS -D - -o /dev/stdout -w '\n%{http_code}' -X POST -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' --data '{"ttlDays":7}' "http://127.0.0.1:8084/api/apps/$ID/tokens")
expect "issue token" 201 "$(code "$r")"
grep -qi '^Cache-Control: no-store' <<<"$r" && ok "issue token no-store" || bad "issue token missing Cache-Control no-store"
TOKEN=$(body "$r" | sed -n '/^{/,$p' | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["token"])')
TID=$(body "$r" | sed -n '/^{/,$p' | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["id"])')
umask 077; printf '%s' "$TOKEN" > "$S/token"; echo "$TID" > "$S/token_id"
echo "token issued id=$TID hint=${TOKEN:0:6}…(masked)"
r=$(mgmt GET "/api/apps/$ID"); body "$r" | grep -q "$TOKEN" && bad "detail leaks plaintext token" || ok "detail does not return plaintext token"
H=(-H "Authorization: Bearer $TOKEN")

echo "== IT-04 empty allowlist -> 403 IP_NOT_ALLOWED; read observed client IP"
r=$(open_api /openapi/mdm/v1/depts "${H[@]}"); expect "no allowlist -> 403" 403 "$(code "$r")"; body "$r"; echo
sleep 6
SEEN=$(dsql "select payload->>'clientIp' from ds_audit_outbox order by created_at desc limit 1")
[ -z "$SEEN" ] && SEEN=$(dsql "select payload::text from ds_audit_outbox order by created_at desc limit 1" | grep -oE '"(clientIp|client_ip|ip)": ?"[^"]+"' | head -1 | sed -E 's/.*"([^"]+)"$/\1/')
echo "observed client IP (via Traefik) = $SEEN"; echo "$SEEN" > "$S/seen_ip"

echo "== IT-04 allow observed IP, no grant -> 403 API_NOT_AUTHORIZED"
r=$(mgmt PUT "/api/apps/$ID/ips" "{\"cidrs\":[\"$SEEN/32\"]}"); expect "set allowlist" 200 "$(code "$r")"
r=$(mgmt PUT "/api/apps/$ID/ips" '{"cidrs":["10.0.0.0/33"]}'); expect "bad CIDR rejected" 400 "$(code "$r")"
wait_code() { # want path max_s -> polls (token cache TTL 60s)
  local want=$1 p=$2 max=${3:-70} t=0 c
  while :; do c=$(code "$(open_api "$p" "${H[@]}" "${@:4}")"); [ "$c" = "$want" ] || [ $t -ge $max ] && { echo "$c"; return; }; sleep 5; t=$((t+5)); done; }
expect "allowlisted, no grant -> 403" 403 "$(wait_code 403 /openapi/mdm/v1/depts)"
r=$(open_api /openapi/mdm/v1/depts "${H[@]}"); body "$r"; echo

echo "== IT-01 grant depts only"
r=$(mgmt PUT "/api/apps/$ID/grants" '{"apiCodes":["mdm.depts"]}'); expect "grant depts" 200 "$(code "$r")"
expect "depts -> 200" 200 "$(wait_code 200 /openapi/mdm/v1/depts)"
r=$(open_api /openapi/mdm/v1/depts "${H[@]}"); body "$r" | head -c 600; echo
body "$r" | python3 -c 'import sys,json;d=json.load(sys.stdin);print("envelope keys:",sorted(d.keys()));x=d.get("data",d);print("data keys:",sorted(x.keys()) if isinstance(x,dict) else type(x).__name__)'
r=$(open_api /openapi/mdm/v1/users "${H[@]}"); expect "users without grant -> 403" 403 "$(code "$r")"; body "$r"; echo

echo "== IT-02 grant users too"
r=$(mgmt PUT "/api/apps/$ID/grants" '{"apiCodes":["mdm.depts","mdm.users"]}'); expect "grant both" 200 "$(code "$r")"
expect "users -> 200" 200 "$(wait_code 200 /openapi/mdm/v1/users)"
r=$(open_api /openapi/mdm/v1/users "${H[@]}"); body "$r" | head -c 600; echo

echo "== IT-04 spoofed forwarding headers must not pass the allowlist"
r=$(mgmt PUT "/api/apps/$ID/ips" '{"cidrs":["203.0.113.7/32"]}'); expect "allowlist only 203.0.113.7" 200 "$(code "$r")"
expect "own IP now refused" 403 "$(wait_code 403 /openapi/mdm/v1/depts)"
r=$(open_api /openapi/mdm/v1/depts "${H[@]}" -H 'X-Forwarded-For: 203.0.113.7'); expect "spoofed X-Forwarded-For refused" 403 "$(code "$r")"
r=$(open_api /openapi/mdm/v1/depts "${H[@]}" -H 'X-Real-IP: 203.0.113.7'); expect "spoofed X-Real-IP refused" 403 "$(code "$r")"
r=$(open_api /openapi/mdm/v1/depts "${H[@]}" -H 'Forwarded: for=203.0.113.7'); expect "spoofed Forwarded refused" 403 "$(code "$r")"
r=$(mgmt PUT "/api/apps/$ID/ips" "{\"cidrs\":[\"$SEEN/32\"]}"); expect "allowlist restored" 200 "$(code "$r")"
expect "own IP allowed again" 200 "$(wait_code 200 /openapi/mdm/v1/depts)"

echo "== IT-04 QPS limit 2"
codes=$(for i in $(seq 1 12); do open_api /openapi/mdm/v1/depts "${H[@]}" -o /dev/null -w '%{http_code}\n' & done; wait)
n429=$(grep -c '^429' <<<"$codes"); n200=$(grep -c '^200' <<<"$codes")
echo "12 parallel calls: 200=$n200 429=$n429"
[ "$n429" -ge 1 ] && [ "$n200" -ge 1 ] && ok "QPS limit enforced" || bad "QPS limit 200=$n200 429=$n429"
r=$(open_api /openapi/mdm/v1/depts "${H[@]}" -o /dev/null); sleep 1
r=$(open_api /openapi/mdm/v1/depts "${H[@]}" -H 'X-Probe: 1'); c=$(code "$r"); [ "$c" = 429 ] && body "$r" && echo

echo "== IT-05 other error codes"
sleep 1; r=$(open_api /openapi/mdm/v1/nothing "${H[@]}"); expect "unknown path -> 404" 404 "$(code "$r")"; body "$r"; echo
sleep 1; r=$(open_api /openapi/mdm/v1/depts "${H[@]}" -X POST); expect "POST -> 405" 405 "$(code "$r")"; body "$r"; echo

echo "== stats"
sleep 12; r=$(mgmt GET "/api/apps/$ID/stats?days=1"); expect "stats" 200 "$(code "$r")"; body "$r" | head -c 500; echo

echo "== management route through Traefik needs a platform session"
c=$(curl -sS -k --noproxy '*' --resolve "$UI:443:127.0.0.1" -o /dev/null -w '%{http_code}' "https://$UI/dataservice/api/apps")
case "$c" in 401|302|303) ok "no session -> $c";; *) bad "no session -> $c";; esac
c=$(curl -sS -k --noproxy '*' --resolve "$UI:443:127.0.0.1" -o /dev/null -w '%{http_code}' -H 'X-DTS-User: attacker' -H 'X-DTS-Roles: ROLE_OP_ADMIN' "https://$UI/dataservice/api/apps")
case "$c" in 401|302|303) ok "spoofed identity headers, no session -> $c";; *) bad "spoofed identity headers -> $c";; esac
r=$(docker exec "$DS" curl -sS -o /dev/null -w '%{http_code}' -H 'X-DTS-User: someone' -H 'X-DTS-Roles: ROLE_USER' http://127.0.0.1:8084/api/apps); expect "non OP_ADMIN -> 403" 403 "$r"

echo "== admin internal export: public paths denied, service token required inside"
for u in "https://$ADM/api/internal/open-mdm/v1/depts|$ADM" "https://$UI/admin/api/internal/open-mdm/v1/depts|$UI" "https://$API/admin/api/internal/open-mdm/v1/depts|$API"; do
  url=${u%|*}; h=${u#*|}
  c=$(curl -sS -k --noproxy '*' --resolve "$h:443:127.0.0.1" -o /dev/null -w '%{http_code}' -H 'X-DTS-Service: dts-dataservice' -H 'X-DTS-Service-Token: guess' "$url")
  [ "$c" = 403 ] || [ "$c" = 404 ] && ok "public $url -> $c" || bad "public $url -> $c"
done
c=$(docker exec "$DS" sh -c 'curl -sS -o /dev/null -w "%{http_code}" http://dts-admin:8081/api/internal/open-mdm/v1/depts'); expect "internal export without token -> 401" 401 "$c"
c=$(docker exec "$DS" sh -c 'curl -sS -o /dev/null -w "%{http_code}" -H "X-DTS-Service: dts-dataservice" -H "X-DTS-Service-Token: wrong" http://dts-admin:8081/api/internal/open-mdm/v1/depts'); expect "internal export wrong token -> 401" 401 "$c"
c=$(docker exec "$DS" sh -c 'curl -sS -o /dev/null -w "%{http_code}" -H "X-DTS-Service: dts-dataservice" -H "X-DTS-Service-Token: $DTS_DATASERVICE_TO_ADMIN_TOKEN" http://dts-admin:8081/api/internal/open-mdm/v1/depts'); expect "internal export with service token -> 200" 200 "$c"

echo "== snapshot state"
dsql "select dataset, coalesce(to_char(last_success_at,'YYYY-MM-DD HH24:MI:SS'),'-'), row_count from ds_snapshot_state order by 1" 2>&1 | head
echo "== RESULT pass=$PASS fail=$FAILN"
