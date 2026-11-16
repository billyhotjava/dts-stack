#!/bin/sh
set -eu

PROJECT_ROOT=/opt/dbt
PROFILE_ROOT=/run/dts-dbt-runtime
STATE_ROOT=/run/dts-dbt-model-runs
RUNTIME_VERIFIER=/usr/local/bin/verify-dbt-runtime

fail() {
  code=$1
  message=$2
  printf '{"status":"FAILED","code":"%s","message":"%s"}\n' \
    "$code" "$message" >&2
  exit 64
}

# Run the owned probe directly; libc's access/X_OK result is not execution evidence.
# Preserve a verifier's structured failure and its actual exit status.
require_runtime_check() {
  fallback_code=$1
  shift
  if probe_output=$("$@" 2>&1); then
    return 0
  else
    probe_status=$?
  fi
  printf '%s\n' "$probe_output" >&2
  if ! printf '%s\n' "$probe_output" | grep -Eq '"code"[[:space:]]*:[[:space:]]*"DBT_RUNTIME_[A-Z0-9_]+"'; then
    printf '{"status":"FAILED","code":"%s","message":"Runtime probe failed","exitCode":%s}\n' \
      "$fallback_code" "$probe_status" >&2
  fi
  exit "$probe_status"
}

require_uuid() {
  value=$1
  printf '%s\n' "$value" \
    | grep -Eq '^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$' \
    || fail DBT_MANAGED_RUN_ID_INVALID 'Managed run id is invalid'
}

require_checksum() {
  value=$1
  printf '%s\n' "$value" | grep -Eq '^[0-9a-f]{64}$' \
    || fail DBT_MANAGED_BUNDLE_INVALID 'Project bundle checksum is invalid'
}

require_target() {
  value=$1
  printf '%s\n' "$value" | grep -Eq '^[A-Za-z_][A-Za-z0-9_-]{0,127}$' \
    || fail DBT_MANAGED_TARGET_INVALID 'dbt target is invalid'
}

cleanup_state() {
  if [ -d "$state_dir" ] && [ ! -L "$state_dir" ]; then
    rm -f -- "$state_dir/pid"
    rmdir -- "$state_dir" 2>/dev/null || true
  fi
}

cleanup_execution() {
  if [ -n "${child_pid:-}" ] && kill -0 "$child_pid" 2>/dev/null; then
    kill -TERM -- "-$child_pid" 2>/dev/null || true
  fi
  cleanup_state
}

process_matches_run() {
  expected_pid=$1
  expected_run_id=$2
  [ -r "/proc/$expected_pid/cmdline" ] || return 1
  command_line=$(tr '\000' ' ' < "/proc/$expected_pid/cmdline")
  case "$command_line" in
    *"dbt build"*"$PROFILE_ROOT/$expected_run_id"*) return 0 ;;
    *"dbt run"*"$PROFILE_ROOT/$expected_run_id"*) return 0 ;;
    *) return 1 ;;
  esac
}

require_mount_mode() {
  mount_path=$1
  required_mode=$2
  mount_options=$(awk -v path="$mount_path" '$2 == path { print $4 }' /proc/mounts | tail -n 1)
  case ",$mount_options," in
    *",$required_mode,"*) return 0 ;;
    *) fail DBT_MANAGED_MOUNT_INVALID 'Managed dbt mount mode is invalid' ;;
  esac
}

