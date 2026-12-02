#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT
# Packaging must stage next to its output, never in the system temp directory.
export TMPDIR="${TMP_DIR}/system-tmp"
mkdir -p "${TMPDIR}"

TEST_REPO="${TMP_DIR}/repo"
FAKE_BIN="${TMP_DIR}/bin"
PACKAGE_PATH="${TMP_DIR}/dts-deploy.tar.gz"
OPMANAGER_OUTPUT="${TMP_DIR}/opmanager-package"
OPMANAGER_ARCHIVE="${OPMANAGER_OUTPUT}/dts-opmanager-upgrade-20260521.tar.gz"
OPMANAGER_DEFAULT_ARCHIVE=""
mkdir -p \
  "${TEST_REPO}/builds" \
  "${TEST_REPO}/builds/dist" \
  "${TEST_REPO}/builds/legacy-dist" \
  "${TEST_REPO}/bin/lib" \
  "${TEST_REPO}/services/dts-dbt/models" \
  "${TEST_REPO}/services/dts-dbt/dbt_model/models/stg" \
  "${TEST_REPO}/services/dts-dbt/macros" \
  "${TEST_REPO}/services/dts-dbt/profiles" \
  "${TEST_REPO}/services/dts-airflow/config" \
  "${TEST_REPO}/builds/airflow" \
  "${TEST_REPO}/config" \
  "${TEST_REPO}/docs/release/v2.2.3" \
  "${TEST_REPO}/tools" \
  "${FAKE_BIN}"

mkdir -p "${TEST_REPO}/tools/yonbip-opm"
cp "${REPO_ROOT}/tools/yonbip-opm/OpmCredential.java" "${TEST_REPO}/tools/yonbip-opm/"
cp "${REPO_ROOT}/tools/yonbip-opm/opm-connection-config-guide.html" "${TEST_REPO}/tools/yonbip-opm/"
cp "${REPO_ROOT}/tools/yonbip-opm/README.md" "${TEST_REPO}/tools/yonbip-opm/"
cp "${REPO_ROOT}/builds/dts-build.sh" "${TEST_REPO}/builds/dts-build.sh"
mkdir -p "${TEST_REPO}/builds/lib"
cp "${REPO_ROOT}/builds/lib/dts-model-checker.sh" "${TEST_REPO}/builds/lib/dts-model-checker.sh"
cp "${REPO_ROOT}/builds/write-release-metadata.py" "${TEST_REPO}/builds/write-release-metadata.py"
mkdir -p "${TEST_REPO}/services/dts-airflow/dags"
printf '%s\n' '# site-generated DAG must not ship' > \
  "${TEST_REPO}/services/dts-airflow/dags/dts_release_build_postgres_primary.py"
cp "${REPO_ROOT}/services/dts-dbt/run-model-build.sh" "${TEST_REPO}/services/dts-dbt/"
cp "${REPO_ROOT}/services/dts-dbt/run-with-plan.py" "${TEST_REPO}/services/dts-dbt/"
cp -R "${REPO_ROOT}/services/dts-dbt/macros/dts_platform" "${TEST_REPO}/services/dts-dbt/macros/"
mkdir -p "${TEST_REPO}/services/dts-airflow/extra/dts_runtime"
cp "${REPO_ROOT}/services/dts-airflow/extra/dts_runtime/dbt_task_factory.py" \
  "${TEST_REPO}/services/dts-airflow/extra/dts_runtime/dbt_task_factory.py"
cp "${REPO_ROOT}/bin/lib/dts-runtime-files.sh" "${TEST_REPO}/bin/lib/dts-runtime-files.sh"
# init.sh provisions Keycloak from these (S10DC-166); the package must carry both.
cp "${REPO_ROOT}/bin/lib/dts-keycloak-realm.sh" "${TEST_REPO}/bin/lib/dts-keycloak-realm.sh"
mkdir -p "${TEST_REPO}/services/dts-keycloak"
cp "${REPO_ROOT}/services/dts-keycloak/realm-dts.json" "${TEST_REPO}/services/dts-keycloak/realm-dts.json"
chmod +x "${TEST_REPO}/builds/dts-build.sh"
# A root checkout with umask 077 must still produce imports readable by Airflow UID 50000.
chmod 700 "${TEST_REPO}/services/dts-airflow/extra" "${TEST_REPO}/services/dts-airflow/extra/dts_runtime"
chmod 600 "${TEST_REPO}/services/dts-airflow/extra/dts_runtime/dbt_task_factory.py"
chmod 700 "${TEST_REPO}/services/dts-dbt/profiles"
# Files checked out under umask 077: the package must still be readable by container users.
mkdir -p "${TEST_REPO}/services/dts-openmetadata/ingestion" "${TEST_REPO}/services/certs"
printf 'source: dbt\n' > "${TEST_REPO}/services/dts-openmetadata/ingestion/dbt.yml"
printf '#!/bin/sh\n' > "${TEST_REPO}/services/dts-openmetadata/ingestion/run-dbt-ingestion.sh"
chmod 700 "${TEST_REPO}/services/dts-openmetadata" "${TEST_REPO}/services/dts-openmetadata/ingestion"
chmod 600 "${TEST_REPO}/services/dts-openmetadata/ingestion/dbt.yml"
chmod 700 "${TEST_REPO}/services/dts-openmetadata/ingestion/run-dbt-ingestion.sh"
printf 'example: true\n' > "${TEST_REPO}/services/dts-dbt/profiles/profiles.example.yml"
printf 'private\n' > "${TEST_REPO}/services/certs/site.key"
# The vendored dbt packages and their lock ship exactly as committed.
cp "${REPO_ROOT}/services/dts-dbt/packages.yml" "${REPO_ROOT}/services/dts-dbt/dbt_packages.sha256" \
  "${TEST_REPO}/services/dts-dbt/"
