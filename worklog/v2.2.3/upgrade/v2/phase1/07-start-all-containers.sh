#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; v2_yes "$@"; v2_require 06-freeze-background-jobs; v2_check_image_refs
[[ $(awk -F= '$1=="DTS_MDM_GATEWAY_ENABLED"{print $2}' "$DTS_DEPLOY_ROOT/.env") == false ]] || v2_die '第一阶段先暂停 MDM 自动同步'
v2_compose up -d --no-build >> "$DTS_WORK_ROOT/private/start-all-containers.log" 2>&1
v2_mark 07-start-all-containers
printf 'Compose 启动命令已完成；请执行 08，不能仅凭本条消息判定容器全部正常。\n'
