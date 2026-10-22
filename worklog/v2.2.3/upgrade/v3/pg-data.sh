#!/usr/bin/env bash
# Cold copy of the DTS PostgreSQL data directory from the old node to a new node.
set -euo pipefail
umask 077
export LC_ALL=C
usage() {
 cat <<'HELP'
Usage:
  bash pg-data.sh export --target DIR --output /abs/NEW.tar
  bash pg-data.sh import --target DIR --input /abs/FILE.tar [--move-existing-to /abs/NEW_DIR]
export  Old node, project stopped and PostgreSQL shut down cleanly. Archives
        TARGET/services/dts-pg/data with numeric owners and modes and writes FILE.tar.sha256
        and FILE.tar.manifest (type, owner, mode and content of every entry).
import  New node, project stopped. Verifies the archive, moves an existing data directory
        aside when --move-existing-to is given, extracts with numeric owners and checks the
        result against the manifest.
Next on the new node: site-secrets.sh plan/apply with the old .env, start every service except
dts-platform, dts-ingestion and dts-platform-webapp (README, om.html), then fix-platform-ingestion.sh
check and apply, which starts those three.
HELP
}
die() { printf 'STOP: %s\n' "$*" >&2; exit 2; }
fail() { printf 'FAILED: %s\n' "$*" >&2; exit 1; }
canon() { [[ $1 == /* && $1 != / && $1 != *$'\n'* && $1 != *$'\t'* && $(readlink -m -- "$1") == "$1" ]]; }
fresh() { canon "$1" && [[ ! -e $1 && ! -L $1 ]]; }
# Dies unless the filesystem of $1 has $2 bytes plus 1 GiB free; $3 names what needs the room.
need_space() {
 local free; free=$(df -PB1 -- "$1" | awk 'NR == 2 { print $4 }')
 (( free >= $2 + (1 << 30) )) || die "not enough free disk space for $3 under $1: $(( free / 1048576 )) MB free, $(( ($2 + (1 << 30)) / 1048576 )) MB needed (with 1 GB to spare); free space or use another disk"
}
apart() { [[ $1 != "$2" && $1 != "$2"/* && $2 != "$1"/* ]]; }
# Type, numeric owner, mode and path of every entry, then the content of every file.
manifest() { (cd "$1" && find . -printf '%y %U:%G %m %p\n' | sort -k4 && find . -type f -print0 | sort -z | xargs -0 -r sha256sum); }

MODE=${1:-}
case "$MODE" in -h|--help|'') usage; exit 0 ;; export|import) shift ;; *) usage >&2; exit 2 ;; esac
TARGET=''; OUTPUT=''; INPUT=''; MOVE=''
while (( $# )); do
 case "$1" in
 --target|--output|--input|--move-existing-to)
  [[ $# -ge 2 && -n $2 && $2 != --* ]] || die "missing value for $1"
  case "$1" in --target) TARGET=$2;; --output) OUTPUT=$2;; --input) INPUT=$2;; --move-existing-to) MOVE=$2;; esac
  shift 2 ;;
 *) die "unknown option: $1" ;;
 esac
done
[[ $EUID == 0 ]] || die 'run as root'
for TOOL in docker tar df du awk stat cut sha256sum find sort xargs readlink cmp mv dirname basename; do
 command -v "$TOOL" >/dev/null || die "missing offline command: $TOOL"
done
canon "$TARGET" && [[ -d $TARGET && -f $TARGET/docker-compose.legacy.yml ]] || die 'target must be an existing deployment directory'
DATA=$TARGET/services/dts-pg/data
RUNNING=$(docker ps -q --filter "label=com.docker.compose.project.working_dir=$TARGET")
[[ -z $RUNNING ]] || die "containers of $TARGET are running; stop the project first (./stop.sh legacy)"

if [[ $MODE == export ]]; then
 [[ -d $DATA && -n $(find "$DATA" -maxdepth 2 -name PG_VERSION -print -quit) ]] || die "no PostgreSQL data under $DATA"
 [[ -z $(find "$DATA" -name postmaster.pid -print -quit) ]] || die 'postmaster.pid present: PostgreSQL did not shut down cleanly. Start dts-pg alone, wait until it is healthy, stop it with "docker-compose -f docker-compose.legacy.yml stop -t 300 dts-pg" (the default 10 s can end a large cluster with SIGKILL), then export again'
 [[ $OUTPUT == *.tar ]] && fresh "$OUTPUT" && apart "$OUTPUT" "$TARGET" || die 'output must be a NEW absolute *.tar path outside the target'
 [[ ! -e $OUTPUT.sha256 && ! -e $OUTPUT.manifest && ! -e $OUTPUT.partial ]] || die 'output companions already exist'
 need_space "$(dirname -- "$OUTPUT")" "$(du -sb -- "$DATA" | cut -f1)" 'the archive'
 manifest "$DATA" > "$OUTPUT.manifest"
 tar -C "$TARGET/services/dts-pg" --numeric-owner -cf "$OUTPUT.partial" data
 mv -- "$OUTPUT.partial" "$OUTPUT"
 manifest "$DATA" | cmp -s - "$OUTPUT.manifest" || fail 'data changed while archiving; keep the project stopped and export again'
 (cd "$(dirname -- "$OUTPUT")" && sha256sum "$(basename -- "$OUTPUT")" > "$(basename -- "$OUTPUT").sha256" && sha256sum "$(basename -- "$OUTPUT").manifest" >> "$(basename -- "$OUTPUT").sha256")
 printf 'EXPORTED %s (%s files): copy FILE.tar, FILE.tar.sha256 and FILE.tar.manifest to the new node. The old node can be started again.\n' \
  "$OUTPUT" "$(grep -c '^f ' "$OUTPUT.manifest")"
else
 [[ $INPUT == *.tar ]] && canon "$INPUT" && [[ -f $INPUT && -f $INPUT.sha256 && -f $INPUT.manifest ]] || die 'input must be an absolute *.tar with .sha256 and .manifest next to it'
 # Before the checksum, which reads the whole archive. A moved-away data directory stays on the disk.
 need_space "$TARGET/services" "$(stat -c %s -- "$INPUT")" 'the imported data'
 (cd "$(dirname -- "$INPUT")" && sha256sum --quiet -c "$(basename -- "$INPUT").sha256") || die 'archive or manifest fails its checksum'
 if [[ -e $DATA || -L $DATA ]]; then
  [[ -n $MOVE ]] || die "$DATA exists; keep the new node's own data with --move-existing-to /abs/NEW_DIR"
  fresh "$MOVE" && apart "$MOVE" "$TARGET" || die 'move-existing-to must be a NEW directory outside the target'
  mv -T -- "$DATA" "$MOVE"
  printf 'moved the existing data directory to %s\n' "$MOVE"
 fi
 tar -C "$TARGET/services/dts-pg" --numeric-owner -xpf "$INPUT"
 manifest "$DATA" | cmp -s - "$INPUT.manifest" || fail "imported data differs from the manifest; do not start; restore from $MOVE"
 printf 'IMPORTED into %s (matches the manifest). Next: site-secrets.sh plan/apply with the old .env, start every service except dts-platform, dts-ingestion and dts-platform-webapp (README, om.html), then fix-platform-ingestion.sh check and apply.\n' "$DATA"
fi
