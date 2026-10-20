#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; v2_yes "$@"; v2_require 01-check-environment
bash "$V2_OPS/run-ops.sh" backup-images --snapshot "$DTS_WORK_ROOT/inventory" --yes
bash "$V2_OPS/run-ops.sh" verify-images --backup "$DTS_WORK_ROOT/inventory/images"
v2_mark 02-backup-images
printf '已备份当前实际镜像，含 DTS 和 PG；不是自动找回已经覆盖的 06patch 镜像。尚未真实恢复加载。\n'
