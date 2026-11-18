#!/usr/bin/env bash
# S10DC-180: prove that the delivered images work with networking disabled.
# Runs each image's offline-critical code paths in `docker run --network none`
# containers (removed afterwards). Needs a Docker daemon and the built images;
# not part of the static contract suite. Run it on the build host after a build,
# before packing, e.g.:
#   bash tests/verify_offline_runtime_images.sh \
#     --airflow dts-airflow-om:2.9.3-om --dbt dts-dbt:1.10.0 --addax dts-addax:6.3.0
# Defaults are read from imgversion.conf (IMAGE_AIRFLOW, IMAGE_DBT, IMAGE_ADDAX).
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE_AIRFLOW="" IMAGE_DBT="" IMAGE_ADDAX=""
if [[ -f "${REPO_ROOT}/imgversion.conf" ]]; then
  IMAGE_AIRFLOW="$(sed -nE 's/^IMAGE_AIRFLOW=(.+)$/\1/p' "${REPO_ROOT}/imgversion.conf" | tail -n1)"
  IMAGE_DBT="$(sed -nE 's/^IMAGE_DBT=(.+)$/\1/p' "${REPO_ROOT}/imgversion.conf" | tail -n1)"
  IMAGE_ADDAX="$(sed -nE 's/^IMAGE_ADDAX=(.+)$/\1/p' "${REPO_ROOT}/imgversion.conf" | tail -n1)"
fi
while [[ $# -gt 0 ]]; do
  case "$1" in
    --airflow) IMAGE_AIRFLOW="$2"; shift 2 ;;
    --dbt) IMAGE_DBT="$2"; shift 2 ;;
    --addax) IMAGE_ADDAX="$2"; shift 2 ;;
    *) echo "usage: $0 [--airflow IMAGE] [--dbt IMAGE] [--addax IMAGE]" >&2; exit 2 ;;
  esac
done

failed=()
check() {
  local name="$1"
  shift
  echo "[offline-runtime] ${name}"
  if "$@"; then
    echo "[offline-runtime] PASS ${name}"
  else
    echo "[offline-runtime] FAIL ${name}" >&2
    failed+=("${name}")
  fi
}

# Docker 18.09 on ARM64 needs seccomp=unconfined for JVM/thread-pool startup,
# like the legacy compose services.
RUN=(docker run --rm --network none --security-opt seccomp=unconfined)

airflow_imports() {
  # Same imports the managed API performs at startup, plus the PII engine that
  # would otherwise try spacy.cli.download(); /opt/airflow/extra is the runtime overlay.
  "${RUN[@]}" -v "${REPO_ROOT}/services/dts-airflow/extra:/opt/airflow/extra:ro" \
    -e PYTHONPATH=/opt/airflow/extra --entrypoint python "${IMAGE_AIRFLOW}" -c '
import os, socket
assert os.environ.get("DBT_SEND_ANONYMOUS_USAGE_STATS", "").lower() == "false", "dbt tracking not disabled"
try:
    socket.create_connection(("1.1.1.1", 53), timeout=2)
    raise SystemExit("network unexpectedly reachable")
except OSError:
    pass
import spacy
spacy.load("en_core_web_md")
from metadata.workflow.metadata import MetadataWorkflow
from openmetadata_managed_apis.workflows.ingestion.registry import build_registry
from airflow.providers.docker.operators.docker import DockerOperator
from metadata.pii.algorithms.presidio_utils import load_nlp_engine
load_nlp_engine()
import dbt.version, dts_runtime.dbt_task_factory
print("airflow-om offline imports ok; dbt", dbt.version.__version__)
'
}

airflow_no_startup_install() {
  # The upstream entrypoint pip-installs _PIP_ADDITIONAL_REQUIREMENTS; it must be unset.
  local env_dump
  env_dump="$(docker image inspect --format '{{range .Config.Env}}{{println .}}{{end}}' "${IMAGE_AIRFLOW}")"
  ! grep -q '^_PIP_ADDITIONAL_REQUIREMENTS=.' <<<"${env_dump}"
}

dbt_runtime() {
  "${RUN[@]}" "${IMAGE_DBT}" --version
  "${RUN[@]}" --entrypoint /usr/local/bin/verify-dbt-runtime "${IMAGE_DBT}" --verify-install
  [[ "$(docker image inspect --format '{{range .Config.Env}}{{println .}}{{end}}' "${IMAGE_DBT}" \
    | sed -n 's/^DBT_SEND_ANONYMOUS_USAGE_STATS=//p')" == "false" ]]
}

addax_job() {
  # A complete Addax job (stream reader -> stream writer) with no network.
  local job_dir
  job_dir="$(mktemp -d)"
  cat > "${job_dir}/job.json" <<'EOF_JOB'
{"job": {"setting": {"speed": {"channel": 1}},
 "content": {"reader": {"name": "streamreader", "parameter": {"column": [{"value": "offline", "type": "string"}], "sliceRecordCount": 3}},
             "writer": {"name": "streamwriter", "parameter": {"print": true}}}}}
EOF_JOB
  chmod 0755 "${job_dir}"
  chmod 0644 "${job_dir}/job.json"
  local rc=0
  "${RUN[@]}" -v "${job_dir}:/job:ro" "${IMAGE_ADDAX}" /job/job.json || rc=$?
  rm -rf -- "${job_dir}"
  return "${rc}"
}

[[ -n "${IMAGE_AIRFLOW}" ]] && check "dts-airflow-om ${IMAGE_AIRFLOW}: imports, spaCy model, PII engine" airflow_imports
[[ -n "${IMAGE_AIRFLOW}" ]] && check "dts-airflow-om ${IMAGE_AIRFLOW}: no startup pip install" airflow_no_startup_install
[[ -n "${IMAGE_DBT}" ]] && check "dts-dbt ${IMAGE_DBT}: runtime verify" dbt_runtime
[[ -n "${IMAGE_ADDAX}" ]] && check "dts-addax ${IMAGE_ADDAX}: stream job" addax_job

if [[ "${#failed[@]}" -gt 0 ]]; then
  echo "[offline-runtime] ${#failed[@]} check(s) failed: ${failed[*]}" >&2
  exit 1
fi
echo "[offline-runtime] all checks passed with --network none"
