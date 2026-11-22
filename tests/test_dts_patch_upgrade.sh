#!/usr/bin/env bash
# opmanager/patch/make-patch.sh 生成补丁包，opmanager/patch/upgrade.sh 在模拟现场执行 plan/apply/check/rollback。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
expect_file_content() { [[ "$(cat "$1")" == "$2" ]] || fail "$1: expected '$2', got '$(cat "$1" 2>/dev/null)'"; }

# ---------- 两个版本的仓库 ----------
REPO="${TMP_DIR}/repo"
mkdir -p "${REPO}/bin/lib" "${REPO}/opmanager/patch" "${REPO}/services/dts-airflow/extra/dts_runtime" \
  "${REPO}/services/dts-dbt/macros" "${REPO}/docs"
cp "${ROOT_DIR}/bin/lib/dts-runtime-files.sh" "${REPO}/bin/lib/"
cp "${ROOT_DIR}/opmanager/patch/make-patch.sh" "${ROOT_DIR}/opmanager/patch/upgrade.sh" "${REPO}/opmanager/patch/"
echo "op v1" > "${REPO}/services/dts-airflow/extra/dts_runtime/op.py"
echo "old tool" > "${REPO}/bin/old-tool.sh"
echo "{% macro parse_numeric_safe(x) %}{{ x }}{% endmacro %}" > "${REPO}/services/dts-dbt/macros/parse_numeric_safe.sql"
echo "notes v1" > "${REPO}/docs/notes.md"
echo "IMAGE_DTS_PLATFORM=dts-platform:1.0.0" > "${REPO}/imgversion.conf"
cat > "${REPO}/docker-compose.legacy.yml" <<'EOF'
services:
  dts-pg:
    image: postgres:17.6
  dts-admin:
    image: dts-admin:1.0.0
  dts-platform:
    image: ${IMAGE_DTS_PLATFORM:?Set IMAGE_DTS_PLATFORM}
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:?Set IMAGE_DTS_INGESTION}
    environment:
      DTS_ADDAX_IMAGE: ${IMAGE_ADDAX:-dts-addax:6.3.0}
  dts-airflow-scheduler:
    image: ${IMAGE_AIRFLOW}
volumes:
  data:
EOF
git -C "${REPO}" init -q
git -C "${REPO}" -c user.email=t@t -c user.name=t add -A
git -C "${REPO}" -c user.email=t@t -c user.name=t commit -q -m from
FROM_SHA="$(git -C "${REPO}" rev-parse HEAD)"

echo "op v2" > "${REPO}/services/dts-airflow/extra/dts_runtime/op.py"
git -C "${REPO}" rm -q bin/old-tool.sh
printf '#!/bin/sh\necho new\n' > "${REPO}/bin/new-tool.sh"
chmod 755 "${REPO}/bin/new-tool.sh"
mkdir -p "${REPO}/services/dts-dbt/macros/dts_platform"
git -C "${REPO}" mv services/dts-dbt/macros/parse_numeric_safe.sql services/dts-dbt/macros/dts_platform/parse_numeric_safe.sql
echo "{% macro nullif_placeholder(x) %}{{ x }}{% endmacro %}" > "${REPO}/services/dts-dbt/macros/dts_platform/nullif_placeholder.sql"
echo "notes v2" > "${REPO}/docs/notes.md"
echo "IMAGE_DTS_PLATFORM=dts-platform:2.0.0" > "${REPO}/imgversion.conf"
cat > "${REPO}/docker-compose.legacy.yml" <<'EOF'
services:
  dts-pg:
    image: postgres:17.6
  dts-admin:
    image: dts-admin:1.0.0
    environment:
      DTS_ADMIN_TO_INGESTION_TOKEN: ${DTS_ADMIN_TO_INGESTION_TOKEN:-}
  dts-platform:
    image: ${IMAGE_DTS_PLATFORM:?Set IMAGE_DTS_PLATFORM}
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:?Set IMAGE_DTS_INGESTION}
    environment:
      DTS_ADDAX_IMAGE: ${IMAGE_ADDAX:-dts-addax:6.3.0}
      DTS_ADMIN_TO_INGESTION_TOKEN: ${DTS_ADMIN_TO_INGESTION_TOKEN:-}
  dts-airflow-scheduler:
    image: ${IMAGE_AIRFLOW}
    environment:
      AIRFLOW_FLAG: "1"
