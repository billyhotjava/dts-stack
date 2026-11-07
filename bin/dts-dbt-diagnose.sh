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
  --reference-root DIR          同版本正式包解压目录，仅比较脚本/公共宏，不修改文件
  --expected-dbt-image-id ID     正式交付清单的 sha256:镜像ID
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
HELP
}

argument_error() { printf '参数错误：%s\n' "$1" >&2; exit 2; }
stack_root=/data/dts-stack
dbt_container=dts-dbt
scheduler_container=dts-airflow-scheduler
dag_id=dts_release_build_postgres_primary
job_id= run_id= bundle_checksum= reference_root= expected_image_id= output=
latest_project=false
build_action=build
since=24h
command_timeout=30
while (($#)); do
    case "$1" in
        -h|--help) usage; exit 0 ;;
        --latest-project) latest_project=true; shift; continue ;;
        --stack-root|--dbt-container|--scheduler-container|--job-id|--run-id|--dag-id|--bundle-checksum|--build-action|--reference-root|--expected-dbt-image-id|--since|--timeout|--output)
            (($# >= 2)) && [[ -n $2 && $2 != --* ]] || argument_error "$1 缺少值"
            case "$1" in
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
for value in "$stack_root" "$reference_root" "$output"; do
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
}
finish() {
    local result=0
    ((counts[FAIL])) && result=1
    ((counts[INCOMPLETE])) && result=2
    printf '[INFO] summary PASS=%s FAIL=%s WARN=%s INCOMPLETE=%s SKIP=%s INFO=%s\n' \
        "${counts[PASS]}" "${counts[FAIL]}" "${counts[WARN]}" "${counts[INCOMPLETE]}" "${counts[SKIP]}" "${counts[INFO]}" >&3
    printf '%s\n' 'PASS仅代表对应检查；WARN/SKIP需核对，INCOMPLETE不是通过。该日志不等于模型构建验收。' >&3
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
emit INFO scope "version=5-shell script_sha256=$script_sha collected_at_utc=$(date -u +%FT%TZ) architecture=$(uname -m) kernel=$(uname -r)"
printf '[INFO] stack_root %q\n' "$stack_root" >&3
emit INFO writes '仅本诊断日志；不构建、不重启、不安装、不修改配置；不读取profile/XCom。'
emit INFO dependencies 'host=Bash+Docker+GNU_tools container=dbt/Airflow_builtin_python3; host_python=false host_jq=false'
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
                [[ $prefix == declared_images ]] && versions["$file:$key"]=$value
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
compose=$stack_root/docker-compose.legacy.yml
if [[ -f $compose ]]; then
    hash=$(sha256sum -- "$compose"); hash=${hash%% *}
    compose_info=$(awk '
        /^  dts-dbt:[[:space:]]*$/ {selected=1; found=1; next}
        selected && /^  [A-Za-z0-9_-]+:/ {selected=0}
        selected && /seccomp=unconfined/ && !/^[[:space:]]*#/ {seccomp=1}
        END {print "dbt_service_found=" (found?"true":"false") " dbt_seccomp_unconfined_in_source=" (seccomp?"true":"false")}' "$compose")
    emit INFO installed_legacy_compose "sha256=$hash $compose_info; 实际配置以docker_inspect为准。"
fi

runtime_files=(
    services/dts-dbt/run-model-build.sh
    services/dts-airflow/extra/dts_runtime/dbt_task_factory.py
    services/dts-dbt/macros/get_custom_schema.sql
    services/dts-dbt/macros/dts_schema_only.sql
    services/dts-dbt/macros/dts_structure_create.sql
    services/dts-dbt/macros/dts_empty_ref.sql
    services/dts-dbt/macros/ensure_date_helpers.sql
    services/dts-dbt/macros/parse_date_safe.sql
    services/dts-dbt/macros/parse_numeric_safe.sql
    services/dts-dbt/macros/nullif_placeholder.sql
    services/dts-dbt/macros/truncate_relation.sql
    services/dts-dbt/macros/dts_unique_combination.sql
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
{{range .Mounts}}DTS_MOUNT{{printf "\t"}}{{.Destination}}{{printf "\t"}}{{.Source}}{{printf "\t"}}{{.RW}}
{{end}}{{range .Config.Env}}{{if eq (index (split . "=") 0) "DTS_DBT_RUNTIME_CONTAINER_NAME"}}DTS_FIELD{{printf "\t"}}dbt_target{{printf "\t"}}{{.}}
{{end}}{{end}}DTS_DATA{{printf "\t"}}{"name":{{json .Name}},"id":{{json .Id}},"image_ref":{{json .Config.Image}},"image_id":{{json .Image}},"running":{{json .State.Running}},"status":{{json .State.Status}},"exit_code":{{json .State.ExitCode}},"oom_killed":{{json .State.OOMKilled}},"restart_count":{{json .RestartCount}},"started_at":{{json .State.StartedAt}},"created_at":{{json .Created}},"user":{{json .Config.User}},"security_opt":{{json .HostConfig.SecurityOpt}},"privileged":{{json .HostConfig.Privileged}},"apparmor_profile":{{json .AppArmorProfile}},"pids_limit":{{json .HostConfig.PidsLimit}},"memory_limit":{{json .HostConfig.Memory}},"ulimits":{{json .HostConfig.Ulimits}},"health":{{with (index .State "Health")}}{{json .Status}}{{else}}null{{end}},"compose_project":{{json (index .Config.Labels "com.docker.compose.project")}},"compose_service":{{json (index .Config.Labels "com.docker.compose.service")}},"compose_files":{{json (index .Config.Labels "com.docker.compose.project.config_files")}},"mounts":[{{range $i,$m:=.Mounts}}{{if $i}},{{end}}{"type":{{json $m.Type}},"source":{{json $m.Source}},"destination":{{json $m.Destination}},"rw":{{json $m.RW}}}{{end}}]}'
    capture "container:$name" docker inspect --format "$template" "$name" || return 1
    while IFS=$'\t' read -r kind key value extra; do
        case "$kind" in
            DTS_FIELD)
                case "$key" in image_id|image_ref|running|project|security|privileged|dbt_target) data[$key]=$value ;; esac ;;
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
    emit WARN seccomp_configuration '未见seccomp=unconfined；需结合线程、cgroup、ulimit和实际失败判断。'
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
os.environ["DIAG_MACROS"] = '["get_custom_schema.sql", "dts_schema_only.sql", "dts_structure_create.sql", "dts_empty_ref.sql", "ensure_date_helpers.sql", "parse_date_safe.sql", "parse_numeric_safe.sql", "nullif_placeholder.sql", "truncate_relation.sql", "dts_unique_combination.sql"]'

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
