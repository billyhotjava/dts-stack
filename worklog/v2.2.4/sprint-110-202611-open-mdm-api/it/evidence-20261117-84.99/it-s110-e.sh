#!/usr/bin/env bash
# Sprint110 IT phase E on 84.99: push coded test master data through the official MDM receive endpoint,
# then compare the open API output field by field (IT-01/02) and capture the first-deploy 503 (IT-05).
# Test codes all start with IT110 / it110 so they are easy to tell apart from real data.
set -uo pipefail
cd /data/dts-stack
S=/var/tmp/s110/it; DS=dts-stack_dts-dataservice_1; ADMIN=dts-stack_dts-admin_1
API=$(grep '^HOST_API=' .env | cut -d= -f2-); ID=$(cat $S/app2_id)
PASS=0; FAILN=0
ok()  { PASS=$((PASS+1)); echo "PASS $*"; }
bad() { FAILN=$((FAILN+1)); echo "FAIL $*"; }
expect() { [ "$2" = "$3" ] && ok "$1 ($3)" || bad "$1 expected=$2 actual=$3"; }
mgmt() { docker exec "$DS" curl -sS -o /dev/stdout -w '\n%{http_code}' -X "$1" -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' ${3:+--data "$3"} "http://127.0.0.1:8084$2"; }
dsq() { docker exec dts-stack_dts-pg_1 sh -c 'psql -U "$POSTGRES_USER" -d dts_dataservice -Atc "$1"' _ "$1"; }
adq() { docker exec dts-stack_dts-pg_1 sh -c 'psql -U "$POSTGRES_USER" -d dts_admin -Atc "$1"' _ "$1"; }

echo "== images: $(docker inspect -f '{{.Config.Image}} {{.Image}}' $ADMIN) | $(docker inspect -f '{{.Config.Image}} {{.Image}}' $DS)"

# ---------------------------------------------------------------- 1. push test master data
cat > $S/mdm-it110.json <<'EOF'
{
  "desp": { "dataRange": "IT110", "sendTime": 1763337600 },
  "orgIt": [
    { "deptCode": "IT110",   "deptName": "S110测试所",   "shortName": "测试所", "parentCode": "90",    "orgCode": "IT110", "status": "1", "sort": "1",  "type": "0" },
    { "deptCode": "IT11001", "deptName": "S110测试一部", "shortName": "一部",   "parentCode": "IT110", "orgCode": "IT110", "status": "1", "sort": "10", "type": "1" },
    { "deptCode": "IT11002", "deptName": "S110已停用部",                        "parentCode": "IT110", "orgCode": "IT110", "status": "0", "sort": "20", "type": "1" },
    { "deptCode": "IT11003", "deptName": "S110孤立部",                          "parentCode": "IT119", "orgCode": "IT110", "status": "1", "sort": "30", "type": "1" }
  ],
  "user": [
    { "userCode": "it110u01", "userName": "张测一", "deptCode": "IT11001", "orgCode": "IT110", "status": "1", "sort": "1", "diepId": "IT110-D01",
      "securityLevel": "0", "identityCard": "000000199001010001", "partnerCodes": ["it110u01_jz1", "it110u01_jz2"] },
    { "userCode": "it110u02", "userName": "李测二", "deptCode": "IT11001", "orgCode": "IT110", "status": "0", "sort": "2", "diepId": "IT110-D02",
      "securityLevel": "1", "identityCard": "000000199001010002" },
    { "userCode": "it110u03", "userName": "王测三", "deptCode": "IT11002", "orgCode": "IT110", "status": "1", "sort": "3", "diepId": "IT110-D03",
      "securityLevel": "2", "partnerCodes": "it110u03_jz" },
    { "userCode": "it110u04", "userName": "赵测四", "deptCode": "IT11001", "orgCode": "IT110", "status": "1", "sort": "4", "diepId": "IT110-D04",
      "securityLevel": "3" },
    { "userCode": "it110u05", "userName": "钱测五", "deptCode": "IT11003", "orgCode": "IT110", "status": "1", "sort": "5", "diepId": "IT110-D05" }
  ]
}
EOF
# created_date is stored as UTC without a time zone, so select by record id instead of by time.
MAXR=$(adq "select coalesce(max(id),0) from person_import_record")
# The callback token is expanded inside the admin container and never printed.
# The test file is streamed on stdin to curl inside the container; nothing is copied into the container.
r=$(docker exec -i $ADMIN sh -c 'curl -sS -o /dev/stdout -w "\n%{http_code}" -H "X-Signature: $DTS_MDM_GATEWAY_CALLBACK_AUTH_TOKEN" -F dataType=orgIt -F "file=@-;filename=mdm-it110.json" http://127.0.0.1:8081/api/mdm/receive' < $S/mdm-it110.json)
expect "MDM receive accepted" 200 "$(tail -n1 <<<"$r")"
for i in $(seq 1 30); do
  n=$(adq "select count(*) from person_import_record where person_code like 'it110u%' and status='SUCCESS' and id > $MAXR")
  [ "$n" = 5 ] && break; sleep 3
done
expect "5 persons applied" 5 "$n"
echo "admin organization_node (deptCode | parent_code | mdm_parent_code | status):"
adq "select dept_code, coalesce(parent_code,'<null>'), coalesce(mdm_parent_code,'<null>'), status from organization_node where dept_code like 'IT110%' order by dept_code"
expect "orphan dept keeps MDM parent" "IT119" "$(adq "select mdm_parent_code from organization_node where dept_code='IT11003'")"
echo "admin_keycloak_user (username | person_code | level | mdm_enabled):"
adq "select username, person_code, person_security_level, mdm_enabled from admin_keycloak_user where person_code like 'it110u%' order by person_code"

# ---------------------------------------------------------------- 2. wait for the dataservice snapshot
for i in $(seq 1 40); do
  n=$(dsq "select count(*) from ds_mdm_user_snapshot where user_code like 'it110u%'"); [ "$n" = 5 ] && break; sleep 10
done
expect "dataservice snapshot has the 5 persons" 5 "$n"
docker logs --since 10m $ADMIN 2>&1 | grep 'security-level-unknown' | tail -1 | sed 's/^/admin log: /'
docker logs --since 10m $ADMIN 2>&1 | grep -q 'security-level-unknown count=1 .*it110u04=3' && ok "out-of-range level logged once per export" || bad "no security-level-unknown log"

# ---------------------------------------------------------------- 3. open API field comparison
APPN=$(mgmt GET "/api/apps/$ID" | sed '$d' | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["appName"])')
r=$(mgmt PUT "/api/apps/$ID" "{\"appName\":\"$APPN\",\"status\":\"ACTIVE\"}"); expect "enable test app" 200 "$(tail -n1 <<<"$r")"
TOKEN=$(docker exec "$DS" curl -sS -X POST -H 'X-DTS-User: it-s110-probe' -H 'X-DTS-Roles: ROLE_OP_ADMIN' -H 'Content-Type: application/json' --data '{"ttlDays":1}' "http://127.0.0.1:8084/api/apps/$ID/tokens" | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["token"])')
get() { curl -sS -k --noproxy '*' --resolve "$API:443:127.0.0.1" -o "$2" -w '%{http_code}' -H "Authorization: Bearer $TOKEN" "https://$API/openapi/mdm/v1/$1"; }
expect "GET depts" 200 "$(get depts $S/e-depts.json)"
expect "GET users" 200 "$(get users $S/e-users.json)"
python3 - "$S/e-depts.json" "$S/e-users.json" <<'PY'
import json, re, sys
depts = {d["deptCode"]: d for d in json.load(open(sys.argv[1]))["data"]}
users = {u["userCode"]: u for u in json.load(open(sys.argv[2]))["data"]}
T = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d$")
exp_d = {
  "IT110":   dict(diepId="", type="部门", deptName="S110测试所",   shortName="测试所", parentCode="90",    status="1", sort="1",  orgCode="IT110"),
  "IT11001": dict(diepId="", type="部门", deptName="S110测试一部", shortName="一部",   parentCode="IT110", status="1", sort="10", orgCode="IT110"),
  "IT11002": dict(diepId="", type="部门", deptName="S110已停用部", shortName="",       parentCode="IT110", status="0", sort="20", orgCode="IT110"),
  "IT11003": dict(diepId="", type="部门", deptName="S110孤立部",   shortName="",       parentCode="IT119", status="1", sort="30", orgCode="IT110"),
}
exp_u = {
  "it110u01": dict(diepId="IT110-D01", userName="张测一", status=1, sort="1", identityCard="", securityLevel="0", orgCode="IT110", deptCode="IT11001", partnerCodes="it110u01_jz1,it110u01_jz2"),
  "it110u02": dict(diepId="IT110-D02", userName="李测二", status=0, sort="2", identityCard="", securityLevel="1", orgCode="IT110", deptCode="IT11001", partnerCodes=""),
  "it110u03": dict(diepId="IT110-D03", userName="王测三", status=1, sort="3", identityCard="", securityLevel="2", orgCode="IT110", deptCode="IT11002", partnerCodes="it110u03_jz"),
  "it110u04": dict(diepId="IT110-D04", userName="赵测四", status=1, sort="4", identityCard="", securityLevel="0", orgCode="IT110", deptCode="IT11001", partnerCodes=""),
  "it110u05": dict(diepId="IT110-D05", userName="钱测五", status=1, sort="5", identityCard="", securityLevel="0", orgCode="IT110", deptCode="IT11003", partnerCodes=""),
  # DTS-local person (no MDM record): account name as userCode, MDM-only fields empty
  "xiezm":    dict(diepId="", status=1, sort="", identityCard="", securityLevel="0", deptCode="1204", partnerCodes=""),
}
bad = 0
def check(kind, got, exp, times):
    global bad
    for code, fields in exp.items():
        row = got.get(code)
        if row is None:
            print(f"FAIL {kind} {code} missing"); bad += 1; continue
        diff = {k: (v, row.get(k)) for k, v in fields.items() if row.get(k) != v}
        tbad = [t for t in times if not T.match(row.get(t, ""))]
        if diff or tbad:
            print(f"FAIL {kind} {code} diff(expected,actual)={diff} badTimes={tbad}"); bad += 1
        else:
            print(f"PASS {kind} {code} all {len(fields) + len(times)} fields")
check("dept", depts, exp_d, ["createTime", "changeTime"])
check("user", users, exp_u, ["createTime", "updateTime"])
for builtin in ("sysadmin", "authadmin", "auditadmin", "opadmin"):
    if builtin in users:
        print(f"FAIL builtin account {builtin} exported"); bad += 1
text = open(sys.argv[2]).read()
if "000000199001010001" in text or "000000199001010002" in text:
    print("FAIL identity numbers leaked"); bad += 1
else:
    print("PASS identity numbers never returned")
print(f"field-compare bad={bad}")
PY
r=$(curl -sS -k --noproxy '*' --resolve "$API:443:127.0.0.1" -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $TOKEN" "https://$API/openapi/mdm/v1/users?status=0&orgCode=IT110")
expect "filter status=0&orgCode=IT110" 200 "$r"
n=$(curl -sS -k --noproxy '*' --resolve "$API:443:127.0.0.1" -H "Authorization: Bearer $TOKEN" "https://$API/openapi/mdm/v1/users?status=0&orgCode=IT110" | python3 -c 'import sys,json;print(",".join(sorted(u["userCode"] for u in json.load(sys.stdin)["data"])))')
expect "filter returns only the disabled test person" "it110u02" "$n"

# ---------------------------------------------------------------- 4. first-deploy 503 (empty snapshot)
echo "== first deploy: empty snapshot answers 503 until the first sync (about 15s after start)"
docker stop $DS >/dev/null
dsq "delete from ds_mdm_user_snapshot; delete from ds_mdm_dept_snapshot; delete from ds_snapshot_state" >/dev/null
docker start $DS >/dev/null; T0=$(date +%s)
first503=""; first200=""
for i in $(seq 1 90); do
  c=$(curl -sS -k --noproxy '*' --resolve "$API:443:127.0.0.1" -o $S/e-503.json -w '%{http_code}' -H "Authorization: Bearer $TOKEN" "https://$API/openapi/mdm/v1/users" 2>/dev/null)
  t=$(( $(date +%s) - T0 ))
  if [ "$c" = 503 ] && [ -z "$first503" ]; then first503=$t; echo "  t=${t}s 503 body: $(head -c 200 $S/e-503.json)"; fi
  if [ "$c" = 200 ]; then first200=$t; break; fi
  sleep 1
done
[ -n "$first503" ] && ok "503 before the first sync (t=${first503}s)" || bad "no 503 seen"
[ -n "$first200" ] && ok "200 after the first sync (t=${first200}s)" || bad "never became 200"
n=$(dsq "select count(*) from ds_mdm_user_snapshot where user_code like 'it110u%'"); expect "snapshot rebuilt" 5 "$n"

# ---------------------------------------------------------------- leave the test app disabled
r=$(mgmt PUT "/api/apps/$ID" "{\"appName\":\"$APPN\",\"status\":\"DISABLED\"}"); expect "disable test app" 200 "$(tail -n1 <<<"$r")"
echo "== RESULT pass=$PASS fail=$FAILN (field comparison counted separately above)"