# Recheck the immutable input at the execution boundary, including retries that reuse an old Airflow XCom.
require_structure_project() {
  python3 - "$1" "$2" <<'PY'
import hashlib
import json
from pathlib import Path
import sys
import yaml

def reject(code, message):
    print(json.dumps({"status": "FAILED", "code": code, "message": message}), file=sys.stderr)
    raise SystemExit(64)

project = Path(sys.argv[1])
expected = sys.argv[2]
try:
    paths = list(project.rglob("*"))
    if any(path.is_symlink() for path in paths):
        reject("MATERIALIZATION_BUNDLE_CONFLICT", "Scoped project contains a symbolic link")
    files = [path for path in paths if path.is_file()]
    files.sort(key=lambda path: path.relative_to(project).as_posix().encode("utf-16-be"))
    digest = hashlib.sha256()
    total_bytes = 0
    for path in files:
        relative = path.relative_to(project)
        if path.name == ".dts-active" or relative.parts[0] in {"target", "logs"}:
            continue
        digest.update(relative.as_posix().encode("utf-8"))
        digest.update(b"\0")
        file_bytes = 0
        with path.open("rb") as content:
            for chunk in iter(lambda: content.read(65536), b""):
                file_bytes += len(chunk)
                total_bytes += len(chunk)
                if file_bytes > 5 * 1024 * 1024:
                    reject("MATERIALIZATION_ARTIFACT_TOO_LARGE", "Scoped project file exceeds its size limit")
                if total_bytes > 100 * 1024 * 1024:
                    reject("MATERIALIZATION_BUNDLE_TOO_LARGE", "Scoped project exceeds its size limit")
                digest.update(chunk)
        digest.update(b"\0")
    if digest.hexdigest() != expected:
        reject("MATERIALIZATION_BUNDLE_CONFLICT", "Scoped project does not match its bundle checksum")
    document = yaml.safe_load((project / "dbt_project.yml").read_text(encoding="utf-8"))
except OSError:
    reject("MATERIALIZATION_BUNDLE_READ_FAILED", "Unable to read scoped project")
except yaml.YAMLError:
    reject("MATERIALIZATION_BUNDLE_INVALID", "Scoped dbt project configuration is invalid")

variables = document.get("vars") if isinstance(document, dict) else None
proof = variables.get("dts_structure_build") if isinstance(variables, dict) else None
if not (isinstance(proof, dict)
        and proof.get("purpose") == "STRUCTURE_BUILD"
        and type(proof.get("schemaVersion")) is int
        and proof["schemaVersion"] == 1
        and proof.get("mode") == "CREATE_ONLY"):
    reject("MODEL_STRUCTURE_PROJECT_OBSOLETE",
           "This structure task uses an old project; start a new structure build from the model")
PY
}

stop_run() {
  [ "$#" -eq 1 ] \
    || fail DBT_MANAGED_ARGUMENTS_INVALID 'stop requires one managed run id'
  run_id=$1
  require_uuid "$run_id"
  state_dir="$STATE_ROOT/$run_id"
  if [ ! -e "$state_dir" ] && [ ! -L "$state_dir" ]; then
    return 0
  fi
  [ -d "$state_dir" ] && [ ! -L "$state_dir" ] \
    || fail DBT_MANAGED_STATE_INVALID 'Managed run state is invalid'
  [ -f "$state_dir/pid" ] && [ ! -L "$state_dir/pid" ] \
    || fail DBT_MANAGED_STATE_INVALID 'Managed run pid is unavailable'
  pid=$(sed -n '1p' "$state_dir/pid")
  printf '%s\n' "$pid" | grep -Eq '^[1-9][0-9]*$' \
    || fail DBT_MANAGED_STATE_INVALID 'Managed run pid is invalid'
  if ! kill -0 "$pid" 2>/dev/null; then
    cleanup_state
    return 0
  fi
  process_matches_run "$pid" "$run_id" \
    || fail DBT_MANAGED_PROCESS_MISMATCH 'Managed run process identity does not match'

  kill -TERM -- "-$pid" 2>/dev/null || true
  count=0
  while kill -0 "$pid" 2>/dev/null && [ "$count" -lt 100 ]; do
    sleep 0.1
    count=$((count + 1))
  done
  if kill -0 "$pid" 2>/dev/null; then
    process_matches_run "$pid" "$run_id" \
      || fail DBT_MANAGED_PROCESS_MISMATCH 'Managed run process identity changed'
    kill -KILL -- "-$pid" 2>/dev/null || true
  fi
  count=0
  while kill -0 "$pid" 2>/dev/null && [ "$count" -lt 100 ]; do
    sleep 0.1
    count=$((count + 1))
  done
  kill -0 "$pid" 2>/dev/null \
    && fail DBT_MANAGED_STOP_UNCONFIRMED 'Managed run did not stop'
  cleanup_state
}

