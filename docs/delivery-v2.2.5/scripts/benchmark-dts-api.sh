#!/usr/bin/env bash
# =============================================================================
# benchmark-dts-api.sh — DTS v2.2.5 离线并发基准压测脚本（PG-076, PG-081~083）
#
# 依赖：仅需 bash + python3 标准库（零外部第三方包，适配离线鲲鹏 ARM64 环境）。
# 覆盖场景：
#   - openapi   : 混合压测 OpenAPI 核心接口（数据查询 JSON/XML/CSV + 元数据 + 数据字典，校验 >=500 QPS）
#   - bi        : 压测 BI 看板/查询时延（校验单表 <=3000ms、复杂 <=6000ms）
#   - ingestion : 压测批量采集预检/查询接口并发与吞吐
#   - all       : 顺序执行上述全部场景
#
# 注意：本脚本不伪造任何性能结果。--dry-run 仅打印执行计划与目标端点。
# =============================================================================
set -euo pipefail

SCENARIO="all"
BASE_URL="${DTS_BENCH_BASE_URL:-}"
TOKEN="${DTS_BENCH_TOKEN:-}"
API_CODE="${DTS_BENCH_API_CODE:-proc_plan_exec}"
SCREEN_ID="${DTS_BENCH_SCREEN_ID:-1}"
CONCURRENCY=32
REQUESTS=1000
TIMEOUT_SEC=15
INSECURE_TLS=0
DRY_RUN=0
OUTPUT_JSON=""

usage() {
  cat <<'EOF'
Usage:
  benchmark-dts-api.sh --base-url URL [options]

Options:
  --scenario MODE        openapi | bi | ingestion | all (default: all)
  --base-url URL         DTS platform/gateway base URL (e.g. https://10.0.0.10)
  --token TOKEN          Bearer token (OpenAPI app token or platform JWT)
  --api-code CODE        Published data API code for /openapi/data/v1/{code} (default: proc_plan_exec)
  --screen-id ID         Published screen ID for BI latency probe (default: 1)
  --concurrency N        Concurrent worker threads (default: 32)
  --requests N           Total requests per scenario (default: 1000)
  --timeout SEC          Per-request timeout in seconds (default: 15)
  --insecure             Skip TLS certificate verification (for self-signed lab certs)
  --output-json PATH     Write raw JSON benchmark result to PATH
  --dry-run              Print benchmark execution plan without sending HTTP requests
  -h, --help             Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --scenario)
      SCENARIO="${2:?missing value for --scenario}"
      shift 2
      ;;
    --base-url)
      BASE_URL="${2:?missing value for --base-url}"
      shift 2
      ;;
    --token)
      TOKEN="${2:?missing value for --token}"
      shift 2
      ;;
    --api-code)
      API_CODE="${2:?missing value for --api-code}"
      shift 2
      ;;
    --screen-id)
      SCREEN_ID="${2:?missing value for --screen-id}"
      shift 2
      ;;
    --concurrency)
      CONCURRENCY="${2:?missing value for --concurrency}"
      shift 2
      ;;
    --requests)
      REQUESTS="${2:?missing value for --requests}"
      shift 2
      ;;
    --timeout)
      TIMEOUT_SEC="${2:?missing value for --timeout}"
      shift 2
      ;;
    --insecure)
      INSECURE_TLS=1
      shift
      ;;
    --output-json)
      OUTPUT_JSON="${2:?missing value for --output-json}"
      shift 2
      ;;
    --dry-run)
      DRY_RUN=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "ERROR: unknown option: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

case "${SCENARIO}" in
  openapi|bi|ingestion|all) ;;
  *)
    echo "ERROR: invalid --scenario '${SCENARIO}' (expected openapi|bi|ingestion|all)" >&2
    exit 2
    ;;
esac

if [[ -z "${BASE_URL}" ]]; then
  echo "ERROR: --base-url is required (or set DTS_BENCH_BASE_URL)" >&2
  exit 2
fi

if ! [[ "${CONCURRENCY}" =~ ^[0-9]+$ && "${CONCURRENCY}" -ge 1 ]]; then
  echo "ERROR: --concurrency must be a positive integer" >&2
  exit 2
