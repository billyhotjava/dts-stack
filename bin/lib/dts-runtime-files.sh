#!/usr/bin/env bash

# Shared by both offline upgraders; no Python or network access required.
# Platform dbt macros ship as one directory, macros/dts_platform, replaced as a whole by
# upgrades. Every other file under macros/ belongs to the site or a business package.
# Releases before that directory installed these names directly under macros/.
dts_legacy_platform_dbt_macro() {
  case "$1" in
    get_custom_schema.sql|dts_schema_only.sql|dts_structure_create.sql|dts_data_run.sql|dts_empty_ref.sql|ensure_date_helpers.sql|parse_date_safe.sql|parse_numeric_safe.sql|nullif_placeholder.sql|truncate_relation.sql|dts_unique_combination.sql) return 0 ;;
    *) return 1 ;;
  esac
}

# Target files an upgrade must back up and remove so dbt never loads a platform macro
# twice: old copies directly under macros/, and files in macros/dts_platform the new
# package no longer ships. Prints NUL-separated paths relative to the target root.
dts_retired_platform_macros() {
  local source_root="${1%/}" target_root="${2%/}" file name
  local platform=services/dts-dbt/macros/dts_platform
  [[ -d "${source_root}/${platform}" ]] || return 0
  for file in "${target_root}/services/dts-dbt/macros/"*.sql; do
    [[ -f "${file}" && ! -L "${file}" ]] || continue
    name="${file##*/}"
    dts_legacy_platform_dbt_macro "${name}" && printf '%s\0' "services/dts-dbt/macros/${name}"
  done
  for file in "${target_root}/${platform}/"*; do
    [[ -f "${file}" && ! -L "${file}" ]] || continue
    name="${file##*/}"
    [[ -f "${source_root}/${platform}/${name}" ]] || printf '%s\0' "${platform}/${name}"
  done
  return 0
}