cp -R "${REPO_ROOT}/services/dts-dbt/dbt_packages" "${TEST_REPO}/services/dts-dbt/dbt_packages"

printf 'old flat copy\n' > "${TEST_REPO}/services/dts-dbt/macros/parse_date_safe.sql"
printf 'business macro\n' > "${TEST_REPO}/services/dts-dbt/macros/site_private.sql"
printf 'private profile\n' > "${TEST_REPO}/services/dts-dbt/profiles/site-custom.yml"

cat > "${TEST_REPO}/init.sh" <<'EOF_FILE'
#!/usr/bin/env bash
EOF_FILE
chmod +x "${TEST_REPO}/init.sh"

cat > "${TEST_REPO}/start.sh" <<'EOF_FILE'
#!/usr/bin/env bash
EOF_FILE
chmod +x "${TEST_REPO}/start.sh"

cat > "${TEST_REPO}/stop.sh" <<'EOF_FILE'
#!/usr/bin/env bash
EOF_FILE
chmod +x "${TEST_REPO}/stop.sh"

cat > "${TEST_REPO}/encry.sh" <<'EOF_FILE'
#!/usr/bin/env bash
EOF_FILE
chmod +x "${TEST_REPO}/encry.sh"

cat > "${TEST_REPO}/docker-compose-app.yml" <<'EOF_FILE'
services: {}
EOF_FILE

cat > "${TEST_REPO}/docker-compose.dev.yml" <<'EOF_FILE'
services: {}
EOF_FILE

cat > "${TEST_REPO}/docker-compose.legacy.yml" <<'EOF_FILE'
services: {}
EOF_FILE

cat > "${TEST_REPO}/imgversion.conf" <<'EOF_FILE'
DTS_PRODUCT_VERSION=2.2.3
IMAGE_DTS_ADMIN=dts-admin:2.2.3-local
IMAGE_DTS_PLATFORM=dts-platform:2.2.3-local
EOF_FILE

cat > "${TEST_REPO}/imgversion.dts-source.conf" <<'EOF_FILE'
IMAGE_DTS_PLATFORM=dts-platform:test
EOF_FILE

cat > "${TEST_REPO}/.dockerignore" <<'EOF_FILE'
target
EOF_FILE

cat > "${TEST_REPO}/builds/dist/dts-admin_test.tar" <<'EOF_FILE'
normal image
EOF_FILE

cat > "${TEST_REPO}/builds/legacy-dist/dts-platform_test.tar" <<'EOF_FILE'
legacy image
EOF_FILE

cat > "${TEST_REPO}/services/dts-dbt/dbt_project.yml" <<'EOF_FILE'
name: dts
version: 1.0.0
model-paths: ["models", "dbt_model/models"]
EOF_FILE

cat > "${TEST_REPO}/services/dts-dbt/dbt_model/models/stg/reference_project.sql" <<'EOF_FILE'
select 1 as project_id
EOF_FILE

cat > "${TEST_REPO}/services/dts-dbt/profiles/profiles.yml" <<'EOF_FILE'
dts:
  target: dev
  outputs:
    dev:
      type: postgres
      password: local-secret-must-not-be-packaged
EOF_FILE

cat > "${TEST_REPO}/services/dts-dbt/profiles/.user.yml" <<'EOF_FILE'
password: local-user-secret-must-not-be-packaged
EOF_FILE

cat > "${TEST_REPO}/bin/test-helper.sh" <<'EOF_FILE'
#!/usr/bin/env bash
echo helper
EOF_FILE
chmod +x "${TEST_REPO}/bin/test-helper.sh"

cat > "${TEST_REPO}/bin/lib/shared.sh" <<'EOF_FILE'
#!/usr/bin/env bash
echo shared
EOF_FILE
chmod +x "${TEST_REPO}/bin/lib/shared.sh"

cat > "${TEST_REPO}/bin/dts-upgrade" <<'EOF_FILE'
#!/usr/bin/env bash
echo upgrade
EOF_FILE
chmod +x "${TEST_REPO}/bin/dts-upgrade"

