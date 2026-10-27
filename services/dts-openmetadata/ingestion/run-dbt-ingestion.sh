#!/bin/sh
set -eu

ARTIFACT_DIR="${DBT_ARTIFACT_DIR:-/opt/dbt/target}"
MANIFEST="${DBT_MANIFEST_PATH:-${ARTIFACT_DIR}/manifest.json}"
RUN_RESULTS="${DBT_RUN_RESULTS_PATH:-${ARTIFACT_DIR}/run_results.json}"
CATALOG="${DBT_CATALOG_PATH:-${ARTIFACT_DIR}/catalog.json}"
CONFIG_SRC="/opt/openmetadata/ingestion/dbt.yml"
export CONFIG_SRC
FORBIDDEN_DATABASES="${OPENMETADATA_FORBIDDEN_DATABASES:-dts_platform,dts-platform,dts_admin,dts-admin,dts_common,dts-common,dts_analytics,dts-analytics,dts_keycloak,dts-keycloak,openmetadata_db,openmetadata,airflow,dts_ranger,dts-ranger}"
ALLOW_NO_AUTH="${OPENMETADATA_ALLOW_NO_AUTH:-false}"
export ALLOW_NO_AUTH FORBIDDEN_DATABASES MANIFEST RUN_RESULTS CATALOG

# Missing artifacts are optional; inaccessible artifacts are a failed ingestion.
python3 - "${MANIFEST}" "${RUN_RESULTS}" "${CATALOG}" <<'PY_ARTIFACT_ACCESS'
import sys
from pathlib import Path

for name in sys.argv[1:]:
    try:
        with Path(name).open("rb"):
            pass
    except FileNotFoundError:
        continue
    except OSError:
        print("[openmetadata-ingestion] status=failed reason=dbt_artifact_access_failed", file=sys.stderr)
        raise SystemExit(1)
PY_ARTIFACT_ACCESS

if [ ! -f "${MANIFEST}" ] || [ ! -f "${RUN_RESULTS}" ]; then
  echo "[openmetadata-ingestion] status=skipped reason=dbt_artifacts_not_found" >&2
  exit 0
fi

if [ ! -f "${CATALOG}" ]; then
  echo "[openmetadata-ingestion] catalog.json not found; continuing with available artifacts." >&2
fi

python3 - <<'PY'
import json
import os
import re
import sys
from pathlib import Path

# Preserve the producer's run identity; test failures are valid evidence.
try:
    manifest = json.loads(Path(os.environ["MANIFEST"]).read_text(encoding="utf-8"))
    run_results = json.loads(Path(os.environ["RUN_RESULTS"]).read_text(encoding="utf-8"))
except (OSError, json.JSONDecodeError):
    print("[openmetadata-ingestion] status=failed reason=dbt_artifact_invalid", file=sys.stderr)
    sys.exit(2)
if not isinstance(manifest, dict) or not isinstance(run_results, dict):
    print("[openmetadata-ingestion] status=failed reason=dbt_artifact_invalid", file=sys.stderr)
    sys.exit(2)
manifest_metadata = manifest.get("metadata")
results_metadata = run_results.get("metadata")
manifest_invocation = manifest_metadata.get("invocation_id") if isinstance(manifest_metadata, dict) else None
results_invocation = results_metadata.get("invocation_id") if isinstance(results_metadata, dict) else None
if not manifest_invocation or manifest_invocation != results_invocation:
    print("[openmetadata-ingestion] status=failed reason=dbt_invocation_mismatch", file=sys.stderr)
    sys.exit(2)
if not isinstance(run_results.get("results"), list):
    print("[openmetadata-ingestion] status=failed reason=dbt_run_results_invalid", file=sys.stderr)
    sys.exit(2)

forbidden = {
    item.strip().lower()
    for item in os.environ.get("FORBIDDEN_DATABASES", "").split(",")
    if item.strip()
}
field_names = {"database", "relation_name", "fqn", "fullyqualifiedname", "table_fqn"}
artifacts = [
    Path(os.environ.get("MANIFEST", "/opt/dbt/target/manifest.json")),
    Path(os.environ.get("CATALOG", "/opt/dbt/target/catalog.json")),
]
matches = []


