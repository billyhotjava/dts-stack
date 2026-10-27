#!/usr/bin/env bash
# Operator entry points must work without host Python/jq. Real JSON/transaction checks use isolated PG.
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf -- "$T"' EXIT
mkdir "$T/bin"
for TOOL in python python3 jq; do
 cat > "$T/bin/$TOOL" <<'BLOCK'
#!/usr/bin/env bash
printf 'FORBIDDEN host dependency: %s\n' "$0" >&2
exit 99
BLOCK
 chmod +x "$T/bin/$TOOL"
done
export PATH="$T/bin:$PATH"
bash "$HERE/fix-platform-ingestion.sh" bindings --help > "$T/help"
grep -q 'preview.*apply.*rollback' "$T/help"
bash "$HERE/fix-platform-ingestion.sh" recover-classification --help > "$T/recover-help"
if bash "$HERE/fix-platform-ingestion.sh" bindings apply --target /does-not-exist --output "$T/out" > "$T/error" 2>&1; then exit 1; fi
grep -q -- '--yes' "$T/error"
! grep -Rq 'FORBIDDEN host dependency' "$T/help" "$T/recover-help" "$T/error"
# Shipping runtime must not retain the obsolete host-Python repair program.
[[ ! -f $HERE/screen-bindings.py ]]
printf 'PASS v3 shell binding/recovery entries without host Python/jq\n'
