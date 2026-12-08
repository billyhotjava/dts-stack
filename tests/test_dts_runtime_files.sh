#!/usr/bin/env bash
set -euo pipefail
REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT
source "${REPO_ROOT}/bin/lib/dts-upgrade-common.sh"

dts_managed_runtime_file services/dts-airflow/extra/openmetadata_managed_apis/resources/dag_runner.j2
dts_managed_runtime_file services/dts-dbt/dbt_project.yml
if dts_managed_runtime_file services/dts-dbt/dbt_model/models/stg/static.sql; then exit 1; fi
dts_managed_runtime_file services/dts-dbt/packages.yml
dts_managed_runtime_file services/dts-openmetadata/ingestion/run-dbt-ingestion.sh
dts_managed_runtime_file services/dts-openmetadata/ingestion/dbt.yml
if dts_managed_runtime_file services/dts-openmetadata/ingestion/site.yml; then exit 1; fi
dts_managed_runtime_file services/dts-dbt/dbt_packages.sha256
dts_managed_runtime_file services/dts-dbt/dbt_packages/dbt_utils/macros/generic_tests/accepted_range.sql
if dts_managed_runtime_file services/dts-dbt/models/site_generated.sql; then exit 1; fi
if dts_managed_runtime_file services/dts-dbt/profiles/profiles.yml; then exit 1; fi
dts_managed_runtime_file services/dts-dbt/macros/dts_platform/parse_date_safe.sql
dts_managed_runtime_file services/dts-dbt/macros/dts_platform/dts_unique_combination.sql
dts_managed_runtime_file services/dts-dbt/macros/dts_platform/dts_data_run.sql
dts_managed_runtime_file services/dts-dbt/macros/dts_platform/dts_platform_contract.sql
dts_managed_runtime_file services/dts-dbt/run-with-plan.py
# Platform macros live only in macros/dts_platform; the old flat names are no longer product files.
for business_file in services/dts-dbt/macros/site_macro.sql \
  services/dts-dbt/macros/parse_date_safe.sql \
  services/dts-dbt/macros/dts_data_run.sql \
  services/dts-dbt/macros/dts_platform/site/extra.sql \
  services/dts-dbt/macros/dts_platform/notes.md \
  services/dts-dbt/dbt_model/macros/dts_data_run.sql \
  services/dts-dbt/macros/site/dts_data_run.sql \
  services/dts-dbt/macros/site/get_custom_schema.sql \
  services/dts-dbt/.dts-scoped-runs/candidate-abc/run.sh \
  services/dts-airflow/dags/dts_release_build_postgres_primary.py \
  services/dts-airflow/dags/ingestion_revision_1.py \
  services/dts-airflow/dags/job.json \
  services/dts-airflow/dags/exchange/source.xlsx.enc; do
  if dts_managed_runtime_file "${business_file}"; then exit 1; fi
done

PACKAGE_ROOT="${TMP_DIR}/package"
SOURCE_ROOT="${PACKAGE_ROOT}/dts-stack"
EXTRA_DIR="${PACKAGE_ROOT}/extra"
TARGET_DIR="${TMP_DIR}/installed"
OM_REL="services/dts-openmetadata/ingestion/run-dbt-ingestion.sh"
OM_CONFIG_REL="services/dts-openmetadata/ingestion/dbt.yml"
RUNTIME_REL="services/dts-airflow/extra/dts_runtime/dbt_task_factory.py"
NEW_REL="services/dts-airflow/extra/dts_runtime/new_support.py"
SITE_REL="services/dts-airflow/config/site.cfg"
mkdir -p "${PACKAGE_ROOT}/images" "${EXTRA_DIR}" \
  "$(dirname "${SOURCE_ROOT}/${RUNTIME_REL}")" "$(dirname "${TARGET_DIR}/${RUNTIME_REL}")" \
  "$(dirname "${SOURCE_ROOT}/${NEW_REL}")" \
  "$(dirname "${SOURCE_ROOT}/${SITE_REL}")" "$(dirname "${TARGET_DIR}/${SITE_REL}")"
mkdir -p "$(dirname "${SOURCE_ROOT}/${OM_REL}")" "$(dirname "${TARGET_DIR}/${OM_REL}")"
printf "new ingestion\n" > "${SOURCE_ROOT}/${OM_REL}"
printf "old ingestion\n" > "${TARGET_DIR}/${OM_REL}"
printf "new template\n" > "${SOURCE_ROOT}/${OM_CONFIG_REL}"
printf "old template\n" > "${TARGET_DIR}/${OM_CONFIG_REL}"
printf 'new factory\n' > "${SOURCE_ROOT}/${RUNTIME_REL}"
printf 'old factory\n' > "${TARGET_DIR}/${RUNTIME_REL}"
printf 'release DAG\n' > "${SOURCE_ROOT}/${NEW_REL}"
printf 'package config\n' > "${SOURCE_ROOT}/${SITE_REL}"
printf 'site config\n' > "${TARGET_DIR}/${SITE_REL}"