def normalized_segments(value):
    text = str(value).strip().lower()
    text = re.sub(r'["`\[\]\s]', "", text)
    return [segment for segment in text.split(".") if segment]


def references_forbidden_database(field_name, value):
    segments = normalized_segments(value)
    if not segments:
        return False
    if field_name == "database":
        return segments[0] in forbidden
    if field_name == "relation_name":
        return segments[0] in forbidden
    return (len(segments) > 1 and segments[1] in forbidden) or segments[0] in forbidden


def walk(value, path):
    if len(matches) >= 5:
        return
    if isinstance(value, dict):
        for key, child in value.items():
            child_path = f"{path}.{key}" if path else str(key)
            lowered_key = str(key).lower()
            if lowered_key in field_names and isinstance(child, (str, int, float)):
                if references_forbidden_database(lowered_key, child):
                    matches.append(f"{child_path}={child}")
                    continue
            walk(child, child_path)
    elif isinstance(value, list):
        for index, child in enumerate(value):
            walk(child, f"{path}[{index}]")


for artifact in artifacts:
    if not artifact.is_file():
        continue
    try:
        walk(json.loads(artifact.read_text(encoding="utf-8")), artifact.name)
    except json.JSONDecodeError as exc:
        print(f"[openmetadata-ingestion] invalid dbt artifact {artifact}: {exc}", file=sys.stderr)
        sys.exit(2)

if matches:
    print("[openmetadata-ingestion] dbt artifacts reference forbidden platform business/internal databases.", file=sys.stderr)
    for match in matches:
        print(f"[openmetadata-ingestion] forbidden_reference={match}", file=sys.stderr)
    sys.exit(2)
PY

if [ -z "${OPENMETADATA_AUTH_TOKEN:-}" ] && [ "${ALLOW_NO_AUTH}" != "true" ]; then
  echo "[openmetadata-ingestion] OPENMETADATA_AUTH_TOKEN empty; failing ingestion (set DTS_OPENMETADATA_ALLOW_NO_AUTH=true only for explicit no-auth deployments)." >&2
  exit 2
fi

if [ -z "${OPENMETADATA_AUTH_TOKEN:-}" ]; then
  echo "[openmetadata-ingestion] auth_mode=no-auth" >&2
else
  echo "[openmetadata-ingestion] auth_mode=token" >&2
fi

umask 077
CONFIG_TMP="$(mktemp "${TMPDIR:-/tmp}/openmetadata-dbt.XXXXXX")"
export CONFIG_TMP
trap 'rm -f "$CONFIG_TMP"' 0

python3 - <<'PY'
import json
import os
from pathlib import Path

src = Path(os.environ.get("CONFIG_SRC", "/opt/openmetadata/ingestion/dbt.yml"))
out = Path(os.environ.get("CONFIG_TMP", "/tmp/openmetadata-dbt.yml"))

# JSON scalars are valid YAML and preserve spaces, quotes and optional nulls.
os.environ["DBT_MANIFEST_PATH_JSON"] = json.dumps(os.environ["MANIFEST"])
os.environ["DBT_RUN_RESULTS_PATH_JSON"] = json.dumps(os.environ["RUN_RESULTS"])
catalog = os.environ["CATALOG"]
os.environ["DBT_CATALOG_PATH_JSON"] = json.dumps(catalog) if Path(catalog).is_file() else "null"
text = src.read_text(encoding="utf-8")
text = os.path.expandvars(text)

token = os.environ.get("OPENMETADATA_AUTH_TOKEN", "")
if not token and os.environ.get("ALLOW_NO_AUTH", "false").lower() == "true":
    lines = text.splitlines()
    cleaned = []
    for line in lines:
        stripped = line.strip()
        if stripped.startswith("jwtToken:"):
            indent = line[: len(line) - len(line.lstrip())]
            cleaned.append(f'{indent}jwtToken: ""')
            continue
        cleaned.append(line)
    text = "\n".join(cleaned) + "\n"

out.write_text(text, encoding="utf-8")
print(f"[openmetadata-ingestion] Using config: {out}")
PY

metadata ingest -c "${CONFIG_TMP}"
echo "[openmetadata-ingestion] status=completed"
