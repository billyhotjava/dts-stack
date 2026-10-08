#!/usr/bin/env bash
set -euo pipefail
REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT
source "${REPO_ROOT}/bin/lib/dts-runtime-files.sh"
FIXTURE="${TMP_DIR}/stack"
(
  umask 0077
  mkdir -p "${FIXTURE}/services/dts-airflow/extra/dts_runtime" \
    "${FIXTURE}/services/dts-airflow/plugins" "${FIXTURE}/services/dts-airflow/config" \
    "${FIXTURE}/services/dts-platform/drivers" "${FIXTURE}/services/dts-dbt/target" \
    "${FIXTURE}/services/dts-dbt/profiles" "${FIXTURE}/services/certs" \
    "${FIXTURE}/services/dts-pg/data"
  printf 'fixture = 23\n' > "${FIXTURE}/services/dts-airflow/extra/dts_runtime/factory.py"
  printf '#!/bin/sh\nexit 0\n' > "${FIXTURE}/services/dts-airflow/extra/launch.sh"
  printf 'plugin\n' > "${FIXTURE}/services/dts-airflow/plugins/plugin.py"
  printf 'driver\n' > "${FIXTURE}/services/dts-platform/drivers/driver.jar"
  printf 'site-config\n' > "${FIXTURE}/services/dts-airflow/config/site.cfg"
  printf '{}\n' > "${FIXTURE}/services/dts-dbt/target/manifest.json"
  printf 'private profile\n' > "${FIXTURE}/services/dts-dbt/profiles/profiles.yml"
  printf 'private key\n' > "${FIXTURE}/services/certs/site.key"
  printf 'database state\n' > "${FIXTURE}/services/dts-pg/data/state"
)
# Remove accidental write grants as well as adding the required read grants.
chmod 0777 "${FIXTURE}/services/dts-airflow/extra/dts_runtime/factory.py"
dts_prepare_runtime_permissions "${FIXTURE}"
dts_prepare_runtime_permissions "${FIXTURE}"
python3 - "${FIXTURE}" <<'PY_MODES'
from pathlib import Path
import stat, sys
root = Path(sys.argv[1])
expected = {
    'services/dts-airflow/extra': 0o755,
    'services/dts-airflow/extra/dts_runtime/factory.py': 0o644,
    'services/dts-airflow/extra/launch.sh': 0o755,
    'services/dts-airflow/plugins/plugin.py': 0o644,
    'services/dts-platform/drivers/driver.jar': 0o644,
    'services/dts-airflow/config': 0o700,
    'services/dts-airflow/config/site.cfg': 0o600,
    'services/dts-dbt': 0o711,
    'services/dts-dbt/target': 0o755,
    'services/dts-dbt/target/manifest.json': 0o644,
    'services/dts-dbt/profiles': 0o700,
    'services/dts-dbt/profiles/profiles.yml': 0o600,
    'services/certs/site.key': 0o600,
    'services/dts-pg/data/state': 0o600,
}
for rel, mode in expected.items():
    actual = stat.S_IMODE((root / rel).stat().st_mode)
    assert actual == mode, (rel, oct(actual), oct(mode))
PY_MODES

# Reject links without changing the private file to which they point.
ln -s "${FIXTURE}/services/certs/site.key" "${FIXTURE}/services/dts-airflow/extra/private.py"
if dts_prepare_runtime_permissions "${FIXTURE}"; then
  echo 'expected runtime symlink rejection' >&2
  exit 1
fi
[[ "$(stat -c %a "${FIXTURE}/services/certs/site.key")" == 600 ]]
rm "${FIXTURE}/services/dts-airflow/extra/private.py"

# chmod errors must survive even when the caller uses if/|| (Bash disables errexit).
chmod() { return 42; }
if dts_prepare_runtime_permissions "${FIXTURE}"; then
  echo 'expected permission preparation failure' >&2
  exit 1
fi
unset -f chmod

RECORD="${TMP_DIR}/compose.calls"
fake_compose() {
  printf '%s\n' "$*" >> "${RECORD}"
  return "${FAKE_IMPORT_EXIT:-0}"
}
dts_check_airflow_runtime_import $'dts-platform\ndts-airflow-webserver\ndts-airflow-scheduler\ndts-airflow-triggerer' fake_compose
[[ "$(wc -l < "${RECORD}")" == 3 ]]
FAKE_IMPORT_EXIT=1
if dts_check_airflow_runtime_import dts-airflow-scheduler fake_compose; then
  echo 'expected import postcheck failure' >&2
  exit 1
fi
unset FAKE_IMPORT_EXIT

# Real UID 50000 reads the normalized code and exported artifact; ingestion
# must distinguish permission denial from an optional absent artifact.
cp "${REPO_ROOT}/services/dts-openmetadata/ingestion/run-dbt-ingestion.sh" "${TMP_DIR}/ingestion.sh"
chmod 0755 "${TMP_DIR}" "${FIXTURE}" "${FIXTURE}/services" "${FIXTURE}/services/dts-airflow" "${TMP_DIR}/ingestion.sh"
python3 - "${FIXTURE}" "${TMP_DIR}/ingestion.sh" <<'PY_ACCESS'
import os, subprocess, sys
from pathlib import Path
root, script = Path(sys.argv[1]), sys.argv[2]
if os.geteuid() != 0:
    print('UID 50000 operation checks require root; file modes verified')
    raise SystemExit(0)

def consumer_identity():
    os.setgroups([])
    os.setgid(0)
    os.setuid(50000)

probe = subprocess.run([sys.executable, '-c',
    'import pathlib,sys; r=pathlib.Path(sys.argv[1]); '
    'assert "fixture = 23" in (r/"services/dts-airflow/extra/dts_runtime/factory.py").read_text(); '
    'assert "{}" in (r/"services/dts-dbt/target/manifest.json").read_text() ', str(root)],
    preexec_fn=consumer_identity)
assert probe.returncode == 0

target = root / 'services/dts-dbt/target'
(target / 'manifest.json').unlink()
env = dict(os.environ, DBT_MANIFEST_PATH=str(target / 'manifest.json'),
    DBT_RUN_RESULTS_PATH=str(target / 'run_results.json'), DBT_CATALOG_PATH=str(target / 'catalog.json'))
missing = subprocess.run(['sh', script], env=env, preexec_fn=consumer_identity,
    stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True)
assert missing.returncode == 0 and 'dbt_artifacts_not_found' in missing.stderr, missing.stderr
target.chmod(0o700)
denied = subprocess.run(['sh', script], env=env, preexec_fn=consumer_identity,
    stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True)
assert denied.returncode != 0 and 'dbt_artifact_access_failed' in denied.stderr, denied.stderr
print('UID 50000 actual reads and ingestion permission-error handling passed')
PY_ACCESS

echo 'runtime permissions and import postchecks OK'
