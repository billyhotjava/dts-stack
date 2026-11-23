#!/usr/bin/env bash
# DTS 补丁升级。包内每个子目录对应一种动作，有才执行：
#   images/*.tar  现场投放 Docker 镜像；读取归档标签，更新 .env / imgversion.conf，重建相关服务
#   dts-stack/    本次改动的运行文件，路径对应部署目录，逐个覆盖
#   remove.list   本次要删除的旧文件（相对部署目录）
#   env.add       .env 需要新增的键（只加不改）
#   steps/*.sh    本次专用处理，按文件名顺序执行，参数为 plan|apply|check|rollback
#   tools/        手工排障脚本，不自动执行
# 升级前备份镜像和运行文件。停服升级后启动整套服务，在线升级只处理受影响的服务。
# -E：函数内的失败也触发 apply 的失败提示。
set -eEuo pipefail

PKG=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
TARGET=/data/dts-stack
BACKUP_ROOT=/data/dtsbackup/stack
ASSUME_YES=false
ROLLBACK_FROM=""
# 等待服务就绪的秒数。整栈启动（停服后执行）默认 1800，只重建受影响的服务默认 600。
READY_TIMEOUT="${DTS_PATCH_READY_TIMEOUT:-}"

say() { printf '\n==== %s\n' "$*"; }
ok() { printf '  [通过] %s\n' "$*"; }
info() { printf '  %s\n' "$*"; }
warn() { printf '  [提示] %s\n' "$*"; }
bad() { printf '  [不通过] %s\n' "$*"; FAILED=$((FAILED + 1)); }
die() { printf '\n[停止] %s\n' "$*" >&2; exit 1; }
FAILED=0

usage() {
  cat <<'EOF'
用法（在补丁目录执行，需要 root）：
  bash upgrade.sh plan       列出将要做的改动，不改动现场
  bash upgrade.sh apply      备份后执行补丁（加 --yes 跳过确认）
  bash upgrade.sh check      检查补丁是否已生效
  bash upgrade.sh rollback   恢复到最近一次 apply 之前（--from <备份目录> 指定某一次）
可选参数：--target <部署目录，默认 /data/dts-stack>  --backup-root <默认 /data/dtsbackup/stack>
EOF
}

# ---------- 包内容 ----------

# patch.conf：NAME 是补丁名（备份目录、check、rollback 都按它对应）；FROM/TO 是 dts-stack/ 运行文件的
# 起止版本，不代表镜像。镜像以 images/ 中的 tar 为准，实际装入的版本写进 .dts-patch-history 的 images=。
conf_get() { sed -n "s/^$1=//p" "$PKG/patch.conf" | head -n 1; }

