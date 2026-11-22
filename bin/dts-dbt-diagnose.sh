#!/usr/bin/env bash
# Kunpeng / Kylin offline diagnostic collector. Host: Bash 4.3+, Docker, GNU tools.
# Container Python is part of dbt/Airflow; no host Python or jq is required.
# Read-only checks: never builds, restarts, installs, edits configuration or reads profiles/XCom.
set -uo pipefail
export LC_ALL=C
umask 077

usage() {
    cat <<'HELP'
用法：bash dts-dbt-diagnose.sh [选项]
鲲鹏/麒麟 OS 诊断工具；主机不需要 Python、jq 或联网安装。
容器内的工程校验、线程探测、Airflow 查询使用产品自带的 python3。

  --stack-root DIR              部署目录，默认 /data/dts-stack
  --dbt-container NAME          默认 dts-dbt
  --scheduler-container NAME    默认 dts-airflow-scheduler
  --job-id ID                   精确查询 dbt_build 的 Airflow job，不能与 --run-id 混用
  --run-id ID                   精确 DagRun；配合 --dag-id
  --dag-id ID                   默认 dts_release_build_postgres_primary
  --bundle-checksum SHA256      工程校验值，64位小写十六进制
  --latest-project              显式选择最新工程作为线索；不能与 job/run/checksum 混用
  --build-action build|run-empty 默认 build
  --package-root DIR            正式交付包解压目录（含 dts-stack/、images/、extra/）；
                                不指定时自动查找本脚本所在目录及其上两级
  --reference-root DIR          同版本正式包的 dts-stack 目录，仅比较脚本/公共宏，不修改文件；
                                默认取交付包的 dts-stack
  --expected-dbt-image-id ID     正式交付清单的 sha256:镜像ID；默认读取交付包 extra/release-manifest.json
  --since RANGE                 scheduler 日志范围，默认 24h，最多取2000行
  --timeout SECONDS             每项命令超时，1..300，默认30
  --output FILE                 日志文件；必须不存在，创建权限0600
  -h, --help                    显示帮助

示例：
  bash dts-dbt-diagnose.sh --job-id 835
  bash dts-dbt-diagnose.sh --dag-id dts_release_build_postgres_primary --run-id manual__...
  bash dts-dbt-diagnose.sh --latest-project

退出码：0=未发现FAIL/INCOMPLETE，1=发现故障，2=采集不完整或参数错误。
WARN/SKIP需要人工核对；诊断结果不等于模型构建验收。
只创建本次诊断日志；不记录原始日志、SQL、密码、连接配置或XCom。
结束时给出“诊断结论”：问题编号（D1–D11）、处理顺序和首要问题的处理命令；
详细说明见同目录 dts-dbt-diagnose.html。脚本本身不执行任何处理命令。
HELP
}

argument_error() { printf '参数错误：%s\n' "$1" >&2; exit 2; }
stack_root=/data/dts-stack
dbt_container=dts-dbt
scheduler_container=dts-airflow-scheduler
dag_id=dts_release_build_postgres_primary
job_id= run_id= bundle_checksum= reference_root= expected_image_id= output= package_root=
latest_project=false
build_action=build
since=24h
command_timeout=30
while (($#)); do
    case "$1" in
        -h|--help) usage; exit 0 ;;
        --latest-project) latest_project=true; shift; continue ;;
        --stack-root|--dbt-container|--scheduler-container|--job-id|--run-id|--dag-id|--bundle-checksum|--build-action|--reference-root|--expected-dbt-image-id|--since|--timeout|--output|--package-root)
            (($# >= 2)) && [[ -n $2 && $2 != --* ]] || argument_error "$1 缺少值"
            case "$1" in
                --package-root) package_root=$2 ;;
                --stack-root) stack_root=$2 ;; --dbt-container) dbt_container=$2 ;;
                --scheduler-container) scheduler_container=$2 ;; --job-id) job_id=$2 ;;
                --run-id) run_id=$2 ;; --dag-id) dag_id=$2 ;;
                --bundle-checksum) bundle_checksum=$2 ;; --build-action) build_action=$2 ;;
                --reference-root) reference_root=$2 ;; --expected-dbt-image-id) expected_image_id=$2 ;;
                --since) since=$2 ;; --timeout) command_timeout=$2 ;; --output) output=$2 ;;
            esac ;;
        *) argument_error "不支持的选项 $1" ;;
    esac
    shift 2
done
[[ -z $job_id || $job_id =~ ^[1-9][0-9]{0,17}$ ]] || argument_error '--job-id 必须是正整数'
[[ -z $job_id || -z $run_id ]] || argument_error '--job-id 与 --run-id 不能混用'
if $latest_project && [[ -n $job_id$run_id$bundle_checksum ]]; then
    argument_error '--latest-project 不能与 job/run/checksum 混用'
fi
[[ -z $bundle_checksum || $bundle_checksum =~ ^[0-9a-f]{64}$ ]] || argument_error '--bundle-checksum 必须是64位小写十六进制'
[[ -z $expected_image_id || $expected_image_id =~ ^sha256:[0-9a-f]{64}$ ]] || argument_error '--expected-dbt-image-id 格式错误'
[[ $command_timeout =~ ^[1-9][0-9]{0,2}$ ]] && ((command_timeout <= 300)) || argument_error '--timeout 范围为1..300'
[[ $build_action == build || $build_action == run-empty ]] || argument_error '--build-action 仅支持 build/run-empty'
for value in "$dbt_container" "$scheduler_container"; do
    [[ $value =~ ^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$ ]] || argument_error '容器名格式错误'
done
[[ $dag_id =~ ^[A-Za-z0-9_.-]{1,250}$ ]] || argument_error '--dag-id 格式错误'
[[ -z $run_id || $run_id =~ ^[A-Za-z0-9_.:+@=~-]{1,250}$ ]] || argument_error '--run-id 格式错误'
[[ $since =~ ^[A-Za-z0-9_.:+-]{1,64}$ ]] || argument_error '--since 格式错误'
for value in "$stack_root" "$reference_root" "$output" "$package_root"; do
    [[ $value != *$'\n'* && $value != *$'\r'* && $value != *$'\t'* ]] || argument_error '路径不能含控制字符'
done
if ((BASH_VERSINFO[0] < 4 || (BASH_VERSINFO[0] == 4 && BASH_VERSINFO[1] < 3))); then argument_error '需要 Bash 4.3 或以上版本'; fi

declare -A counts=([PASS]=0 [FAIL]=0 [WARN]=0 [INFO]=0 [SKIP]=0 [INCOMPLETE]=0)
if [[ -z $output ]]; then output=/var/tmp/dts-dbt-diagnose-$(date +%Y%m%d-%H%M%S)-$$.log; fi
# noclobber creates exclusively and refuses existing regular files / symlinks.
if [[ -e $output || -L $output ]] || ! { set -C; exec 3> "$output"; }; then
    printf '无法创建日志（路径必须不存在）：%s\n' "$output" >&2
    exit 2
fi
emit() {
    local status=$1 section=$2 details=${3:-}
    counts[$status]=$((counts[$status] + 1))
    printf '[%s] %s %s\n' "$status" "$section" "$details" >&3
    printf '[%s] %s\n' "$status" "$section"
    classify_event "$status" "$section" "$details"
}

