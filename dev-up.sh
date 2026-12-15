#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

ENV_BASE=".env"

MODE="images"  # images | local
WITH_WEBAPP_DEFAULT=1
WITH_ANALYTICS=0
FORCE_AIRFLOW_BUILD=0
BACKEND_HOT=1
BACKEND_WATCH=1
BACKEND_ONLY=0
RELOAD_ONLY=0
WATCH_ONLY=0
RELOAD_SERVICES=()

usage(){
  cat <<EOF
Usage: $0 [--mode images|local] [--no-webapp] [--analytics] [--analytics-dev] [--force-airflow-build] [--no-backend-hot] [--no-watch] [--backend-only]
       $0 --reload [dts-platform|dts-admin|dts-ingestion|dts-analytics|dts-common|all]
       $0 --watch
EOF
}

registry_reachable() {
  if command -v getent >/dev/null 2>&1; then
    getent hosts registry.npmjs.org >/dev/null 2>&1 && return 0
  fi
  if command -v nslookup >/dev/null 2>&1; then
    nslookup registry.npmjs.org >/dev/null 2>&1 && return 0
  fi
  return 1
}

checksum_file() {
  local p="$1"
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$p" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$p" | awk '{print $1}'
  else
    cksum "$p" | awk '{print $1}'
  fi
}

# Load image versions from imgversion.conf into env (non-destructive)
# Detect optional services via imgversion.conf toggles
determine_enabled_services(){
  local conf="imgversion.conf"
  ENABLE_MINIO="false"
  ENABLE_NESSIE="false"
  if [[ -f "$conf" ]]; then
    if rg -n "^[[:space:]]*IMAGE_MINIO[[:space:]]*=" "$conf" >/dev/null 2>&1 || grep -Eq '^[[:space:]]*IMAGE_MINIO[[:space:]]*=' "$conf"; then
      ENABLE_MINIO="true"
    fi
    if rg -n "^[[:space:]]*IMAGE_NESSIE[[:space:]]*=" "$conf" >/dev/null 2>&1 || grep -Eq '^[[:space:]]*IMAGE_NESSIE[[:space:]]*=' "$conf"; then
      ENABLE_NESSIE="true"
    fi
  fi
  export ENABLE_MINIO ENABLE_NESSIE
}

clean_maven_targets(){
  for module in dts-admin dts-platform dts-common dts-ingestion dts-analytics; do
    local module_target="source/${module}/target"
    if [[ -d "${module_target}" ]]; then
      echo "[dev-up] Removing stale build output: ${module_target}"
      rm -rf "${module_target}"
    fi
  done
}

clean_node_modules(){
  for webapp in dts-platform-webapp dts-admin-webapp; do
    local webapp_dir="source/${webapp}"
    if [[ -d "${webapp_dir}" ]]; then
      echo "[dev-up] Cleaning Node.js artifacts in: ${webapp_dir}"
      # Remove node_modules
      if [[ -d "${webapp_dir}/node_modules" ]]; then
        rm -rf "${webapp_dir}/node_modules"
      fi
      # Remove pnpm artifacts
      if [[ -d "${webapp_dir}/.pnpm" ]]; then
        rm -rf "${webapp_dir}/.pnpm"
      fi
      # Remove pnpm store cache
      if [[ -d "${webapp_dir}/node_modules/.pnpm" ]]; then
        rm -rf "${webapp_dir}/node_modules/.pnpm"
      fi
      # Remove build outputs
      if [[ -d "${webapp_dir}/dist" ]]; then
        rm -rf "${webapp_dir}/dist"
      fi
      if [[ -d "${webapp_dir}/build" ]]; then
        rm -rf "${webapp_dir}/build"
      fi
      # Remove Vite cache
      if [[ -d "${webapp_dir}/node_modules/.vite" ]]; then
        rm -rf "${webapp_dir}/node_modules/.vite"
      fi
    fi
  done
}

while (($#)); do
  case "$1" in
    --mode)
      shift; MODE="${1:-images}";;
    --no-webapp)
      WITH_WEBAPP_DEFAULT=0;;
    --analytics|--analytics-dev)
      WITH_ANALYTICS=1;;
    --force-airflow-build)
      FORCE_AIRFLOW_BUILD=1;;
    --no-backend-hot)
      BACKEND_HOT=0
      BACKEND_WATCH=0;;
    --no-watch)
      BACKEND_WATCH=0;;
    --backend-only)
      BACKEND_ONLY=1;;
    --reload)
      RELOAD_ONLY=1
      if [[ $# -gt 1 && "${2}" != -* ]]; then
        shift
        RELOAD_SERVICES+=("$1")
      fi;;
    --watch)
      WATCH_ONLY=1;;
    -h|--help)
      usage; exit 0;;
    *)
      echo "[dev-up] Unknown arg: $1" >&2; usage; exit 1;;
  esac
  shift
done

dev_backend_state_dir() {
  if [[ -d "${SCRIPT_DIR}/.local/runtime/services" ]]; then
    printf '%s' "${SCRIPT_DIR}/.local/runtime/.dev-backend"
  else
    printf '%s' "${SCRIPT_DIR}/.local/dev-backend"
  fi
}

