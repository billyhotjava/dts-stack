#!/usr/bin/env bash
set -euo pipefail
DTS_OPS_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
export PYTHONIOENCODING=utf-8
DTS_OPS_PYTHON="${DTS_OPS_PYTHON:-python3}"
command -v "$DTS_OPS_PYTHON" >/dev/null 2>&1 || {
  printf 'Python 3.6+ is required; set DTS_OPS_PYTHON if necessary.\n' >&2
  exit 1
}
"$DTS_OPS_PYTHON" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 6) else 1)'
exec "$DTS_OPS_PYTHON" "$DTS_OPS_DIR/dts_upgrade_ops.py" "$@"
