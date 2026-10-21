#!/usr/bin/env bash
# Run every v3 test offline (root required; Docker and Compose are fakes).
set -uo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
FAILED=0
for TEST in "$HERE"/test-*.sh; do
 if OUT=$(bash "$TEST" 2>&1); then printf '%s\n' "$(tail -n 1 <<< "$OUT")"
 else FAILED=1; printf 'FAIL %s\n%s\n' "$(basename -- "$TEST")" "$(tail -n 20 <<< "$OUT")"; fi
done
exit "$FAILED"
