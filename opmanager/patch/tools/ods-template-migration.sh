#!/usr/bin/env bash
# 存量 ODS 一次性迁移（F3/S16/T03）：ODS 模型转为模板，绑定模型的接入任务改为普通写表。
# 手工运行，不随补丁自动执行。顺序与 bin/lib/dts-runtime-files.sh 的 dts_run_ods_template_migration 一致。
set -euo pipefail
umask 077

usage() {
    cat <<'USAGE'
存量 ODS 一次性迁移（手工运行，不随补丁自动执行）
  bash tools/ods-template-migration.sh plan     只读：查看两个服务待迁移的内容、阻断项和当前核对结果
  bash tools/ods-template-migration.sh apply    备份元数据库后，按 平台 → 接入 的顺序执行并核对

需要 dts-platform、dts-ingestion 正在运行（补丁 apply、check 通过之后执行）。
已迁移的环境 apply 会直接提示无需执行。执行前请暂停 ODS 重建、文件接入和模型构建。
USAGE
}

die() { printf '[停止] %s\n' "$*" >&2; exit 1; }
say() { printf '%s\n' "$*"; }

action=${1:-}
case "$action" in
    plan|apply) ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
esac

container_of() {
    local names
    names=$(docker ps --filter "label=com.docker.compose.service=$1" --format '{{.Names}}')
    [[ -n "$names" && "$names" != *$'\n'* ]] || die "找不到唯一运行中的 $1 容器"
    printf '%s' "$names"
}
platform=$(container_of dts-platform)
ingestion=$(container_of dts-ingestion)

# 在服务容器内调用本服务的内部迁移接口，凭据只在容器内读取，不打印。
call_platform() {   # GET|POST 路径
    docker exec "$platform" sh -c '
        [ -n "${DTS_INBOUND_FROM_ADMIN:-}" ] || { echo "dts-platform 缺少 DTS_INBOUND_FROM_ADMIN" >&2; exit 3; }
        curl -fsS -X "$1" -H "X-DTS-Service: dts-admin" -H "X-DTS-Service-Token: ${DTS_INBOUND_FROM_ADMIN}" \
            "http://127.0.0.1:${SERVER_PORT:-8081}/api/internal/modeling/ods-template-migrations/$2"' sh "$1" "$2"
}
call_ingestion() {  # 路径（均为 POST）
    docker exec "$ingestion" sh -c '
        [ -n "${DTS_INGESTION_FROM_PLATFORM_TOKEN:-}" ] || { echo "dts-ingestion 缺少 DTS_INGESTION_FROM_PLATFORM_TOKEN" >&2; exit 3; }
        curl -fsS -X POST -H "X-DTS-Service: dts-platform" -H "X-DTS-Service-Token: ${DTS_INGESTION_FROM_PLATFORM_TOKEN}" \
            "http://127.0.0.1:${SERVER_PORT:-8083}/api/ingestion/internal/ods-migration/$1"' sh "$1"
}

field() { printf '%s' "$1" | grep -oE "\"$2\":(true|false|-?[0-9]+)" | head -1 | cut -d: -f2 || true; }
list_field() {  # 非空数组原样输出，便于人工核对
    local v
    v=$(printf '%s' "$1" | grep -oE "\"$2\":\[[^]]*\]" | head -1 | cut -d: -f2- || true)
    [[ -z "$v" || "$v" == "[]" ]] || say "    $3：$v"
}

read_state() {
    p_preview=$(call_platform GET preview) || die "无法读取 dts-platform 迁移预览，请确认服务已就绪"
    p_verify=$(call_platform GET verify) || die "无法读取 dts-platform 迁移核对结果"
    i_preview=$(call_ingestion preview) || die "无法读取 dts-ingestion 迁移预览，请确认服务已就绪"
    i_verify=$(call_ingestion verify) || die "无法读取 dts-ingestion 迁移核对结果"
}

show_state() {
    say "平台（dts-platform）"
    say "  待迁移：ODS 模型 $(field "$p_preview" odsModelCount)，ODS 归属 $(field "$p_preview" odsTargetCount)，准备记录 $(field "$p_preview" odsPreparationCount)，重建记录 $(field "$p_preview" odsRebuildCount)，调度条目 $(field "$p_preview" scheduleEntryCount)"
    say "  运行中的 ODS 构建或重建：$(field "$p_preview" activeOperationCount)；可执行：$(field "$p_preview" canExecute)"
    list_field "$p_preview" blockers 阻断项
    say "  核对：$(field "$p_verify" passed)（已有模板 $(field "$p_verify" migratedTemplateCount)，剩余 ODS 模型 $(field "$p_verify" remainingOdsModels)，下游悬空引用 $(field "$p_verify" danglingDownstreamRefs)）"
    list_field "$p_verify" findings 核对发现
    say "接入（dts-ingestion）"
    say "  待迁移：绑定模型的任务 $(field "$i_preview" totalModelTargetTasks)；可执行：$(field "$i_preview" canExecute)"
    list_field "$i_preview" activeExecutions 运行中的执行
    list_field "$i_preview" warnings 提示
    say "  核对：$(field "$i_verify" verified)（剩余绑定任务 $(field "$i_verify" remainingModelTargetTasks)，已迁移任务 $(field "$i_verify" checkedMigratedTasks)）"
    list_field "$i_verify" issues 核对问题
}

