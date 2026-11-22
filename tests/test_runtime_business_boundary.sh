#!/usr/bin/env bash
set -euo pipefail
REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
FIXTURE_ROOT="$(mktemp -d)"
trap 'rm -rf -- "${FIXTURE_ROOT}"' EXIT
mkdir -p "${FIXTURE_ROOT}/bin/lib"
cp "${REPO_ROOT}/bin/dts-reset" "${FIXTURE_ROOT}/bin/"
cp "${REPO_ROOT}/bin/lib/dts-runtime-files.sh" "${FIXTURE_ROOT}/bin/lib/"
source "${FIXTURE_ROOT}/bin/lib/dts-runtime-files.sh"
mkdir -p "${FIXTURE_ROOT}/services/dts-dbt/macros/dts_platform" "${FIXTURE_ROOT}/services/dts-dbt/models/plan-a" \
  "${FIXTURE_ROOT}/services/dts-dbt/.dts-scoped-runs/candidate-test/target" \
  "${FIXTURE_ROOT}/services/dts-dbt/.dts-run-artifacts/group/target" \
  "${FIXTURE_ROOT}/services/dts-dbt/dbt_model/models" "${FIXTURE_ROOT}/services/dts-dbt/profiles" \
  "${FIXTURE_ROOT}/services/dts-airflow/dags/exchange" "${FIXTURE_ROOT}/services/dts-airflow/extra/dts_runtime" \
  "${FIXTURE_ROOT}/services/dts-airflow/runner/build" "${FIXTURE_ROOT}/services/dts-pg/data"
for name in get_custom_schema.sql dts_schema_only.sql dts_structure_create.sql dts_empty_ref.sql ensure_date_helpers.sql \
  parse_date_safe.sql parse_numeric_safe.sql nullif_placeholder.sql truncate_relation.sql dts_unique_combination.sql; do
  printf 'product macro\n' > "${FIXTURE_ROOT}/services/dts-dbt/macros/dts_platform/${name}"
done
for relative in services/dts-dbt/run-model-build.sh services/dts-dbt/dbt_project.yml \
  services/dts-dbt/dbt_model/models/preset.sql services/dts-dbt/profiles/profiles.yml \
  services/dts-airflow/extra/dts_runtime/dbt_task_factory.py services/dts-airflow/runner/build/addax-env-runner.jar \
  services/dts-pg/data/PG_VERSION; do
  printf 'keep\n' > "${FIXTURE_ROOT}/${relative}"
done
for relative in services/dts-dbt/macros/site.sql services/dts-dbt/models/plan-a/model.sql \
  services/dts-dbt/.dts-scoped-runs/candidate-test/target/manifest.json \
  services/dts-dbt/.dts-run-artifacts/group/target/run_results.json \
  services/dts-airflow/dags/dts_release_build_site.py services/dts-airflow/dags/job.json \
  services/dts-airflow/dags/exchange/source.xlsx.enc; do
  printf 'business\n' > "${FIXTURE_ROOT}/${relative}"
done
printf 'ignore\n' > "${FIXTURE_ROOT}/services/dts-airflow/dags/.airflowignore"
bash "${FIXTURE_ROOT}/bin/dts-reset" --help >/dev/null
bash "${FIXTURE_ROOT}/bin/dts-reset" --dry-run > "${FIXTURE_ROOT}/plan.log"
test -f "${FIXTURE_ROOT}/services/dts-dbt/models/plan-a/model.sql"
grep -q 'macros/site.sql' "${FIXTURE_ROOT}/plan.log"
if grep -q 'DELETE\|dts_platform' "${FIXTURE_ROOT}/plan.log"; then exit 1; fi
# This contract remains runnable without a host Docker daemon.
mkdir -p "${FIXTURE_ROOT}/fake-bin"
cat > "${FIXTURE_ROOT}/fake-bin/docker" <<'DOCKER'
#!/bin/sh
if [ "${RESET_TEST_API_ERROR:-}" = 1 ]; then exit 1; fi
if [ "${RESET_TEST_ACTIVE:-}" = 1 ]; then
  case "$1" in
    ps) echo fake-container ;;
    inspect) printf '/dts-platform\t%s/services/dts-dbt\n' "$RESET_TEST_ROOT" ;;
  esac
fi
DOCKER
chmod +x "${FIXTURE_ROOT}/fake-bin/docker"
if PATH="${FIXTURE_ROOT}/fake-bin:$PATH" RESET_TEST_ROOT="${FIXTURE_ROOT}" RESET_TEST_ACTIVE=1 bash "${FIXTURE_ROOT}/bin/dts-reset" --force >"${FIXTURE_ROOT}/active.log" 2>&1; then exit 1; fi
grep -q 'Reset refused' "${FIXTURE_ROOT}/active.log"
test -f "${FIXTURE_ROOT}/services/dts-dbt/models/plan-a/model.sql"
if PATH="${FIXTURE_ROOT}/fake-bin:$PATH" RESET_TEST_API_ERROR=1 bash "${FIXTURE_ROOT}/bin/dts-reset" --force >"${FIXTURE_ROOT}/api-error.log" 2>&1; then exit 1; fi
grep -q 'Cannot verify stopped services' "${FIXTURE_ROOT}/api-error.log"
test -f "${FIXTURE_ROOT}/services/dts-dbt/models/plan-a/model.sql"
PATH="${FIXTURE_ROOT}/fake-bin:$PATH" bash "${FIXTURE_ROOT}/bin/dts-reset" --force >/dev/null
for relative in services/dts-dbt/macros/dts_platform/parse_date_safe.sql services/dts-dbt/macros/dts_platform/dts_unique_combination.sql \
  services/dts-dbt/run-model-build.sh services/dts-dbt/dbt_model/models/preset.sql services/dts-dbt/profiles/profiles.yml \
  services/dts-airflow/extra/dts_runtime/dbt_task_factory.py services/dts-airflow/runner/build/addax-env-runner.jar \
  services/dts-pg/data/PG_VERSION services/dts-airflow/dags/.airflowignore; do
  test -f "${FIXTURE_ROOT}/${relative}"
done
for relative in services/dts-dbt/macros/site.sql services/dts-dbt/models/plan-a/model.sql \
  services/dts-dbt/.dts-scoped-runs services/dts-dbt/.dts-run-artifacts services/dts-airflow/dags/job.json services/dts-airflow/dags/exchange \
  services/dts-airflow/dags/dts_release_build_site.py; do
  test ! -e "${FIXTURE_ROOT}/${relative}"
done
# The build must not recover a runner from the mutable business DAG directory.
locate_function="$(awk '/^locate_addax_runner_jar\(\)/ { emit=1 } emit { print } emit && /^}/ { exit }' "${REPO_ROOT}/builds/dts-build.sh")"
printf 'obsolete\n' > "${FIXTURE_ROOT}/services/dts-airflow/dags/addax-env-runner.jar"
rm "${FIXTURE_ROOT}/services/dts-airflow/runner/build/addax-env-runner.jar"
if (eval "${locate_function}"; REPO_ROOT="${FIXTURE_ROOT}"; locate_addax_runner_jar); then exit 1; fi
printf 'fresh\n' > "${FIXTURE_ROOT}/services/dts-airflow/runner/build/addax-env-runner.jar"
result="$(eval "${locate_function}"; REPO_ROOT="${FIXTURE_ROOT}"; locate_addax_runner_jar)"
[[ "${result}" == "${FIXTURE_ROOT}/services/dts-airflow/runner/build/addax-env-runner.jar" ]]
echo 'runtime/business ownership and reset boundary OK'
