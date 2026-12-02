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
DATABASE_ID="${DTS_BENCH_DATABASE_ID:-1}"
SINGLE_TABLE_PATH="${DTS_BENCH_SINGLE_TABLE_PATH:-/analytics/api/dataset}"
COMPLEX_BI_PATH="${DTS_BENCH_COMPLEX_BI_PATH:-/analytics/api/dataset}"
SINGLE_TABLE_SQL="${DTS_BENCH_SINGLE_TABLE_SQL:-SELECT plan_key, plan_code, resp_dept_code, planned_amount_wan, executed_amount_wan FROM dwd_proc_plan_exec_detail LIMIT 100}"
COMPLEX_BI_SQL="${DTS_BENCH_COMPLEX_BI_SQL:-SELECT p.resp_dept_code, p.plan_year, COUNT(DISTINCT p.plan_key) AS plan_cnt, SUM(p.planned_amount_wan) AS planned_wan, SUM(p.executed_amount_wan) AS executed_wan, COUNT(DISTINCT c.contract_key) AS contract_cnt, COALESCE(SUM(c.signed_amount_wan), 0) AS signed_wan FROM dwd_proc_plan_exec_detail p LEFT JOIN dwd_proc_contract_signing_detail c ON p.plan_code = c.plan_code AND p.resp_dept_code = c.resp_dept_code GROUP BY p.resp_dept_code, p.plan_year ORDER BY planned_wan DESC LIMIT 100}"
SINGLE_TABLE_BODY="${DTS_BENCH_SINGLE_TABLE_BODY:-}"
COMPLEX_BI_BODY="${DTS_BENCH_COMPLEX_BI_BODY:-}"
MIN_QPS="${DTS_BENCH_MIN_QPS:-500}"
BI_MIN_QPS="${DTS_BENCH_BI_MIN_QPS:-20}"
MAX_SINGLE_MS="${DTS_BENCH_MAX_SINGLE_MS:-3000}"
MAX_COMPLEX_MS="${DTS_BENCH_MAX_COMPLEX_MS:-6000}"
MAX_ERROR_RATE_PCT="${DTS_BENCH_MAX_ERROR_RATE_PCT:-1}"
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
  --screen-id ID         Published screen ID for BI metadata context (default: 1)
  --database-id ID       Analytics database ID for single-table & complex BI SQL queries (default: 1)
  --concurrency N        Concurrent worker threads (default: 32)
  --requests N           Total requests per scenario (default: 1000)
  --timeout SEC          Per-request timeout in seconds (default: 15)
  --insecure             Skip TLS certificate verification (for self-signed lab certs)
  --output-json PATH     Write raw JSON benchmark result to PATH
  --dry-run              Print benchmark execution plan without sending HTTP requests
  -h, --help             Show this help message