volumes:
  data:
EOF
git -C "${REPO}" -c user.email=t@t -c user.name=t add -A
git -C "${REPO}" -c user.email=t@t -c user.name=t commit -q -m to

make_image_tar() { # 文件 标签
  local dir="${TMP_DIR}/img-$RANDOM"
  mkdir -p "${dir}"
  printf '[{"Config":"c.json","RepoTags":["%s"],"Layers":[]}]' "$2" > "${dir}/manifest.json"
  echo '{}' > "${dir}/c.json"
  tar -cf "$1" -C "${dir}" manifest.json c.json
}
make_image_tar "${TMP_DIR}/dts-platform.tar" dts-platform:1.0.0
make_image_tar "${TMP_DIR}/dts-addax.tar" dts-addax:6.4.0
printf 'DTS_NEW_FLAG=on\nLEGACY_STACK=false\n' > "${TMP_DIR}/env.add"
cat > "${TMP_DIR}/20-mark.sh" <<'EOF'
#!/usr/bin/env bash
# services: dts-pg
set -euo pipefail
case "$1" in
  plan) echo "will write marker" ;;
  apply) echo applied > "$DTS_TARGET/step-marker"; echo saved > "$DTS_STEP_BACKUP/note" ;;
  check) [[ -f "$DTS_TARGET/step-marker" ]] ;;
  rollback) [[ -f "$DTS_STEP_BACKUP/note" ]]; rm -f "$DTS_TARGET/step-marker" ;;
esac
EOF

OUT="${TMP_DIR}/dist"
bash "${REPO}/opmanager/patch/make-patch.sh" --from "${FROM_SHA}" --name t1 --output "${OUT}" \
  --image-tar "${TMP_DIR}/dts-platform.tar" --image-tar "${TMP_DIR}/dts-addax.tar" \
  --env-add "${TMP_DIR}/env.add" --include docker-compose.legacy.yml \
  --step "${ROOT_DIR}/opmanager/patch/steps/10-admin-ingestion-token.sh" --step "${TMP_DIR}/20-mark.sh" >/dev/null
PKG="${OUT}/dts-patch-t1"
[[ -f "${PKG}.tar.gz" ]] || fail "package archive missing"

# 只放改动过的运行文件；文档和 imgversion.conf 不进包。
[[ "$(cd "${PKG}/dts-stack" && find . -type f -printf '%P\n' | sort | tr '\n' ' ')" == \
  "bin/new-tool.sh docker-compose.legacy.yml services/dts-airflow/extra/dts_runtime/op.py services/dts-dbt/macros/dts_platform/nullif_placeholder.sql services/dts-dbt/macros/dts_platform/parse_numeric_safe.sql " ]] ||
  fail "unexpected dts-stack contents: $(cd "${PKG}/dts-stack" && find . -type f | sort | tr '\n' ' ')"
[[ "$(stat -c %a "${PKG}/dts-stack/bin/new-tool.sh")" == 755 ]] || fail "executable mode lost"
expect_file_content "${PKG}/remove.list" "bin/old-tool.sh
services/dts-dbt/macros/nullif_placeholder.sql
services/dts-dbt/macros/parse_numeric_safe.sql"
grep -q '  bin/old-tool.sh$' "${PKG}/base.sha256" || fail "base checksum for removed file missing"
grep -q '  services/dts-airflow/extra/dts_runtime/op.py$' "${PKG}/base.sha256" || fail "base checksum for updated file missing"
(cd "${PKG}" && sha256sum --quiet -c SHA256SUMS) || fail "package checksums invalid"

