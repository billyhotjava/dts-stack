#!/usr/bin/env bash
set -euo pipefail
REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
FIXTURE_ROOT="$(mktemp -d)"
trap 'rm -rf -- "${FIXTURE_ROOT}"' EXIT
mkdir -p "${FIXTURE_ROOT}/project" "${FIXTURE_ROOT}/profiles" "${FIXTURE_ROOT}/bin"
python3 - "${REPO_ROOT}/services/dts-dbt/run-model-build.sh" "${FIXTURE_ROOT}" <<'PY'
from pathlib import Path
import sys
root=Path(sys.argv[2]);s=Path(sys.argv[1]).read_text()
for old,new in [('/opt/dbt',str(root/'project')),('/run/dts-dbt-runtime',str(root/'profiles')),('/run/dts-dbt-model-runs',str(root/'state')),('/usr/local/bin/verify-dbt-runtime',str(root/'bin/verify'))]:
 s=s.replace(old,new)
(root/'wrapper.sh').write_text(s)
PY
cat > "${FIXTURE_ROOT}/bin/verify" <<'VERIFY'
#!/bin/sh
exit 0
VERIFY
cat > "${FIXTURE_ROOT}/bin/awk" <<'AWK'
#!/bin/sh
for arg in "$@"; do
  case "$arg" in path=*/profiles) echo ro; exit 0 ;; esac
done
echo rw
AWK
cat > "${FIXTURE_ROOT}/bin/dbt" <<'DBT'
#!/bin/sh
while [ "$#" -gt 0 ]; do
  if [ "$1" = --target-path ]; then target=$2; fi
  shift
done
[ -n "${target:-}" ] || exit 98
if [ "${FAKE_DBT_EXIT:-0}" != 0 ]; then exit "$FAKE_DBT_EXIT"; fi
mkdir -p "$target" "$DBT_LOG_PATH"
printf '{"this_run":true}\n' > "$target/run_results.json"
printf 'this-run-log\n' > "$DBT_LOG_PATH/dbt.log"
DBT
chmod +x "${FIXTURE_ROOT}/bin/"*
lease=20000000-0000-4000-8000-000000000002
group1=10000000-0000-4000-8000-000000000001
group2=10000000-0000-4000-8000-000000000002
checksum="$(printf 'a%.0s' {1..64})"
project="${FIXTURE_ROOT}/project/.dts-scoped-runs/candidate-${checksum}"
mkdir -p "$project/target" "${FIXTURE_ROOT}/profiles/${lease}"
printf 'name: fixture\nvars:\n  dts_structure_build:\n    purpose: STRUCTURE_BUILD\n    schemaVersion: 1\n    mode: CREATE_ONLY\n' > "$project/dbt_project.yml"
checksum="$(python3 - "$project/dbt_project.yml" <<'PY_CHECKSUM'
import hashlib, pathlib, sys
print(hashlib.sha256(b'dbt_project.yml\0'+pathlib.Path(sys.argv[1]).read_bytes()+b'\0').hexdigest())
PY_CHECKSUM
)"
verified_project="${FIXTURE_ROOT}/project/.dts-scoped-runs/candidate-${checksum}"
mv "$project" "$verified_project"
project="$verified_project"
printf '{}\n' > "${FIXTURE_ROOT}/profiles/${lease}/profiles.yml"
printf 'old-artifact\n' > "$project/target/run_results.json"
PATH="${FIXTURE_ROOT}/bin:$PATH" sh "${FIXTURE_ROOT}/wrapper.sh" run-empty "$lease" "$checksum" dev model_a "${FIXTURE_ROOT}/profiles" "$group1" 3600 4
test -f "${FIXTURE_ROOT}/project/.dts-run-artifacts/${group1}/target/run_results.json"
test -f "${FIXTURE_ROOT}/project/.dts-run-artifacts/${group1}/logs/dbt.log"
grep -q old-artifact "$project/target/run_results.json"
# Seed stale output for a retry of group2; a failed invocation must not retain it.
mkdir -p "${FIXTURE_ROOT}/project/.dts-run-artifacts/${group2}/target"
printf 'stale-retry\n' > "${FIXTURE_ROOT}/project/.dts-run-artifacts/${group2}/target/run_results.json"
rc=0
PATH="${FIXTURE_ROOT}/bin:$PATH" FAKE_DBT_EXIT=2 sh "${FIXTURE_ROOT}/wrapper.sh" run-empty "$lease" "$checksum" dev model_a "${FIXTURE_ROOT}/profiles" "$group2" 3600 4 || rc=$?
[[ "$rc" == 2 ]]
test ! -e "${FIXTURE_ROOT}/project/.dts-run-artifacts/${group2}/target/run_results.json"
test -f "${FIXTURE_ROOT}/project/.dts-run-artifacts/${group1}/target/run_results.json"
echo 'dbt run outputs are isolated and stale retry artifacts are not reused'
