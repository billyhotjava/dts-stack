#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
[[ $# == 1 ]] || v2_die '用法: 06-verify-site-migration.sh PLAN'
p2_plan_load "$1"
[[ $(cat "$P2_RUN/STATE") == APPLIED ]] || v2_die '本轮尚未完整应用'
while IFS=$'\t' read -r INDEX REL; do p2_selected_path "$P2_TARGET" "$REL"; p2_match "$P2_TARGET/$REL" "$P2_PLAN/fingerprints/$INDEX.after"; done < "$P2_PLAN/paths.tsv"
p2_images "$P2_PLAN"
printf 'PASS 配置/资源内容与数值权限和计划一致，镜像引用未变化；仍须正式 Compose 启动及业务验收。\n'