Environment Overrides (protocol defaults enforced unless overridden):
  DTS_BENCH_SINGLE_TABLE_PATH   Single-table query path (default: /analytics/api/dataset)
  DTS_BENCH_SINGLE_TABLE_SQL    Single-table SQL query for PG-082 (<= 3000ms)
  DTS_BENCH_SINGLE_TABLE_BODY   Raw JSON payload override for single-table query
  DTS_BENCH_COMPLEX_BI_PATH     Complex BI aggregation query path (default: /analytics/api/dataset)
  DTS_BENCH_COMPLEX_BI_SQL      Complex multi-table JOIN/GROUP BY SQL for PG-082 (<= 6000ms)
  DTS_BENCH_COMPLEX_BI_BODY     Raw JSON payload override for complex BI query
  DTS_BENCH_MAX_SINGLE_MS       Single-table query P95 threshold ms (default: 3000)
  DTS_BENCH_MAX_COMPLEX_MS      Complex BI query P95 threshold ms (default: 6000)
  DTS_BENCH_MIN_QPS             Core OpenAPI mixed throughput min QPS (default: 500)
  DTS_BENCH_MAX_ERROR_RATE_PCT  Max allowed error rate percentage (default: 1)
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
    --database-id)
      DATABASE_ID="${2:?missing value for --database-id}"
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
export DTS_BENCH_DATABASE_ID="${DATABASE_ID}"
export DTS_BENCH_SINGLE_TABLE_PATH="${SINGLE_TABLE_PATH}"
export DTS_BENCH_COMPLEX_BI_PATH="${COMPLEX_BI_PATH}"
export DTS_BENCH_SINGLE_TABLE_SQL="${SINGLE_TABLE_SQL}"
export DTS_BENCH_COMPLEX_BI_SQL="${COMPLEX_BI_SQL}"
export DTS_BENCH_SINGLE_TABLE_BODY="${SINGLE_TABLE_BODY}"
export DTS_BENCH_COMPLEX_BI_BODY="${COMPLEX_BI_BODY}"
export DTS_BENCH_MIN_QPS="${MIN_QPS}"
export DTS_BENCH_BI_MIN_QPS="${BI_MIN_QPS}"
export DTS_BENCH_MAX_SINGLE_MS="${MAX_SINGLE_MS}"
export DTS_BENCH_MAX_COMPLEX_MS="${MAX_COMPLEX_MS}"
export DTS_BENCH_MAX_ERROR_RATE_PCT="${MAX_ERROR_RATE_PCT}"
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
database_id_raw = os.environ["DTS_BENCH_DATABASE_ID"]
database_id = int(database_id_raw) if database_id_raw.isdigit() else database_id_raw
single_table_path = os.environ["DTS_BENCH_SINGLE_TABLE_PATH"]
complex_bi_path = os.environ["DTS_BENCH_COMPLEX_BI_PATH"]
single_table_sql = os.environ["DTS_BENCH_SINGLE_TABLE_SQL"]
complex_bi_sql = os.environ["DTS_BENCH_COMPLEX_BI_SQL"]
single_table_body = os.environ["DTS_BENCH_SINGLE_TABLE_BODY"] or json.dumps(
    {"database": database_id, "type": "native", "native": {"query": single_table_sql}},
    ensure_ascii=False,
)
complex_bi_body = os.environ["DTS_BENCH_COMPLEX_BI_BODY"] or json.dumps(
    {"database": database_id, "type": "native", "native": {"query": complex_bi_sql}},
    ensure_ascii=False,
)
min_qps = float(os.environ["DTS_BENCH_MIN_QPS"])
bi_min_qps = float(os.environ["DTS_BENCH_BI_MIN_QPS"])
max_single_ms = float(os.environ["DTS_BENCH_MAX_SINGLE_MS"])
max_complex_ms = float(os.environ["DTS_BENCH_MAX_COMPLEX_MS"])
max_error_rate_pct = float(os.environ["DTS_BENCH_MAX_ERROR_RATE_PCT"])
concurrency = int(os.environ["DTS_BENCH_CONCURRENCY"])
requests_total = int(os.environ["DTS_BENCH_REQUESTS"])
timeout_sec = float(os.environ["DTS_BENCH_TIMEOUT"])
insecure_tls = os.environ["DTS_BENCH_INSECURE"] == "1"
dry_run = os.environ["DTS_BENCH_DRY_RUN"] == "1"
output_json = os.environ["DTS_BENCH_OUTPUT_JSON"]