cat > "${TEST_REPO}/bin/dts-upgrade-lite" <<'EOF_FILE'
#!/usr/bin/env bash
echo upgrade-lite
EOF_FILE
chmod +x "${TEST_REPO}/bin/dts-upgrade-lite"

cat > "${TEST_REPO}/bin/dts-upgrade-rollback" <<'EOF_FILE'
#!/usr/bin/env bash
echo rollback
EOF_FILE
chmod +x "${TEST_REPO}/bin/dts-upgrade-rollback"

cat > "${TEST_REPO}/bin/lib/dts-upgrade-common.sh" <<'EOF_FILE'
#!/usr/bin/env bash
echo common
EOF_FILE
chmod +x "${TEST_REPO}/bin/lib/dts-upgrade-common.sh"

cat > "${TEST_REPO}/docs/release/v2.2.3/upgrade-lite-operations-kylin-kunpeng.md" <<'EOF_FILE'
# ops
EOF_FILE

cat > "${TEST_REPO}/docs/release/v2.2.3/offline-upgrade-checklist-kylin-kunpeng.md" <<'EOF_FILE'
# checklist
EOF_FILE

cat > "${TEST_REPO}/docs/release/v2.2.3/offline-upgrade-guide-kylin-kunpeng.md" <<'EOF_FILE'
# guide
EOF_FILE

REAL_DOCKER="$(command -v docker 2>/dev/null || true)"
cat > "${FAKE_BIN}/docker" <<EOF_DOCKER
#!/usr/bin/env bash
case "\${1:-}" in
  build)
    if [[ "\${2:-}" == "--help" ]]; then
      echo "--progress"
    fi
    exit 0
    ;;
  version)
    echo "1.41"
    exit 0
    ;;
  run)
    if [[ -n "${REAL_DOCKER}" && "\$*" == *"OpmCredential.java"* ]]; then
      exec "${REAL_DOCKER}" "\$@"
    fi
    exit 0
    ;;
  image|builder)
    exit 0
    ;;
  *)
    exit 0
    ;;
esac
EOF_DOCKER
chmod +x "${FAKE_BIN}/docker"

cat > "${FAKE_BIN}/free" <<'EOF_FREE'
#!/usr/bin/env bash
cat <<'EOF_MEM'
              total        used        free      shared  buff/cache   available
Mem:          65536       16384       32768           0       16384       32768
Swap:             0           0           0
EOF_MEM
EOF_FREE
chmod +x "${FAKE_BIN}/free"

cat > "${FAKE_BIN}/df" <<'EOF_DF'
#!/usr/bin/env bash
cat <<'EOF_DISK'
Filesystem     1G-blocks  Used Available Use% Mounted on
/dev/vda2            295   200        95  68% /
EOF_DISK
EOF_DF
chmod +x "${FAKE_BIN}/df"

git -C "${TEST_REPO}" init -q
git -C "${TEST_REPO}" add .
git -C "${TEST_REPO}" -c core.hooksPath=/dev/null -c user.name=Fixture -c user.email=fixture@example.invalid commit -qm fixture

# Metadata must inspect actual Docker-save manifests, not placeholder text files.
python3 - "${TEST_REPO}" <<'PY'
import io, json, platform, subprocess, sys, tarfile
from pathlib import Path
architecture = 'arm64' if platform.machine() in ('aarch64', 'arm64') else 'amd64'
revision = subprocess.check_output(['git', '-C', sys.argv[1], 'rev-parse', 'HEAD'], text=True).strip()
# Fixture tars carry the tags imgversion.conf declares; the build manifest of
# 20260829210503 beside them is what packaging uses to select this build's files.
release_tags = {'dts-admin_test.tar': 'dts-admin:2.2.3-local',
                'dts-platform_test.tar': 'dts-platform:2.2.3-local'}
for path in Path(sys.argv[1]).glob('builds/*dist/*.tar'):
    tag = release_tags.get(path.name, path.stem.replace('_', ':', 1))
    (path.parent / 'build-manifest-20260829210503.conf').write_text(
        'DTS_BUILD_TIMESTAMP=20260829210503\nSOURCE_COMMIT=%s\nTAG=%s\nARCHIVE=%s\n'
        % (revision, tag, path.name))
    with tarfile.open(path, 'w') as archive:
        for name, value in {
            'manifest.json': [{'Config': 'config.json', 'RepoTags': [tag], 'Layers': []}],
            'config.json': {'architecture': architecture, 'os': 'linux', 'config': {'Labels': {'org.opencontainers.image.revision': revision}}},
        }.items():
            raw = json.dumps(value).encode()
            entry = tarfile.TarInfo(name)
            entry.size = len(raw)
            archive.addfile(entry, io.BytesIO(raw))
PY

