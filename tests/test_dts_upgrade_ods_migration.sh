#!/usr/bin/env bash
# Contract test for ordered fail-fast ODS template & legacy modelTarget upgrade migration (F3/S16/T03):
#   1. Enforces strict ordering: dts-platform (preview -> execute -> verify) BEFORE dts-ingestion (preview -> execute -> verify).
#   2. Enforces fail-fast: if dts-platform fails, dts-ingestion migration is never invoked and upgrade exits non-zero.
#   3. Enforces fail-fast: if dts-ingestion verify fails, upgrade exits non-zero.
#   4. Verifies plan-time database blocker detection for active ODS rebuilds and active modelTarget ingestion runs.
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

setup_fixture() {
  local case_dir="$1"
  local pkg="${case_dir}/pkg"
  local site="${case_dir}/site"
  local bin_dir="${case_dir}/bin"
  mkdir -p \
    "${pkg}/dts-stack/services/dts-dbt/macros/dts_platform" \
    "${pkg}/misc" \
    "${pkg}/images" \
    "${site}" \
    "${bin_dir}"

  cp "${REPO_ROOT}/services/dts-dbt/macros/dts_platform/dts_empty_ref.sql" \
    "${pkg}/dts-stack/services/dts-dbt/macros/dts_platform/dts_empty_ref.sql"

  cat > "${bin_dir}/curl" <<'EOF_CURL'
#!/usr/bin/env bash
set -euo pipefail
method="GET"
url=""
prev=""
for arg in "$@"; do
  if [[ "${prev}" == "-X" ]]; then
    method="${arg}"
  fi
  case "${arg}" in
    http://*) url="${arg}" ;;
  esac
  prev="${arg}"
done
printf '%s %s\n' "${method}" "${url}" >> "${TEST_EVENTS_FILE}"
case "${url}" in
  */api/internal/modeling/ods-template-migrations/preview)
    echo "${TEST_PLATFORM_PREVIEW:-{\"status\":200,\"data\":{\"canExecute\":true}}}" ;;
  */api/internal/modeling/ods-template-migrations/execute)
    echo "${TEST_PLATFORM_EXECUTE:-{\"status\":200,\"data\":{\"success\":true}}}" ;;
  */api/internal/modeling/ods-template-migrations/verify)
    echo "${TEST_PLATFORM_VERIFY:-{\"status\":200,\"data\":{\"passed\":true}}}" ;;
  */api/ingestion/internal/ods-migration/preview)
    echo "${TEST_INGESTION_PREVIEW:-{\"canExecute\":true}}" ;;
  */api/ingestion/internal/ods-migration/execute*)
    echo "${TEST_INGESTION_EXECUTE:-{\"dryRun\":false,\"migratedTasks\":2}}" ;;
  */api/ingestion/internal/ods-migration/verify)
    echo "${TEST_INGESTION_VERIFY:-{\"verified\":true}}" ;;
  *)
    exit 1 ;;
esac
EOF_CURL
  chmod +x "${bin_dir}/curl"

  cat > "${bin_dir}/docker" <<'EOF_DOCKER'
#!/usr/bin/env bash
set -euo pipefail
if [[ "${1:-}" == "version" ]]; then
  echo "27.0.0"
  exit 0
fi
if [[ "${1:-}" == "inspect" ]]; then
  echo "true"
  exit 0
fi
if [[ "${1:-}" == "exec" ]]; then
  if [[ "$*" == *"operational_active_claim_key"* ]]; then
    echo "0"
    exit 0
  fi
  if [[ "$*" == *"modeling_ods_rebuild"* ]]; then
    echo "${TEST_ACTIVE_ODS_REBUILDS:-0}"
    exit 0
  fi
  if [[ "$*" == *"modelTarget"* ]]; then
    echo "${TEST_ACTIVE_MODEL_INGESTIONS:-0}"
    exit 0
  fi
  exit 0
