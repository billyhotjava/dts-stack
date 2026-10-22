#!/usr/bin/env bash
# Offline tests: real tar, sha256 and numeric owners; docker only answers "is anything running".
set -euo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Run as root (numeric owner 999 is part of the check)'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
TOOL=$HERE/pg-data.sh
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
printf '#!/usr/bin/env bash\n[[ ${FAKE_RUNNING:-0} == 0 ]] || echo abc123\n' > "$T/bin/docker"
chmod +x "$T/bin/docker"; export PATH="$T/bin:$PATH"
fail() { echo "FAIL $CASE: $*" >&2; exit 1; }
node() { # deployment with a cold PostgreSQL data directory owned by 999
 mkdir -p "$1/services/dts-pg/data/pgdata/base/1"
 : > "$1/docker-compose.legacy.yml"
 echo 17 > "$1/services/dts-pg/data/pgdata/PG_VERSION"
 echo "$2" > "$1/services/dts-pg/data/pgdata/base/1/rel"
 chown -R 999:999 "$1/services/dts-pg/data"; chmod 700 "$1/services/dts-pg/data/pgdata"
}
run() { set +e; "$@" > "$T/out" 2>&1; RC=$?; set -e; }
N=0
for CASE in help export export_running export_unclean export_output_exists export_no_space import import_no_space import_existing import_move import_corrupt import_running; do
 W=$T/$CASE; mkdir -p "$W"; OLD=$W/old; NEW=$W/new; A=$W/out/pg.tar; mkdir -p "$W/out"
 node "$OLD" old-data; node "$NEW" new-data; unset FAKE_RUNNING
 case "$CASE" in
 help) run bash "$TOOL" --help; [[ $RC == 0 ]] && grep -q 'import --target' "$T/out" || fail help ;;
 export|import|import_existing|import_move|import_corrupt|import_running|import_no_space)
  run bash "$TOOL" export --target "$OLD" --output "$A"
  [[ $RC == 0 && -f $A && -f $A.sha256 && -f $A.manifest ]] || { cat "$T/out"; fail 'export failed'; }
  grep -q '^d 999:999 700 ./pgdata$' "$A.manifest" || fail 'manifest lacks numeric owner/mode'
  case "$CASE" in
  export) (cd "$W/out" && sha256sum --quiet -c pg.tar.sha256) || fail 'export checksum' ;;
  import_no_space)
   # An archive that would not fit (sparse, 10 TiB): stopped before reading it or touching the data.
   rm -rf "$NEW/services/dts-pg/data"; mkdir -p "$NEW/services/dts-pg"; truncate -s 10T "$A"
   run bash "$TOOL" import --target "$NEW" --input "$A"
   [[ $RC == 2 && ! -e $NEW/services/dts-pg/data ]] && grep -q '^STOP: not enough free disk space for the imported data' "$T/out" || { cat "$T/out"; fail 'import without room'; } ;;
  import)
   rm -rf "$NEW/services/dts-pg/data"
   run bash "$TOOL" import --target "$NEW" --input "$A"; [[ $RC == 0 ]] || { cat "$T/out"; fail 'import failed'; }
   grep -qx old-data "$NEW/services/dts-pg/data/pgdata/base/1/rel" || fail 'content not imported'
   [[ $(stat -c '%u:%g %a' "$NEW/services/dts-pg/data/pgdata") == '999:999 700' ]] || fail 'owner/mode not preserved' ;;
  import_existing)
   run bash "$TOOL" import --target "$NEW" --input "$A"; [[ $RC == 2 ]] || fail 'existing data overwritten without --move-existing-to'
   grep -qx new-data "$NEW/services/dts-pg/data/pgdata/base/1/rel" || fail 'existing data touched' ;;
  import_move)
   run bash "$TOOL" import --target "$NEW" --input "$A" --move-existing-to "$W/kept"; [[ $RC == 0 ]] || { cat "$T/out"; fail 'import with move failed'; }
   grep -qx new-data "$W/kept/pgdata/base/1/rel" && grep -qx old-data "$NEW/services/dts-pg/data/pgdata/base/1/rel" || fail 'move/import content' ;;
  import_corrupt)
   echo tamper >> "$A"; rm -rf "$NEW/services/dts-pg/data"
   run bash "$TOOL" import --target "$NEW" --input "$A"; [[ $RC == 2 && ! -e $NEW/services/dts-pg/data ]] || fail 'corrupt archive accepted' ;;
  import_running)
   rm -rf "$NEW/services/dts-pg/data"; export FAKE_RUNNING=1
   run bash "$TOOL" import --target "$NEW" --input "$A"; [[ $RC == 2 && ! -e $NEW/services/dts-pg/data ]] || fail 'imported while running' ;;
  esac ;;
 export_running) export FAKE_RUNNING=1; run bash "$TOOL" export --target "$OLD" --output "$A"; [[ $RC == 2 && ! -e $A ]] || fail 'exported while running' ;;
 export_unclean) : > "$OLD/services/dts-pg/data/pgdata/postmaster.pid"; run bash "$TOOL" export --target "$OLD" --output "$A"; [[ $RC == 2 && ! -e $A ]] || fail 'exported an unclean cluster' ;;
 export_output_exists) : > "$A"; run bash "$TOOL" export --target "$OLD" --output "$A"; [[ $RC == 2 ]] || fail 'overwrote output' ;;
 export_no_space)
  truncate -s 10T "$OLD/services/dts-pg/data/pgdata/huge"; run bash "$TOOL" export --target "$OLD" --output "$A"
  [[ $RC == 2 && ! -e $A && ! -e $A.partial ]] && grep -q '^STOP: not enough free disk space for the archive' "$T/out" || { cat "$T/out"; fail 'export without room'; } ;;
 esac
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s pg-data cases; real tar/sha256/numeric owners, fake docker.\n' "$N"
