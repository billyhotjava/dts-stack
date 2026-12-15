#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

# Exercise the actual env generator in isolation. Do not run stack initialization.
source <(sed -n '/^validate_base_domain()/,/^}/p; /^urlencode()/,/^}/p; /^generate_fernet()/,/^# =.*argument parsing/p' init.sh)
source imgversion.conf
temp="$(mktemp -d)"
trap 'rm -rf -- "$temp"' EXIT
SCRIPT_DIR="$temp"
MODE=app LEGACY_STACK=false PG_MODE=embedded PG_HOST=dts-pg
SECRET="$(generate_fernet)" BASE_DOMAIN=dev.example.org HOST_GATEWAY_IP=127.0.0.1
DTS_RUNTIME_ARCH=amd64 DTS_RUNTIME_PLATFORM=linux/amd64 DOCKER_GID=1000
unset HOST_ADMIN_UI HOST_PLATFORM_UI ANALYTICS_SITE_URL DTS_DEV_SHARED_INFRA
unset DTS_CORE_NETWORK DTS_DBT_SHM_ROOT ADDAX_DOCKER_NETWORK

(
  ENV_FILE="$temp/default"
  generate_env_base
  grep -Fxq 'HOST_PLATFORM_UI=bi.dev.example.org' "$ENV_FILE"
  grep -Fxq 'HOST_ADMIN_UI=biadmin.dev.example.org' "$ENV_FILE"
  grep -Fxq 'ADDAX_DOCKER_NETWORK=dts-core' "$ENV_FILE"
)
(
  ENV_FILE="$temp/custom"
  printf '%s\n' HOST_ADMIN_UI=dtsadmin.dev.example.org HOST_PLATFORM_UI=dts.dev.example.org DTS_DEV_SHARED_INFRA=true > "$ENV_FILE"
  generate_env_base
  grep -Fxq 'HOST_PLATFORM_UI=dts.dev.example.org' "$ENV_FILE"
  grep -Fxq 'HOST_ADMIN_UI=dtsadmin.dev.example.org' "$ENV_FILE"
  grep -Fxq 'ANALYTICS_SITE_URL=https://dts.dev.example.org/analytics' "$ENV_FILE"
  grep -Fxq 'DTS_DEV_SHARED_INFRA=true' "$ENV_FILE"
)
(
  ENV_FILE="$temp/isolated"
  printf '%s\n' DTS_CORE_NETWORK=cepri-core DTS_DBT_SHM_ROOT=/dev/shm/cepri DTS_DEV_SHARED_INFRA=false > "$ENV_FILE"
  generate_env_base
  grep -Fxq 'DTS_CORE_NETWORK=cepri-core' "$ENV_FILE"
  grep -Fxq 'ADDAX_DOCKER_NETWORK=cepri-core' "$ENV_FILE"
  grep -Fxq 'DTS_DBT_SHM_ROOT=/dev/shm/cepri' "$ENV_FILE"
  grep -Fxq 'DTS_DEV_SHARED_INFRA=false' "$ENV_FILE"
)
for invalid in https://bad.example.org same.example.org; do
  ENV_FILE="$temp/invalid"
  HOST_PLATFORM_UI=same.example.org HOST_ADMIN_UI="$invalid"
  if generate_env_base 2>"$temp/error"; then exit 1; fi
  grep -q 'distinct hostnames' "$temp/error"
  test ! -e "$ENV_FILE"
done
echo "UI hostname checks passed"