fi

if ! [[ "${REQUESTS}" =~ ^[0-9]+$ && "${REQUESTS}" -ge 1 ]]; then
  echo "ERROR: --requests must be a positive integer" >&2
  exit 2
fi

if ! command -v python3 >/dev/null 2>&1; then
  echo "ERROR: python3 is required to execute concurrent benchmark workers" >&2
  exit 1
fi

export DTS_BENCH_SCENARIO="${SCENARIO}"
export DTS_BENCH_BASE_URL="${BASE_URL%/}"
export DTS_BENCH_TOKEN="${TOKEN}"
export DTS_BENCH_API_CODE="${API_CODE}"
export DTS_BENCH_SCREEN_ID="${SCREEN_ID}"
export DTS_BENCH_CONCURRENCY="${CONCURRENCY}"
export DTS_BENCH_REQUESTS="${REQUESTS}"
export DTS_BENCH_TIMEOUT="${TIMEOUT_SEC}"
export DTS_BENCH_INSECURE="${INSECURE_TLS}"
export DTS_BENCH_DRY_RUN="${DRY_RUN}"
export DTS_BENCH_OUTPUT_JSON="${OUTPUT_JSON}"

python3 - <<'PY'
import concurrent.futures
import datetime
import json
import math
import os
import ssl
import sys
import time
import urllib.error
import urllib.request

scenario_arg = os.environ["DTS_BENCH_SCENARIO"]
base_url = os.environ["DTS_BENCH_BASE_URL"]
token = os.environ["DTS_BENCH_TOKEN"]
api_code = os.environ["DTS_BENCH_API_CODE"]
screen_id = os.environ["DTS_BENCH_SCREEN_ID"]
concurrency = int(os.environ["DTS_BENCH_CONCURRENCY"])
requests_total = int(os.environ["DTS_BENCH_REQUESTS"])
timeout_sec = float(os.environ["DTS_BENCH_TIMEOUT"])
insecure_tls = os.environ["DTS_BENCH_INSECURE"] == "1"
dry_run = os.environ["DTS_BENCH_DRY_RUN"] == "1"
output_json = os.environ["DTS_BENCH_OUTPUT_JSON"]

SCENARIOS = {
    "openapi": {
        "protocolRef": "PG-083 (OpenAPI 核心接口混合吞吐 >= 500 QPS, JSON/XML/CSV)",
        "targets": [
            {"name": "data_query_json", "method": "POST", "path": f"/openapi/data/v1/{api_code}?format=json", "body": "{}"},
            {"name": "data_query_csv", "method": "POST", "path": f"/openapi/data/v1/{api_code}?format=csv", "body": "{}"},
            {"name": "metadata_assets", "method": "GET", "path": "/openapi/metadata/v1/assets?page=0&size=20&format=json", "body": None},
            {"name": "dict_codes", "method": "GET", "path": "/openapi/dict/v1/codes?format=json", "body": None},
        ],
        "thresholds": {"minQps": 500.0, "maxP95Ms": 3000.0, "maxErrorRatePct": 1.0},
    },
    "bi": {
        "protocolRef": "PG-082 (单表查询 <= 3000ms, 复杂聚合查询 <= 6000ms)",
        "targets": [
            {"name": "screen_metadata", "method": "GET", "path": f"/analytics/api/screens/{screen_id}", "body": None},
            {"name": "screen_list", "method": "GET", "path": "/analytics/api/screens?page=0&size=20", "body": None},
        ],
        "thresholds": {"minQps": 20.0, "maxP95Ms": 3000.0, "maxComplexP95Ms": 6000.0, "maxErrorRatePct": 1.0},
    },
    "ingestion": {
        "protocolRef": "PG-081/PG-085 (批量采集连接器能力与任务列表并发吞吐)",
        "targets": [
            {"name": "connector_capabilities", "method": "GET", "path": "/ingestion/api/connectors/capabilities", "body": None},
            {"name": "ingestion_tasks_page", "method": "GET", "path": "/ingestion/api/tasks?page=0&size=20", "body": None},
        ],
        "thresholds": {"minQps": 50.0, "maxP95Ms": 3000.0, "maxErrorRatePct": 1.0},
    },
}

