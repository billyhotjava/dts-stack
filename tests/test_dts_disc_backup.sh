#!/usr/bin/env bash
# Exercise disc apply and rollback against a disposable site and Docker command fixture.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export site="$tmp/site" trace="$tmp/docker.log" fakeid="sha256:$(printf '%064d' 1)"
pg="$site/services/dts-pg/data"
mkdir -p "$pg/pgdata/pg_tblspc" "$tmp/disc/dts-stack/bin" "$tmp/disc/images" "$tmp/disc/extra" "$tmp/fake"
cp "$root/bin/dts-upgrade-lite.sh" "$tmp/disc/"
cp "$root/bin/dts-upgrade-lite" "$tmp/disc/dts-stack/bin/"
cp -r "$root/bin/lib" "$tmp/disc/dts-stack/bin/"
echo 17 > "$pg/pgdata/PG_VERSION"
echo 'IMAGE_DTS_PLATFORM=dts-platform:1' > "$site/imgversion.conf"
cp "$site/imgversion.conf" "$tmp/disc/dts-stack/"
printf 'LEGACY_STACK=true\n' > "$site/.env"
touch "$site/docker-compose.legacy.yml"
cat > "$tmp/fake/docker-compose" <<'SH'
#!/usr/bin/env bash
echo "$*" >> "$trace"
case " $* " in
 *" ps -q dts-pg "*) echo pg ;;
 *" ps -q "*) printf 'pg\napp\n' ;;
 *" --services "*) echo dts-platform ;;
esac
SH
cat > "$tmp/fake/docker" <<'SH'
#!/usr/bin/env bash
echo "$*" >> "$trace"
case "$1 $*" in
  *'.Mounts'*) echo "$site/services/dts-pg/data" ;;
  *'.State.Running'*) echo true ;;
  *'.Config.Image'*pg) echo postgres:17 ;;
  *'.Config.Image'*app) echo dts-platform:1 ;;
  *'.Image}'*|*'.Id}'*) echo "$fakeid" ;;
  *'compose.service'*) echo dts-platform ;;
  'save '*) echo "$fakeid" > "$3" ;;
esac
SH
chmod +x "$tmp/fake/"*
export PATH="$tmp/fake:$PATH"
disc() { bash "$tmp/disc/dts-upgrade-lite.sh" "$@" --target "$site" --backup-dir "$tmp/backup"; }
if disc apply --yes >/dev/null 2>&1; then exit 1; fi
test ! -e "$trace"
echo image > "$tmp/disc/images/new.tar"
(cd "$tmp/disc/images" && sha256sum new.tar) > "$tmp/disc/extra/checksums.txt"
echo '{"imagesIncluded":true}' > "$tmp/disc/extra/release-manifest.json"
disc apply --yes >/dev/null
cmp "$pg/pgdata/PG_VERSION" "$tmp/backup/services/dts-pg/data/pgdata/PG_VERSION"
test -s "$tmp/backup/rollback/containers.tsv"
awk '/^save /{saved=NR} / down$/{down=NR} /^load /{if (!(saved && saved<down && down<NR)) exit 1;loaded=1} END{if(!loaded)exit 1}' "$trace"
if disc apply --yes >/dev/null 2>&1; then exit 1; fi
disc rollback >/dev/null
grep -Fq "tag $fakeid dts-platform:1" "$trace"
echo corrupt >> "$tmp/backup/rollback/${fakeid#sha256:}.tar"
if disc rollback >/dev/null 2>&1; then exit 1; fi
