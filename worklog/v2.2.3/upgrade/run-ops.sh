#!/usr/bin/env bash
set -euo pipefail
DTS_OPS_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
exec bash "$DTS_OPS_DIR/dts-upgrade-shell.sh" "$@"
