#!/usr/bin/env bash
# Isolated shell regression suite. Mock Docker; real temporary cp/stat/sha256sum.
set -euo pipefail
DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
T="$(mktemp -d)"; trap 'rm -rf -- "$T"' EXIT
export FAKE_ROOT="$T" FAKE_RUNNING=none
mkdir -p "$T/bin" "$T/old/services/dts-pg/data/pgdata/global" "$T/old/uploads" "$T/old/volume-kafka" "$T/old/volume-es" "$T/new/services/dts-pg" "$T/reports"
printf '17\n' > "$T/old/services/dts-pg/data/pgdata/PG_VERSION"
printf 'control\n' > "$T/old/services/dts-pg/data/pgdata/global/pg_control"
printf 'data\n' > "$T/old/services/dts-pg/data/pgdata/relation"
chmod 700 "$T/old/services/dts-pg/data/pgdata"
printf 'message\n' > "$T/old/volume-kafka/log"
printf 'index\n' > "$T/old/volume-es/index"
printf 'SITE=fixture\n' > "$T/old/.env"; printf 'services: {}\n' > "$T/old/docker-compose.legacy.yml"
cat > "$T/bin/docker-compose" <<'MOCK'
#!/usr/bin/env bash
cat <<'YAML'
services:
  dts-pg:
    image: postgres:17.6
  dts-platform:
    image: dts-platform:1.0.0
YAML
MOCK
cat > "$T/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf '%s\n' "$*" >> "$FAKE_ROOT/docker-calls"
case "$1" in
 info) printf '%s\n' "${FAKE_DAEMON:-daemon-old}";;
 ps)
  if [[ $2 == -aq ]]; then printf 'pg\nweb\n';
  elif [[ ${FAKE_RUNNING:-none} == unrelated && $* == *label=com.docker.compose.project* ]]; then :;
  elif [[ ${FAKE_RUNNING:-none} != none ]]; then printf '%s\n' "$FAKE_RUNNING"; fi;;
 inspect)
  cid=$2; f=$4
  case "$f" in
   *'com.docker.compose.service'*) if [[ $cid == pg ]]; then echo dts-pg; else echo dts-platform; fi;;
   *'com.docker.compose.project.working_dir'*) printf '%s\n' "$FAKE_ROOT/old";;
   *'com.docker.compose.project"'*) echo old;;
   '{{.Image}}') if [[ $cid == unrelated ]]; then echo sha256:333333; elif [[ $cid == pg ]]; then echo sha256:111111; else echo sha256:222222; fi;;
   '{{.Config.Image}}') if [[ $cid == unrelated ]]; then echo unrelated:1; elif [[ $cid == pg || ${FAKE_CONFLICT:-0} == 1 ]]; then echo postgres:17.6; else echo dts-platform:1.0.0; fi;;
   '{{.State.Status}}') echo "${FAKE_STATE:-running}";;
   '{{.State.ExitCode}}') echo "${FAKE_EXIT:-0}";;
   *'.State.Health'*) echo "${FAKE_HEALTH:-healthy}";;
   *'.Config.Env'*) echo PGDATA=/var/lib/postgresql/data/pgdata;;
   *'.Mounts'*)
    if [[ $cid == unrelated ]]; then printf 'bind\t/var/run/docker.sock\t/var/run/docker.sock\ttrue\t-\n';
    elif [[ $cid == pg ]]; then
     printf 'bind\t%s\t/var/lib/postgresql/data\ttrue\t-\n' "$FAKE_ROOT/old/services/dts-pg/data"
     printf 'bind\t%s\t/var/lib/postgresql/data/log\ttrue\t-\n' "$FAKE_ROOT/old/pglogs"
     if [[ ${FAKE_SUBMOUNT:-0} == 1 ]]; then printf 'bind\t%s\t/var/lib/postgresql/data/pgdata/pg_wal\ttrue\t-\n' "$FAKE_ROOT/wal"; fi
    else
     printf 'bind\t%s\t/data/uploads\ttrue\t-\n' "$FAKE_ROOT/old/uploads"
     printf 'bind\t/var/run/docker.sock\t/var/run/docker.sock\ttrue\t-\n'
     printf 'volume\t%s\t/var/lib/kafka/data\ttrue\told_dts-kafka-data\n' "$FAKE_ROOT/old/volume-kafka"
     printf 'volume\t%s\t/usr/share/elasticsearch/data\ttrue\told_elasticsearch-data\n' "$FAKE_ROOT/old/volume-es"
    fi;;
   *) echo "unknown inspect: $f" >&2;exit 92;;
  esac;;
 image)
  [[ $2 == inspect ]]
  case "$3" in
   postgres:17.6|sha256:111111) echo sha256:111111;;
   dts-platform:1.0.0|sha256:222222) echo sha256:222222;;
   wrong:17) echo sha256:333333;;
   *) exit 1;;
  esac;;
 save)
  mkdir -p "$FAKE_ROOT/archive"; printf '{}\n' > "$FAKE_ROOT/archive/manifest.json"
  tar -cf "$3" -C "$FAKE_ROOT/archive" manifest.json;;
 load) echo loaded;;
 tag) [[ ${FAKE_FAIL_TAG:-0} != 1 ]];;
 volume)
  name=$3
  if [[ $2 == create ]]; then
   name="${@: -1}"; mkdir -p "$FAKE_ROOT/volumes/$name"; echo "$name"; exit 0
  fi
  case "$name" in
   old_dts-kafka-data) path="$FAKE_ROOT/old/volume-kafka";;
   old_elasticsearch-data) path="$FAKE_ROOT/old/volume-es";;
   *) path="$FAKE_ROOT/volumes/$name"; [[ -d $path ]] || exit 1;;
  esac
  case "${5:-}" in '{{.Driver}}') echo local;; '{{json .Options}}') echo "${FAKE_VOLUME_OPTIONS:-null}";; '{{.Mountpoint}}') echo "$path";; *) echo inspect;; esac;;
 exec) [[ ${FAKE_SQL_FAIL:-0} != 1 ]] || exit 3; cat "$FAKE_ROOT/screens.tsv";;
 *) echo "unknown docker: $*" >&2;exit 93;;