dts_managed_runtime_file() {
  case "$1" in
    */data/*|*/config/*|*/profiles/*|*/tests/*|*/__pycache__/*|*.pyc) return 1 ;;
    bin/*|init.sh|start.sh|stop.sh|imgversion*.conf) return 0 ;;
    services/dts-airflow/extra/*.py|services/dts-airflow/extra/*.sh|services/dts-airflow/extra/*.j2|services/dts-airflow/extra/*.html|services/dts-airflow/plugins/*.py) return 0 ;;
    # All DAGs are generated from platform/ingestion records, including release DAGs.
    services/dts-airflow/dags/*|services/dts-dbt/.dts-scoped-runs/*|services/dts-dbt/.dts-run-artifacts/*|services/dts-dbt/models/*|services/dts-dbt/target/*|services/dts-dbt/logs/*|services/dts-dbt/seeds/*) return 1 ;;
    services/dts-dbt/macros/dts_platform/*.sql)
      [[ "${1%/*}" == services/dts-dbt/macros/dts_platform ]] ;;
    services/dts-dbt/run-model-build.sh|services/dts-dbt/run-tests.sh|services/dts-dbt/run-with-plan.py) return 0 ;;
    services/dts-openmetadata/ingestion/run-dbt-ingestion.sh|services/dts-openmetadata/ingestion/dbt.yml) return 0 ;;
    services/dts-dbt/dbt_project.yml) return 0 ;;
    services/dts-dbt/packages.yml|services/dts-dbt/dbt_packages.sha256|services/dts-dbt/dbt_packages/*) return 0 ;;
    *) return 1 ;;
  esac
}

dts_safe_relative_path() {
  [[ -n "$1" && "$1" != /* && "$1" != *$'\n'* && "$1" != *$'\r'* && "$1" != *\\* ]] || return 1
  case "/$1/" in */../*|*/./*|*//*) return 1 ;; esac
}

dts_no_symlink_path() {
  local rel="$2" part current="$1"
  local -a parts=()
  dts_safe_relative_path "${rel}" || return 1
  IFS=/ read -r -a parts <<< "${rel}"
  for part in "${parts[@]}"; do
    current="${current}/${part}"
    [[ ! -L "${current}" ]] || return 1
  done
}

dts_package_requires_files() {
  [[ -f "$1/release-manifest.json" ]] &&
    grep -Eq '"runtimeFilesRequired"[[:space:]]*:[[:space:]]*true' "$1/release-manifest.json"
}

dts_verify_package_files() {
  local source_root="${1%/}" extra_dir="${2%/}" list="${2%/}/files-checksums.txt"
  local line digest rel file actual count=0
  local -A verified=()
  if [[ ! -f "${list}" ]]; then
    if dts_package_requires_files "${extra_dir}"; then
      echo "Missing required files-checksums.txt" >&2
      return 1
    fi
    echo "[dts-upgrade] legacy package: runtime file checksums unavailable" >&2
    return 0
  fi
  [[ -s "${list}" ]] || return 1
  while IFS= read -r line || [[ -n "${line}" ]]; do
    [[ "${line}" =~ ^([[:xdigit:]]{64})\ \ (.+)$ ]] || return 1
    digest="${BASH_REMATCH[1]}"; rel="${BASH_REMATCH[2]}"
    [[ -z "${verified[${rel}]:-}" ]] || return 1
    dts_safe_relative_path "${rel}" || return 1
    case "${rel}" in
      dts-stack/*)
        dts_no_symlink_path "${source_root}" "${rel#dts-stack/}" || return 1
        file="${source_root}/${rel#dts-stack/}" ;;
      extra/*|misc/*)
        dts_no_symlink_path "${extra_dir}" "${rel#*/}" || return 1
        file="${extra_dir}/${rel#*/}" ;;
      *) return 1 ;;
    esac
    [[ -f "${file}" ]] || { echo "Package file missing: ${rel}" >&2; return 1; }
    actual="$(sha256sum -- "${file}")" || return 1
    [[ "${actual%% *}" == "${digest}" ]] || { echo "Package file checksum mismatch: ${rel}" >&2; return 1; }
    verified["${rel}"]=1
    count=$((count + 1))
  done < "${list}"
  # Reject extra runtime files as well as missing/changed files in a verified package.
  while IFS= read -r -d '' file; do
    rel="dts-stack/${file#${source_root}/}"
    [[ -n "${verified[${rel}]:-}" ]] || { echo "Unlisted package file: ${rel}" >&2; return 1; }
  done < <(find "${source_root}" -type f -print0)
  [[ "${count}" -gt 0 ]]
}

dts_image_archives() {
  local line name
  [[ -s "$1" ]] || return 1
  while IFS= read -r line || [[ -n "${line}" ]]; do
    [[ "${line}" =~ ^[[:xdigit:]]{64}\ \ (.+)$ ]] || return 1
    name="${BASH_REMATCH[1]}"
    [[ "${name}" =~ ^[a-zA-Z0-9][a-zA-Z0-9_.:+-]*\.tar$ ]] || return 1
    printf '%s\n' "${name}"
  done < "$1"
}

dts_verify_image_files() {
  local images_dir="$1" extra_dir="$2" names name
  if [[ ! -e "${extra_dir}/checksums.txt" ]]; then
    if dts_package_requires_files "${extra_dir}" &&
      grep -Eq '"imagesIncluded"[[:space:]]*:[[:space:]]*true' "${extra_dir}/release-manifest.json"; then
      echo "Missing required image checksums.txt" >&2
      return 1
    fi
    return 0
  fi
  if [[ ! -s "${extra_dir}/checksums.txt" ]] && ! dts_package_requires_files "${extra_dir}"; then
    return 0
  fi
  names="$(dts_image_archives "${extra_dir}/checksums.txt")" || return 1
  while IFS= read -r name; do
    [[ -f "${images_dir}/${name}" && ! -L "${images_dir}/${name}" ]] || return 1
  done <<< "${names}"
  local checksums_file
  checksums_file="$(cd "${extra_dir}" && pwd -P)/checksums.txt" || return 1
  (cd "${images_dir}" && sha256sum -c "${checksums_file}" >/dev/null)
}