# ---------- 模拟现场 ----------
TARGET="${TMP_DIR}/site"
BACKUP="${TMP_DIR}/backup"
STATE="${TMP_DIR}/docker-state"
mkdir -p "${TARGET}/bin" "${TARGET}/services/dts-airflow/extra/dts_runtime" "${TARGET}/services/dts-dbt/macros" "${STATE}"
echo "op v1" > "${TARGET}/services/dts-airflow/extra/dts_runtime/op.py"
echo "old tool, edited on site" > "${TARGET}/bin/old-tool.sh"
echo "{% macro parse_numeric_safe(x) %}{{ x }}{% endmacro %}" > "${TARGET}/services/dts-dbt/macros/parse_numeric_safe.sql"
echo "generated at runtime" > "${TARGET}/services/dts-dbt/macros/nullif_placeholder.sql"
echo "business" > "${TARGET}/services/dts-dbt/macros/finance_clean.sql"
cat > "${TARGET}/.env" <<'EOF'
LEGACY_STACK=true
IMAGE_DTS_PLATFORM=dts-platform:1.0.0
IMAGE_DTS_INGESTION=dts-ingestion:1.0.0
IMAGE_ADDAX=dts-addax:6.3.0
IMAGE_AIRFLOW=dts-airflow-om:2.9.3-om
EOF
chmod 600 "${TARGET}/.env"
printf 'IMAGE_ADDAX=dts-addax:6.3.0\nIMAGE_DTS_PLATFORM=dts-platform:1.0.0\n' > "${TARGET}/imgversion.conf"
cat > "${TARGET}/docker-compose.legacy.yml" <<'EOF'
services:
  dts-pg:
    image: postgres:17.6
  dts-admin:
    image: dts-admin:1.0.0
  dts-platform:
    image: ${IMAGE_DTS_PLATFORM:?Set IMAGE_DTS_PLATFORM}
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:?Set IMAGE_DTS_INGESTION}
    environment:
      DTS_ADDAX_IMAGE: ${IMAGE_ADDAX:-dts-addax:6.3.0}
  dts-airflow-scheduler:
    image: ${IMAGE_AIRFLOW}
volumes:
  data:
EOF
printf 'dts-platform:1.0.0\tsha256:old-platform\ndts-addax:6.3.0\tsha256:old-addax\n' > "${STATE}/images.tsv"

FAKE_BIN="${TMP_DIR}/bin"
mkdir -p "${FAKE_BIN}"
cat > "${FAKE_BIN}/docker" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
S="${DTS_FAKE_STATE}"
echo "docker $*" >> "$S/docker.log"
lookup() { awk -F'\t' -v k="$1" '$1 == k || $2 == k { print $2; exit }' "$S/images.tsv"; }
set_tag() { { grep -v "^$1	" "$S/images.tsv" || true; printf '%s\t%s\n' "$1" "$2"; } > "$S/images.tsv.n"; mv "$S/images.tsv.n" "$S/images.tsv"; }
case "$1" in
  compose) exit 1 ;;
  image)
    [[ "$2" == inspect ]] || exit 2
    ref="${@: -1}"; id="$(lookup "$ref")"; [[ -n "$id" ]] || exit 1
    if [[ "${4:-}" == '{{.Size}}' ]]; then echo 1048576; else echo "$id"; fi ;;
  save) # 假导出：记下标签和镜像 ID
    [[ "$2" == -o ]] || exit 2
    printf 'fake-save\t%s\t%s\n' "$4" "$(lookup "$4")" > "$3" ;;
  tag) id="$(lookup "$2")"; [[ -n "$id" ]] || exit 1; set_tag "$3" "$id" ;;
  load)
    if [[ "$(head -c 9 "$3")" == fake-save ]]; then
      IFS=$'\t' read -r _ tag id < "$3"; set_tag "$tag" "$id"; exit 0
    fi
    [[ -z "${DTS_FAKE_LOAD_FAIL:-}" ]] || { echo "Error processing tar file: unexpected EOF" >&2; exit 1; }
    for tag in $(tar -xOf "$3" manifest.json | grep -o '"RepoTags":\[[^]]*\]' | grep -o '"[^"]*"' | tr -d '"' | grep -v RepoTags); do
      set_tag "$tag" "sha256:new-${tag//[:\/]/-}"
    done ;;
  inspect)
    case "$3" in
      '{{.Image}}') awk -F'\t' -v c="$4" '$1 == c { print $2 }' "$S/containers.tsv" ;;
      '{{.State.Status}} {{.State.ExitCode}}'*)
        if grep -qx "${4#cid-}" "$S/down" 2>/dev/null; then echo "exited 255 unless-stopped "; else echo "running 0 unless-stopped healthy"; fi ;;
      *) echo running ;;
    esac ;;
  *) exit 2 ;;
esac
EOF
cat > "${FAKE_BIN}/docker-compose" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
S="${DTS_FAKE_STATE}"
echo "compose $*" >> "$S/docker.log"
[[ "$1" == version ]] && { echo "docker-compose version 1.29.2"; exit 0; }
file="" env_file=.env
while [[ "$1" == --* || "$1" == -f ]]; do
  case "$1" in
    -f) file="$2" ;;
    --env-file) env_file="$2" ;;
    --project-directory) ;;
    *) exit 2 ;;
  esac
  shift 2
