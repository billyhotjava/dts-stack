#!/usr/bin/env bash
# =============================================================================
# benchmark-dts-api.sh — DTS v2.2.5 离线并发基准压测脚本（PG-076, PG-081~083, GAP-45）
#
# 依赖：仅需 bash + python3 标准库（零外部第三方包，适配离线鲲鹏 ARM64 环境）。
# 覆盖场景：
#   - openapi    : 混合压测 OpenAPI 核心接口（数据查询 JSON/XML/CSV + 元数据 + 数据字典，校验 >=500 QPS）
#   - bi         : 压测 BI 看板/查询时延（校验单表 <=3000ms、复杂 <=6000ms）
#   - mixed_core : 混合压测 OpenAPI 核心接口 + BI 核心 KPI 查询接口（5 分钟稳态 >=500 QPS 且错误率 <1%）
#   - ingestion  : 压测批量采集预检/查询接口并发与吞吐
#   - all        : 顺序执行上述全部场景
#
# 注意：本脚本不伪造任何性能结果。--dry-run 仅打印执行计划与目标端点。
# =============================================================================
set -euo pipefail

SCENARIO="all"
BASE_URL="${DTS_BENCH_BASE_URL:-}"
OPENAPI_BASE_URL="${DTS_BENCH_OPENAPI_BASE_URL:-}"
BI_BASE_URL="${DTS_BENCH_BI_BASE_URL:-}"
TOKEN="${DTS_BENCH_TOKEN:-}"
OPENAPI_TOKEN="${DTS_BENCH_OPENAPI_TOKEN:-}"
BI_TOKEN="${DTS_BENCH_BI_TOKEN:-}"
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
MIN_STEADY_SEC="${DTS_BENCH_MIN_STEADY_SEC:-300}"
CONCURRENCY=32
REQUESTS=1000
DURATION_SEC="${DTS_BENCH_DURATION_SEC:-0}"
WARMUP_SEC="${DTS_BENCH_WARMUP_SEC:-0}"
TIMEOUT_SEC=15
INSECURE_TLS=0
DRY_RUN=0
OUTPUT_JSON=""