dts_preflight_runtime_paths() {
  local source_root="${1%/}" target_dir="${2%/}" file rel
  local source_real target_real
  source_real="$(cd "${source_root}" && pwd -P)" || return 1
  target_real="$(cd "${target_dir}" && pwd -P)" || return 1
  case "${target_real}/" in "${source_real}/"*) echo "Upgrade source must be separate from target" >&2; return 1 ;; esac
  while IFS= read -r -d '' file; do
    rel="${file#${source_root}/}"
    dts_managed_runtime_file "${rel}" || continue
    dts_no_symlink_path "${target_dir}" "${rel}" || { echo "Unsafe runtime target: ${rel}" >&2; return 1; }
    [[ ! -d "${target_dir}/${rel}" ]] || return 1
  done < <(find "${source_root}" -type f -print0)
}

# Public code must be readable independently of the checkout/build umask.
# Never follow symlinks when adjusting deployment permissions.
dts_prepare_public_runtime_tree() {
  local root="${1%/}" rel="$2" tree="${1%/}/$2" links
  [[ -d "${tree}" ]] || return 0
  dts_no_symlink_path "${root}" "${rel}" || return 1
  links="$(find "${tree}" -type l -print -quit)" || return 1
  [[ -z "${links}" ]] || { echo "Unsafe runtime symlink: ${links}" >&2; return 1; }
  find "${tree}" -type d -exec chmod 0755 -- {} + || return 1
  find "${tree}" -type f -exec chmod 0644 -- {} + || return 1
  find "${tree}" -type f -name '*.sh' -exec chmod 0755 -- {} + || return 1
}

# extra is mounted read-only and consumed by Airflow UID 50000.
dts_prepare_airflow_runtime_permissions() {
  dts_prepare_public_runtime_tree "$1" services/dts-airflow/extra
}

dts_prepare_runtime_permissions() {
  local root="${1%/}" tree file
  dts_prepare_airflow_runtime_permissions "${root}" || return 1
  dts_prepare_public_runtime_tree "${root}" services/dts-airflow/plugins || return 1
  dts_prepare_public_runtime_tree "${root}" services/dts-platform/drivers || return 1
  tree="${root}/services/dts-dbt"
  if [[ -d "${tree}" ]]; then
    dts_no_symlink_path "${root}" services/dts-dbt || return 1
    # Allow access to the named artifact export, without exposing private siblings.
    chmod 0711 -- "${tree}" || return 1
    dts_prepare_public_runtime_tree "${root}" services/dts-dbt/target || return 1
    while IFS= read -r -d '' file; do
      chmod 0755 -- "${file}" || return 1
    done < <(find "${tree}" -maxdepth 1 -type f -name '*.sh' -print0)
  fi
}