sync_local_runtime_services() {
  if [[ -d "${SCRIPT_DIR}/.local/runtime/services" && -f "${SCRIPT_DIR}/bin/lib/dts-runtime-files.sh" ]]; then
    # shellcheck source=bin/lib/dts-runtime-files.sh
    source "${SCRIPT_DIR}/bin/lib/dts-runtime-files.sh"
    dts_sync_local_runtime_services "${SCRIPT_DIR}" "${SCRIPT_DIR}/.local/runtime"
  fi
}

resolve_dev_maven_settings() {
  local state_dir="$1"
  if [[ -n "${DTS_DEV_MAVEN_SETTINGS:-}" && -f "${DTS_DEV_MAVEN_SETTINGS}" ]]; then
    printf '%s' "${DTS_DEV_MAVEN_SETTINGS}"
    return 0
  fi
  local m2_repo="${DTS_DEV_M2_REPO:-${HOME}/.m2/repository}"
  local user_settings="${HOME}/.m2/settings.xml"
  local sample_remote="${m2_repo}/org/springframework/cloud/spring-cloud-dependencies/2024.0.1/_remote.repositories"
  local mirror_id=""
  if [[ -f "${sample_remote}" ]]; then
    mirror_id="$(awk -F'>' '/>/ { split($2, a, "="); if (a[1] != "" && a[1] != "central") { print a[1]; exit } }' "${sample_remote}" || true)"
  fi
  if [[ -n "${mirror_id}" ]]; then
    if [[ -f "${user_settings}" ]] && grep -Fq "<id>${mirror_id}</id>" "${user_settings}" 2>/dev/null; then
      return 0
    fi
    mkdir -p "${state_dir}"
    local gen_settings="${state_dir}/mvn-settings.xml"
    cat > "${gen_settings}" <<EOF
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.0.0 https://maven.apache.org/xsd/settings-1.0.0.xsd">
  <mirrors>
    <mirror>
      <id>${mirror_id}</id>
      <mirrorOf>*</mirrorOf>
      <url>http://127.0.0.1/offline-mirror</url>
    </mirror>
  </mirrors>
</settings>
EOF
    printf '%s' "${gen_settings}"
  fi
}

stamp_backend_reload() {
  local mod="$1"
  local stamp_dir="${SCRIPT_DIR}/source/${mod}/target/.dev-hot"
  local stamp_file="${stamp_dir}/reload.stamp"
  local stamp_val
  stamp_val="$(date +%s.%N 2>/dev/null || date +%s).$$"
  mkdir -p "${stamp_dir}"
  printf '%s\n' "${stamp_val}" > "${stamp_file}.tmp.$$"
  mv -f "${stamp_file}.tmp.$$" "${stamp_file}"
}

backend_module_needs_compile() {
  local mod="$1"
  local classes_dir="${SCRIPT_DIR}/source/${mod}/target/classes"
  local stamp_file="${SCRIPT_DIR}/source/${mod}/target/.dev-hot/reload.stamp"
  if [[ ! -d "${classes_dir}" || ! -f "${stamp_file}" ]]; then
    return 0
  fi
  if find "${SCRIPT_DIR}/source/${mod}/src/main" -type f -newer "${stamp_file}" -print -quit 2>/dev/null | grep -q .; then
    return 0
  fi
  if [[ "${mod}" != "dts-common" ]] && [[ -d "${SCRIPT_DIR}/source/dts-common/src/main" ]]; then
    if find "${SCRIPT_DIR}/source/dts-common/src/main" -type f -newer "${stamp_file}" -print -quit 2>/dev/null | grep -q .; then
      return 0
    fi
  fi
  return 1
}

