#!/usr/bin/env bash
# Offline tests: temporary files and mocked Docker only; never use deployment paths.
set -euo pipefail
HERE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
source "$HERE/lib.sh"
[[ $EUID == 0 ]] || v2_die 'Run as root for numeric ownership fixture tests'
T="$(mktemp -d)"; trap 'rm -rf -- "$T"' EXIT
N=0
run_case() {
 local expected=$1 actual; shift
 set +e
 (set -e; "$@") > "$T/result" 2>&1
 actual=$?
 set -e
 if [[ $expected == pass && $actual != 0 || $expected == fail && $actual == 0 ]]; then cat "$T/result"; printf 'FAIL %s: %s\n' "$expected" "$*"; exit 1; fi
 N=$((N+1))
}
ok() { run_case pass "$@"; }
bad() { run_case fail "$@"; }
cat > "$T/site.env" <<'ENV'
# Keep the existing site configuration verbatim.
PG_SUPER_PASSWORD='fixture secret'
IMAGE_DTS_PLATFORM=dts-platform:1.0.0
BASE_DOMAIN=site.invalid
DTS_MDM_GATEWAY_ENABLED=true
DTS_LITERAL=$(touch NEVER_EXECUTE_THIS)
ENV
ok v2_write_mdm_hold "$T/site.env" "$T/held.env"
check_hold() {
 sed 's/^DTS_MDM_GATEWAY_ENABLED=true$/DTS_MDM_GATEWAY_ENABLED=false/' "$T/site.env" > "$T/expected.env"
 cmp "$T/expected.env" "$T/held.env"
 [[ ! -e NEVER_EXECUTE_THIS ]]
}
ok check_hold
bad v2_write_mdm_hold "$T/site.env" "$T/held.env"
sed '/^DTS_MDM_GATEWAY_ENABLED=/d' "$T/site.env" > "$T/without.env"
ok v2_write_mdm_hold "$T/without.env" "$T/appended.env"
check_append() { grep -qx 'DTS_MDM_GATEWAY_ENABLED=false' "$T/appended.env"; head -n -1 "$T/appended.env" > "$T/prefix"; cmp "$T/prefix" "$T/without.env"; }
ok check_append
cp "$T/site.env" "$T/duplicate.env"; printf 'PG_SUPER_PASSWORD=duplicate\n' >> "$T/duplicate.env"
bad v2_write_mdm_hold "$T/duplicate.env" "$T/duplicate-out"
printf 'BROKEN="first\nsecond"\n' > "$T/multiline.env"
bad v2_write_mdm_hold "$T/multiline.env" "$T/multiline-out"
ln -s "$T/site.env" "$T/linked.env"
bad v2_write_mdm_hold "$T/linked.env" "$T/linked-out"
ln -s "$T/nonexistent" "$T/out-link"
bad v2_write_mdm_hold "$T/site.env" "$T/out-link"
mkdir -p "$T/a/sub"; printf content > "$T/a/sub/value"; cp -a "$T/a" "$T/b"
ok v2_compare_tree "$T/a" "$T/b"
printf changed > "$T/b/sub/value"
bad v2_compare_tree "$T/a" "$T/b"
cp -a "$T/a/sub/value" "$T/b/sub/value"; chmod 777 "$T/b/sub/value"
bad v2_compare_tree "$T/a" "$T/b"
ln -s "$T/a" "$T/link-tree"
bad v2_tree_manifest "$T/link-tree" "$T/link-manifest"
ln -s "$T/a/sub/value" "$T/a/link"
bad v2_tree_manifest "$T/a" "$T/inner-link-manifest"
rm "$T/a/link"
mkfifo "$T/a/fifo"
bad v2_tree_manifest "$T/a" "$T/fifo-manifest"
rm "$T/a/fifo"
DTS_WORK_ROOT="$T/work"; DTS_PG_ROOT="$T/pg"; DTS_PG_SUBDIR=pgdata
DTS_PG_LOG_DIR="$T/log"; DTS_PROJECT=fixture
DTS_EXPECTED_PG_IMAGE_ID="sha256:$(printf '%064d' 1)"
mkdir -p "$DTS_WORK_ROOT/backup/pg/pgdata/global" "$DTS_PG_ROOT/pgdata/global" "$DTS_PG_LOG_DIR"
printf 17 > "$DTS_PG_ROOT/pgdata/PG_VERSION"
printf control > "$DTS_PG_ROOT/pgdata/global/pg_control"
printf backup > "$DTS_WORK_ROOT/backup/pg/pgdata/global/pg_control"
printf complete > "$DTS_WORK_ROOT/03-stop-and-backup.complete"
# Shell function shadows Docker only inside these tests.
docker() {
 printf '%s\n' "$*" >> "$T/docker-calls"
 case "$1 $2" in
 'ps -q') [[ ${V2_TEST_RUNNING:-0} == 0 ]] || printf 'running-fixture\n'; return 0 ;;
 'image inspect') printf '%s\n' "$DTS_EXPECTED_PG_IMAGE_ID" ;;
 'run --rm') printf '54321 54322\n' ;;
 *) return 99 ;;
 esac
}
guard_marker() { rm "$DTS_WORK_ROOT/03-stop-and-backup.complete"; v2_fix_pg_permissions; }
bad guard_marker
printf complete > "$DTS_WORK_ROOT/03-stop-and-backup.complete"
guard_backup() { rm "$DTS_WORK_ROOT/backup/pg/pgdata/global/pg_control"; v2_fix_pg_permissions; }
bad guard_backup
printf backup > "$DTS_WORK_ROOT/backup/pg/pgdata/global/pg_control"
guard_running() { V2_TEST_RUNNING=1; v2_fix_pg_permissions; }
bad guard_running
guard_control() { rm "$DTS_PG_ROOT/pgdata/global/pg_control"; v2_fix_pg_permissions; }
bad guard_control
printf control > "$DTS_PG_ROOT/pgdata/global/pg_control"
guard_pid() { touch "$DTS_PG_ROOT/pgdata/postmaster.pid"; v2_fix_pg_permissions; }
bad guard_pid
rm "$DTS_PG_ROOT/pgdata/postmaster.pid"
guard_link() { ln -s "$T/a" "$DTS_PG_ROOT/link"; v2_fix_pg_permissions; }
bad guard_link
rm "$DTS_PG_ROOT/link"
check_no_chown_on_guards() { [[ $(stat -c %u "$DTS_PG_ROOT") == 0 ]]; ! grep -q '^run ' "$T/docker-calls"; }
ok check_no_chown_on_guards
cp -a "$DTS_PG_ROOT" "$T/pg-original"
ok v2_fix_pg_permissions
check_pg_repair() {
 [[ $(stat -c '%u:%g:%a' "$DTS_PG_ROOT") == 54321:54322:700 ]]
 [[ $(stat -c '%u:%g:%a' "$DTS_PG_ROOT/pgdata") == 54321:54322:700 ]]
 [[ $(stat -c '%u:%g:%a' "$DTS_PG_LOG_DIR") == 54321:54322:750 ]]
 cmp "$T/pg-original/pgdata/global/pg_control" "$DTS_PG_ROOT/pgdata/global/pg_control"
 [[ $(cat "$DTS_WORK_ROOT/backup/pg/pgdata/global/pg_control") == backup ]]
}
ok check_pg_repair
mkdir -p "$DTS_WORK_ROOT/inventory"
printf 'fixture:1.0.0\t%s\n' "$DTS_EXPECTED_PG_IMAGE_ID" > "$DTS_WORK_ROOT/inventory/images.tsv"
ok v2_check_image_refs
printf 'fixture:1.0.0\tsha256:changed\n' > "$DTS_WORK_ROOT/inventory/images.tsv"
bad v2_check_image_refs
ok v2_yes --yes
bad v2_yes
bad v2_yes --yes extra
printf 'PASS %s phase-1 tests (temporary fixtures, mocked Docker; no live changes)\n' "$N"