# ---------------------------------------------------------------------------
# 诊断结论：把检查结果归到固定的问题编号 D1–D11，结束时给出处理顺序和
# 首要问题的处理命令。脚本只打印命令，不执行。编号、标题与同目录
# dts-dbt-diagnose.html 中的章节一一对应（id="D1"…）。
# ---------------------------------------------------------------------------
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
finding_order=(D1 D3 D2 D7 D6 D5 D4 D8 D9 D10 D11)
declare -A finding_evidence=()
d2_confirmed=false        # 镜像或镜像内文件的直接证据；仅有任务日志错误码时为 false
seccomp_relaxed=unknown   # dts-dbt 容器是否带 seccomp=unconfined（或 privileged）
legacy_compose=false
formal_dbt_tag= image_archive= compose_file_name= dbt_project_label=
record_finding() {
    local code=$1 evidence=$2
    if [[ -z ${finding_evidence[$code]:-} ]]; then finding_evidence[$code]=$evidence
    elif [[ " ${finding_evidence[$code]} " != *" $evidence "* ]]; then finding_evidence[$code]+=" $evidence"; fi
}
# 任务日志/采集标记里的错误码；只扫描日志类小节，避免把 possible_error_code 当成已发生的错误。
classify_markers() {
    local text=$1 source=$2 code rest=$1
    while [[ $rest =~ (DBT_[A-Z0-9_]+|MODEL_[A-Z0-9_]+|MATERIALIZATION_[A-Z0-9_]+) ]]; do
        code=${BASH_REMATCH[1]}
        rest=${rest#*"$code"}
        case $code in
            DBT_RUNTIME_VERIFIER_UNAVAILABLE|DBT_RUNTIME_VERIFIER_FAILED|DBT_MANAGED_LOCK_UNAVAILABLE)
                record_finding D2 "$source:$code" ;;
            DBT_RUNTIME_THREAD_*) record_finding D4 "$source:$code" ;;
            DBT_MANAGED_MOUNT_INVALID|DBT_MANAGED_PROFILE_*|DBT_MANAGED_STATE_*|DBT_MANAGED_OUTPUT_*|DBT_MANAGED_RUN_ACTIVE|DBT_MANAGED_STOP_UNCONFIRMED)
                record_finding D3 "$source:$code" ;;
            DBT_MANAGED_PROJECT_*) record_finding D7 "$source:$code" ;;
            DBT_MANAGED_ARGUMENTS_INVALID|DBT_MANAGED_ACTION_INVALID) record_finding D6 "$source:$code" ;;
            MATERIALIZATION_*|MODEL_STRUCTURE_PROJECT_OBSOLETE|DBT_MANAGED_RUN_ID_INVALID|DBT_MANAGED_BUNDLE_INVALID|DBT_MANAGED_TARGET_INVALID|DBT_MANAGED_SELECTOR_INVALID)
                record_finding D8 "$source:$code" ;;
            DBT_PROCESS_NO_ARTIFACTS|MODEL_DBT_ARTIFACT_INVALID) record_finding D9 "$source:$code" ;;
        esac
    done
    [[ $text != *thread_creation_failed* ]] || record_finding D4 "$source:thread_creation_failed"
    [[ $text != *oci_exec_failed* ]] || record_finding D1 "$source:oci_exec_failed"
    [[ $text != *compilation_error* ]] || record_finding D9 "$source:compilation_error"
    [[ $text != *database_error* ]] || record_finding D9 "$source:database_error"
    [[ $text != *connection_failed* ]] || record_finding D9 "$source:connection_failed"
    [[ $text != *out_of_memory* ]] || record_finding D10 "$source:out_of_memory"
}
classify_event() {
    local status=$1 section=$2 details=$3
    case "$status:$section" in
        INCOMPLETE:dbt_checks|INCOMPLETE:dbt_probes) record_finding D1 "$section" ;;
        FAIL:env_vs_imgversion:IMAGE_DBT|FAIL:env_vs_package:IMAGE_DBT|FAIL:image_name_vs_imgversion|FAIL:image_vs_delivery_id|FAIL:running_image_vs_current_tag|FAIL:legacy_dbt_image|FAIL:formal_dbt_image_missing|FAIL:precheck_flock)
            record_finding D2 "$section"; d2_confirmed=true ;;
        FAIL:runtime_file_availability)
            if [[ $details == *verify-dbt-runtime* || $details == */opt/dts-runtime/* ]]; then record_finding D2 "$section"; d2_confirmed=true; fi
            if [[ $details == *run-model-build.sh* || $details == */opt/dbt/macros/* ]]; then record_finding D6 "$section"; fi ;;
        INCOMPLETE:verifier_direct)
            # 线程失败会让自检程序本身崩溃；此时先按 D3/D4 处理，不把它算成镜像问题。
            if [[ -z ${finding_evidence[D3]:-}${finding_evidence[D4]:-} ]]; then record_finding D2 "$section"; d2_confirmed=true; fi ;;
        FAIL:required_mount:*|FAIL:precheck_container_mount:*|FAIL:compose_dbt_service) record_finding D3 "$section" ;;
        FAIL:thread_creation)
            if [[ $seccomp_relaxed == false ]] && $legacy_compose; then record_finding D3 "$section"; else record_finding D4 "$section"; fi ;;
        WARN:test_x_disagrees_with_execution) record_finding D5 "$section" ;;
        FAIL:reference_mismatch|FAIL:reference_runtime_files|FAIL:host_runtime_missing|FAIL:precheck_run_empty_support)
            record_finding D6 "$section" ;;
        FAIL:container_wrapper_vs_host|FAIL:scheduler_factory_vs_host|WARN:dbt_host_project_path|FAIL:platform_dbt_project_visibility|WARN:scheduler_dbt_target)
            record_finding D7 "$section" ;;
        FAIL:precheck_project_*|FAIL:bundle_identity|FAIL:precheck_structure_build_marker|FAIL:run_artifact_path)
            record_finding D8 "$section" ;;
        FAIL:artifact_shape:*) record_finding D9 "$section" ;;
        WARN:host_capacity|WARN:host_inodes) record_finding D10 "$section" ;;
        INCOMPLETE:*) record_finding D11 "$section" ;;
    esac
    case "$section" in
        scheduler_log_markers|airflow_exact_run|exact_project_artifacts|*:markers) classify_markers "$details" "$section" ;;
    esac
}
finding_title() {
    case $1 in
        D1) printf '%s' 'dts-dbt 容器不存在或没有运行' ;;
        D2) printf '%s' 'dts-dbt 用的不是本版本镜像（例如 06patch 的 dts-dbt:1.11.2）' ;;
        D3) printf '%s' 'dts-dbt 容器定义是旧版本（缺少运行目录挂载或 seccomp 设置）' ;;
        D4) printf '%s' '容器内无法创建线程（安全策略或资源限制）' ;;
        D5) printf '%s' '启动脚本把自检程序误判为不可执行（麒麟 KySec 下的 [ -x ] 判断）' ;;
        D6) printf '%s' '运行文件与交付包不一致或缺失' ;;
        D7) printf '%s' '容器挂载的不是部署目录里的文件' ;;
        D8) printf '%s' '本次构建工程不完整或已过期' ;;
        D9) printf '%s' 'dbt 已经运行，模型 SQL 或数仓出错（不是运行环境问题）' ;;
        D10) printf '%s' '宿主机磁盘或内存不足' ;;
        D11) printf '%s' '诊断信息不全，部分检查没有完成' ;;
    esac
}
# 处理命令里的现场值。找不到时用尖括号占位，提示需要人工替换。
resolve_fix_values() {
    fix_ts=$(date +%Y%m%d-%H%M%S)
    fix_stack=$stack_root
    fix_pkg=${package_root:-<交付包解压目录>}
    fix_tag=${formal_dbt_tag:-<交付包 imgversion.conf 中 IMAGE_DBT 的值>}
    fix_tar=${image_archive:-<交付包 images 目录中的 dts-dbt 镜像 tar 文件>}
    fix_image_id=${expected_image_id:-<交付包 extra/release-manifest.json 中 dts-dbt 的 imageId>}
    fix_compose_file=${compose_file_name:-}
    if [[ -z $fix_compose_file ]]; then
        fix_compose_file=docker-compose-app.yml
        [[ -f $stack_root/docker-compose.legacy.yml ]] && fix_compose_file=docker-compose.legacy.yml
    fi
    if command -v docker-compose >/dev/null 2>&1; then fix_compose=docker-compose; else fix_compose='docker compose'; fi
    [[ -z $dbt_project_label ]] || fix_compose+=" -p $dbt_project_label"
    fix_compose+=" -f $fix_compose_file"
    fix_html="$script_dir/dts-dbt-diagnose.html"
    [[ -f $fix_html ]] || fix_html='dts-dbt-diagnose.html（与本脚本同一目录）'
}
print_finding_steps() {
    local code=$1
    case $code in
        D1) cat <<EOF
1. 查看容器状态：
   docker ps -a --filter name=^/dts-dbt\$ --format '{{.Names}} {{.Status}} {{.Image}}'
2. 状态是 Exited 时查看退出原因：
   docker logs --tail 50 dts-dbt
3. 只启动 dts-dbt（不影响其他服务）：
   cd $fix_stack && $fix_compose up -d --no-deps dts-dbt
4. 提示镜像不存在时，先按 D2 的第 1、2 步载入镜像，再执行第 3 步。
5. 重新运行本脚本。
EOF
        ;;
        D2) cat <<EOF
前提：Airflow 中没有正在运行的构建任务。只重建 dts-dbt，不影响其他服务。
1. 载入本版本 dbt 镜像：
   docker load -i $fix_tar
2. 核对镜像 ID，应为 $fix_image_id：
   docker image inspect $fix_tag --format '{{.Id}}'
3. 备份部署配置：
   cp -p $fix_stack/.env $fix_stack/.env.bak-$fix_ts
   cp -p $fix_stack/imgversion.conf $fix_stack/imgversion.conf.bak-$fix_ts
4. 把镜像名改成本版本，并确认两处都已改好：
   sed -i 's#^IMAGE_DBT=.*#IMAGE_DBT=$fix_tag#' $fix_stack/.env $fix_stack/imgversion.conf
   grep -H '^IMAGE_DBT=' $fix_stack/.env $fix_stack/imgversion.conf
5. 只重建 dts-dbt：
   cd $fix_stack && $fix_compose up -d --no-deps --force-recreate dts-dbt
6. 确认自检通过（输出中有 "status": "PASS"）：
   docker exec dts-dbt /usr/local/bin/verify-dbt-runtime --verify-install
7. 重新运行本脚本；没有 FAIL 后在页面重新发起构建。
EOF
            [[ -n $formal_dbt_tag ]] || printf '%s\n' '注意：没有找到交付包，镜像名和镜像文件无法自动填写。请把同一版本正式包解压后用 --package-root 指定再运行；不要继续使用 06patch 的 dts-dbt:1.11.2。'
        ;;
        D3) cat <<EOF
原因：升级器默认不覆盖现场 compose 文件。06patch 的 dts-dbt 定义没有 /run/dts-dbt-runtime 只读挂载，
鲲鹏旧版 Docker 还需要 seccomp=unconfined，否则 dbt 无法创建线程。
维护窗口内执行，会重启平台后端和 Airflow 调度。
1. 对比现场与交付包的 compose，重点看 dts-dbt、dts-platform、dts-airflow-scheduler 三段：
   diff -u $fix_stack/$fix_compose_file $fix_pkg/dts-stack/$fix_compose_file > /var/tmp/compose-diff-$fix_ts.txt
   less /var/tmp/compose-diff-$fix_ts.txt
2. 备份现场 compose：
   cp -p $fix_stack/$fix_compose_file $fix_stack/$fix_compose_file.bak-$fix_ts
3. 换成交付包里的 compose；第 1 步差异中如有现场特有的端口、数据目录或额外挂载，先抄到新文件再替换：
   cp $fix_pkg/dts-stack/$fix_compose_file $fix_stack/$fix_compose_file
4. 重建这三个服务：
   cd $fix_stack && $fix_compose up -d --no-deps --force-recreate dts-dbt dts-platform dts-airflow-scheduler
5. 确认挂载和安全设置（应看到 /run/dts-dbt-runtime rw=false；legacy 部署应看到 seccomp=unconfined）：
   docker inspect -f '{{range .Mounts}}{{.Destination}} rw={{.RW}}{{"\n"}}{{end}}{{.HostConfig.SecurityOpt}}' dts-dbt
6. 重新运行本脚本。
EOF
        ;;
        D4) cat <<EOF
1. 结论中同时有 D3 时，先处理 D3（鲲鹏旧版 Docker 需要 seccomp=unconfined）。
2. 查看进程数和内存限制：
   docker inspect -f 'pids={{.HostConfig.PidsLimit}} memory={{.HostConfig.Memory}}' dts-dbt
   cat /proc/sys/kernel/threads-max /proc/sys/kernel/pid_max; free -m
3. 查看麒麟安全状态：getstatus
   处于开启状态时，请安全管理员按单位规定把 docker、containerd 及容器进程加入可信名单；
   或经批准后临时切到软模式验证（一般为 setstatus softmode，以现场系统手册为准），验证后按规定恢复。
4. 可用内存不足 1G 时先释放内存。
5. 确认能创建线程（应输出 THREAD_OK）：
   docker exec dts-dbt python3 -c 'import threading;t=threading.Thread(target=lambda:None);t.start();t.join();print("THREAD_OK")'
6. 重新运行本脚本。
EOF
        ;;
        D5) cat <<EOF
原因：11-07 之前的启动脚本用 [ -x ] 判断自检程序，在麒麟 KySec 下会误判，退出码 64（DBT_RUNTIME_VERIFIER_UNAVAILABLE）。
新版本改为直接执行。启动脚本必须和平台、Airflow 工厂同版本更新，不要单独替换这一个文件。
1. 确认交付包里的启动脚本是新版（输出 0 才是新版；输出 1 说明交付包也是旧版，需要换包）：
   grep -c '\[ -x "\$RUNTIME_VERIFIER" \]' $fix_pkg/dts-stack/services/dts-dbt/run-model-build.sh
2. 按 D6 的步骤用升级器更新运行文件和镜像。
3. 确认部署目录已是新版（输出 0）：
   grep -c '\[ -x "\$RUNTIME_VERIFIER" \]' $fix_stack/services/dts-dbt/run-model-build.sh
4. 重新运行本脚本。
EOF
        ;;
        D6) cat <<EOF
用交付包自带的升级器更新，不要从开发机或容器里拷文件。apply 会停止并重启整套服务，并冷备份数据库，需在维护窗口执行。
1. 生成升级计划：
   cd $fix_pkg/dts-stack && ./bin/dts-upgrade-lite plan --target $fix_stack --source $fix_pkg/dts-stack --images-dir $fix_pkg/images --extra-dir $fix_pkg/extra
2. 打开终端提示的报告，核对 Runtime files 中 BACKUP_AND_UPDATE 的文件和镜像版本。
3. 暂停调度、等待运行中的任务结束后执行：
   cd $fix_pkg/dts-stack && ./bin/dts-upgrade-lite apply --target $fix_stack --source $fix_pkg/dts-stack --images-dir $fix_pkg/images --extra-dir $fix_pkg/extra --yes
4. 记下 apply 输出的报告和备份路径，用于回滚。
5. 升级器不会覆盖现场 compose；完成后重新运行本脚本，若出现 D3 再按 D3 处理。
EOF
        ;;
        D7) cat <<EOF
原因：容器是从别的目录（如旧的 06patch 目录）或旧配置创建的，平台和 dbt 看到的不是同一份文件。
1. 查看挂载来源，除 /dev/shm 外都应在 $fix_stack 下：
   for c in dts-dbt dts-platform dts-airflow-scheduler; do docker inspect -f '{{.Name}}{{range .Mounts}} {{.Source}}->{{.Destination}}{{end}}' \$c; done
2. 查看容器属于哪个 compose 项目和目录：
   docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}} {{index .Config.Labels "com.docker.compose.project.working_dir"}}' dts-dbt
3. 在部署目录重建这些服务（维护窗口内执行）：
   cd $fix_stack && $fix_compose up -d --no-deps --force-recreate dts-dbt dts-platform dts-airflow-scheduler dts-airflow-webserver dts-airflow-triggerer
4. 提示容器名已被占用（容器属于其他项目）时，这几个容器不保存数据，可先删除容器再执行第 3 步：
   docker stop <容器名> && docker rm <容器名>
   不要执行 down -v，不要删除数据卷或 services/*/data。
5. 重新运行本脚本。
EOF
        ;;
        D8) cat <<EOF
1. 不要重试这次失败的 Airflow 任务，也不要手工修改 $fix_stack/services/dts-dbt/.dts-scoped-runs 下的文件。
2. 在建模页面对该模型重新发起构建（结构构建就重新点“建表”），平台会生成新的工程。
3. 新任务仍失败时，用新的 job 号重新运行本脚本：
   bash $script_dir/dts-dbt-diagnose.sh --job-id <新的 job 号>
EOF
        ;;
        D9) cat <<EOF
