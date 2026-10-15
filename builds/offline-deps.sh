#!/usr/bin/env bash
# Prepare, verify and stage the offline build dependencies listed in
# builds/offline-deps.manifest (S10DC-180).
#
# Image builds never download third-party artifacts by themselves: dts-build.sh
# calls `stage`, which copies the checksum-verified files from the offline-deps
# directory into the image's build context. Only `fetch`, an explicit
# DTS_OFFLINE_DEPS_ALLOW_DOWNLOAD=1, or an explicit per-artifact override URL
# (e.g. AIRFLOW_MODEL_URL) touches the network.
#
# Usage:
#   offline-deps.sh list
#   offline-deps.sh verify [IMAGE...]        check the directory; no network
#   offline-deps.sh fetch  [IMAGE...]        download missing files (network, explicit)
#   offline-deps.sh import PATH...           copy matching files from a dir/USB, verified
#   offline-deps.sh ensure [IMAGE...]        verify; download only when explicitly allowed
#   offline-deps.sh stage  IMAGE DEST_DIR    ensure + place verified copies into DEST_DIR
#
# Environment:
#   DTS_OFFLINE_DEPS_DIR             directory holding the files
#                                    (default: <repo>/builds/offline/deps, git/docker-ignored)
#   DTS_OFFLINE_DEPS_MANIFEST        manifest path (default: builds/offline-deps.manifest)
#   DTS_OFFLINE_DEPS_ALLOW_DOWNLOAD  1 = ensure/stage may download missing files (default 0)
#   <override_env> from the manifest (AIRFLOW_MODEL_URL, ADDAX_RELEASE_URL, ...)
#                                    explicit source for that one artifact: http(s) URL,
#                                    file:// URL or local path; still sha256-verified.
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
MANIFEST="${DTS_OFFLINE_DEPS_MANIFEST:-${SCRIPT_DIR}/offline-deps.manifest}"
DEPS_DIR="${DTS_OFFLINE_DEPS_DIR:-${REPO_ROOT}/builds/offline/deps}"
ALLOW_DOWNLOAD="${DTS_OFFLINE_DEPS_ALLOW_DOWNLOAD:-0}"

log() { echo "[offline-deps] $*" >&2; }
die() { echo "[offline-deps] ERROR: $*" >&2; exit 1; }

ENTRY_IMAGE=()
ENTRY_FILE=()
ENTRY_SHA=()
ENTRY_SIZE=()
ENTRY_URL=()
ENTRY_OVERRIDE=()

