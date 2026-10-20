#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; v2_yes "$@"; v2_require 02-backup-images
bash "$V2_DIR/91-stop-services.sh" --yes
bash "$V2_OPS/run-ops.sh" restore-images --backup "$DTS_WORK_ROOT/inventory/images" --stopped-project "$DTS_PROJECT" --yes
v2_check_image_refs
printf 'PASS 已恢复 02 归档的当前新环境镜像及原引用，未启动应用。若数据库已变化，继续核对配套冷备；这不是自动降级回 06patch。\n'