already_done() {
    [[ "$(field "$p_preview" odsModelCount)" == 0 && "$(field "$p_verify" passed)" == true \
        && "$(field "$i_preview" totalModelTargetTasks)" == 0 && "$(field "$i_verify" verified)" == true ]]
}

db_of() {  # 从服务容器的 JDBC 地址取库名
    local url
    url=$(docker exec "$1" sh -c 'printf %s "${SPRING_DATASOURCE_URL:-}"')
    url=${url%%\?*}
    [[ "$url" == jdbc:postgresql://*/* ]] || die "$1 的 SPRING_DATASOURCE_URL 不是 PostgreSQL 地址，无法确定要备份的库"
    printf '%s' "${url##*/}"
}

backup_databases() {
    local pg dir db dbs
    pg=$(container_of dts-pg)
    dbs=$(printf '%s\n%s\n' "$(db_of "$platform")" "$(db_of "$ingestion")" | sort -u)
    dir="${DTS_BACKUP_ROOT:-/data/dtsbackup/stack}/$(date +%Y%m%d)/ods-template-migration-$(date +%Y%m%d-%H%M%S)"
    mkdir -p "$dir"
    for db in $dbs; do
        say "备份库 $db → $dir/$db.dump"
        docker exec "$pg" sh -c 'exec pg_dump -U "${POSTGRES_USER:-postgres}" -Fc -d "$1"' sh "$db" > "$dir/$db.dump" \
            || die "备份库 $db 失败，未做任何迁移"
        docker exec -i "$pg" pg_restore -l < "$dir/$db.dump" > /dev/null || die "备份文件 $dir/$db.dump 无法读取，未做任何迁移"
    done
    backup_dir=$dir
}

read_state
show_state

if [[ "$action" == plan ]]; then
    if already_done; then
        say "结论：已迁移，无需执行。"
    elif [[ "$(field "$p_preview" canExecute)" == true && "$(field "$i_preview" canExecute)" == true ]]; then
        say "结论：可以执行。暂停 ODS 重建、文件接入和模型构建后运行：bash $0 apply"
    else
        say "结论：有阻断项，先处理后再执行。"
    fi
    exit 0
fi

if already_done; then
    say "已迁移，无需执行。"
    exit 0
fi
[[ "$(field "$p_preview" canExecute)" == true ]] || die "dts-platform 预览有阻断项，未做任何改动"
[[ "$(field "$i_preview" canExecute)" == true ]] || die "dts-ingestion 预览有阻断项，未做任何改动"

backup_databases

say "执行平台迁移"
resp=$(call_platform POST execute) || die "dts-platform 迁移请求失败；接入侧未执行。恢复用备份：$backup_dir"
[[ "$(field "$resp" success)" == true ]] || die "dts-platform 迁移失败：$resp；接入侧未执行。恢复用备份：$backup_dir"
say "  新建模板 $(field "$resp" templatesCreated)，更新 $(field "$resp" templatesUpdated)，下游改为物理表引用 $(field "$resp" downstreamModelsDetached)，移除 ODS 模型 $(field "$resp" odsModelsRemoved)"
resp=$(call_platform GET verify) || die "dts-platform 核对请求失败；接入侧未执行"
[[ "$(field "$resp" passed)" == true ]] || die "dts-platform 核对未通过：$resp；接入侧未执行。恢复用备份：$backup_dir"

say "执行接入迁移"
resp=$(call_ingestion 'execute?dryRun=false') || die "dts-ingestion 迁移请求失败，可修正原因后重新执行 apply。恢复用备份：$backup_dir"
[[ "$(field "$resp" dryRun)" == false ]] || die "dts-ingestion 迁移失败：$resp。恢复用备份：$backup_dir"
say "  迁移任务 $(field "$resp" migratedTasks)，跳过 $(field "$resp" skippedTasks)"
list_field "$resp" warnings 提示
resp=$(call_ingestion verify) || die "dts-ingestion 核对请求失败"
[[ "$(field "$resp" verified)" == true ]] || die "dts-ingestion 核对未通过：$resp。恢复用备份：$backup_dir"

say "迁移完成并核对通过。元数据库备份：$backup_dir（回退窗口结束前保留）"