SCENARIOS = {
    "openapi": {
        "protocolRef": "PG-083 (OpenAPI 核心接口混合吞吐 >= 500 QPS, JSON/XML/CSV + 元数据 + 字典)",
        "targets": [
            {"name": "data_query_json", "category": "single_table", "method": "POST", "path": f"/openapi/data/v1/{api_code}?format=json", "body": "{}"},
            {"name": "data_query_xml", "category": "single_table", "method": "POST", "path": f"/openapi/data/v1/{api_code}?format=xml", "body": "{}"},
            {"name": "data_query_csv", "category": "single_table", "method": "POST", "path": f"/openapi/data/v1/{api_code}?format=csv", "body": "{}"},
            {"name": "metadata_assets", "category": "single_table", "method": "GET", "path": "/openapi/metadata/v1/assets?page=0&size=20&format=json", "body": None},
            {"name": "dict_codes", "category": "single_table", "method": "GET", "path": "/openapi/dict/v1/codes?format=json", "body": None},
        ],
        "thresholds": {
            "minQps": min_qps,
            "maxP95Ms": max_single_ms,
            "maxSingleTableP95Ms": max_single_ms,
            "maxErrorRatePct": max_error_rate_pct,
        },
    },
    "bi": {
        "protocolRef": "PG-082 (真实单表 SQL/数据集查询 <= 3000ms, 复杂多表关联聚合 BI 查询 <= 6000ms)",
        "targets": [
            {
                "name": "single_table_query",
                "category": "single_table",
                "method": "POST",
                "path": single_table_path,
                "body": single_table_body,
            },
            {
                "name": "complex_bi_aggregation",
                "category": "complex_bi",
                "method": "POST",
                "path": complex_bi_path,
                "body": complex_bi_body,
            },
        ],
        "thresholds": {
            "minQps": bi_min_qps,
            "maxSingleTableP95Ms": max_single_ms,
            "maxComplexP95Ms": max_complex_ms,
            "maxErrorRatePct": max_error_rate_pct,
        },
    },
    "ingestion": {
        "protocolRef": "PG-081/PG-085 (批量采集连接器能力与任务列表并发吞吐)",
        "targets": [
            {"name": "connector_capabilities", "category": "single_table", "method": "GET", "path": "/ingestion/api/connectors/capabilities", "body": None},
            {"name": "ingestion_tasks_page", "category": "single_table", "method": "GET", "path": "/ingestion/api/tasks?page=0&size=20", "body": None},
        ],
        "thresholds": {
            "minQps": 50.0,
            "maxP95Ms": max_single_ms,
            "maxErrorRatePct": max_error_rate_pct,
        },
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
            return target["name"], target.get("category", "general"), resp.status, elapsed_ms, None
    except urllib.error.HTTPError as err:
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        return target["name"], target.get("category", "general"), err.code, elapsed_ms, f"HTTP_{err.code}"
    except Exception as exc:
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        return target["name"], target.get("category", "general"), 0, elapsed_ms, type(exc).__name__


report = {
    "mode": "LIVE_EXECUTION",
    "executedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
    "baseUrl": base_url,
    "screenId": screen_id,
    "databaseId": database_id,
    "concurrency": concurrency,
    "requestsPerScenario": requests_total,
    "results": {},
    "protocolGateSummary": {},
}

overall_pass = True

for name in selected:
    spec = SCENARIOS[name]
    targets = spec["targets"]
    status_counts = {}
    latencies = []
    errors = 0
    per_target_latencies = {t["name"]: [] for t in targets}
    per_target_errors = {t["name"]: 0 for t in targets}
    per_target_category = {t["name"]: t.get("category", "general") for t in targets}
    category_latencies = {}

    t_start = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        futures = [pool.submit(run_one, targets[i % len(targets)]) for i in range(requests_total)]
        for fut in concurrent.futures.as_completed(futures):
            tname, cat, code, ms, err = fut.result()
            key = str(code)
            status_counts[key] = status_counts.get(key, 0) + 1
            latencies.append(ms)
            per_target_latencies[tname].append(ms)
            category_latencies.setdefault(cat, []).append(ms)
            if code < 200 or code >= 300:
                errors += 1
                per_target_errors[tname] += 1
    total_sec = max(time.perf_counter() - t_start, 1e-6)
    latencies.sort()
    qps = round(requests_total / total_sec, 2)
    err_rate = round(errors * 100.0 / requests_total, 2)
    p50 = percentile(latencies, 50)
    p95 = percentile(latencies, 95)
    p99 = percentile(latencies, 99)
    max_ms = round(latencies[-1], 2) if latencies else 0.0

    per_target_report = {}
    for tname, t_lats in per_target_latencies.items():
        t_lats.sort()
        t_count = len(t_lats)
        t_err = per_target_errors[tname]
        per_target_report[tname] = {
            "category": per_target_category[tname],
            "requests": t_count,
            "errorCount": t_err,
            "errorRatePct": round(t_err * 100.0 / t_count, 2) if t_count else 0.0,
            "qps": round(t_count / total_sec, 2),
            "latencyMs": {
                "p50": percentile(t_lats, 50),
                "p95": percentile(t_lats, 95),
                "p99": percentile(t_lats, 99),
                "max": round(t_lats[-1], 2) if t_lats else 0.0,
            },
        }

    single_lats = sorted(category_latencies.get("single_table", []))
    complex_lats = sorted(category_latencies.get("complex_bi", []))
    single_p95 = percentile(single_lats, 95) if single_lats else None
    complex_p95 = percentile(complex_lats, 95) if complex_lats else None

    th = spec["thresholds"]
    checks = {}
    if "minQps" in th:
        checks["minQps"] = {"actual": qps, "threshold": th["minQps"], "pass": qps >= th["minQps"]}
    if "maxErrorRatePct" in th:
        checks["maxErrorRatePct"] = {
            "actual": err_rate,
            "threshold": th["maxErrorRatePct"],
            "pass": err_rate <= th["maxErrorRatePct"],
        }
    if "maxP95Ms" in th:
        checks["maxP95Ms"] = {"actual": p95, "threshold": th["maxP95Ms"], "pass": p95 <= th["maxP95Ms"]}
    if "maxSingleTableP95Ms" in th:
        checks["maxSingleTableP95Ms"] = {
            "actual": single_p95,
            "threshold": th["maxSingleTableP95Ms"],
            "pass": single_p95 is not None and single_p95 <= th["maxSingleTableP95Ms"],
        }
    if "maxComplexP95Ms" in th:
        checks["maxComplexP95Ms"] = {
            "actual": complex_p95,
            "threshold": th["maxComplexP95Ms"],
            "pass": complex_p95 is not None and complex_p95 <= th["maxComplexP95Ms"],
        }

    passed = all(item["pass"] for item in checks.values())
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
        "categoryLatencyP95Ms": {
            "single_table": single_p95,
            "complex_bi": complex_p95,
        },
        "perTarget": per_target_report,
        "httpStatusCounts": status_counts,
        "thresholds": th,
        "thresholdChecks": checks,
        "verdict": "PASS" if passed else "FAIL",
    }

# Explicit protocol sub-metric gate summary (PG-082 & PG-083)
if "bi" in report["results"]:
    bi_checks = report["results"]["bi"]["thresholdChecks"]
    report["protocolGateSummary"]["singleTableQueryP95Ms"] = bi_checks["maxSingleTableP95Ms"]
    report["protocolGateSummary"]["complexBiQueryP95Ms"] = bi_checks["maxComplexP95Ms"]
if "openapi" in report["results"]:
    oa_checks = report["results"]["openapi"]["thresholdChecks"]
    report["protocolGateSummary"]["concurrentThroughputQps"] = oa_checks["minQps"]

if any(not item["pass"] for item in report["protocolGateSummary"].values()):
    overall_pass = False

report["overallVerdict"] = "PASS" if overall_pass else "FAIL"
print(json.dumps(report, ensure_ascii=False, indent=2))
if output_json:
    with open(output_json, "w", encoding="utf-8") as fh:
        json.dump(report, fh, ensure_ascii=False, indent=2)

sys.exit(0 if overall_pass else 1)
PY