esac
MOCK
for forbidden in python python3 jq; do
 cat > "$T/bin/$forbidden" <<'MOCK'
#!/usr/bin/env bash
echo FORBIDDEN >> "$FAKE_ROOT/docker-calls"
exit 97
MOCK
done
chmod +x "$T/bin/"*
export PATH="$T/bin:$PATH"
OPS="$DIR/run-ops.sh"; count=0
ok() { if "$@" > "$T/last.log" 2>&1; then count=$((count+1)); else cat "$T/last.log"; echo "FAIL: $*" >&2; exit 1; fi; }
bad() { if "$@" > "$T/last.log" 2>&1; then echo "UNEXPECTED SUCCESS: $*" >&2; exit 1; else count=$((count+1)); fi; }
check() { "$@" || { echo "ASSERTION FAILED: $*" >&2; exit 1; }; }
SNAP="$T/snapshot"
ok "$OPS" --help
bad "$OPS" inventory --target "$T/old" --output
bad "$OPS" inventory --target "$T/old" --project old --output "$T/submount" --anchor pg --runtime-image missing
bad env FAKE_SUBMOUNT=1 "$OPS" inventory --target "$T/old" --project old --output "$T/submount2"
bad env FAKE_CONFLICT=1 "$OPS" inventory --target "$T/old" --anchor pg --output "$T/conflicting-ids"
ok "$OPS" inventory --target "$T/old" --anchor pg --output "$SNAP"
ok env FAKE_RUNNING=unrelated "$OPS" assert-stopped --snapshot "$SNAP"
mkdir "$T/historical-json"
bad "$OPS" backup-images --snapshot "$T/historical-json" --yes
check test "$(cat "$SNAP/COMPLETE")" = shell-tsv-v1
check grep -q $'relative_pgdata\tpgdata' "$SNAP/pg.tsv"
bad "$OPS" inventory --target "$T/old" --anchor pg --output "$SNAP"
bad "$OPS" backup-images --snapshot "$SNAP"
ok "$OPS" backup-images --snapshot "$SNAP" --yes
check test -s "$SNAP/images/images.tar"
check bash -c '! grep -q "^tag " "$1"' bash "$T/docker-calls"
ok "$OPS" verify-images --backup "$SNAP/images"
cp "$SNAP/images/images.tar" "$T/archive-good"
printf 'corruption' >> "$SNAP/images/images.tar"
bad "$OPS" verify-images --backup "$SNAP/images"
cp "$T/archive-good" "$SNAP/images/images.tar"
bad env FAKE_RUNNING=web "$OPS" restore-images --backup "$SNAP/images" --stopped-project new --yes
check bash -c '! grep -q "^load " "$1"' bash "$T/docker-calls"
bad env FAKE_DAEMON=other "$OPS" restore-images --backup "$SNAP/images" --stopped-project new --yes
ok "$OPS" restore-images --backup "$SNAP/images" --stopped-project new --yes
ok env FAKE_DAEMON=other "$OPS" restore-images --backup "$SNAP/images" --stopped-project isolated --allow-other-daemon --yes
check grep -q '^tag sha256:222222 dts-platform:1.0.0$' "$T/docker-calls"
bad env FAKE_RUNNING=web "$OPS" assert-stopped --snapshot "$SNAP"
bad "$OPS" copy-pg --snapshot "$SNAP" --destination "$T/old/services/dts-pg/data/pgdata/overlap" --target-image postgres:17.6 --receipt "$T/reports/overlap.tsv" --yes
bad "$OPS" copy-pg --snapshot "$SNAP" --destination "$T/new/services/dts-pg/data" --target-image wrong:17 --receipt "$T/reports/pg-wrong.tsv" --yes
printf 'pid' > "$T/old/services/dts-pg/data/pgdata/postmaster.pid"
bad "$OPS" copy-pg --snapshot "$SNAP" --destination "$T/new/services/dts-pg/data" --target-image postgres:17.6 --receipt "$T/reports/pg-pid.tsv" --yes
rm "$T/old/services/dts-pg/data/pgdata/postmaster.pid"
ln -s /tmp "$T/old/services/dts-pg/data/pgdata/link"
bad "$OPS" copy-pg --snapshot "$SNAP" --destination "$T/new/services/dts-pg/data" --target-image postgres:17.6 --receipt "$T/reports/pg-link.tsv" --yes
rm "$T/old/services/dts-pg/data/pgdata/link"
ok "$OPS" copy-pg --snapshot "$SNAP" --destination "$T/new/services/dts-pg/data" --target-image postgres:17.6 --receipt "$T/reports/pg.tsv" --yes
check test "$(stat -c %i "$T/old/services/dts-pg/data/pgdata/relation")" != "$(stat -c %i "$T/new/services/dts-pg/data/pgdata/relation")"
printf 'new-only\n' > "$T/new/services/dts-pg/data/pgdata/relation"
check grep -qx data "$T/old/services/dts-pg/data/pgdata/relation"
bad "$OPS" copy-pg --snapshot "$SNAP" --destination "$T/new/services/dts-pg/data" --target-image postgres:17.6 --receipt "$T/reports/pg-repeat.tsv" --yes
bad env FAKE_VOLUME_OPTIONS='{"type":"nfs"}' "$OPS" copy-volume --snapshot "$SNAP" --source-volume old_dts-kafka-data --destination-volume new_dts-kafka-data --new-project new --volume-key dts-kafka-data --receipt "$T/reports/kafka-nfs.tsv" --yes
ok "$OPS" copy-volume --snapshot "$SNAP" --source-volume old_dts-kafka-data --destination-volume new_dts-kafka-data --new-project new --volume-key dts-kafka-data --receipt "$T/reports/kafka.tsv" --yes
check cmp "$T/old/volume-kafka/log" "$T/volumes/new_dts-kafka-data/log"
bad "$OPS" copy-volume --snapshot "$SNAP" --source-volume old_dts-kafka-data --destination-volume new_dts-kafka-data --new-project new --volume-key dts-kafka-data --receipt "$T/reports/kafka-repeat.tsv" --yes
ok "$OPS" verify-runtime --snapshot "$SNAP" --output "$T/reports/runtime.tsv"
bad "$OPS" verify-runtime --snapshot "$SNAP" --one-shot dts-platform --output "$T/reports/running-init.tsv"
bad "$OPS" verify-runtime --snapshot "$SNAP" --project wrong --output "$T/reports/wrong-project.tsv"
bad env FAKE_HEALTH=unhealthy "$OPS" verify-runtime --snapshot "$SNAP" --output "$T/reports/unhealthy.tsv"
bad env FAKE_STATE=exited FAKE_EXIT=1 "$OPS" verify-runtime --snapshot "$SNAP" --one-shot dts-platform --output "$T/reports/failed-init.tsv"
cat > "$T/screens.tsv" <<'SCREENS'
DTS_SCREEN_TSV_V1
COUNT	SCREEN	1
COUNT	VERSION	0
COUNT	ACCESS	0
SCREEN	42	0123456789abcdef0123456789abcdef
SCREENS
ok "$OPS" screens --container pg --output "$T/reports/screens-before.tsv"
ok "$OPS" screens --container pg --output "$T/reports/screens-after.tsv"
ok "$OPS" compare-screens --before "$T/reports/screens-before.tsv" --after "$T/reports/screens-after.tsv" --output "$T/reports/compare.txt"
sed 's/0123456789abcdef0123456789abcdef/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa/' "$T/reports/screens-before.tsv" > "$T/changed.tsv"
bad "$OPS" compare-screens --before "$T/reports/screens-before.tsv" --after "$T/changed.tsv" --output "$T/reports/changed.txt"
: > "$T/empty.tsv"
bad "$OPS" compare-screens --before "$T/empty.tsv" --after "$T/empty.tsv" --output "$T/reports/empty.txt"
sed '/^SCREEN/d' "$T/screens.tsv" > "$T/truncated.tsv"
bad "$OPS" compare-screens --before "$T/truncated.tsv" --after "$T/truncated.tsv" --output "$T/reports/truncated.txt"
cat "$T/screens.tsv" > "$T/duplicate.tsv"
printf 'SCREEN\t42\t0123456789abcdef0123456789abcdef\n' >> "$T/duplicate.tsv"
bad "$OPS" compare-screens --before "$T/duplicate.tsv" --after "$T/duplicate.tsv" --output "$T/reports/duplicate.txt"
bad env FAKE_SQL_FAIL=1 "$OPS" screens --container pg --output "$T/reports/sql-failed.tsv"
check test ! -e "$T/reports/sql-failed.tsv"
check bash -c '! grep -q FORBIDDEN "$1"' bash "$T/docker-calls"
printf 'PASS %s shell cases; no Python/jq, no real Docker mutations; real temporary file copy verified.\n' "$count"
