#!/usr/bin/env bash
# S10DC-180: delivered images must build from checksum-pinned offline artifacts and
# must not download anything at runtime. Static checks plus a scratch-repository run
# of dts-build.sh with a fake docker; needs no Docker daemon and no network.
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

MANIFEST="${REPO_ROOT}/builds/offline-deps.manifest"
HELPER="${REPO_ROOT}/builds/offline-deps.sh"
[[ -f "${MANIFEST}" ]] || fail "missing builds/offline-deps.manifest"
[[ -x "${HELPER}" ]] || fail "builds/offline-deps.sh must exist and be executable"
bash -n "${HELPER}" || fail "offline-deps.sh has a syntax error"

manifest_field() { # image file-field-index
  awk -v image="$1" -v field="$2" '!/^[[:space:]]*(#|$)/ && $1 == image { print $field }' "${MANIFEST}"
}

# --- 1. Build-time: no Dockerfile downloads anything by itself ---------------------
mapfile -t dockerfiles < <(
  cd "${REPO_ROOT}" && find builds source -path '*/node_modules' -prune -o \
    -type f \( -name 'Dockerfile' -o -name 'Dockerfile.*' \) -print | sort
)
[[ "${#dockerfiles[@]}" -gt 5 ]] || fail "expected to find the delivered Dockerfiles"
for dockerfile in "${dockerfiles[@]}"; do
  # ADD fetches URLs (and re-fetches on every build): forbid remote or variable sources.
  if grep -nE '^[[:space:]]*ADD[[:space:]]' "${REPO_ROOT}/${dockerfile}" | grep -E '://|\$' >/dev/null; then
    grep -nE '^[[:space:]]*ADD[[:space:]]' "${REPO_ROOT}/${dockerfile}" >&2
    fail "${dockerfile}: ADD of a URL/variable source; stage the file via builds/offline-deps.manifest and COPY it"
  fi
  if grep -nE '^[[:space:]]*RUN.*(curl|wget)[[:space:]].*https?://' "${REPO_ROOT}/${dockerfile}" >/dev/null; then
    fail "${dockerfile}: RUN downloads with curl/wget; use builds/offline-deps.manifest"
  fi
done

# The Dockerfiles consume exactly the pinned files.
airflow_df="${REPO_ROOT}/source/dts-airflow-om/Dockerfile"
model_file="$(manifest_field dts-airflow-om 2)"
model_sha="$(manifest_field dts-airflow-om 3)"
[[ -n "${model_file}" && -n "${model_sha}" ]] || fail "manifest must pin the dts-airflow-om spaCy model"
grep -Fq "COPY --chown=airflow:0 offline-deps/${model_file} /tmp/${model_file}" "${airflow_df}" \
  || fail "dts-airflow-om must COPY offline-deps/${model_file}"
grep -Fq "${model_sha}  /tmp/${model_file}" "${airflow_df}" \
  || fail "dts-airflow-om must re-verify the model sha256 pinned in the manifest"

addax_df="${REPO_ROOT}/builds/dts-addax/Dockerfile"
addax_file="$(manifest_field dts-addax 2)"
addax_sha="$(manifest_field dts-addax 3)"
addax_version="$(sed -nE 's/^ARG ADDAX_VERSION=(.+)$/\1/p' "${addax_df}" | head -n1)"
[[ "${addax_file}" == "addax-${addax_version}.tar.gz" ]] \
  || fail "manifest Addax file ${addax_file} does not match Dockerfile ADDAX_VERSION ${addax_version}"
grep -Fq 'COPY offline-deps/addax-${ADDAX_VERSION}.tar.gz /tmp/addax.tar.gz' "${addax_df}" \
  || fail "dts-addax must COPY the staged release tarball"
grep -Fq "ARG ADDAX_SHA256=${addax_sha}" "${addax_df}" \
  || fail "dts-addax must re-verify the Addax sha256 pinned in the manifest"

# dts-build.sh stages exactly the images the manifest declares.
declared_images="$(awk '!/^[[:space:]]*(#|$)/ {print $1}' "${MANIFEST}" | sort -u | xargs)"
build_images="$(sed -nE 's/^OFFLINE_DEP_IMAGES=\((.*)\)$/\1/p' "${REPO_ROOT}/builds/dts-build.sh" | tr ' ' '\n' | sort -u | xargs)"
[[ "${declared_images}" == "${build_images}" ]] \
  || fail "OFFLINE_DEP_IMAGES (${build_images}) must match the manifest images (${declared_images})"
