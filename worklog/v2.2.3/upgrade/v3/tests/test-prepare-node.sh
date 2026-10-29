#!/usr/bin/env bash
set -euo pipefail
HERE=$(cd "$(dirname "$0")/.." && pwd)
[[ -f $HERE/prepare-node.sh ]] || { echo 'FAIL missing node1 collection entry'; exit 1; }
bash -n "$HERE/prepare-node.sh"
bash "$HERE/prepare-node.sh" --help >/dev/null
for ip in '127.0.0.1;id' '-oProxyCommand=id' '999.1.1.1'; do
 if bash "$HERE/prepare-node.sh" "$ip" >/dev/null 2>&1; then echo 'FAIL invalid source IP accepted'; exit 1; fi
done
! grep -Eq 'sshpass|StrictHostKeyChecking=no|SSHPASS' "$HERE/prepare-node.sh"
echo 'PASS prepare-node input validation and native SSH authentication contracts'