done
[[ -n "$file" ]] || exit 2
declare -A env=()
while IFS='=' read -r k v; do [[ -n "$k" ]] && env["$k"]="$v"; done < <(grep -E '^[A-Za-z_]+=' "$env_file")
resolve() { # 展开一行中的 ${VAR...}
  local line="$1"
  while [[ "$line" =~ \$\{([A-Z_]+)([:?-][^}]*)?\} ]]; do
    local key="${BASH_REMATCH[1]}" value="${env[${BASH_REMATCH[1]}]:-}"
    if [[ -z "$value" && "${BASH_REMATCH[2]}" == :-* ]]; then value="${BASH_REMATCH[2]#:-}"; fi
    line="${line/"${BASH_REMATCH[0]}"/$value}"
  done
  printf '%s\n' "$line"
}
config() { # 解析后的 services 段
  echo services:
  awk '/^services:/{s=1;next} s&&/^[^ ]/{s=0} s{print}' "$file" | while IFS= read -r line; do resolve "$line"; done
}
image_of() { config | awk -v s="  $1:" '$0 == s {f=1; next} /^  [a-z]/ {f=0} f && /^    image:/ {print $2; exit}'; }
case "$1" in
  config)
    if [[ "${2:-}" == --services ]]; then config | sed -n 's/^  \([a-z0-9-]*\):$/\1/p'
    elif [[ "${2:-}" == -q ]]; then config >/dev/null
    else config; fi ;;
  ps) echo "cid-${@: -1}" ;;
  exec) awk -F'\t' -v c="cid-$3" '$1 == c { print $3 }' "$S/containers.tsv" ;;
  up)
    shift; while [[ "$1" == -* ]]; do shift; done
    for svc in "$@"; do
      id="$(awk -F'\t' -v k="$(image_of "$svc")" '$1 == k { print $2 }' "$S/images.tsv")"
      token=""
      if config | awk -v s="  $svc:" '$0 == s {f=1; next} /^  [a-z]/ {f=0} f' | grep -q DTS_ADMIN_TO_INGESTION_TOKEN; then
        token="${env[DTS_ADMIN_TO_INGESTION_TOKEN]:-}"
      fi
      { grep -v "^cid-$svc	" "$S/containers.tsv" 2>/dev/null || true; printf 'cid-%s\t%s\t%s\n' "$svc" "$id" "$token"; } > "$S/c.n"
      mv "$S/c.n" "$S/containers.tsv"
    done ;;
  restart) ;;
  *) exit 2 ;;
esac
EOF
chmod +x "${FAKE_BIN}/docker" "${FAKE_BIN}/docker-compose"
: > "${STATE}/containers.tsv"
export PATH="${FAKE_BIN}:${PATH}" DTS_FAKE_STATE="${STATE}" DTS_PATCH_ALLOW_NON_ROOT=1 DTS_PATCH_READY_TIMEOUT=5
run() { bash "${PKG}/upgrade.sh" "$@" --target "${TARGET}" --backup-root "${BACKUP}"; }
snapshot() { (cd "${TARGET}" && find . -type f ! -name .dts-patch-history -printf '%P %m\n' | sort && find . -type f ! -name .dts-patch-history -print0 | sort -z | xargs -0 sha256sum); }

# plan 不改动现场
before="$(snapshot)"
plan_out="$(run plan)"
[[ "$(snapshot)" == "${before}" ]] || fail "plan changed the site"
grep -q '删除  bin/old-tool.sh（现场文件和起点版本不同' <<< "${plan_out}" || fail "plan misses edited removal: ${plan_out}"
grep -q '删除  services/dts-dbt/macros/parse_numeric_safe.sql（先备份）' <<< "${plan_out}" || fail "plan misses plain removal"
grep -q 'IMAGE_ADDAX dts-addax:6.3.0 → dts-addax:6.4.0' <<< "${plan_out}" || fail "plan misses image change"
# compose 中配置有变化的 dts-airflow-scheduler 改为重建，不再只是重启。
grep -q '重建：dts-admin dts-airflow-scheduler dts-ingestion dts-pg dts-platform' <<< "${plan_out}" || fail "unexpected recreate set: $(grep 重建 <<< "${plan_out}")"
grep -q '重启：无' <<< "${plan_out}" || fail "unexpected restart set: $(grep 重启 <<< "${plan_out}")"
grep -q 'will write marker' <<< "${plan_out}" || fail "step plan not shown"
grep -q 'DTS_NEW_FLAG' <<< "${plan_out}" || fail "env addition not shown"
grep -q 'LEGACY_STACK' <<< "$(grep -A3 '.env 新增键' <<< "${plan_out}")" && fail "existing env key must not be added"

