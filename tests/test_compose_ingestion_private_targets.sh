#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

for compose_file in docker-compose-app.yml docker-compose.legacy.yml; do
  python3 - "${REPO_ROOT}/${compose_file}" <<'PY'
import re, sys
from pathlib import Path

path = Path(sys.argv[1])
text = path.read_text(encoding="utf-8")
m = re.search(r'(?ms)^  dts-ingestion:\n(.*?)(?=^  [a-zA-Z0-9_-]+:|\Z)', text)
assert m, f"dts-ingestion service missing in {path.name}"
block = m.group(1)
expected = "DTS_INGESTION_API_PRIVATE_TARGETS: ${DTS_INGESTION_API_PRIVATE_TARGETS:-}"
assert expected in block, f"{path.name} dts-ingestion missing: {expected}"
PY
done

cmp -s \
  "${REPO_ROOT}/tools/yonbip-opm/opm-connection-config-guide.html" \
  "${REPO_ROOT}/worklog/v2.2.4/sprint-110-202611-open-mdm-api/features/F9-用友ERP接入与API引擎重构/assets/opm-connection-config-guide.html"

test -f "${REPO_ROOT}/tools/yonbip-opm/OpmCredential.java"
test -f "${REPO_ROOT}/tools/yonbip-opm/README.md"
echo "dts-ingestion private-targets & YonBIP OPM tools contract OK"