if grep -nE -- '--build-arg "?(AIRFLOW_MODEL_URL|ADDAX_RELEASE_URL)' "${REPO_ROOT}/builds/dts-build.sh" "${REPO_ROOT}/builds/airflow/build-image.sh"; then
  fail "artifact URLs must not reach docker build; offline-deps.sh fetches and verifies them on the host"
fi

# --- 2. Runtime: nothing installs or downloads at container start or in jobs ------
for compose in docker-compose.legacy.yml docker-compose-app.yml docker-compose.dev.yml; do
  if grep -nE 'PIP_ADDITIONAL_REQUIREMENTS|pip3? install|dbt deps|apk add|apt-get|git clone' "${REPO_ROOT}/${compose}"; then
    fail "${compose}: runtime package installation (sites are offline)"
  fi
  if grep -noE '(curl|wget)[^"]*https?://[^/ "]+' "${REPO_ROOT}/${compose}" \
    | grep -vE 'https?://(127\.0\.0\.1|localhost|dts-[a-z0-9-]+)' ; then
    fail "${compose}: curl/wget to a non-internal host"
  fi
done

runtime_scripts=()
while IFS= read -r script; do
  runtime_scripts+=("${script}")
done < <(
  cd "${REPO_ROOT}" && {
    ls builds/*/docker-entrypoint.sh builds/dts-dbt/entrypoint.sh builds/dts-dbt/verify-runtime.sh
    ls services/dts-dbt/*.sh services/dts-openmetadata/ingestion/*.sh
    ls services/dts-airflow/extra/dts_runtime/*.py services/dts-airflow/plugins/*.py
  } 2>/dev/null | sort
)
[[ "${#runtime_scripts[@]}" -gt 5 ]] || fail "expected to find the runtime entrypoints and scripts"
for script in "${runtime_scripts[@]}"; do
  if grep -nE '^[^#]*(pip3? install|dbt deps|npm (install|ci)|pnpm (install|add)|apt-get|apk add|git clone|spacy download)' "${REPO_ROOT}/${script}"; then
    fail "${script}: installs or downloads packages at runtime"
  fi
  if grep -noE '^[^#]*(curl|wget)[^|;]*https?://[^/ "]+' "${REPO_ROOT}/${script}" \
    | grep -vE 'https?://(127\.0\.0\.1|localhost|dts-[a-z0-9-]+|\$)'; then
    fail "${script}: curl/wget to a non-internal host"
  fi
done

# Generated Addax DAGs run the image shipped in the package; never force a registry pull.
dag_service="${REPO_ROOT}/source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AirflowDagService.java"
if grep -nE 'force_pull=True|PythonVirtualenvOperator|pip install' "${dag_service}"; then
  fail "AirflowDagService generates DAGs that pull or install at runtime"
fi

# dbt (dts-dbt image and dbt-core inside dts-airflow-om) must not phone home.
for dockerfile in builds/dts-dbt/Dockerfile source/dts-airflow-om/Dockerfile; do
  grep -Fq 'DBT_SEND_ANONYMOUS_USAGE_STATS=false' "${REPO_ROOT}/${dockerfile}" \
    || fail "${dockerfile}: must disable dbt anonymous usage tracking"
done

# --- 3. offline-deps.sh: fail closed, download only on explicit opt-in -------------
DEPS="${TMP_DIR}/deps"
SRC="${TMP_DIR}/src"
mkdir -p "${SRC}"
printf 'fake model wheel\n' > "${SRC}/model.whl"
printf 'fake addax release\n' > "${SRC}/addax-6.0.8.tar.gz"
sha_of() { sha256sum "$1" | awk '{print $1}'; }
size_of() { wc -c <"$1" | tr -d ' '; }
TEST_MANIFEST="${TMP_DIR}/offline-deps.manifest"
cat > "${TEST_MANIFEST}" <<EOF_MANIFEST
# test manifest
dts-airflow-om model.whl $(sha_of "${SRC}/model.whl") $(size_of "${SRC}/model.whl") http://127.0.0.1:9/unreachable/model.whl TEST_MODEL_URL
dts-addax addax-6.0.8.tar.gz $(sha_of "${SRC}/addax-6.0.8.tar.gz") $(size_of "${SRC}/addax-6.0.8.tar.gz") http://127.0.0.1:9/unreachable/addax.tgz TEST_ADDAX_URL
EOF_MANIFEST
helper() {
  env -u DTS_OFFLINE_DEPS_ALLOW_DOWNLOAD -u TEST_MODEL_URL -u TEST_ADDAX_URL \
    DTS_OFFLINE_DEPS_MANIFEST="${TEST_MANIFEST}" DTS_OFFLINE_DEPS_DIR="${DEPS}" "$@"
}

if helper bash "${HELPER}" verify >"${TMP_DIR}/verify.log" 2>&1; then
  fail "verify must fail when artifacts are missing"
fi
grep -q 'MISSING  dts-airflow-om model.whl' "${TMP_DIR}/verify.log" || fail "verify must name the missing artifact"
grep -q 'offline-deps.sh import' "${TMP_DIR}/verify.log" || fail "verify must explain how to prepare the directory"

if helper bash "${HELPER}" ensure dts-airflow-om >"${TMP_DIR}/ensure.log" 2>&1; then
  fail "ensure must not succeed (nor download) without an explicit opt-in"
fi
grep -q 'fetching' "${TMP_DIR}/ensure.log" && fail "ensure attempted a download without opt-in"

helper env DTS_OFFLINE_DEPS_ALLOW_DOWNLOAD=1 bash "${HELPER}" ensure dts-airflow-om >"${TMP_DIR}/ensure-allowed.log" 2>&1 \
  && fail "an unreachable default URL must fail even with opt-in"
helper env TEST_MODEL_URL="file://${SRC}/model.whl" bash "${HELPER}" ensure dts-airflow-om >/dev/null 2>&1 \
  || fail "an explicit per-artifact override must be accepted as opt-in"
[[ -f "${DEPS}/model.whl" ]] || fail "ensure with override must place the artifact"

printf 'tampered\n' > "${TMP_DIR}/bad.tar.gz"
if helper env TEST_ADDAX_URL="${TMP_DIR}/bad.tar.gz" bash "${HELPER}" fetch dts-addax >"${TMP_DIR}/bad.log" 2>&1; then
  fail "fetch must reject a source whose checksum does not match"
fi
[[ ! -e "${DEPS}/addax-6.0.8.tar.gz" ]] || fail "a rejected download must not become visible"
ls -A "${DEPS}" | grep -q partial && fail "a rejected download must not leave partial files"

helper bash "${HELPER}" import "${SRC}" >/dev/null 2>&1 || fail "import from a directory must succeed"
helper bash "${HELPER}" verify >/dev/null 2>&1 || fail "verify must pass after import"

staged="$(helper bash "${HELPER}" stage dts-addax "${TMP_DIR}/ctx/offline-deps" 2>/dev/null)"
[[ "${staged}" == "addax-6.0.8.tar.gz $(sha_of "${SRC}/addax-6.0.8.tar.gz")" ]] || fail "stage must report the staged file and sha256"
cmp -s "${SRC}/addax-6.0.8.tar.gz" "${TMP_DIR}/ctx/offline-deps/addax-6.0.8.tar.gz" || fail "stage must place the verified file"

printf 'x' >> "${DEPS}/model.whl"
if helper bash "${HELPER}" stage dts-airflow-om "${TMP_DIR}/ctx2/offline-deps" >"${TMP_DIR}/corrupt.log" 2>&1; then
  fail "stage must refuse a corrupt artifact"
fi
grep -q 'is corrupt' "${TMP_DIR}/corrupt.log" || fail "stage must report the corrupt artifact"
[[ ! -e "${TMP_DIR}/ctx2/offline-deps/model.whl" ]] || fail "a corrupt artifact must not stay in the build context"
cp "${SRC}/model.whl" "${DEPS}/model.whl"

# --- 4. dts-build.sh stages the artifacts and fails before building without them -------
TEST_REPO="${TMP_DIR}/repo"
FAKE_BIN="${TMP_DIR}/bin"
DOCKER_LOG="${TMP_DIR}/docker.log"
mkdir -p "${TEST_REPO}/builds/dts-addax" "${TEST_REPO}/source/dts-airflow-om" "${TEST_REPO}/bin/lib" \
  "${TEST_REPO}/services/dts-airflow/dags" "${TEST_REPO}/services/dts-airflow/runner" "${FAKE_BIN}"
cp "${REPO_ROOT}/builds/dts-build.sh" "${REPO_ROOT}/builds/offline-deps.sh" "${TEST_REPO}/builds/"
mkdir -p "${TEST_REPO}/builds/lib"
cp "${REPO_ROOT}/builds/lib/dts-model-checker.sh" "${TEST_REPO}/builds/lib/dts-model-checker.sh"
sed -e 's/TEST_MODEL_URL$/AIRFLOW_MODEL_URL/' -e 's/TEST_ADDAX_URL$/ADDAX_RELEASE_URL/' \
  "${TEST_MANIFEST}" > "${TEST_REPO}/builds/offline-deps.manifest"
cp "${REPO_ROOT}/bin/lib/dts-runtime-files.sh" "${TEST_REPO}/bin/lib/"
printf 'IMAGE_AIRFLOW=dts-airflow-om:test\nIMAGE_ADDAX=dts-addax:test\n' > "${TEST_REPO}/imgversion.conf"
printf 'FROM scratch\nCOPY offline-deps/model.whl /tmp/model.whl\n' > "${TEST_REPO}/source/dts-airflow-om/Dockerfile"
printf 'FROM scratch\nCOPY offline-deps/addax-6.0.8.tar.gz /tmp/addax.tar.gz\n' > "${TEST_REPO}/builds/dts-addax/Dockerfile"
: > "${TEST_REPO}/services/dts-airflow/dags/addax-env-runner.jar"
printf '#!/usr/bin/env bash\nexit 0\n' > "${TEST_REPO}/services/dts-airflow/runner/build-runner.sh"
chmod +x "${TEST_REPO}/builds/dts-build.sh" "${TEST_REPO}/services/dts-airflow/runner/build-runner.sh"

cat > "${FAKE_BIN}/docker" <<'EOF_DOCKER'
#!/usr/bin/env bash
set -euo pipefail
case "${1:-}" in
  build)
    if [[ "${2:-}" == "--help" ]]; then echo "--progress"; exit 0; fi
    context="${*: -1}"
    printf 'build:%s\n' "$*" >> "${FAKE_DOCKER_LOG}"
    for file in "${context}"/offline-deps/*; do
      [[ -f "${file}" ]] && printf 'staged:%s:%s\n' "${file##*/}" "$(sha256sum "${file}" | awk '{print $1}')" >> "${FAKE_DOCKER_LOG}"
    done
    printf 'context:%s\n' "${context}" >> "${FAKE_DOCKER_LOG}"
    ;;
  version) echo "1.41" ;;