compile_backend_hot() {
  local force="$1"
  shift
  local requested=("$@")
  if [[ ${#requested[@]} -eq 0 ]]; then
    requested=(dts-platform dts-admin dts-ingestion dts-analytics)
  fi

  local need_common=0
  local need_platform=0
  local need_admin=0
  local need_ingestion=0
  local need_analytics=0
  local svc
  for svc in "${requested[@]}"; do
    case "${svc}" in
      dts-platform|platform) need_platform=1 ;;
      dts-admin|admin) need_admin=1 ;;
      dts-ingestion|ingestion) need_ingestion=1 ;;
      dts-analytics|analytics) need_analytics=1 ;;
      dts-common|common) need_common=1; need_platform=1; need_admin=1; need_ingestion=1; need_analytics=1 ;;
      all) need_common=1; need_platform=1; need_admin=1; need_ingestion=1; need_analytics=1 ;;
      *)
        echo "[dev-up] Unsupported backend hot-reload target: ${svc} (expected dts-platform|dts-admin|dts-ingestion|dts-analytics|dts-common|all)" >&2
        return 1
        ;;
    esac
  done

  if [[ "${force}" != "1" ]]; then
    if [[ "${need_platform}" == "1" ]] && ! backend_module_needs_compile dts-platform; then
      need_platform=0
    fi
    if [[ "${need_admin}" == "1" ]] && ! backend_module_needs_compile dts-admin; then
      need_admin=0
    fi
    if [[ "${need_ingestion}" == "1" ]] && ! backend_module_needs_compile dts-ingestion; then
      need_ingestion=0
    fi
    if [[ "${need_analytics}" == "1" ]] && ! backend_module_needs_compile dts-analytics; then
      need_analytics=0
    fi
    if [[ ! -d "${SCRIPT_DIR}/source/dts-common/target/classes" ]]; then
      need_common=1
    elif [[ -d "${SCRIPT_DIR}/source/dts-common/src/main" && ( "${need_platform}" == "1" || "${need_admin}" == "1" || "${need_ingestion}" == "1" || "${need_analytics}" == "1" ) ]]; then
      for svc in dts-platform dts-admin dts-ingestion dts-analytics; do
        local svc_stamp="${SCRIPT_DIR}/source/${svc}/target/.dev-hot/reload.stamp"
        if [[ ! -f "${svc_stamp}" ]] || \
           find "${SCRIPT_DIR}/source/dts-common/src/main" -type f -newer "${svc_stamp}" -print -quit 2>/dev/null | grep -q .; then
          need_common=1
          break
        fi
      done
    fi
  else
    if [[ ! -d "${SCRIPT_DIR}/source/dts-common/target/classes" ]]; then
      need_common=1
    fi
  fi

  local compile_mods=()
  local non_common_mods=()
  local stamp_mods=()
  [[ "${need_common}" == "1" ]] && compile_mods+=(dts-common)
  if [[ "${need_platform}" == "1" ]]; then
    compile_mods+=(dts-platform)
    non_common_mods+=(dts-platform)
    stamp_mods+=(dts-platform)
  fi
  if [[ "${need_admin}" == "1" ]]; then
    compile_mods+=(dts-admin)
    non_common_mods+=(dts-admin)
    stamp_mods+=(dts-admin)
  fi
  if [[ "${need_ingestion}" == "1" ]]; then
    compile_mods+=(dts-ingestion)
    non_common_mods+=(dts-ingestion)
    stamp_mods+=(dts-ingestion)
  fi
  if [[ "${need_analytics}" == "1" ]]; then
    compile_mods+=(dts-analytics)
    non_common_mods+=(dts-analytics)
    stamp_mods+=(dts-analytics)
  fi

  if [[ ${#compile_mods[@]} -eq 0 ]]; then
    echo "[dev-up] Backend hot-reload classes already up to date (dts-platform, dts-admin, dts-ingestion, dts-analytics)."
    return 0
  fi

  if ! command -v mvn >/dev/null 2>&1; then
    echo "[dev-up] ERROR: mvn not found on host; install Maven or pass --no-backend-hot." >&2
    return 1
  fi

  local state_dir
  state_dir="$(dev_backend_state_dir)"
  mkdir -p "${state_dir}"
  local lock_file="${state_dir}/compile.lock"
  local settings_file
  settings_file="$(resolve_dev_maven_settings "${state_dir}")"
  local mvn_args=(-o -q -f "${SCRIPT_DIR}/source/pom.xml" -P!docker-compose -DskipTests -Dspotless.apply.skip=true -Dcheckstyle.skip=true -Dmodernizer.skip=true)
  if [[ -n "${settings_file}" ]]; then
    mvn_args+=(-s "${settings_file}")
  fi

  local pl_csv
  pl_csv="$(IFS=,; echo "${compile_mods[*]}")"
  echo "[dev-up] Offline compiling backend hot-reload modules: ${pl_csv} ..."
  (
    flock -x 9
    if [[ "${need_common}" == "1" ]]; then
      mvn "${mvn_args[@]}" -pl dts-common -Dmaven.test.skip=true install
    fi
    if [[ ${#non_common_mods[@]} -gt 0 ]]; then
      local non_common_csv
      non_common_csv="$(IFS=,; echo "${non_common_mods[*]}")"
      mvn "${mvn_args[@]}" -pl "${non_common_csv}" compile
    fi
    for svc in "${stamp_mods[@]}"; do
      stamp_backend_reload "${svc}"
    done
  ) 9>"${lock_file}"
  echo "[dev-up] Backend hot-reload triggered for: ${stamp_mods[*]:-${pl_csv}}"
}

stop_backend_watcher() {
  local state_dir="$1"
  local pid_file="${state_dir}/watch.pid"
  if [[ -f "${pid_file}" ]]; then
    local old_pid
    old_pid="$(tr -d '[:space:]' < "${pid_file}" 2>/dev/null || true)"
    if [[ -n "${old_pid}" && "${old_pid}" =~ ^[0-9]+$ ]] && kill -0 "${old_pid}" 2>/dev/null; then
      if ps -p "${old_pid}" -o args= 2>/dev/null | grep -Fq "dts-dev-backend-watch"; then
        kill -TERM "${old_pid}" 2>/dev/null || true
        for _ in 1 2 3 4; do
          kill -0 "${old_pid}" 2>/dev/null || break
          sleep 0.5
        done
      fi
    fi
    rm -f "${pid_file}"
  fi
}

start_backend_watcher() {
  if ! command -v python3 >/dev/null 2>&1; then
    echo "[dev-up] WARNING: python3 not found; skipping backend auto-watch (use './dev-up.sh --reload' manually)." >&2
    return 0
  fi
  local state_dir
  state_dir="$(dev_backend_state_dir)"
  mkdir -p "${state_dir}"
  stop_backend_watcher "${state_dir}"
  local log_file="${state_dir}/watch.log"
  local pid_file="${state_dir}/watch.pid"

  local launch_prefix=(nohup)
  if command -v setsid >/dev/null 2>&1; then
    launch_prefix=(setsid nohup)
  fi

  "${launch_prefix[@]}" python3 -c '
import os, signal, subprocess, sys, time

repo_root = sys.argv[2]
dev_up = os.path.join(repo_root, "dev-up.sh")
watch_map = {
    "dts-common": os.path.join(repo_root, "source", "dts-common", "src", "main"),
    "dts-platform": os.path.join(repo_root, "source", "dts-platform", "src", "main"),
    "dts-admin": os.path.join(repo_root, "source", "dts-admin", "src", "main"),
    "dts-ingestion": os.path.join(repo_root, "source", "dts-ingestion", "src", "main"),
    "dts-analytics": os.path.join(repo_root, "source", "dts-analytics", "src", "main"),
}
ignore_suffixes = (".swp", ".swo", ".tmp", "~", ".bak")

def scan(root):
    snap = {}
    if not os.path.isdir(root):
        return snap
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if not d.startswith(".")]
        for fn in filenames:
            if fn.startswith(".") or fn.endswith(ignore_suffixes):
                continue
            p = os.path.join(dirpath, fn)
            try:
                st = os.stat(p)
                snap[p] = (st.st_mtime_ns, st.st_size)
            except OSError:
                pass
    return snap

running = True
def handle_sig(signum, frame):
    global running
    running = False
signal.signal(signal.SIGTERM, handle_sig)
signal.signal(signal.SIGINT, handle_sig)

state = {m: scan(d) for m, d in watch_map.items()}
print(f"[dev-watch] Watching backend sources under {repo_root}/source/*/src/main ...", flush=True)
pending = set()
last_change = 0.0

while running:
    time.sleep(1.0)
    if not running:
        break
    changed = False
    for mod, root in watch_map.items():
        cur = scan(root)
        if cur != state[mod]:
            state[mod] = cur
            pending.add(mod)
            changed = True
    if changed:
        last_change = time.monotonic()
        continue
    if pending and (time.monotonic() - last_change) >= 1.5:
        mods = sorted(pending)
        pending.clear()
        cmd = [dev_up]
        for m in mods:
            cmd.extend(["--reload", m])
        ts = time.strftime("%H:%M:%S")
        print(f"[dev-watch {ts}] Change detected in {mods}; triggering offline compile & hot-reload ...", flush=True)
        res = subprocess.run(cmd)
        if res.returncode != 0:
            print(f"[dev-watch {ts}] Compile failed (rc={res.returncode}); running JVM untouched until next save.", flush=True)
        for mod, root in watch_map.items():
            state[mod] = scan(root)
print("[dev-watch] Stopped.", flush=True)
' dts-dev-backend-watch "${SCRIPT_DIR}" >> "${log_file}" 2>&1 < /dev/null &
  local watch_pid=$!
  printf '%s\n' "${watch_pid}" > "${pid_file}"
  echo "[dev-up] Backend auto-watch started (pid ${watch_pid}, log: ${log_file})."
}

if [[ "${RELOAD_ONLY}" == "1" ]]; then
  sync_local_runtime_services
  compile_backend_hot 1 "${RELOAD_SERVICES[@]}"
  exit 0
fi

if [[ "${WATCH_ONLY}" == "1" ]]; then
  start_backend_watcher
  exit 0
fi

# Local development runs analytics from the same image as the app stack.
if [[ "$MODE" == "local" ]]; then
  WITH_ANALYTICS=1
fi

# Skip webapp containers only when explicitly requested (USE_LOCAL_WEBAPP=1 or SKIP_WEBAPP=1).
# If you want auto-detection, set AUTO_LOCAL_WEBAPP=1 to enable the registry check below.
USE_LOCAL_WEBAPP="${USE_LOCAL_WEBAPP:-0}"
AUTO_LOCAL_WEBAPP="${AUTO_LOCAL_WEBAPP:-0}"
if [[ "${USE_LOCAL_WEBAPP}" == "1" ]]; then
  SKIP_WEBAPP=1
fi
if [[ "${AUTO_LOCAL_WEBAPP}" == "1" && "${USE_LOCAL_WEBAPP}" != "1" && "$MODE" == "local" && "${WITH_WEBAPP_DEFAULT}" != "0" && "${SKIP_WEBAPP:-0}" != "1" ]]; then
  if ! registry_reachable && command -v pnpm >/dev/null 2>&1; then
    USE_LOCAL_WEBAPP=1
    SKIP_WEBAPP=1
    echo "[dev-up] npm registry unreachable; skipping webapp containers and using local pnpm."
  fi
fi

# Default behavior: skip webapp build in images mode (use local mode or --no-webapp)
if [[ "$MODE" == "images" && -z "${WITH_WEBAPP+x}" ]]; then
  WITH_WEBAPP_DEFAULT=0
fi

if [[ ! -f "$ENV_BASE" ]]; then
  echo "[dev-up] ERROR: ${ENV_BASE} not found. Please run './init.sh' first to generate the core stack env." >&2
  exit 1
fi

if docker compose version >/dev/null 2>&1; then
  compose_base=(docker compose)
elif command -v docker-compose >/dev/null 2>&1; then
  compose_base=(docker-compose)
else
  echo "[dev-up] ERROR: docker compose not found" >&2
  exit 1
fi

# Guardrail: dev-up must never write to the repo `.env`.
# Use a runtime copy for Compose to avoid any accidental writes by child processes.
ENV_RUNTIME="$(mktemp -t dts-stack-env.runtime.XXXXXX)"
cp "$ENV_BASE" "$ENV_RUNTIME"
ENV_BASE_SHA="$(checksum_file "$ENV_BASE")"

cleanup_env_runtime() {
  rm -f "$ENV_RUNTIME" 2>/dev/null || true
  if [[ -f "$ENV_BASE" ]]; then
    local after_sha
    after_sha="$(checksum_file "$ENV_BASE" || true)"
    if [[ -n "$ENV_BASE_SHA" && -n "$after_sha" && "$after_sha" != "$ENV_BASE_SHA" ]]; then
      echo "[dev-up] WARNING: ${ENV_BASE} changed during run (dev-up does not modify it). Check other processes that may write to ${ENV_BASE}." >&2
    fi
  fi
}
trap cleanup_env_runtime EXIT INT TERM HUP

compose_cmd=("${compose_base[@]}")
if "${compose_base[@]}" --help 2>/dev/null | grep -q -- '--env-file'; then
  compose_cmd+=("--env-file" "$ENV_RUNTIME")
else
  echo "[dev-up] NOTE: compose does not support --env-file; falling back to default .env loading (still read-only)." >&2
fi

wait_for_service_healthy() {
  local svc="$1"
  local max_wait="${2:-60}"
  local waited=0
  local cid=""
  cid="$("${compose_cmd[@]}" "${compose_files[@]}" ps -q "${svc}" 2>/dev/null | head -n 1 || true)"
  if [[ -z "${cid}" ]]; then
    return 1
  fi
  while (( waited < max_wait )); do
    local status
    status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "${cid}" 2>/dev/null || echo none)"
    if [[ "${status}" == "healthy" ]]; then
      return 0
    fi
    if [[ "${status}" == "none" ]]; then
      return 0
    fi
    sleep 2
    waited=$(( waited + 2 ))
  done
  return 1
}

# Load env file into current shell without shell-evaluating placeholder values such as
# "<secrets:...>" from bootstrap-generated .env files.
load_env_runtime_exports() {
  local env_file="$1"
  while IFS= read -r line || [[ -n "$line" ]]; do
    [[ -z "${line//[[:space:]]/}" ]] && continue
    [[ "$line" =~ ^[[:space:]]*# ]] && continue
    [[ "$line" == *"="* ]] || continue

    local key="${line%%=*}"
    local value="${line#*=}"

    key="$(printf '%s' "$key" | sed -E 's/^[[:space:]]+|[[:space:]]+$//g')"
    value="${value%$'\r'}"
    if [[ "$value" =~ ^\"(.*)\"$ ]] || [[ "$value" =~ ^\'(.*)\'$ ]]; then
      value="${BASH_REMATCH[1]}"
    fi

    if [[ -z "$key" ]]; then
      continue
    fi

    export "${key}=${value}"
  done < "$env_file"
}

# Load env file into current shell so compose gets complete variables (read-only copy)
load_env_runtime_exports "$ENV_RUNTIME"

# Auto-detect current host IP and override the (possibly stale) HOST_GATEWAY_IP from .env.
# This avoids "Connect timed out" errors when the host IP changes after init.sh was run.
_detect_host_ip(){
  if command -v ip >/dev/null 2>&1; then
    local ip4
    ip4=$(ip -4 route get 1.1.1.1 2>/dev/null | awk '/src/ {for(i=1;i<=NF;i++) if($i=="src"){print $(i+1); exit}}') || true
    if [[ -n "${ip4:-}" && "${ip4}" != 127.* ]]; then printf '%s' "$ip4"; return 0; fi
  fi
  if command -v hostname >/dev/null 2>&1; then
    local first
    first=$(hostname -I 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i ~ /^[0-9.]+$/ && $i !~ /^127\./){print $i; exit}}') || true
    if [[ -n "${first:-}" ]]; then printf '%s' "$first"; return 0; fi
  fi
  printf '%s' "${HOST_GATEWAY_IP:-172.17.0.1}"
}
if [[ "$MODE" == "images" ]]; then
  _fresh_ip="$(_detect_host_ip)"
  if [[ -n "${_fresh_ip}" && "${_fresh_ip}" != "${HOST_GATEWAY_IP:-}" ]]; then
    echo "[dev-up] HOST_GATEWAY_IP refreshed: ${HOST_GATEWAY_IP:-<unset>} -> ${_fresh_ip}"
    export HOST_GATEWAY_IP="${_fresh_ip}"
    export DOCKER_HOST_GATEWAY_IP="${_fresh_ip}"
  fi
  unset _fresh_ip

  # Ensure source/logs does not get recreated; logs live at repo root.
  if [[ -d "source/logs" ]]; then
    rm -rf "source/logs"
  fi

  mkdir -p logs/dts-admin logs/dts-platform logs/dts-analytics logs/dts-ingestion
fi

# Expose host-side dbt workspace path so the platform backend (running inside container) can
# translate scoped-project paths to the host view Airflow needs for `docker -v HOST:CONTAINER`.
# The container mounts services/dts-dbt -> /opt/dts/dbt; Airflow runs on the host and must bind
# the same physical directory, i.e. the services/dts-dbt absolute path derived from SCRIPT_DIR.
export DTS_DBT_HOST_PROJECT_DIR="${DTS_DBT_HOST_PROJECT_DIR:-${SCRIPT_DIR}/services/dts-dbt}"
# compose 文件不再做嵌套 fallback，避免老 docker-compose 把
# `${DTS_DBT_HOST_PROJECT_DIR:-${STACK_ROOT:-}/services/dts-dbt}` 解析坏。
# 显式 export 确保旧环境也能拿到正确的宿主机路径。
export STACK_ROOT="${STACK_ROOT:-${SCRIPT_DIR}}"

# Apply imgversion.conf after loading .env so image tags match the manifest.
set -a
source "$SCRIPT_DIR/imgversion.conf"
set +a

# Build the OpenMetadata-enabled Airflow image when used in dev.
build_airflow_om_image() {
  local tag="${IMAGE_AIRFLOW:-}"
  if [[ -z "${tag}" ]]; then
    return
  fi
  if [[ "${tag}" != dts-airflow-om:* && "${tag}" != dts-airflow-om ]]; then
    return
  fi
  if [[ "${FORCE_AIRFLOW_BUILD}" != "1" ]] && docker image inspect "${tag}" >/dev/null 2>&1; then
    echo "[dev-up] Using existing ${tag} (dts-airflow-om)."
    return
  fi
  if [[ ! -f "${SCRIPT_DIR}/source/dts-airflow-om/Dockerfile" ]]; then
    return
  fi
  echo "[dev-up] Building ${tag} (dts-airflow-om) ..."
  IMAGE_TAG="${tag}" \
  PIP_INDEX_URL="${PIP_INDEX_URL:-}" \
  PIP_TRUSTED_HOST="${PIP_TRUSTED_HOST:-}" \
    "${SCRIPT_DIR}/builds/airflow/build-image.sh"
}

# Decide optional services
determine_enabled_services

# Fill missing optional PG triplets to avoid compose interpolation warnings
set -a
: "${PG_DB_DTADMIN:=dts_admin}"
: "${PG_USER_DTADMIN:=dts_admin}"
: "${PG_PWD_DTADMIN:=dts_admin}"
: "${PG_DB_ANALYTICS:=dts_analytics}"
: "${PG_USER_ANALYTICS:=dts_analytics}"
: "${PG_PWD_ANALYTICS:=dts_analytics}"
set +a

compose_files=(-f "$SCRIPT_DIR/docker-compose-app.yml")
if [[ "$MODE" == "local" ]]; then
  # /dev/shm is cleared on reboot. The dbt preflight creates the private directory below this mount.
  if [[ -n "${DTS_DBT_SHM_ROOT:-}" ]]; then
    mkdir -p -- "$DTS_DBT_SHM_ROOT"
  fi
  compose_files+=(-f "$SCRIPT_DIR/docker-compose.dev.yml")
  if [[ -d .local/runtime/services ]]; then
    sync_local_runtime_services
    compose_files=(--project-directory "$SCRIPT_DIR/.local/runtime" "${compose_files[@]}")
  fi
fi

# Fill MINIO-derived vars only when MinIO is enabled
if [[ "${ENABLE_MINIO}" == "true" ]]; then
  : "${S3_REGION:=cn-local-1}"
  : "${BASE_DOMAIN:=dts.local}"
  if [[ -z "${HOST_MINIO:-}" ]]; then HOST_MINIO="minio.${BASE_DOMAIN}"; fi
  if [[ -z "${MINIO_REGION_NAME:-}" ]]; then MINIO_REGION_NAME="${S3_REGION}"; fi
  if [[ -z "${MINIO_SERVER_URL:-}" ]]; then MINIO_SERVER_URL="https://${HOST_MINIO}"; fi
  if [[ -z "${MINIO_BROWSER_REDIRECT_URL:-}" ]]; then MINIO_BROWSER_REDIRECT_URL="https://${HOST_MINIO}"; fi
  export MINIO_REGION_NAME MINIO_SERVER_URL MINIO_BROWSER_REDIRECT_URL
fi

# A second local checkout can reuse the running core network, proxy and data service.
if [[ "$MODE" == "local" && ( "${BACKEND_ONLY}" == "1" || "${DTS_DEV_SHARED_INFRA:-false}" == "true" ) ]]; then
  if [[ "${DTS_DEV_SHARED_INFRA:-false}" == "true" ]]; then
    compose_files+=(-f "$SCRIPT_DIR/docker-compose.dev-shared.yml")
  fi
  if [[ "${BACKEND_HOT}" == "1" ]]; then
    compile_backend_hot 0 dts-platform dts-admin dts-ingestion dts-analytics
    export DTS_DEV_BACKEND_RELOAD="true"
    export DTS_DEV_JDWP_ENABLED="${DTS_DEV_JDWP_ENABLED:-true}"
    echo "[dev-up] Switching dts-admin, dts-platform, dts-ingestion & dts-analytics to backend hot-reload (--no-deps) ..."
  else
    export DTS_DEV_BACKEND_RELOAD="false"
    echo "[dev-up] Switching dts-admin, dts-platform, dts-ingestion & dts-analytics back to baked JAR mode (--no-deps) ..."
  fi
  "${compose_cmd[@]}" "${compose_files[@]}" up -d --no-deps dts-admin dts-platform dts-ingestion dts-analytics
  if [[ "$BACKEND_ONLY" != "1" && "${WITH_WEBAPP:-$WITH_WEBAPP_DEFAULT}" != "0" && "${SKIP_WEBAPP:-0}" != "1" ]]; then
    "${compose_cmd[@]}" "${compose_files[@]}" up -d --no-deps dts-admin-webapp dts-platform-webapp
  fi
  if [[ "${BACKEND_HOT}" == "1" ]]; then
    if [[ "${BACKEND_WATCH}" == "1" ]]; then
      start_backend_watcher
    fi
    echo "[dev-up] Backend hot-reload active:"
    echo "  - JDWP HotSwap (0s method-body reload): dts-platform=127.0.0.1:${DTS_DEV_PLATFORM_JDWP_PORT:-5005}, dts-admin=127.0.0.1:${DTS_DEV_ADMIN_JDWP_PORT:-5006}, dts-ingestion=127.0.0.1:${DTS_DEV_INGESTION_JDWP_PORT:-5007}, dts-analytics=127.0.0.1:${DTS_DEV_ANALYTICS_JDWP_PORT:-5008}"
    echo "  - Manual reload: ./dev-up.sh --reload [dts-platform|dts-admin|dts-ingestion|dts-analytics|dts-common]"
    echo "  - Revert to baked JARs: ./dev-up.sh --mode local --backend-only --no-backend-hot"
  else
    stop_backend_watcher "$(dev_backend_state_dir)"
  fi
  exit 0
fi

# Ensure Postgres from core stack is running and healthy
echo "[dev-up] Ensuring Postgres (dts-pg) is running ..."
pg_cid=$("${compose_cmd[@]}" "${compose_files[@]}" ps -q dts-pg || true)
if [[ -z "${pg_cid}" ]]; then
  "${compose_cmd[@]}" "${compose_files[@]}" up -d dts-pg
  pg_cid=$("${compose_cmd[@]}" "${compose_files[@]}" ps -q dts-pg || true)
fi

echo "[dev-up] Waiting for dts-pg to become healthy ..."
if [[ -n "${pg_cid}" ]]; then
  for i in {1..5}; do
    status=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "${pg_cid}" 2>/dev/null || echo none)
    if [[ "${status}" == "healthy" ]]; then
      echo "[dev-up] dts-pg is healthy."
      break
    fi
    if [[ "${status}" == "none" ]]; then
      # No healthcheck configured (unlikely). Short grace period then continue.
      sleep 3
      break
    fi
    sleep 2
    [[ $i -eq 5 ]] && echo "[dev-up] WARNING: dts-pg not healthy yet, continuing..." >&2
  done
fi

# Ensure required roles/databases exist (idempotent). Important after a fresh PG volume; otherwise
# apps may start before their DB users are created and fail with password errors.
echo "[dev-up] Ensuring Postgres roles/databases (idempotent) ..."
exports=""
quote_sh() { printf "'%s'" "$(printf '%s' "${1:-}" | sed "s/'/'\\\"'\\\"'/g")"; }
while IFS='=' read -r k v; do
  case "${k}" in
    PG_DB_*|PG_USER_*|PG_PWD_*)
      exports+="export ${k}=$(quote_sh "${v}");"
      ;;
  esac
done < <(env)

if [[ -n "${pg_cid}" ]]; then
  if docker exec -i "${pg_cid}" bash -lc "${exports} bash /docker-entrypoint-initdb.d/99-ensure-users-runtime.sh" >/dev/null 2>&1; then
    echo "[dev-up] Postgres roles/databases ensured."
  else
    "${compose_cmd[@]}" "${compose_files[@]}" exec -T dts-pg bash -lc "${exports} bash /docker-entrypoint-initdb.d/99-ensure-users-runtime.sh" >/dev/null || \
      echo "[dev-up] WARNING: Failed to run ensure script for Postgres (continuing)." >&2
  fi
else
  echo "[dev-up] WARNING: cannot locate dts-pg container id; skip ensure users/databases." >&2
fi

if [[ "$MODE" == "local" ]]; then
  echo "[dev-up] Ensuring Traefik (dts-proxy) and Keycloak are running ..."
  proxy_cid=$("${compose_cmd[@]}" "${compose_files[@]}" ps -q dts-proxy || true)
  kc_cid=$("${compose_cmd[@]}" "${compose_files[@]}" ps -q dts-keycloak || true)
  if [[ -z "${proxy_cid}" || -z "${kc_cid}" ]]; then
    "${compose_cmd[@]}" "${compose_files[@]}" up -d dts-proxy dts-keycloak
  fi
fi

if [[ "$MODE" == "images" || "$FORCE_AIRFLOW_BUILD" == "1" ]]; then
  build_airflow_om_image
fi

services=(dts-admin dts-platform dts-ingestion)
if [[ "$MODE" == "local" && -n "${DTS_CORE_NETWORK:-}" ]]; then
  services+=(dts-dataservice dts-mdm dts-kafka dts-kafka-ui)
fi

# Metadata/ELT stack for dev mode
services+=(dts-elasticsearch dts-openmetadata dts-airflow-init dts-airflow-webserver dts-airflow-scheduler dts-airflow-triggerer dts-dbt)

WITH_WEBAPP="${WITH_WEBAPP:-$WITH_WEBAPP_DEFAULT}"
if [[ "$WITH_WEBAPP" != "0" && "${SKIP_WEBAPP:-0}" != "1" ]]; then
  services+=(dts-admin-webapp dts-platform-webapp)
else
  echo "[dev-up] Webapp containers skipped (start frontend via pnpm locally)."
fi

if [[ "${WITH_ANALYTICS}" == "1" ]]; then
  services+=(dts-analytics)
  # dts-analytics-webapp-modern removed — analytics UI is now embedded in platform-webapp.
fi

# Ensure Airflow is up before OpenMetadata.
airflow_services=(dts-airflow-init dts-airflow-webserver dts-airflow-scheduler dts-airflow-triggerer)
openmetadata_services=(dts-openmetadata)

# Only rebuild our dev services; keep shared infra intact.
dev_services=(dts-admin dts-platform dts-ingestion)
if [[ "${WITH_ANALYTICS}" == "1" ]]; then
  dev_services+=(dts-analytics)
fi
other_services=()
for svc in "${services[@]}"; do
  skip=0
  for dev_svc in "${dev_services[@]}"; do
    if [[ "${svc}" == "${dev_svc}" ]]; then
      skip=1
      break
    fi
  done
  for af_svc in "${airflow_services[@]}"; do
    if [[ "${svc}" == "${af_svc}" ]]; then
      skip=1
      break
    fi
  done
  for om_svc in "${openmetadata_services[@]}"; do
    if [[ "${svc}" == "${om_svc}" ]]; then
      skip=1
      break
    fi
  done
  if [[ "${skip}" -eq 0 ]]; then
    other_services+=("${svc}")
  fi
done

if [[ "$MODE" == "local" ]]; then
  if [[ "${BACKEND_HOT}" == "1" ]]; then
    compile_backend_hot 0 dts-platform dts-admin dts-ingestion dts-analytics
    export DTS_DEV_BACKEND_RELOAD="true"
    export DTS_DEV_JDWP_ENABLED="${DTS_DEV_JDWP_ENABLED:-true}"
    echo "[dev-up] Starting services with backend hot-reload (dts-platform, dts-admin, dts-ingestion, dts-analytics) and Vite HMR ..."
  else
    export DTS_DEV_BACKEND_RELOAD="false"
    echo "[dev-up] Starting services with backend images and Vite HMR ..."
  fi
  if [[ "${#other_services[@]}" -gt 0 ]]; then
    "${compose_cmd[@]}" "${compose_files[@]}" up -d "${other_services[@]}"
  fi
  "${compose_cmd[@]}" "${compose_files[@]}" up -d "${airflow_services[@]}" >/dev/null 2>&1 || true
  if ! wait_for_service_healthy dts-airflow-webserver 90; then
    echo "[dev-up] WARNING: dts-airflow-webserver not healthy yet; continuing." >&2
  fi
  "${compose_cmd[@]}" "${compose_files[@]}" up -d "${openmetadata_services[@]}" >/dev/null 2>&1 || true
  if [[ "${#dev_services[@]}" -gt 0 ]]; then
    "${compose_cmd[@]}" "${compose_files[@]}" up -d "${dev_services[@]}"
  fi
  if [[ "${BACKEND_HOT}" == "1" ]]; then
    if [[ "${BACKEND_WATCH}" == "1" ]]; then
      start_backend_watcher
    fi
    echo "[dev-up] Backend hot-reload active:"
    echo "  - JDWP HotSwap (0s method-body reload): dts-platform=127.0.0.1:${DTS_DEV_PLATFORM_JDWP_PORT:-5005}, dts-admin=127.0.0.1:${DTS_DEV_ADMIN_JDWP_PORT:-5006}, dts-ingestion=127.0.0.1:${DTS_DEV_INGESTION_JDWP_PORT:-5007}, dts-analytics=127.0.0.1:${DTS_DEV_ANALYTICS_JDWP_PORT:-5008}"
    echo "  - Manual reload: ./dev-up.sh --reload [dts-platform|dts-admin|dts-ingestion|dts-analytics|dts-common]"
    echo "  - Revert to baked JARs: ./dev-up.sh --mode local --no-backend-hot (or ./start.sh dev dts-platform dts-admin dts-ingestion dts-analytics)"
  fi
else
  echo "[dev-up] Starting source dev services with build ..."
  clean_maven_targets
  clean_node_modules
  if [[ "${#other_services[@]}" -gt 0 ]]; then
    "${compose_cmd[@]}" "${compose_files[@]}" up -d "${other_services[@]}"
  fi
  "${compose_cmd[@]}" "${compose_files[@]}" up -d "${airflow_services[@]}" >/dev/null 2>&1 || true
  if ! wait_for_service_healthy dts-airflow-webserver 90; then
    echo "[dev-up] WARNING: dts-airflow-webserver not healthy yet; continuing." >&2
  fi
  "${compose_cmd[@]}" "${compose_files[@]}" up -d "${openmetadata_services[@]}" >/dev/null 2>&1 || true
  if [[ "${#dev_services[@]}" -gt 0 ]]; then
    "${compose_cmd[@]}" "${compose_files[@]}" up -d --build "${dev_services[@]}"
  fi
fi

if [[ "${USE_LOCAL_WEBAPP}" == "1" ]]; then
  echo "[dev-up] Start frontend locally (use existing pnpm):"
  echo "  (cd source/dts-admin-webapp && VITE_API_PROXY_TARGET=http://localhost:18081 PORT=3001 pnpm dev -- --host 0.0.0.0 --port 3001 --strictPort --open=false)"
  echo "  (cd source/dts-platform-webapp && VITE_API_PROXY_TARGET=http://localhost:18082 VITE_ADMIN_PROXY_TARGET=http://localhost:18081 VITE_ADMIN_API_BASE_URL=/admin/api PORT=5173 pnpm dev -- --host 0.0.0.0 --port 5173 --strictPort --open=false)"
fi

echo "[dev-up] Done. Stop dev services with: ./dev-stop.sh [--mode images|local]"