# 现场有常驻服务没在运行：plan 提示，apply 在任何改动前停止
echo dts-pg > "${STATE}/down"
grep -q '以下服务没有正常运行，apply 会停止：dts-pg(exited 255)' <<< "$(run plan)" || fail "plan misses stopped service"
if run apply --yes > "${TMP_DIR}/down.log" 2>&1; then fail "apply ran with dts-pg stopped"; fi
grep -q 'cd .*start.sh' "${TMP_DIR}/down.log" || { cat "${TMP_DIR}/down.log"; fail "stopped-stack hint missing"; }
grep -q '补丁在' "${TMP_DIR}/down.log" && fail "stopped stack reported as a failed apply"
[[ "$(snapshot)" == "${before}" ]] || fail "apply changed the site with dts-pg stopped"
[[ ! -e "${PKG}/rollback" ]] || fail "image backup written before the stack check"
rm "${STATE}/down"

# 校验不通过时停在任何改动之前
cp -a "${PKG}" "${TMP_DIR}/bad"
echo tampered >> "${TMP_DIR}/bad/dts-stack/services/dts-airflow/extra/dts_runtime/op.py"
if bash "${TMP_DIR}/bad/upgrade.sh" apply --yes --target "${TARGET}" --backup-root "${BACKUP}" >/dev/null 2>&1; then
  fail "tampered package applied"
fi
rm -rf "${TMP_DIR}/bad"; cp -a "${PKG}" "${TMP_DIR}/bad"; echo x > "${TMP_DIR}/bad/dts-stack/extra.sh"
bash "${TMP_DIR}/bad/upgrade.sh" plan --target "${TARGET}" --backup-root "${BACKUP}" >/dev/null 2>&1 && fail "unlisted file accepted"
[[ "$(snapshot)" == "${before}" ]] || fail "failed apply changed the site"

# apply 中途失败：给出回滚提示，rollback 恢复现场
if DTS_FAKE_LOAD_FAIL=1 run apply --yes > "${TMP_DIR}/failed.log" 2>&1; then fail "apply succeeded although docker load failed"; fi
grep -q '补丁在“加载镜像”这一步出错' "${TMP_DIR}/failed.log" || { cat "${TMP_DIR}/failed.log"; fail "failure hint missing"; }
[[ "$(grep -c '补丁在“加载镜像”这一步出错' "${TMP_DIR}/failed.log")" == 1 ]] || fail "failure hint printed more than once"
[[ ! -d "${BACKUP}/.patch.lock" ]] || fail "lock left behind after failure"
run rollback --yes > "${TMP_DIR}/rollback-failed.log" || { cat "${TMP_DIR}/rollback-failed.log"; fail "rollback after failure failed"; }
[[ "$(snapshot)" == "${before}" ]] || fail "rollback after failed apply did not restore the site"