# Exercise the real metadata producer with a minimal Docker-save archive.
python3 - "${PACKAGE_ROOT}/images/app.tar" <<'PY'
import io, json, sys, tarfile
with tarfile.open(sys.argv[1], 'w') as archive:
    for name, value in {
        'manifest.json': [{'Config': 'config.json', 'RepoTags': ['dts-platform:test'], 'Layers': []}],
        'config.json': {'architecture': 'amd64', 'os': 'linux', 'config': {'Labels': {}}},
    }.items():
        data = json.dumps(value).encode()
        entry = tarfile.TarInfo(name)
        entry.size = len(data)
        archive.addfile(entry, io.BytesIO(data))
PY
python3 "${REPO_ROOT}/builds/write-release-metadata.py" --root "${PACKAGE_ROOT}" --metadata-dir extra --revision 0123456789abcdef
dts_verify_package_files "${SOURCE_ROOT}" "${EXTRA_DIR}"
dts_verify_image_files "${PACKAGE_ROOT}/images" "${EXTRA_DIR}"
[[ "$(upgrade_manifest_images "${EXTRA_DIR}/release-manifest.json")" == app.tar ]]

printf 'corrupted\n' > "${SOURCE_ROOT}/${RUNTIME_REL}"
if dts_verify_package_files "${SOURCE_ROOT}" "${EXTRA_DIR}"; then exit 1; fi
printf 'new factory\n' > "${SOURCE_ROOT}/${RUNTIME_REL}"
mv "${EXTRA_DIR}/files-checksums.txt" "${TMP_DIR}/saved-checksums.txt"
if dts_verify_package_files "${SOURCE_ROOT}" "${EXTRA_DIR}"; then exit 1; fi
mv "${TMP_DIR}/saved-checksums.txt" "${EXTRA_DIR}/files-checksums.txt"
printf 'unlisted code\n' > "${SOURCE_ROOT}/extra.py"
if dts_verify_package_files "${SOURCE_ROOT}" "${EXTRA_DIR}"; then exit 1; fi
rm "${SOURCE_ROOT}/extra.py"

dts_preflight_runtime_paths "${SOURCE_ROOT}" "${TARGET_DIR}"
if dts_preflight_runtime_paths "${SOURCE_ROOT}" "${SOURCE_ROOT}"; then exit 1; fi
mv "${TARGET_DIR}/${RUNTIME_REL}" "${TMP_DIR}/saved-old.py"
ln -s "${TMP_DIR}/saved-old.py" "${TARGET_DIR}/${RUNTIME_REL}"
if dts_preflight_runtime_paths "${SOURCE_ROOT}" "${TARGET_DIR}"; then exit 1; fi
rm "${TARGET_DIR}/${RUNTIME_REL}"
mv "${TMP_DIR}/saved-old.py" "${TARGET_DIR}/${RUNTIME_REL}"

# Even if a package contains a generated DAG/site macro, an existing site's
# business file remains authoritative and is never overwritten by runtime sync.
for relative in services/dts-airflow/dags/dts_release_build_site.py services/dts-dbt/macros/site.sql services/dts-dbt/dbt_model/models/stg/site.sql; do
  mkdir -p "$(dirname "${SOURCE_ROOT}/${relative}")" "$(dirname "${TARGET_DIR}/${relative}")"
  printf 'package business\n' > "${SOURCE_ROOT}/${relative}"
  printf 'site business\n' > "${TARGET_DIR}/${relative}"
done
# A target from before macros/dts_platform keeps old flat copies, and a file the new
# package dropped from macros/dts_platform; both would load twice in dbt.
PLATFORM_MACRO_REL="services/dts-dbt/macros/dts_platform/dts_data_run.sql"
LEGACY_MACRO_REL="services/dts-dbt/macros/dts_data_run.sql"
DROPPED_MACRO_REL="services/dts-dbt/macros/dts_platform/dropped.sql"
mkdir -p "$(dirname "${SOURCE_ROOT}/${PLATFORM_MACRO_REL}")" "$(dirname "${TARGET_DIR}/${DROPPED_MACRO_REL}")"
printf 'new platform macro\n' > "${SOURCE_ROOT}/${PLATFORM_MACRO_REL}"
printf 'old flat platform macro\n' > "${TARGET_DIR}/${LEGACY_MACRO_REL}"
printf 'dropped platform macro\n' > "${TARGET_DIR}/${DROPPED_MACRO_REL}"
# Refresh the verified package manifest for the added fixture files.
python3 "${REPO_ROOT}/builds/write-release-metadata.py" --root "${PACKAGE_ROOT}" --metadata-dir extra --revision 0123456789abcdef

