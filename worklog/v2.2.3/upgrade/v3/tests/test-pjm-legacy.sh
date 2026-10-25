#!/usr/bin/env bash
# lib/pjm-legacy.sh argument checks and the generated SQL, offline; Docker is a fake and is never reached
# with a valid database query. The real reconciliation is covered by integration-pjm-legacy.sh.
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
[[ $1 == inspect ]] && { echo true; exit 0; }
echo 'fake docker: unexpected call' >&2; exit 1
MOCK
chmod +x "$T/bin/docker"
export PATH="$T/bin:$PATH"
CASES=0
expect() { # NAME RC COMMAND…
 local name=$1 want=$2 rc=0; shift 2
 "$@" > "$T/$name.log" 2>&1 || rc=$?
 [[ $rc == "$want" ]] || { echo "FAIL $name expected=$want actual=$rc"; cat "$T/$name.log"; exit 1; }
 CASES=$((CASES + 1))
}
expect usage 2 bash "$HERE/lib/pjm-legacy.sh" check pg
expect mode 2 bash "$HERE/lib/pjm-legacy.sh" retire pg "$T/out"
expect relative 2 bash "$HERE/lib/pjm-legacy.sh" check pg relative/out
expect existing 2 bash "$HERE/lib/pjm-legacy.sh" check pg "$T"
expect database 2 bash "$HERE/lib/pjm-legacy.sh" check pg 'Bad-DB' "$T/out"
for value in 0s 601s 600001ms 1m abc; do expect "timeout-$value" 2 bash "$HERE/lib/pjm-legacy.sh" check pg "$T/out" "--timeout=$value"; done
expect option 2 bash "$HERE/lib/pjm-legacy.sh" check pg "$T/out" --yes
mkdir -p "$T/ev"; printf 'database=biadmin\n' > "$T/ev/run.meta"
expect noevidence 2 bash "$HERE/lib/pjm-legacy.sh" preview pg "$T/out"
expect previewyes 2 bash "$HERE/lib/pjm-legacy.sh" preview pg "$T/ev" --yes
expect retireconfirm 2 bash "$HERE/lib/pjm-legacy.sh" retire pg "$T/ev" --yes
expect retireshort 2 bash "$HERE/lib/pjm-legacy.sh" retire pg "$T/ev" --confirm-missing=abc --yes
expect retireyes 2 bash "$HERE/lib/pjm-legacy.sh" retire pg "$T/ev" --confirm-missing=$(printf '0%.0s' {1..64})
expect restorewhat 2 bash "$HERE/lib/pjm-legacy.sh" restore pg "$T/ev" --yes
expect restoretwo 2 bash "$HERE/lib/pjm-legacy.sh" restore pg "$T/ev" --ods --marts --yes
expect restoretables 2 bash "$HERE/lib/pjm-legacy.sh" restore pg "$T/ev" --to-scratch --tables=a --yes
expect restorebadtables 2 bash "$HERE/lib/pjm-legacy.sh" restore pg "$T/ev" --marts '--tables=a;b' --yes
expect restorerehearsal 2 bash "$HERE/lib/pjm-legacy.sh" restore pg "$T/ev" --to-scratch --rehearsal --yes
expect otherdb 2 bash "$HERE/lib/pjm-legacy.sh" status pg other_db "$T/ev"
expect verifyyes 2 bash "$HERE/lib/pjm-legacy.sh" verify-import pg "$T/ev" --yes
expect verifytables 2 bash "$HERE/lib/pjm-legacy.sh" verify-build pg "$T/ev" --tables=a
[[ ! -e $T/out ]] || { echo 'FAIL rejected arguments created the evidence directory'; exit 1; }

# A generated file that is not intact is refused before any database is read.
mkdir -p "$T/v3/lib" "$T/v3/sql" "$T/v3/tools"
cp "$HERE/lib/pjm-legacy.sh" "$T/v3/lib/"
sed '1s/sha256=[0-9a-f]*/sha256=bad/' "$HERE/sql/pjm-model-reconcile.sql" > "$T/v3/sql/pjm-model-reconcile.sql"
expect header 2 bash "$T/v3/lib/pjm-legacy.sh" check pg "$T/out1"
grep -q 'not generated' "$T/header.log" || { echo 'FAIL header message'; exit 1; }
awk '/^-- @@end$/ && !done { done = 1; next } { print }' "$HERE/sql/pjm-model-reconcile.sql" > "$T/v3/sql/pjm-model-reconcile.sql"
expect truncated 2 bash "$T/v3/lib/pjm-legacy.sh" check pg "$T/out2"
grep -q 'truncated' "$T/truncated.log" || { echo 'FAIL truncated message'; exit 1; }

# The committed SQL is exactly what the generator produces from the delivered PJM ZIP (repository only).
ZIP=$HERE/../../s10/it/pjm/models/pjm-dbt-model-20261020-r2-integrated.zip
if [[ -f $ZIP ]] && command -v python3 >/dev/null; then
 [[ $(head -n 1 "$HERE/sql/pjm-model-reconcile.sql") == *"sha256=$(cut -d ' ' -f 1 "$ZIP.sha256") "* ]] || { echo 'FAIL generated SQL is not from the delivered PJM ZIP'; exit 1; }
 cp "$HERE/tools/gen-pjm-reconcile.py" "$T/v3/tools/"
 python3 -I "$T/v3/tools/gen-pjm-reconcile.py" "$ZIP" > /dev/null
 cmp -s "$T/v3/sql/pjm-model-reconcile.sql" "$HERE/sql/pjm-model-reconcile.sql" && cmp -s "$T/v3/sql/pjm-ods-expected.tsv" "$HERE/sql/pjm-ods-expected.tsv" \
  || { echo 'FAIL committed SQL differs from a fresh generation; rerun tools/gen-pjm-reconcile.py'; exit 1; }
 CASES=$((CASES + 1))
fi
# Every date dependency is a parameter, and only dwd models read current_date.
! grep -qi 'current_date' "$HERE/sql/pjm-model-reconcile.sql" || { echo 'FAIL current_date left in generated SQL'; exit 1; }
[[ $(grep '^-- @@model ' "$HERE/sql/pjm-model-reconcile.sql" | awk '$5 == "t" && $4 != "dwd"' | wc -l) == 0 ]] || { echo 'FAIL date-dependent model outside dwd'; exit 1; }
grep -q "^-- @@model biz_ads_composite_derived_v2 ads f biz_dwd_project_node_v2,biz_dwd_quality_issue_v2,biz_dwd_tech_state_v2 " "$HERE/sql/pjm-model-reconcile.sql" || { echo 'FAIL dependent model does not carry the dates of its dwd tables'; exit 1; }
grep -A1 '^-- @@model biz_dwd_project_node_v2 ' "$HERE/sql/pjm-model-reconcile.sql" | grep -q 'node_id:t,.*source_row_id:t,.*etl_time:x' || { echo 'FAIL row-derived ids not technical'; exit 1; }
CASES=$((CASES + 3))
echo "PASS $CASES pjm-legacy cases; argument checks, generated SQL integrity and date parameters."
