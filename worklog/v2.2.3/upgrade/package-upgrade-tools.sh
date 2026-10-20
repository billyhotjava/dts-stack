#!/usr/bin/env bash
# Build a source-pinned operator attachment, not an application image/package.
set -euo pipefail
umask 077
[[ $# == 1 && $1 == /* && ! -e $1 && ! -e $1.sha256 ]] || { echo 'Usage: package-upgrade-tools.sh /absolute/NEW.tar.gz' >&2; exit 1; }
OUT=$1
ROOT="$(git -C "$(dirname -- "${BASH_SOURCE[0]}")" rev-parse --show-toplevel)"
[[ $ROOT == /opt/prod/s10/v2.2.3 ]] || { echo 'Use canonical development/build directory' >&2; exit 1; }
[[ $(git -C "$ROOT" branch --show-current) == v2.2.3 ]] || exit 1
[[ -z $(git -C "$ROOT" status --porcelain) ]] || { echo 'Commit changes and clean worktree before packaging' >&2; exit 1; }
SHA="$(git -C "$ROOT" rev-parse HEAD)"
TMP="$(mktemp -d)"; trap 'rm -rf -- "$TMP"' EXIT
FILES=(run-ops.sh dts-upgrade-shell.sh screen-inventory-tsv.sql preflight.sql
 PRESERVATION-ACCEPTANCE.md admin-inventory-tsv.sql keycloak-inventory-tsv.sql
 README.md ON-SITE-RUNBOOK.md PG-COPY-REHEARSAL-20261020.md CHECKLIST.md ACCEPTANCE.md OLD-ENVIRONMENT-20261019.md
 TEST-REPORT.md test_upgrade_shell.sh site-secrets.sh test_site_secrets.sh
 archive-06patch-sample.sql package-upgrade-tools.sh)
while IFS= read -r file; do FILES+=("${file#worklog/v2.2.3/upgrade/}"); done < <(git -C "$ROOT" ls-tree -r --name-only "$SHA" -- worklog/v2.2.3/upgrade/v2)
PATHS=()
for file in "${FILES[@]}"; do PATHS+=("worklog/v2.2.3/upgrade/$file"); done
git -C "$ROOT" archive "$SHA" -- "${PATHS[@]}" | tar -xf - -C "$TMP"
BASE="$TMP/worklog/v2.2.3/upgrade"
printf '%s\n' "$SHA" > "$BASE/SOURCE_COMMIT"
(cd "$BASE"; sha256sum "${FILES[@]}" SOURCE_COMMIT > SHA256SUMS; sha256sum --status -c SHA256SUMS)
tar -czf "$OUT" -C "$TMP/worklog/v2.2.3" upgrade
(cd "$(dirname -- "$OUT")"; sha256sum "$(basename -- "$OUT")" > "$(basename -- "$OUT").sha256")
printf 'PASS tool attachment: %s\nSOURCE_COMMIT=%s\n' "$OUT" "$SHA"