fi
if [[ "${1:-}" == "compose" ]]; then
  shift
  if [[ "${1:-}" == "version" ]]; then
    echo "Docker Compose version v2.29.0"
    exit 0
  fi
  while [[ $# -gt 0 ]]; do
    case "$1" in
      -f) shift 2 ;;
      config)
        if [[ "${2:-}" == "--services" ]]; then
          printf 'dts-platform\ndts-ingestion\n'
        fi
        exit 0 ;;
      ps)
        if [[ "$*" == *"-q dts-pg"* ]]; then
          echo "pg-cid"
        else
          printf 'dts-platform\ndts-ingestion\n'
        fi
        exit 0 ;;
      exec)
        shift
        [[ "${1:-}" == "-T" ]] && shift
        svc="${1:-}"
        shift || true
        printf 'exec:%s\n' "${svc}" >> "${TEST_EVENTS_FILE}"
        DTS_INBOUND_FROM_ADMIN="adm-tok" \
        DTS_INGESTION_FROM_PLATFORM_TOKEN="plat-tok" \
          "$@"
        exit $? ;;
      *) shift ;;
    esac
  done
fi
exit 0
EOF_DOCKER
  chmod +x "${bin_dir}/docker"

  cat > "${pkg}/dts-stack/docker-compose-app.yml" <<'EOF_COMPOSE'
services:
  dts-platform:
    image: ${IMAGE_DTS_PLATFORM:-dts-platform:2.2.4}
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:-dts-ingestion:2.2.4}
EOF_COMPOSE
  cp "${pkg}/dts-stack/docker-compose-app.yml" "${site}/docker-compose-app.yml"

  printf 'IMAGE_DTS_PLATFORM=dts-platform:2.2.4\nIMAGE_DTS_INGESTION=dts-ingestion:2.2.4\n' > "${pkg}/dts-stack/imgversion.conf"
  printf 'IMAGE_DTS_PLATFORM=dts-platform:2.2.4\nIMAGE_DTS_INGESTION=dts-ingestion:2.2.4\n' > "${pkg}/dts-stack/.env"
  printf 'IMAGE_DTS_PLATFORM=dts-platform:2.2.3\nIMAGE_DTS_INGESTION=dts-ingestion:2.2.3\n' > "${site}/.env"
  printf 'IMAGE_DTS_PLATFORM=dts-platform:2.2.3\nIMAGE_DTS_INGESTION=dts-ingestion:2.2.3\n' > "${site}/imgversion.conf"
  cat > "${pkg}/misc/release-manifest.json" <<'EOF_MAN'
{"imagesIncluded":["dts-platform:2.2.4","dts-ingestion:2.2.4"]}
EOF_MAN
}

# Case 1: Plan detects active ODS rebuild & active modelTarget blockers; Apply runs Platform -> Ingestion -> Verify strictly in order.
CASE1="${TMP}/ok"
setup_fixture "${CASE1}"
EVENTS1="${CASE1}/events.log"
: > "${EVENTS1}"

DTS_ODS_MIGRATION_READY_SECONDS=2 \
TEST_EVENTS_FILE="${EVENTS1}" \
TEST_ACTIVE_ODS_REBUILDS=1 \
TEST_ACTIVE_MODEL_INGESTIONS=2 \
PATH="${CASE1}/bin:${PATH}" \
  bash "${REPO_ROOT}/bin/dts-upgrade-lite" plan \
  --target "${CASE1}/site" \
  --source "${CASE1}/pkg/dts-stack" \
  --images-dir "${CASE1}/pkg/images" \
  --extra-dir "${CASE1}/pkg/misc" \
  --report-dir "${CASE1}/report-plan" >/dev/null

grep -q 'ODS 重建任务' "${CASE1}/report-plan/risk-list.txt"
grep -q 'modelTarget' "${CASE1}/report-plan/risk-list.txt"

