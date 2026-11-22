#!/usr/bin/env bash
# Contract test for dts-upgrade-lite admin-to-ingestion credential migration across both
# mapping-style and list-style Compose environment blocks, idempotent apply, postcheck,
# and plan-time database blocker detection.
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

run_case() {
  local style="$1"
  local case_dir="${TMP}/${style}"
  local pkg="${case_dir}/pkg"
  local site="${case_dir}/site"
  local bin_dir="${case_dir}/bin"
  local report_dir="${case_dir}/report"
  mkdir -p "${pkg}/dts-stack" "${pkg}/misc" "${pkg}/images" "${site}" "${bin_dir}"

  cat > "${bin_dir}/docker" <<'EOF_DOCKER'
#!/usr/bin/env bash
if [[ "${1:-}" == "version" ]]; then
  echo "27.0.0"
  exit 0
fi
if [[ "${1:-}" == "image" && "${2:-}" == "inspect" ]]; then
  echo "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa 1 bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
  exit 0
fi
if [[ "${1:-}" == "inspect" ]]; then
  echo "true"
  exit 0
fi
if [[ "${1:-}" == "exec" ]]; then
  if [[ "$*" == *"operational_active_claim_key"* ]]; then
    echo "${TEST_ACTIVE_RUNS:-0}"
    exit 0
  fi
  if [[ "$*" == *"pg_database"* ]]; then
    echo "${TEST_DS_DB_EXISTS:-1}"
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
  compose_file=""
  while [[ $# -gt 0 ]]; do
    case "$1" in
      -f) compose_file="$2"; shift 2 ;;
      config)
        python3 - "${compose_file}" <<'PY'
import sys, yaml
doc = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))
assert isinstance(doc, dict) and "services" in doc
PY
        exit 0 ;;
      ps)
        if [[ "$*" == *"-q dts-pg"* ]]; then
          echo "pg-container-id"
        else
          echo "dts-admin"
          echo "dts-ingestion"
        fi
        exit 0 ;;
      exec)
        if [[ "$*" == *"printenv DTS_ADDAX_IMAGE"* ]]; then
          echo "dts-addax:6.3.0"
        fi
        exit 0 ;;
      *) shift ;;
    esac
  done
fi
exit 0
EOF_DOCKER
  chmod +x "${bin_dir}/docker"

  cat > "${pkg}/dts-stack/docker-compose-app.yml" <<'EOF_SRC'
services:
  dts-admin:
    image: ${IMAGE_DTS_ADMIN:-dts-admin:1.0.0}
    environment:
      DTS_ADMIN_TO_INGESTION_TOKEN: ${DTS_ADMIN_TO_INGESTION_TOKEN:-}
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:-dts-ingestion:1.0.0}
    environment:
      DTS_ADMIN_TO_INGESTION_TOKEN: ${DTS_ADMIN_TO_INGESTION_TOKEN:-}
EOF_SRC

  printf 'IMAGE_DTS_ADMIN=dts-admin:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\nIMAGE_DTS_DATASERVICE=dts-dataservice:1.0.0\nIMAGE_ADDAX=dts-addax:6.3.0\n' > "${pkg}/dts-stack/imgversion.conf"
  printf 'IMAGE_DTS_ADMIN=dts-admin:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\nIMAGE_DTS_DATASERVICE=dts-dataservice:1.0.0\nIMAGE_ADDAX=dts-addax:6.3.0\nDTS_ADMIN_TO_INGESTION_TOKEN=pkg-default\n' > "${pkg}/dts-stack/.env"
  cat > "${pkg}/misc/release-manifest.json" <<'EOF_MAN'
{"imagesIncluded":["dts-admin:1.0.0","dts-ingestion:1.0.0","dts-dataservice:1.0.0"]}
EOF_MAN

  if [[ "${style}" == "list" ]]; then
    cat > "${site}/docker-compose-app.yml" <<'EOF_LIST'