load_manifest() {
  [[ -f "${MANIFEST}" ]] || die "manifest not found: ${MANIFEST}"
  local line image file sha size url override extra lineno=0
  while IFS= read -r line || [[ -n "${line}" ]]; do
    lineno=$((lineno + 1))
    line="${line%%#*}"
    [[ -n "${line//[[:space:]]/}" ]] || continue
    image="" file="" sha="" size="" url="" override="" extra=""
    read -r image file sha size url override extra <<<"${line}"
    if [[ -z "${url}" || -n "${extra}" ]]; then
      die "${MANIFEST}:${lineno}: expected 'image file sha256 size url [override_env]'"
    fi
    [[ "${sha}" =~ ^[0-9a-f]{64}$ ]] || die "${MANIFEST}:${lineno}: sha256 must be 64 lowercase hex characters"
    [[ "${size}" =~ ^[0-9]+$ ]] || die "${MANIFEST}:${lineno}: size must be a byte count"
    [[ "${file}" != */* && "${file}" != .* ]] || die "${MANIFEST}:${lineno}: file must be a plain file name"
    if [[ -n "${override}" && ! "${override}" =~ ^[A-Z_][A-Z0-9_]*$ ]]; then
      die "${MANIFEST}:${lineno}: override_env must be an environment variable name"
    fi
    ENTRY_IMAGE+=("${image}")
    ENTRY_FILE+=("${file}")
    ENTRY_SHA+=("${sha}")
    ENTRY_SIZE+=("${size}")
    ENTRY_URL+=("${url}")
    ENTRY_OVERRIDE+=("${override}")
  done <"${MANIFEST}"
}

# Indexes of the entries for the given images (all entries when none given).
select_entries() {
  local i image found
  for i in "${!ENTRY_FILE[@]}"; do
    if [[ $# -eq 0 ]]; then
      echo "${i}"
      continue
    fi
    for image in "$@"; do
      [[ "${ENTRY_IMAGE[$i]}" == "${image}" ]] && echo "${i}"
    done
  done
  for image in "$@"; do
    found=""
    for i in "${!ENTRY_IMAGE[@]}"; do
      [[ "${ENTRY_IMAGE[$i]}" == "${image}" ]] && found=1
    done
    # An image without offline dependencies is valid; only report it.
    [[ -n "${found}" ]] || log "${image}: no offline build dependencies declared"
  done
}

file_size() {
  stat -c '%s' -- "$1" 2>/dev/null || wc -c <"$1" | tr -d ' '
}

file_sha256() {
  sha256sum -- "$1" | awk '{print $1}'
}

# Prints OK, MISSING, or "MISMATCH <reason>" for one file against entry $2.
check_file() {
  local path="$1" i="$2" actual
  if [[ ! -f "${path}" ]]; then
    echo "MISSING"
    return 0
  fi
  actual="$(file_size "${path}")"
  if [[ "${actual}" != "${ENTRY_SIZE[$i]}" ]]; then
    echo "MISMATCH size ${actual}, expected ${ENTRY_SIZE[$i]}"
    return 0
  fi
  actual="$(file_sha256 "${path}")"
  if [[ "${actual}" != "${ENTRY_SHA[$i]}" ]]; then
    echo "MISMATCH sha256 ${actual}, expected ${ENTRY_SHA[$i]}"
    return 0
  fi
  echo "OK"
}

remediation() {
  local i="$1"
  log "       expected: ${DEPS_DIR}/${ENTRY_FILE[$i]}"
  log "                 sha256 ${ENTRY_SHA[$i]}, ${ENTRY_SIZE[$i]} bytes"
  log "       prepare:  builds/offline-deps.sh import <file-or-directory>   (copied in, e.g. from USB)"
  log "             or: builds/offline-deps.sh fetch ${ENTRY_IMAGE[$i]}   (downloads ${ENTRY_URL[$i]})"
  if [[ -n "${ENTRY_OVERRIDE[$i]}" ]]; then
    log "             or: ${ENTRY_OVERRIDE[$i]}=<internal URL|file://|path> builds/offline-deps.sh fetch ${ENTRY_IMAGE[$i]}"
  fi
  log "       Image builds never download it unless DTS_OFFLINE_DEPS_ALLOW_DOWNLOAD=1${ENTRY_OVERRIDE[$i]:+ or ${ENTRY_OVERRIDE[$i]} is set}."
  log "       See docs/release/v2.2.3/offline-build-dependencies.md"
}

download_to() {
  local source="$1" destination="$2"
  case "${source}" in
    file://*)
      cp -- "${source#file://}" "${destination}"
      ;;
    http://*|https://*)
      if command -v curl >/dev/null 2>&1; then
        curl -fSL --retry 3 --connect-timeout 30 -o "${destination}" "${source}"
      elif command -v wget >/dev/null 2>&1; then
        wget -O "${destination}" "${source}"
      else
        die "neither curl nor wget is available to download ${source}"
      fi
      ;;
    *)
      [[ -f "${source}" ]] || die "source is neither a URL nor an existing file: ${source}"
      cp -- "${source}" "${destination}"
      ;;
  esac
}

# Places entry $1 into DEPS_DIR from $2 (URL or path), verifying before it
# becomes visible under its final name.
install_entry() {
  local i="$1" source="$2" partial status
  mkdir -p -- "${DEPS_DIR}"
  partial="${DEPS_DIR}/.${ENTRY_FILE[$i]}.partial.$$"
  rm -f -- "${partial}"
  log "fetching ${ENTRY_FILE[$i]} from ${source}"
  if ! download_to "${source}" "${partial}"; then
    rm -f -- "${partial}"
    die "failed to obtain ${ENTRY_FILE[$i]} from ${source}"
  fi
  status="$(check_file "${partial}" "${i}")"
  if [[ "${status}" != "OK" ]]; then
    rm -f -- "${partial}"
    die "${ENTRY_FILE[$i]} from ${source} rejected: ${status}"
  fi
  chmod 0644 -- "${partial}"
  mv -f -- "${partial}" "${DEPS_DIR}/${ENTRY_FILE[$i]}"
  log "OK ${ENTRY_FILE[$i]} sha256 ${ENTRY_SHA[$i]}"
}

entry_source() {
  local i="$1" override="${ENTRY_OVERRIDE[$1]}"
  if [[ -n "${override}" && -n "${!override:-}" ]]; then
    echo "${!override}"
  else
    echo "${ENTRY_URL[$i]}"
  fi
}

download_allowed() {
  local i="$1" override="${ENTRY_OVERRIDE[$1]}"
  [[ "${ALLOW_DOWNLOAD}" == "1" || "${ALLOW_DOWNLOAD}" == "true" ]] && return 0
  [[ -n "${override}" && -n "${!override:-}" ]]
}

cmd_list() {
  local i
  printf '%-16s %-40s %-64s %10s\n' IMAGE FILE SHA256 BYTES
  for i in "${!ENTRY_FILE[@]}"; do
    printf '%-16s %-40s %-64s %10s\n' "${ENTRY_IMAGE[$i]}" "${ENTRY_FILE[$i]}" "${ENTRY_SHA[$i]}" "${ENTRY_SIZE[$i]}"
  done
  echo "directory: ${DEPS_DIR}"
}

cmd_verify() {
  local i status
  local -a indexes failed=()
  mapfile -t indexes < <(select_entries "$@")
  for i in ${indexes[@]+"${indexes[@]}"}; do
    status="$(check_file "${DEPS_DIR}/${ENTRY_FILE[$i]}" "${i}")"
    log "$(printf '%-8s' "${status%% *}") ${ENTRY_IMAGE[$i]} ${ENTRY_FILE[$i]}"
    if [[ "${status}" != "OK" ]]; then
      [[ "${status}" == "MISSING" ]] || log "         ${status#MISMATCH }"
      failed+=("${i}")
    fi
  done
  if [[ "${#failed[@]}" -gt 0 ]]; then
    log "ERROR: offline build dependencies in ${DEPS_DIR} are incomplete or corrupt."
    for i in "${failed[@]}"; do
      remediation "${i}"
    done
    return 1
  fi
}

cmd_fetch() {
  local i status
  local -a indexes
  mapfile -t indexes < <(select_entries "$@")
  for i in ${indexes[@]+"${indexes[@]}"}; do
    status="$(check_file "${DEPS_DIR}/${ENTRY_FILE[$i]}" "${i}")"
    if [[ "${status}" == "OK" ]]; then
      log "OK ${ENTRY_FILE[$i]} already present"
      continue
    fi
    [[ "${status}" == "MISSING" ]] || log "replacing ${ENTRY_FILE[$i]} (${status})"
    install_entry "${i}" "$(entry_source "${i}")"
  done
}

cmd_import() {
  [[ $# -gt 0 ]] || die "import needs at least one file or directory"
  local path candidate i imported=0
  for path in "$@"; do
    [[ -e "${path}" ]] || die "no such file or directory: ${path}"
    for i in "${!ENTRY_FILE[@]}"; do
      if [[ -d "${path}" ]]; then
        candidate="${path}/${ENTRY_FILE[$i]}"
      elif [[ "$(basename -- "${path}")" == "${ENTRY_FILE[$i]}" ]]; then
        candidate="${path}"
      else
        continue
      fi
      [[ -f "${candidate}" ]] || continue
      install_entry "${i}" "$(cd -- "$(dirname -- "${candidate}")" && pwd)/$(basename -- "${candidate}")"
      imported=$((imported + 1))
    done
  done
  [[ "${imported}" -gt 0 ]] || die "no file named in ${MANIFEST} was found in: $*"
}

ensure_entry() {
  local i="$1" status
  status="$(check_file "${DEPS_DIR}/${ENTRY_FILE[$i]}" "${i}")"
  [[ "${status}" == "OK" ]] && return 0
  if download_allowed "${i}"; then
    install_entry "${i}" "$(entry_source "${i}")"
    return 0
  fi
  log "ERROR: offline build dependency of ${ENTRY_IMAGE[$i]} is ${status}: ${ENTRY_FILE[$i]}"
  remediation "${i}"
  return 1
}

cmd_ensure() {
  local i failed=0
  local -a indexes
  mapfile -t indexes < <(select_entries "$@")
  for i in ${indexes[@]+"${indexes[@]}"}; do
    ensure_entry "${i}" || failed=1
  done
  return "${failed}"
}

# Hard-links (or copies) the verified files of one image into DEST_DIR and
# prints "<file> <sha256>" per staged file on stdout.
cmd_stage() {
  [[ $# -eq 2 ]] || die "usage: stage IMAGE DEST_DIR"
  local image="$1" dest="$2" i source target status
  local -a indexes
  mapfile -t indexes < <(select_entries "${image}")
  mkdir -p -- "${dest}"
  for i in ${indexes[@]+"${indexes[@]}"}; do
    source="${DEPS_DIR}/${ENTRY_FILE[$i]}"
    if [[ ! -f "${source}" ]]; then
      ensure_entry "${i}" || exit 1
    fi
    target="${dest}/${ENTRY_FILE[$i]}"
    rm -f -- "${target}"
    ln -- "${source}" "${target}" 2>/dev/null || cp -- "${source}" "${target}"
    chmod 0644 -- "${target}" 2>/dev/null || true
    # Verify what the image build will actually read.
    status="$(check_file "${target}" "${i}")"
    if [[ "${status}" != "OK" ]]; then
      rm -f -- "${target}"
      log "ERROR: ${source} is corrupt (${status})."
      log "       Remove it and prepare it again:"
      remediation "${i}"
      exit 1
    fi
    log "staged ${ENTRY_FILE[$i]} (sha256 ${ENTRY_SHA[$i]}) for ${image}"
    echo "${ENTRY_FILE[$i]} ${ENTRY_SHA[$i]}"
  done
}

main() {
  local command="${1:-}"
  [[ $# -gt 0 ]] && shift
  load_manifest
  case "${command}" in
    list) cmd_list ;;
    verify) cmd_verify "$@" ;;
    fetch) cmd_fetch "$@" ;;
    import) cmd_import "$@" ;;
    ensure) cmd_ensure "$@" ;;
    stage) cmd_stage "$@" ;;
    -h|--help|help|"")
      sed -n '2,26p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
      [[ -n "${command}" ]] || exit 1
      ;;
    *) die "unknown command: ${command} (list|verify|fetch|import|ensure|stage)" ;;
  esac
}

main "$@"