(umask 0077
 PATH="${FAKE_BIN}:${PATH}" DTS_BUILD_TIMESTAMP=20260829210503 \
   "${TEST_REPO}/builds/dts-build.sh" --pack --no-images --output "${PACKAGE_PATH}" >/dev/null)
ARCHIVE_CONTENTS="$(tar -tzf "${PACKAGE_PATH}")"

PACKAGE_EXTRACT="${TMP_DIR}/package-extract"
mkdir -p "${PACKAGE_EXTRACT}"
tar -xzf "${PACKAGE_PATH}" -C "${PACKAGE_EXTRACT}"
python3 - "${PACKAGE_PATH}" <<'PY_PERMISSIONS'
import sys, tarfile
with tarfile.open(sys.argv[1]) as archive:
    for path in (
        "dts-stack/services/dts-airflow/extra",
        "dts-stack/services/dts-airflow/extra/dts_runtime",
        "dts-stack/services/dts-airflow/extra/dts_runtime/dbt_task_factory.py",
    ):
        entry = archive.getmember(path)
        required = 0o005 if entry.isdir() else 0o004
        assert entry.mode & required == required, f"Airflow cannot read packaged {path}: {entry.mode:o}"
        assert entry.mode & 0o002 == 0, f"Packaged runtime is world writable: {path}"
    assert archive.getmember("dts-stack/services/dts-dbt").mode == 0o711
    assert archive.getmember("dts-stack/services/dts-dbt/target").mode == 0o755
    assert archive.getmember("dts-stack/services/dts-dbt/profiles").mode == 0o700
    # Modes no longer depend on the builder's umask; credentials and keys stay owner-only.
    ingestion = "dts-stack/services/dts-openmetadata/ingestion"
    assert archive.getmember(ingestion).mode == 0o755
    assert archive.getmember(f"{ingestion}/dbt.yml").mode == 0o644
    assert archive.getmember(f"{ingestion}/run-dbt-ingestion.sh").mode == 0o755
    assert archive.getmember("dts-stack/services/dts-dbt/profiles/profiles.example.yml").mode == 0o600
    assert archive.getmember("dts-stack/services/certs/site.key").mode == 0o600
    private = ("dts-stack/services/dts-dbt/profiles", "dts-stack/services/certs/site.key")
    for entry in archive.getmembers():
        assert entry.mode & 0o002 == 0, f"world writable: {entry.name}"
        if entry.name.startswith(private) or not entry.name.startswith("dts-stack"):
            continue
        required = 0o055 if entry.isdir() else 0o044
        if entry.name == "dts-stack/services/dts-dbt":
            required = 0o011
        assert entry.mode & required == required, f"not readable by container users: {entry.name} {entry.mode:o}"
PY_PERMISSIONS

# imgversion.conf defines the release image tags; upgrades only replace images.
if ! cmp -s "${TEST_REPO}/imgversion.conf" "${PACKAGE_EXTRACT}/dts-stack/imgversion.conf"; then
  echo "packaged imgversion.conf must be shipped unchanged" >&2
  diff "${TEST_REPO}/imgversion.conf" "${PACKAGE_EXTRACT}/dts-stack/imgversion.conf" >&2 || true
  exit 1
fi

python3 - "${PACKAGE_EXTRACT}/extra/release-manifest.json" "$(git -C "${TEST_REPO}" rev-parse HEAD)" <<'PY'
import json, sys
manifest = json.load(open(sys.argv[1]))
assert manifest['sourceCommit'] == sys.argv[2]
assert manifest['runtimeFilesRequired'] is True
assert manifest['imagesIncluded'] is False
PY
(cd "${PACKAGE_EXTRACT}" && sha256sum -c extra/files-checksums.txt >/dev/null)
test ! -e "${PACKAGE_EXTRACT}/dts-stack/services/dts-airflow/dags/dts_release_build_postgres_primary.py"
# Only the platform macro directory ships, whole; nothing directly under macros/.
diff -r "${REPO_ROOT}/services/dts-dbt/macros/dts_platform" \
  "${PACKAGE_EXTRACT}/dts-stack/services/dts-dbt/macros/dts_platform"
test ! -e "${PACKAGE_EXTRACT}/dts-stack/services/dts-dbt/macros/parse_date_safe.sql"
test ! -e "${PACKAGE_EXTRACT}/dts-stack/services/dts-dbt/macros/site_private.sql"
test ! -e "${PACKAGE_EXTRACT}/dts-stack/services/dts-dbt/profiles/site-custom.yml"
cmp "${REPO_ROOT}/services/dts-dbt/run-model-build.sh" \
  "${PACKAGE_EXTRACT}/dts-stack/services/dts-dbt/run-model-build.sh"
for planned_runtime in run-with-plan.py; do
  cmp "${REPO_ROOT}/services/dts-dbt/${planned_runtime}" \
    "${PACKAGE_EXTRACT}/dts-stack/services/dts-dbt/${planned_runtime}"
