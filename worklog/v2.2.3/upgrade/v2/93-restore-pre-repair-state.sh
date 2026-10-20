#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; v2_yes "$@"; v2_require 03-stop-and-backup
V2_BACKUP="$DTS_WORK_ROOT/backup"
(cd "$V2_BACKUP"; sha256sum --status -c SHA256SUMS)
(cd "$V2_BACKUP/pg"; sha256sum --status -c "$V2_BACKUP/pg-content.sha")
v2_fresh "$DTS_WORK_ROOT/restore-site"
v2_fresh "$DTS_PG_ROOT.failed-v2-$(basename -- "$DTS_WORK_ROOT")"
bash "$V2_DIR/92-restore-current-images.sh" --yes
# Cold copy and compare before changing the target. Never delete a failed database.
V2_STAGE="$(mktemp -d "$(dirname -- "$DTS_PG_ROOT")/.v2-pg-restore.XXXXXX")"
cp -a --reflink=never "$V2_BACKUP/pg/." "$V2_STAGE/"
v2_compare_tree "$V2_BACKUP/pg" "$V2_STAGE"
install -d -m700 "$DTS_WORK_ROOT/restore-site"
tar --numeric-owner --same-owner --acls --xattrs -xpf "$V2_BACKUP/site-files.tar" -C "$DTS_WORK_ROOT/restore-site"
mv -T -- "$DTS_PG_ROOT" "$DTS_PG_ROOT.failed-v2-$(basename -- "$DTS_WORK_ROOT")"
mv -T -- "$V2_STAGE" "$DTS_PG_ROOT"
while IFS= read -r V2_REL; do
 [[ $V2_REL != /* && $V2_REL != *..* && -e $DTS_WORK_ROOT/restore-site/$V2_REL ]] || v2_die '现场文件恢复清单不合法'
 V2_TARGET="$DTS_DEPLOY_ROOT/$V2_REL"; V2_RETAINED="$V2_TARGET.failed-v2-$(basename -- "$DTS_WORK_ROOT")"
 v2_fresh "$V2_RETAINED"
 [[ ! -e $V2_TARGET && ! -L $V2_TARGET ]] || mv -T -- "$V2_TARGET" "$V2_RETAINED"
 cp -a -- "$DTS_WORK_ROOT/restore-site/$V2_REL" "$V2_TARGET"
done < "$V2_BACKUP/site-paths.txt"
v2_mark 93-restore-pre-repair-state
printf '已恢复 03 的处理前旧库副本及现场文件，失败副本仍保留；没有启动服务。\n'
printf '该恢复点可能仍有最初的错误属主/密钥，需查明故障后另建维护目录重新处理；它不是拷库前的新库或完整06patch原环境。\n'