DTS_ODS_MIGRATION_READY_SECONDS=2 \
TEST_EVENTS_FILE="${EVENTS1}" \
PATH="${CASE1}/bin:${PATH}" \
  bash "${REPO_ROOT}/bin/dts-upgrade-lite" apply --yes --skip-db-backup \
  --target "${CASE1}/site" \
  --source "${CASE1}/pkg/dts-stack" \
  --images-dir "${CASE1}/pkg/images" \
  --extra-dir "${CASE1}/pkg/misc" \
  --report-dir "${CASE1}/report-apply" >/dev/null

EXPECTED_ORDER=$'exec:dts-platform\nGET http://127.0.0.1:8081/api/internal/modeling/ods-template-migrations/preview\nPOST http://127.0.0.1:8081/api/internal/modeling/ods-template-migrations/execute\nGET http://127.0.0.1:8081/api/internal/modeling/ods-template-migrations/verify\nexec:dts-ingestion\nPOST http://127.0.0.1:8083/api/ingestion/internal/ods-migration/preview\nPOST http://127.0.0.1:8083/api/ingestion/internal/ods-migration/execute?dryRun=false\nPOST http://127.0.0.1:8083/api/ingestion/internal/ods-migration/verify'
[[ "$(cat "${EVENTS1}")" == "${EXPECTED_ORDER}" ]] || {
  echo "Unexpected migration execution order:" >&2
  cat "${EVENTS1}" >&2
  exit 1
}
grep -q 'ODS migration: platform -> ingestion -> verify passed' "${CASE1}/report-apply/summary.md"

# Case 2: Fail-fast when Platform verify fails -> dts-ingestion MUST NOT be invoked and apply exits non-zero.
CASE2="${TMP}/fail-platform"
setup_fixture "${CASE2}"
EVENTS2="${CASE2}/events.log"
: > "${EVENTS2}"

if DTS_ODS_MIGRATION_READY_SECONDS=2 \
   TEST_EVENTS_FILE="${EVENTS2}" \
   TEST_PLATFORM_VERIFY='{"status":200,"data":{"passed":false}}' \
   PATH="${CASE2}/bin:${PATH}" \
   bash "${REPO_ROOT}/bin/dts-upgrade-lite" apply --yes --skip-db-backup \
     --target "${CASE2}/site" \
     --source "${CASE2}/pkg/dts-stack" \
     --images-dir "${CASE2}/pkg/images" \
     --extra-dir "${CASE2}/pkg/misc" >/dev/null 2>&1; then
  echo "Expected apply to fail when platform ODS migration verify fails" >&2
  exit 1
fi
! grep -q 'exec:dts-ingestion' "${EVENTS2}" || {
  echo "Ingestion migration must not run when platform migration fails" >&2
  exit 1
}

# Case 3: Fail-fast when Ingestion verify fails -> apply exits non-zero.
CASE3="${TMP}/fail-ingestion"
setup_fixture "${CASE3}"
EVENTS3="${CASE3}/events.log"
: > "${EVENTS3}"

if DTS_ODS_MIGRATION_READY_SECONDS=2 \
   TEST_EVENTS_FILE="${EVENTS3}" \
   TEST_INGESTION_VERIFY='{"verified":false,"remainingModelTargetTasks":1}' \
   PATH="${CASE3}/bin:${PATH}" \
   bash "${REPO_ROOT}/bin/dts-upgrade-lite" apply --yes --skip-db-backup \
     --target "${CASE3}/site" \
     --source "${CASE3}/pkg/dts-stack" \
     --images-dir "${CASE3}/pkg/images" \
     --extra-dir "${CASE3}/pkg/misc" >/dev/null 2>&1; then
  echo "Expected apply to fail when ingestion ODS migration verify fails" >&2
  exit 1
fi
grep -q 'exec:dts-ingestion' "${EVENTS3}"

echo "PASS: ordered fail-fast ODS upgrade migration contract verified"
