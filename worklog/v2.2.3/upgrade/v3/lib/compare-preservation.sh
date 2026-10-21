#!/usr/bin/env bash
set -euo pipefail
umask 077
export LC_ALL=C
[[ $# == 3 ]] || { echo 'Usage: lib/compare-preservation.sh BEFORE_DIR AFTER_DIR NEW_REPORT_DIR' >&2; exit 2; }
BEFORE=$1; AFTER=$2; OUT=$3
[[ $BEFORE == /* && $AFTER == /* && $OUT == /* && $OUT != / && $BEFORE != "$AFTER" && -d $BEFORE && -d $AFTER && ! -L $BEFORE && ! -L $AFTER && ! -e $OUT && ! -L $OUT ]] || exit 2
for DIR in "$BEFORE" "$AFTER"; do (cd "$DIR"; sha256sum --status -c SHA256SUMS); done
grep -qx side=before "$BEFORE/capture.meta"
grep -qx side=after "$AFTER/capture.meta"
for DIR in "$BEFORE" "$AFTER"; do grep -qx writes_frozen=yes "$DIR/capture.meta" || { echo 'Only diagnostic captures exist; obtain frozen baselines before acceptance' >&2; exit 2; }; done
cmp -s "$BEFORE/sql.sha256" "$AFTER/sql.sha256" || { echo 'Inventory SQL versions differ; recapture using the same tool bundle' >&2; exit 2; }
install -d -m 700 "$OUT"
RESULT=0
for KIND in screens admin keycloak dependencies identityextras; do
 if diff -u "$BEFORE/$KIND.tsv" "$AFTER/$KIND.tsv" > "$OUT/$KIND.diff"; then printf '%s\tMATCH\n' "$KIND"; else CODE=$?; [[ $CODE == 1 ]] || exit "$CODE"; RESULT=1; printf '%s\tDIFFERENT\n' "$KIND"; fi
done
printf '%s\n' "$RESULT" > "$OUT/exit-code"
[[ $RESULT == 0 ]] || { echo 'STOP: preservation differences need review; do not enable jobs' >&2; exit 1; }
printf 'PASS inventory fingerprints match; browser, resources and permissions still need acceptance.\n'
