#!/usr/bin/env bash
# S10DC-123: model publication pushes the semantic model to dts-analytics before the
# governed BI dataset is projected. dts-platform refuses to call out without
# DTS_ANALYTICS_SERVICE_TOKEN (ANALYTICS_SEMANTIC_PUBLISH_NOT_CONFIGURED, a permanent
# failure), and dts-analytics rejects the call unless it shares the same inbound token.
# Every Compose flavour must wire both sides from the same secret.
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

python3 - "${REPO_ROOT}" <<'PY'
import pathlib
import sys

import yaml

repo = pathlib.Path(sys.argv[1])
errors = []

for compose_file in ("docker-compose-app.yml", "docker-compose.dev.yml", "docker-compose.legacy.yml"):
    services = (yaml.safe_load((repo / compose_file).read_text(encoding="utf-8")) or {}).get("services") or {}

    def env(service):
        value = (services.get(service) or {}).get("environment") or {}
        if isinstance(value, list):
            value = dict(item.split("=", 1) if "=" in item else (item, None) for item in value)
        return value

    outbound = env("dts-platform").get("DTS_ANALYTICS_SERVICE_TOKEN")
    inbound = env("dts-analytics").get("DTS_ANALYTICS_INBOUND_FROM_PLATFORM_TOKEN")
    if not outbound:
        errors.append(f"{compose_file}: dts-platform lacks DTS_ANALYTICS_SERVICE_TOKEN")
    if not inbound:
        errors.append(f"{compose_file}: dts-analytics lacks DTS_ANALYTICS_INBOUND_FROM_PLATFORM_TOKEN")
    if outbound and inbound and str(outbound) != str(inbound):
        errors.append(
            f"{compose_file}: platform outbound token {outbound!r} differs from analytics inbound token {inbound!r}"
        )

if errors:
    raise SystemExit("\n".join(errors))
print("PASS: analytics semantic publish token is wired on both sides in every Compose file")
PY
