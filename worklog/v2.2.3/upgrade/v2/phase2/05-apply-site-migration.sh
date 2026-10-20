#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
[[ $# == 3 && $2 == --reviewed && $3 == --yes ]] || v2_die '用法: 05-apply-site-migration.sh PLAN --reviewed --yes；仅在已确认的维护窗口执行'
p2_plan_load "$1"; v2_fresh "$P2_RUN"
[[ $(v2_meta "$P2_PLAN/meta.tsv" source_frozen) == yes ]] || v2_die '源仅为诊断副本；需要冻结时的正式配置副本'
p2_stopped "$P2_PROJECT"
bash "$P2_OPS/run-ops.sh" assert-stopped --snapshot "$P2_PLAN/inventory"
p2_images "$P2_PLAN"
# Preflight every path before the first replacement.
while IFS=$'\t' read -r INDEX REL; do
 [[ $INDEX =~ ^[0-9]+$ ]] || v2_die '非法序号'; p2_selected_path "$P2_TARGET" "$REL"
 [[ -d $(dirname -- "$P2_TARGET/$REL") ]] || v2_die '正式交付缺少父目录'
 p2_match "$P2_TARGET/$REL" "$P2_PLAN/fingerprints/$INDEX.before"
 p2_match "$P2_PLAN/candidate/$REL" "$P2_PLAN/fingerprints/$INDEX.after"
done < "$P2_PLAN/paths.tsv"
install -d -m700 "$P2_RUN"
trap 'code=$?; if (( code )); then printf "INCOMPLETE\n" > "$P2_RUN/STATE"; printf "保留现场和回执；执行 90 回滚，不能直接重跑 05。\n" >&2; fi' EXIT
printf 'APPLYING\n' > "$P2_RUN/STATE"
while IFS=$'\t' read -r INDEX REL; do
 TARGET="$P2_TARGET/$REL"; STAGE="$(mktemp -d "$(dirname -- "$TARGET")/.dts-phase2-$INDEX.XXXXXXXX")"
 cp -a --reflink=never -- "$P2_PLAN/candidate/$REL" "$STAGE/item"
 p2_match "$STAGE/item" "$P2_PLAN/fingerprints/$INDEX.after"
 RETAINED="$STAGE/original"
 printf '%s\t%s\t%s\n' "$INDEX" "$REL" "$STAGE" >> "$P2_RUN/steps.tsv"
 [[ ! -e $TARGET ]] || mv -T -- "$TARGET" "$RETAINED"
 mv -T -- "$STAGE/item" "$TARGET"
 printf 'complete\n' > "$P2_RUN/$INDEX.applied"
done < "$P2_PLAN/paths.tsv"
printf 'APPLIED\n' > "$P2_RUN/STATE"
printf 'APPLIED 站点文件已替换，原文件及回执保留于同盘私有目录；服务未启动。请执行 06。\n'