# Real file synchronization/rollback, with no Docker invocation.
UPGRADE_TIMESTAMP=fixture
upgrade_init_logs "${TARGET_DIR}" "${UPGRADE_TIMESTAMP}"
upgrade_init_backup_state "${TARGET_DIR}" "${UPGRADE_TIMESTAMP}"
upgrade_sync_new_files "${SOURCE_ROOT}" "${TARGET_DIR}"
upgrade_write_rollback_manifests "${EXTRA_DIR}"
cmp "${SOURCE_ROOT}/${RUNTIME_REL}" "${TARGET_DIR}/${RUNTIME_REL}"
cmp "${SOURCE_ROOT}/${OM_REL}" "${TARGET_DIR}/${OM_REL}"
cmp "${SOURCE_ROOT}/${OM_CONFIG_REL}" "${TARGET_DIR}/${OM_CONFIG_REL}"
grep -Fq 'site config' "${TARGET_DIR}/${SITE_REL}"
grep -Fq 'site business' "${TARGET_DIR}/services/dts-airflow/dags/dts_release_build_site.py"
grep -Fq 'site business' "${TARGET_DIR}/services/dts-dbt/macros/site.sql"
test -f "${TARGET_DIR}/${NEW_REL}"
cmp "${SOURCE_ROOT}/${PLATFORM_MACRO_REL}" "${TARGET_DIR}/${PLATFORM_MACRO_REL}"
test ! -e "${TARGET_DIR}/${LEGACY_MACRO_REL}"
test ! -e "${TARGET_DIR}/${DROPPED_MACRO_REL}"
grep -Fq 'old flat platform macro' "${UPGRADE_BACKUP_DIR}/${LEGACY_MACRO_REL}"
dts_verify_package_files "${SOURCE_ROOT}" "${EXTRA_DIR}"
upgrade_restore_backed_up_files "${TARGET_DIR}" "${UPGRADE_BACKUP_DIR}" "${UPGRADE_BACKUP_DIR}/rollback-manifest.json"
grep -Fq 'old flat platform macro' "${TARGET_DIR}/${LEGACY_MACRO_REL}"
grep -Fq 'dropped platform macro' "${TARGET_DIR}/${DROPPED_MACRO_REL}"
test ! -e "${TARGET_DIR}/${PLATFORM_MACRO_REL}"
grep -Fq "old ingestion" "${TARGET_DIR}/${OM_REL}"
grep -Fq "old template" "${TARGET_DIR}/${OM_CONFIG_REL}"
grep -Fq 'old factory' "${TARGET_DIR}/${RUNTIME_REL}"
test ! -e "${TARGET_DIR}/${NEW_REL}"
grep -Fq 'site config' "${TARGET_DIR}/${SITE_REL}"
grep -Fq 'site business' "${TARGET_DIR}/services/dts-airflow/dags/dts_release_build_site.py"
grep -Fq 'site business' "${TARGET_DIR}/services/dts-dbt/macros/site.sql"
# An unchanged file must not retain unreadable permissions after synchronization.
cp "${SOURCE_ROOT}/${RUNTIME_REL}" "${TARGET_DIR}/${RUNTIME_REL}"
chmod 700 "${TARGET_DIR}/services/dts-airflow/extra" "$(dirname "${TARGET_DIR}/${RUNTIME_REL}")"
chmod 600 "${TARGET_DIR}/${RUNTIME_REL}"
upgrade_sync_new_files "${SOURCE_ROOT}" "${TARGET_DIR}"
[[ "$(stat -c %a "${TARGET_DIR}/${RUNTIME_REL}")" == 644 ]]
[[ "$(stat -c %a "${TARGET_DIR}/services/dts-airflow/extra")" == 755 ]]

# Local dev runtime sync updates managed service files, removes retired flat platform macros,
# preserves site/business files, and never copies repo-root scripts into .local/runtime.
LOCAL_SRC="${TMP_DIR}/local-repo"
LOCAL_RT="${LOCAL_SRC}/.local/runtime"
mkdir -p \
  "${LOCAL_SRC}/bin" \
  "${LOCAL_SRC}/services/dts-pg/data/pgdata" \
  "${LOCAL_SRC}/services/dts-dbt/macros/dts_platform" \
  "${LOCAL_SRC}/services/dts-airflow/extra/dts_runtime" \
  "${LOCAL_RT}/services/dts-dbt/macros/dts_platform" \
  "${LOCAL_RT}/services/dts-dbt/models" \
  "${LOCAL_RT}/services/dts-airflow/extra/dts_runtime" \
  "${LOCAL_RT}/services/dts-airflow/dags"