services:
  dts-admin:
    image: ${IMAGE_DTS_ADMIN:-dts-admin:1.0.0}
    environment:
      - EXISTING_VAR=keep-me
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:-dts-ingestion:1.0.0}
    environment:
      - EXISTING_INGESTION=keep-me
EOF_LIST
  else
    cat > "${site}/docker-compose-app.yml" <<'EOF_MAP'
services:
  dts-admin:
    image: ${IMAGE_DTS_ADMIN:-dts-admin:1.0.0}
    environment:
      EXISTING_VAR: keep-me
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:-dts-ingestion:1.0.0}
    environment:
      EXISTING_INGESTION: keep-me
EOF_MAP
  fi
  printf 'IMAGE_DTS_ADMIN=dts-admin:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\nIMAGE_ADDAX=dts-addax:6.0.8\n' > "${site}/.env"
  printf 'IMAGE_DTS_ADMIN=dts-admin:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\nIMAGE_ADDAX=dts-addax:6.0.8\n' > "${site}/imgversion.conf"

  # Plan with simulated active operational run and missing dataservice DB must report blockers in risk-list.txt.
  TEST_ACTIVE_RUNS=2 TEST_DS_DB_EXISTS=0 PATH="${bin_dir}:${PATH}" bash "${REPO_ROOT}/bin/dts-upgrade-lite" plan \
    --target "${site}" --source "${pkg}/dts-stack" --images-dir "${pkg}/images" --extra-dir "${pkg}/misc" \
    --report-dir "${report_dir}" >/dev/null
  grep -q '20261117_23_model_output_claim' "${report_dir}/risk-list.txt"
  grep -q 'dts_dataservice' "${report_dir}/risk-list.txt"

  # Plan must not mutate target files.
  ! grep -q 'DTS_ADMIN_TO_INGESTION_TOKEN' "${site}/docker-compose-app.yml"
  ! grep -q 'DTS_ADMIN_TO_INGESTION_TOKEN' "${site}/.env"

  TEST_ACTIVE_RUNS=0 PATH="${bin_dir}:${PATH}" bash "${REPO_ROOT}/bin/dts-upgrade-lite" apply --yes --skip-db-backup \
    --target "${site}" --source "${pkg}/dts-stack" --images-dir "${pkg}/images" --extra-dir "${pkg}/misc" >/dev/null

  grep -q 'DTS_ADMIN_TO_INGESTION_TOKEN=' "${site}/.env"
  token_1="$(sed -n 's/^DTS_ADMIN_TO_INGESTION_TOKEN=//p' "${site}/.env")"
  [[ "${#token_1}" -eq 64 ]]

  if [[ "${style}" == "list" ]]; then
    test "$(grep -c -- '- DTS_ADMIN_TO_INGESTION_TOKEN=\${DTS_ADMIN_TO_INGESTION_TOKEN:-}' "${site}/docker-compose-app.yml")" -eq 2
  else
    test "$(grep -c -- 'DTS_ADMIN_TO_INGESTION_TOKEN: \${DTS_ADMIN_TO_INGESTION_TOKEN:-}' "${site}/docker-compose-app.yml")" -eq 2
  fi

  # Re-apply must preserve the generated site token and not duplicate entries.
  TEST_ACTIVE_RUNS=0 PATH="${bin_dir}:${PATH}" bash "${REPO_ROOT}/bin/dts-upgrade-lite" apply --yes --skip-db-backup \
    --target "${site}" --source "${pkg}/dts-stack" --images-dir "${pkg}/images" --extra-dir "${pkg}/misc" >/dev/null
  token_2="$(sed -n 's/^DTS_ADMIN_TO_INGESTION_TOKEN=//p' "${site}/.env")"
  [[ "${token_1}" == "${token_2}" ]]
  test "$(grep -c 'DTS_ADMIN_TO_INGESTION_TOKEN' "${site}/docker-compose-app.yml")" -eq 2
}

run_case map
run_case list
echo "PASS: dts-upgrade-lite admin settings migration (map+list) and DB blocker preflight passed"
