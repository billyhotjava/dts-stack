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
    restart: unless-stopped
  dts-proxy:
    image: traefik:v3.5.2
    restart: unless-stopped
  dts-dbt-runtime-init:
    image: ${IMAGE_DTS_PLATFORM:?Set IMAGE_DTS_PLATFORM}
    restart: "no"
  dts-admin:
    image: dts-admin:1.0.0
    restart: unless-stopped
  dts-platform:
    image: ${IMAGE_DTS_PLATFORM:?Set IMAGE_DTS_PLATFORM}
    restart: unless-stopped
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:?Set IMAGE_DTS_INGESTION}
    restart: unless-stopped
    environment:
      DTS_ADDAX_IMAGE: ${IMAGE_ADDAX:-dts-addax:6.3.0}
  dts-airflow-scheduler:
    image: ${IMAGE_AIRFLOW}
    restart: unless-stopped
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
    restart: unless-stopped
  dts-proxy:
    image: traefik:v3.5.2
    restart: unless-stopped
  dts-dbt-runtime-init:
    image: ${IMAGE_DTS_PLATFORM:?Set IMAGE_DTS_PLATFORM}
    restart: "no"
  dts-admin:
    image: dts-admin:1.0.0
    restart: unless-stopped
    environment:
      DTS_ADMIN_TO_INGESTION_TOKEN: ${DTS_ADMIN_TO_INGESTION_TOKEN:-}
  dts-platform:
    image: ${IMAGE_DTS_PLATFORM:?Set IMAGE_DTS_PLATFORM}
    restart: unless-stopped
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:?Set IMAGE_DTS_INGESTION}
    restart: unless-stopped
    environment:
      DTS_ADDAX_IMAGE: ${IMAGE_ADDAX:-dts-addax:6.3.0}
      DTS_ADMIN_TO_INGESTION_TOKEN: ${DTS_ADMIN_TO_INGESTION_TOKEN:-}
  dts-airflow-scheduler:
    image: ${IMAGE_AIRFLOW}
    restart: unless-stopped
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
# docker save 的老格式：<层>/layer.tar，配置文件名是自身的 sha256，rootfs.diff_ids 是各层的 sha256。
make_layered_tar() { # 文件 标签 层内容 [实际写入的层内容，用来模拟损坏]
  local dir="${TMP_DIR}/img-$RANDOM" diff config
  mkdir -p "${dir}/l1"
  printf '%s' "$3" > "${dir}/l1/layer.tar"
  diff="$(sha256sum "${dir}/l1/layer.tar" | cut -c1-64)"
  printf '{"config":{"Labels":{"org.opencontainers.image.revision":"3688f7c24ef584ff0260a4c9e3fa92cdec8a8e5e","com.yuzhi.dts.build.timestamp":"20261123060014"}},"rootfs":{"type":"layers","diff_ids":["sha256:%s"]}}' "${diff}" > "${dir}/config"
  config="$(sha256sum "${dir}/config" | cut -c1-64).json"
  mv "${dir}/config" "${dir}/${config}"
  printf '[{"Config":"%s","RepoTags":["%s"],"Layers":["l1/layer.tar"]}]' "${config}" "$2" > "${dir}/manifest.json"
  if [[ -n "${4:-}" ]]; then printf '%s' "$4" > "${dir}/l1/layer.tar"; fi
  tar -cf "$1" -C "${dir}" manifest.json "${config}" l1
}
make_layered_tar "${TMP_DIR}/dts-platform.tar" dts-platform:1.0.0 "platform layer v2"
make_image_tar "${TMP_DIR}/dts-addax.tar" dts-addax:6.3.9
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
grep -q '  images/' "${PKG}/SHA256SUMS" && fail "site-supplied image archives must not be pinned"
mv "${PKG}/images/dts-platform.tar" "${PKG}/images/platform rebuilt.tar"
mv "${PKG}/images/dts-addax.tar" "${TMP_DIR}/generated-addax.tar"
make_image_tar "${PKG}/images/new-addax.tar" dts-addax:6.4.0
# 现场旧清单可能仍列出已更名或已删除的镜像。
printf '%064x  images/dts-addax.tar\n' 0 >> "${PKG}/SHA256SUMS"

