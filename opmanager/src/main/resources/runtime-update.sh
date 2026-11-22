#!/usr/bin/env bash
set -euo pipefail
umask 0077

source_root="$1"
target_root="$2"
misc_root="$3"
images_root="$4"
backup_root="$5"
source "${source_root}/bin/lib/dts-runtime-files.sh"

# Verify the formal package before changing the deployment or its image versions.
dts_package_requires_files "${misc_root}" || { echo 'A checksummed release package is required' >&2; exit 1; }
dts_verify_package_files "${source_root}" "${misc_root}"
dts_verify_image_files "${images_root}" "${misc_root}"
dts_preflight_runtime_paths "${source_root}" "${target_root}"
dts_no_symlink_path "${target_root}" .env
[[ -f "${target_root}/.env" && -f "${source_root}/imgversion.conf" ]]
[[ ! -e "${target_root}/.upgrade-lock" && ! -e "${target_root}/.upgrade-lite-lock" ]]
for rel in services/dts-airflow/extra services/dts-airflow/plugins services/dts-platform/drivers services/dts-dbt/target; do
  dts_no_symlink_path "${target_root}" "${rel}"
  if [[ -d "${target_root}/${rel}" ]]; then
    [[ -z "$(find "${target_root}/${rel}" -type l -print -quit)" ]]
  fi
done
dts_no_symlink_path "${target_root}" services/dts-dbt

declare -A versions=()
archives="$(dts_image_archives "${misc_root}/checksums.txt")"
while IFS= read -r line || [[ -n "${line}" ]]; do
  if [[ "${line}" =~ ^(IMAGE_[A-Z0-9_]+)=([a-zA-Z0-9][a-zA-Z0-9._/:+-]*)$ ]]; then
    key="${BASH_REMATCH[1]}"; value="${BASH_REMATCH[2]}"
    archive="${value//\//_}"; archive="${archive//:/_}.tar"
    if grep -Fqx -- "${archive}" <<< "${archives}"; then versions["${key}"]="${value}"; fi
  fi
done < "${source_root}/imgversion.conf"
[[ "${#versions[@]}" -gt 0 ]]

mkdir "${target_root}/.opmanager-runtime-lock"
env_tmp=''
trap '[[ -z "${env_tmp}" ]] || rm -f -- "${env_tmp}"; rmdir "${target_root}/.opmanager-runtime-lock"' EXIT
mkdir -p "${backup_root}/files"
: > "${backup_root}/backed-up-files.txt"
: > "${backup_root}/added-files.txt"
while IFS= read -r -d '' file; do
  rel="${file#${source_root}/}"
  dts_managed_runtime_file "${rel}" || continue
  if [[ -e "${target_root}/${rel}" ]]; then
    mkdir -p "${backup_root}/files/$(dirname -- "${rel}")"
    cp -a -- "${target_root}/${rel}" "${backup_root}/files/${rel}"
    printf '%s\n' "${rel}" >> "${backup_root}/backed-up-files.txt"
  else
    printf '%s\n' "${rel}" >> "${backup_root}/added-files.txt"
  fi
  mkdir -p "$(dirname -- "${target_root}/${rel}")"
  cp --preserve=mode -- "${file}" "${target_root}/${rel}"
done < <(find "${source_root}" -type f -print0)
# dbt loads every macro under macros/; an old copy beside macros/dts_platform would be a duplicate.
while IFS= read -r -d '' rel; do
  dts_no_symlink_path "${target_root}" "${rel}"
  mkdir -p "${backup_root}/files/$(dirname -- "${rel}")"
  cp -a -- "${target_root}/${rel}" "${backup_root}/files/${rel}"
  printf '%s\n' "${rel}" >> "${backup_root}/backed-up-files.txt"
  rm -f -- "${target_root}/${rel}"
done < <(dts_retired_platform_macros "${source_root}" "${target_root}")
dts_prepare_runtime_permissions "${target_root}"

cp -a -- "${target_root}/.env" "${backup_root}/files/.env"
printf '.env\n' >> "${backup_root}/backed-up-files.txt"
env_tmp="$(mktemp "${target_root}/.env.opmanager-XXXXXX")"
declare -A refreshed=()
while IFS= read -r line || [[ -n "${line}" ]]; do
  if [[ "${line}" =~ ^(IMAGE_[A-Z0-9_]+)= && -n "${versions[${BASH_REMATCH[1]}]:-}" ]]; then
    key="${BASH_REMATCH[1]}"
    printf '%s=%s\n' "${key}" "${versions[${key}]}" >> "${env_tmp}"
    refreshed["${key}"]=1
  else
    printf '%s\n' "${line}" >> "${env_tmp}"
  fi
done < "${target_root}/.env"
for key in "${!versions[@]}"; do
  [[ -n "${refreshed[${key}]:-}" ]] || printf '%s=%s\n' "${key}" "${versions[${key}]}" >> "${env_tmp}"
done
chmod --reference="${target_root}/.env" "${env_tmp}"
chown --reference="${target_root}/.env" "${env_tmp}"
mv -- "${env_tmp}" "${target_root}/.env"
env_tmp=''
printf 'Runtime files prepared; delivered image versions: %s; backup: %s\n' "${#versions[@]}" "${backup_root}"