done
mv "${TEST_REPO}/services/dts-dbt/run-model-build.sh" "${TMP_DIR}/run-model-build.sh"
if PATH="${FAKE_BIN}:${PATH}" "${TEST_REPO}/builds/dts-build.sh" --pack --no-images \
  --output "${TMP_DIR}/missing-launcher.tar.gz" >"${TMP_DIR}/missing-launcher.log" 2>&1; then
  echo "package unexpectedly succeeded without the dbt runtime launcher" >&2
  exit 1
fi
grep -q 'required dbt runtime launcher is missing' "${TMP_DIR}/missing-launcher.log"
mv "${TMP_DIR}/run-model-build.sh" "${TEST_REPO}/services/dts-dbt/run-model-build.sh"
mv "${TEST_REPO}/services/dts-dbt/run-with-plan.py" "${TMP_DIR}/run-with-plan.py"
if PATH="${FAKE_BIN}:${PATH}" "${TEST_REPO}/builds/dts-build.sh" --pack --no-images \
  --output "${TMP_DIR}/missing-plan-executor.tar.gz" >"${TMP_DIR}/missing-plan-executor.log" 2>&1; then
  echo "package unexpectedly succeeded without the approved dbt plan executor" >&2
  exit 1
fi
grep -q 'approved dbt plan executor is missing' "${TMP_DIR}/missing-plan-executor.log"
mv "${TMP_DIR}/run-with-plan.py" "${TEST_REPO}/services/dts-dbt/run-with-plan.py"

for vendored in packages.yml dbt_packages.sha256 dbt_packages/dbt_utils/dbt_project.yml \
  dbt_packages/dbt_utils/macros/generic_tests/accepted_range.sql; do
  if ! grep -qx "dts-stack/services/dts-dbt/${vendored}" <<<"${ARCHIVE_CONTENTS}"; then
    echo "expected packaged archive to include services/dts-dbt/${vendored}" >&2
    exit 1
  fi
done
(cd "${PACKAGE_EXTRACT}/dts-stack/services/dts-dbt/dbt_packages" && sha256sum --quiet --strict -c ../dbt_packages.sha256)
printf '%s\n' '-- edited after vendoring' >> "${TEST_REPO}/services/dts-dbt/dbt_packages/dbt_utils/macros/sql/star.sql"
if PATH="${FAKE_BIN}:${PATH}" "${TEST_REPO}/builds/dts-build.sh" --pack --no-images \
  --output "${TMP_DIR}/drifted-packages.tar.gz" >"${TMP_DIR}/drifted-packages.log" 2>&1; then
  echo "package unexpectedly succeeded with vendored dbt packages that no longer match their lock" >&2
  exit 1
fi
grep -q 'does not match dbt_packages.sha256' "${TMP_DIR}/drifted-packages.log"
git -C "${TEST_REPO}" checkout -q -- services/dts-dbt/dbt_packages/dbt_utils/macros/sql/star.sql

if grep -qx 'dts-stack/services/dts-dbt/profiles/profiles.yml' <<<"${ARCHIVE_CONTENTS}"; then
  echo "deployment package leaked the local dbt profiles.yml" >&2
  exit 1
fi

if grep -qx 'dts-stack/services/dts-dbt/profiles/.user.yml' <<<"${ARCHIVE_CONTENTS}"; then
  echo "deployment package leaked the local dbt profiles/.user.yml" >&2
  exit 1
fi

if ! grep -qx 'dts-stack/services/dts-dbt/dbt_model/models/stg/reference_project.sql' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include every configured dbt model path" >&2
  exit 1
fi

if ! grep -Fqx 'select 1 as project_id' "${PACKAGE_EXTRACT}/dts-stack/services/dts-dbt/dbt_model/models/stg/reference_project.sql"; then
  echo "expected packaged dbt dependency content to remain intact" >&2
  exit 1
fi

for build_lib in builds/lib/dts-model-checker.sh bin/lib/dts-runtime-files.sh; do
  if ! grep -qx "dts-stack/${build_lib}" <<<"${ARCHIVE_CONTENTS}"; then
    echo "expected packaged archive to include ${build_lib}, which the packaged builds/dts-build.sh sources" >&2
    exit 1
  fi
done

if ! grep -qx 'dts-stack/bin/test-helper.sh' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include bin/test-helper.sh" >&2
  exit 1
fi

for keycloak_runtime_file in bin/lib/dts-keycloak-realm.sh services/dts-keycloak/realm-dts.json; do
  if ! grep -qx "dts-stack/${keycloak_runtime_file}" <<<"${ARCHIVE_CONTENTS}"; then
    echo "expected packaged archive to include ${keycloak_runtime_file}" >&2
    exit 1
  fi
done
if ! grep -qx 'dts-stack/bin/lib/shared.sh' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include nested bin/lib/shared.sh" >&2
  exit 1
fi

if ! grep -qx 'dts-stack/bin/dts-upgrade' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include bin/dts-upgrade" >&2
  exit 1
