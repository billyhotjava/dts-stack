#!/usr/bin/env bash
# ==============================================================================
# DTS Stateless HA & Traefik Load-Balancing Compliance Checker
# ==============================================================================
# Scope: GAP-26 (2.3.3.3-6 / PG-079) & GAP-27 (2.3.3.3-7 / PG-080)
#
# Usage:
#   ./bin/dts-ha-check.sh [--config-only] [--min-replicas 2] [--env-file .env]
#   ./bin/dts-ha-check.sh --live [--traefik-url http://127.0.0.1:8080] [--min-replicas 2]
#
# Modes:
#   --config-only (default)
#       Validates merged `docker compose -f docker-compose-app.yml -f docker-compose.ha.yml config`
#       (using official `imgversion.conf` + safe sample placeholders when `.env` is absent),
#       checks scale safety (no container_name/host-port collision, replicas >= min), and
#       verifies Traefik load-balancer active health checks on every HA stateless service.
#
#   --live
#       Queries Docker container state and the running Traefik API (`/api/http/services`)
#       to verify multi-instance healthy upstreams and automatic failover readiness.
# ==============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

MODE="config-only"
COMPOSE_FILE="${REPO_ROOT}/docker-compose-app.yml"
HA_FILE="${REPO_ROOT}/docker-compose.ha.yml"
IMGVERSION_FILE="${REPO_ROOT}/imgversion.conf"
ENV_FILE=""
MIN_REPLICAS="${DTS_HA_REPLICAS:-2}"
TRAEFIK_URL=""

usage() {
  cat <<'EOF'
Usage: dts-ha-check.sh [OPTIONS]

Options:
  --config-only           Validate merged Compose HA overlay only (default)
  --live                  Verify live container replicas & Traefik API upstreams
  --compose-file <path>   Base Compose file (default: docker-compose-app.yml)
  --ha-file <path>        HA overlay Compose file (default: docker-compose.ha.yml)
  --env-file <path>       Explicit .env file (default: ./.env if present)
  --min-replicas <N>      Minimum required replicas per stateless service (default: 2)
  --traefik-url <url>     Traefik API base URL for --live (default: http://127.0.0.1:${TRAEFIK_DASHBOARD_PORT:-8080})
  -h, --help              Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --config-only)
      MODE="config-only"
      shift
      ;;
    --live)
      MODE="live"
      shift
      ;;
    --compose-file)
      COMPOSE_FILE="$2"
      shift 2
      ;;
    --ha-file)
      HA_FILE="$2"
      shift 2
      ;;
    --env-file)
      ENV_FILE="$2"
      shift 2
      ;;
    --min-replicas)
      MIN_REPLICAS="$2"
      shift 2
      ;;
    --traefik-url)
      TRAEFIK_URL="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "[ERROR] Unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if ! [[ "${MIN_REPLICAS}" =~ ^[0-9]+$ ]] || [[ "${MIN_REPLICAS}" -lt 2 ]]; then
  echo "[ERROR] --min-replicas must be an integer >= 2 (got: ${MIN_REPLICAS})" >&2
  exit 2
fi

require_cmd() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "[ERROR] Required command not found: $1" >&2
    exit 1
  fi
}

require_cmd docker
require_cmd python3

if [[ ! -f "${COMPOSE_FILE}" ]]; then
  echo "[ERROR] Base compose file not found: ${COMPOSE_FILE}" >&2
  exit 1
fi
if [[ ! -f "${HA_FILE}" ]]; then
  echo "[ERROR] HA overlay compose file not found: ${HA_FILE}" >&2
  exit 1
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