# ---------- 模拟现场 ----------
TARGET="${TMP_DIR}/site"
BACKUP="${TMP_DIR}/backup"
STATE="${TMP_DIR}/docker-state"
mkdir -p "${TARGET}/bin" "${TARGET}/services/dts-airflow/extra/dts_runtime" "${TARGET}/services/dts-dbt/macros" "${STATE}/docker-root"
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
IMAGE_TRINO=trinodb/trino:451
EOF
chmod 600 "${TARGET}/.env"
printf 'IMAGE_ADDAX=dts-addax:6.3.0\nIMAGE_DTS_PLATFORM=dts-platform:1.0.0\n' > "${TARGET}/imgversion.conf"
cat > "${TARGET}/docker-compose.legacy.yml" <<'EOF'
services:
  dts-pg:
    image: postgres:17.6
    restart: unless-stopped
  dts-proxy:
    image: traefik:v3.5.2
    restart: unless-stopped
  dts-dbt-runtime-init:
    image: ${IMAGE_DTS_PLATFORM:?Set IMAGE_DTS_PLATFORM}
    restart: "no"
  dts-admin:
    image: dts-admin:1.0.0
    restart: unless-stopped
  dts-platform:
    image: ${IMAGE_DTS_PLATFORM:?Set IMAGE_DTS_PLATFORM}
    restart: unless-stopped
  dts-ingestion:
    image: ${IMAGE_DTS_INGESTION:?Set IMAGE_DTS_INGESTION}
    restart: unless-stopped
    environment:
      DTS_ADDAX_IMAGE: ${IMAGE_ADDAX:-dts-addax:6.3.0}
  dts-airflow-scheduler:
    image: ${IMAGE_AIRFLOW}
    restart: unless-stopped
volumes:
  data:
EOF
printf '%s\t%s\n' dts-platform:1.0.0 sha256:old-platform dts-addax:6.3.0 sha256:old-addax postgres:17.6 sha256:old-pg \
  dts-admin:1.0.0 sha256:old-admin dts-ingestion:1.0.0 sha256:old-ingestion dts-airflow-om:2.9.3-om sha256:old-airflow \
  traefik:v3.5.2 sha256:old-proxy dts-addax:6.4.0 sha256:cached-addax > "${STATE}/images.tsv"