fi

if ! grep -qx 'dts-stack/bin/dts-upgrade-lite' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include bin/dts-upgrade-lite" >&2
  exit 1
fi

if ! grep -qx 'dts-stack/bin/dts-upgrade-rollback' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include bin/dts-upgrade-rollback" >&2
  exit 1
fi

if ! grep -qx 'dts-stack/bin/lib/dts-upgrade-common.sh' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include bin/lib/dts-upgrade-common.sh" >&2
  exit 1
fi

if ! grep -qx 'dts-stack/docs/release/v2.2.3/upgrade-lite-operations-kylin-kunpeng.md' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include upgrade lite operation guide" >&2
  exit 1
fi

for opm_file in \
  tools/yonbip-opm/OpmCredential.java \
  tools/yonbip-opm/OpmCredential.jar \
  tools/yonbip-opm/opm-connection-config-guide.html \
  tools/yonbip-opm/README.md
do
  if ! grep -qx "dts-stack/${opm_file}" <<<"${ARCHIVE_CONTENTS}"; then
    echo "expected packaged archive to include ${opm_file}" >&2
    exit 1
  fi
done

if ! grep -qx 'images/' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include top-level images/ directory" >&2
  exit 1
fi

if ! grep -qx 'extra/' <<<"${ARCHIVE_CONTENTS}"; then
  echo "expected packaged archive to include top-level extra/ directory" >&2
  exit 1
fi

for metadata_file in \
  extra/release-manifest.json \
  extra/merge-rules.yml \
  extra/files-checksums.txt \
  extra/rollback-manifest.json
do
  if ! grep -qx "${metadata_file}" <<<"${ARCHIVE_CONTENTS}"; then
    echo "expected packaged archive to include ${metadata_file}" >&2
    exit 1
  fi
done

PATH="${FAKE_BIN}:${PATH}" BUILD_TS=20260521 "${TEST_REPO}/builds/dts-build.sh" --opmanager-output "${OPMANAGER_OUTPUT}" >/dev/null

if [[ ! -f "${OPMANAGER_ARCHIVE}" ]]; then
  echo "expected --opmanager-output to create an opmanager tar.gz package" >&2
  find "${OPMANAGER_OUTPUT}" -maxdepth 2 -type f -print >&2
  exit 1
fi

OPMANAGER_CONTENTS="$(tar -tzf "${OPMANAGER_ARCHIVE}")"
if ! grep -qx 'images/dts-admin_test.tar' <<<"${OPMANAGER_CONTENTS}"; then
  echo "expected opmanager archive to include normal image tar" >&2
  exit 1
fi

if grep -qx 'images/dts-platform_test.tar' <<<"${OPMANAGER_CONTENTS}"; then
  echo "normal opmanager archive unexpectedly includes a legacy image tar" >&2
  exit 1
fi

if ! grep -qx 'dts-stack/bin/dts-upgrade-lite' <<<"${OPMANAGER_CONTENTS}"; then
  echo "expected opmanager archive to include stripped dts-stack tree" >&2
  exit 1
fi

if ! grep -qx 'misc/merge-rules.yml' <<<"${OPMANAGER_CONTENTS}"; then
  echo "expected opmanager archive to move extra metadata into misc" >&2
  exit 1
fi

PATH="${FAKE_BIN}:${PATH}" BUILD_TS=20260522 "${TEST_REPO}/builds/dts-build.sh" --opmanager-package >/dev/null
OPMANAGER_DEFAULT_ARCHIVE="${TEST_REPO}/builds/opmanager-dist/dts-opmanager-upgrade-20260522.tar.gz"

if [[ ! -f "${OPMANAGER_DEFAULT_ARCHIVE}" ]]; then
  echo "expected --opmanager-package to create a default tar.gz under builds/opmanager-dist" >&2
  exit 1
fi

PATH="${FAKE_BIN}:${PATH}" BUILD_TS=20260523 "${TEST_REPO}/builds/dts-build.sh" --legacy --opmanager-package >/dev/null
OPMANAGER_LEGACY_DEFAULT_ARCHIVE="${TEST_REPO}/builds/opmanager-legacy-dist/dts-opmanager-upgrade-20260523.tar.gz"

if [[ ! -f "${OPMANAGER_LEGACY_DEFAULT_ARCHIVE}" ]]; then
  echo "expected --legacy --opmanager-package to create a default tar.gz under builds/opmanager-legacy-dist" >&2
  exit 1
fi


OPMANAGER_LEGACY_CONTENTS="$(tar -tzf "${OPMANAGER_LEGACY_DEFAULT_ARCHIVE}")"
if ! grep -qx 'images/dts-platform_test.tar' <<<"${OPMANAGER_LEGACY_CONTENTS}" ||
   grep -qx 'images/dts-admin_test.tar' <<<"${OPMANAGER_LEGACY_CONTENTS}"; then
  echo "legacy opmanager archive must contain only legacy image tars" >&2
  exit 1