运行环境正常，dbt 已经开始执行，需要看 dbt 自己的报错：
1. 打开失败任务的 dbt_build 日志（路径以现场 compose 的日志挂载为准），找第一条以 "dbt |" 开头、含 ERROR 的行：
   $fix_stack/logs/airflow/dag_id=<DAG>/run_id=<RUN>/task_id=dbt_build/attempt=<次数>.log
2. Compilation Error、引用了不存在的模型：修改模型或重新导入完整的包。
3. relation ... does not exist：上游表没有建好，先确认上游 ODS 和模型已构建（页面上的 ODS 阻断见指导说明）。
4. 连接或密码错误：核对数仓连接配置。
5. 修正后在页面重新发起构建。
EOF
        ;;
        D10) cat <<EOF
1. 查看空间和内存：
   df -h $fix_stack /var/tmp /dev/shm; df -i $fix_stack; free -m
2. 按现场归档要求清理 $fix_stack/logs 下的过期日志；不要删除 services/*/data 和数据库目录。
3. 重新运行本脚本。
EOF
        ;;
        D11) cat <<EOF
1. 用 root 运行本脚本；Docker 响应慢时加 --timeout 120。
2. 要定位某次失败任务，加 --job-id <job 号>（任务日志 "Failed to execute job 835" 中的 835）。
3. 诊断日志中标为 INCOMPLETE 的项说明了哪一步没有完成。
EOF
        ;;
    esac
}
report_findings() {
    local code found=() number=0 first
    # 有自检程序且能直接运行时，任务日志里的 VERIFIER_UNAVAILABLE 来自 [ -x ] 误判（D5），不是镜像问题。
    if [[ -n ${finding_evidence[D5]:-} ]] && ! $d2_confirmed; then unset 'finding_evidence[D2]'; fi
    for code in "${finding_order[@]}"; do [[ -z ${finding_evidence[$code]:-} ]] || found+=("$code"); done
    resolve_fix_values
    printf '\n========== 诊断结论 ==========\n'
    if ((${#found[@]} == 0)); then
        if ((counts[FAIL] == 0)); then
            printf '%s\n' '未发现 dbt 运行环境问题。'
            [[ -n $job_id$run_id ]] || printf '%s\n' '页面构建仍失败时，用失败任务的 job 号重新运行：bash dts-dbt-diagnose.sh --job-id <job 号>'
        else
            printf '%s\n' '有 FAIL 项但没有对应的处理编号，请对照诊断日志和指导说明人工判断。'
        fi
    else
        printf '发现 %s 个问题，按下面的顺序处理（处理完一个就重新运行本脚本）：\n' "${#found[@]}"
        for code in "${found[@]}"; do
            number=$((number + 1))
            printf '  %s. %s %s\n     依据：%s\n' "$number" "$code" "$(finding_title "$code")" "${finding_evidence[$code]}"
        done
        first=${found[0]}
        printf '\n---------- 首要问题 %s 的处理步骤 ----------\n' "$first"
        print_finding_steps "$first"
        printf '\n其余问题的处理方法见：%s 中的对应编号。\n' "$fix_html"
    fi
    printf '%s\n' '本脚本只打印命令，不会执行任何处理。'
}
finish() {
    local result=0
    ((counts[FAIL])) && result=1
    ((counts[INCOMPLETE])) && result=2
    printf '[INFO] summary PASS=%s FAIL=%s WARN=%s INCOMPLETE=%s SKIP=%s INFO=%s\n' \
        "${counts[PASS]}" "${counts[FAIL]}" "${counts[WARN]}" "${counts[INCOMPLETE]}" "${counts[SKIP]}" "${counts[INFO]}" >&3
    printf '%s\n' 'PASS仅代表对应检查；WARN/SKIP需核对，INCOMPLETE不是通过。该日志不等于模型构建验收。' >&3
    local conclusion
    conclusion=$(report_findings)
    printf '%s\n' "$conclusion" >&3
    printf '%s\n' "$conclusion"
    exec 3>&-
    printf '诊断日志：%s\n' "$output"
    exit "$result"
}
trap 'emit INCOMPLETE interrupted "signal_received"; finish' INT TERM HUP

# Only fixed categories/error codes/counts are relayed, never the original line.
log_markers() {
    awk '
    {
        gsub(/\033\[[0-9;?]*[ -\/]*[@-~]/, "")
        rest=$0; item=""; lower=tolower($0)
        if ($0 ~ /FAILED|Error|ERROR|Exception|exited with code/) {
            while (match(rest, /(DBT_|MODEL_|MATERIALIZATION_)[A-Z0-9_]+/)) {
                code=substr(rest,RSTART,RLENGTH)
                if (length(code)<=96) item=item " code=" code
                rest=substr(rest,RSTART+RLENGTH)
            }
        }
        if (match($0, /dbt build process exited with code -?[0-9]+/)) {
            value=substr($0,RSTART,RLENGTH); sub(/.*code /,"",value); item=item " dbt_exit_code=" value
        }
        if (lower ~ /can.t start new thread|cannot start new thread/) item=item " thread_creation_failed"
        if (lower ~ /permission denied|operation not permitted/) item=item " permission_denied"
        if (lower ~ /oci runtime exec failed/) item=item " oci_exec_failed"
        if (lower ~ /compilation error|parsing error/) item=item " compilation_error"
        if (lower ~ /database error/) item=item " database_error"
        if (lower ~ /connection refused|could not connect|connection timed out/) item=item " connection_failed"
        if (lower ~ /out of memory|memoryerror|oom-kill/) item=item " out_of_memory"
        if ($0 ~ /Running with dbt=/) item=item " dbt_started"
        if ($0 ~ /MODEL_DBT_ARTIFACT_INVALID/) item=item " artifact_invalid"
        if (match($0,/PASS=[0-9]+[[:space:]]+WARN=[0-9]+[[:space:]]+ERROR=[0-9]+[[:space:]]+SKIP=[0-9]+[[:space:]]+TOTAL=[0-9]+/)) item=item " " substr($0,RSTART,RLENGTH)
        if (item!="") {
            stamp=""
            if (match($0,/[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9][T ][0-9][0-9]:[0-9][0-9]:[0-9][0-9]/)) stamp=" time=" substr($0,RSTART,RLENGTH)
            lines[++n]="line=" NR stamp item
        }
    }
    END { first=n>80?n-79:1; for(i=first;i<=n;i++) print lines[i] }'
}

captured=
capture() {
    local section=$1 rc
    shift
    captured=$(timeout -k 2 "$command_timeout" "$@" 2>&1)
    rc=$?
    if ((rc)); then
        emit INCOMPLETE "$section" "returncode=$rc raw_output_omitted=true"
        if ((rc == 124 || rc == 137)); then emit INFO "$section:timeout" "seconds=$command_timeout; docker客户端超时，容器探测进程可能稍后自行结束。"; fi
        local markers
        markers=$(printf '%s\n' "$captured" | log_markers)
        [[ -z $markers ]] || emit INFO "$section:markers" "$markers"
        captured=
        return 1
    fi
}

for dependency in timeout awk sed stat sha256sum date uname df readlink; do
    if ! command -v "$dependency" >/dev/null 2>&1; then
        emit INCOMPLETE host_dependency "missing=$dependency"
    fi
done
((counts[INCOMPLETE])) && finish
script_sha=$(sha256sum -- "${BASH_SOURCE[0]}"); script_sha=${script_sha%% *}
emit INFO scope "version=6-shell script_sha256=$script_sha collected_at_utc=$(date -u +%FT%TZ) architecture=$(uname -m) kernel=$(uname -r)"
printf '[INFO] stack_root %q\n' "$stack_root" >&3
emit INFO writes '仅本诊断日志；不构建、不重启、不安装、不修改配置；不读取profile/XCom。'
emit INFO dependencies 'host=Bash+Docker+GNU_tools container=dbt/Airflow_builtin_python3; host_python=false host_jq=false'

# 交付包：显式指定或在脚本目录附近自动查找。只读取，用来填处理命令和比对依据。
is_package_root() { [[ -f $1/dts-stack/services/dts-dbt/run-model-build.sh && -f $1/dts-stack/imgversion.conf ]]; }
if [[ -n $package_root ]]; then
    package_root=$(readlink -m -- "$package_root")
    is_package_root "$package_root" || argument_error "--package-root 不是交付包解压目录（缺少 dts-stack/imgversion.conf 或运行脚本）"
else
    for candidate in "$script_dir" "$script_dir/.." "$script_dir/../.."; do
        candidate=$(readlink -m -- "$candidate")
        if is_package_root "$candidate" && [[ $candidate/dts-stack != "$(readlink -m -- "$stack_root")" ]]; then
            package_root=$candidate; break
        fi
    done
fi
if [[ -n $package_root ]]; then
    emit INFO package_root "$package_root"
    [[ -n $reference_root ]] || reference_root=$package_root/dts-stack
    package_dbt_tag=$(sed -nE "s/^[[:space:]]*IMAGE_DBT[[:space:]]*=[[:space:]]*['\"]?([A-Za-z0-9][A-Za-z0-9._:\/@-]{0,255})['\"]?[[:space:]]*$/\1/p" "$package_root/dts-stack/imgversion.conf" | tail -n 1)
    formal_dbt_tag=$package_dbt_tag
    for manifest in "$package_root/extra/release-manifest.json" "$package_root/misc/release-manifest.json"; do
        [[ -n $formal_dbt_tag && -f $manifest ]] || continue
        # write-release-metadata.py 以 indent=2 输出：archive → imageId → tags，同一记录内顺序固定。
        manifest_row=$(awk -v tag="\"$formal_dbt_tag\"" '
            /"archive"[[:space:]]*:/ {a=$0; sub(/.*"archive"[[:space:]]*:[[:space:]]*"/,"",a); sub(/".*/,"",a)}
            /"imageId"[[:space:]]*:/ {id=$0; sub(/.*"imageId"[[:space:]]*:[[:space:]]*"/,"",id); sub(/".*/,"",id)}
            index($0, tag) {print id "\t" a; exit}' "$manifest")
        manifest_id=${manifest_row%%$'\t'*} manifest_archive=${manifest_row#*$'\t'}
        if [[ $manifest_id =~ ^sha256:[0-9a-f]{64}$ ]]; then
            [[ -n $expected_image_id ]] || expected_image_id=$manifest_id
            [[ $manifest_archive =~ ^[A-Za-z0-9._-]+\.tar$ && -f $package_root/images/$manifest_archive ]] && image_archive=$package_root/images/$manifest_archive
            emit INFO package_dbt_image "tag=$formal_dbt_tag image_id=$manifest_id archive=${manifest_archive:-none}"
        fi
        break
    done
else
    emit WARN package_root '没有找到交付包；处理命令中的镜像名、镜像文件和包路径无法自动填写，可用--package-root指定。'
fi
# 镜像文件也可能单独放在脚本目录（docker save 命名：仓库名中的 / 和 : 换成 _）。
if [[ -z $image_archive && -n $formal_dbt_tag ]]; then
    for candidate in "$script_dir/${formal_dbt_tag//[\/:]/_}"*.tar; do
        [[ -f $candidate ]] && { image_archive=$candidate; break; }
    done
fi
if [[ -r /etc/os-release ]]; then
    os_summary=$(awk -F= '$1=="ID" || $1=="VERSION_ID" {gsub(/[^A-Za-z0-9._=-]/,"",$0); print}' /etc/os-release)
    emit INFO host_os "$os_summary"
fi
if command -v getstatus >/dev/null 2>&1; then
    if capture kysec getstatus; then
        kysec=$(printf '%s\n' "$captured" | sed -nE 's/^[[:space:]]*[Kk][Yy][Ss][Ee][Cc][[:space:]]+[Ss][Tt][Aa][Tt][Uu][Ss][[:space:]]*:[[:space:]]*([A-Za-z]+)[[:space:]]*$/\1/p')
        kysec=${kysec,,}
        if [[ $kysec =~ ^(disabled|enabled|enforcing|permissive)$ ]]; then
            emit INFO kysec "status=$kysec; 仅状态，不能据此认定本次故障根因。"
        else emit INCOMPLETE kysec 'unrecognized_status raw_output_omitted=true'; fi
    fi
else emit SKIP kysec 'getstatus_not_found；命令缺失不等于KySec关闭。'; fi
if command -v getenforce >/dev/null 2>&1 && capture selinux getenforce; then
    [[ $captured =~ ^(Enforcing|Permissive|Disabled)$ ]] && emit INFO selinux "$captured"
fi
for path in "$stack_root" /dev/shm /var/tmp; do
    [[ -d $path ]] || continue
    if capture host_capacity df -Pk -- "$path"; then
        capacity=$(printf '%s\n' "$captured" | awk 'NR==2 && $2~/^[0-9]+$/ && $4~/^[0-9]+$/ {print "total_kib=" $2 " free_kib=" $4}')
        emit INFO host_capacity "$capacity"
        free_kib=${capacity##*free_kib=}
        [[ $free_kib =~ ^[0-9]+$ ]] && ((free_kib < 102400)) && emit WARN host_capacity 'free_space_below_100MiB'
    fi
    if capture host_inodes df -Pi -- "$path"; then
        inodes=$(printf '%s\n' "$captured" | awk 'NR==2 && $4~/^[0-9]+$/ {print $4}')
        emit INFO host_inodes "free_inodes=$inodes"
        [[ $inodes == 0 ]] && emit WARN host_inodes 'no_free_inodes'
    fi
done
if [[ -r /proc/meminfo ]]; then
    memory=$(awk '/^(MemTotal|MemAvailable|MemFree|SwapTotal|SwapFree):[[:space:]]+[0-9]+ kB$/ {print}' /proc/meminfo)
    emit INFO host_memory "$memory"
fi

# Do not source .env or imgversion.conf. Read only validated declarations.
declare -A versions=()
read_declarations() {
    local base=$1 prefix=$2 file line key value
    for file in imgversion.conf .env; do
        [[ -f $base/$file ]] || continue
        while IFS= read -r line || [[ -n $line ]]; do
            line=${line%$'\r'}
            if [[ $line =~ ^(IMAGE_DBT|IMAGE_AIRFLOW)[[:space:]]*=[[:space:]]*[\'\"]?([A-Za-z0-9][A-Za-z0-9._:/@-]{0,255})[\'\"]?[[:space:]]*$ ]]; then
                key=${BASH_REMATCH[1]} value=${BASH_REMATCH[2]}
                emit INFO "$prefix:$file:$key" "$value"
                if [[ $prefix == declared_images ]]; then versions["$file:$key"]=$value
                else versions["reference:$file:$key"]=$value; fi
            elif [[ $file == .env && $line =~ ^(LEGACY_STACK|DEPLOY_MODE)[[:space:]]*=[[:space:]]*[\'\"]?(true|false|legacy|app|dev)[\'\"]?[[:space:]]*$ ]]; then
                emit INFO "$prefix:deployment_mode:${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}"
            fi
        done < "$base/$file"
    done
}
read_declarations "$stack_root" declared_images
[[ -z $reference_root ]] || read_declarations "$reference_root" reference_images
for key in IMAGE_DBT IMAGE_AIRFLOW; do
    formal=${versions[imgversion.conf:$key]:-} installed=${versions[.env:$key]:-}
    if [[ -n $formal && -n $installed ]]; then
        status=FAIL; [[ $formal == "$installed" ]] && status=PASS
        emit "$status" "env_vs_imgversion:$key" "formal=$formal env=$installed"
    fi
done
# 交付包声明的 dbt 镜像才是本版本的标准；部署目录的 imgversion.conf 可能是从 06patch 拷来的。
[[ -n $formal_dbt_tag ]] || formal_dbt_tag=${versions[imgversion.conf:IMAGE_DBT]:-}
package_tag=${versions[reference:imgversion.conf:IMAGE_DBT]:-}
installed_tag=${versions[.env:IMAGE_DBT]:-${versions[imgversion.conf:IMAGE_DBT]:-}}
if [[ -n $package_tag && -n $installed_tag ]]; then
    status=FAIL; [[ $package_tag == "$installed_tag" ]] && status=PASS
    emit "$status" env_vs_package:IMAGE_DBT "package=$package_tag deployed=$installed_tag"
fi
for key in .env:IMAGE_DBT imgversion.conf:IMAGE_DBT; do
    if [[ ${versions[$key]:-} == *1.11.2* ]]; then
        emit FAIL legacy_dbt_image "${key%%:*} 声明 ${versions[$key]}，这是 06patch 的 dbt 镜像，缺少本版本的自检程序。"
    fi
done
compose=$stack_root/docker-compose.legacy.yml
if [[ -f $compose ]]; then
    hash=$(sha256sum -- "$compose"); hash=${hash%% *}
    compose_info=$(awk '
        /^  dts-dbt:[[:space:]]*$/ {selected=1; found=1; next}
        selected && /^  [A-Za-z0-9_-]+:/ {selected=0}
        selected && /seccomp=unconfined/ && !/^[[:space:]]*#/ {seccomp=1}
        selected && /\/run\/dts-dbt-runtime/ && !/^[[:space:]]*#/ {runtime=1}
        END {print "dbt_service_found=" (found?"true":"false") " dbt_seccomp_unconfined_in_source=" (seccomp?"true":"false") " dbt_runtime_mount_in_source=" (runtime?"true":"false")}' "$compose")
    emit INFO installed_legacy_compose "sha256=$hash $compose_info; 实际配置以docker_inspect为准。"
    if [[ $compose_info == *dbt_service_found=true* ]]; then
        missing=
        [[ $compose_info == *dbt_runtime_mount_in_source=true* ]] || missing+=' runtime_mount'
        [[ $compose_info == *dbt_seccomp_unconfined_in_source=true* ]] || missing+=' seccomp_unconfined'
        if [[ -n $missing ]]; then
            emit FAIL compose_dbt_service "docker-compose.legacy.yml 的 dts-dbt 缺少:$missing；多为升级时保留了 06patch 的 compose。"
        fi
    fi
fi

runtime_files=(
    services/dts-dbt/run-model-build.sh
    services/dts-airflow/extra/dts_runtime/dbt_task_factory.py
    services/dts-dbt/macros/dts_platform/get_custom_schema.sql
    services/dts-dbt/macros/dts_platform/dts_schema_only.sql
    services/dts-dbt/macros/dts_platform/dts_structure_create.sql
    services/dts-dbt/macros/dts_platform/dts_empty_ref.sql
    services/dts-dbt/macros/dts_platform/ensure_date_helpers.sql
    services/dts-dbt/macros/dts_platform/parse_date_safe.sql
    services/dts-dbt/macros/dts_platform/parse_numeric_safe.sql
    services/dts-dbt/macros/dts_platform/nullif_placeholder.sql
    services/dts-dbt/macros/dts_platform/truncate_relation.sql
    services/dts-dbt/macros/dts_platform/dts_unique_combination.sql
)
declare -A actual_hash=()
file_hash() {
    local path=$1 metadata
    file_digest=
    if [[ -L $path ]]; then file_state=symlink
    elif [[ ! -f $path ]]; then file_state=missing_or_not_regular
    elif metadata=$(stat -c 'mode=%a bytes=%s' -- "$path" 2>/dev/null); then
        file_state=$metadata
        if [[ ${metadata##*bytes=} =~ ^[0-9]+$ ]] && ((${metadata##*bytes=} <= 2097152)); then
            if capture runtime_hash sha256sum -- "$path"; then
                file_digest=${captured%% *}
                [[ $file_digest =~ ^[0-9a-f]{64}$ ]] || file_digest=
            fi
        fi
    else file_state=unreadable; fi
}
comparable=0 unavailable=0 mismatches=0
for relative in "${runtime_files[@]}"; do
    file_hash "$stack_root/$relative"
    actual_hash[$relative]=$file_digest
    emit INFO "host_runtime_file:$relative" "$file_state sha256=$file_digest"
    if [[ $relative != */macros/* && $file_state == missing_or_not_regular ]]; then
        emit FAIL host_runtime_missing "$relative"
    fi
    if [[ -n $reference_root ]]; then
        file_hash "$reference_root/$relative"
        emit INFO "reference_runtime_file:$relative" "$file_state sha256=$file_digest"
        if [[ -z $file_digest ]]; then
            ((unavailable+=1)); emit WARN reference_unavailable "$relative"
        else
            ((comparable+=1))
            if [[ $file_digest != "${actual_hash[$relative]}" ]]; then
                ((mismatches+=1)); emit FAIL reference_mismatch "$relative"
            fi
        fi
    fi
done
if [[ -z $reference_root ]]; then emit SKIP reference_runtime_files '未指定--reference-root，无法确认交付一致性。'
else
    status=PASS
    ((unavailable)) && status=WARN
    ((comparable==0)) && status=INCOMPLETE
    ((mismatches)) && status=FAIL
    emit "$status" reference_runtime_files "compared=$comparable unavailable=$unavailable mismatches=$mismatches; 部分公共宏由平台生成，未含于参考包的项须另核对。"
fi

if ! command -v docker >/dev/null 2>&1; then emit INCOMPLETE docker docker_not_found; finish; fi
if capture docker_version docker version --format 'DTS_VERSION {{.Server.Version}} {{.Server.APIVersion}} {{.Server.Os}} {{.Server.Arch}}'; then
    while IFS= read -r line; do
        [[ $line =~ ^DTS_VERSION[[:space:]][A-Za-z0-9._/+[:space:]-]+$ ]] && emit INFO docker_version "${line#DTS_VERSION }"
    done <<< "$captured"
fi

declare -A dbt=() scheduler=() platform=()
inspect_container() {
    local name=$1 target=$2 line kind key value observed=false
    local -n data=$target
    local template='DTS_FIELD{{printf "\t"}}image_id{{printf "\t"}}{{.Image}}
DTS_FIELD{{printf "\t"}}image_ref{{printf "\t"}}{{.Config.Image}}
DTS_FIELD{{printf "\t"}}running{{printf "\t"}}{{.State.Running}}
DTS_FIELD{{printf "\t"}}project{{printf "\t"}}{{index .Config.Labels "com.docker.compose.project"}}
DTS_FIELD{{printf "\t"}}security{{printf "\t"}}{{json .HostConfig.SecurityOpt}}
DTS_FIELD{{printf "\t"}}privileged{{printf "\t"}}{{.HostConfig.Privileged}}
DTS_FIELD{{printf "\t"}}compose_files{{printf "\t"}}{{index .Config.Labels "com.docker.compose.project.config_files"}}
{{range .Mounts}}DTS_MOUNT{{printf "\t"}}{{.Destination}}{{printf "\t"}}{{.Source}}{{printf "\t"}}{{.RW}}
{{end}}{{range .Config.Env}}{{if eq (index (split . "=") 0) "DTS_DBT_RUNTIME_CONTAINER_NAME"}}DTS_FIELD{{printf "\t"}}dbt_target{{printf "\t"}}{{.}}
{{end}}{{end}}DTS_DATA{{printf "\t"}}{"name":{{json .Name}},"id":{{json .Id}},"image_ref":{{json .Config.Image}},"image_id":{{json .Image}},"running":{{json .State.Running}},"status":{{json .State.Status}},"exit_code":{{json .State.ExitCode}},"oom_killed":{{json .State.OOMKilled}},"restart_count":{{json .RestartCount}},"started_at":{{json .State.StartedAt}},"created_at":{{json .Created}},"user":{{json .Config.User}},"security_opt":{{json .HostConfig.SecurityOpt}},"privileged":{{json .HostConfig.Privileged}},"apparmor_profile":{{json .AppArmorProfile}},"pids_limit":{{json .HostConfig.PidsLimit}},"memory_limit":{{json .HostConfig.Memory}},"ulimits":{{json .HostConfig.Ulimits}},"health":{{with (index .State "Health")}}{{json .Status}}{{else}}null{{end}},"compose_project":{{json (index .Config.Labels "com.docker.compose.project")}},"compose_service":{{json (index .Config.Labels "com.docker.compose.service")}},"compose_files":{{json (index .Config.Labels "com.docker.compose.project.config_files")}},"mounts":[{{range $i,$m:=.Mounts}}{{if $i}},{{end}}{"type":{{json $m.Type}},"source":{{json $m.Source}},"destination":{{json $m.Destination}},"rw":{{json $m.RW}}}{{end}}]}'
    capture "container:$name" docker inspect --format "$template" "$name" || return 1
    while IFS=$'\t' read -r kind key value extra; do
        case "$kind" in
            DTS_FIELD)
                case "$key" in image_id|image_ref|running|project|security|privileged|dbt_target|compose_files) data[$key]=$value ;; esac ;;
            DTS_MOUNT) data["mount:$key"]=$value; data["rw:$key"]=$extra ;;
            DTS_DATA) emit INFO "container:$name" "$key"; observed=true ;;
        esac
    done <<< "$captured"
    if ! $observed; then emit INCOMPLETE "container:$name" 'inspect_did_not_return_receipt'; return 1; fi
}
inspect_container "$dbt_container" dbt || { emit INCOMPLETE dbt_checks dbt_container_unavailable; finish; }
inspect_container "$scheduler_container" scheduler || :
if [[ ! ${dbt[image_id]:-} =~ ^sha256:[0-9a-f]{64}$ ]]; then
    emit INCOMPLETE dbt_image_identity invalid_image_id; finish
fi
# 处理命令沿用现场的 compose 项目名和文件。
[[ ${dbt[project]:-} =~ ^[A-Za-z0-9_.-]+$ ]] && dbt_project_label=${dbt[project]}
compose_label=${dbt[compose_files]:-}
compose_label=${compose_label%%,*}
compose_label=${compose_label##*/}
[[ $compose_label =~ ^docker-compose[A-Za-z0-9_.-]*\.ya?ml$ ]] && compose_file_name=$compose_label
if [[ $compose_file_name == docker-compose.legacy.yml ]] || [[ -z $compose_file_name && -f $stack_root/docker-compose.legacy.yml ]]; then
    legacy_compose=true
fi
if [[ ${dbt[image_ref]:-} == *1.11.2* ]]; then
    emit FAIL legacy_dbt_image "dts-dbt 正在使用 ${dbt[image_ref]}，这是 06patch 的 dbt 镜像，缺少本版本的自检程序。"
fi
if [[ -n $formal_dbt_tag && $formal_dbt_tag != "${dbt[image_ref]:-}" ]]; then
    timeout -k 2 "$command_timeout" docker image inspect --format '{{.Id}}' "$formal_dbt_tag" >/dev/null 2>&1
    case $? in
        0) emit INFO formal_dbt_image_present "$formal_dbt_tag 已载入但 dts-dbt 没有使用" ;;
        124|137) emit INCOMPLETE formal_dbt_image_check "timeout seconds=$command_timeout" ;;
        *) emit FAIL formal_dbt_image_missing "$formal_dbt_tag 尚未载入本机" ;;
    esac
fi
image_template='DTS_IMAGE {{json .Id}} {{json .RepoTags}} {{json .RepoDigests}} {{json .Os}} {{json .Architecture}} {{json .Created}}
{{range $k,$v:=.Config.Labels}}{{if or (eq $k "org.opencontainers.image.revision") (eq $k "com.yuzhi.dts.dbt.runtime.platform") (eq $k "com.yuzhi.dts.dbt.runtime.requirements-lock-sha256")}}DTS_LABEL {{$k}} {{json $v}}
{{end}}{{end}}DTS_ID {{.Id}}'
for reference in "${dbt[image_id]}" "${dbt[image_ref]:-}"; do
    if capture dbt_image docker image inspect --format "$image_template" "$reference"; then
        while IFS= read -r line; do
            case "$line" in
                'DTS_IMAGE '*) emit INFO dbt_image "${line#DTS_IMAGE }" ;;
                'DTS_LABEL '*) emit INFO dbt_image_label "${line#DTS_LABEL }" ;;
                'DTS_ID '*)
                    image_id=${line#DTS_ID }
                    if [[ $reference == "${dbt[image_ref]:-}" && $image_id =~ ^sha256:[0-9a-f]{64}$ ]]; then
                        status=FAIL; [[ $image_id == "${dbt[image_id]}" ]] && status=PASS
                        emit "$status" running_image_vs_current_tag "running=${dbt[image_id]} tag=$image_id"
                    fi ;;
            esac
        done <<< "$captured"
    fi
done
formal=${versions[imgversion.conf:IMAGE_DBT]:-}
if [[ -n $formal ]]; then
    status=FAIL; [[ $formal == "${dbt[image_ref]:-}" ]] && status=PASS
    emit "$status" image_name_vs_imgversion "formal=$formal running=${dbt[image_ref]:-}"
fi
if [[ -n $expected_image_id ]]; then
    status=FAIL; [[ $expected_image_id == "${dbt[image_id]}" ]] && status=PASS
    emit "$status" image_vs_delivery_id "expected=$expected_image_id running=${dbt[image_id]}"
else emit SKIP image_vs_delivery_id '未提供正式交付镜像ID，不能证明镜像内容一致。'; fi
for destination in /opt/dbt /run/dts-dbt-runtime; do
    expected_rw=true; [[ $destination == /run/dts-dbt-runtime ]] && expected_rw=false
    status=FAIL; [[ ${dbt[rw:$destination]:-} == "$expected_rw" ]] && status=PASS
    emit "$status" "required_mount:$destination" "rw=${dbt[rw:$destination]:-missing} expected=$expected_rw"
done
if [[ -n ${dbt[mount:/opt/dbt]:-} ]]; then
    actual_project=$(readlink -m -- "${dbt[mount:/opt/dbt]}")
    expected_project=$(readlink -m -- "$stack_root/services/dts-dbt")
    status=WARN; [[ $actual_project == "$expected_project" ]] && status=PASS
    emit "$status" dbt_host_project_path "actual=$actual_project expected=$expected_project"
fi
if [[ ${dbt[running]:-} != true ]]; then emit INCOMPLETE dbt_probes container_not_running; finish; fi
if capture verifier_test_x docker exec "$dbt_container" sh -c 'if [ -x /usr/local/bin/verify-dbt-runtime ]; then echo X_OK; else echo X_FAIL; fi'; then
    case "$captured" in X_OK) x_ok=true; emit PASS verifier_test_x X_OK ;;
        X_FAIL) x_ok=false; emit FAIL verifier_test_x X_FAIL ;;
        *) x_ok=unknown; emit INCOMPLETE verifier_test_x unrecognized_receipt ;; esac
else x_ok=unknown; fi
if [[ ${dbt[security]:-} != *'seccomp=unconfined'* && ${dbt[security]:-} != *'seccomp:unconfined'* && ${dbt[privileged]:-} != true ]]; then
    seccomp_relaxed=false
    emit WARN seccomp_configuration '未见seccomp=unconfined；需结合线程、cgroup、ulimit和实际失败判断。'
else
    seccomp_relaxed=true
fi

declare -A probe_values=()
container_probe() {
    local probe_name=$1 container=$2 row kind status section details events=0
    local -a environment=(
        -e PYTHONDONTWRITEBYTECODE=1 -e "DIAG_PROBE=$probe_name"
        -e "DIAG_TIMEOUT=$command_timeout" -e "DIAG_ACTION=$build_action" -e "DIAG_X_OK=$x_ok"
        -e "DIAG_HOST_WRAPPER_SHA=${actual_hash[services/dts-dbt/run-model-build.sh]:-}"
        -e "DIAG_HOST_FACTORY_SHA=${actual_hash[services/dts-airflow/extra/dts_runtime/dbt_task_factory.py]:-}"
        -e "DIAG_JOB=$job_id" -e "DIAG_DAG=$dag_id" -e "DIAG_RUN=$run_id"
        -e "DIAG_CHECKSUM=$bundle_checksum" -e "DIAG_RUN_GROUP=${probe_values[RUN_GROUP]:-}"
    )
    # Feed code on stdin, no code/temp files are copied into the container.
    if capture "probe:$probe_name" docker exec -i "${environment[@]}" "$container" python3 - <<'DTS_CONTAINER_PY'
import contextlib, io, json, os, re
from types import SimpleNamespace
from datetime import datetime, timedelta

MARKER_RULES = [('thread_creation_failed', "can't start new thread|cannot start new thread"), ('permission_denied', 'permission denied|operation not permitted'), ('oci_exec_failed', 'OCI runtime exec failed'), ('compilation_error', 'Compilation Error|Parsing Error'), ('database_error', 'Database Error'), ('connection_failed', 'connection refused|could not connect|connection timed out'), ('out_of_memory', 'out of memory|MemoryError|oom-kill'), ('dbt_started', 'Running with dbt='), ('artifact_invalid', 'MODEL_DBT_ARTIFACT_INVALID')]
MARKER_RULES = tuple((n, re.compile(p, re.I)) for n, p in MARKER_RULES)
def log_markers(text):
    found = []
    for number, line in enumerate(text.splitlines(), 1):
        line = re.sub(r'\x1b\[[0-9;?]*[ -/]*[@-~]', '', line)
        item = {"line_in_collected_tail": number}
        codes = re.findall(r"\b(?:DBT_|MODEL_|MATERIALIZATION_)[A-Z0-9_]{2,80}\b", line) if re.search(r"FAILED|Error|ERROR|Exception|exited with code", line) else []
        if codes:
            item["codes"] = sorted(set(codes))
        exit_code = re.search(r"dbt build process exited with code (-?\d+)", line)
        if exit_code:
            item["dbt_exit_code"] = int(exit_code.group(1))
        categories = [name for name, rule in MARKER_RULES if rule.search(line)]
        if categories:
            item["categories"] = categories
        counts = re.search(r"PASS=(\d+)\s+WARN=(\d+)\s+ERROR=(\d+)\s+SKIP=(\d+)\s+TOTAL=(\d+)", line)
        if counts:
            item["counts"] = dict(zip(("pass", "warn", "error", "skip", "total"), map(int, counts.groups())))
        if len(item) > 1:
            stamp = re.search(r"\b\d{4}-\d\d-\d\d[T ]\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)?", line)
            if stamp:
                item["time"] = stamp.group(0)
            found.append(item)
    return found[-80:]

def claude_runtime_prechecks(report, probe, action):
    """Render Claude's runtime preflight checks using existing read-only observations."""
    wrapper = probe['files'].get('/opt/dbt/run-model-build.sh', {})
    supported = wrapper.get('supports_run_empty')
    report.emit('PASS' if supported else 'FAIL' if action == 'run-empty' else 'WARN',
        'precheck_run_empty_support', {'supported': supported, 'build_action': action,
            'possible_error_code': 'DBT_MANAGED_ACTION_INVALID',
            'note': 'run-empty需要新版入口；普通build不以结构构建入口是否存在判定失败。'})
    report.emit('PASS' if probe['flock_available'] else 'FAIL', 'precheck_flock',
        {'available': probe['flock_available'], 'possible_error_code': 'DBT_MANAGED_LOCK_UNAVAILABLE'})
    mounts = {item['path']: item['flags'] for item in probe['mounts']}
    for path, flag in (('/opt/dbt', 'rw'), ('/run/dts-dbt-runtime', 'ro')):
        report.emit('PASS' if flag in mounts.get(path, []) else 'FAIL', 'precheck_container_mount:' + path,
            {'flags': mounts.get(path), 'required_flag': flag,
             'possible_error_code': 'DBT_MANAGED_MOUNT_INVALID'})
    report.emit('INFO', 'precheck_runtime_directory', {
        'exists': probe['profile_root_exists'], 'entry_count': probe.get('runtime_root_entry_count'),
        'entries': probe['runtime_lease_directories'],
        'note': '仅目录元数据，不读取连接配置。运行结束后租约会清理，目录为空本身不表示故障。'})

def claude_project_prechecks(report, artifacts, action):
    """Map scoped-project checks to wrapper error codes without executing the wrapper."""
    usable = artifacts['exists'] and not artifacts['symlink'] and not artifacts['parent_symlink']
    report.emit('PASS' if usable else 'FAIL', 'precheck_project_directory', {
        'usable': usable, 'possible_error_code': 'DBT_MANAGED_PROJECT_UNAVAILABLE'})
    if not usable:
        return
    report.emit('PASS' if artifacts['project_file_is_regular'] else 'FAIL', 'precheck_project_file', {
        'regular_file': artifacts['project_file_is_regular'], 'possible_error_code': 'DBT_MANAGED_PROJECT_INVALID'})
    for field, code in (('symlink_count', 'MATERIALIZATION_BUNDLE_CONFLICT'),
                        ('files_over_5m', 'MATERIALIZATION_ARTIFACT_TOO_LARGE')):
        report.emit('FAIL' if artifacts[field] else 'INCOMPLETE' if artifacts['scan_limited'] else 'PASS',
            'precheck_project_' + field, {'count': artifacts[field], 'possible_error_code': code})
    oversized = artifacts['total_bytes'] > 100 * 1024 * 1024
    report.emit('FAIL' if oversized else 'INCOMPLETE' if artifacts['scan_limited'] else 'PASS',
        'precheck_project_total_size', {'bytes': artifacts['total_bytes'], 'limit_bytes': 100 * 1024 * 1024,
            'possible_error_code': 'MATERIALIZATION_BUNDLE_TOO_LARGE'})
    if 'checksum_matches' in artifacts:
        report.emit('PASS' if artifacts['checksum_matches'] else 'FAIL', 'precheck_project_checksum', {
            'matches': artifacts['checksum_matches'], 'possible_error_code': 'MATERIALIZATION_BUNDLE_CONFLICT'})
    else:
        report.emit('SKIP', 'precheck_project_checksum', {'reason': '工程扫描未通过，不能计算可信校验值。'})
    if artifacts.get('project_yaml_invalid'):
        report.emit('FAIL', 'precheck_project_yaml', {'possible_error_code': 'MATERIALIZATION_BUNDLE_INVALID'})
    valid = artifacts.get('structure_build_marker_valid')
    status = ('INCOMPLETE' if valid is None else 'PASS' if valid else 'FAIL') if action == 'run-empty' else 'INFO'
    report.emit(status, 'precheck_structure_build_marker', {'valid': valid, 'build_action': action,
        'possible_error_code': 'MODEL_STRUCTURE_PROJECT_OBSOLETE',
        'note': '仅run-empty要求STRUCTURE_BUILD/schemaVersion=1/CREATE_ONLY；普通build不要求该标记。'})

PROBES = {}
PROBES['dbt'] = r'''
import hashlib, importlib.metadata, json, os, platform, resource, shutil, stat, subprocess, threading
from pathlib import Path
out = {'architecture': platform.machine(), 'uid': os.getuid(), 'gid': os.getgid()}
files = ['/usr', '/usr/local', '/usr/local/bin', '/usr/local/bin/verify-dbt-runtime', '/opt/dts-runtime/requirements.lock',
         '/opt/dts-runtime/runtime-metadata', '/opt/dbt/run-model-build.sh']
files += ['/opt/dbt/macros/' + x for x in json.loads(os.environ['DIAG_MACROS'])]
items = {}
for name in files:
    p = Path(name)
    try:
        s = p.lstat()
        item = {'mode': oct(stat.S_IMODE(s.st_mode)), 'uid': s.st_uid, 'gid': s.st_gid,
                'bytes': s.st_size, 'symlink': p.is_symlink()}
        if stat.S_ISREG(s.st_mode) and s.st_size <= 1024 * 1024:
            data = p.read_bytes()
            item['sha256'] = hashlib.sha256(data).hexdigest()
            if name.endswith('run-model-build.sh'):
                item['supports_run_empty'] = b'run-empty)' in data
                item['uses_test_x'] = b'[ -x "$RUNTIME_VERIFIER" ]' in data
        items[name] = item
    except OSError as e:
        items[name] = {'error_type': type(e).__name__, 'errno': e.errno}
out['files'] = items
out['flock_available'] = shutil.which('flock') is not None
out['mounts'] = []
for line in Path('/proc/mounts').read_text().splitlines():
    parts = line.split()
    if parts[1] in ('/', '/opt/dbt', '/run/dts-dbt-runtime', '/usr/local', '/usr/local/bin'):
        out['mounts'].append({'path': parts[1], 'flags': [x for x in parts[3].split(',') if x in ('ro', 'rw', 'noexec', 'nosuid', 'nodev')]})
out['process_security'] = {}
for line in Path('/proc/self/status').read_text().splitlines():
    key, _, value = line.partition(':')
    if key in ('Seccomp', 'NoNewPrivs', 'Threads', 'CapEff', 'VmRSS'):
        out['process_security'][key] = value.strip()
out['limits'] = {name: resource.getrlimit(getattr(resource, name)) for name in ('RLIMIT_NPROC', 'RLIMIT_NOFILE', 'RLIMIT_AS', 'RLIMIT_STACK')}
# Resolve cgroup mount roots: Docker 18.09 bind-mounts the container's own
# cgroup at /sys/fs/cgroup/<controller>, so appending /docker/<id> is wrong.
mounts = []
for line in Path('/proc/self/mountinfo').read_text().splitlines():
    before, after = line.split(' - ', 1)
    a, b = before.split(), after.split()
    if b[0] in ('cgroup', 'cgroup2'):
        mounts.append((b[0], a[3], a[4], b[2].split(',')))
cgroups = {}
for line in Path('/proc/self/cgroup').read_text().splitlines():
    _, controllers, relative = line.split(':', 2)
    if '..' in Path(relative).parts:
        continue
    for fs, mount_root, mount_point, options in mounts:
        selected = set(controllers.split(',')) & set(options)
        if fs == 'cgroup2' and not controllers:
            names = ('pids.current', 'pids.max', 'pids.events', 'memory.current', 'memory.max', 'memory.events')
        elif fs == 'cgroup' and 'pids' in selected:
            names = ('pids.current', 'pids.max', 'pids.events')
        elif fs == 'cgroup' and 'memory' in selected:
            names = ('memory.usage_in_bytes', 'memory.limit_in_bytes', 'memory.failcnt', 'memory.oom_control')
        else:
            continue
        try:
            suffix = Path(relative).relative_to(mount_root)
        except ValueError:
            continue
        root = Path(mount_point) / suffix
        for name in names:
            p = root / name
            try:
                cgroups[str(p)] = p.read_text()[:2048].strip()
            except OSError as e:
                cgroups[str(p)] = {'error_type': type(e).__name__, 'errno': e.errno}
out['cgroups'] = cgroups
try:
    t = threading.Thread(target=lambda: None)
    t.start()
    t.join(3)
    out['thread_probe'] = {'ok': not t.is_alive()}
except (RuntimeError, OSError) as e:
    out['thread_probe'] = {'ok': False, 'error_type': type(e).__name__, 'errno': getattr(e, 'errno', None)}
out['versions'] = {}
for name in ('dbt-core', 'dbt-postgres', 'dbt-common', 'dbt-adapters'):
    try:
        out['versions'][name] = importlib.metadata.version(name)
    except importlib.metadata.PackageNotFoundError:
        out['versions'][name] = None
out['profile_root_exists'] = Path('/run/dts-dbt-runtime').is_dir()
# Directory metadata only. Never open profiles.yml or print lease contents.
runtime_root = Path('/run/dts-dbt-runtime')
out['runtime_lease_directories'] = []
if runtime_root.is_dir():
    entries = list(runtime_root.iterdir())
    out['runtime_root_entry_count'] = len(entries)
    for entry in sorted(entries, key=lambda x: x.name)[:8]:
        try:
            info = entry.lstat()
            out['runtime_lease_directories'].append({
                'managed_run_id': entry.name if re.fullmatch(r'[0-9a-f-]{36}', entry.name) else None,
                'mode': oct(stat.S_IMODE(info.st_mode)), 'uid': info.st_uid, 'gid': info.st_gid,
                'is_directory': stat.S_ISDIR(info.st_mode), 'symlink': entry.is_symlink()})
        except OSError as error:
            out['runtime_lease_directories'].append({'error_type': type(error).__name__, 'errno': error.errno})
print('DTS_DIAG_JSON=' + json.dumps(out))
'''
PROBES['airflow'] = r'''
import contextlib, io, json, os, re
from datetime import datetime, timezone
from pathlib import Path
out = {}
# Airflow import diagnostics can contain connection URIs: never relay raw stdout/stderr.
try:
    with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
        from sqlalchemy import text
        from airflow.configuration import conf
        from airflow.models.dagrun import DagRun
        from airflow.models.taskinstance import TaskInstance
        from airflow.utils.log.file_task_handler import FileTaskHandler
        from airflow.utils.session import create_session
        with create_session() as session:
            session.execute(text('SET TRANSACTION READ ONLY'))
            q = session.query(TaskInstance).filter(TaskInstance.task_id == 'dbt_build')
            job = os.environ.get('DIAG_JOB')
            if job:
                q = q.filter(TaskInstance.job_id == int(job))
            else:
                q = q.filter(TaskInstance.dag_id == os.environ['DIAG_DAG'], TaskInstance.run_id == os.environ['DIAG_RUN'])
            matches = q.all()
            out['matching_tasks'] = len(matches)
            if len(matches) != 1:
                out['identity_unresolved'] = True
            else:
                selected = matches[0]
                dr = session.query(DagRun).filter(DagRun.dag_id == selected.dag_id, DagRun.run_id == selected.run_id).one()
                supplied = dr.conf if isinstance(dr.conf, dict) else {}
                run = {'job_id': selected.job_id, 'dag_id': selected.dag_id, 'run_id': selected.run_id}
                for key in ('bundleChecksum', 'pipelineRunGroupId', 'runPurpose'):
                    value = supplied.get(key)
                    rule = r'^[0-9a-f]{64}$' if key == 'bundleChecksum' else r'^[A-Za-z0-9_-]{1,64}$'
                    if isinstance(value, str) and re.fullmatch(rule, value):
                        run[key] = value
                out['run'] = run
                root = Path(conf.get('logging', 'base_log_folder')).resolve()
                handler = FileTaskHandler(str(root))
                out['tasks'] = []
                for ti in session.query(TaskInstance).filter(TaskInstance.dag_id == selected.dag_id, TaskInstance.run_id == selected.run_id).order_by(TaskInstance.task_id).all():
                    attempt = ti._try_number
                    if ti.task_id not in ('prepare_runtime', 'dbt_build', 'sync_manifest_and_probe', 'finalize_run'):
                        continue
                    item = {'task_id': ti.task_id, 'job_id': ti.job_id, 'attempt': attempt, 'state': ti.state,
                            'started_at': ti.start_date.isoformat() if ti.start_date else None,
                            'ended_at': ti.end_date.isoformat() if ti.end_date else None}
                    if attempt > 0:
                        path = root / handler._render_filename(ti, attempt)
                        if root in path.resolve().parents and path.is_file() and not path.is_symlink():
                            s = path.stat()
                            item.update(log_exists=True, log_bytes=s.st_size,
                                log_mtime_utc=datetime.fromtimestamp(s.st_mtime, timezone.utc).isoformat(), tail_limited=s.st_size > 1024 * 1024)
                            with path.open('rb') as f:
                                f.seek(max(0, s.st_size - 1024 * 1024))
                                raw = f.read(1024 * 1024).decode('utf-8', 'replace')
                            item['markers'] = log_markers(raw)
                        else:
                            item['log_unavailable'] = True
                    out['tasks'].append(item)
except Exception as e:
    # Diagnostic boundary: record a failed probe without exposing connection details.
    out = {'probe_failed': True, 'error_type': type(e).__name__}
print('DTS_DIAG_JSON=' + json.dumps(out))
'''
PROBES['artifacts'] = r'''
import hashlib, json, os, re, stat
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
checksum = os.environ['DIAG_CHECKSUM']
p = Path('/opt/dbt/.dts-scoped-runs') / ('candidate-' + checksum)
out = {'checksum': checksum, 'exists': p.exists(), 'symlink': p.is_symlink(),
       'parent_symlink': p.parent.is_symlink()}
def metadata_file(path):
    try:
        s = path.lstat()
        item = {'bytes': s.st_size, 'mode': oct(stat.S_IMODE(s.st_mode)),
                'uid': s.st_uid, 'gid': s.st_gid, 'symlink': path.is_symlink(),
                'mtime_utc': datetime.fromtimestamp(s.st_mtime, timezone.utc).isoformat()}
        return item
    except OSError as e:
        return {'error_type': type(e).__name__, 'errno': e.errno}
if p.is_dir() and not p.is_symlink() and not p.parent.is_symlink():
    files, links, big, total = [], [], [], 0
    for root, dirs, names in os.walk(str(p), followlinks=False):
        for name in dirs + names:
            path = Path(root) / name
            if path.is_symlink():
                links.append(path.relative_to(p).as_posix())
        dirs[:] = [d for d in dirs if not (Path(root) / d).is_symlink()
                   and not (Path(root) == p and d in ('target', 'logs'))]
        for name in names:
            path = Path(root) / name
            if name == '.dts-active' or path.is_symlink():
                continue
            s = path.stat()
            if not stat.S_ISREG(s.st_mode):
                continue
            total += s.st_size
            files.append(path)
            if s.st_size > 5 * 1024 * 1024:
                big.append(s.st_size)
        if len(files) > 10000 or total > 100 * 1024 * 1024:
            break
    out.update(file_count=len(files), total_bytes=total, symlink_count=len(links),
               files_over_5m=len(big), scan_limited=len(files) > 10000 or total > 100 * 1024 * 1024)
    if not links and not big and not out['scan_limited']:
        h = hashlib.sha256()
        for path in sorted(files, key=lambda x: x.relative_to(p).as_posix().encode('utf-16-be')):
            h.update(path.relative_to(p).as_posix().encode()); h.update(b'\0')
            with path.open('rb') as f:
                for chunk in iter(lambda: f.read(65536), b''):
                    h.update(chunk)
            h.update(b'\0')
        out['actual_checksum'] = h.hexdigest()
        out['checksum_matches'] = h.hexdigest() == checksum
    config = p / 'dbt_project.yml'
    out['project_file'] = metadata_file(config)
    out['project_file_is_regular'] = config.is_file() and not config.is_symlink()
    if config.is_file() and not config.is_symlink() and config.stat().st_size <= 5 * 1024 * 1024:
        import yaml
        try:
            doc = yaml.safe_load(config.read_text())
            v = doc.get('vars') if isinstance(doc, dict) else None
            proof = v.get('dts_structure_build') if isinstance(v, dict) else None
            out['structure_build_marker_valid'] = (isinstance(proof, dict) and proof.get('purpose') == 'STRUCTURE_BUILD'
                and type(proof.get('schemaVersion')) is int and proof['schemaVersion'] == 1 and proof.get('mode') == 'CREATE_ONLY')
        except yaml.YAMLError:
            out['project_yaml_invalid'] = True
    out['artifacts'] = {}
    wrapper = Path('/opt/dbt/run-model-build.sh')
    run_layout = wrapper.is_file() and wrapper.stat().st_size <= 1024 * 1024 and b'.dts-run-artifacts' in wrapper.read_bytes()
    artifact_root = p
    if run_layout:
        group = os.environ.get('DIAG_RUN_GROUP', '')
        if not re.fullmatch(r'[0-9a-f-]{36}', group):
            out['run_identity_required'] = True
            print('DTS_DIAG_JSON=' + json.dumps(out))
            raise SystemExit(0)
        output_root = Path('/opt/dbt/.dts-run-artifacts')
        artifact_root = output_root / group
        if output_root.is_symlink() or artifact_root.is_symlink():
            out['artifact_path_invalid'] = True
            print('DTS_DIAG_JSON=' + json.dumps(out))
            raise SystemExit(0)
        out['run_output_group'] = group
    out['artifact_layout'] = 'run-group' if run_layout else 'legacy-candidate'
    for name in ('manifest.json', 'run_results.json'):
        path = artifact_root / 'target' / name
        item = metadata_file(path)
        if path.is_file() and not path.is_symlink() and not (artifact_root / 'target').is_symlink() and 2 <= path.stat().st_size <= 25 * 1024 * 1024:
            try:
                doc = json.loads(path.read_text())
                item['json_object'] = isinstance(doc, dict)
                if isinstance(doc, dict):
                    metadata = doc.get('metadata')
                    if isinstance(metadata, dict):
                        for key, pattern in (('invocation_id', r'^[0-9a-fA-F-]{36}$'), ('generated_at', r'^[0-9TZtz:.+ -]{10,64}$')):
                            value = metadata.get(key)
                            if isinstance(value, str) and re.fullmatch(pattern, value):
                                item[key] = value
                    field = 'nodes' if name == 'manifest.json' else 'results'
                    value = doc.get(field)
                    item[field + '_type_valid'] = isinstance(value, dict if field == 'nodes' else list)
                    if item[field + '_type_valid']:
                        item[field + '_count'] = len(value)
                    if field == 'results' and isinstance(value, list):
                        allowed = ('success', 'pass', 'warn', 'error', 'fail', 'skipped', 'runtime error')
                        item['statuses'] = dict(Counter(x.get('status') if x.get('status') in allowed else 'other'
                            for x in value if isinstance(x, dict)))
            except (ValueError, UnicodeError):
                item['invalid_json_or_encoding'] = True
        out['artifacts'][name] = item
    log = artifact_root / 'logs' / 'dbt.log'
    out['dbt_log'] = metadata_file(log)
    if log.is_file() and not log.is_symlink() and not (artifact_root / 'logs').is_symlink():
        with log.open('rb') as f:
            f.seek(max(0, log.stat().st_size - 1024 * 1024))
            text = f.read(1024 * 1024).decode('utf-8', 'replace')
        out['dbt_log']['markers'] = log_markers(text)
print('DTS_DIAG_JSON=' + json.dumps(out))
'''
PROBES['latest'] = r'''
import json, re
from pathlib import Path
root = Path('/opt/dbt/.dts-scoped-runs')
out = {'exists': root.is_dir(), 'parent_symlink': root.is_symlink()}
if out['exists'] and not out['parent_symlink']:
    candidates = []
    scanned = 0
    for entry in root.iterdir():
        scanned += 1
        if scanned > 10000:
            out['scan_limited'] = True
            break
        if re.fullmatch(r'candidate-[0-9a-f]{64}', entry.name) and entry.is_dir() and not entry.is_symlink():
            candidates.append((entry.stat().st_mtime_ns, entry.name))
    out['candidate_count'] = len(candidates)
    if candidates and not out.get('scan_limited'):
        stamp, name = max(candidates)
        out.update(checksum=name[len('candidate-'):], mtime_ns=stamp)
print('DTS_DIAG_JSON=' + json.dumps(out))
'''
os.environ["DIAG_MACROS"] = '["dts_platform/get_custom_schema.sql", "dts_platform/dts_schema_only.sql", "dts_platform/dts_structure_create.sql", "dts_platform/dts_empty_ref.sql", "dts_platform/ensure_date_helpers.sql", "dts_platform/parse_date_safe.sql", "dts_platform/parse_numeric_safe.sql", "dts_platform/nullif_placeholder.sql", "dts_platform/truncate_relation.sql", "dts_platform/dts_unique_combination.sql"]'

def emit(status, section, details):
    print('DTS_DIAG_EVENT\t' + status + '\t' + section + '\t' + json.dumps(details, ensure_ascii=True, sort_keys=True))

def value(key, data, pattern):
    if isinstance(data, str) and re.fullmatch(pattern, data):
        print('DTS_DIAG_VALUE\t' + key + '\t' + data)

def collect():
    probe_name = os.environ['DIAG_PROBE']
    report = SimpleNamespace(emit=emit)
    if probe_name == 'factory':
        import hashlib, stat
        from pathlib import Path
        p = Path('/opt/airflow/extra/dts_runtime/dbt_task_factory.py')
        s = p.stat()
        observed = None
        if p.is_file() and not p.is_symlink() and s.st_size <= 2 * 1024 * 1024:
            raw = p.read_bytes()
            observed = hashlib.sha256(raw).hexdigest()
            emit('INFO', 'scheduler_runtime_file', {'mode': oct(stat.S_IMODE(s.st_mode)), 'bytes': s.st_size,
                'sha256': observed, 'output_relay_present': b'class _DbtOutputRelay' in raw})
        expected = os.environ.get('DIAG_HOST_FACTORY_SHA')
        emit('PASS' if expected and observed == expected else 'FAIL', 'scheduler_factory_vs_host',
             {'host_sha256': expected, 'container_sha256': observed})
        return
    receipt = io.StringIO()
    with contextlib.redirect_stdout(receipt), contextlib.redirect_stderr(io.StringIO()):
        try:
            exec(PROBES[probe_name], {'log_markers': log_markers, 're': re})
        except SystemExit as error:
            if error.code not in (0, None):
                raise
    rows = [line[len('DTS_DIAG_JSON='):] for line in receipt.getvalue().splitlines() if line.startswith('DTS_DIAG_JSON=')]
    result = json.loads(rows[-1]) if rows else None
    if not isinstance(result, dict):
        emit('INCOMPLETE', 'probe:' + probe_name, {'reason': 'probe_did_not_return_json'})
        return
    sections = {'dbt': 'dbt_runtime', 'airflow': 'airflow_exact_run', 'artifacts': 'exact_project_artifacts', 'latest': 'latest_project_selection'}
    emit('INCOMPLETE' if result.get('probe_failed') else 'INFO', sections[probe_name], result)
    if probe_name == 'dbt':
        claude_runtime_prechecks(report, result, os.environ['DIAG_ACTION'])
        missing = [name for name, item in result['files'].items() if item.get('error_type')]
        emit('FAIL' if missing else 'PASS', 'runtime_file_availability', {'unavailable': missing})
        thread_ok = result['thread_probe']['ok']
        emit('PASS' if thread_ok else 'FAIL', 'thread_creation', {'ok': thread_ok,
            'note': 'Failure proves thread creation failed; inspect seccomp, pids, memory and ulimits before assigning cause.'})
        expected = os.environ.get('DIAG_HOST_WRAPPER_SHA')
        observed = result['files']['/opt/dbt/run-model-build.sh'].get('sha256')
        emit('PASS' if expected and observed == expected else 'FAIL', 'container_wrapper_vs_host',
             {'host_sha256': expected, 'container_sha256': observed})
    elif probe_name == 'airflow':
        if result.get('identity_unresolved'):
            emit('INCOMPLETE', 'run_identity', {'reason': 'Exact job/run did not resolve to one task; never select the latest task instead.'})
        run = result.get('run', {})
        value('CHECKSUM', run.get('bundleChecksum'), r'[0-9a-f]{64}')
        value('RUN_GROUP', run.get('pipelineRunGroupId'), r'[0-9a-f-]{36}')
        failed = [{k: task.get(k) for k in ('task_id','attempt','state','started_at','ended_at')}
            for task in result.get('tasks', []) if task.get('state') in ('failed', 'upstream_failed')]
        emit('FAIL' if failed else 'INFO', 'associated_task_failures', {'tasks': failed})
        task = next((x for x in result.get('tasks', []) if x.get('task_id') == 'dbt_build'), {})
        if task.get('started_at') and task.get('ended_at'):
            value('LOG_START', (datetime.fromisoformat(task['started_at']) - timedelta(minutes=1)).isoformat(), r'[0-9T:.+Z-]{10,64}')
            value('LOG_END', (datetime.fromisoformat(task['ended_at']) + timedelta(minutes=1)).isoformat(), r'[0-9T:.+Z-]{10,64}')
    elif probe_name == 'latest':
        if result.get('checksum'):
            value('CHECKSUM', result['checksum'], r'[0-9a-f]{64}')
            emit('WARN', 'latest_project_identity', {'checksum': result['checksum'], 'note': 'Directory mtime clue only; not correlated with a failed task.'})
        else:
            emit('INCOMPLETE', 'latest_project_identity', {'reason': 'No selectable complete project, or scan limit reached.'})
    elif probe_name == 'artifacts':
        claude_project_prechecks(report, result, os.environ['DIAG_ACTION'])
        if result.get('run_identity_required'):
            emit('INCOMPLETE', 'run_artifact_identity', {'reason': 'This wrapper isolates artifacts by run group; supply exact job/run. Never use legacy candidate target.'})
        if result.get('artifact_path_invalid'):
            emit('FAIL', 'run_artifact_path', {'reason': 'symlink_in_run_output_path'})
        for name, item in result.get('artifacts', {}).items():
            valid = item.get('json_object') and item.get('nodes_type_valid' if name == 'manifest.json' else 'results_type_valid')
            emit('PASS' if valid else 'FAIL', 'artifact_shape:' + name, {'valid': bool(valid), 'note': 'Shape/readability only, not platform acceptance or build success.'})
        emit('INFO', 'artifact_interpretation', {'note': 'Compare attempt times, generated_at and invocation_id. A cleaned terminal profile lease can be normal.'})

try:
    collect()
except Exception as error:
    # Diagnostic boundary: retain finished sections, omit connection URIs / raw exceptions.
    emit('INCOMPLETE', 'probe:' + os.environ.get('DIAG_PROBE', 'unknown'), {'error_type': type(error).__name__, 'raw_output_omitted': True})

DTS_CONTAINER_PY
    then
        while IFS=$'\t' read -r kind status section details; do
            case "$kind" in
                DTS_DIAG_EVENT)
                    case "$status" in PASS|FAIL|WARN|INFO|SKIP|INCOMPLETE)
                        if [[ $section =~ ^[A-Za-z0-9_./:-]+$ && $details == \{*\} ]]; then
                            emit "$status" "$section" "$details"; ((events+=1))
                        fi ;;
                    esac ;;
                DTS_DIAG_VALUE)
                    case "$status" in
                        CHECKSUM) [[ $section =~ ^[0-9a-f]{64}$ ]] && probe_values[$status]=$section ;;
                        RUN_GROUP) [[ $section =~ ^[0-9a-f-]{36}$ ]] && probe_values[$status]=$section ;;
                        LOG_START|LOG_END) [[ $section =~ ^[0-9T:.+Z-]{10,64}$ ]] && probe_values[$status]=$section ;;
                    esac ;;
            esac
        done <<< "$captured"
        ((events)) || emit INCOMPLETE "probe:$probe_name" 'probe_did_not_return_receipt raw_output_omitted=true'
    fi
}

