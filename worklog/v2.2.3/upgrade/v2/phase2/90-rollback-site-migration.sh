#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
[[ $# == 2 && $2 == --yes ]] || v2_die '用法: 90-rollback-site-migration.sh PLAN --yes'
p2_plan_load "$1"; p2_stopped "$P2_PROJECT"
bash "$P2_OPS/run-ops.sh" assert-stopped --snapshot "$P2_PLAN/inventory"
[[ -f $P2_RUN/steps.tsv && $(cat "$P2_RUN/STATE") != ROLLED_BACK ]] || v2_die '没有可恢复的本轮执行回执'
# Classify all completed/interrupted swaps BEFORE restoring any path.
: > "$P2_RUN/rollback-actions.tsv"
while IFS=$'\t' read -r INDEX REL STAGE; do
 [[ $INDEX =~ ^[0-9]+$ ]] || v2_die '回执序号非法'
 p2_selected_path "$P2_TARGET" "$REL"; p2_safe_path "$STAGE"
 [[ $(dirname -- "$STAGE") == "$(dirname -- "$P2_TARGET/$REL")" && $(basename -- "$STAGE") == ".dts-phase2-$INDEX."* ]] || v2_die '回执路径非法'
 TARGET="$P2_TARGET/$REL"; v2_fresh "$STAGE/failed"
 if [[ -e $STAGE/original ]]; then
  p2_match "$STAGE/original" "$P2_PLAN/fingerprints/$INDEX.before"
  [[ ! -e $TARGET ]] || p2_match "$TARGET" "$P2_PLAN/fingerprints/$INDEX.after"
  ACTION=restore
 elif [[ $(cat "$P2_PLAN/fingerprints/$INDEX.before.state") == NONE ]]; then
  [[ ! -e $TARGET ]] || p2_match "$TARGET" "$P2_PLAN/fingerprints/$INDEX.after"
  ACTION=remove-new
 elif [[ -e $STAGE/item && -e $TARGET ]]; then
  # Receipt written but original rename never happened: target is still before.
  p2_match "$STAGE/item" "$P2_PLAN/fingerprints/$INDEX.after"
  p2_match "$TARGET" "$P2_PLAN/fingerprints/$INDEX.before"
  ACTION=untouched
 else v2_die '原文件位置不明；保留证据，不覆盖当前文件'; fi
 printf '%s\t%s\t%s\t%s\n' "$INDEX" "$REL" "$STAGE" "$ACTION" >> "$P2_RUN/rollback-actions.tsv"
done < "$P2_RUN/steps.tsv"
sort -t $'\t' -k1,1nr "$P2_RUN/rollback-actions.tsv" > "$P2_RUN/reverse.tsv"
while IFS=$'\t' read -r INDEX REL STAGE ACTION; do
 TARGET="$P2_TARGET/$REL"
 case "$ACTION" in
 untouched) ;;
 restore|remove-new)
  [[ ! -e $TARGET ]] || mv -T -- "$TARGET" "$STAGE/failed"
  [[ $ACTION != restore ]] || mv -T -- "$STAGE/original" "$TARGET" ;;
 *) v2_die '未知恢复动作';;
 esac
 p2_match "$TARGET" "$P2_PLAN/fingerprints/$INDEX.before"
done < "$P2_RUN/reverse.tsv"
printf 'ROLLED_BACK\n' > "$P2_RUN/STATE"
printf 'ROLLED_BACK 仅恢复本轮配置/资源；失败副本保留，服务未启动。此操作不回退数据库或产品镜像。\n'
