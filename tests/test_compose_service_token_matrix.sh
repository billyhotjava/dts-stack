#!/usr/bin/env bash
# Full-site pairwise inter-service token matrix contract test.
# Verifies every declared service-to-service token pair is wired on both sides in
# docker-compose-app.yml and docker-compose.legacy.yml, and declared in the receiver's
# Spring configuration.
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

python3 - "${REPO_ROOT}" <<'PY'
import pathlib
import re
import sys

import yaml

repo = pathlib.Path(sys.argv[1])
errors = []

VAR_RE = re.compile(r"^\$\{([A-Z0-9_]+)(?:(?::[-?+]|[-?+]).*)?\}$")


def extract_primary_var(raw):
    if raw is None:
        return None
    text = str(raw).strip()
    m = VAR_RE.match(text)
    return m.group(1) if m else text


def load_env(services, service_name):
    value = (services.get(service_name) or {}).get("environment") or {}
    if isinstance(value, list):
        parsed = {}
        for item in value:
            if "=" in item:
                k, v = item.split("=", 1)
                parsed[k] = v
            else:
                parsed[item] = None
        return parsed
    return value


# (caller_service, caller_env_key, receiver_service, receiver_env_key, receiver_app_yml, expected_app_token_fragment)
TOKEN_PAIRS = [
    ("dts-platform", "DTS_PLATFORM_TO_ADMIN_TOKEN", "dts-admin", "DTS_PLATFORM_TO_ADMIN_TOKEN",
     "source/dts-admin/src/main/resources/config/application.yml", "DTS_PLATFORM_TO_ADMIN_TOKEN"),
    ("dts-analytics", "DTS_ANALYTICS_TO_ADMIN_TOKEN", "dts-admin", "DTS_ANALYTICS_TO_ADMIN_TOKEN",
     "source/dts-admin/src/main/resources/config/application.yml", "DTS_ANALYTICS_TO_ADMIN_TOKEN"),
    ("dts-ingestion", "DTS_INGESTION_TO_ADMIN_TOKEN", "dts-admin", "DTS_INGESTION_TO_ADMIN_TOKEN",
     "source/dts-admin/src/main/resources/config/application.yml", "DTS_INGESTION_TO_ADMIN_TOKEN"),
    ("dts-dataservice", "DTS_DATASERVICE_TO_ADMIN_TOKEN", "dts-admin", "DTS_DATASERVICE_TO_ADMIN_TOKEN",
     "source/dts-admin/src/main/resources/config/application.yml", "DTS_DATASERVICE_TO_ADMIN_TOKEN"),
    ("dts-admin", "DTS_ADMIN_TO_INGESTION_TOKEN", "dts-ingestion", "DTS_ADMIN_TO_INGESTION_TOKEN",
     "source/dts-ingestion/src/main/resources/application.yml", "DTS_ADMIN_TO_INGESTION_TOKEN"),
    ("dts-platform", "DTS_PLATFORM_TO_INGESTION_TOKEN", "dts-ingestion", "DTS_INGESTION_FROM_PLATFORM_TOKEN",
     "source/dts-ingestion/src/main/resources/application.yml", "DTS_PLATFORM_TO_INGESTION_TOKEN"),
    ("dts-airflow-scheduler", "DTS_AIRFLOW_TO_INGESTION_TOKEN", "dts-ingestion", "DTS_AIRFLOW_TO_INGESTION_TOKEN",
     "source/dts-ingestion/src/main/resources/application.yml", "DTS_AIRFLOW_TO_INGESTION_TOKEN"),
    ("dts-dataservice", "DTS_DATASERVICE_TO_PLATFORM_TOKEN", "dts-platform", "DTS_DATASERVICE_TO_PLATFORM_TOKEN",
     "source/dts-platform/src/main/resources/config/application.yml", "DTS_DATASERVICE_TO_PLATFORM_TOKEN"),
    ("dts-platform", "DTS_ANALYTICS_SERVICE_TOKEN", "dts-analytics", "DTS_ANALYTICS_INBOUND_FROM_PLATFORM_TOKEN",
     "source/dts-analytics/src/main/resources/config/application.yml", "DTS_ANALYTICS_INBOUND_FROM_PLATFORM_TOKEN"),
    ("dts-admin", "DTS_ADMIN_TO_PLATFORM", "dts-platform", "DTS_INBOUND_FROM_ADMIN",
     "source/dts-platform/src/main/resources/config/application.yml", "DTS_INBOUND_FROM_ADMIN"),
    ("dts-ingestion", "DTS_INGESTION_TO_PLATFORM", "dts-platform", "DTS_INBOUND_FROM_INGESTION",
     "source/dts-platform/src/main/resources/config/application.yml", "DTS_INBOUND_FROM_INGESTION"),
    ("dts-airflow-scheduler", "DTS_AIRFLOW_TO_PLATFORM_TOKEN", "dts-platform", "DTS_INBOUND_FROM_AIRFLOW",
     "source/dts-platform/src/main/resources/config/application.yml", "DTS_INBOUND_FROM_AIRFLOW"),
]

# Pairs whose caller/receiver use distinct .env names that init.sh explicitly equates.
INIT_SH_EQUATED_VARS = {
    ("DTS_ADMIN_TO_PLATFORM", "DTS_INBOUND_FROM_ADMIN"),
    ("DTS_INGESTION_TO_PLATFORM", "DTS_INBOUND_FROM_INGESTION"),
    ("DTS_AIRFLOW_TO_PLATFORM", "DTS_INBOUND_FROM_AIRFLOW"),
}

init_text = (repo / "init.sh").read_text(encoding="utf-8")

for compose_file in ("docker-compose-app.yml", "docker-compose.legacy.yml"):
    services = (yaml.safe_load((repo / compose_file).read_text(encoding="utf-8")) or {}).get("services") or {}
    for caller, caller_key, receiver, receiver_key, app_yml, expected_fragment in TOKEN_PAIRS:
        caller_raw = load_env(services, caller).get(caller_key)
        receiver_raw = load_env(services, receiver).get(receiver_key)
        if not caller_raw:
            errors.append(f"{compose_file}: {caller} lacks {caller_key}")
            continue
        if not receiver_raw:
            errors.append(f"{compose_file}: {receiver} lacks {receiver_key}")
            continue
        caller_var = extract_primary_var(caller_raw)
        receiver_var = extract_primary_var(receiver_raw)
        if caller_var != receiver_var and (caller_var, receiver_var) not in INIT_SH_EQUATED_VARS:
            errors.append(
                f"{compose_file}: {caller}.{caller_key} ({caller_raw!r}) != {receiver}.{receiver_key} ({receiver_raw!r})"
            )

for _, _, receiver, _, app_yml, expected_fragment in TOKEN_PAIRS:
    yml_path = repo / app_yml
    if not yml_path.is_file():
        errors.append(f"missing receiver config {app_yml}")
        continue
    if expected_fragment not in yml_path.read_text(encoding="utf-8"):
        errors.append(f"{app_yml}: missing expected token reference {expected_fragment} for {receiver}")

for left_var, right_var in INIT_SH_EQUATED_VARS:
    if f'{left_var}="${{{right_var}}}"' not in init_text:
        errors.append(f"init.sh: expected {left_var} to be equated to {right_var}")

if errors:
    raise SystemExit("\n".join(errors))
print(f"PASS: all {len(TOKEN_PAIRS)} inter-service token pairs verified across app/legacy Compose and Spring configs")
PY