build_effective_env_file() {
  local out_file="${TMP_DIR}/effective.env"
  local source_env=""

  if [[ -n "${ENV_FILE}" ]]; then
    if [[ ! -f "${ENV_FILE}" ]]; then
      echo "[ERROR] Specified env file not found: ${ENV_FILE}" >&2
      exit 1
    fi
    source_env="${ENV_FILE}"
  elif [[ -f "${REPO_ROOT}/.env" ]]; then
    source_env="${REPO_ROOT}/.env"
  fi

  python3 - "${IMGVERSION_FILE}" "${source_env}" "${out_file}" "${REPO_ROOT}" "${MIN_REPLICAS}" <<'PY'
import os
import re
import sys

imgversion_path, source_env_path, out_path, repo_root, min_replicas = sys.argv[1:6]

def parse_kv(path):
    data = {}
    if not path or not os.path.isfile(path):
        return data
    with open(path, "r", encoding="utf-8") as fh:
        for raw in fh:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            if line.startswith("export "):
                line = line[len("export "):].strip()
            if "=" not in line:
                continue
            key, val = line.split("=", 1)
            key = key.strip()
            val = val.strip()
            if len(val) >= 2 and ((val[0] == '"' and val[-1] == '"') or (val[0] == "'" and val[-1] == "'")):
                val = val[1:-1]
            if re.match(r"^[A-Za-z_][A-Za-z0-9_]*$", key):
                data[key] = val
    return data

# Safe sample defaults used ONLY when .env does not provide them during --config-only validation.
sample_defaults = {
    "DTS_HA_REPLICAS": str(min_replicas),
    "STACK_ROOT": repo_root,
    "TZ": "Asia/Shanghai",
    "TLS_PORT": "443",
    "TRAEFIK_DASHBOARD": "true",
    "TRAEFIK_DASHBOARD_PORT": "8080",
    "TRAEFIK_ENABLE_PING": "true",
    "TRAEFIK_METRICS_PORT": "8082",
    "HOST_API": "api.dts.local",
    "HOST_PLATFORM_UI": "platform.dts.local",
    "HOST_ADMIN_UI": "admin.dts.local",
    "HOST_SSO": "sso.dts.local",
    "HOST_FLOW": "flow.dts.local",
    "HOST_META": "meta.dts.local",
    "OIDC_ISSUER_URI": "https://sso.dts.local/realms/S10",
    "PG_HOST": "dts-pg",
    "PG_PORT": "5432",
    "PG_SUPER_USER": "postgres",
    "PG_SUPER_PASSWORD": "sample-config-only-placeholder",
    "PG_DB_DTADMIN": "dts_admin",
    "PG_USER_DTADMIN": "dts_admin",
    "PG_PWD_DTADMIN": "sample-config-only-placeholder",
    "PG_DB_DTCOMMON": "dts_common",
    "PG_USER_DTCOMMON": "dts_common",
    "PG_PWD_DTCOMMON": "sample-config-only-placeholder",
    "PG_DB_DTPS": "dts_platform",
    "PG_USER_DTPS": "dts_platform",
    "PG_PWD_DTPS": "sample-config-only-placeholder",
    "PG_DB_DATASERVICE": "dts_dataservice",
    "PG_USER_DATASERVICE": "dts_dataservice",
    "PG_PWD_DATASERVICE": "sample-config-only-placeholder",
    "PG_DB_MDM": "dts_mdm",
    "PG_USER_MDM": "dts_mdm",
    "PG_PWD_MDM": "sample-config-only-placeholder",
    "PG_DB_ANALYTICS": "dts_analytics",
    "PG_USER_ANALYTICS": "dts_analytics",
    "PG_PWD_ANALYTICS": "sample-config-only-placeholder",
    "PG_DB_AIRFLOW": "airflow",
    "PG_USER_AIRFLOW": "airflow",
    "PG_PWD_AIRFLOW": "sample-config-only-placeholder",
    "PG_DB_KEYCLOAK": "dts_keycloak",
    "PG_USER_KEYCLOAK": "dts_keycloak",
    "PG_PWD_KEYCLOAK": "sample-config-only-placeholder",
    "PG_DB_OPENMETADATA": "openmetadata",
    "PG_USER_OPENMETADATA": "openmetadata",
    "PG_PWD_OPENMETADATA": "sample-config-only-placeholder",
    "PG_DB_RANGER": "dts_ranger",
    "PG_USER_RANGER": "dts_ranger",
    "PG_PWD_RANGER": "sample-config-only-placeholder",
    "PG_PWD_BIADMIN": "sample-config-only-placeholder",
    "DTS_INGESTION_TO_ADMIN_TOKEN": "sample-config-only-token",
    "DTS_DATASERVICE_TO_ADMIN_TOKEN": "sample-config-only-token",
    "AIRFLOW_ADMIN_USERNAME": "airflow",
    "AIRFLOW_ADMIN_PASSWORD": "sample-config-only-placeholder",
    "AIRFLOW_ADMIN_FIRSTNAME": "DTS",
    "AIRFLOW_ADMIN_LASTNAME": "Admin",
    "AIRFLOW_ADMIN_EMAIL": "airflow@dts.local",
    "AIRFLOW_FERNET_KEY": "sample-config-only-fernet-key",
    "DBT_PROFILES_DIR": f"{repo_root}/services/dts-dbt/profiles",
    "DBT_PROJECT_DIR": f"{repo_root}/services/dts-dbt",
    "DTS_PLATFORM_OPENMETADATA_AUTH_TOKEN": "sample-config-only-token",
    "DTS_PLATFORM_OPENMETADATA_BASE_URL": "http://dts-openmetadata:8585",
    "OPENMETADATA_INGEST_CONFIG_DIR": f"{repo_root}/services/dts-openmetadata/ingestion",
    "OPENMETADATA_JWT_SECRET": "sample-config-only-jwt-secret",
    "KC_ADMIN": "admin",
    "KC_ADMIN_PWD": "sample-config-only-placeholder",
    "KC_HOSTNAME": "sso.dts.local",
    "KC_HOSTNAME_ADMIN_URL": "https://sso.dts.local",
    "KC_HOSTNAME_PORT": "443",
    "KC_HOSTNAME_STRICT": "false",
    "KC_HOSTNAME_STRICT_HTTPS": "true",
    "KC_HOSTNAME_URL": "https://sso.dts.local",
    "KC_HTTP_ENABLED": "true",
}

merged = {}
merged.update(sample_defaults)
merged.update(parse_kv(imgversion_path))
merged.update(parse_kv(source_env_path))

# Preserve explicit caller environment overrides for known keys and DTS_HA_REPLICAS.
for key in list(merged.keys()):
    if key in os.environ and os.environ[key] != "":
        merged[key] = os.environ[key]
merged["DTS_HA_REPLICAS"] = str(min_replicas)

with open(out_path, "w", encoding="utf-8") as fh:
    for key in sorted(merged.keys()):
        val = merged[key].replace("\n", "")
        fh.write(f"{key}={val}\n")
PY

  echo "${out_file}"
}