container_probe dbt "$dbt_container"
# Execute verifier independently: other probes may fail on restricted /proc/cgroups.
if capture verifier_direct docker exec -e PYTHONDONTWRITEBYTECODE=1 "$dbt_container" /usr/local/bin/verify-dbt-runtime --verify-install; then
    # Receipt allowlist only. Never echo the whole JSON or free text.
    verifier_receipt=$(printf '%s\n' "$captured" | awk '
        /^[[:space:]]*\{.*"status"[[:space:]]*:[[:space:]]*"PASS".*\}[[:space:]]*$/ {
            print "status=PASS"
            rest=$0
            while (match(rest,/"(platform|dbtCoreVersion|dbtPostgresVersion|requirementsLockSha256)"[[:space:]]*:[[:space:]]*"[A-Za-z0-9_.:+\/-]+"/)) {
                field=substr(rest,RSTART,RLENGTH); gsub(/"|[[:space:]]/,"",field); print field
                rest=substr(rest,RSTART+RLENGTH)
            }
            if (match($0,/"lockedDistributionCount"[[:space:]]*:[[:space:]]*[0-9]+/)) {
                field=substr($0,RSTART,RLENGTH); gsub(/"|[[:space:]]/,"",field); print field
            }
        }')
    if [[ $verifier_receipt == status=PASS* ]]; then
        emit PASS verifier_direct "$verifier_receipt"
        [[ $x_ok == false ]] && emit WARN test_x_disagrees_with_execution '直接自检通过但test_-x失败；优先核查旧Docker/内核安全策略兼容。'
    else
        emit INCOMPLETE verifier_direct 'no_PASS_receipt raw_output_omitted=true'
        markers=$(printf '%s\n' "$captured" | log_markers)
        [[ -z $markers ]] || emit INFO verifier_direct:markers "$markers"
    fi
fi
project=${dbt[project]:-}
if [[ $project =~ ^[A-Za-z0-9_.-]+$ ]]; then
    if capture platform_discovery docker ps -a --filter "label=com.docker.compose.project=$project" --filter label=com.docker.compose.service=dts-platform --format '{{.Names}}'; then
        if [[ $captured =~ ^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$ ]] && inspect_container "$captured" platform; then
            same=false
            if [[ -n ${platform[mount:/opt/dts/dbt]:-} && -n ${dbt[mount:/opt/dbt]:-} ]]; then
                [[ $(readlink -m -- "${platform[mount:/opt/dts/dbt]}") == "$(readlink -m -- "${dbt[mount:/opt/dbt]}")" ]] && same=true
            fi
            status=FAIL; $same && status=PASS
            emit "$status" platform_dbt_project_visibility "same_host_source=$same"
        else emit INCOMPLETE platform_discovery '未唯一定位同一Compose项目的platform容器。'; fi
    fi
else emit SKIP platform_discovery 'dbt_container_has_no_compose_project_label'; fi
if [[ ${scheduler[running]:-} == true ]]; then
    container_probe factory "$scheduler_container"
    configured_target=${scheduler[dbt_target]:-DTS_DBT_RUNTIME_CONTAINER_NAME=dts-dbt}
    configured_target=${configured_target#DTS_DBT_RUNTIME_CONTAINER_NAME=}
    if [[ $configured_target =~ ^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$ ]]; then
        status=WARN; [[ $configured_target == "$dbt_container" ]] && status=PASS
        emit "$status" scheduler_dbt_target "configured=$configured_target diagnosed=$dbt_container"
    else emit INCOMPLETE scheduler_dbt_target invalid_container_name; fi
    if [[ -n $job_id$run_id ]]; then container_probe airflow "$scheduler_container"
    else emit SKIP airflow_exact_run '未指定job/run；不自动选择最新任务。'; fi
elif [[ -n $job_id$run_id ]]; then emit INCOMPLETE airflow_exact_run scheduler_not_running
fi
resolved_checksum=${probe_values[CHECKSUM]:-}
if [[ -n $bundle_checksum && -n $resolved_checksum && $bundle_checksum != "$resolved_checksum" ]]; then
    emit FAIL bundle_identity "supplied=$bundle_checksum run_checksum=$resolved_checksum; 停止产物检查，避免串用证据。"
    bundle_checksum=
elif [[ -n $resolved_checksum ]]; then bundle_checksum=$resolved_checksum; fi
if $latest_project; then
    container_probe latest "$dbt_container"
    bundle_checksum=${probe_values[CHECKSUM]:-}
fi
if [[ -n $bundle_checksum ]]; then container_probe artifacts "$dbt_container"
else emit SKIP exact_project_artifacts '没有可信的本次bundleChecksum；最新工程仅可显式选择作为线索。'; fi
if [[ ${scheduler[running]:-} == true ]]; then
    log_arguments=(logs --timestamps --tail 2000 --since "$since")
    correlated=false
    if [[ -n ${probe_values[LOG_START]:-} && -n ${probe_values[LOG_END]:-} ]]; then
        log_arguments=(logs --timestamps --tail 2000 --since "${probe_values[LOG_START]}" --until "${probe_values[LOG_END]}")
        correlated=true
    fi
    if capture scheduler_log_markers docker "${log_arguments[@]}" "$scheduler_container"; then
        markers=$(printf '%s\n' "$captured" | log_markers)
        emit INFO scheduler_log_markers "bounded_to_task_time=$correlated markers=${markers:-none}"
    fi
    emit INFO scheduler_log_scope '最多2000行，只保留固定错误标记。时间窗口可能包含并发任务；容器重建前stdout可能已丢失。优先看精确任务日志。'
fi
finish