# Sync managed runtime files under services/ from the repo into a local dev runtime
# directory (e.g. .local/runtime) and retire legacy flat platform dbt macros so the
# dev stack never runs new backend code against stale dbt macros or helper scripts.
dts_sync_local_runtime_services() {
  local source_root="${1%/}" target_root="${2%/}"
  local source_real target_real file rel dest
  local updated=0 removed=0
  [[ -d "${source_root}/services" && -d "${target_root}/services" ]] || return 0
  [[ ! -L "${source_root}/services" && ! -L "${target_root}/services" ]] || {
    echo "[dts-runtime] Unsafe symlinked services directory" >&2
    return 1
  }
  source_real="$(cd "${source_root}" && pwd -P)" || return 1
  target_real="$(cd "${target_root}" && pwd -P)" || return 1
  if [[ "${source_real}" == "${target_real}" ]]; then
    echo "[dts-runtime] Refusing to sync runtime services onto source root" >&2
    return 1
  fi
  case "${target_real}/" in
    "${source_real}/services/"*)
      echo "[dts-runtime] Refusing to sync runtime services inside source services tree" >&2
      return 1
      ;;
  esac
  while IFS= read -r -d '' file; do
    rel="${file#${source_root}/}"
    dts_managed_runtime_file "${rel}" || continue
    dts_no_symlink_path "${target_root}" "${rel}" || {
      echo "[dts-runtime] Unsafe runtime target: ${rel}" >&2
      return 1
    }
    dest="${target_root}/${rel}"
    [[ ! -d "${dest}" ]] || {
      echo "[dts-runtime] Unexpected directory at runtime target: ${rel}" >&2
      return 1
    }
    if [[ ! -f "${dest}" ]] || ! cmp -s -- "${file}" "${dest}"; then
      mkdir -p -- "$(dirname -- "${dest}")"
      cp --preserve=mode -- "${file}" "${dest}"
      updated=$((updated + 1))
    fi
    case "${rel}" in
      *.sh) chmod 0755 -- "${dest}" || return 1 ;;
      *) chmod 0644 -- "${dest}" || return 1 ;;
    esac
  done < <(find "${source_root}/services" -type d -name data -prune -o -type f -print0)
  while IFS= read -r -d '' rel; do
    dts_no_symlink_path "${target_root}" "${rel}" || {
      echo "[dts-runtime] Unsafe retired macro target: ${rel}" >&2
      return 1
    }
    rm -f -- "${target_root}/${rel}"
    removed=$((removed + 1))
  done < <(dts_retired_platform_macros "${source_root}" "${target_root}")
  dts_prepare_airflow_runtime_permissions "${target_root}" || return 1
  dts_prepare_public_runtime_tree "${target_root}" services/dts-airflow/plugins || return 1
  dts_prepare_public_runtime_tree "${target_root}" services/dts-dbt/macros/dts_platform || return 1
  if (( updated > 0 || removed > 0 )); then
    echo "[dts-runtime] Synced local runtime services (${updated} updated, ${removed} retired macros removed)."
  fi
}

# The command prefix may be Compose v1/v2 or an upgrader's existing wrapper.
# Perform the actual import instead of test -r, which can misreport on old seccomp.
dts_check_airflow_runtime_import() {
  local services="$1" service
  shift
  for service in dts-airflow-webserver dts-airflow-scheduler dts-airflow-triggerer; do
    case $'\n'"${services}"$'\n' in
      *$'\n'"${service}"$'\n'*) ;;
      *) continue ;;
    esac
    "$@" exec -T --user 50000:0 "${service}" python -B -c \
      'import os; assert os.geteuid() == 50000; import dts_runtime.dbt_task_factory' || {
      echo "[dts-runtime] Airflow runtime import failed: ${service}" >&2
      return 1
    }
  done
}