run_config_only_check() {
  local eff_env
  eff_env="$(build_effective_env_file)"
  local rendered_json="${TMP_DIR}/compose-merged.json"
  local stderr_log="${TMP_DIR}/compose-stderr.log"

  echo "=============================================================================="
  echo "DTS HA Compose Configuration Compliance Check (--config-only)"
  echo "  Base Compose : ${COMPOSE_FILE}"
  echo "  HA Overlay   : ${HA_FILE}"
  echo "  Min Replicas : ${MIN_REPLICAS}"
  echo "=============================================================================="

  if docker compose version >/dev/null 2>&1; then
    if ! docker compose \
        --project-directory "${REPO_ROOT}" \
        --env-file "${eff_env}" \
        -f "${COMPOSE_FILE}" \
        -f "${HA_FILE}" \
        config --format json >"${rendered_json}" 2>"${stderr_log}"; then
      echo "[FAIL] docker compose config validation failed:" >&2
      cat "${stderr_log}" >&2
      exit 1
    fi
  else
    local rendered_yaml="${TMP_DIR}/compose-merged.yml"
    if command -v docker-compose >/dev/null 2>&1 && docker-compose \
        --project-directory "${REPO_ROOT}" \
        --env-file "${eff_env}" \
        -f "${COMPOSE_FILE}" \
        -f "${HA_FILE}" \
        config >"${rendered_yaml}" 2>"${stderr_log}"; then
      python3 - "${rendered_yaml}" "${rendered_json}" <<'PY'
import json, sys, yaml
with open(sys.argv[1], "r", encoding="utf-8") as fh:
    data = yaml.safe_load(fh)
with open(sys.argv[2], "w", encoding="utf-8") as fh:
    json.dump(data, fh)
PY
    else
      # Fallback for legacy Docker 18.09 / docker-compose v1 hosts validating Compose Spec files
      python3 - "${COMPOSE_FILE}" "${HA_FILE}" "${eff_env}" "${rendered_json}" <<'PY'
import json, os, re, sys, yaml

base_file, ha_file, env_file, out_file = sys.argv[1:5]
env_map = {}
with open(env_file, "r", encoding="utf-8") as fh:
    for raw in fh:
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        env_map[k.strip()] = v.strip()

var_re = re.compile(r"\$\{([A-Za-z_][A-Za-z0-9_]*)(?:(:?[-?])([^}]*))?\}")

def interpolate(text):
    def repl(m):
        name, op, default = m.group(1), m.group(2), m.group(3)
        val = env_map.get(name)
        if op == ":-":
            return val if val else (default or "")
        if op == "-":
            return val if val is not None else (default or "")
        if op in (":?", "?"):
            if (op == ":?" and not val) or (op == "?" and val is None):
                raise ValueError(f"Missing required variable {name}: {default or ''}")
            return val
        return val if val is not None else ""
    prev = None
    cur = text
    for _ in range(5):
        if cur == prev:
            break
        prev = cur
        cur = var_re.sub(repl, cur)
    return cur

def resolve_obj(obj):
    if isinstance(obj, str):
        return interpolate(obj)
    if isinstance(obj, list):
        return [resolve_obj(item) for item in obj]
    if isinstance(obj, dict):
        return {k: resolve_obj(v) for k, v in obj.items()}
    return obj

def normalize_labels_dict(raw):
    if isinstance(raw, dict):
        return {str(k): str(v) for k, v in raw.items()}
    res = {}
    if isinstance(raw, list):
        for item in raw:
            if isinstance(item, str) and "=" in item:
                k, v = item.split("=", 1)
                res[k.strip()] = v.strip()
    return res

def merge_service(base_svc, ov_svc):
    merged = dict(base_svc or {})
    for k, v in (ov_svc or {}).items():
        if k == "labels":
            lbl = normalize_labels_dict(merged.get("labels"))
            lbl.update(normalize_labels_dict(v))
            merged["labels"] = lbl
        elif k == "deploy" and isinstance(v, dict):
            dep = dict(merged.get("deploy") or {})
            dep.update(v)
            merged["deploy"] = dep
        elif k == "container_name" and v is None:
            merged.pop("container_name", None)
        else:
            merged[k] = v
    return merged

class ComposeLoader(yaml.SafeLoader):
    pass

def _construct_reset(loader, node):
    if isinstance(node, yaml.SequenceNode):
        return loader.construct_sequence(node)
    if isinstance(node, yaml.MappingNode):
        return loader.construct_mapping(node)
    val = loader.construct_scalar(node)
    return None if val in ("", "null", "~") else val

ComposeLoader.add_constructor("!reset", _construct_reset)

with open(base_file, "r", encoding="utf-8") as fh:
    base_cfg = resolve_obj(yaml.load(fh, Loader=ComposeLoader) or {})
with open(ha_file, "r", encoding="utf-8") as fh:
    ha_cfg = resolve_obj(yaml.load(fh, Loader=ComposeLoader) or {})

services = dict(base_cfg.get("services") or {})
for name, ov in (ha_cfg.get("services") or {}).items():
    services[name] = merge_service(services.get(name), ov)
base_cfg["services"] = services

with open(out_file, "w", encoding="utf-8") as fh:
    json.dump(base_cfg, fh)
PY
    fi
  fi

  python3 - "${rendered_json}" "${IMGVERSION_FILE}" "${MIN_REPLICAS}" <<'PY'
import json
import os
import sys

rendered_path, imgversion_path, min_replicas_raw = sys.argv[1:4]
min_replicas = int(min_replicas_raw)

with open(rendered_path, "r", encoding="utf-8") as fh:
    cfg = json.load(fh)

img_conf = {}
if os.path.isfile(imgversion_path):
    with open(imgversion_path, "r", encoding="utf-8") as fh:
        for raw in fh:
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            img_conf[k.strip()] = v.strip()

expected = [
    ("dts-dataservice",     "dts-dataservice",   "IMAGE_DTS_DATASERVICE",     "/management/health"),
    ("dts-analytics",       "dts-analytics-api", "IMAGE_DTS_ANALYTICS",       "/api/health"),
    ("dts-platform-webapp", "dts-platform-ui",   "IMAGE_DTS_PLATFORM_WEBAPP", "/index.html"),
    ("dts-admin-webapp",    "dts-admin-ui",      "IMAGE_DTS_ADMIN_WEBAPP",    "/index.html"),
]

services = cfg.get("services", {})

def normalize_labels(raw_labels):
    if isinstance(raw_labels, dict):
        return {str(k): str(v) for k, v in raw_labels.items()}
    result = {}
    if isinstance(raw_labels, list):
        for item in raw_labels:
            if isinstance(item, str) and "=" in item:
                k, v = item.split("=", 1)
                result[k.strip()] = v.strip()
    return result

failures = []
rows = []

for svc_name, traefik_svc, img_var, expected_hc_path in expected:
    svc = services.get(svc_name)
    if not svc:
        failures.append(f"{svc_name}: missing from merged compose services")
        rows.append((svc_name, traefik_svc, "MISSING", "-", "-", "FAIL"))
        continue

    issues = []
    deploy = svc.get("deploy") or {}
    replicas = deploy.get("replicas")
    try:
        replicas_int = int(replicas) if replicas is not None else 0
    except (ValueError, TypeError):
        replicas_int = 0
    if replicas_int < min_replicas:
        issues.append(f"deploy.replicas={replicas!r} (< {min_replicas})")

    container_name = svc.get("container_name")
    if container_name:
        issues.append(f"fixed container_name={container_name!r} prevents scaling")

    published_ports = [p for p in (svc.get("ports") or []) if isinstance(p, dict) and p.get("published")]
    if published_ports:
        issues.append(f"fixed host ports published ({published_ports}) prevents scaling")

    labels = normalize_labels(svc.get("labels"))
    if labels.get("traefik.enable", "").lower() != "true":
        issues.append("traefik.enable != true")

    prefix = f"traefik.http.services.{traefik_svc}.loadbalancer"
    server_port = labels.get(f"{prefix}.server.port", "")
    hc_path = labels.get(f"{prefix}.healthcheck.path", "")
    hc_interval = labels.get(f"{prefix}.healthcheck.interval", "")
    hc_timeout = labels.get(f"{prefix}.healthcheck.timeout", "")
    pass_host = labels.get(f"{prefix}.passhostheader", "").lower()

    if not server_port:
        issues.append(f"missing {prefix}.server.port")
    if not hc_path:
        issues.append(f"missing {prefix}.healthcheck.path")
    elif hc_path != expected_hc_path:
        issues.append(f"healthcheck.path={hc_path!r} (expected {expected_hc_path!r})")
    if not hc_interval:
        issues.append(f"missing {prefix}.healthcheck.interval")
    if not hc_timeout:
        issues.append(f"missing {prefix}.healthcheck.timeout")
    if pass_host != "true":
        issues.append(f"{prefix}.passhostheader={pass_host!r} (expected 'true')")

    image = svc.get("image", "")
    official_image = img_conf.get(img_var)
    if not image:
        issues.append("missing image")
    elif official_image and image != official_image:
        issues.append(f"image={image!r} differs from imgversion.conf {img_var}={official_image!r}")

    status = "PASS" if not issues else "FAIL"
    rows.append((svc_name, traefik_svc, str(replicas_int), hc_path or "-", image or "-", status))
    for issue in issues:
        failures.append(f"{svc_name}: {issue}")

# R3-08 decision A: dts-platform schedulers have no cross-instance lock, so it must stay single-instance.
platform_replicas = ((services.get("dts-platform") or {}).get("deploy") or {}).get("replicas")
if platform_replicas is not None and str(platform_replicas) != "1":
    failures.append(f"dts-platform: deploy.replicas={platform_replicas!r} (must stay single-instance, R3-08)")

header = f"{'SERVICE':<22} {'TRAEFIK_SVC':<20} {'REPLICAS':<10} {'HEALTHCHECK_PATH':<22} {'IMAGE':<28} {'STATUS'}"
print(header)
print("-" * len(header))
for svc_name, traefik_svc, rep, hc, img, st in rows:
    print(f"{svc_name:<22} {traefik_svc:<20} {rep:<10} {hc:<22} {img:<28} {st}")
print("-" * len(header))

if failures:
    print(f"\n[FAIL] HA config compliance check failed with {len(failures)} issue(s):", file=sys.stderr)
    for item in failures:
        print(f"  - {item}", file=sys.stderr)
    sys.exit(1)

print(f"\n[PASS] All {len(expected)} stateless HA services passed Compose scale & Traefik LB healthcheck checks (replicas >= {min_replicas}).")
PY
}

