#!/usr/bin/env bash
# Prepare only: back up node2 images and collect a verified formal release over native SSH.
set -euo pipefail
umask 077
usage() { echo 'Usage: bash prepare-node.sh NODE1_IP [--bundle DIR] [--source-bundle DIR] [--target DIR]'; }
die() { echo "STOP: $*" >&2; exit 2; }
[[ ${1:-} != --help ]] || { usage; exit 0; }
BACKUP_ONLY=no
[[ ${1:-} != --backup-only ]] || { BACKUP_ONLY=yes; set -- 127.0.0.1 "${@:2}"; }
IP=${1:-}; [[ $IP =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || die 'provide the IPv4 address of node1'
IFS=. read -r a b c d <<< "$IP"; for n in "$a" "$b" "$c" "$d"; do ((10#$n<=255)) || die 'invalid IPv4 address'; done
shift
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
B=$(dirname "$HERE"); SOURCE=''; TARGET=/data/dts-stack
while (($#)); do
 (($#>=2)) || die 'missing option value'
 case $1 in --bundle) B=$2;; --source-bundle) SOURCE=$2;; --target) TARGET=$2;; *) die "unknown option $1";; esac
 shift 2
done
[[ $EUID == 0 ]] || die 'root required'
for tool in ssh scp docker sha256sum tar find readlink df du; do command -v "$tool" >/dev/null || die "missing $tool"; done
for p in "$B" "$TARGET"; do [[ $p == /* && $p != / && $(readlink -m "$p") == "$p" && -d $p ]] || die "invalid directory $p"; done
[[ $B != "$TARGET" && $B != "$TARGET"/* ]] || die 'bundle must be outside deployment'
SOURCE=${SOURCE:-/data/dtsbackup/${B##*/}}
[[ $SOURCE =~ ^/[A-Za-z0-9_./-]+$ && $SOURCE != *'/../'* ]] || die 'invalid source bundle path'
[[ -f $HERE/SHA256SUMS ]] || die 'use the formal v3 attachment'
(cd "$HERE"; sha256sum --quiet -c SHA256SUMS) || die 'tool checksum mismatch'
[[ $BACKUP_ONLY == yes || ( ! -e $B/images && ! -e $B/pkg ) ]] || die 'preserve existing images/pkg; use a fresh dated bundle'
WORK=$(mktemp -d /tmp/dts-node-transfer.XXXXXX)
SSH=(-o ControlMaster=auto -o ControlPersist=600 -o "ControlPath=$WORK/ssh" -o ConnectTimeout=15 -o StrictHostKeyChecking=ask)
finish() { ssh "${SSH[@]}" -O exit "root@$IP" >/dev/null 2>&1 || true; rm -rf -- "$WORK"; }
trap finish EXIT
# OpenSSH reads credentials directly from /dev/tty; no password variables/files/logging.
[[ $BACKUP_ONLY == yes ]] || ssh "${SSH[@]}" -MNf "root@$IP"
if [[ ! -e $B/rollback ]]; then
 STAGE=$B/.rollback-$(date +%Y%m%d-%H%M%S)-$$
 mkdir -m 700 "$STAGE"
 mapfile -t CIDS < <(docker ps -q --filter "label=com.docker.compose.project.working_dir=$TARGET")
 ((${#CIDS[@]})) || die 'no running deployment containers; original backup was not created'
 : > "$STAGE/containers.tsv"
 for cid in "${CIDS[@]}"; do
  docker inspect "$cid" --format '{{.Name}}{{"\t"}}{{index .Config.Labels "com.docker.compose.service"}}{{"\t"}}{{.Image}}{{"\t"}}{{.Config.Image}}' >> "$STAGE/containers.tsv"
 done
 awk -F '\t' '{print $4 "\t" $3}' "$STAGE/containers.tsv" | sort -u > "$STAGE/images.tsv"
 awk -F '\t' '{if(seen[$1] && seen[$1]!=$2)exit 1;seen[$1]=$2}' "$STAGE/images.tsv" || die 'ambiguous original tag mapping'
 NEED=0
 mapfile -t IDS < <(cut -f3 "$STAGE/containers.tsv" | sort -u)
 for id in "${IDS[@]}"; do NEED=$((NEED+$(docker image inspect "$id" --format '{{.Size}}'))); done
 FREE=$(df -PB1 "$B" | awk 'NR==2{print $4}')
 ((FREE>NEED+1073741824)) || die 'not enough disk space for rollback images'
 docker save -o "$STAGE/images.tar" "${IDS[@]}"
 tar -tf "$STAGE/images.tar" >/dev/null
 cp "$TARGET/imgversion.conf" "$STAGE/imgversion.conf"
 (cd "$STAGE"; sha256sum images.tar images.tsv containers.tsv imgversion.conf > SHA256SUMS; sha256sum --quiet -c SHA256SUMS)
 echo 'image-only rollback point; database/config cold backup is still required for full rollback' > "$STAGE/COMPLETE"
 mv "$STAGE" "$B/rollback"
else
 [[ -f $B/rollback/COMPLETE ]] || die 'incomplete rollback directory; preserve it for review'
 (cd "$B/rollback"; sha256sum --quiet -c SHA256SUMS) || die 'existing rollback backup is corrupt'
fi
[[ $BACKUP_ONLY != yes ]] || { echo "BACKUP COMPLETE: $B/rollback; services unchanged"; exit 0; }
# Remote helper is part of the same formally installed tool attachment on node1.
REMOTE=$(ssh "${SSH[@]}" "root@$IP" "bash $SOURCE/dts-upgrade-v3/export-node.sh $SOURCE")
[[ $REMOTE =~ ^/opt/prod/s10/v2.2.3/builds/offline/node-export-[A-Za-z0-9_-]+$ ]] || die 'invalid remote export path'
STAGE=$B/.incoming-$(date +%Y%m%d-%H%M%S)-$$
mkdir -m 700 "$STAGE"
scp "${SSH[@]}" "root@$IP:$REMOTE/bundle.tar" "$STAGE/bundle.tar"
scp "${SSH[@]}" "root@$IP:$REMOTE/bundle.tar.sha256" "$STAGE/bundle.tar.sha256"
(cd "$STAGE"; sha256sum --quiet -c bundle.tar.sha256) || die 'transfer checksum mismatch'
while IFS= read -r path; do
 [[ $path != /* && $path != *'../'* && ( $path == pkg || $path == pkg/* || $path == images || $path == images/* ) ]] || die 'unsafe transferred archive member'
done < <(tar -tf "$STAGE/bundle.tar")
[[ -z $(tar -tvf "$STAGE/bundle.tar" | awk 'substr($0,1,1)!="-" && substr($0,1,1)!="d"') ]] || die 'unsupported archive link/device'
tar -xf "$STAGE/bundle.tar" -C "$STAGE"
source "$HERE/lib/release-images.sh"
release_inventory "$STAGE/pkg" "$STAGE/images" "$WORK/verify"
mv "$STAGE/pkg" "$B/pkg"; mv "$STAGE/images" "$B/images"
echo "PREPARED: $B/images, $B/pkg; original running images: $B/rollback. No images loaded or services stopped."
