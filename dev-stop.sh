#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

MODE="images"  # images | local

usage(){ echo "Usage: $0 [--mode images|local]"; }

while (($#)); do
  case "$1" in
    --mode) shift; MODE="${1:-images}";;
    -h|--help) usage; exit 0;;
    *) echo "[dev-stop] Unknown arg: $1" >&2; usage; exit 1;;
  esac
  shift
done

if docker compose version >/dev/null 2>&1; then
  compose_cmd=(docker compose)
elif command -v docker-compose >/dev/null 2>&1; then
  compose_cmd=(docker-compose)
else
  echo "[dev-stop] ERROR: docker compose not found" >&2
  exit 1
fi

services=(dts-admin dts-platform dts-ingestion dts-analytics dts-admin-webapp dts-platform-webapp)

if [[ "$MODE" == "local" ]]; then
  set -a
  source "$SCRIPT_DIR/imgversion.conf"
  set +a
  compose_files=(--env-file "$SCRIPT_DIR/.env" -f "$SCRIPT_DIR/docker-compose-app.yml" -f "$SCRIPT_DIR/docker-compose.dev.yml")
  if [[ -d .local/runtime/services ]]; then
    compose_files=(--project-directory "$SCRIPT_DIR/.local/runtime" "${compose_files[@]}")
  fi
  echo "[dev-stop] Stopping local-dev services (core stack stays running) ..."
  "${compose_cmd[@]}" "${compose_files[@]}" stop "${services[@]}"
  echo "[dev-stop] Done. Restart with: ./dev-up.sh --mode local"
  exit 0
fi

# Load envs if present to avoid compose warnings on missing variables
if [[ -f ./.env ]]; then set -a; source ./.env; set +a; fi

# 与 start.sh / dev-up.sh 对齐：即使是 stop，docker compose 仍要 resolve 变量，
# 否则会打出 "variable is not set, defaulting to a blank string" 警告。
export DTS_DBT_HOST_PROJECT_DIR="${DTS_DBT_HOST_PROJECT_DIR:-${SCRIPT_DIR}/services/dts-dbt}"
export STACK_ROOT="${STACK_ROOT:-${SCRIPT_DIR}}"

# Fill missing optional PG triplets to avoid compose interpolation warnings on stop
set -a
: "${PG_DB_DTADMIN:=dts_admin}"
: "${PG_USER_DTADMIN:=dts_admin}"
: "${PG_PWD_DTADMIN:=dts_admin}"
: "${PG_DB_ANALYTICS:=dts_analytics}"
: "${PG_USER_ANALYTICS:=dts_analytics}"
: "${PG_PWD_ANALYTICS:=dts_analytics}"
set +a

echo "[dev-stop] Stopping application image services (core stack stays running) ..."
"${compose_cmd[@]}" -f docker-compose-app.yml stop "${services[@]}"
echo "[dev-stop] Done. Restart with: ./dev-up.sh --mode images"
