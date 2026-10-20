#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
[[ $# == 3 || ( $# == 4 && $4 == --writes-frozen ) ]] || v2_die '用法: 03-export-site-files.sh SOURCE_ROOT PG_CONTAINER NEW_BUNDLE [--writes-frozen]'
SOURCE=$1; PG=$2; OUT=$3
p2_pg_root "$PG"; [[ $SOURCE == "$P2_ROOT" ]] || v2_die '源根目录与实际 PG Compose 身份不符'
p2_external "$OUT" "$SOURCE"; v2_fresh "$OUT"
[[ -f $SOURCE/.env ]] || v2_die '缺少源 .env'
P2_ID="$(p2_system_id "$PG")"; [[ $P2_ID =~ ^[0-9]+$ ]] || v2_die '无法读取 PG 集群身份'
install -d -m700 "$OUT/site"
printf 'root\t%s\nproject\t%s\npg_system_identifier\t%s\nfrozen\t%s\n' "$SOURCE" "$P2_PROJECT" "$P2_ID" "$([[ $# == 4 ]] && echo yes || echo no)" > "$OUT/source.tsv"
for REL in .env "${P2_RESOURCES[@]}"; do
 p2_selected_path "$SOURCE" "$REL"
 [[ -e $SOURCE/$REL ]] || continue
 # Reject links/special files before archive/copy; preserve source numeric metadata.
 p2_fingerprint "$SOURCE/$REL" "$OUT/probe"
 install -d -m700 "$OUT/site/$(dirname -- "$REL")"
 cp -a --reflink=never -- "$SOURCE/$REL" "$OUT/site/$REL"
 p2_match "$OUT/site/$REL" "$OUT/probe"
 rm "$OUT/probe.state" "$OUT/probe.sha" "$OUT/probe.meta"
 printf '%s\n' "$REL" >> "$OUT/paths.txt"
done
p2_seal "$OUT"
printf 'EXPORTED 私有站点副本: %s（不含 PG/镜像/全部卷；未声明冻结时仅用于诊断预览）\n' "$OUT"
