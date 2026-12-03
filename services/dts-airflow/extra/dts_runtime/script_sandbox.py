"""Isolated execution of DTS script-studio Python/Shell runs.

dts-platform has no container runtime of its own. It triggers this DAG with the script in the
DagRun conf; the task starts a throwaway container from the managed dts-dbt image with the same
isolation as the platform sandbox contract (no network, read-only root, every capability dropped,
no new privileges, memory/pid/cpu limits, nobody user) and returns the exit code, timeout flag and
bounded stdout/stderr as a JSON string XCom that the platform reads back through the REST API.
"""

from __future__ import annotations

import base64
import binascii
from datetime import timedelta
import json
import os
import re
import time

DAG_ID = "dts_script_sandbox"
TASK_ID = "run_script"
CONTAINER_LABEL = "com.yuzhi.dts.script-run"
DOCKER_URL = "unix:///var/run/docker.sock"

MAX_TIMEOUT_SECONDS = 300
MAX_OUTPUT_BYTES = 64 * 1024
MAX_MEMORY_MB = 2048
MAX_PROCESSES = 256
# One environment string must stay below the kernel's 128 KiB MAX_ARG_STRLEN.
MAX_SCRIPT_B64 = 96 * 1024

_RUN_ID = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
_LIMITS = (
    ("timeoutSeconds", MAX_TIMEOUT_SECONDS),
    ("maxOutputBytes", MAX_OUTPUT_BYTES),
    ("maxMemoryMb", MAX_MEMORY_MB),
    ("maxProcesses", MAX_PROCESSES),
)
_PYTHON_BOOTSTRAP = (
    "import base64,os\n"
    "source=base64.b64decode(os.environ.pop('DTS_SCRIPT_B64'))\n"
    "exec(compile(source,'script.py','exec'),{'__name__':'__main__'})\n"
)
_SHELL_BOOTSTRAP = (
    'printf "%s" "$DTS_SCRIPT_B64" | base64 -d > /tmp/script.sh'
    " && unset DTS_SCRIPT_B64"
    " && exec bash --noprofile --norc /tmp/script.sh"
)


def parse_conf(conf):
    """Validates the platform-supplied DagRun conf; anything else is rejected."""
    if not isinstance(conf, dict):
        raise ValueError("SCRIPT_SANDBOX_CONF")
    run_id = conf.get("runId")
    if not isinstance(run_id, str) or _RUN_ID.fullmatch(run_id) is None:
        raise ValueError("SCRIPT_SANDBOX_RUN_ID")
    script_type = conf.get("scriptType")
    if script_type not in ("PYTHON", "SHELL"):
        raise ValueError("SCRIPT_SANDBOX_TYPE")
    script = conf.get("scriptB64")
    if not isinstance(script, str) or not 0 < len(script) <= MAX_SCRIPT_B64:
        raise ValueError("SCRIPT_SANDBOX_SIZE")
    try:
        base64.b64decode(script, validate=True)
    except binascii.Error as invalid:
        raise ValueError("SCRIPT_SANDBOX_ENCODING") from invalid
    spec = {"runId": run_id, "scriptType": script_type, "scriptB64": script}
    for key, upper in _LIMITS:
        value = conf.get(key)
        if isinstance(value, bool) or not isinstance(value, int) or not 0 < value <= upper:
            raise ValueError("SCRIPT_SANDBOX_LIMIT:" + key)
        spec[key] = value
    return spec


def container_options(image, spec):
    python = spec["scriptType"] == "PYTHON"
    command = (
        ["python3", "-I", "-S", "-c", _PYTHON_BOOTSTRAP]
        if python
        else ["bash", "--noprofile", "--norc", "-c", _SHELL_BOOTSTRAP]
    )
    return {
        "image": image,
        "command": command,
        "entrypoint": [],
        "name": "dts-script-" + spec["runId"],
        "labels": {CONTAINER_LABEL: spec["runId"]},
        "network_mode": "none",
        "read_only": True,
        "tmpfs": {"/tmp": "rw,noexec,nosuid,size=64m"},
        "cap_drop": ["ALL"],
        "security_opt": ["no-new-privileges"],
        "mem_limit": "%dm" % spec["maxMemoryMb"],
        "nano_cpus": 1_000_000_000,
        "pids_limit": spec["maxProcesses"],
        "user": "65534:65534",
        "working_dir": "/tmp",
        "environment": {
            "HOME": "/tmp",
            "TMPDIR": "/tmp",
            "LANG": "C.UTF-8",
            "LC_ALL": "C.UTF-8",
            "PYTHONDONTWRITEBYTECODE": "1",
            "PYTHONNOUSERSITE": "1",
            "DTS_SCRIPT_B64": spec["scriptB64"],
        },
    }


def _bounded(data, limit):
    text = data[:limit].decode("utf-8", errors="replace")
    if len(data) <= limit:
        return text
    return text + ("" if text.endswith("\n") else "\n") + "... [输出已超过 %dB 上限，已截断] ..." % limit


def run_script(spec, client, image, clock=time.monotonic, sleep=time.sleep):
    container = client.containers.create(**container_options(image, spec))
    try:
        container.start()
        deadline = clock() + spec["timeoutSeconds"]
        timed_out = False
        while True:
            container.reload()
            if container.status in ("exited", "dead"):
                break
            if clock() >= deadline:
                container.kill()
                timed_out = True
                break
            sleep(0.5)
        exit_code = -1 if timed_out else int(container.attrs["State"]["ExitCode"])
        limit = spec["maxOutputBytes"]
        stdout = _bounded(container.logs(stdout=True, stderr=False), limit)
        stderr = _bounded(container.logs(stdout=False, stderr=True), limit)
    finally:
        container.remove(force=True)
    return {"exitCode": exit_code, "timedOut": timed_out, "stdout": stdout, "stderr": stderr}


def _run_from_context(**context):
    import docker

    spec = parse_conf(context["dag_run"].conf)
    client = docker.DockerClient(base_url=DOCKER_URL)
    try:
        result = run_script(spec, client, os.environ["DBT_IMAGE"])
    finally:
        client.close()
    # A JSON string survives the XCom REST endpoint unchanged; a dict would be rendered as repr().
    return json.dumps(result, ensure_ascii=False)


def build_script_sandbox_dag():
    from airflow import DAG
    from airflow.operators.python import PythonOperator
    import pendulum

    dag = DAG(
        dag_id=DAG_ID,
        schedule=None,
        catchup=False,
        is_paused_upon_creation=False,
        start_date=pendulum.datetime(2024, 1, 1, tz="UTC"),
        max_active_runs=8,
        tags=["dts-managed", "script-sandbox"],
    )
    with dag:
        PythonOperator(
            task_id=TASK_ID,
            python_callable=_run_from_context,
            retries=0,
            execution_timeout=timedelta(seconds=MAX_TIMEOUT_SECONDS + 120),
        )
    return dag