fi

# --- Standalone --pack must package exactly one recorded build. ---
write_fixture_image() {
  python3 - "$1" "$2" "$(git -C "${TEST_REPO}" rev-parse HEAD)" <<'PY_IMAGE'
import io, json, platform, sys, tarfile
architecture = 'arm64' if platform.machine() in ('aarch64', 'arm64') else 'amd64'
with tarfile.open(sys.argv[1], 'w') as archive:
    for name, value in {
        'manifest.json': [{'Config': 'config.json', 'RepoTags': [sys.argv[2]], 'Layers': []}],
        'config.json': {'architecture': architecture, 'os': 'linux', 'config': {'Labels': {'org.opencontainers.image.revision': sys.argv[3]}}},
    }.items():
        raw = json.dumps(value).encode()
        entry = tarfile.TarInfo(name)
        entry.size = len(raw)
        archive.addfile(entry, io.BytesIO(raw))
PY_IMAGE
}

# Every build reuses the declared tag, so an older build leaves another tar of the
# same image in dist/. Without its manifest it must not be shipped.
STALE_TAR="${TEST_REPO}/builds/dist/dts-admin_2.2.3-local-20260101000000.tar"
write_fixture_image "${STALE_TAR}" "dts-admin:2.2.3-local"
STANDALONE_PACKAGE="${TMP_DIR}/standalone.tar.gz"
PATH="${FAKE_BIN}:${PATH}" DTS_BUILD_TIMESTAMP= "${TEST_REPO}/builds/dts-build.sh" --pack --output "${STANDALONE_PACKAGE}" >/dev/null
STANDALONE_EXTRACT="${TMP_DIR}/standalone"
mkdir -p "${STANDALONE_EXTRACT}"
tar -xzf "${STANDALONE_PACKAGE}" -C "${STANDALONE_EXTRACT}"
if [[ "$(ls "${STANDALONE_EXTRACT}/images")" != "dts-admin_test.tar" ]]; then
  echo "standalone --pack must ship only the recorded build's archives" >&2
  ls "${STANDALONE_EXTRACT}/images" >&2
  exit 1
fi
cmp -s "${TEST_REPO}/imgversion.conf" "${STANDALONE_EXTRACT}/dts-stack/imgversion.conf"

# Two recorded builds: refuse to guess, and package only the one that is named.
cat > "${TEST_REPO}/builds/dist/build-manifest-20260101000000.conf" <<EOF_MANIFEST
DTS_BUILD_TIMESTAMP=20260101000000
SOURCE_COMMIT=$(git -C "${TEST_REPO}" rev-parse HEAD)
TAG=dts-admin:2.2.3-local
ARCHIVE=dts-admin_2.2.3-local-20260101000000.tar
EOF_MANIFEST
if PATH="${FAKE_BIN}:${PATH}" "${TEST_REPO}/builds/dts-build.sh" --pack \
  --output "${TMP_DIR}/ambiguous.tar.gz" >"${TMP_DIR}/ambiguous.log" 2>&1; then
  echo "--pack unexpectedly chose between several builds" >&2
  exit 1
fi
grep -q 'contains several builds' "${TMP_DIR}/ambiguous.log"
SELECTED_PACKAGE="${TMP_DIR}/selected.tar.gz"
PATH="${FAKE_BIN}:${PATH}" DTS_BUILD_TIMESTAMP=20260101000000 \
  "${TEST_REPO}/builds/dts-build.sh" --pack --output "${SELECTED_PACKAGE}" >/dev/null
SELECTED_EXTRACT="${TMP_DIR}/selected"
mkdir -p "${SELECTED_EXTRACT}"
tar -xzf "${SELECTED_PACKAGE}" -C "${SELECTED_EXTRACT}"
if [[ "$(ls "${SELECTED_EXTRACT}/images")" != "dts-admin_2.2.3-local-20260101000000.tar" ]] ||
   ! cmp -s "${TEST_REPO}/imgversion.conf" "${SELECTED_EXTRACT}/dts-stack/imgversion.conf"; then
  echo "DTS_BUILD_TIMESTAMP must select exactly that build's files and keep imgversion.conf" >&2
  exit 1
fi

# A timestamp naming no recorded build is an error, not a fallback.
if PATH="${FAKE_BIN}:${PATH}" DTS_BUILD_TIMESTAMP=20250101000000 "${TEST_REPO}/builds/dts-build.sh" --pack \
  --output "${TMP_DIR}/unknown-build.tar.gz" >"${TMP_DIR}/unknown-build.log" 2>&1; then
  echo "--pack unexpectedly accepted an unknown build timestamp" >&2
  exit 1
fi
grep -q 'no build manifest' "${TMP_DIR}/unknown-build.log"

