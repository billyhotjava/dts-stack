#!/usr/bin/env bash
# Static contract tests that need no Docker daemon, network access or deployment .env.
# builds/dts-build.sh runs them during pre-flight so a release cannot ship a Compose,
# upgrade or runtime-file regression (for example a service token wired on one side only).
# Add a test here only once it passes offline on a clean checkout.
set -uo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
TESTS=(
  test_res_contract.sh
  test_compose_analytics_semantic_publish_token.sh
  test_compose_service_token_matrix.sh
  test_compose_ingestion_private_targets.sh
  test_airflow_runtime_operators.sh
  test_compose_legacy_v1_interpolation.sh
  test_init_keycloak_realm_provisioning.sh
  test_compose_restart_policy.sh
  test_platform_webapp_waits_for_backends.sh
  test_runtime_healthcheck_tools.sh
  test_dbt_runtime_profile_preflight.sh
  test_dts_runtime_files.sh
  test_runtime_business_boundary.sh
  test_dbt_run_output_isolation.sh
  test_dbt_runtime_startup.sh
  test_dts_runtime_permissions.sh
  test_openmetadata_dbt_ingestion.sh
  test_dts_image_versioning.sh
  test_dts_build_pack_contents.sh
  test_platform_tests_compiled.sh
  test_offline_build_deps.sh
  test_dts_upgrade_e2e.sh
  test_dts_upgrade_env_merge.sh
  test_dts_upgrade_preflight.sh
  test_dts_upgrade_compose_merge.sh
  test_dts_upgrade_compose_compat.sh
  test_dts_upgrade_config_merge.sh
  test_dts_upgrade_sync_new_files.sh
  test_dts_upgrade_backup_and_rollback.sh
  test_dts_upgrade_rollback.sh
  test_dts_upgrade_lite.sh
  test_dts_upgrade_lite_admin_settings.sh
  test_dts_upgrade_lite_path_invariant.sh
  test_dts_upgrade_lite_robustness.sh
  test_dts_upgrade_mode_and_pg_checks.sh
  test_dts_upgrade_ods_migration.sh
)

# Tests that drive a scratch copy of dts-build.sh must not re-enter this runner.
export DTS_CONTRACT_TESTS_RUNNING=1
log_dir="$(mktemp -d)"
trap 'rm -rf "${log_dir}"' EXIT
failed=()
for test in "${TESTS[@]}"; do
  # Scratch-repository tests must not inherit the outer release's identity or image config.
  if env -u DTS_BUILD_EXPECTED_SHA -u DTS_BUILD_TIMESTAMP -u IMGVERSION_FILE bash "${REPO_ROOT}/tests/${test}" >"${log_dir}/${test}.log" 2>&1; then
    echo "[contract] PASS ${test}"
  else
    echo "[contract] FAIL ${test}" >&2
    tail -n 20 "${log_dir}/${test}.log" | sed 's/^/[contract]   /' >&2
    failed+=("${test}")
  fi
done

if (( ${#failed[@]} > 0 )); then
  echo "[contract] ${#failed[@]} of ${#TESTS[@]} contract tests failed: ${failed[*]}" >&2
  exit 1
fi
echo "[contract] all ${#TESTS[@]} contract tests passed"