usage() {
  cat <<'EOF'
Usage:
  benchmark-dts-api.sh [--base-url URL] [--openapi-base-url URL] [--bi-base-url URL] [options]

Options:
  --scenario MODE          openapi | bi | mixed_core | ingestion | all (default: all)
  --base-url URL           Default DTS gateway URL and ingestion target
  --openapi-base-url URL   OpenAPI gateway URL (falls back to --base-url)
  --bi-base-url URL        BI/Analytics gateway URL (falls back to --base-url)
  --token TOKEN            Default Bearer token fallback for both OpenAPI and BI endpoints
  --openapi-token TOKEN    Bearer token for OpenAPI endpoints (/openapi/*); falls back to --token
  --bi-token TOKEN         Bearer token for BI/Analytics endpoints (/analytics/*); falls back to --token
  --api-code CODE          Published data API code for /openapi/data/v1/{code} (default: proc_plan_exec)
  --screen-id ID           Published screen ID for BI metadata context (default: 1)
  --database-id ID         Analytics database ID for single-table & complex BI SQL queries (default: 1)
  --concurrency N          Concurrent worker threads (default: 32)
  --requests N             Total requests per scenario when --duration-sec=0 (default: 1000)
  --duration-sec SEC       Steady-state duration in seconds per scenario; 0=request-count mode, >=300 for full PG-083 gate (default: 0)
  --warmup-sec SEC         Warmup duration in seconds discarded before timed measurement (default: 0)
  --timeout SEC            Per-request timeout in seconds (default: 15)
  --insecure               Skip TLS certificate verification (for self-signed lab certs)
  --output-json PATH       Write raw JSON benchmark result to PATH
  --dry-run                Print benchmark execution plan without sending HTTP requests
  -h, --help               Show this help message

Environment Overrides (protocol defaults enforced unless overridden):
  DTS_BENCH_OPENAPI_BASE_URL    OpenAPI gateway URL override
  DTS_BENCH_BI_BASE_URL         BI/Analytics gateway URL override
  DTS_BENCH_OPENAPI_TOKEN       OpenAPI app bearer token override
  DTS_BENCH_BI_TOKEN            BI/platform JWT bearer token override
  DTS_BENCH_DURATION_SEC        Steady-state duration seconds (0 = request-count mode; 300 = 5-min steady gate)
  DTS_BENCH_WARMUP_SEC          Warmup seconds before timed window (default: 0)
  DTS_BENCH_MIN_STEADY_SEC      Minimum steady-state window required by protocol gate (default: 300)
  DTS_BENCH_SINGLE_TABLE_PATH   Single-table query path (default: /analytics/api/dataset)
  DTS_BENCH_SINGLE_TABLE_SQL    Single-table SQL query for PG-082 (<= 3000ms)
  DTS_BENCH_SINGLE_TABLE_BODY   Raw JSON payload override for single-table query
  DTS_BENCH_COMPLEX_BI_PATH     Complex BI aggregation query path (default: /analytics/api/dataset)
  DTS_BENCH_COMPLEX_BI_SQL      Complex multi-table JOIN/GROUP BY SQL for PG-082 (<= 6000ms)
  DTS_BENCH_COMPLEX_BI_BODY     Raw JSON payload override for complex BI query
  DTS_BENCH_MAX_SINGLE_MS       Single-table query P95 threshold ms (default: 3000)
  DTS_BENCH_MAX_COMPLEX_MS      Complex BI query P95 threshold ms (default: 6000)
  DTS_BENCH_MIN_QPS             Core mixed throughput min QPS (default: 500)
  DTS_BENCH_MAX_ERROR_RATE_PCT  Max allowed error rate percentage, exclusive <1% for protocol gate (default: 1)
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
    --openapi-base-url)
      OPENAPI_BASE_URL="${2:?missing value for --openapi-base-url}"
      shift 2
      ;;
    --bi-base-url)
      BI_BASE_URL="${2:?missing value for --bi-base-url}"
      shift 2
      ;;
    --token)
      TOKEN="${2:?missing value for --token}"
      shift 2
      ;;
    --openapi-token)
      OPENAPI_TOKEN="${2:?missing value for --openapi-token}"
      shift 2
      ;;
    --bi-token)
      BI_TOKEN="${2:?missing value for --bi-token}"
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
    --duration-sec)
      DURATION_SEC="${2:?missing value for --duration-sec}"
      shift 2
      ;;
    --warmup-sec)
      WARMUP_SEC="${2:?missing value for --warmup-sec}"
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
  openapi|bi|mixed_core|ingestion|all) ;;
  *)
    echo "ERROR: invalid --scenario '${SCENARIO}' (expected openapi|bi|mixed_core|ingestion|all)" >&2
    exit 2
    ;;
esac

if ! [[ "${CONCURRENCY}" =~ ^[0-9]+$ && "${CONCURRENCY}" -ge 1 ]]; then
  echo "ERROR: --concurrency must be a positive integer" >&2
  exit 2
fi

if ! [[ "${REQUESTS}" =~ ^[0-9]+$ && "${REQUESTS}" -ge 1 ]]; then
  echo "ERROR: --requests must be a positive integer" >&2
  exit 2
fi

if ! [[ "${DURATION_SEC}" =~ ^[0-9]+$ ]]; then
  echo "ERROR: --duration-sec must be a non-negative integer" >&2
  exit 2
fi

if ! [[ "${WARMUP_SEC}" =~ ^[0-9]+$ ]]; then
  echo "ERROR: --warmup-sec must be a non-negative integer" >&2
  exit 2
fi

if ! command -v python3 >/dev/null 2>&1; then
  echo "ERROR: python3 is required to execute concurrent benchmark workers" >&2
  exit 1
fi

export DTS_BENCH_SCENARIO="${SCENARIO}"
export DTS_BENCH_BASE_URL="${BASE_URL%/}"
export DTS_BENCH_OPENAPI_BASE_URL="${OPENAPI_BASE_URL%/}"
export DTS_BENCH_BI_BASE_URL="${BI_BASE_URL%/}"
export DTS_BENCH_TOKEN="${TOKEN}"
export DTS_BENCH_OPENAPI_TOKEN="${OPENAPI_TOKEN}"
export DTS_BENCH_BI_TOKEN="${BI_TOKEN}"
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
export DTS_BENCH_MIN_STEADY_SEC="${MIN_STEADY_SEC}"
export DTS_BENCH_CONCURRENCY="${CONCURRENCY}"
export DTS_BENCH_REQUESTS="${REQUESTS}"
export DTS_BENCH_DURATION_SEC="${DURATION_SEC}"
export DTS_BENCH_WARMUP_SEC="${WARMUP_SEC}"
export DTS_BENCH_TIMEOUT="${TIMEOUT_SEC}"
export DTS_BENCH_INSECURE="${INSECURE_TLS}"
export DTS_BENCH_DRY_RUN="${DRY_RUN}"
export DTS_BENCH_OUTPUT_JSON="${OUTPUT_JSON}"

python3 - <<'PY'
import concurrent.futures
import datetime
import http.client
import json
import math
import os
import socket
import ssl
import sys
import threading
import time
import urllib.parse

scenario_arg = os.environ["DTS_BENCH_SCENARIO"]
base_url = os.environ["DTS_BENCH_BASE_URL"]
base_urls = {
    "default": base_url,
    "openapi": os.environ["DTS_BENCH_OPENAPI_BASE_URL"] or base_url,
    "bi": os.environ["DTS_BENCH_BI_BASE_URL"] or base_url,
}
token = os.environ["DTS_BENCH_TOKEN"]
openapi_token = os.environ["DTS_BENCH_OPENAPI_TOKEN"] or token
bi_token = os.environ["DTS_BENCH_BI_TOKEN"] or token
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
min_steady_sec = float(os.environ["DTS_BENCH_MIN_STEADY_SEC"])
concurrency = int(os.environ["DTS_BENCH_CONCURRENCY"])
requests_total = int(os.environ["DTS_BENCH_REQUESTS"])
duration_sec = int(os.environ["DTS_BENCH_DURATION_SEC"])
warmup_sec = int(os.environ["DTS_BENCH_WARMUP_SEC"])
timeout_sec = float(os.environ["DTS_BENCH_TIMEOUT"])
insecure_tls = os.environ["DTS_BENCH_INSECURE"] == "1"
dry_run = os.environ["DTS_BENCH_DRY_RUN"] == "1"
output_json = os.environ["DTS_BENCH_OUTPUT_JSON"]

OPENAPI_TARGETS = [
    {"name": "data_query_json", "category": "single_table", "tokenScope": "openapi", "method": "POST", "path": f"/openapi/data/v1/{api_code}?format=json", "body": "{}"},
    {"name": "data_query_xml", "category": "single_table", "tokenScope": "openapi", "method": "POST", "path": f"/openapi/data/v1/{api_code}?format=xml", "body": "{}"},
    {"name": "data_query_csv", "category": "single_table", "tokenScope": "openapi", "method": "POST", "path": f"/openapi/data/v1/{api_code}?format=csv", "body": "{}"},
    {"name": "metadata_assets", "category": "single_table", "tokenScope": "openapi", "method": "GET", "path": "/openapi/metadata/v1/assets?page=0&size=20&format=json", "body": None},
    {"name": "dict_codes", "category": "single_table", "tokenScope": "openapi", "method": "GET", "path": "/openapi/dict/v1/codes?format=json", "body": None},
]

BI_TARGETS = [
    {
        "name": "single_table_query",
        "category": "single_table",
        "tokenScope": "bi",
        "method": "POST",
        "path": single_table_path,
        "body": single_table_body,
    },
    {
        "name": "complex_bi_aggregation",
        "category": "complex_bi",
        "tokenScope": "bi",
        "method": "POST",
        "path": complex_bi_path,
        "body": complex_bi_body,
    },
]

SCENARIOS = {
    "openapi": {
        "protocolRef": "PG-083 (OpenAPI 核心接口混合吞吐 >= 500 QPS, JSON/XML/CSV + 元数据 + 字典, 稳态 >= 300s 且错误率 < 1%)",
        "targets": OPENAPI_TARGETS,
        "thresholds": {
            "minQps": min_qps,
            "maxP95Ms": max_single_ms,
            "maxSingleTableP95Ms": max_single_ms,
            "maxErrorRatePct": max_error_rate_pct,
            "minSteadyDurationSec": min_steady_sec,
        },
    },
    "bi": {
        "protocolRef": "PG-082 (真实单表 SQL/数据集查询 <= 3000ms, 复杂多表关联聚合 BI 查询 <= 6000ms)",
        "targets": BI_TARGETS,
        "thresholds": {
            "minQps": bi_min_qps,
            "maxSingleTableP95Ms": max_single_ms,
            "maxComplexP95Ms": max_complex_ms,
            "maxErrorRatePct": max_error_rate_pct,
        },
    },
    "mixed_core": {
        "protocolRef": "PG-083/GAP-45 (OpenAPI 核心接口 + BI 核心 KPI 查询混合压测 >= 500 QPS, 持续稳态 >= 300s, 错误率 < 1%)",
        "targets": OPENAPI_TARGETS + [
            {
                "name": "bi_single_table_kpi",
                "category": "single_table",
                "tokenScope": "bi",
                "method": "POST",
                "path": single_table_path,
                "body": single_table_body,
            },
            {
                "name": "bi_complex_kpi",
                "category": "complex_bi",
                "tokenScope": "bi",
                "method": "POST",
                "path": complex_bi_path,
                "body": complex_bi_body,
            },
        ],
        "thresholds": {
            "minQps": min_qps,
            "maxSingleTableP95Ms": max_single_ms,
            "maxComplexP95Ms": max_complex_ms,
            "maxErrorRatePct": max_error_rate_pct,
            "minSteadyDurationSec": min_steady_sec,
        },
    },
    "ingestion": {
        "protocolRef": "PG-081/PG-085 (批量采集连接器能力与任务列表并发吞吐)",
        "targets": [
            {"name": "connector_capabilities", "category": "single_table", "tokenScope": "default", "method": "GET", "path": "/ingestion/api/connectors/capabilities", "body": None},
            {"name": "ingestion_tasks_page", "category": "single_table", "tokenScope": "default", "method": "GET", "path": "/ingestion/api/tasks?page=0&size=20", "body": None},
        ],
        "thresholds": {
            "minQps": 50.0,
            "maxP95Ms": max_single_ms,
            "maxErrorRatePct": max_error_rate_pct,
        },
    },
}

selected = list(SCENARIOS.keys()) if scenario_arg == "all" else [scenario_arg]
required_scopes = {target["tokenScope"] for name in selected for target in SCENARIOS[name]["targets"]}
targets_by_scope = {}
for scope in sorted(required_scopes):
    try:
        parsed = urllib.parse.urlsplit(base_urls[scope])
        if (parsed.scheme not in ("http", "https") or not parsed.hostname or parsed.username is not None
                or parsed.password is not None or parsed.query or parsed.fragment):
            raise ValueError("expected an HTTP(S) gateway URL without credentials, query or fragment")
        port = parsed.port or (443 if parsed.scheme == "https" else 80)
    except ValueError as exc:
        flag = {"default": "--base-url", "openapi": "--openapi-base-url (or --base-url)", "bi": "--bi-base-url (or --base-url)"}[scope]
        sys.exit(f"ERROR: configure {flag}: {exc}")
    targets_by_scope[scope] = (parsed.scheme, parsed.hostname, port, parsed.path.rstrip("/"))
active_base_urls = {scope: base_urls[scope] for scope in sorted(required_scopes)}

if dry_run:
    plan = {
        "mode": "DRY_RUN",
        "generatedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "baseUrl": base_url,
        "targetBaseUrls": active_base_urls,
        "executionMode": "DURATION" if duration_sec > 0 else "REQUEST_COUNT",
        "concurrency": concurrency,
        "requestsPerScenario": requests_total if duration_sec == 0 else None,
        "durationSeconds": duration_sec,
        "warmupSeconds": warmup_sec,
        "minSteadyDurationSeconds": min_steady_sec,
        "steadyWindowPlanned": duration_sec >= min_steady_sec,
        "steadyWindowMet": False,
        "timeoutSeconds": timeout_sec,
        "tokenProvided": bool(token),
        "openapiTokenProvided": bool(openapi_token),
        "biTokenProvided": bool(bi_token),
        "scenarios": {k: SCENARIOS[k] for k in selected},
        "note": "Dry-run only. No HTTP requests were sent; execute with --duration-sec 300 against ARM64 target environment for official PG-081~083 steady-state evidence.",
    }
    print(json.dumps(plan, ensure_ascii=False, indent=2))
    if output_json:
        with open(output_json, "w", encoding="utf-8") as fh:
            json.dump(plan, fh, ensure_ascii=False, indent=2)
    sys.exit(0)

ssl_ctx = ssl._create_unverified_context() if insecure_tls else ssl.create_default_context()


def resolve_token(scope):
    if scope == "openapi":
        return openapi_token
    if scope == "bi":
        return bi_token
    return token or bi_token or openapi_token


def percentile(sorted_vals, pct):
    if not sorted_vals:
        return 0.0
    idx = max(0, min(len(sorted_vals) - 1, math.ceil(pct / 100.0 * len(sorted_vals)) - 1))
    return round(sorted_vals[idx], 2)


def open_connection(origin):
    target_scheme, target_host, target_port = origin
    if target_scheme == "https":
        conn = http.client.HTTPSConnection(target_host, target_port, timeout=timeout_sec, context=ssl_ctx)
    else:
        conn = http.client.HTTPConnection(target_host, target_port, timeout=timeout_sec)
    conn.connect()
    try:
        if conn.sock is not None:
            conn.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    except Exception:
        pass
    return conn


def close_quietly(conn):
    if conn is not None:
        try:
            conn.close()
        except Exception:
            pass


def execute_request(connections, target):
    scope = target["tokenScope"]
    target_scheme, target_host, target_port, base_path_prefix = targets_by_scope[scope]
    origin = (target_scheme, target_host, target_port)
    path = base_path_prefix + target["path"]
    headers = {"Accept": "application/json", "Connection": "keep-alive"}
    tok = resolve_token(scope)
    if tok:
        headers["Authorization"] = f"Bearer {tok}"
    data = None
    if target["body"] is not None:
        data = target["body"].encode("utf-8")
        headers["Content-Type"] = "application/json"

    t0 = time.perf_counter()
    for attempt in range(2):
        conn = connections.get(origin)
        reused = conn is not None
        try:
            if not reused:
                conn = open_connection(origin)
                connections[origin] = conn
            conn.request(target["method"], path, body=data, headers=headers)
            resp = conn.getresponse()
            resp.read()
            elapsed_ms = (time.perf_counter() - t0) * 1000.0
            status = resp.status
            if (resp.getheader("Connection") or "").lower() == "close":
                close_quietly(connections.pop(origin, None))
            err = None if 200 <= status < 300 else f"HTTP_{status}"
            return target["name"], target.get("category", "general"), status, elapsed_ms, err
        except (http.client.RemoteDisconnected, http.client.BadStatusLine, ConnectionResetError, BrokenPipeError) as exc:
            close_quietly(connections.pop(origin, None))
            if reused and attempt == 0:
                continue
            elapsed_ms = (time.perf_counter() - t0) * 1000.0
            return target["name"], target.get("category", "general"), 0, elapsed_ms, type(exc).__name__
        except Exception as exc:
            close_quietly(connections.pop(origin, None))
            elapsed_ms = (time.perf_counter() - t0) * 1000.0
            return target["name"], target.get("category", "general"), 0, elapsed_ms, type(exc).__name__


def run_warmup(targets):
    if warmup_sec <= 0:
        return 0
    deadline = time.perf_counter() + warmup_sec
    n_targets = len(targets)

    def warmup_worker(worker_idx):
        connections = {}
        sent = 0
        idx = worker_idx
        try:
            while time.perf_counter() < deadline:
                execute_request(connections, targets[idx % n_targets])
                idx += 1
                sent += 1
        finally:
            for conn in connections.values():
                close_quietly(conn)
        return sent

    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        futs = [pool.submit(warmup_worker, i) for i in range(concurrency)]
        return sum(f.result() for f in futs)


def run_scenario_load(targets):
    n_targets = len(targets)
    if duration_sec > 0:
        t_start = time.perf_counter()
        deadline = t_start + duration_sec

        def duration_worker(worker_idx):
            connections = {}
            out = []
            idx = worker_idx
            try:
                while time.perf_counter() < deadline:
                    out.append(execute_request(connections, targets[idx % n_targets]))
                    idx += 1
            finally:
                for conn in connections.values():
                    close_quietly(conn)
            return out

        with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
            futs = [pool.submit(duration_worker, i) for i in range(concurrency)]
            records = []
            for f in futs:
                records.extend(f.result())
        total_sec = max(time.perf_counter() - t_start, 1e-6)
        return records, total_sec

    # Request-count mode (duration_sec == 0)
    counter_lock = threading.Lock()
    next_index = [0]
    t_start = time.perf_counter()

    def count_worker():
        connections = {}
        out = []
        try:
            while True:
                with counter_lock:
                    if next_index[0] >= requests_total:
                        break
                    idx = next_index[0]
                    next_index[0] += 1
                out.append(execute_request(connections, targets[idx % n_targets]))
        finally:
            for conn in connections.values():
                close_quietly(conn)
        return out

    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        futs = [pool.submit(count_worker) for _ in range(concurrency)]
        records = []
        for f in futs:
            records.extend(f.result())
    total_sec = max(time.perf_counter() - t_start, 1e-6)
    return records, total_sec


report = {
    "mode": "LIVE_EXECUTION",
    "executedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
    "baseUrl": base_url,
    "targetBaseUrls": active_base_urls,
    "screenId": screen_id,
    "databaseId": database_id,
    "executionMode": "DURATION" if duration_sec > 0 else "REQUEST_COUNT",
    "concurrency": concurrency,
    "requestsPerScenario": requests_total if duration_sec == 0 else None,
    "configuredDurationSeconds": duration_sec,
    "warmupSeconds": warmup_sec,
    "minSteadyDurationSeconds": min_steady_sec,
    "openapiTokenProvided": bool(openapi_token),
    "biTokenProvided": bool(bi_token),
    "results": {},
    "protocolGateSummary": {},
}

overall_pass = True

for name in selected:
    spec = SCENARIOS[name]
    targets = spec["targets"]
    warmup_requests = run_warmup(targets)
    records, total_sec = run_scenario_load(targets)

    status_counts = {}
    latencies = []
    errors = 0
    per_target_latencies = {t["name"]: [] for t in targets}
    per_target_errors = {t["name"]: 0 for t in targets}
    per_target_category = {t["name"]: t.get("category", "general") for t in targets}
    category_latencies = {}

    for tname, cat, code, ms, _err in records:
        key = str(code)
        status_counts[key] = status_counts.get(key, 0) + 1
        latencies.append(ms)
        per_target_latencies[tname].append(ms)
        category_latencies.setdefault(cat, []).append(ms)
        if code < 200 or code >= 300:
            errors += 1
            per_target_errors[tname] += 1

    actual_requests = len(latencies)
    latencies.sort()
    qps = round(actual_requests / total_sec, 2) if actual_requests else 0.0
    err_rate = round(errors * 100.0 / actual_requests, 2) if actual_requests else 100.0
    p50 = percentile(latencies, 50)
    p95 = percentile(latencies, 95)
    p99 = percentile(latencies, 99)
    max_ms = round(latencies[-1], 2) if latencies else 0.0
    steady_window_met = total_sec >= min_steady_sec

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
            "operator": "<",
            "pass": err_rate < th["maxErrorRatePct"],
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
    if "minSteadyDurationSec" in th:
        checks["minSteadyDurationSec"] = {
            "actual": round(total_sec, 3),
            "threshold": th["minSteadyDurationSec"],
            "steadyWindowMet": steady_window_met,
            "pass": steady_window_met,
        }

    passed = all(item["pass"] for item in checks.values())
    if not passed:
        overall_pass = False

    report["results"][name] = {
        "protocolRef": spec["protocolRef"],
        "executionMode": "DURATION" if duration_sec > 0 else "REQUEST_COUNT",
        "warmupSeconds": warmup_sec,
        "warmupRequests": warmup_requests,
        "totalRequests": actual_requests,
        "durationSeconds": round(total_sec, 3),
        "steadyWindowRequiredSeconds": min_steady_sec,
        "steadyWindowMet": steady_window_met,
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

# Explicit protocol sub-metric gate summary (PG-082 & PG-083 / GAP-45)
if "bi" in report["results"]:
    bi_checks = report["results"]["bi"]["thresholdChecks"]
    report["protocolGateSummary"]["singleTableQueryP95Ms"] = bi_checks["maxSingleTableP95Ms"]
    report["protocolGateSummary"]["complexBiQueryP95Ms"] = bi_checks["maxComplexP95Ms"]
if "mixed_core" in report["results"]:
    mc = report["results"]["mixed_core"]
    mc_steady = mc["durationSeconds"] >= min_steady_sec
    mc_pass = (mc["qps"] >= min_qps) and (mc["errorRatePct"] < max_error_rate_pct) and mc_steady
    report["protocolGateSummary"]["mixedCoreThroughputQps"] = {
        "actual": mc["qps"],
        "threshold": min_qps,
        "durationSeconds": mc["durationSeconds"],
        "requiredDurationSeconds": min_steady_sec,
        "steadyWindowMet": mc_steady,
        "errorRatePct": mc["errorRatePct"],
        "maxErrorRatePctExclusive": max_error_rate_pct,
        "pass": mc_pass,
    }
if "openapi" in report["results"]:
    oa = report["results"]["openapi"]
    oa_steady = oa["durationSeconds"] >= min_steady_sec
    oa_pass = (oa["qps"] >= min_qps) and (oa["errorRatePct"] < max_error_rate_pct) and oa_steady
    report["protocolGateSummary"]["concurrentThroughputQps"] = {
        "actual": oa["qps"],
        "threshold": min_qps,
        "durationSeconds": oa["durationSeconds"],
        "requiredDurationSeconds": min_steady_sec,
        "steadyWindowMet": oa_steady,
        "errorRatePct": oa["errorRatePct"],
        "maxErrorRatePctExclusive": max_error_rate_pct,
        "pass": oa_pass,
    }

if any(not item["pass"] for item in report["protocolGateSummary"].values()):
    overall_pass = False

report["overallVerdict"] = "PASS" if overall_pass else "FAIL"
print(json.dumps(report, ensure_ascii=False, indent=2))
if output_json:
    with open(output_json, "w", encoding="utf-8") as fh:
        json.dump(report, fh, ensure_ascii=False, indent=2)

sys.exit(0 if overall_pass else 1)
PY
