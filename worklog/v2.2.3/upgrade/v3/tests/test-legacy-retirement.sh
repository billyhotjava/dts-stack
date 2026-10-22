#!/usr/bin/env bash
# Offline tests of lib/legacy-model-retirement.sh around its backup: fake docker, real files, no database.
set -euo pipefail
umask 077
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
mkdir -p "$T/bin"
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
ARGS=$*; printf '%s\n' "${ARGS//$'\n'/ }" >> "$FAKE_CALLS"
case "$1" in
 inspect)
  case "${@: -1}" in
   *State.Running*) echo true ;;
   *project.working_dir*) echo /fake/deploy ;;
   *com.docker.compose.project*) echo fixture ;;
   '{{.Id}}') echo pgid ;;
   *) printf 'image=sha256:fixture\nmount=/fake/deploy/services/dts-pg/data -> /var/lib/postgresql/data\n' ;;
  esac ;;
 ps) echo pgid ;;
 exec)
  if [[ $* == *pg_dump* ]]; then printf 'PGDMP-fixture'
  elif [[ $* == *'pg_restore --list'* ]]; then cat > /dev/null; printf '1; 1259 16385 TABLE public databasechangelog postgres\n'
  elif [[ $* == *psql* ]]; then cat > /dev/null; printf 'NOTICE:  PREPARED archive=fixture; start official migrations separately\n'
  else exit 97; fi ;;
 *) exit 98 ;;
esac
MOCK
chmod +x "$T/bin/docker"; export PATH="$T/bin:$PATH"
fail() { echo "FAIL $CASE: $*" >&2; exit 1; }
printf 'cluster dump\n' | gzip -c > "$T/pg-cluster.before.sql.gz"
: > "$T/empty.gz"
N=0
for CASE in with_cluster_backup own_dump missing_backup empty_backup relative_backup preview_with_backup; do
 W=$T/$CASE; mkdir -p "$W"; export FAKE_CALLS=$W/calls; : > "$FAKE_CALLS"
 ARGS=(apply pgid dts_platform "$W/out" --copied-pg --old-models-unused --yes); EXPECT=fail
 case $CASE in
  with_cluster_backup) EXPECT=pass; ARGS+=("--cluster-backup=$T/pg-cluster.before.sql.gz") ;;
  own_dump) EXPECT=pass ;;
  missing_backup) ARGS+=("--cluster-backup=$T/none.gz") ;;
  empty_backup) ARGS+=("--cluster-backup=$T/empty.gz") ;;
  relative_backup) ARGS+=(--cluster-backup=pg-cluster.before.sql.gz) ;;
  preview_with_backup) ARGS=(preview pgid dts_platform "$W/out" "--cluster-backup=$T/pg-cluster.before.sql.gz") ;;
 esac
 set +e; bash "$HERE/lib/legacy-model-retirement.sh" "${ARGS[@]}" > "$W/log" 2>&1; RC=$?; set -e
 if [[ $EXPECT == pass && $RC != 0 || $EXPECT == fail && $RC == 0 ]]; then cat "$W/log"; fail "unexpected exit $RC"; fi
 case $CASE in
  with_cluster_backup)
   # The caller's backup of every database replaces the second dump (and its table-of-contents check).
   if grep -qE 'pg_dump|pg_restore' "$FAKE_CALLS"; then fail 'dumped dts_platform again'; fi
   [[ ! -e $W/out/dts_platform.before.dump ]] || fail 'own dump written'
   grep -qx "cluster_backup=$T/pg-cluster.before.sql.gz" "$W/out/run.meta" || fail 'backup not recorded'
   grep -q '^cluster_backup_bytes=[1-9]' "$W/out/run.meta" || fail 'size not recorded'
   grep -q '^PASS apply' "$W/log" || fail 'no PASS' ;;
  own_dump)
   grep -q 'pg_dump' "$FAKE_CALLS" || fail 'no own dump'
   # pg_restore --list must take the whole dump: fed a large one, the bare command fails the exec.
   grep -qF 'sh -c pg_restore --list; rc=$?; cat > /dev/null; exit $rc' "$FAKE_CALLS" || fail 'list does not read the whole dump'
   [[ -s $W/out/dts_platform.before.dump && -s $W/out/backup.list && -s $W/out/backup.sha256 ]] || fail 'backup files missing' ;;
  *)
   grep -q '^STOP: --cluster-backup' "$W/log" || fail 'no STOP'
   if grep -q psql "$FAKE_CALLS"; then fail 'prepared despite the STOP'; fi ;;
 esac
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s legacy-retirement backup cases; fake docker, real files, no database.\n' "$N"
