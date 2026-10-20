#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; v2_yes "$@"; v2_require 01-check-environment
v2_compose stop --timeout 120 >> "$DTS_WORK_ROOT/private/stop.log" 2>&1
v2_assert_stopped
bash "$V2_OPS/run-ops.sh" assert-stopped --snapshot "$DTS_WORK_ROOT/inventory"
printf '目标项目已停止，镜像、数据目录和卷仍保留。\n'
