#!/usr/bin/env bash
# Build the v3 operator attachment from a clean, committed checkout (not an application package).
set -euo pipefail
umask 022
[[ $# == 1 && $1 == /*.tar.gz && ! -e $1 && ! -e $1.sha256 ]] || { echo 'Usage: package.sh /absolute/NEW.tar.gz' >&2; exit 2; }
OUT=$1
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(git -C "$HERE" rev-parse --show-toplevel)
[[ $(git -C "$ROOT" branch --show-current) == v2.2.3 ]] || { echo 'Package from the v2.2.3 branch' >&2; exit 1; }
[[ -z $(git -C "$ROOT" status --porcelain) ]] || { echo 'Commit changes and clean the worktree before packaging' >&2; exit 1; }
SHA=$(git -C "$ROOT" rev-parse HEAD)
REL=${HERE#"$ROOT"/}
TMP=$(mktemp -d); trap 'rm -rf -- "$TMP"' EXIT
git -C "$ROOT" archive "$SHA" -- "$REL" | tar -xf - -C "$TMP"
mv -- "$TMP/$REL" "$TMP/dts-upgrade-v3"
B=$TMP/dts-upgrade-v3
printf '%s\n' "$SHA" > "$B/SOURCE_COMMIT"
# Ship the exact committed helper used by the offline in-place tests, so the attachment tests do not skip.
mkdir -p "$B/tests/fixtures"
git -C "$ROOT" show "$SHA:bin/lib/dts-runtime-files.sh" > "$B/tests/fixtures/dts-runtime-files.sh"
find "$B" -type d -exec chmod 0755 -- {} +
find "$B" -type f -name '*.sh' -exec chmod 0755 -- {} +
find "$B" -type f ! -name '*.sh' -exec chmod 0644 -- {} +
# dts-upgrade.vars is edited on site, so it stays out of the inner sums; the outer .sha256 covers it as shipped.
(cd "$B" && find . -type f ! -name SHA256SUMS ! -path ./dts-upgrade.vars -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS && chmod 0644 SHA256SUMS && sha256sum --quiet -c SHA256SUMS)
tar -czf "$OUT" -C "$TMP" dts-upgrade-v3
(cd "$(dirname -- "$OUT")" && sha256sum "$(basename -- "$OUT")" > "$(basename -- "$OUT").sha256")
printf 'PASS v3 attachment: %s\nSOURCE_COMMIT=%s\n' "$OUT" "$SHA"