# Executes one-time idempotent ODS migration strictly in order with fail-fast (F3/S16/T03):
#   1) dts-platform: preview -> execute -> verify (creates modeling_ods_template & retires ODS model_spec)
#   2) dts-ingestion: preview -> execute -> verify (rewrites legacy modelTarget -> odsTemplateRef & backfills columns)
dts_run_ods_template_migration() {
  local services="$1" ready_timeout="${DTS_ODS_MIGRATION_READY_SECONDS:-180}"
  shift
  case $'\n'"${services}"$'\n' in
    *$'\n'dts-platform$'\n'*) ;;
    *) return 0 ;;
  esac
  case $'\n'"${services}"$'\n' in
    *$'\n'dts-ingestion$'\n'*) ;;
    *) return 0 ;;
  esac

  "$@" exec -T dts-platform sh -ceu '
    ready_timeout="$1"
    port="${SERVER_PORT:-8081}"
    token="${DTS_INBOUND_FROM_ADMIN:-}"
    if [ -z "${token}" ]; then
      echo "[dts-ods-migration] dts-platform missing DTS_INBOUND_FROM_ADMIN" >&2
      exit 1
    fi
    base="http://127.0.0.1:${port}/api/internal/modeling/ods-template-migrations"
    elapsed=0
    preview=""
    while :; do
      if preview="$(curl -fsS -H "X-DTS-Service: dts-admin" -H "X-DTS-Service-Token: ${token}" "${base}/preview" 2>/dev/null)"; then
        break
      fi
      if [ "${elapsed}" -ge "${ready_timeout}" ]; then
        echo "[dts-ods-migration] timed out waiting for dts-platform migration preview endpoint" >&2
        exit 1
      fi
      sleep 2
      elapsed=$((elapsed + 2))
    done
    printf "%s" "${preview}" | grep -Eq "\"canExecute\"[[:space:]]*:[[:space:]]*true" || {
      echo "[dts-ods-migration] dts-platform preview blocked: ${preview}" >&2
      exit 1
    }
    exec_resp="$(curl -fsS -X POST -H "X-DTS-Service: dts-admin" -H "X-DTS-Service-Token: ${token}" "${base}/execute")" || {
      echo "[dts-ods-migration] dts-platform execute request failed" >&2
      exit 1
    }
    printf "%s" "${exec_resp}" | grep -Eq "\"success\"[[:space:]]*:[[:space:]]*true" || {
      echo "[dts-ods-migration] dts-platform execute failed: ${exec_resp}" >&2
      exit 1
    }
    verify_resp="$(curl -fsS -H "X-DTS-Service: dts-admin" -H "X-DTS-Service-Token: ${token}" "${base}/verify")" || {
      echo "[dts-ods-migration] dts-platform verify request failed" >&2
      exit 1
    }
    printf "%s" "${verify_resp}" | grep -Eq "\"passed\"[[:space:]]*:[[:space:]]*true" || {
      echo "[dts-ods-migration] dts-platform verify failed: ${verify_resp}" >&2
      exit 1
    }
  ' sh "${ready_timeout}" || {
    echo "[dts-runtime] Platform ODS template migration failed; aborting before ingestion migration" >&2
    return 1
  }

  "$@" exec -T dts-ingestion sh -ceu '
    ready_timeout="$1"
    port="${SERVER_PORT:-8083}"
    token="${DTS_INGESTION_FROM_PLATFORM_TOKEN:-}"
    if [ -z "${token}" ]; then
      echo "[dts-ods-migration] dts-ingestion missing DTS_INGESTION_FROM_PLATFORM_TOKEN" >&2
      exit 1
    fi
    base="http://127.0.0.1:${port}/api/ingestion/internal/ods-migration"
    elapsed=0
    preview=""
    while :; do
      if preview="$(curl -fsS -X POST -H "X-DTS-Service: dts-platform" -H "X-DTS-Service-Token: ${token}" "${base}/preview" 2>/dev/null)"; then
        break
      fi
      if [ "${elapsed}" -ge "${ready_timeout}" ]; then
        echo "[dts-ods-migration] timed out waiting for dts-ingestion migration preview endpoint" >&2
        exit 1
      fi
      sleep 2
      elapsed=$((elapsed + 2))
    done
    printf "%s" "${preview}" | grep -Eq "\"canExecute\"[[:space:]]*:[[:space:]]*true" || {
      echo "[dts-ods-migration] dts-ingestion preview blocked: ${preview}" >&2
      exit 1
    }
    exec_resp="$(curl -fsS -X POST -H "X-DTS-Service: dts-platform" -H "X-DTS-Service-Token: ${token}" "${base}/execute?dryRun=false")" || {
      echo "[dts-ods-migration] dts-ingestion execute request failed" >&2
      exit 1
    }
    printf "%s" "${exec_resp}" | grep -Eq "\"dryRun\"[[:space:]]*:[[:space:]]*false" || {
      echo "[dts-ods-migration] dts-ingestion execute failed: ${exec_resp}" >&2
      exit 1
    }
    verify_resp="$(curl -fsS -X POST -H "X-DTS-Service: dts-platform" -H "X-DTS-Service-Token: ${token}" "${base}/verify")" || {
      echo "[dts-ods-migration] dts-ingestion verify request failed" >&2
      exit 1
    }
    printf "%s" "${verify_resp}" | grep -Eq "\"verified\"[[:space:]]*:[[:space:]]*true" || {
      echo "[dts-ods-migration] dts-ingestion verify failed: ${verify_resp}" >&2
      exit 1
    }
  ' sh "${ready_timeout}" || {
    echo "[dts-runtime] Ingestion ODS modelTarget migration failed" >&2
    return 1
  }
}