run_live_check() {
  require_cmd curl

  local traefik_port="${TRAEFIK_DASHBOARD_PORT:-8080}"
  if [[ -z "${TRAEFIK_URL}" ]]; then
    if [[ -f "${REPO_ROOT}/.env" ]]; then
      local env_port
      env_port="$(grep -E '^[[:space:]]*TRAEFIK_DASHBOARD_PORT=' "${REPO_ROOT}/.env" | tail -n 1 | cut -d= -f2- | tr -d "\"' " || true)"
      if [[ -n "${env_port}" ]]; then
        traefik_port="${env_port}"
      fi
    fi
    TRAEFIK_URL="http://127.0.0.1:${traefik_port}"
  fi
  TRAEFIK_URL="${TRAEFIK_URL%/}"

  echo "=============================================================================="
  echo "DTS HA Live Cluster & Traefik Upstream Compliance Check (--live)"
  echo "  Traefik API  : ${TRAEFIK_URL}"
  echo "  Min Replicas : ${MIN_REPLICAS}"
  echo "=============================================================================="

  local traefik_services_json="${TMP_DIR}/traefik-services.json"
  if ! curl -fsS --connect-timeout 3 --max-time 10 "${TRAEFIK_URL}/api/http/services" >"${traefik_services_json}"; then
    echo "[FAIL] Unable to query Traefik API at ${TRAEFIK_URL}/api/http/services" >&2
    echo "       Ensure dts-proxy is running with TRAEFIK_DASHBOARD=true or pass --traefik-url <url>." >&2
    exit 1
  fi

  local docker_ps_json="${TMP_DIR}/docker-ps.jsonl"
  docker ps --format '{{json .}}' >"${docker_ps_json}"

  python3 - "${traefik_services_json}" "${docker_ps_json}" "${MIN_REPLICAS}" <<'PY'