esac
exit 0
EOF_DOCKER
cat > "${FAKE_BIN}/git" <<'EOF_GIT'
#!/usr/bin/env bash
[[ "$*" == *"rev-parse HEAD"* ]] && echo "388400785fa78e2c8e393bb0f724e3361e4a4122"
exit 0
EOF_GIT
printf '#!/usr/bin/env bash\necho "Mem: 65536 16384 32768 0 16384 32768"\n' > "${FAKE_BIN}/free"
printf '#!/usr/bin/env bash\necho "Filesystem 1G-blocks Used Available Use%% Mounted on"\necho "/dev/vda2 295 120 175 69%% /"\n' > "${FAKE_BIN}/df"
chmod +x "${FAKE_BIN}/docker" "${FAKE_BIN}/git" "${FAKE_BIN}/free" "${FAKE_BIN}/df"

run_build() {
  env -u DTS_OFFLINE_DEPS_ALLOW_DOWNLOAD -u AIRFLOW_MODEL_URL -u ADDAX_RELEASE_URL -u DTS_BUILD_EXPECTED_SHA \
    PATH="${FAKE_BIN}:${PATH}" FAKE_DOCKER_LOG="${DOCKER_LOG}" PREBUILD_JARS=0 \
    DTS_BUILD_TIMESTAMP=20261015120000 "$@"
}