# apply
run apply --yes > "${TMP_DIR}/apply.log" || { cat "${TMP_DIR}/apply.log"; fail "apply failed"; }
expect_file_content "${TARGET}/services/dts-airflow/extra/dts_runtime/op.py" "op v2"
[[ "$(stat -c %a "${TARGET}/bin/new-tool.sh")" == 755 ]] || fail "new tool mode"
[[ ! -e "${TARGET}/bin/old-tool.sh" ]] || fail "old tool not removed"
[[ ! -e "${TARGET}/services/dts-dbt/macros/nullif_placeholder.sql" ]] || fail "legacy macro not removed"
[[ ! -e "${TARGET}/services/dts-dbt/macros/parse_numeric_safe.sql" ]] || fail "legacy macro not removed"
expect_file_content "${TARGET}/services/dts-dbt/macros/finance_clean.sql" "business"
[[ -f "${TARGET}/services/dts-dbt/macros/dts_platform/nullif_placeholder.sql" ]] || fail "platform macro missing"
grep -qx 'IMAGE_ADDAX=dts-addax:6.4.0' "${TARGET}/.env" || fail ".env image not updated"
grep -qx 'IMAGE_ADDAX=dts-addax:6.4.0' "${TARGET}/imgversion.conf" || fail "imgversion image not updated"
grep -qx 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0' "${TARGET}/.env" || fail "same-tag image must stay"
grep -qx 'DTS_NEW_FLAG=on' "${TARGET}/.env" || fail "env.add not applied"
[[ "$(grep -c '^LEGACY_STACK=' "${TARGET}/.env")" == 1 ]] || fail "existing env key duplicated"
[[ "$(stat -c %a "${TARGET}/.env")" == 600 ]] || fail ".env mode changed"
expect_file_content "${TARGET}/step-marker" applied
grep -q '^      DTS_ADMIN_TO_INGESTION_TOKEN: ' "${TARGET}/docker-compose.legacy.yml" || fail "compose not copied"
token="$(sed -n 's/^DTS_ADMIN_TO_INGESTION_TOKEN=//p' "${TARGET}/.env")"
[[ "${token}" =~ ^[0-9a-f]{64}$ ]] || fail "admin-ingestion token not generated"
grep -q "${token}" "${TMP_DIR}/apply.log" && fail "token printed to the console"
[[ "$(awk -F'\t' '$1 == "cid-dts-admin" { print $3 }' "${STATE}/containers.tsv")" == "${token}" ]] || fail "dts-admin not recreated with the token"
grep -q 'docker tag sha256:old-platform dts-platform:rollback-' "${STATE}/docker.log" || fail "rollback tag missing"
saved=("${PKG}"/rollback/*/images/dts-platform_1.0.0.tar)
[[ "$(awk -F'\t' '{ print $3 }' "${saved[-1]}")" == sha256:old-platform ]] || fail "old platform image not exported into the package"
bash "${PKG}/upgrade.sh" plan --target "${TARGET}" --backup-root "${BACKUP}" >/dev/null || fail "exported images broke package verification"
grep -q 'compose -f docker-compose.legacy.yml up -d --no-deps --force-recreate dts-admin dts-airflow-scheduler dts-ingestion dts-pg dts-platform' "${STATE}/docker.log" ||
  fail "recreate call missing: $(grep ' up ' "${STATE}/docker.log")"
grep -q ' restart ' "${STATE}/docker.log" && fail "nothing should be only restarted"
grep -q ' apply t1 ' "${TARGET}/.dts-patch-history" || fail "history not written"
[[ ! -d "${BACKUP}/.patch.lock" ]] || fail "lock left behind"

run check > "${TMP_DIR}/check.log" || { cat "${TMP_DIR}/check.log"; fail "check failed after apply"; }
grep -q 'dts-platform 使用新镜像' "${TMP_DIR}/check.log" || fail "check did not verify running image"
grep -q 'dts-admin 与 dts-ingestion 使用同一份 DTS_ADMIN_TO_INGESTION_TOKEN' "${TMP_DIR}/check.log" || fail "token check missing"
grep -q 'dts-airflow-scheduler: running' "${TMP_DIR}/check.log" || fail "check skipped a service recreated by apply"

# rollback 恢复到 apply 之前；本机旧镜像被清理时从补丁目录中的导出文件加载
grep -v 'sha256:old-platform' "${STATE}/images.tsv" > "${STATE}/images.tsv.n"; mv "${STATE}/images.tsv.n" "${STATE}/images.tsv"
run rollback --yes > "${TMP_DIR}/rollback.log" || { cat "${TMP_DIR}/rollback.log"; fail "rollback failed"; }
[[ "$(snapshot)" == "${before}" ]] || { diff <(echo "${before}") <(snapshot) >&2 || true; fail "rollback did not restore the site"; }
[[ "$(awk -F'\t' '$1 == "dts-platform:1.0.0" { print $2 }' "${STATE}/images.tsv")" == sha256:old-platform ]] ||
  fail "old image tag not restored"
grep -q 'docker load -i .*/rollback/.*/images/dts-platform_1.0.0.tar' "${STATE}/docker.log" || fail "pruned old image not loaded from the export"
grep -q ' rollback t1 ' "${TARGET}/.dts-patch-history" || fail "rollback not recorded"
run rollback --yes >/dev/null 2>&1 && fail "second rollback of the same backup accepted"
run check >/dev/null 2>&1 && fail "check passed after rollback"

echo "PASS: dts patch upgrade"