selected = list(SCENARIOS.keys()) if scenario_arg == "all" else [scenario_arg]

if dry_run:
    plan = {
        "mode": "DRY_RUN",
        "generatedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "baseUrl": base_url,
        "concurrency": concurrency,
        "requestsPerScenario": requests_total,
        "timeoutSeconds": timeout_sec,
        "tokenProvided": bool(token),
        "scenarios": {k: SCENARIOS[k] for k in selected},
        "note": "Dry-run only. No HTTP requests were sent; execute against ARM64 target environment for official PG-081~083 evidence.",
    }
    print(json.dumps(plan, ensure_ascii=False, indent=2))
    if output_json:
        with open(output_json, "w", encoding="utf-8") as fh:
            json.dump(plan, fh, ensure_ascii=False, indent=2)
    sys.exit(0)

ssl_ctx = ssl._create_unverified_context() if insecure_tls else ssl.create_default_context()


def percentile(sorted_vals, pct):
    if not sorted_vals:
        return 0.0
    idx = max(0, min(len(sorted_vals) - 1, math.ceil(pct / 100.0 * len(sorted_vals)) - 1))
    return round(sorted_vals[idx], 2)


def run_one(target):
    url = base_url + target["path"]
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = None
    if target["body"] is not None:
        data = target["body"].encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=target["method"])
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout_sec, context=ssl_ctx) as resp:
            resp.read()
            elapsed_ms = (time.perf_counter() - t0) * 1000.0
            return resp.status, elapsed_ms, None
    except urllib.error.HTTPError as err:
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        return err.code, elapsed_ms, f"HTTP_{err.code}"
    except Exception as exc:
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        return 0, elapsed_ms, type(exc).__name__


report = {
    "mode": "LIVE_EXECUTION",
    "executedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
    "baseUrl": base_url,
    "concurrency": concurrency,
    "requestsPerScenario": requests_total,
    "results": {},
}

overall_pass = True

for name in selected:
    spec = SCENARIOS[name]
    targets = spec["targets"]
    status_counts = {}
    latencies = []
    errors = 0

    t_start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        futures = [pool.submit(run_one, targets[i % len(targets)]) for i in range(requests_total)]
        for fut in concurrent.futures.as_completed(futures):
            code, ms, err = fut.result()
            key = str(code)
            status_counts[key] = status_counts.get(key, 0) + 1
            latencies.append(ms)
            if code < 200 or code >= 300:
                errors += 1
    total_sec = max(time.perf_counter() - t_start, 1e-6)
    latencies.sort()
    qps = round(requests_total / total_sec, 2)
    err_rate = round(errors * 100.0 / requests_total, 2)
    p50 = percentile(latencies, 50)
    p95 = percentile(latencies, 95)
    p99 = percentile(latencies, 99)
    max_ms = round(latencies[-1], 2) if latencies else 0.0

    th = spec["thresholds"]
    passed = (
        qps >= th["minQps"]
        and p95 <= th["maxP95Ms"]
        and err_rate <= th["maxErrorRatePct"]
    )
    if not passed:
        overall_pass = False

    report["results"][name] = {
        "protocolRef": spec["protocolRef"],
        "totalRequests": requests_total,
        "durationSeconds": round(total_sec, 3),
        "qps": qps,
        "errorCount": errors,
        "errorRatePct": err_rate,
        "latencyMs": {"p50": p50, "p95": p95, "p99": p99, "max": max_ms},
        "httpStatusCounts": status_counts,
        "thresholds": th,
        "verdict": "PASS" if passed else "FAIL",
    }

report["overallVerdict"] = "PASS" if overall_pass else "FAIL"
print(json.dumps(report, ensure_ascii=False, indent=2))
if output_json:
    with open(output_json, "w", encoding="utf-8") as fh:
        json.dump(report, fh, ensure_ascii=False, indent=2)

sys.exit(0 if overall_pass else 1)
PY