import json
import subprocess
import sys

traefik_path, docker_ps_path, min_replicas_raw = sys.argv[1:4]
min_replicas = int(min_replicas_raw)

with open(traefik_path, "r", encoding="utf-8") as fh:
    traefik_services = json.load(fh)

by_name = {}
for item in traefik_services:
    name = item.get("name", "")
    if name:
        by_name[name] = item

# Map running containers by compose service label
containers_by_svc = {}
with open(docker_ps_path, "r", encoding="utf-8") as fh:
    for raw in fh:
        raw = raw.strip()
        if not raw:
            continue
        row = json.loads(raw)
        cid = row.get("ID", "")
        labels_str = row.get("Labels", "")
        svc = ""
        for part in labels_str.split(","):
            if part.startswith("com.docker.compose.service="):
                svc = part.split("=", 1)[1].strip()
                break
        if not svc:
            continue
        status_text = row.get("Status", "")
        healthy = "(unhealthy)" not in status_text.lower() and "(health: starting)" not in status_text.lower()
        containers_by_svc.setdefault(svc, []).append({
            "id": cid,
            "name": row.get("Names", ""),
            "status": status_text,
            "healthy": healthy,
        })

expected = [
    ("dts-dataservice",     "dts-dataservice@docker"),
    ("dts-analytics",       "dts-analytics-api@docker"),
    ("dts-platform-webapp", "dts-platform-ui@docker"),
    ("dts-admin-webapp",    "dts-admin-ui@docker"),
]

