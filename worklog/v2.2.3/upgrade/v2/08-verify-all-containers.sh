#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; [[ $# == 0 ]] || v2_die '本步骤无参数，只检查'; v2_require 07-start-all-containers
v2_fresh "$DTS_WORK_ROOT/runtime-after.tsv"
V2_ONESHOTS=()
for V2_SERVICE in "${DTS_ONE_SHOT_SERVICES[@]}"; do V2_ONESHOTS+=(--one-shot "$V2_SERVICE"); done
V2_END=$((SECONDS+DTS_HEALTH_TIMEOUT))
while :; do
 V2_ATTEMPT="$DTS_WORK_ROOT/private/runtime-attempt-$SECONDS.tsv"
 if bash "$V2_OPS/run-ops.sh" verify-runtime --snapshot "$DTS_WORK_ROOT/inventory" --target "$DTS_DEPLOY_ROOT" --project "$DTS_PROJECT" --output "$V2_ATTEMPT" "${V2_ONESHOTS[@]}" >> "$DTS_WORK_ROOT/private/runtime-check.log" 2>&1; then cp -p "$V2_ATTEMPT" "$DTS_WORK_ROOT/runtime-after.tsv"; break; fi
 (( SECONDS < V2_END )) || v2_die '容器/健康/初始化/镜像检查未通过；运行 90 诊断，不能进入第二阶段'
 sleep 3
done
v2_mark 08-verify-all-containers
printf 'PASS 第一阶段：常驻容器运行，有 healthcheck 的 healthy，初始化容器 exited/0，实际镜像 ID 与启动前清单一致。\n'
printf '这不是大屏、用户或 MDM 数据迁移验收；MDM/DAG 保持暂停。\n'
