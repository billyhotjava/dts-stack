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
import dbt.version, dts_runtime.dbt_task_factory, dts_runtime.ingestion_operator
print("airflow-om offline imports ok; dbt", dbt.version.__version__)
'
}

airflow_ingestion_operator_offline() {
  # Execute the real Airflow DockerOperator subclass (no parent class mock) inside the
  # offline airflow-om container with a stub Docker API client, proving the bound image ID
  # launches without invoking cli.images() or cli.pull().
  "${RUN[@]}" -v "${REPO_ROOT}/services/dts-airflow/extra:/opt/airflow/extra:ro" \
    -e PYTHONPATH=/opt/airflow/extra --entrypoint python "${IMAGE_AIRFLOW}" -c '
import json, tempfile
from pathlib import Path
from types import SimpleNamespace
from airflow.providers.docker.operators.docker import DockerOperator
from dts_runtime import ingestion_operator as op_mod

assert issubclass(op_mod.DtsIngestionDockerOperator, DockerOperator)

image_id = "sha256:" + "a" * 64
revision = "b" * 40
calls = {"pull": 0, "images": 0, "create": []}

class StubDockerClient:
    def inspect_image(self, ref):
        assert ref in ("dts-addax:6.3.0", image_id), f"unexpected inspect ref: {ref}"
        return {
            "Id": image_id,
            "Config": {
                "Labels": {
                    op_mod.IMAGE_CONTRACT_LABEL: "1",
                    "org.opencontainers.image.revision": revision,
                }
            },
        }
    def images(self, *args, **kwargs):
        calls["images"] += 1
        raise AssertionError("offline provider path must not call cli.images()")
    def pull(self, *args, **kwargs):
        calls["pull"] += 1
        raise AssertionError("offline provider path must not call cli.pull()")
    def create_host_config(self, **kwargs):
        return kwargs
    def create_container(self, **kwargs):
        calls["create"].append(kwargs)
        return {"Id": "c" * 64}
    def start(self, container):
        assert container == "c" * 64
    def attach(self, container, stdout=True, stderr=True, stream=True):
        return iter([b"offline-provider-ok\n"])
    def wait(self, container):
        return {"StatusCode": 0}
    def inspect_container(self, container):
        return {"Id": container, "Image": image_id, "State": {"Running": False, "Restarting": False}}
    def remove_container(self, container):
        pass

with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    dag_file = root / "dag_offline.py"
    dag_file.write_text("# stub\n", encoding="utf-8")
    control_dir = op_mod.control_directory(dag_file, "dag_offline", "run_offline")
    control_dir.mkdir(parents=True)
    manifest = {
        "schemaVersion": 1,
        "dagId": "dag_offline",
        "runId": "run_offline",
        "nonce": "f" * 32,
        "writerTaskIds": ["writer"],
        "requiresCommitRecovery": False,
        "runtimeImageContractVersion": 1,
        "runtimeImageRef": "dts-addax:6.3.0",
    }
    (control_dir / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")

    operator = op_mod.DtsIngestionDockerOperator(
        task_id="writer",
        image="dts-addax:6.3.0",
        auto_remove="never",
    )
    stub_cli = StubDockerClient()
    operator.hook = SimpleNamespace(get_conn=lambda: stub_cli, api_client=stub_cli)
    operator.__dict__["cli"] = stub_cli
    context = {
        "dag": SimpleNamespace(dag_id="dag_offline", fileloc=str(dag_file)),
        "run_id": "run_offline",
        "ti": SimpleNamespace(map_index=-1, try_number=1),
        "dag_run": SimpleNamespace(conf={"dts_stop_protocol": 1}),
    }
    operator.execute(context)

    assert calls["pull"] == 0 and calls["images"] == 0, calls
    assert len(calls["create"]) == 1, calls
    assert calls["create"][0]["image"] == image_id, calls["create"][0]
    assert (control_dir / "image.json").is_file()
    assert len(list(control_dir.glob("start-*.json"))) == 1
    assert len(list(control_dir.glob("stop-*.json"))) == 1
print("airflow-om real DockerOperator offline execution ok")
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
  if [[ "${rc}" -eq 0 ]]; then
    "${RUN[@]}" -v "${job_dir}:/job:ro" --entrypoint java "${IMAGE_ADDAX}" \
      -jar /opt/addax/addax-env-runner.jar /job/job.json || rc=$?
  fi
  rm -rf -- "${job_dir}"
  return "${rc}"
}

[[ -n "${IMAGE_AIRFLOW}" ]] && check "dts-airflow-om ${IMAGE_AIRFLOW}: imports, spaCy model, PII engine" airflow_imports
[[ -n "${IMAGE_AIRFLOW}" ]] && check "dts-airflow-om ${IMAGE_AIRFLOW}: real DockerOperator offline launch (zero pull)" airflow_ingestion_operator_offline
[[ -n "${IMAGE_AIRFLOW}" ]] && check "dts-airflow-om ${IMAGE_AIRFLOW}: no startup pip install" airflow_no_startup_install
[[ -n "${IMAGE_DBT}" ]] && check "dts-dbt ${IMAGE_DBT}: runtime verify" dbt_runtime
[[ -n "${IMAGE_ADDAX}" ]] && check "dts-addax ${IMAGE_ADDAX}: stream job" addax_job

if [[ "${#failed[@]}" -gt 0 ]]; then
  echo "[offline-runtime] ${#failed[@]} check(s) failed: ${failed[*]}" >&2
  exit 1
fi
echo "[offline-runtime] all checks passed with --network none"