failures = []
rows = []

for svc_name, traefik_key in expected:
    issues = []
    containers = containers_by_svc.get(svc_name, [])
    running_cnt = len(containers)
    healthy_cnt = sum(1 for c in containers if c["healthy"])
    if running_cnt < min_replicas:
        issues.append(f"running containers={running_cnt} (< {min_replicas})")
    elif healthy_cnt < min_replicas:
        issues.append(f"healthy containers={healthy_cnt}/{running_cnt} (< {min_replicas})")

    tsvc = by_name.get(traefik_key)
    hc_path = "-"
    up_cnt = 0
    total_servers = 0
    if not tsvc:
        issues.append(f"Traefik service {traefik_key} not found")
    else:
        lb = tsvc.get("loadBalancer") or {}
        hc = lb.get("healthCheck") or {}
        hc_path = hc.get("path") or ""
        if not hc_path:
            issues.append(f"Traefik {traefik_key} missing active loadBalancer.healthCheck.path")
        servers = lb.get("servers") or []
        total_servers = len(servers)
        server_status = tsvc.get("serverStatus") or {}
        up_cnt = sum(1 for v in server_status.values() if str(v).upper() == "UP")
        if total_servers < min_replicas:
            issues.append(f"Traefik backends={total_servers} (< {min_replicas})")
        if up_cnt < min_replicas:
            issues.append(f"Traefik UP backends={up_cnt}/{total_servers} (< {min_replicas})")

    status = "PASS" if not issues else "FAIL"
    rows.append((svc_name, traefik_key, f"{healthy_cnt}/{running_cnt}", f"{up_cnt}/{total_servers}", hc_path or "-", status))
    for issue in issues:
        failures.append(f"{svc_name}: {issue}")

header = f"{'SERVICE':<22} {'TRAEFIK_SVC':<26} {'CONTAINERS(H/R)':<17} {'UPSTREAMS(UP/ALL)':<19} {'HC_PATH':<20} {'STATUS'}"
print(header)
print("-" * len(header))
for r in rows:
    print(f"{r[0]:<22} {r[1]:<26} {r[2]:<17} {r[3]:<19} {r[4]:<20} {r[5]}")
print("-" * len(header))

if failures:
    print(f"\n[FAIL] Live HA compliance check failed with {len(failures)} issue(s):", file=sys.stderr)
    for item in failures:
        print(f"  - {item}", file=sys.stderr)
    sys.exit(1)

print(f"\n[PASS] Live HA cluster verified: all {len(expected)} stateless services have >= {min_replicas} healthy Traefik upstreams with active health checks.")
PY
}

if [[ "${MODE}" == "config-only" ]]; then
  run_config_only_check
else
  run_live_check
fi
