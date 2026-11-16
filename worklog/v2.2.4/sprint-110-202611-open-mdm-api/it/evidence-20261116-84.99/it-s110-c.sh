#!/usr/bin/env bash
# Sprint110 IT phase C on 84.99: parameter combinations, X-Data-As-Of, 400, no-limit burst.
set -uo pipefail
cd /data/dts-stack
S=/var/tmp/s110/it; DS=dts-stack_dts-dataservice_1
API=$(grep '^HOST_API=' .env | cut -d= -f2-); SEEN=$(cat $S/seen_ip)
PASS=0; FAILN=0
ok()  { PASS=$((PASS+1)); echo "PASS $*"; }
bad() { FAILN=$((FAILN+1)); echo "FAIL $*"; }
expect() { [ "$2" = "$3" ] && ok "$1 ($3)" || bad "$1 expected=$2 actual=$3"; }
mgmt() { docker exec "$DS" curl -sS -o /dev/stdout -w '\n%{http_code}' -X "$1" -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' ${3:+--data "$3"} "http://127.0.0.1:8084$2"; }
j() { python3 -c "import sys,json;print(json.load(sys.stdin)$1)"; }

APP="it-s110-nolimit-$(date +%H%M%S)"
r=$(mgmt POST /api/apps "{\"appCode\":\"$APP\",\"appName\":\"S110 不限流测试\"}"); expect "create app without qps limit" 201 "$(tail -n1 <<<"$r")"
ID=$(sed '$d' <<<"$r" | j '["data"]["id"]'); echo "$ID" > $S/app2_id
TOKEN=$(docker exec "$DS" curl -sS -X POST -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' --data '{"ttlDays":1}' "http://127.0.0.1:8084/api/apps/$ID/tokens" | j '["data"]["token"]')
mgmt PUT "/api/apps/$ID/ips" "{\"cidrs\":[\"$SEEN/32\"]}" >/dev/null
mgmt PUT "/api/apps/$ID/grants" '{"apiCodes":["mdm.depts","mdm.users"]}' >/dev/null
H=(-H "Authorization: Bearer $TOKEN")
get() { curl -sS -k --noproxy '*' --resolve "$API:443:127.0.0.1" -D "$S/h.txt" -o "$S/b.txt" -w '%{http_code}' "${H[@]}" "https://$API/openapi/mdm/v1/$1"; }
sleep 2

echo "== IT-01/02 parameter combinations"
for ds in depts users; do
  for q in "" "?status=1" "?orgCode=9012" "?status=0&orgCode=9012"; do
    c=$(get "$ds$q"); expect "$ds$q" 200 "$c"
    asof=$(grep -i '^X-Data-As-Of:' $S/h.txt | tr -d '\r'); cc=$(grep -i '^Cache-Control:' $S/h.txt | tr -d '\r')
    echo "   $asof | $cc | body=$(head -c 120 $S/b.txt)"
    [ -n "$asof" ] && ok "$ds$q has X-Data-As-Of" || bad "$ds$q missing X-Data-As-Of"
  done
done

echo "== IT-05 400 bad parameters"
for q in "depts?status=2" "users?status=abc" "depts?orgCode=%3Cx%3E" "users?orgCode=a%20b"; do
  c=$(get "$q"); expect "$q -> 400" 400 "$c"; echo "   $(cat $S/b.txt)"
done

echo "== IT-04 no limit: 30 parallel calls all pass"
for i in $(seq 1 30); do curl -sS -k --noproxy '*' --resolve "$API:443:127.0.0.1" -o /dev/null -w '%{http_code}\n' "${H[@]}" "https://$API/openapi/mdm/v1/depts" & done > $S/burst.txt; wait
echo "   $(sort $S/burst.txt | uniq -c | tr '\n' ' ')"
[ "$(grep -c '^200' $S/burst.txt)" = 30 ] && ok "no-limit burst all 200" || bad "no-limit burst not all 200"

echo "== admin internal export JSON keys (users)"
docker exec "$DS" sh -c 'curl -sS -H "X-DTS-Service: dts-dataservice" -H "X-DTS-Service-Token: $DTS_DATASERVICE_TO_ADMIN_TOKEN" http://dts-admin:8081/api/internal/open-mdm/v1/users' | head -c 300; echo

APPN=$(mgmt GET "/api/apps/$ID" | sed '$d' | j '["data"]["appName"]')
r=$(mgmt PUT "/api/apps/$ID" "{\"appName\":\"$APPN\",\"status\":\"DISABLED\"}"); expect "leave second test app disabled" 200 "$(tail -n1 <<<"$r")"
rm -f $S/h.txt $S/b.txt
echo "== RESULT pass=$PASS fail=$FAILN"