FAKE_BIN="${TMP_DIR}/bin"
mkdir -p "${FAKE_BIN}"
# 容器 ID 为 c_<服务>_<代数>；containers.tsv：服务 代数 镜像ID 凭据。down 中的服务处于停止状态。
cat > "${FAKE_BIN}/docker" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
S="${DTS_FAKE_STATE}"
echo "docker $*" >> "$S/docker.log"
lookup() { awk -F'\t' -v k="$1" '$1 == k || $2 == k { print $2; exit }' "$S/images.tsv"; }
set_tag() { { grep -v "^$1	" "$S/images.tsv" || true; printf '%s\t%s\n' "$1" "$2"; } > "$S/images.tsv.n"; mv "$S/images.tsv.n" "$S/images.tsv"; }
service_of() { local c="${1#c_}"; echo "${c%_*}"; }
case "$1" in
  compose) exit 1 ;;
  info) echo "$S/docker-root" ;;
  image)
    [[ "$2" == inspect ]] || exit 2
    ref="${@: -1}"; id="$(lookup "$ref")"; [[ -n "$id" ]] || exit 1
    if [[ "${4:-}" == '{{.Size}}' ]]; then echo 1048576; else echo "$id"; fi ;;
  tag) id="$(lookup "$2")"; [[ -n "$id" ]] || exit 1; set_tag "$3" "$id" ;;
  save) # 假导出：记下标签和镜像 ID
    [[ "$2" == -o ]] || exit 2
    [[ "${DTS_FAKE_SAVE_FAIL:-}" != "$4" ]] || { echo "simulated docker save failure" >&2; exit 1; }
    id="$(lookup "$4")"; [[ -n "$id" ]] || exit 1
    printf 'fake-save\t%s\t%s\n' "$4" "$id" > "$3" ;;
  load)
    if [[ "$(head -c 9 "$3")" == fake-save ]]; then
      IFS=$'\t' read -r _ tag id < "$3"; set_tag "$tag" "$id"; exit 0
    fi
    [[ -z "${DTS_FAKE_LOAD_FAIL:-}" ]] || { echo "Error processing tar file: unexpected EOF" >&2; exit 1; }
    for tag in $(tar -xOf "$3" manifest.json | grep -o '"RepoTags":\[[^]]*\]' | grep -o '"[^"]*"' | tr -d '"' | grep -v RepoTags); do
      set_tag "$tag" "sha256:new-${tag//[:\/]/-}"
    done ;;
  inspect)
    svc="$(service_of "$4")"
    down=false; grep -qx "$svc" "$S/down" 2>/dev/null && down=true
    case "$3" in
      '{{.Image}}') awk -F'\t' -v s="$svc" '$1 == s { print $3 }' "$S/containers.tsv" ;;
      '{{.State.Status}} {{.State.ExitCode}}'*)
        if [[ "$svc" == dts-dbt-runtime-init ]]; then echo "exited 0 no"
        elif $down; then echo "exited 0 unless-stopped "
        elif grep -qx "$svc" "$S/abnormal" 2>/dev/null; then echo "restarting 1 unless-stopped unhealthy"
        else echo "running 0 unless-stopped healthy"; fi ;;
      *) if [[ "$svc" == dts-dbt-runtime-init ]]; then echo exited/0
         elif $down; then echo exited
         elif [[ " ${DTS_FAKE_STUCK:-} " == *" $svc "* ]]; then echo restarting
         else echo running/healthy; fi ;;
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
image_of() { config | awk -v s="  $1:" '$0 == s {f=1; next} /^  [a-z]/ {f=0} f && /^    image:/ {print $2}'; }
row() { awk -F'\t' -v s="$1" '$1 == s' "$S/containers.tsv"; }
case "$1" in
  config)
    if [[ "${2:-}" == --services ]]; then config | sed -n 's/^  \([a-z0-9-]*\):$/\1/p'
    elif [[ "${2:-}" == -q ]]; then config >/dev/null
    else config; fi ;;
  ps)
    svc="${@: -1}"; gen="$(row "$svc" | cut -f2)"
    if [[ -n "$gen" ]]; then echo "c_${svc}_${gen}"; fi ;;
  exec) row "$3" | cut -f4 ;;
  up)
    shift; force=false
    while [[ "${1:-}" == -* ]]; do [[ "$1" == --force-recreate ]] && force=true; shift; done
    services=("$@")
    (( ${#services[@]} )) || mapfile -t services < <(config | sed -n 's/^  \([a-z0-9-]*\):$/\1/p')
    for svc in "${services[@]}"; do
      id="$(awk -F'\t' -v k="$(image_of "$svc")" '$1 == k { print $2 }' "$S/images.tsv")"
      token=""
      if config | awk -v s="  $svc:" '$0 == s {f=1; next} /^  [a-z]/ {f=0} f' | grep DTS_ADMIN_TO_INGESTION_TOKEN >/dev/null; then
        token="${env[DTS_ADMIN_TO_INGESTION_TOKEN]:-}"
      fi
      IFS=$'\t' read -r _ gen old_id old_token <<< "$(row "$svc")"
      if $force || [[ "$id" != "${old_id:-}" || "$token" != "${old_token:-}" ]]; then
        { grep -v "^$svc	" "$S/containers.tsv" || true; printf '%s\t%s\t%s\t%s\n' "$svc" "$(( ${gen:-0} + 1 ))" "$id" "$token"; } > "$S/c.n"
        mv "$S/c.n" "$S/containers.tsv"
      fi
      if [[ -f "$S/down" ]]; then grep -vx "$svc" "$S/down" > "$S/d.n" || true; mv "$S/d.n" "$S/down"; fi
    done ;;
  restart) ;;
  *) exit 2 ;;
esac
EOF
chmod +x "${FAKE_BIN}/docker" "${FAKE_BIN}/docker-compose"
# 现场原有容器：第 0 代，使用旧镜像
printf '%s\t0\t%s\t\n' dts-pg sha256:old-pg dts-admin sha256:old-admin dts-platform sha256:old-platform \
  dts-ingestion sha256:old-ingestion dts-airflow-scheduler sha256:old-airflow dts-proxy sha256:old-proxy \
  dts-dbt-runtime-init sha256:old-platform > "${STATE}/containers.tsv"
SERVICES="dts-pg dts-admin dts-platform dts-ingestion dts-airflow-scheduler dts-proxy"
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
grep -q '重建：dts-admin dts-airflow-scheduler dts-dbt-runtime-init dts-ingestion dts-pg dts-platform' <<< "${plan_out}" || fail "unexpected recreate set: $(grep 重建 <<< "${plan_out}")"
grep -q '重启：无' <<< "${plan_out}" || fail "unexpected restart set: $(grep 重启 <<< "${plan_out}")"
grep -q 'will write marker' <<< "${plan_out}" || fail "step plan not shown"
grep -q 'DTS_NEW_FLAG' <<< "${plan_out}" || fail "env addition not shown"
grep -q 'LEGACY_STACK' <<< "$(grep -A3 '.env 新增键' <<< "${plan_out}")" && fail "existing env key must not be added"

grep -q '现场服务都在运行：只重建、重启受影响的服务' <<< "${plan_out}" || fail "plan misses running stack state"
grep -q '本次涉及的 3 个本机旧镜像导出' <<< "${plan_out}" || fail "plan misses image export: $(grep 导出 <<< "${plan_out}")"
grep -q '本机没有、不导出：trinodb/trino:451' <<< "${plan_out}" && fail "unrelated image included in backup inventory"
grep -q '\[通过\] platform rebuilt.tar' <<< "${plan_out}" || fail "image archive not checked"
grep -q 'dts-platform:1.0.0    来自 platform rebuilt.tar，提交/编译 3688f7c24ef5/20261123060014' <<< "${plan_out}" || fail "plan misses image build: $(grep 'dts-platform:1.0.0 ' <<< "${plan_out}")"
grep -q 'dts-addax:6.4.0    来自 new-addax.tar，提交/编译 -' <<< "${plan_out}" || fail "image without build labels not shown as -"
grep -q '加载新镜像约 0 MB → .*/docker-root' <<< "${plan_out}" || fail "plan misses space for loading images"
grep -q '两者在同一块盘上' <<< "${plan_out}" || fail "plan misses shared disk"

# 拷贝损坏的镜像归档在任何改动之前被发现
cp -a "${PKG}" "${TMP_DIR}/bad"
make_layered_tar "${TMP_DIR}/bad/images/platform rebuilt.tar" dts-platform:1.0.0 "platform layer v2" "platform layer v?"
if bash "${TMP_DIR}/bad/upgrade.sh" apply --yes --target "${TARGET}" --backup-root "${BACKUP}" > "${TMP_DIR}/corrupt.log" 2>&1; then
  fail "corrupted image archive applied"
fi
grep -q '镜像归档损坏：platform rebuilt.tar（l1/layer.tar 内容与校验值不符）' "${TMP_DIR}/corrupt.log" || { cat "${TMP_DIR}/corrupt.log"; fail "corruption not reported"; }
head -c 100 "${PKG}/images/platform rebuilt.tar" > "${TMP_DIR}/bad/images/platform rebuilt.tar"
bash "${TMP_DIR}/bad/upgrade.sh" plan --target "${TARGET}" --backup-root "${BACKUP}" > "${TMP_DIR}/corrupt.log" 2>&1 && fail "truncated image archive accepted"
grep -q '镜像归档损坏：platform rebuilt.tar' "${TMP_DIR}/corrupt.log" || fail "truncation not reported"
rm -rf "${TMP_DIR}/bad"
[[ -z "$(find "${PKG}" "${BACKUP}" -name '*.tar' -path '*/images/*' ! -path "${PKG}/images/*" 2>/dev/null)" ]] || fail "corrupted archive caused an image export"

cp -- "${PKG}/images/platform rebuilt.tar" "${PKG}/images/platform duplicate.tar"
if run plan > "${TMP_DIR}/duplicate.log" 2>&1; then fail "duplicate image accepted"; fi
grep -q '同一镜像的多个条目' "${TMP_DIR}/duplicate.log" || fail "duplicate image error missing"
rm -- "${PKG}/images/platform duplicate.tar"

mv "${PKG}/images" "${TMP_DIR}/plan-images"
plan_out="$(run plan)"
grep -q '镜像（0 个）' <<< "${plan_out}" || fail "missing images directory rejected"
grep -q '本次涉及的 0 个本机旧镜像' <<< "${plan_out}" || fail "missing images produced a backup list"
mv "${TMP_DIR}/plan-images" "${PKG}/images"
echo dts-airflow-scheduler > "${STATE}/abnormal"
grep -q '执行前已不正常的服务.*dts-airflow-scheduler(restarting)' <<< "$(run plan)" || fail "plan misses abnormal service"
rm "${STATE}/abnormal"

# 校验不通过时停在任何改动之前
cp -a "${PKG}" "${TMP_DIR}/bad"
echo tampered >> "${TMP_DIR}/bad/dts-stack/services/dts-airflow/extra/dts_runtime/op.py"
if bash "${TMP_DIR}/bad/upgrade.sh" apply --yes --target "${TARGET}" --backup-root "${BACKUP}" >/dev/null 2>&1; then
  fail "tampered package applied"
fi
rm -rf "${TMP_DIR}/bad"; cp -a "${PKG}" "${TMP_DIR}/bad"; echo x > "${TMP_DIR}/bad/dts-stack/extra.sh"
bash "${TMP_DIR}/bad/upgrade.sh" plan --target "${TARGET}" --backup-root "${BACKUP}" >/dev/null 2>&1 && fail "unlisted file accepted"
[[ "$(snapshot)" == "${before}" ]] || fail "failed apply changed the site"

# docker save 失败时，运行文件和镜像都不更新，也不能指向别的补丁备份。
: > "${STATE}/docker.log"
if DTS_FAKE_SAVE_FAIL=dts-platform:1.0.0 run apply --yes > "${TMP_DIR}/save-failed.log" 2>&1; then
  fail "apply succeeded although docker save failed"
fi
grep -q '备份失败，未加载补丁镜像' "${TMP_DIR}/save-failed.log" || fail "backup failure hint missing"
grep -q 'upgrade.sh rollback' "${TMP_DIR}/save-failed.log" && fail "failed backup suggested rollback"
[[ -z "$(find "${BACKUP}" -path '*/images/*' -type f 2>/dev/null)" ]] || fail "half-finished image export left behind: $(find "${BACKUP}" -path '*/images/*' -type f)"
grep -q '^docker load ' "${STATE}/docker.log" && fail "loaded images despite failed backup"
[[ ! -e "${BACKUP}/patch-last" && "$(snapshot)" == "${before}" ]] || fail "failed backup modified the site"

# apply 中途失败：给出回滚提示，rollback 恢复现场
if DTS_FAKE_LOAD_FAIL=1 run apply --yes > "${TMP_DIR}/failed.log" 2>&1; then fail "apply succeeded although docker load failed"; fi
grep -q '补丁在“加载镜像”这一步出错' "${TMP_DIR}/failed.log" || { cat "${TMP_DIR}/failed.log"; fail "failure hint missing"; }
[[ "$(grep -c '补丁在“加载镜像”这一步出错' "${TMP_DIR}/failed.log")" == 1 ]] || fail "failure hint printed more than once"
[[ ! -d "${BACKUP}/.patch.lock" ]] || fail "lock left behind after failure"
run rollback --yes > "${TMP_DIR}/rollback-failed.log" || { cat "${TMP_DIR}/rollback-failed.log"; fail "rollback after failure failed"; }
[[ "$(snapshot)" == "${before}" ]] || fail "rollback after failed apply did not restore the site"

# apply：按现场做法先停全部服务（备份数据库）再执行，完成后启动全部服务
printf '%s\n' ${SERVICES} > "${STATE}/down"
: > "${STATE}/docker.log"
plan_out="$(run plan)"
grep -q '现场有 6 个常驻服务已停止或容器不存在' <<< "${plan_out}" || fail "plan misses stopped stack"
# stop.sh 的 compose down 会移除容器。数据库等常驻服务仍需完整启动。
: > "${STATE}/containers.tsv"
rm "${STATE}/down"
plan_out="$(run plan)"
grep -q '现场有 6 个常驻服务已停止或容器不存在' <<< "${plan_out}" || fail "plan misses stack removed by compose down"
# 有服务到超时还没就绪：内容已全部更新，提示先看日志、再 check，不当作补丁出错。
if DTS_FAKE_STUCK=dts-proxy run apply --yes > "${TMP_DIR}/apply.log" 2>&1; then fail "apply ignored a service that never became ready"; fi
grep -q '\[未就绪\] 补丁内容已全部更新' "${TMP_DIR}/apply.log" || { cat "${TMP_DIR}/apply.log"; fail "not-ready hint missing"; }
grep -q '仍未就绪： dts-proxy(restarting)' "${TMP_DIR}/apply.log" || fail "pending service not named"
grep -q 'upgrade.sh check' "${TMP_DIR}/apply.log" || fail "check not suggested after timeout"
grep -q '补丁在“' "${TMP_DIR}/apply.log" && fail "slow start reported as a failed apply step"
grep -q '最多 5 秒' "${TMP_DIR}/apply.log" || fail "timeout override ignored"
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
[[ "$(awk -F'\t' '$1 == "dts-admin" { print $4 }' "${STATE}/containers.tsv")" == "${token}" ]] || fail "dts-admin not recreated with the token"
# 只导出本次镜像仓库涉及的标签；会被同名覆盖的另打 rollback 标签
last="$(cat "${BACKUP}/patch-last")"
saved_dir="${last}/images"
[[ "${last}" == "${BACKUP}/$(date +%Y%m%d)/patch-t1-"* ]] || fail "backup not under the day directory: ${last}"
[[ ! -e "${PKG}/rollback" ]] || fail "old images exported into the patch directory"
[[ "$(cd "${saved_dir}" && ls | tr '\n' ' ')" == "dts-addax%3A6.3.0.tar dts-addax%3A6.4.0.tar dts-platform%3A1.0.0.tar " ]] ||
  fail "unexpected image export: $(ls "${saved_dir}")"
[[ "$(cut -f3 "${saved_dir}/dts-platform%3A1.0.0.tar")" == sha256:old-platform ]] || fail "old platform image not exported"
[[ "$(cut -f3 "${saved_dir}/dts-addax%3A6.3.0.tar")" == sha256:old-addax ]] || fail "previous tag was not exported"
[[ "$(cut -f3 "${saved_dir}/dts-addax%3A6.4.0.tar")" == sha256:cached-addax ]] || fail "pre-existing unreferenced incoming tag was not exported"
grep -q '^docker save .*postgres:17.6' "${STATE}/docker.log" && fail "unrelated image was exported"
grep -q 'docker tag sha256:old-platform dts-platform:rollback-' "${STATE}/docker.log" || fail "rollback tag missing"
grep -q 'docker tag sha256:old-pg' "${STATE}/docker.log" && fail "unchanged image must not get a rollback tag"
bash "${PKG}/upgrade.sh" plan --target "${TARGET}" --backup-root "${BACKUP}" >/dev/null || fail "exported images broke package verification"
# 从 compose down 恢复时，一次 up 即可重建所有容器。
grep -qx 'compose -f docker-compose.legacy.yml up -d' "${STATE}/docker.log" || fail "whole stack not started: $(grep ' up ' "${STATE}/docker.log")"
grep -q ' --force-recreate ' "${STATE}/docker.log" && fail "new containers must not be recreated a second time"
grep -q '^dts-proxy' "${STATE}/containers.tsv" || fail "unchanged service was not started"
grep -q ' restart ' "${STATE}/docker.log" && fail "nothing should be only restarted"
grep -q ' apply t1 ' "${TARGET}/.dts-patch-history" || fail "history not written"
grep -q ' images=dts-platform:1.0.0@3688f7c24ef5/20261123060014,dts-addax:6.4.0@-$' "${TARGET}/.dts-patch-history" ||
  grep -q ' images=dts-addax:6.4.0@-,dts-platform:1.0.0@3688f7c24ef5/20261123060014$' "${TARGET}/.dts-patch-history" ||
  fail "installed images not recorded: $(tail -n 1 "${TARGET}/.dts-patch-history")"
grep -q "$(printf 'dts-platform:1.0.0\t3688f7c24ef5/20261123060014\tplatform rebuilt.tar')" "$(cat "${BACKUP}/patch-last")/images.installed" ||
  fail "images.installed missing build info"
[[ ! -d "${BACKUP}/.patch.lock" ]] || fail "lock left behind"

# 镜像投放目录变化后，check 和 rollback 仍按实际升级记录工作。
mv "${PKG}/images" "${TMP_DIR}/applied-images"
mkdir "${PKG}/images"
echo incomplete > "${PKG}/images/next-upload.tar"
run check > "${TMP_DIR}/check.log" || { cat "${TMP_DIR}/check.log"; fail "check failed after apply"; }
grep -q 'dts-platform 使用新镜像' "${TMP_DIR}/check.log" || fail "check did not verify running image"
grep -q 'dts-admin 与 dts-ingestion 使用同一份 DTS_ADMIN_TO_INGESTION_TOKEN' "${TMP_DIR}/check.log" || fail "token check missing"
grep -q 'dts-airflow-scheduler: running' "${TMP_DIR}/check.log" || fail "check skipped a service recreated by apply"
grep -q 'dts-dbt-runtime-init: exited/0' "${TMP_DIR}/check.log" || fail "successful one-shot service treated as failure"
grep -q 'dts-proxy: running' "${TMP_DIR}/check.log" || fail "check skipped an unchanged service started by apply"

# rollback 恢复到 apply 之前；本机旧镜像被清理时从补丁目录中的导出文件加载
grep -v 'sha256:old-platform' "${STATE}/images.tsv" > "${STATE}/images.tsv.n"; mv "${STATE}/images.tsv.n" "${STATE}/images.tsv"
: > "${STATE}/docker.log"
run rollback --yes > "${TMP_DIR}/rollback.log" || { cat "${TMP_DIR}/rollback.log"; fail "rollback failed"; }
[[ "$(snapshot)" == "${before}" ]] || { diff <(echo "${before}") <(snapshot) >&2 || true; fail "rollback did not restore the site"; }
[[ "$(awk -F'\t' '$1 == "dts-platform:1.0.0" { print $2 }' "${STATE}/images.tsv")" == sha256:old-platform ]] ||
  fail "old image tag not restored"
grep -q "docker load -i ${BACKUP}/.*/images/dts-platform%3A1.0.0.tar" "${STATE}/docker.log" || fail "pruned old image not loaded from the export"
grep -q ' rollback t1 ' "${TARGET}/.dts-patch-history" || fail "rollback not recorded"
# 服务都在运行时只重建受影响的服务，不启动全部
grep -qx 'compose -f docker-compose.legacy.yml up -d --no-deps --force-recreate dts-admin dts-airflow-scheduler dts-dbt-runtime-init dts-ingestion dts-pg dts-platform' "${STATE}/docker.log" ||
  fail "rollback recreate call missing: $(grep ' up ' "${STATE}/docker.log")"
grep -qx 'compose -f docker-compose.legacy.yml up -d' "${STATE}/docker.log" && fail "running stack must not be fully restarted"
run rollback --yes >/dev/null 2>&1 && fail "second rollback of the same backup accepted"
rm -- "${PKG}/images/next-upload.tar"
rmdir "${PKG}/images"
mv "${TMP_DIR}/applied-images" "${PKG}/images"
run check >/dev/null 2>&1 && fail "check passed after rollback"

echo "PASS: dts patch upgrade"