printf 'root tool\n' > "${LOCAL_SRC}/bin/dts-reset"
printf 'new macro\n' > "${LOCAL_SRC}/services/dts-dbt/macros/dts_platform/dts_data_run.sql"
printf 'new contract\n' > "${LOCAL_SRC}/services/dts-dbt/macros/dts_platform/dts_platform_contract.sql"
printf '#!/bin/sh\necho new\n' > "${LOCAL_SRC}/services/dts-dbt/run-model-build.sh"
printf 'print("plan")\n' > "${LOCAL_SRC}/services/dts-dbt/run-with-plan.py"
chmod 600 "${LOCAL_SRC}/services/dts-dbt/run-with-plan.py"
printf 'new operator\n' > "${LOCAL_SRC}/services/dts-airflow/extra/dts_runtime/ingestion_operator.py"
printf 'old flat macro\n' > "${LOCAL_RT}/services/dts-dbt/macros/dts_data_run.sql"
printf 'retired macro\n' > "${LOCAL_RT}/services/dts-dbt/macros/dts_platform/dropped.sql"
printf 'site macro\n' > "${LOCAL_RT}/services/dts-dbt/macros/site_custom.sql"
printf 'site model\n' > "${LOCAL_RT}/services/dts-dbt/models/site.sql"
printf 'site dag\n' > "${LOCAL_RT}/services/dts-airflow/dags/custom.py"
printf 'old operator\n' > "${LOCAL_RT}/services/dts-airflow/extra/dts_runtime/ingestion_operator.py"

chmod 000 "${LOCAL_SRC}/services/dts-pg/data/pgdata"
dts_sync_local_runtime_services "${LOCAL_SRC}" "${LOCAL_RT}" 2>"${TMP_DIR}/local-sync.stderr"
chmod 700 "${LOCAL_SRC}/services/dts-pg/data/pgdata"
[[ ! -s "${TMP_DIR}/local-sync.stderr" ]] || { cat "${TMP_DIR}/local-sync.stderr" >&2; exit 1; }
cmp "${LOCAL_SRC}/services/dts-dbt/macros/dts_platform/dts_data_run.sql" "${LOCAL_RT}/services/dts-dbt/macros/dts_platform/dts_data_run.sql"
cmp "${LOCAL_SRC}/services/dts-dbt/macros/dts_platform/dts_platform_contract.sql" "${LOCAL_RT}/services/dts-dbt/macros/dts_platform/dts_platform_contract.sql"
cmp "${LOCAL_SRC}/services/dts-dbt/run-model-build.sh" "${LOCAL_RT}/services/dts-dbt/run-model-build.sh"
cmp "${LOCAL_SRC}/services/dts-dbt/run-with-plan.py" "${LOCAL_RT}/services/dts-dbt/run-with-plan.py"
cmp "${LOCAL_SRC}/services/dts-airflow/extra/dts_runtime/ingestion_operator.py" "${LOCAL_RT}/services/dts-airflow/extra/dts_runtime/ingestion_operator.py"
[[ "$(stat -c %a "${LOCAL_RT}/services/dts-dbt/run-model-build.sh")" == 755 ]]
[[ "$(stat -c %a "${LOCAL_RT}/services/dts-dbt/run-with-plan.py")" == 644 ]]
[[ "$(stat -c %a "${LOCAL_RT}/services/dts-airflow/extra/dts_runtime/ingestion_operator.py")" == 644 ]]
test ! -e "${LOCAL_RT}/services/dts-dbt/macros/dts_data_run.sql"
test ! -e "${LOCAL_RT}/services/dts-dbt/macros/dts_platform/dropped.sql"
test ! -e "${LOCAL_RT}/bin/dts-reset"
grep -Fq 'site macro' "${LOCAL_RT}/services/dts-dbt/macros/site_custom.sql"
grep -Fq 'site model' "${LOCAL_RT}/services/dts-dbt/models/site.sql"
grep -Fq 'site dag' "${LOCAL_RT}/services/dts-airflow/dags/custom.py"
# Idempotent when nothing changed, still repairs tight file modes silently, and refuses unsafe targets.
chmod 600 "${LOCAL_RT}/services/dts-dbt/run-with-plan.py"
[[ -z "$(dts_sync_local_runtime_services "${LOCAL_SRC}" "${LOCAL_RT}")" ]]
[[ "$(stat -c %a "${LOCAL_RT}/services/dts-dbt/run-with-plan.py")" == 644 ]]
if dts_sync_local_runtime_services "${LOCAL_SRC}" "${LOCAL_SRC}" 2>/dev/null; then exit 1; fi
mkdir -p "${LOCAL_SRC}/services/nested/services"
if dts_sync_local_runtime_services "${LOCAL_SRC}" "${LOCAL_SRC}/services/nested" 2>/dev/null; then exit 1; fi
rm -rf "${LOCAL_SRC}/services/nested"
echo 'runtime package and rollback contract OK'