# A build recorded for another commit must not be packaged with this checkout.
sed -i 's/^SOURCE_COMMIT=.*/SOURCE_COMMIT=0000000000000000000000000000000000000000/' \
  "${TEST_REPO}/builds/dist/build-manifest-20260101000000.conf"
if PATH="${FAKE_BIN}:${PATH}" DTS_BUILD_TIMESTAMP=20260101000000 "${TEST_REPO}/builds/dts-build.sh" --pack \
  --output "${TMP_DIR}/stale-commit.tar.gz" >"${TMP_DIR}/stale-commit.log" 2>&1; then
  echo "--pack unexpectedly packaged a build from another commit" >&2
  exit 1
fi
grep -q 'was made from 0000000000000000000000000000000000000000' "${TMP_DIR}/stale-commit.log"

# Without any recorded build, tars of the same tag cannot be told apart.
rm -f "${TEST_REPO}/builds/dist/"build-manifest-*.conf
if PATH="${FAKE_BIN}:${PATH}" "${TEST_REPO}/builds/dts-build.sh" --pack \
  --output "${TMP_DIR}/unrecorded.tar.gz" >"${TMP_DIR}/unrecorded.log" 2>&1; then
  echo "--pack unexpectedly packaged image tars without a build manifest" >&2
  exit 1
fi
grep -q 'no build manifest' "${TMP_DIR}/unrecorded.log"

# --- A release build must verify DTS_BUILD_EXPECTED_SHA in every kind of checkout. ---
# In a linked worktree .git is a file; the checks must still run, not be skipped.
WORKTREE="${TMP_DIR}/linked-worktree"
git -C "${TEST_REPO}" worktree add -q --detach "${WORKTREE}"
touch "${WORKTREE}/untracked-release-input"
if PATH="${FAKE_BIN}:${PATH}" DTS_BUILD_EXPECTED_SHA="$(git -C "${TEST_REPO}" rev-parse HEAD)" \
  "${WORKTREE}/builds/dts-build.sh" --pack --no-images --output "${TMP_DIR}/worktree.tar.gz" >"${TMP_DIR}/worktree.log" 2>&1; then
  echo "release pack in a dirty linked worktree unexpectedly skipped the clean-source check" >&2
  exit 1
fi
if grep -q 'is not a git worktree' "${TMP_DIR}/worktree.log" ||
   ! grep -q 'release source worktree must be clean' "${TMP_DIR}/worktree.log"; then
  echo "linked worktree must be recognised and its release checks enforced" >&2
  cat "${TMP_DIR}/worktree.log" >&2
  exit 1
fi

# Outside git the expected SHA cannot be verified, so the release must stop.
EXPORTED="${TMP_DIR}/exported-source"
mkdir -p "${EXPORTED}"
git -C "${TEST_REPO}" archive HEAD | tar -x -C "${EXPORTED}"
if PATH="${FAKE_BIN}:${PATH}" DTS_BUILD_EXPECTED_SHA="$(git -C "${TEST_REPO}" rev-parse HEAD)" \
  "${EXPORTED}/builds/dts-build.sh" --pack --no-images --output "${TMP_DIR}/exported.tar.gz" >"${TMP_DIR}/exported.log" 2>&1; then
  echo "release pack outside git unexpectedly skipped DTS_BUILD_EXPECTED_SHA" >&2
  exit 1
fi
if ! grep -q 'not a readable git worktree' "${TMP_DIR}/exported.log"; then
  echo "release pack outside git must stop because DTS_BUILD_EXPECTED_SHA cannot be verified" >&2
  cat "${TMP_DIR}/exported.log" >&2
  exit 1
fi

# --- A failed opmanager package must not leave its multi-GB staging directory behind. ---
cp "${TEST_REPO}/builds/write-release-metadata.py" "${TMP_DIR}/write-release-metadata.py"
printf 'raise SystemExit("simulated release metadata failure")\n' > "${TEST_REPO}/builds/write-release-metadata.py"
FAILED_OPMANAGER_OUTPUT="${TMP_DIR}/failed-opmanager"
if PATH="${FAKE_BIN}:${PATH}" BUILD_TS=20260524 "${TEST_REPO}/builds/dts-build.sh" \
  --opmanager-output "${FAILED_OPMANAGER_OUTPUT}" >"${TMP_DIR}/failed-opmanager.log" 2>&1; then
  echo "opmanager package unexpectedly succeeded with failing release metadata" >&2
  exit 1
fi
grep -q 'simulated release metadata failure' "${TMP_DIR}/failed-opmanager.log"
cp "${TMP_DIR}/write-release-metadata.py" "${TEST_REPO}/builds/write-release-metadata.py"
leftovers="$(find "${TMP_DIR}" -name '.dts-package.*' -print; find "${TMPDIR}" -mindepth 1 -maxdepth 1 -print)"
if [[ -n "${leftovers}" ]]; then
  echo "packaging left staging directories behind:" >&2
  echo "${leftovers}" >&2
  exit 1
fi
