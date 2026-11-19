#!/usr/bin/env bash
# Optical disc entry point. All runtime changes use the shipped lite upgrader.
set -euo pipefail
disc=$(cd -- "$(dirname -- "$0")" && pwd -P)
stack="$disc/dts-stack"
[[ -f "$stack/bin/dts-upgrade-lite" ]] || { echo "Missing $stack/bin/dts-upgrade-lite" >&2; exit 1; }
export DTS_UPGRADE_DISC=1
exec bash "$stack/bin/dts-upgrade-lite" "$@"
