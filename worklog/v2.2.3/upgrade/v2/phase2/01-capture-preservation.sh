#!/usr/bin/env bash
# Read-only business fingerprints; no stop/start, data updates or configuration writes.
set -euo pipefail
umask 077
export LC_ALL=C
[[ $# == 3 || ( $# == 4 && $4 == --writes-frozen ) ]] || { echo 'Usage: 01-capture-preservation.sh before|after PG_CONTAINER NEW_ABSOLUTE_OUTPUT [--writes-frozen]' >&2; exit 2; }
SIDE=$1; PG=$2; OUT=$3
[[ $SIDE == before || $SIDE == after ]] || exit 2
[[ $PG =~ ^[a-zA-Z0-9][a-zA-Z0-9_.-]*$ && $OUT == /* && $OUT != / && $OUT != *$'\n'* && $OUT != *$'\t'* && ! -e $OUT && ! -L $OUT ]] || exit 2
OPS="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
ROOT="$(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')"
[[ $ROOT == /* ]] || { echo 'PG must belong to the formal Compose deployment' >&2; exit 2; }
ACTUAL_OUT="$(readlink -m "$OUT")"; ACTUAL_ROOT="$(readlink -m "$ROOT")"
[[ $ACTUAL_OUT != "$ACTUAL_ROOT" && $ACTUAL_OUT != "$ACTUAL_ROOT"/* && $ACTUAL_ROOT != "$ACTUAL_OUT"/* ]] || { echo 'Evidence and deployment directories must not overlap' >&2; exit 2; }
install -d -m 700 "$OUT"
printf 'side=%s\nwrites_frozen=%s\n' "$SIDE" "$([[ $# == 4 ]] && echo yes || echo no)" > "$OUT/capture.meta"
docker inspect "$PG" --format 'image={{.Image}}' >> "$OUT/capture.meta"
for KIND in screens admin keycloak dependencies identityextras; do
 case "$KIND" in
 screens) DB=dts_analytics; SQL=screen-inventory-tsv.sql ;;
 admin) DB=dts_admin; SQL=admin-inventory-tsv.sql ;;
 keycloak) DB=dts_keycloak; SQL=keycloak-inventory-tsv.sql ;;
 dependencies) DB=dts_analytics; SQL=v2/phase2/analytics-dependencies.sql ;;
 identityextras) DB=dts_keycloak; SQL=v2/phase2/keycloak-extras.sql ;;
 esac
 docker exec -i "$PG" sh -c 'exec psql -X -q -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1' sh "$DB" < "$OPS/$SQL" > "$OUT/$KIND.raw"
 sort "$OUT/$KIND.raw" > "$OUT/$KIND.tsv"
 [[ -s $OUT/$KIND.tsv ]] || { echo "Empty inventory: $KIND" >&2; exit 1; }
 rm "$OUT/$KIND.raw"
done
(cd "$OPS"; sha256sum screen-inventory-tsv.sql admin-inventory-tsv.sql keycloak-inventory-tsv.sql v2/phase2/analytics-dependencies.sql v2/phase2/keycloak-extras.sql) > "$OUT/sql.sha256"
(cd "$OUT"; sha256sum capture.meta screens.tsv admin.tsv keycloak.tsv dependencies.tsv identityextras.tsv sql.sha256 > SHA256SUMS)
printf 'CAPTURED %s: %s\n' "$SIDE" "$OUT"
[[ $# == 4 ]] || printf 'DIAGNOSTIC ONLY: writes were not declared frozen; cannot use as release acceptance.\n'