# $1: "run" computes models; "build" also runs tests; "run-empty" creates structures only
# (dbt run --empty --full-refresh): no upstream rows are read and no tests run.
build_run() {
  dbt_action=$1
  shift
  [ "$#" -eq 6 ] || [ "$#" -eq 8 ] \
    || fail DBT_MANAGED_ARGUMENTS_INVALID 'build requires managed identity and an optional execution budget'
  run_id=$1
  bundle_checksum=$2
  target_name=$3
  selector=$4
  supplied_profile_root=$5
  group_id=$6
  # Six-argument invocations from the supported previous runtime still get finite ceilings.
  execution_timeout=${7-3600}
  execution_threads=${8-4}
  printf '%s\n' "$execution_timeout" | grep -Eq '^[1-9][0-9]{0,4}$' \
    && [ "$execution_timeout" -le 86400 ] \
    || fail DBT_EXECUTION_BUDGET_INVALID 'Execution timeout must be between 1 and 86400 seconds'
  printf '%s\n' "$execution_threads" | grep -Eq '^[1-9][0-9]?$' \
    && [ "$execution_threads" -le 32 ] \
    || fail DBT_EXECUTION_BUDGET_INVALID 'Execution threads must be between 1 and 32'
  command -v timeout >/dev/null 2>&1 \
    || fail DBT_RUNTIME_EXECUTION_TIMER_UNAVAILABLE 'Managed execution timer is unavailable'

  require_uuid "$group_id"
  require_uuid "$run_id"
  require_checksum "$bundle_checksum"
  require_target "$target_name"
  [ "$supplied_profile_root" = "$PROFILE_ROOT" ] \
    || fail DBT_MANAGED_PROFILE_ROOT_INVALID 'Runtime profile root is invalid'
  [ -n "$selector" ] \
    || fail DBT_MANAGED_SELECTOR_INVALID 'dbt selector is invalid'
  selector_newlines=$(printf '%s' "$selector" | wc -l | tr -d '[:space:]')
  [ "$selector_newlines" = 0 ] \
    || fail DBT_MANAGED_SELECTOR_INVALID 'dbt selector is invalid'
  if printf '%s' "$selector" | LC_ALL=C grep -q '[[:cntrl:]]'; then
    fail DBT_MANAGED_SELECTOR_INVALID 'dbt selector is invalid'
  fi

  project_dir="$PROJECT_ROOT/.dts-scoped-runs/candidate-$bundle_checksum"
  profile_dir="$PROFILE_ROOT/$run_id"
  [ -d "$project_dir" ] && [ ! -L "$project_dir" ] \
    || fail DBT_MANAGED_PROJECT_UNAVAILABLE 'Scoped dbt project is unavailable'
  [ -f "$project_dir/dbt_project.yml" ] && [ ! -L "$project_dir/dbt_project.yml" ] \
    || fail DBT_MANAGED_PROJECT_INVALID 'Scoped dbt project is invalid'
  [ -d "$profile_dir" ] && [ ! -L "$profile_dir" ] \
    || fail DBT_MANAGED_PROFILE_UNAVAILABLE 'Runtime profile lease is unavailable'
  [ -f "$profile_dir/profiles.yml" ] && [ ! -L "$profile_dir/profiles.yml" ] \
    || fail DBT_MANAGED_PROFILE_INVALID 'Runtime profile lease is invalid'
  if [ "$dbt_action" = run-empty ]; then
    require_structure_project "$project_dir" "$bundle_checksum"
  fi
  require_mount_mode "$PROJECT_ROOT" rw
  require_mount_mode "$PROFILE_ROOT" ro
  [ -f "$RUNTIME_VERIFIER" ] \
    || fail DBT_RUNTIME_VERIFIER_UNAVAILABLE 'dbt runtime verifier file is missing'
  command -v flock >/dev/null 2>&1 \
    || fail DBT_MANAGED_LOCK_UNAVAILABLE 'Managed dbt execution lock is unavailable'
  require_runtime_check DBT_RUNTIME_THREAD_PROBE_FAILED python3 - <<'PY_THREAD'
import json
import sys
import threading

try:
    thread = threading.Thread(target=lambda: None)
    thread.start()
    thread.join()
except (RuntimeError, OSError) as failure:
    print(json.dumps({"status": "FAILED", "code": "DBT_RUNTIME_THREAD_START_FAILED",
                      "message": "Unable to start a runtime thread; inspect security policy and resource limits",
                      "errorType": type(failure).__name__, "errno": getattr(failure, "errno", None)}))
    sys.exit(64)
PY_THREAD
  require_runtime_check DBT_RUNTIME_VERIFIER_FAILED "$RUNTIME_VERIFIER" --verify-install

  umask 077
  if [ -e "$STATE_ROOT" ] || [ -L "$STATE_ROOT" ]; then
    [ -d "$STATE_ROOT" ] && [ ! -L "$STATE_ROOT" ] \
      || fail DBT_MANAGED_STATE_INVALID 'Managed run state root is invalid'
  else
    mkdir -m 0700 "$STATE_ROOT" \
      || fail DBT_MANAGED_STATE_INVALID 'Unable to create managed run state root'
  fi
  state_dir="$STATE_ROOT/$run_id"
  if [ -e "$state_dir" ] || [ -L "$state_dir" ]; then
    [ -d "$state_dir" ] && [ ! -L "$state_dir" ] \
      || fail DBT_MANAGED_STATE_INVALID 'Managed run state is invalid'
    if [ -f "$state_dir/pid" ] && [ ! -L "$state_dir/pid" ]; then
      existing_pid=$(sed -n '1p' "$state_dir/pid")
      if printf '%s\n' "$existing_pid" | grep -Eq '^[1-9][0-9]*$' \
        && kill -0 "$existing_pid" 2>/dev/null; then
        fail DBT_MANAGED_RUN_ACTIVE 'Managed run is already active'
      fi
    fi
    cleanup_state
  fi
  mkdir -m 0700 "$state_dir" \
    || fail DBT_MANAGED_STATE_INVALID 'Unable to create managed run state'
  run_output_root="$PROJECT_ROOT/.dts-run-artifacts"
  run_output_dir="$run_output_root/$group_id"
  [ ! -L "$run_output_root" ] && [ ! -L "$run_output_dir" ] && [ ! -L "$run_output_dir/logs" ] \
    || fail DBT_MANAGED_OUTPUT_INVALID 'Managed run output path is invalid'
  mkdir -p -m 0700 "$run_output_dir" \
    || fail DBT_MANAGED_OUTPUT_UNAVAILABLE 'Unable to create managed run output directory'
  # A retried run may keep its Airflow attempt logs, but must never reuse old dbt results.
  rm -rf -- "$run_output_dir/target" \
    || fail DBT_MANAGED_OUTPUT_UNAVAILABLE 'Unable to clear previous run results'
  child_pid=''
  trap 'cleanup_execution' EXIT
  trap 'if [ -n "$child_pid" ]; then kill -TERM -- "-$child_pid" 2>/dev/null || true; fi' HUP INT TERM

  if [ "$dbt_action" = run-empty ]; then
    DBT_LOG_PATH="$run_output_dir/logs" \
      PGOPTIONS="-c statement_timeout=$((execution_timeout * 1000)) -c lock_timeout=$((execution_timeout * 1000))" \
      setsid timeout --signal=TERM --kill-after=10s "${execution_timeout}s" \
        flock -x "$STATE_ROOT/executor.lock" dbt run \
        --empty \
        --full-refresh \
        --project-dir "$project_dir" \
        --target-path "$run_output_dir/target" \
        --profiles-dir "$profile_dir" \
        --target "$target_name" \
        --threads "$execution_threads" \
        --select "$selector" &
  else
    DBT_LOG_PATH="$run_output_dir/logs" \
      PGOPTIONS="-c statement_timeout=$((execution_timeout * 1000)) -c lock_timeout=$((execution_timeout * 1000))" \
      setsid timeout --signal=TERM --kill-after=10s "${execution_timeout}s" \
        flock -x "$STATE_ROOT/executor.lock" dbt "$dbt_action" \
        --project-dir "$project_dir" \
        --target-path "$run_output_dir/target" \
        --profiles-dir "$profile_dir" \
        --target "$target_name" \
        --threads "$execution_threads" \
        --select "$selector" &
  fi
  child_pid=$!
  printf '%s\n' "$child_pid" > "$state_dir/pid"
  set +e
  wait "$child_pid"
  status=$?
  set -e
  if [ "$status" -eq 124 ]; then
    printf '{"status":"FAILED","code":"DBT_EXECUTION_TIMEOUT","message":"Managed execution exceeded its time budget","exitCode":%s}\n' "$status" >&2
  elif [ "$status" -ne 0 ] && { [ ! -f "$run_output_dir/target/manifest.json" ] || [ ! -f "$run_output_dir/target/run_results.json" ]; }; then
    printf '{"status":"FAILED","code":"DBT_PROCESS_NO_ARTIFACTS","message":"dbt process failed without complete run artifacts; inspect the dbt task log","exitCode":%s}\n' "$status" >&2
  fi
  exit "$status"
}

action=${1:-}
if [ "$#" -gt 0 ]; then
  shift
fi
case "$action" in
  build) build_run build "$@" ;;
  run) build_run run "$@" ;;
  run-empty) build_run run-empty "$@" ;;
  stop) stop_run "$@" ;;
  *) fail DBT_MANAGED_ACTION_INVALID 'Only build, run, run-empty and stop are supported' ;;
esac
