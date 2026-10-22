#!/usr/bin/env bash
# Step 03: back up every database and role, and record the five preservation inventories as the baseline.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/03-backup.sh --run DIR [--again]
With only PG running (anything a restart policy brought back is stopped again), dumps every database
and role into <run>/pg-cluster.before.sql.gz (its size is shown every 30 seconds) and captures the
screen, user, Keycloak and dependency inventories that step 05 compares against.
A finished backup of the run is never overwritten; --again keeps it under a timestamped name and
takes a new one. If you backed up by hand, record it with mark-done.sh; step 04 then dumps
dts_platform itself, and step 05 needs this step's inventories (run it, or record 05 by hand).
HELP
 exit 0
fi
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
RUN_ARG=''; AGAIN_BACKUP=no
while (( $# )); do
 case "$1" in
 --run) [[ $# -ge 2 ]] || { echo 'STOP: missing value for --run' >&2; exit 2; }; RUN_ARG=$2; shift 2 ;;
 --again) AGAIN_BACKUP=yes; shift ;;
 *) echo "STOP: unknown option: $1 (see --help)" >&2; exit 2 ;;
 esac
done
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
load_run "$RUN_ARG"
require_done 02-stop
begin_step 'Back up every database and role' changes
resolve_pg
STAGE=only-pg; LOGF=$RUN/stop.log
AGAIN=$(stop_non_pg) || exit 1
[[ -z ${AGAIN// } ]] || printf 'WARN: came back after step 02 and stopped again:%s\n' "$AGAIN" | tee -a "$RUN/advisories.txt"
STAGE=existing-backup; LOGF=''
if [[ -f $RUN/pg-cluster.before.sql.gz || -d $RUN/before ]]; then
 [[ $AGAIN_BACKUP == yes ]] || { echo "STOP: this run already has a backup ($RUN/pg-cluster.before.sql.gz, sha256 $(cut -c1-16 "$RUN/backup.sha256" 2>/dev/null)); it is kept. To take a new one as well, add --again." >&2; exit 2; }
 SUFFIX=$(date +%Y%m%d-%H%M%S)
 for OLD in pg-cluster.before.sql.gz backup.sha256 before before.log; do [[ ! -e $RUN/$OLD ]] || mv -- "$RUN/$OLD" "$RUN/$OLD.$SUFFIX"; done
 note "earlier backup kept with suffix .$SUFFIX"
fi
rm -f -- "$RUN/pg-cluster.before.sql.gz.partial"
STAGE=space-check
check_space stop
STAGE=cluster-backup; LOGF=$RUN/private/cluster-backup.stderr
printf '[03] Back up ALL PG databases and roles; do not interrupt.\n'
df -Pk "$RUN" > "$RUN/disk-space.txt"
( while sleep "${DTS_PROGRESS_SECONDS:-30}" < /dev/null > /dev/null 2>&1; do
   printf '  backup: %s MB written so far\n' "$(( $(stat -c %s -- "$RUN/pg-cluster.before.sql.gz.partial" 2>/dev/null || echo 0) / 1048576 ))"
  done ) &
PROGRESS_PID=$!
docker exec "$PG" sh -c 'exec pg_dumpall -U "$POSTGRES_USER" --quote-all-identifiers' 2> "$RUN/private/cluster-backup.stderr" | gzip -c > "$RUN/pg-cluster.before.sql.gz.partial"
kill "$PROGRESS_PID" 2>/dev/null || true; wait "$PROGRESS_PID" 2>/dev/null || true; PROGRESS_PID=''
gzip -t "$RUN/pg-cluster.before.sql.gz.partial"
[[ -s $RUN/pg-cluster.before.sql.gz.partial ]] || { echo 'STOP: empty backup' >&2; exit 1; }
mv "$RUN/pg-cluster.before.sql.gz.partial" "$RUN/pg-cluster.before.sql.gz"
(cd "$RUN"; sha256sum pg-cluster.before.sql.gz > backup.sha256)
note "backup: pg-cluster.before.sql.gz $(( $(wc -c < "$RUN/pg-cluster.before.sql.gz") / 1048576 )) MB, sha256 $(cut -c1-16 "$RUN/backup.sha256")"
STAGE=inventories; LOGF=$RUN/before.log
bash "$CAPTURE" before "$PG" "$RUN/before" --writes-frozen > "$RUN/before.log" 2>&1
STAGE=done