safe_rel() {
  [[ -n "$1" && "$1" != /* && "$1" != *$'\r'* && "$1" != *\\* ]] || return 1
  case "/$1/" in */../*|*/./*|*//*) return 1 ;; esac
}

# 部署目录内路径的每一级都不能是符号链接，防止写到部署目录以外。
no_symlink_under_target() {
  local rel="$1" current="$TARGET" part
  local -a parts=()
  IFS=/ read -r -a parts <<< "$rel"
  for part in "${parts[@]}"; do
    current="$current/$part"
    [[ ! -L "$current" ]] || return 1
  done
}

verify_package() {
  [[ -f "$PKG/SHA256SUMS" && -f "$PKG/patch.conf" ]] || die "补丁目录不完整：缺少 SHA256SUMS 或 patch.conf"
  # images/ 由现场投放；rollback/ 是早期版本放旧镜像备份的位置。旧清单里的镜像条目也不参与校验。
  [[ -z "$(find "$PKG" -path "$PKG/rollback" -prune -o -type l -print -quit)" ]] || die "补丁目录中不允许有符号链接"
  (cd "$PKG" && sed -E '/^[[:xdigit:]]{64} [ *](\.\/)?images\//d' SHA256SUMS | sha256sum --quiet --strict -c -) ||
    die "补丁文件校验失败，请重新拷贝补丁包"
  local unlisted
  unlisted=$(comm -23 <(cd "$PKG" && find . \( -path ./rollback -o -path ./images \) -prune -o \
    -type f ! -path ./SHA256SUMS -printf '%P\n' | LC_ALL=C sort) \
    <(sed -E 's/^[[:xdigit:]]{64}  //' "$PKG/SHA256SUMS" | LC_ALL=C sort))
  [[ -z "$unlisted" ]] || die "补丁目录中有未登记的文件：$(echo "$unlisted" | head -n 3 | tr '\n' ' ')"
}

load_package() {
  NAME=$(conf_get NAME)
  FROM=$(conf_get FROM)
  TO=$(conf_get TO)
  [[ -n "$NAME" && -n "$TO" ]] || die "patch.conf 缺少 NAME 或 TO"
  PKG_FILES=()
  if [[ -d "$PKG/dts-stack" ]]; then
    mapfile -t PKG_FILES < <(cd "$PKG/dts-stack" && find . -type f -printf '%P\n' | LC_ALL=C sort)
  fi
  REMOVE_FILES=()
  if [[ -f "$PKG/remove.list" ]]; then
    mapfile -t REMOVE_FILES < <(grep -v -e '^[[:space:]]*$' -e '^#' "$PKG/remove.list" || true)
  fi
  local rel
  declare -gA IN_PKG=()
  for rel in "${PKG_FILES[@]}"; do
    safe_rel "$rel" || die "dts-stack/ 中有不安全的路径：$rel"
    IN_PKG["$rel"]=1
  done
  for rel in "${REMOVE_FILES[@]}"; do
    safe_rel "$rel" || die "remove.list 中有不安全的路径：$rel"
    [[ -z "${IN_PKG[$rel]:-}" ]] || die "同一文件既要覆盖又要删除：$rel"
  done
  STEPS=()
  if [[ -d "$PKG/steps" ]]; then
    mapfile -t STEPS < <(find "$PKG/steps" -maxdepth 1 -type f -name '*.sh' -printf '%f\n' | LC_ALL=C sort)
  fi
}

# 镜像归档内 manifest.json 的 RepoTags。
tar_tags() {
  if command -v python3 >/dev/null 2>&1; then
    python3 - "$1" <<'PY'
import json, sys, tarfile
try:
    with tarfile.open(sys.argv[1]) as archive:
        member = next(m for m in archive.getmembers() if m.name.lstrip("./") == "manifest.json")
        for item in json.load(archive.extractfile(member)):
            for tag in item.get("RepoTags") or []:
                print(tag)
except (tarfile.TarError, OSError, ValueError, StopIteration, EOFError) as error:
    sys.stderr.write("  %s\n" % (error if not isinstance(error, StopIteration) else "缺少 manifest.json"))
    sys.exit(1)
PY
  else
    tar -xOf "$1" manifest.json | grep -o '"RepoTags":\[[^]]*\]' | grep -o '"[^"]*"' | tr -d '"' | grep -v '^RepoTags$'
  fi
}

# 每行 "标签 提交号 编译时间"，取自镜像配置中的 org.opencontainers.image.revision 和
# com.yuzhi.dts.build.timestamp 标签；没有这些标签（例如第三方镜像）时为 "-"。
tar_build_info() {
  command -v python3 >/dev/null 2>&1 || return 0
  python3 - "$1" <<'PY'
import json, sys, tarfile
try:
    with tarfile.open(sys.argv[1]) as archive:
        members = {m.name.lstrip("./"): m for m in archive.getmembers()}
        for item in json.load(archive.extractfile(members["manifest.json"])):
            config = json.load(archive.extractfile(members[item["Config"]]))
            labels = (config.get("config") or {}).get("Labels") or {}
            revision = labels.get("org.opencontainers.image.revision") or "-"
            built = labels.get("com.yuzhi.dts.build.timestamp") or "-"
            for tag in item.get("RepoTags") or []:
                print(tag, revision, built)
except (tarfile.TarError, OSError, ValueError, KeyError, EOFError) as error:
    sys.stderr.write("  %s\n" % error)
    sys.exit(1)
PY
}

repo_of() {
  local last="${1##*/}"
  if [[ "$last" == *:* ]]; then printf '%s\n' "${1%:*}"; else printf '%s\n' "$1"; fi
}

load_image_tags() { # check 可传入该次 apply 记录的标签清单
  IMAGE_TARS=()
  IMAGE_TAGS=()
  declare -gA TAG_OF_REPO=() BUILD_OF_TAG=() TAR_OF_TAG=()
  local tar tag tags repo revision built builds
  if [[ $# -gt 0 ]]; then
    mapfile -t IMAGE_TAGS < "$1"
  else
    for tar in "$PKG"/images/*.tar; do
      [[ -f "$tar" ]] || continue
      tags=$(tar_tags "$tar") || die "镜像归档损坏：${tar##*/}（读不出镜像清单）。请重新拷贝该文件，现场没有任何改动"
      [[ -n "$tags" ]] || die "镜像归档没有标签：${tar##*/}"
      IMAGE_TARS+=("$tar")
      while IFS= read -r tag; do IMAGE_TAGS+=("$tag"); TAR_OF_TAG["$tag"]="${tar##*/}"; done <<< "$tags"
      builds=$(tar_build_info "$tar") || die "镜像归档损坏：${tar##*/}（读不出镜像配置）。请重新拷贝该文件，现场没有任何改动"
      while read -r tag revision built; do
        if [[ -n "$tag" ]]; then BUILD_OF_TAG["$tag"]="$revision $built"; fi
      done <<< "$builds"
    done
  fi
  for tag in "${IMAGE_TAGS[@]}"; do
    repo=$(repo_of "$tag")
    [[ -n "$repo" ]] || die "镜像归档含有空标签"
    if [[ -n "${TAG_OF_REPO[$repo]:-}" ]]; then
      die "images/ 含有同一镜像的多个条目：${TAG_OF_REPO[$repo]} 和 $tag。每个镜像仓库只保留一个要升级的标签。"
    fi
    TAG_OF_REPO["$repo"]="$tag"
  done
}

# 完整读取镜像归档，按配置中的层校验值核对每一层，在任何改动之前发现拷贝损坏的 tar。
verify_image_archives() {
  (( ${#IMAGE_TARS[@]} )) || return 0
  say "检查镜像归档"
  local tar result
  for tar in "${IMAGE_TARS[@]}"; do
    if command -v python3 >/dev/null 2>&1; then
      result=$(python3 - "$tar" <<'PY'
import hashlib, json, re, sys, tarfile

def fail(message):
    print(message)
    sys.exit(1)

try:
    archive = tarfile.open(sys.argv[1])
    members = {m.name.lstrip("./"): m for m in archive.getmembers()}

    def sha256(name):
        stream = archive.extractfile(members[name]) if name in members else None
        if stream is None:
            fail("缺少 " + name)
        digest = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            digest.update(chunk)
        return digest.hexdigest()

    def digest_in_name(name):  # blobs/sha256/<值> 或 <值>.json
        match = re.search(r"(?:^|/)([0-9a-f]{64})(?:\.json)?$", name)
        return match.group(1) if match else None

    if "manifest.json" not in members:
        fail("缺少 manifest.json")
    for item in json.load(archive.extractfile(members["manifest.json"])):
        config_name = item["Config"]
        expected = digest_in_name(config_name)
        if expected and sha256(config_name) != expected:
            fail(config_name + " 内容与校验值不符")
        config = json.load(archive.extractfile(members[config_name]))
        diff_ids = [d.split(":", 1)[-1] for d in (config.get("rootfs") or {}).get("diff_ids") or []]
        layers = item.get("Layers") or []
        if diff_ids and len(diff_ids) != len(layers):
            fail("层数与镜像配置不符")
        for index, layer in enumerate(layers):
            expected = digest_in_name(layer) or (diff_ids[index] if diff_ids else None)
            if expected and sha256(layer) != expected:
                fail(layer + " 内容与校验值不符")
except (tarfile.TarError, OSError, ValueError, KeyError, EOFError) as error:
    fail("无法读取：%s" % error)
PY
      ) || die "镜像归档损坏：${tar##*/}（$result）。请重新拷贝该文件，现场没有任何改动"
    else
      tar -tf "$tar" >/dev/null || die "镜像归档损坏：${tar##*/}。请重新拷贝该文件，现场没有任何改动"
    fi
    ok "${tar##*/}"
  done
}

# "提交号前 12 位/编译时间"，没有编译标签时为 "-"。
build_of() {
  local revision=- built=-
  if [[ -n "${BUILD_OF_TAG[$1]:-}" ]]; then read -r revision built <<< "${BUILD_OF_TAG[$1]}"; fi
  if [[ "$revision" == - && "$built" == - ]]; then echo -; else echo "${revision:0:12}/$built"; fi
}

# ---------- 部署目录与 compose ----------

env_value() { [[ -f "$1" ]] && sed -n "s/^$2=//p" "$1" | head -n 1 | tr -d '\r' || true; }

detect_compose() {
  [[ -f "$TARGET/.env" ]] || die "$TARGET 下没有 .env"
  local legacy mode
  legacy=$(env_value "$TARGET/.env" LEGACY_STACK)
  mode=$(env_value "$TARGET/.env" DEPLOY_MODE)
  if [[ "$legacy" == true ]]; then
    COMPOSE_FILE=docker-compose.legacy.yml
  else
    case "$mode" in
      app|single|images|"") COMPOSE_FILE=docker-compose-app.yml ;;
      *) die "不支持的部署模式 DEPLOY_MODE=$mode（补丁只用于现场部署）" ;;
    esac
    [[ ! -d "$TARGET/.local/runtime/services" ]] || die "这是开发环境目录，补丁只用于现场部署"
  fi
  [[ -f "$TARGET/$COMPOSE_FILE" ]] || die "$TARGET 下没有 $COMPOSE_FILE"
  # 与 start.sh 选用同一个 compose 命令。
  if docker compose version >/dev/null 2>&1; then
    COMPOSE_CMD=(docker compose)
  elif command -v docker-compose >/dev/null 2>&1; then
    COMPOSE_CMD=(docker-compose)
    # 现场 docker-compose 1.x 跑在 python3.7 上，每次调用都打印 cryptography 弃用警告。
    export PYTHONWARNINGS=ignore
  else
    die "没有 docker compose 或 docker-compose"
  fi
}

compose() {
  (
    cd "$TARGET"
    export DTS_DBT_HOST_PROJECT_DIR="${DTS_DBT_HOST_PROJECT_DIR:-$TARGET/services/dts-dbt}"
    export STACK_ROOT="${STACK_ROOT:-$TARGET}"
    "${COMPOSE_CMD[@]}" -f "$COMPOSE_FILE" "$@"
  )
}

# 用指定的 compose 文件和 env 文件解析配置，不改动现场。
compose_config_with() { # compose 文件 env 文件
  (
    cd "$TARGET"
    export DTS_DBT_HOST_PROJECT_DIR="${DTS_DBT_HOST_PROJECT_DIR:-$TARGET/services/dts-dbt}"
    export STACK_ROOT="${STACK_ROOT:-$TARGET}"
    "${COMPOSE_CMD[@]}" --project-directory "$TARGET" --env-file "$2" -f "$1" config
  )
}

# 每行 "服务 摘要"：解析后每个服务配置的摘要，用来找出 compose 文件改动影响的服务。
service_digests() { # compose 文件 env 文件
  local config service body
  config=$(compose_config_with "$1" "$2") || return 1
  awk '
    /^services:/ { in_services = 1; next }
    in_services && /^[^ ]/ { in_services = 0 }
    in_services && /^  [A-Za-z0-9_.-]+:[[:space:]]*$/ { service = $1; sub(/:$/, "", service); order[++n] = service; next }
    in_services && service != "" { body[service] = body[service] $0 "\001" }
    END { for (i = 1; i <= n; i++) print order[i] "\t" body[order[i]] }' <<< "$config" |
    while IFS=$'\t' read -r service body; do
      printf '%s %s\n' "$service" "$(printf '%s' "$body" | sha256sum | cut -c1-64)"
    done
}

# 每行 "服务 镜像"，取自 compose 解析后的配置。
service_images() {
  compose config | awk '
    /^services:/ { in_services = 1; next }
    in_services && /^[^ ]/ { in_services = 0 }
    in_services && /^  [A-Za-z0-9_.-]+:[[:space:]]*$/ { service = $1; sub(/:$/, "", service) }
    in_services && /^    image:/ { image = $2; gsub(/["\047]/, "", image); print service, image }'
}

# compose 文件中引用了这些变量的服务。
services_using_vars() {
  [[ $# -gt 0 ]] || return 0
  awk -v keys="$*" '
    BEGIN { n = split(keys, list, " ") }
    /^services:/ { in_services = 1; next }
    in_services && /^[^ #]/ { in_services = 0 }
    in_services && /^  [A-Za-z0-9_.-]+:[[:space:]]*$/ { service = $1; sub(/:$/, "", service); next }
    in_services && service != "" {
      for (i = 1; i <= n; i++) if (index($0, "${" list[i]) || index($0, "$" list[i])) print service
    }' "$TARGET/$COMPOSE_FILE" | LC_ALL=C sort -u
}

# 运行文件变动后需要重启的服务。
services_for_file() {
  case "$1" in
    services/dts-airflow/*) printf '%s\n' dts-airflow-scheduler dts-airflow-webserver dts-airflow-triggerer ;;
    # 平台启动时用新的平台宏重新生成调度任务的部署包。
    services/dts-dbt/macros/dts_platform/*) printf '%s\n' dts-platform ;;
  esac
}

step_services() { sed -n 's/^# services:[[:space:]]*//p' "$PKG/steps/$1" | head -n 1; }

# 每行 "文件 键 旧值 新值"。
image_env_changes() {
  local file key value tag
  for file in .env imgversion.conf; do
    [[ -f "$TARGET/$file" ]] || continue
    while IFS='=' read -r key value; do
      value="${value%$'\r'}"
      tag="${TAG_OF_REPO[$(repo_of "$value")]:-}"
      if [[ -n "$tag" && "$tag" != "$value" ]]; then printf '%s %s %s %s\n' "$file" "$key" "$value" "$tag"; fi
    done < <(grep -E '^IMAGE_[A-Z0-9_]+=' "$TARGET/$file" || true)
  done
  return 0
}

# env.add 中 .env 还没有的键，每行 "键=值"。
env_additions() {
  [[ -f "$PKG/env.add" ]] || return 0
  local line key
  while IFS= read -r line || [[ -n "$line" ]]; do
    if [[ -z "${line//[[:space:]]/}" || "$line" == \#* ]]; then continue; fi
    [[ "$line" =~ ^([A-Za-z_][A-Za-z0-9_]*)= ]] || die "env.add 格式错误：$line"
    key="${BASH_REMATCH[1]}"
    grep -q "^$key=" "$TARGET/.env" || printf '%s\n' "$line"
  done < "$PKG/env.add"
  return 0
}

compute_services() {
  local -A known=() recreate=() restart=()
  local service image rel key step
  while read -r service image; do
    known["$service"]=1
    if [[ -n "${TAG_OF_REPO[$(repo_of "$image")]:-}" ]]; then recreate["$service"]=1; fi
  done < <(service_images)
  # 补丁带来新的 compose 文件：配置有变化或新增的服务都要重建。
  if [[ -n "${IN_PKG[$COMPOSE_FILE]:-}" ]]; then
    local env_file before_digests after_digests digest
    local -A before=()
    env_file=$(mktemp)
    { cat "$TARGET/.env"; env_additions; } > "$env_file"
    before_digests=$(service_digests "$TARGET/$COMPOSE_FILE" "$env_file") ||
      { rm -f "$env_file"; die "现场的 $COMPOSE_FILE 无法解析"; }
    after_digests=$(service_digests "$PKG/dts-stack/$COMPOSE_FILE" "$env_file") ||
      { rm -f "$env_file"; die "补丁中的 $COMPOSE_FILE 用现场 .env 无法解析，请检查缺少的配置"; }
    rm -f "$env_file"
    while read -r service digest; do before["$service"]="$digest"; done <<< "$before_digests"
    while read -r service digest; do
      [[ -n "$service" ]] || continue
      known["$service"]=1
      if [[ "${before[$service]:-}" != "$digest" ]]; then recreate["$service"]=1; fi
    done <<< "$after_digests"
  fi
  local -a keys=()
  mapfile -t keys < <({ image_env_changes | awk '{print $2}'; env_additions | cut -d= -f1; } | LC_ALL=C sort -u)
  while read -r service; do
    if [[ -n "$service" ]]; then recreate["$service"]=1; fi
  done < <(services_using_vars "${keys[@]}")
  for step in "${STEPS[@]}"; do
    for service in $(step_services "$step"); do recreate["$service"]=1; done
  done
  for rel in "${PKG_FILES[@]}" "${REMOVE_FILES[@]}"; do
    # 现场已是补丁内容（或要删的文件已不在）就不必重启。
    if [[ -n "${IN_PKG[$rel]:-}" ]]; then
      if [[ -f "$TARGET/$rel" && "$(file_sha "$TARGET/$rel")" == "$(file_sha "$PKG/dts-stack/$rel")" ]]; then continue; fi
    elif [[ ! -e "$TARGET/$rel" ]]; then
      continue
    fi
    while read -r service; do
      if [[ -n "$service" && -z "${recreate[$service]:-}" ]]; then restart["$service"]=1; fi
    done < <(services_for_file "$rel")
  done
  RECREATE=()
  RESTART=()
  for service in $(printf '%s\n' "${!recreate[@]}" | LC_ALL=C sort); do
    [[ -n "${known[$service]:-}" ]] || die "补丁要重建的服务 $service 不在 $COMPOSE_FILE 中"
    RECREATE+=("$service")
  done
  for service in $(printf '%s\n' "${!restart[@]}" | LC_ALL=C sort); do
    if [[ -n "${known[$service]:-}" ]]; then RESTART+=("$service"); fi
  done
  return 0
}

container_state() {
  local id
  id=$(compose ps -a -q "$1" | sed -n '1p') || return 1
  [[ -n "$id" ]] || { echo missing; return; }
  docker inspect -f '{{.State.Status}}{{if eq .HostConfig.RestartPolicy.Name "no"}}{{if eq .State.Status "exited"}}/{{.State.ExitCode}}{{else}}/oneshot{{end}}{{else if .State.Health}}/{{.State.Health.Status}}{{end}}' "$id"
}

state_ready() { [[ "$1" == running || "$1" == running/healthy || "$1" == exited/0 ]]; }

wait_ready() { # 秒数 服务...
  local deadline=$((SECONDS + $1)) service state pending
  shift
  [[ $# -gt 0 ]] || return 0
  while :; do
    pending=""
    for service in "$@"; do
      state=$(container_state "$service") || return 1
      state_ready "$state" || pending+=" $service($state)"
    done
    [[ -z "$pending" ]] && return 0
    (( SECONDS < deadline )) || { info "仍未就绪：$pending"; return 1; }
    sleep 5
  done
}

run_step() { # 动作 步骤文件 备份目录
  DTS_TARGET="$TARGET" DTS_COMPOSE_FILE="$COMPOSE_FILE" DTS_COMPOSE_CMD="${COMPOSE_CMD[*]}" DTS_STEP_BACKUP="$3" \
    DTS_DBT_HOST_PROJECT_DIR="${DTS_DBT_HOST_PROJECT_DIR:-$TARGET/services/dts-dbt}" STACK_ROOT="${STACK_ROOT:-$TARGET}" \
    bash "$PKG/steps/$2" "$1"
}

require_root() {
  [[ $(id -u) -eq 0 || "${DTS_PATCH_ALLOW_NON_ROOT:-}" == 1 ]] || die "请用 root 执行"
}

confirm() {
  [[ "$ASSUME_YES" == true ]] && return 0
  local answer
  printf '%s\n请输入 yes 继续，其他任意内容退出：' "$1"
  read -r answer
  [[ "$answer" == yes ]] || die "已取消，没有做任何改动"
}

LOCK_DIR=""
take_lock() {
  mkdir -p "$BACKUP_ROOT"
  mkdir "$BACKUP_ROOT/.patch.lock" 2>/dev/null || die "另一个补丁操作正在执行（$BACKUP_ROOT/.patch.lock）；确认没有在执行后删除该目录再试"
  LOCK_DIR="$BACKUP_ROOT/.patch.lock"
  trap 'rmdir "$LOCK_DIR" 2>/dev/null || true' EXIT
}

file_sha() { sha256sum -- "$1" | cut -d' ' -f1; }

# 执行前的服务状态。现场通常先停全部服务、备份数据库再执行补丁：常驻服务（restart 策略不是 no）
# 有停止的，apply 最后按 ./start.sh 启动全部服务；都在运行时只重建、重启受影响的服务。
# 只运行一次的初始化容器（restart 策略 no）正常退出不算停止。
declare -A CONTAINER_BEFORE=() STATUS_BEFORE=()
STOPPED_BEFORE=()
ABNORMAL_BEFORE=()
scan_stack() {
  local service id status code policy health services inspected
  CONTAINER_BEFORE=(); STATUS_BEFORE=(); STOPPED_BEFORE=(); ABNORMAL_BEFORE=()
  services=$(compose config | awk '
    /^services:/ { in_services = 1; next }
    in_services && /^[^ ]/ { in_services = 0 }
    in_services && /^  [A-Za-z0-9_.-]+:[[:space:]]*$/ {
      service = $1; sub(/:$/, "", service); order[++n] = service
    }
    in_services && /^    restart:/ { gsub(/["\047]/, "", $2); policy[service] = $2 }
    END { for (i = 1; i <= n; i++) print order[i], policy[order[i]] }')
  while read -r service policy; do
    [[ -n "$service" ]] || continue
    # -a：docker compose v2 的 ps 默认不列出已停止的容器。
    id=$(compose ps -a -q "$service" | sed -n '1p')
    if [[ -z "$id" ]]; then
      # stop.sh 使用 compose down，现场可能没有任何旧容器。
      if [[ -n "$policy" && "$policy" != no ]]; then STOPPED_BEFORE+=("$service"); fi
      continue
    fi
    inspected=$(docker inspect -f \
      '{{.State.Status}} {{.State.ExitCode}} {{.HostConfig.RestartPolicy.Name}} {{if .State.Health}}{{.State.Health.Status}}{{end}}' "$id")
    read -r status code policy health <<< "$inspected"
    CONTAINER_BEFORE["$service"]="$id"
    STATUS_BEFORE["$service"]="$status"
    if [[ "$policy" == no || -z "$policy" ]]; then
      if [[ "$status" == exited && "$code" != 0 ]]; then ABNORMAL_BEFORE+=("$service(exited $code)"); fi
      continue
    fi
    case "$status" in
      running)
        if [[ -n "$health" && "$health" != healthy ]]; then ABNORMAL_BEFORE+=("$service($health)"); fi ;;
      exited|created) STOPPED_BEFORE+=("$service") ;;
      *) ABNORMAL_BEFORE+=("$service($status)") ;;
    esac
  done <<< "$services"
  return 0
}

print_stack_state() {
  if (( ${#STOPPED_BEFORE[@]} )); then
    info "现场有 ${#STOPPED_BEFORE[@]} 个常驻服务已停止或容器不存在：完成后按 ./start.sh 启动全部服务"
  else
    info "现场服务都在运行：只重建、重启受影响的服务"
  fi
  if (( ${#ABNORMAL_BEFORE[@]} )); then
    warn "执行前已不正常的服务：${ABNORMAL_BEFORE[*]}"
  fi
}

# 起服务。有常驻服务停止时先 compose up -d 启动全部服务（等同 ./start.sh），compose 会重建镜像或配置
# 有变化的服务；容器没被换掉的再强制重建（例如只由专用处理声明的服务）。服务都在运行时只处理受影响的服务。
# 这里的失败是真正的出错；之后等待就绪由 wait_started 处理。
WAIT_SERVICES=()
WAIT_TIMEOUT=0
start_services() { # 要重建的服务数 要重建的服务... 要重启的服务...
  local count="$1" service id
  shift
  local -a recreate=("${@:1:count}") restart=("${@:count+1}") forced=() restarted=()
  if (( ${#STOPPED_BEFORE[@]} )); then
    WAIT_TIMEOUT="${READY_TIMEOUT:-1800}"
    compose up -d
    ok "已启动全部服务"
    for service in "${recreate[@]}"; do
      id=$(compose ps -a -q "$service" | sed -n '1p')
      if [[ "$id" == "${CONTAINER_BEFORE[$service]:-}" ]]; then forced+=("$service"); fi
    done
  else
    WAIT_TIMEOUT="${READY_TIMEOUT:-600}"
    forced=("${recreate[@]}")
  fi
  if (( ${#forced[@]} )); then
    compose up -d --no-deps --force-recreate "${forced[@]}"
    ok "已重建：${forced[*]}"
  fi
  # 停止后刚被启动的服务已经读到新文件，不用再重启。
  for service in "${restart[@]}"; do
    case "${STATUS_BEFORE[$service]:-}" in
      ''|exited|created) ;;
      *) restarted+=("$service") ;;
    esac
  done
  if (( ${#restarted[@]} )); then
    compose restart "${restarted[@]}"
    ok "已重启：${restarted[*]}"
  fi
  WAIT_SERVICES=("${recreate[@]}" "${restart[@]}" "${STOPPED_BEFORE[@]}")
}

# 等待就绪。超时不等于补丁失败：内容已全部更新，服务可能只是还在启动。
wait_started() { # 超时后的说明
  say "等待服务就绪（最多 ${WAIT_TIMEOUT} 秒）"
  if wait_ready "$WAIT_TIMEOUT" "${WAIT_SERVICES[@]}"; then
    ok "服务已就绪"
    return 0
  fi
  printf '\n[未就绪] %s\n' "$1" >&2
  printf '         查看日志：cd %s && %s -f %s logs --tail 200 <服务>\n' "$TARGET" "${COMPOSE_CMD[*]}" "$COMPOSE_FILE" >&2
  return 1
}

# 备份本次升级涉及的现场旧标签，以及 docker load 可能覆盖的同名标签。
collect_site_images() {
  SITE_IMAGES=()
  (( ${#IMAGE_TAGS[@]} )) || return 0
  local resolved images image repo
  local -a config=("$TARGET/.env")
  if [[ -f "$TARGET/imgversion.conf" ]]; then config+=("$TARGET/imgversion.conf"); fi
  resolved=$(compose config | awk '
    /^    image:/ || /^      (ADDAX_IMAGE|DTS_ADDAX_IMAGE|DBT_IMAGE):/ {
      gsub(/["\047]/, "", $2); print $2
    }')
  images=$({
    sed -n 's/^IMAGE_[A-Za-z0-9_]*=[[:space:]]*//p' "${config[@]}" |
      sed -E 's/[[:space:]]+#.*$//; s/[[:space:]]+$//' | tr -d "\r\"'"
    printf '%s\n' "$resolved" "${IMAGE_TAGS[@]}"
  } | awk 'NF' | LC_ALL=C sort -u)
  while IFS= read -r image; do
    repo=$(repo_of "$image")
    if [[ -n "${TAG_OF_REPO[$repo]:-}" ]]; then SITE_IMAGES+=("$image"); fi
  done <<< "$images"
}

site_images_bytes() {
  local image size total=0
  for image in "${SITE_IMAGES[@]}"; do
    if size=$(docker image inspect -f '{{.Size}}' "$image" 2>/dev/null); then total=$((total + size)); fi
  done
  echo "$total"
}

avail_bytes() { df -B1 --output=avail "$1" | tail -n 1 | tr -d ' '; }
mb() { echo $(( $1 / 1048576 )); }

# 已存在的最近一级目录（备份根目录第一次使用时还不存在）。
existing_dir() {
  local dir="$1"
  while [[ ! -d "$dir" ]]; do dir=$(dirname -- "$dir"); done
  printf '%s\n' "$dir"
}

# 旧镜像导出到本次备份目录，新镜像加载到 Docker 目录；两者在同一块盘上时合计，另留 1 GB 余量。
check_disk_space() { # plan | apply
  local backup incoming=0 tar docker_root backup_dir backup_avail docker_avail margin=1073741824 problem=""
  backup=$(site_images_bytes)
  for tar in "${IMAGE_TARS[@]}"; do incoming=$((incoming + $(stat -c %s "$tar"))); done
  if (( backup + incoming == 0 )); then
    info "没有要导出或加载的镜像"
    return 0
  fi
  backup_dir=$(existing_dir "$BACKUP_ROOT")
  if (( backup > 0 )) && [[ ! -w "$backup_dir" ]]; then
    problem="备份目录 $BACKUP_ROOT 不可写，旧镜像无法导出"
  fi
  docker_root=$(docker info -f '{{.DockerRootDir}}')
  backup_avail=$(avail_bytes "$backup_dir")
  docker_avail=$(avail_bytes "$docker_root")
  info "导出旧镜像约 $(mb "$backup") MB → $BACKUP_ROOT/<当天日期>/patch-$NAME-<时间>/images/（可用 $(mb "$backup_avail") MB）"
  info "加载新镜像约 $(mb "$incoming") MB → $docker_root（可用 $(mb "$docker_avail") MB）"
  if [[ "$(stat -c %d "$backup_dir")" == "$(stat -c %d "$docker_root")" ]]; then
    info "两者在同一块盘上，合计约 $(mb $((backup + incoming))) MB"
    if [[ -z "$problem" ]] && (( backup_avail < backup + incoming + margin )); then
      problem="磁盘空间不足：导出旧镜像和加载新镜像合计约 $(mb $((backup + incoming))) MB，另留 1 GB 余量，当前可用 $(mb "$backup_avail") MB"
    fi
  else
    if [[ -z "$problem" ]] && (( backup_avail < backup + margin )); then
      problem="备份目录 $BACKUP_ROOT 所在磁盘空间不足：导出旧镜像约需 $(mb "$backup") MB，另留 1 GB 余量，当前可用 $(mb "$backup_avail") MB"
    fi
    if [[ -z "$problem" ]] && (( docker_avail < incoming + margin )); then
      problem="Docker 目录 $docker_root 空间不足：加载新镜像约需 $(mb "$incoming") MB，另留 1 GB 余量，当前可用 $(mb "$docker_avail") MB"
    fi
  fi
  [[ -n "$problem" ]] || return 0
  [[ "$1" != apply ]] || die "$problem。现场没有任何改动"
  warn "$problem（apply 会停止）"
}

# ---------- plan ----------

print_plan() {
  say "补丁 $NAME（起点 ${FROM:0:12}，目标 ${TO:0:12}）"
  info "部署目录：$TARGET（$COMPOSE_FILE）"
  if [[ -f "$TARGET/.dts-patch-history" ]]; then
    info "现场最近记录：$(tail -n 1 "$TARGET/.dts-patch-history")"
  fi

  say "镜像（${#IMAGE_TAGS[@]} 个）"
  local tag current
  for tag in "${IMAGE_TAGS[@]}"; do
    current=$(docker image inspect -f '{{.Id}}' "$tag" 2>/dev/null || echo "现场没有")
    info "$tag    来自 ${TAR_OF_TAG[$tag]:-}，提交/编译 $(build_of "$tag")    现场：${current:0:19}"
  done
  local file key old new
  while read -r file key old new; do
    if [[ -n "$file" ]]; then info "$file：$key $old → $new"; fi
  done < <(image_env_changes)

  say "运行文件"
  local -A base=()
  local digest rel
  if [[ -f "$PKG/base.sha256" ]]; then
    while read -r digest rel; do base["$rel"]="$digest"; done < "$PKG/base.sha256"
  fi
  for rel in "${PKG_FILES[@]}"; do
    if [[ ! -e "$TARGET/$rel" ]]; then
      info "新增  $rel"
    elif [[ "$(file_sha "$TARGET/$rel")" == "$(file_sha "$PKG/dts-stack/$rel")" ]]; then
      info "相同  $rel（现场已是新内容）"
    elif [[ -n "${base[$rel]:-}" && "$(file_sha "$TARGET/$rel")" != "${base[$rel]}" ]]; then
      warn "覆盖  $rel（现场文件和起点版本不同，会先备份再覆盖）"
    else
      info "覆盖  $rel"
    fi
  done
  for rel in "${REMOVE_FILES[@]}"; do
    if [[ ! -e "$TARGET/$rel" ]]; then
      info "已无  $rel"
    elif [[ -n "${base[$rel]:-}" && "$(file_sha "$TARGET/$rel")" != "${base[$rel]}" ]]; then
      warn "删除  $rel（现场文件和起点版本不同，先备份）"
    else
      info "删除  $rel（先备份）"
    fi
  done
  (( ${#PKG_FILES[@]} + ${#REMOVE_FILES[@]} > 0 )) || info "无"

  local line
  say ".env 新增键"
  local added=0
  while IFS= read -r line; do info "${line%%=*}"; added=1; done < <(env_additions)
  (( added )) || info "无"

  say "本次专用处理"
  local step
  for step in "${STEPS[@]}"; do
    info "$step"
    run_step plan "$step" "" | sed 's/^/    /'
  done
  (( ${#STEPS[@]} )) || info "无"

  say "服务"
  info "重建：${RECREATE[*]:-无}"
  info "重启：${RESTART[*]:-无}"
  print_stack_state

  say "现场镜像备份与磁盘空间"
  local image present=0 missing=()
  for image in "${SITE_IMAGES[@]}"; do
    if docker image inspect "$image" >/dev/null 2>&1; then present=$((present + 1)); else missing+=("$image"); fi
  done
  info "apply 时把本次涉及的 $present 个本机旧镜像导出到本次备份目录的 images/"
  if (( ${#missing[@]} )); then info "本机没有、不导出：${missing[*]}"; fi
  check_disk_space "$1"
}

cmd_plan() {
  verify_package
  load_package
  load_image_tags
  verify_image_archives
  detect_compose
  compute_services
  scan_stack
  collect_site_images
  print_plan plan
  say "以上为计划，现场没有任何改动。执行：bash $PKG/upgrade.sh apply"
}

# ---------- apply ----------

write_env_changes() {
  local file key old new tmp
  while read -r file key old new; do
    [[ -n "$file" ]] || continue
    tmp=$(mktemp "$TARGET/.$file.patch-XXXXXX")
    awk -v key="$key" -v value="$new" 'index($0, key "=") == 1 { print key "=" value; next } { print }' \
      "$TARGET/$file" > "$tmp"
    chmod --reference="$TARGET/$file" "$tmp"
    mv "$tmp" "$TARGET/$file"
    ok "$file：$key=$new"
  done < <(image_env_changes)
  local line
  while IFS= read -r line; do
    [[ -n "$line" ]] || continue
    printf '%s\n' "$line" >> "$TARGET/.env"
    ok ".env 新增 ${line%%=*}"
  done < <(env_additions)
}

backup_before_apply() { # 备份目录 时间戳
  local dir="$1" ts="$2" rel tag id
  mkdir -p "$dir/files" "$dir/config" "$dir/steps"
  cp -p "$PKG/patch.conf" "$dir/patch.conf"
  printf '%s\n' "$PKG" > "$dir/package.path"
  : > "$dir/replaced.list"
  : > "$dir/added.list"
  for rel in "${PKG_FILES[@]}" "${REMOVE_FILES[@]}"; do
    no_symlink_under_target "$rel" || die "部署目录中的路径经过符号链接，停止：$rel"
    if [[ -e "$TARGET/$rel" ]]; then
      [[ -f "$TARGET/$rel" ]] || die "要覆盖或删除的不是普通文件：$TARGET/$rel"
      mkdir -p "$dir/files/$(dirname -- "$rel")"
      cp -p -- "$TARGET/$rel" "$dir/files/$rel"
      printf '%s\n' "$rel" >> "$dir/replaced.list"
    elif [[ -n "${IN_PKG[$rel]:-}" ]]; then
      printf '%s\n' "$rel" >> "$dir/added.list"
    fi
  done
  local file
  for file in .env imgversion.conf; do
    if [[ -f "$TARGET/$file" ]]; then cp -p "$TARGET/$file" "$dir/config/$file"; fi
  done
  # 现场旧镜像逐个导出到补丁目录；会被补丁同名覆盖的再打 rollback 标签留在本机。
  : > "$dir/images.tsv"
  local image_dir="$dir/images" archive image
  local -A overwritten=()
  for tag in "${IMAGE_TAGS[@]}"; do overwritten["$tag"]=1; done
  for image in "${SITE_IMAGES[@]}"; do
    if ! id=$(docker image inspect -f '{{.Id}}' "$image" 2>/dev/null); then
      info "本机没有 $image，不导出"
      continue
    fi
    mkdir -p "$image_dir"
    archive="${image//\//%2F}"
    archive="$image_dir/${archive//:/%3A}.tar"
    info "导出 $image → ${archive##*/}"
    docker save -o "$archive" "$image"
    printf '%s\t%s\t%s\n' "$image" "$id" "$archive" >> "$dir/images.tsv"
    if [[ -n "${overwritten[$image]:-}" ]]; then
      docker tag "$id" "$(repo_of "$image"):rollback-$ts"
      ok "$image 将被补丁覆盖，旧镜像另打标签 $(repo_of "$image"):rollback-$ts"
    fi
  done
  if [[ -s "$dir/images.tsv" ]]; then ok "镜像已导出到 $image_dir"; fi
  : > "$dir/images.incoming"
  : > "$dir/images.installed"
  for tag in "${IMAGE_TAGS[@]}"; do
    printf '%s\n' "$tag" >> "$dir/images.incoming"
    printf '%s\t%s\t%s\n' "$tag" "$(build_of "$tag")" "${TAR_OF_TAG[$tag]:-}" >> "$dir/images.installed"
  done
  printf '%s\n' "${RECREATE[@]}" > "$dir/services.recreate"
  printf '%s\n' "${RESTART[@]}" > "$dir/services.restart"
  printf '%s\n' "${STOPPED_BEFORE[@]}" > "$dir/services.start"
  printf '%s\n' "$dir" > "$BACKUP_ROOT/patch-last"
}

CURRENT_STEP=""
apply_failed() {
  # set -E 让子 shell 也会触发；只在主进程提示一次。
  (( BASH_SUBSHELL == 0 )) || return 0
  if [[ "$CURRENT_STEP" == 备份 ]]; then
    # 半截的导出文件只占空间，重新执行时会再导出一份。
    rm -rf -- "$1/images"
    printf '\n[失败] 旧镜像或运行文件备份失败，未加载补丁镜像，未修改现场运行文件。\n' >&2
    printf '       已删除本次导出到一半的镜像文件（%s）。\n' "$1/images" >&2
  else
    printf '\n[失败] 补丁在“%s”这一步出错，现场可能已部分更新。\n' "$CURRENT_STEP" >&2
    printf '       查看上面的错误；需要恢复时执行：bash %q/upgrade.sh rollback --from %q\n' "$PKG" "$1" >&2
  fi
}

cmd_apply() {
  require_root
  verify_package
  load_package
  load_image_tags
  verify_image_archives
  detect_compose
  compute_services
  scan_stack
  collect_site_images
  print_plan apply
  confirm "确认按以上计划执行补丁？"
  take_lock

  local ts dir
  ts=$(date +%Y%m%d-%H%M%S)
  mkdir -p "$BACKUP_ROOT/${ts%%-*}"
  # 每次 apply 一个新目录，同一秒内重复执行也不会混用备份。
  dir=$(mktemp -d "$BACKUP_ROOT/${ts%%-*}/patch-$NAME-$ts.XXXX")
  ts="${dir##*/patch-"$NAME"-}"
  CURRENT_STEP="备份"
  trap 'apply_failed "$dir"' ERR
  say "1. 备份到 $dir"
  backup_before_apply "$dir" "$ts"
  ok "备份完成"

  CURRENT_STEP="加载镜像"
  say "2. 加载镜像"
  local tar
  for tar in "${IMAGE_TARS[@]}"; do
    docker load -i "$tar"
  done
  (( ${#IMAGE_TARS[@]} )) || info "无"

  CURRENT_STEP="更新 .env / imgversion.conf"
  say "3. 更新 .env / imgversion.conf"
  write_env_changes

  CURRENT_STEP="同步运行文件"
  say "4. 同步运行文件"
  local rel mode
  for rel in "${PKG_FILES[@]}"; do
    mode=$(stat -c %a "$PKG/dts-stack/$rel")
    install -D -m "$mode" -- "$PKG/dts-stack/$rel" "$TARGET/$rel"
    ok "$rel"
  done
  for rel in "${REMOVE_FILES[@]}"; do
    [[ -e "$TARGET/$rel" ]] || continue
    rm -f -- "$TARGET/$rel"
    ok "已删除 $rel"
  done

  local step
  for step in "${STEPS[@]}"; do
    CURRENT_STEP="专用处理 $step"
    say "5. 专用处理 $step"
    mkdir -p "$dir/steps/$step"
    run_step apply "$step" "$dir/steps/$step"
  done

  CURRENT_STEP="启动与重建服务"
  say "6. 启动与重建服务"
  start_services "${#RECREATE[@]}" "${RECREATE[@]}" "${RESTART[@]}"
  trap - ERR

  # 到这里补丁内容已全部更新，先记录；服务慢启动不算补丁失败。
  # images= 记录实际装入的镜像：标签@提交号前 12 位/编译时间，逗号分隔。
  local installed="" tag
  for tag in "${IMAGE_TAGS[@]}"; do installed+="${installed:+,}$tag@$(build_of "$tag")"; done
  printf '%s apply %s from=%s to=%s backup=%s images=%s\n' "$ts" "$NAME" "$FROM" "$TO" "$dir" "${installed:--}" >> "$TARGET/.dts-patch-history"
  if ! wait_started "补丁内容已全部更新，上面列出的服务在 ${WAIT_TIMEOUT} 秒内还没就绪。"; then
    printf '         服务起来后执行：bash %q/upgrade.sh check\n' "$PKG" >&2
    printf '         确认是补丁导致服务起不来，再执行：bash %q/upgrade.sh rollback --from %q\n' "$PKG" "$dir" >&2
    exit 1
  fi
  say "补丁 $NAME 执行完成"
  info "备份目录：$dir"
  info "下一步检查：bash $PKG/upgrade.sh check"
}

# ---------- check ----------

cmd_check() {
  verify_package
  load_package
  detect_compose
  say "检查补丁 $NAME"
  local rel
  for rel in "${PKG_FILES[@]}"; do
    if [[ -f "$TARGET/$rel" && "$(file_sha "$TARGET/$rel")" == "$(file_sha "$PKG/dts-stack/$rel")" ]]; then
      ok "$rel"
    else
      bad "$rel 不是补丁中的内容"
    fi
  done
  for rel in "${REMOVE_FILES[@]}"; do
    if [[ -e "$TARGET/$rel" ]]; then bad "$rel 仍存在"; else ok "已删除 $rel"; fi
  done

  local last=""
  if [[ -f "$BACKUP_ROOT/patch-last" ]]; then last=$(cat "$BACKUP_ROOT/patch-last"); fi
  if [[ ! -f "$last/patch.conf" || -f "$last/rolled-back" ||
        "$(sed -n 's/^NAME=//p' "$last/patch.conf")" != "$NAME" ]]; then
    last=""
  fi
  if [[ -n "$last" && -f "$last/images.incoming" ]]; then
    load_image_tags "$last/images.incoming"
  else
    load_image_tags
  fi

  local -A uses=()
  local service image id expected
  while read -r service image; do uses["$service"]="$image"; done < <(service_images)
  for service in "${!uses[@]}"; do
    [[ -n "${TAG_OF_REPO[$(repo_of "${uses[$service]}")]:-}" ]] || continue
    if [[ "${uses[$service]}" != "${TAG_OF_REPO[$(repo_of "${uses[$service]}")]}" ]]; then
      bad "$service 配置的镜像是 ${uses[$service]}，补丁是 ${TAG_OF_REPO[$(repo_of "${uses[$service]}")]}"
      continue
    fi
    id=$(compose ps -a -q "$service" | sed -n '1p')
    expected=$(docker image inspect -f '{{.Id}}' "${uses[$service]}")
    if [[ -n "$id" && "$(docker inspect -f '{{.Image}}' "$id")" == "$expected" ]]; then
      ok "$service 使用新镜像 ${uses[$service]}"
    else
      bad "$service 没有使用新镜像 ${uses[$service]}（需要重建）"
    fi
  done

  # 检查最近一次 apply 实际重建、重启的服务；没有该补丁的记录时按当前现场计算。
  local state
  local -a started=()
  if [[ -n "$last" ]]; then
    mapfile -t RECREATE < <(grep -v '^$' "$last/services.recreate" || true)
    mapfile -t RESTART < <(grep -v '^$' "$last/services.restart" || true)
    if [[ -f "$last/services.start" ]]; then
      mapfile -t started < <(grep -v '^$' "$last/services.start" || true)
    fi
  else
    compute_services
  fi
  for service in $(printf '%s\n' "${RECREATE[@]}" "${RESTART[@]}" "${started[@]}" | LC_ALL=C sort -u); do
    state=$(container_state "$service")
    if state_ready "$state"; then ok "$service: $state"; else bad "$service: $state"; fi
  done

  local step
  for step in "${STEPS[@]}"; do
    run_step check "$step" "" || bad "专用处理 $step 检查未通过"
  done
  if (( FAILED )); then
    say "检查未通过（$FAILED 项）"
    exit 1
  fi
  say "检查通过"
}

# ---------- rollback ----------

cmd_rollback() {
  require_root
  local dir="$ROLLBACK_FROM"
  if [[ -z "$dir" ]]; then
    [[ -f "$BACKUP_ROOT/patch-last" ]] || die "没有找到最近一次补丁的备份（$BACKUP_ROOT/patch-last）"
    dir=$(cat "$BACKUP_ROOT/patch-last")
  fi
  [[ -d "$dir" && -f "$dir/patch.conf" ]] || die "备份目录无效：$dir"
  [[ ! -f "$dir/rolled-back" ]] || die "该备份已经回滚过：$dir"
  verify_package
  load_package
  detect_compose
  local backup_name
  backup_name=$(sed -n 's/^NAME=//p' "$dir/patch.conf")
  [[ "$backup_name" == "$NAME" ]] || die "备份属于补丁 $backup_name，请在该补丁目录执行回滚"
  local -a recreate=() restart=()
  mapfile -t recreate < <(grep -v '^$' "$dir/services.recreate" || true)
  mapfile -t restart < <(grep -v '^$' "$dir/services.restart" || true)
  say "回滚补丁 $NAME"
  info "备份目录：$dir"
  info "将恢复 $(grep -c . "$dir/replaced.list" || true) 个文件，删除 $(grep -c . "$dir/added.list" || true) 个新增文件"
  info "将恢复 $(grep -c . "$dir/images.tsv" || true) 个镜像标签（本机缺少的从导出文件加载）"
  info "重建：${recreate[*]:-无}；重启：${restart[*]:-无}"
  scan_stack
  print_stack_state
  confirm "确认回滚？"
  take_lock

  local i step
  for (( i=${#STEPS[@]}-1; i>=0; i-- )); do
    step="${STEPS[$i]}"
    [[ -d "$dir/steps/$step" ]] || continue
    say "撤销专用处理 $step"
    run_step rollback "$step" "$dir/steps/$step"
  done

  say "恢复文件与配置"
  local rel
  while IFS= read -r rel; do
    [[ -n "$rel" ]] || continue
    mkdir -p "$TARGET/$(dirname -- "$rel")"
    cp -p -- "$dir/files/$rel" "$TARGET/$rel"
    ok "恢复 $rel"
  done < "$dir/replaced.list"
  while IFS= read -r rel; do
    [[ -n "$rel" ]] || continue
    rm -f -- "$TARGET/$rel"
    ok "删除新增的 $rel"
  done < "$dir/added.list"
  local file
  for file in .env imgversion.conf; do
    if [[ -f "$dir/config/$file" ]]; then cp -p "$dir/config/$file" "$TARGET/$file"; ok "恢复 $file"; fi
  done

  say "恢复镜像标签"
  local tag id
  local archive
  while IFS=$'\t' read -r tag id archive; do
    [[ -n "$tag" && "$id" != - ]] || continue
    if ! docker image inspect "$id" >/dev/null 2>&1; then
      [[ -n "$archive" && -f "$archive" ]] ||
        die "本机找不到旧镜像 $id（$tag），导出的备份 ${archive:-（无）} 也不存在；无法恢复该镜像"
      info "本机没有旧镜像 $tag，从 $archive 加载"
      docker load -i "$archive"
      docker image inspect "$id" >/dev/null 2>&1 || die "$archive 中不是原来的镜像 $id"
    fi
    docker tag "$id" "$tag"
    ok "$tag → ${id:0:19}"
  done < "$dir/images.tsv"

  say "启动与重建服务"
  start_services "${#recreate[@]}" "${recreate[@]}" "${restart[@]}"
  date +%Y%m%d-%H%M%S > "$dir/rolled-back"
  printf '%s rollback %s backup=%s\n' "$(date +%Y%m%d-%H%M%S)" "$NAME" "$dir" >> "$TARGET/.dts-patch-history"
  wait_started "文件、配置和镜像已恢复到补丁之前，上面列出的服务在 ${WAIT_TIMEOUT} 秒内还没就绪。" || exit 1
  say "回滚完成"
}

# ---------- 入口 ----------

ACTION="${1:-}"
[[ $# -gt 0 ]] && shift
while [[ $# -gt 0 ]]; do
  case "$1" in
    --target) TARGET="${2:?--target 需要目录}"; shift 2 ;;
    --backup-root) BACKUP_ROOT="${2:?--backup-root 需要目录}"; shift 2 ;;
    --from) ROLLBACK_FROM="${2:?--from 需要备份目录}"; shift 2 ;;
    --yes) ASSUME_YES=true; shift ;;
    -h|--help) usage; exit 0 ;;
    *) usage; die "未知参数：$1" ;;
  esac
done
TARGET="${TARGET%/}"
[[ -d "$TARGET" ]] || die "部署目录不存在：$TARGET"

case "$ACTION" in
  plan) cmd_plan ;;
  apply) cmd_apply ;;
  check) cmd_check ;;
  rollback) cmd_rollback ;;
  *) usage; exit 1 ;;
esac