# Missing artifacts: stop in pre-flight, before any docker build.
: > "${DOCKER_LOG}"
if run_build DTS_OFFLINE_DEPS_DIR="${TMP_DIR}/empty" "${TEST_REPO}/builds/dts-build.sh" \
  --image dts-airflow-om dts-addax --legacy --no-save >"${TMP_DIR}/build-missing.log" 2>&1; then
  fail "dts-build.sh must fail when offline artifacts are missing"
fi
grep -q 'offline build dependencies are not ready' "${TMP_DIR}/build-missing.log" \
  || { cat "${TMP_DIR}/build-missing.log" >&2; fail "dts-build.sh must explain the missing offline artifacts"; }
grep -q '^build:' "${DOCKER_LOG}" && fail "no image may be built when offline artifacts are missing"

# Present artifacts: staged into each build context, labelled and recorded.
: > "${DOCKER_LOG}"
run_build DTS_OFFLINE_DEPS_DIR="${DEPS}" "${TEST_REPO}/builds/dts-build.sh" \
  --image dts-airflow-om dts-addax --legacy --no-save >"${TMP_DIR}/build.log" 2>&1 \
  || { cat "${TMP_DIR}/build.log" >&2; fail "dts-build.sh with prepared offline artifacts"; }
grep -q "^staged:model.whl:$(sha_of "${SRC}/model.whl")$" "${DOCKER_LOG}" || fail "dts-airflow-om context must contain the verified model"
grep -q "^staged:addax-6.0.8.tar.gz:$(sha_of "${SRC}/addax-6.0.8.tar.gz")$" "${DOCKER_LOG}" || fail "dts-addax context must contain the verified release"
grep -q "com.yuzhi.dts.offline-deps=model.whl@sha256:$(sha_of "${SRC}/model.whl")" "${DOCKER_LOG}" || fail "image must carry an offline-deps label"
grep -q -- "--build-arg AIRFLOW_MODEL_URL\|--build-arg ADDAX_RELEASE_URL" "${DOCKER_LOG}" && fail "artifact URLs must not be build args"
airflow_context="$(grep '^context:' "${DOCKER_LOG}" | head -n1 | cut -d: -f2-)"
[[ "${airflow_context}" != "${TEST_REPO}" ]] || fail "dts-airflow-om must not send the whole repository as build context"
[[ ! -e "${airflow_context}" ]] || fail "the temporary dts-airflow-om build context must be removed"
[[ ! -e "${TEST_REPO}/builds/dts-addax/offline-deps" ]] || fail "staged artifacts must be removed from the dts-addax context"
manifest_file="${TEST_REPO}/builds/legacy-dist/build-manifest-20261015120000.conf"
grep -qx "OFFLINE_DEP=dts-airflow-om|model.whl|$(sha_of "${SRC}/model.whl")" "${manifest_file}" \
  || { cat "${manifest_file}" >&2; fail "build manifest must record the baked offline artifacts"; }
grep -qx "OFFLINE_DEP=dts-addax|addax-6.0.8.tar.gz|$(sha_of "${SRC}/addax-6.0.8.tar.gz")" "${manifest_file}" \
  || fail "build manifest must record the Addax release"

# Explicit override (the old AIRFLOW_MODEL_URL interface) is fetched on the host and verified.
: > "${DOCKER_LOG}"
run_build DTS_OFFLINE_DEPS_DIR="${TMP_DIR}/override-deps" AIRFLOW_MODEL_URL="file://${SRC}/model.whl" \
  "${TEST_REPO}/builds/dts-build.sh" --image dts-airflow-om --legacy --no-save >"${TMP_DIR}/build-override.log" 2>&1 \
  || { cat "${TMP_DIR}/build-override.log" >&2; fail "AIRFLOW_MODEL_URL override must keep working"; }
[[ -f "${TMP_DIR}/override-deps/model.whl" ]] || fail "override must populate the offline-deps directory"
grep -q "^staged:model.whl:" "${DOCKER_LOG}" || fail "override build must stage the model"

echo "PASS: offline build dependencies and runtime zero-network contract"
