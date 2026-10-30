#!/usr/bin/env bash
# Offline tests: a copy of dts-upgrade.vars with its site-edited DAY and T pinned and B moved under a
# temp root, sourced in a child bash; the site's own DAY/T edits do not affect the result.
set -euo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Run as root'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf -- "$T"' EXIT
fail() { echo "FAIL $CASE: $*" >&2; exit 1; }
run() { set +e; "$@" > "$T/out" 2>&1; RC=$?; set -e; }
layout() {  # $1 case root, $2 date directory that holds the tool
 mkdir -p "$1/data/dtsbackup/$2/dts-upgrade-v3" "$1/data/dts-stack"
 : > "$1/data/dts-stack/.env"; : > "$1/data/dts-stack/docker-compose.legacy.yml"
 F=$1/data/dtsbackup/$2/dts-upgrade-v3/dts-upgrade.vars
 sed -e "s|^DAY=[0-9]*|DAY=$DAY|" -e "s|^T=[^[:space:]]*|T=$1/data/dts-stack|" -e "/^B=/s|=/data/|=$1/data/|" "$HERE/dts-upgrade.vars" > "$F"
}
DAY=20261021
N=0
for CASE in source executed wrong_day no_target readme_sync; do
 W=$T/$CASE; mkdir -p "$W"; B=$W/data/dtsbackup/$DAY
 case $CASE in
 source)
  layout "$W" "$DAY"
  run bash -c 'O=$(set +o); source "$1" || exit 9; [[ $(set +o) == "$O" ]] || exit 8; ! declare -F _dts_vars_check > /dev/null || exit 7
   printf "VAL %s\n" "$B" "$V3" "$PKG" "$IMG" "$PGX" "$E" "$T"' _ "$F"
  [[ $RC == 0 ]] || { cat "$T/out"; fail "rc=$RC (8 = shell options changed, 7 = helper left behind)"; }
  ! grep -q WARN "$T/out" || { cat "$T/out"; fail 'unexpected WARN'; }
  [[ $(grep '^VAL ' "$T/out" | cut -c5- | tr '\n' ' ') == "$B $B/dts-upgrade-v3 $B/pkg $B/images $B/pg-export $B/evidence $W/data/dts-stack " ]] || fail 'variable values'
  for D in "$B" "$B/images" "$B/pg-export" "$B/evidence"; do [[ $(stat -c %a "$D") == 700 ]] || fail "mode of $D"; done ;;
 executed)
  layout "$W" "$DAY"; run bash "$F"
  [[ $RC == 1 ]] && grep -q 'source' "$T/out" || fail 'running it with bash was not refused'
  [[ ! -e $B/evidence ]] || fail 'created directories when executed' ;;
 wrong_day)
  layout "$W" 20990101; run bash -c 'source "$1"' _ "$F"
  grep -q 'WARN.*DAY' "$T/out" || fail 'no DAY warning'
  [[ ! -e $B ]] || fail 'created the date directory named by a mismatched DAY' ;;
 no_target)
  layout "$W" "$DAY"; rm "$W/data/dts-stack/.env"; run bash -c 'source "$1"' _ "$F"
  grep -q 'WARN T=' "$T/out" || fail 'no target warning' ;;
 readme_sync)
  while IFS= read -r L; do grep -qF -- "$L" "$HERE/MANUAL.md" || fail "manual reference lacks: $L"; done \
   < <(grep -E '^[A-Z0-9]+=' "$HERE/dts-upgrade.vars" | grep -vE '^(DAY|T)=' | sed 's/[[:space:]]*#.*//') ;;
 esac
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s vars cases; sourced in a child bash under a temp root; manual reference in sync.\n' "$N"
