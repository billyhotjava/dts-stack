#!/usr/bin/env bash
# ==============================================================================
# 用友 ERP (YonBIP/NCC OPM) 现场接口全链路只读排查脚本（零第三方依赖、全脱敏）
#
# 功能：
#   1. 静态核验 OPM 登录/业务签名格式、URL 编码 client_secret 格式与本地代理变量
#   2. 探测 DNS / TCP / TLS 连通性与延迟
#   3. 1:1 复刻 DTS ApiHttpEngine 发起 OPM 取令牌请求，核查 expires_in 单位与令牌结构
#   4. 1:1 复刻 DTS ApiHttpEngine 发起业务只读查询，脱敏展示响应头与顶层 JSON 包壳
#   5. 逐行复刻 DTS ApiHttpEngine.validateResponsePolicy + businessFailureMessage，
#      精准判定为何报错 "API 返回业务失败，成功标识与配置不符"
#   6. 失败时自动执行只读对照测试（去掉 repeat_check / 去掉 ucg_flag），排除防重拦截
#   7. 自动输出可直接发给研发的脱敏诊断报告文件（绝不记录密钥、令牌、签名或业务明细）
#
# 用法：
#   ./diagnose_erp_opm.sh --env ./erp-diagnose.env
#   ./diagnose_erp_opm.sh --check-dts-only
#   ./diagnose_erp_opm.sh --help
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"

usage() {
  cat <<'USAGE'
用友 ERP (YonBIP/NCC OPM) 现场接口排查脚本

用法：
  ./diagnose_erp_opm.sh --env ./erp-diagnose.env [覆盖选项...]
  ./diagnose_erp_opm.sh --check-dts-only
  ./diagnose_erp_opm.sh \
      --base-url http://10.x.x.x:8081 \
      --biz-center S001 \
      --client-id BI \
      --login-sig <64位登录签名> \
      --biz-sig <64位业务签名>

常用选项：
  --env <文件>             从配置文件加载参数（推荐，参考 erp-diagnose.env.example）
  --check-dts-only         仅执行本机 DTS dts-ingestion 镜像/字节码/数据源配置自检
  --base-url <URL>         ERP 基础地址，例如 http://10.x.x.x:8081
  --biz-center <编码>      账套编码，例如 S001
  --client-id <编码>       应用编码，例如 BI
  --login-sig <HEX64>      登录签名（64位十六进制）
  --biz-sig <HEX64>        业务请求签名（64位十六进制）
  --login-url <相对路径>   自定义登录相对路径（含 {{secrets.password}} 占位符）
  --path <相对路径>        业务接口路径（默认 /nccloud/api/pim/bi/queryData）
  --method <HTTP方法>      业务接口方法（默认 POST）
  --body <请求体原文>      业务接口请求体原文（默认 {}）
  --token-header <名称>    令牌请求头名称（默认 access_token）
  --ca-file <PEM路径>      HTTPS 自签根证书路径
  --insecure               临时跳过 HTTPS 证书校验（仅排查阶段）
  --timeout <秒>           单次请求超时秒数（默认 15）
  --no-compare             关闭失败时的只读对照测试（repeat_check / ucg_flag）
  --output <报告路径>      指定脱敏诊断报告输出路径
  -h, --help               显示本帮助
USAGE
}

ENV_FILE=""
CHECK_DTS_ONLY="false"
REPORT_FILE=""

# CLI overrides (take precedence over --env)
CLI_BASE_URL=""
CLI_BIZ_CENTER=""
CLI_CLIENT_ID=""
CLI_LOGIN_SIG=""
CLI_BIZ_SIG=""
CLI_LOGIN_URL=""
CLI_PATH=""
CLI_METHOD=""
CLI_BODY=""
CLI_TOKEN_HEADER=""
CLI_CA_FILE=""
CLI_INSECURE=""
CLI_TIMEOUT=""
CLI_COMPARE=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --env) ENV_FILE="${2:-}"; shift 2 ;;
    --check-dts-only) CHECK_DTS_ONLY="true"; shift ;;
    --base-url) CLI_BASE_URL="${2:-}"; shift 2 ;;
    --biz-center) CLI_BIZ_CENTER="${2:-}"; shift 2 ;;
    --client-id) CLI_CLIENT_ID="${2:-}"; shift 2 ;;
    --login-sig) CLI_LOGIN_SIG="${2:-}"; shift 2 ;;
    --biz-sig) CLI_BIZ_SIG="${2:-}"; shift 2 ;;
    --login-url) CLI_LOGIN_URL="${2:-}"; shift 2 ;;
    --path) CLI_PATH="${2:-}"; shift 2 ;;
    --method) CLI_METHOD="${2:-}"; shift 2 ;;
    --body) CLI_BODY="${2:-}"; shift 2 ;;
    --token-header) CLI_TOKEN_HEADER="${2:-}"; shift 2 ;;
    --ca-file) CLI_CA_FILE="${2:-}"; shift 2 ;;
    --insecure) CLI_INSECURE="true"; shift ;;
    --timeout) CLI_TIMEOUT="${2:-}"; shift 2 ;;
    --no-compare) CLI_COMPARE="false"; shift ;;
    --output) REPORT_FILE="${2:-}"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "未知参数: $1（使用 --help 查看用法）" >&2; exit 2 ;;
  esac
done

if [[ "$CHECK_DTS_ONLY" == "true" ]]; then
  if [[ -x "${SCRIPT_DIR}/check_dts_ingestion_env.sh" ]]; then
    exec "${SCRIPT_DIR}/check_dts_ingestion_env.sh" "${REPORT_FILE:-./dts-ingestion-env-check-$(date +%Y%m%d-%H%M%S).txt}"
  else
    echo "未找到 ${SCRIPT_DIR}/check_dts_ingestion_env.sh" >&2
    exit 1
  fi
fi

if ! command -v python3 >/dev/null 2>&1; then
  echo "错误：本机未安装 python3，无法执行诊断脚本。" >&2
  exit 1
fi

if [[ -n "$ENV_FILE" ]]; then
  if [[ ! -f "$ENV_FILE" ]]; then
    echo "错误：配置文件不存在: $ENV_FILE" >&2
    exit 1
  fi
  # shellcheck disable=SC1090
  source "$ENV_FILE"
fi

# Apply defaults & CLI overrides
ERP_BASE_URL="${CLI_BASE_URL:-${ERP_BASE_URL:-}}"
ERP_BIZ_CENTER="${CLI_BIZ_CENTER:-${ERP_BIZ_CENTER:-S001}}"
ERP_CLIENT_ID="${CLI_CLIENT_ID:-${ERP_CLIENT_ID:-}}"
ERP_ENCRYPTED_CLIENT_SECRET="${ERP_ENCRYPTED_CLIENT_SECRET:-}"
ERP_LOGIN_SIGNATURE="${CLI_LOGIN_SIG:-${ERP_LOGIN_SIGNATURE:-}}"
ERP_BIZ_SIGNATURE="${CLI_BIZ_SIG:-${ERP_BIZ_SIGNATURE:-}}"
ERP_LOGIN_URL="${CLI_LOGIN_URL:-${ERP_LOGIN_URL:-}}"

ERP_RESOURCE_PATH="${CLI_PATH:-${ERP_RESOURCE_PATH:-/nccloud/api/pim/bi/queryData}}"
ERP_RESOURCE_METHOD="${CLI_METHOD:-${ERP_RESOURCE_METHOD:-POST}}"
if [[ -n "$CLI_BODY" ]]; then
  ERP_REQUEST_BODY="$CLI_BODY"
elif [[ -z "${ERP_REQUEST_BODY+x}" || -z "$ERP_REQUEST_BODY" ]]; then
  ERP_REQUEST_BODY="{}"
fi

ERP_TOKEN_HEADER_NAME="${CLI_TOKEN_HEADER:-${ERP_TOKEN_HEADER_NAME:-access_token}}"
ERP_REPEAT_CHECK="${ERP_REPEAT_CHECK:-Y}"
ERP_UCG_FLAG="${ERP_UCG_FLAG:-y}"
ERP_CONTENT_TYPE="${ERP_CONTENT_TYPE:-application/json;charset=utf-8}"

ERP_TOKEN_PATH="${ERP_TOKEN_PATH:-data.access_token}"
ERP_EXPIRES_IN_PATH="${ERP_EXPIRES_IN_PATH:-data.expires_in}"

ERP_SUCCESS_PATH="${ERP_SUCCESS_PATH:-success}"
ERP_SUCCESS_VALUE="${ERP_SUCCESS_VALUE:-true}"
ERP_CODE_PATH="${ERP_CODE_PATH:-code}"
ERP_SUCCESS_CODE="${ERP_SUCCESS_CODE:-1000000000}"
ERP_TOTAL_PATH="${ERP_TOTAL_PATH:-data.total}"
ERP_RECORD_PATH="${ERP_RECORD_PATH:-data.datas}"

ERP_TIMEOUT_SECONDS="${CLI_TIMEOUT:-${ERP_TIMEOUT_SECONDS:-15}}"
ERP_CA_FILE="${CLI_CA_FILE:-${ERP_CA_FILE:-}}"
ERP_INSECURE_TLS="${CLI_INSECURE:-${ERP_INSECURE_TLS:-false}}"
ERP_COMPARE_VARIANTS="${CLI_COMPARE:-${ERP_COMPARE_VARIANTS:-true}}"

if [[ -z "$ERP_BASE_URL" ]]; then
  echo "错误：必须提供 ERP_BASE_URL（通过 --env 或 --base-url）。使用 --help 查看用法。" >&2
  exit 2
fi

# Prompt securely without echo if encrypted client_secret is needed and missing
NEEDS_SECRET="true"
if [[ -n "$ERP_LOGIN_URL" && "$ERP_LOGIN_URL" != *"{{secrets.password}}"* ]]; then
  NEEDS_SECRET="false"
fi
if [[ "$NEEDS_SECRET" == "true" && -z "$ERP_ENCRYPTED_CLIENT_SECRET" ]]; then
  if [[ -t 0 ]]; then
    read -r -s -p "请输入已 RSA 加密并 URL 编码的 client_secret（输入不回显）: " ERP_ENCRYPTED_CLIENT_SECRET
    echo ""
  else
    echo "错误：未提供 ERP_ENCRYPTED_CLIENT_SECRET 且当前非交互终端。" >&2
    exit 2
  fi
fi

if [[ -z "$REPORT_FILE" ]]; then
  REPORT_FILE="./erp-diagnose-report-$(date +%Y%m%d-%H%M%S).txt"
fi

# Pass all parameters via environment variables to Python so secrets NEVER appear in ps command line.
export ERP_BASE_URL ERP_BIZ_CENTER ERP_CLIENT_ID ERP_ENCRYPTED_CLIENT_SECRET
export ERP_LOGIN_SIGNATURE ERP_BIZ_SIGNATURE ERP_LOGIN_URL
export ERP_RESOURCE_PATH ERP_RESOURCE_METHOD ERP_REQUEST_BODY
export ERP_TOKEN_HEADER_NAME ERP_REPEAT_CHECK ERP_UCG_FLAG ERP_CONTENT_TYPE
export ERP_TOKEN_PATH ERP_EXPIRES_IN_PATH
export ERP_SUCCESS_PATH ERP_SUCCESS_VALUE ERP_CODE_PATH ERP_SUCCESS_CODE ERP_TOTAL_PATH ERP_RECORD_PATH
export ERP_TIMEOUT_SECONDS ERP_CA_FILE ERP_INSECURE_TLS ERP_COMPARE_VARIANTS
export ERP_REPORT_FILE="$REPORT_FILE"

python3 - <<'PY' | tee "$REPORT_FILE"
import base64
import datetime
import hashlib
import http.client
import ipaddress
import json
import os
import platform
import re
import socket
import ssl
import subprocess
import sys
import time
import urllib.parse

# Exact patterns copied from DTS ApiHttpEngine.java
ENCODED_QUERY_VALUE = re.compile(r"^(?:[A-Za-z0-9._~-]|%[0-9A-Fa-f]{2})+$")
OPM_SIGNATURE = re.compile(r"^[0-9a-fA-F]{64}$")
DECIMAL_BUSINESS_CODE = re.compile(r"^[0-9]{1,12}$")
TOKEN_EXPIRED_MESSAGE = re.compile(
    r"(?i)(?:token|令牌).{0,16}(?:失效|过期|无效|已超时|重新获取|expired|invalid|revoked|unauthorized)"
    r"|(?:invalid|expired|revoked).{0,16}(?:access[_-]?token|token)"
)
TOKEN_EXPIRED_CODE = re.compile(r"(?i)^(?:401|TOKEN[_-]?(?:EXPIRED|INVALID)|(?:INVALID|EXPIRED)[_-]?TOKEN)$")
DIAGNOSTIC_MESSAGE_FIELDS = ("message", "msg", "errorMessage", "errMsg", "error_description", "error", "des", "detail", "reason")
SAFE_TOP_LEVEL_KEYS = {
    "success", "code", "status", "flag", "ok", "result", "errorCode", "errcode",
    "message", "msg", "errorMessage", "errMsg", "error_description", "error", "des", "detail", "reason",
    "timestamp", "traceId", "requestId", "path"
}
SAFE_RESPONSE_HEADERS = {
    "server", "via", "x-powered-by", "content-type", "content-length", "transfer-encoding",
    "content-encoding", "location", "date", "x-request-id", "x-trace-id", "www-authenticate", "connection"
}
MAX_TOKEN_TTL_SECONDS = 24 * 3600
EPOCH_SECONDS_THRESHOLD = 1_000_000_000
EPOCH_MILLIS_THRESHOLD = 1_000_000_000_000


def env(name: str, default: str = "") -> str:
    return os.environ.get(name, default).strip()


def env_raw(name: str, default: str = "") -> str:
    # Preserve exact raw bytes/whitespace for request body!
    return os.environ.get(name, default)


def json_path_read(root, path: str):
    """Exact mirror of DTS JsonPathLite.read(root, path)."""
    if root is None or not path or not path.strip():
        return (False, None)
    norm = path.strip()
    if norm.startswith("$."):
        norm = norm[2:]
    elif norm.startswith("."):
        norm = norm[1:]
    elif norm == "$":
        return (True, root)
    cur = root
    for seg in norm.split("."):
        if not seg:
            continue
        if isinstance(cur, dict) and seg in cur:
            cur = cur[seg]
        else:
            return (False, None)
    return (True, cur)


def type_label(val) -> str:
    if val is None:
        return "null"
    if isinstance(val, bool):
        return f"boolean({str(val).lower()})"
    if isinstance(val, int):
        return f"integer({val})"
    if isinstance(val, float):
        return f"number({val})"
    if isinstance(val, str):
        return f"string(len={len(val)})"
    if isinstance(val, list):
        return f"array(len={len(val)})"
    if isinstance(val, dict):
        return f"object(keys={list(val.keys())[:15]})"
    return type(val).__name__


def sanitize_envelope(obj, depth=0):
    """Build a strictly redacted structural preview safe to share with R&D."""
    if depth >= 3:
        return f"<{type_label(obj)}>"
    if isinstance(obj, dict):
        out = {}
        for k, v in obj.items():
            kl = str(k).lower()
            if any(s in kl for s in ("token", "secret", "password", "signature", "pubkey", "credential")):
                out[k] = f"***REDACTED({type_label(v)})***"
            elif k in SAFE_TOP_LEVEL_KEYS:
                if isinstance(v, str) and len(v) > 240:
                    out[k] = v[:240] + f"...(truncated,total_len={len(v)})"
                else:
                    out[k] = v
            elif k == "errorStack":
                out[k] = f"***OMITTED(len={len(v)})***" if isinstance(v, str) else v
            elif isinstance(v, list):
                sample_keys = list(v[0].keys())[:20] if v and isinstance(v[0], dict) else []
                out[k] = f"<ARRAY len={len(v)}" + (f", first_item_keys={sample_keys}>" if sample_keys else ">")
            elif isinstance(v, dict):
                out[k] = sanitize_envelope(v, depth + 1)
            elif k in ("total", "page", "pageSize", "pages", "count", "expires_in", "expiresIn"):
                out[k] = v
            else:
                out[k] = f"<{type_label(v)}>"
        return out
    if isinstance(obj, list):
        sample_keys = list(obj[0].keys())[:20] if obj and isinstance(obj[0], dict) else []
        return f"<ARRAY len={len(obj)}" + (f", first_item_keys={sample_keys}>" if sample_keys else ">")
    if isinstance(obj, str):
        return f"<STRING len={len(obj)}>"
    return obj


def is_top_level_field(path: str, field: str) -> bool:
    val = (path or "").strip()
    return val in (field, f"$.{field}", f".{field}")


def has_token_expired_hint(root) -> bool:
    if not isinstance(root, dict):
        return False
    for f in ("message", "msg", "errorMessage", "errMsg", "error_description"):
        v = root.get(f)
        if isinstance(v, str) and len(v) <= 512 and TOKEN_EXPIRED_MESSAGE.search(v):
            return True
    for cf in ("code", "errorCode"):
        v = root.get(cf)
        if isinstance(v, (str, int)) and not isinstance(v, bool):
            s = str(v).strip()
            if len(s) <= 64 and TOKEN_EXPIRED_CODE.match(s):
                return True
    return False


def business_failure_message(root, policy: dict, check: str) -> str:
    """Exact mirror of DTS ApiHttpEngine.businessFailureMessage()."""
    msg = f"API 返回业务失败，{check}与配置不符"
    if not is_top_level_field(policy.get("successPath", ""), "success") or not is_top_level_field(policy.get("codePath", ""), "code"):
        return msg
    ok_s, s_val = json_path_read(root, "success")
    if ok_s and isinstance(s_val, bool):
        msg += f"，success 为布尔值 {str(s_val).lower()}"
    elif ok_s and isinstance(s_val, str) and s_val in ("true", "false"):
        msg += f"，success 为字符串 \"{s_val}\""
    ok_c, c_val = json_path_read(root, "code")
    if ok_c and isinstance(c_val, (str, int)) and not isinstance(c_val, bool) and DECIMAL_BUSINESS_CODE.match(str(c_val)):
        msg += f"，code={c_val}"
    return msg


def parse_json_strict(raw_bytes: bytes):
    """Mirror Jackson FAIL_ON_TRAILING_TOKENS strict JSON parsing."""
    text = raw_bytes.decode("utf-8", errors="replace")
    decoder = json.JSONDecoder()
    stripped = text.lstrip("\ufeff \t\r\n")
    if not stripped:
        return None, "响应体为空"
    try:
        obj, end = decoder.raw_decode(stripped)
        trailing = stripped[end:].strip()
        if trailing:
            return None, f"JSON 后存在多余尾随内容（trailing tokens, len={len(trailing)}）"
        return obj, None
    except Exception as ex:
        return None, f"不是合法 JSON: {ex}"


def http_request_no_redirect(base_url: str, path_and_query: str, method: str, headers: dict, body_bytes: bytes, timeout: float, ca_file: str, insecure: bool):
    parsed = urllib.parse.urlsplit(base_url)
    scheme = parsed.scheme.lower()
    host = parsed.hostname
    port = parsed.port or (443 if scheme == "https" else 80)
    base_path = parsed.path.rstrip("/")
    rel = path_and_query if path_and_query.startswith("/") else "/" + path_and_query
    target = base_path + rel

    t0 = time.monotonic()
    conn = None
    try:
        if scheme == "https":
            if insecure:
                ctx = ssl._create_unverified_context()
            elif ca_file:
                ctx = ssl.create_default_context(cafile=ca_file)
            else:
                ctx = ssl.create_default_context()
            conn = http.client.HTTPSConnection(host, port, timeout=timeout, context=ctx)
        else:
            conn = http.client.HTTPConnection(host, port, timeout=timeout)
        conn.request(method, target, body=body_bytes, headers=headers)
        resp = conn.getresponse()
        data = resp.read()
        elapsed_ms = int((time.monotonic() - t0) * 1000)
        resp_headers = {k.lower(): v for k, v in resp.getheaders()}
        return {
            "ok": True,
            "status": resp.status,
            "reason": resp.reason,
            "elapsed_ms": elapsed_ms,
            "headers": resp_headers,
            "body": data,
        }
    except Exception as ex:
        elapsed_ms = int((time.monotonic() - t0) * 1000)
        return {
            "ok": False,
            "elapsed_ms": elapsed_ms,
            "error_type": type(ex).__name__,
            "error": str(ex),
        }
    finally:
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass


def explain_expires_in(raw):
    if raw is None:
        return "缺失（DTS 默认缓存 30 分钟）"
    val = None
    if isinstance(raw, (int, float)) and not isinstance(raw, bool):
        val = int(raw)
    elif isinstance(raw, str) and raw.strip().isdigit():
        val = int(raw.strip())
    if val is None:
        return f"非数字值（{type_label(raw)}），DTS 回退默认 30 分钟"
    if val >= EPOCH_MILLIS_THRESHOLD:
        dt = datetime.datetime.fromtimestamp(val / 1000.0, tz=datetime.timezone.utc).isoformat()
        return f"原始值={val}（疑似毫秒级 Unix 时间戳 -> {dt}；老版 1201 镜像会误当秒缓存几万年，1203 新镜像已修复）"
    if val >= EPOCH_SECONDS_THRESHOLD:
        dt = datetime.datetime.fromtimestamp(val, tz=datetime.timezone.utc).isoformat()
        return f"原始值={val}（疑似秒级 Unix 时间戳 -> {dt}；老版 1201 镜像会误当秒缓存几十年，1203 新镜像已修复）"
    if val > MAX_TOKEN_TTL_SECONDS:
        return f"原始值={val}（>86400，疑似毫秒级 TTL -> 约 {val/1000.0:.1f} 秒；老版 1201 镜像会误当秒缓存 {val/86400:.1f} 天，1203 新镜像已修复）"
    return f"原始值={val} 秒（约 {val/60.0:.1f} 分钟，标准秒级 TTL）"


def looks_like_ciphertext(text: str) -> bool:
    s = text.strip().strip('"')
    if len(s) < 32:
        return False
    if re.fullmatch(r"[A-Za-z0-9+/=_-]+", s):
        return True
    return False


def simulate_dts_check(root, raw_bytes: bytes, status: int, policy: dict, record_path: str):
    """Exact simulation of DTS ApiHttpEngine.extractCheckedResponse + validateResponsePolicy."""
    steps = []
    if status < 200 or status >= 300:
        return "DIAG_HTTP_NON_2XX", f"HTTP 状态码 {status} 不在 2xx 范围", steps

    if root is None:
        text_preview = raw_bytes[:300].decode("utf-8", errors="replace").strip()
        if text_preview.lower().startswith(("<html", "<!doctype", "<head", "<body")):
            return "DIAG_NON_JSON_HTML", "响应体是 HTML 页面而非 JSON（常见于网关/登录跳转/错误页）", steps
        return "DIAG_NON_JSON_RESPONSE", "响应体不是合法 JSON", steps

    if not isinstance(root, dict):
        if isinstance(root, str) and looks_like_ciphertext(root):
            return "DIAG_ENCRYPTED_OR_STRING_RESPONSE", "响应体是单个 JSON 字符串且疑似加密密文（OPM 可能开启了 L1/L2 加密，DTS 仅支持 L0 明文）", steps
        return "DIAG_ROOT_NOT_OBJECT", f"响应体顶层不是 JSON 对象，而是 {type_label(root)}", steps

    token_hint = has_token_expired_hint(root)
    steps.append(f"hasTokenExpiredHint(root) = {token_hint}")

    # 1. Check successPath / successValue
    s_path = policy["successPath"]
    s_expected_raw = policy["successValue"]
    # Exact mirror of frontend accessPlanPayload.ts:169
    s_expected = True if s_expected_raw == "true" else (False if s_expected_raw == "false" else s_expected_raw)
    s_exists, s_actual = json_path_read(root, s_path)
    if isinstance(s_expected, bool):
        s_match = s_exists and isinstance(s_actual, bool) and (s_actual is s_expected)
    else:
        s_match = s_exists and isinstance(s_actual, (str, int, float)) and (not isinstance(s_actual, bool)) and str(s_actual) == str(s_expected)
    steps.append(f"校验1 [successPath={s_path}]: 期望={type_label(s_expected)}, 实际存在={s_exists}, 实际值={type_label(s_actual)} -> {'PASS' if s_match else 'FAIL'}")

    if not s_match:
        exact_dts_msg = business_failure_message(root, policy, "成功标识")
        steps.append(f"DTS 实际抛出错误文案模拟: \"{exact_dts_msg}\"")
        if not s_exists:
            if any(isinstance(root.get(k), str) and looks_like_ciphertext(root.get(k)) for k in ("data", "result", "body", "ciphertext")):
                return "DIAG_ENCRYPTED_OR_STRING_RESPONSE", "顶层缺少 success 字段且响应含疑似加密密文，高度怀疑 OPM 开启了 L1/L2 响应加密（需改为 L0 明文）", steps
            return "DIAG_MISSING_TOP_LEVEL_SUCCESS", f"响应 JSON 顶层根本不存在 '{s_path}' 字段（当前顶层键={list(root.keys())}），与现场报错无 success/code 后缀现象完全吻合", steps
        if isinstance(s_actual, str) and s_actual.lower() == "true":
            return "DIAG_SUCCESS_IS_STRING_TRUE", "响应中 success 是字符串 \"true\" 而非布尔值 true（严格类型不匹配）", steps
        if isinstance(s_actual, bool) and s_actual is False:
            return "DIAG_SUCCESS_FALSE_BIZ_ERROR", "用友 ERP 明确返回了业务失败 success=false（请查看下方 code / message 定位原因）", steps
        return "DIAG_SUCCESS_VALUE_MISMATCH", f"响应中 {s_path}={type_label(s_actual)} 与期望 {type_label(s_expected)} 不符", steps

    # 2. Check codePath / successCode
    c_path = policy["codePath"]
    c_expected = str(policy["successCode"])
    c_exists, c_actual = json_path_read(root, c_path)
    c_match = c_exists and isinstance(c_actual, (str, int, float)) and (not isinstance(c_actual, bool)) and str(c_actual) == c_expected
    steps.append(f"校验2 [codePath={c_path}]: 期望=\"{c_expected}\", 实际存在={c_exists}, 实际值={type_label(c_actual)} -> {'PASS' if c_match else 'FAIL'}")
    if not c_match:
        exact_dts_msg = business_failure_message(root, policy, "业务状态码")
        steps.append(f"DTS 实际抛出错误文案模拟: \"{exact_dts_msg}\"")
        return "DIAG_CODE_MISMATCH", f"业务状态码不符（期望 {c_expected}，实际 {c_actual!r}）", steps

    # 3. Check totalPath
    t_path = policy["totalPath"]
    t_exists, t_actual = json_path_read(root, t_path)
    t_match = t_exists and isinstance(t_actual, int) and (not isinstance(t_actual, bool)) and t_actual >= 0
    steps.append(f"校验3 [totalPath={t_path}]: 期望=非负整数, 实际存在={t_exists}, 实际值={type_label(t_actual)} -> {'PASS' if t_match else 'FAIL'}")
    if not t_match:
        return "DIAG_TOTAL_INVALID", f"记录总数路径 {t_path} 不是非负整数（实际={type_label(t_actual)}）", steps

    # 4. Check recordPath
    r_exists, r_actual = json_path_read(root, record_path)
    r_match = r_exists and isinstance(r_actual, list)
    steps.append(f"校验4 [recordPath={record_path}]: 期望=JSON数组, 实际存在={r_exists}, 实际值={type_label(r_actual)} -> {'PASS' if r_match else 'FAIL'}")
    if not r_match:
        return "DIAG_RECORD_PATH_NOT_ARRAY", f"记录路径 {record_path} 不是 JSON 数组（实际={type_label(r_actual)}）", steps

    # 5. Check snapshot completeness len(rows) == total
    count_match = len(r_actual) == t_actual
    steps.append(f"校验5 [快照行数一致]: len({record_path})={len(r_actual)} vs {t_path}={t_actual} -> {'PASS' if count_match else 'FAIL'}")
    if not count_match:
        return "DIAG_SNAPSHOT_COUNT_MISMATCH", f"快照实际行数({len(r_actual)})与声明总数({t_actual})不一致", steps

    return "PASS_ALL_CHECKS", f"全部 5 项 DTS 响应与快照校验通过！共返回 {len(r_actual)} 条记录。", steps


def print_remediation(code: str, headers: dict, root, variant_notes: list):
    print("\n[6] 根因判定与现场处理建议")
    print(f"  判定码: {code}")
    server_hdr = headers.get("server", "")
    if "nginx" in server_hdr.lower():
        print(f"  [代理提示] 检测到响应头 Server: {server_hdr}！请务必核查 Nginx 是否配置了 `underscores_in_headers on;`（否则 access_token / client_id / repeat_check / ucg_flag 会被 Nginx 静默丢弃）。")
    if variant_notes:
        print("  [对照测试发现]")
        for note in variant_notes:
            print(f"    - {note}")

    advice = {
        "PASS_ALL_CHECKS": [
            "直接按当前参数调用 ERP 已 100% 通过 DTS 全部响应校验！",
            "如果 DTS 页面里依然报失败，请逐字核对 DTS 界面中的配置与本次 .env 参数的差异：",
            "  1) DTS 连接管理里的默认请求头（client_id / signature / repeat_check / ucg_flag / Content-Type）；",
            "  2) DTS 任务里的请求方法（POST）、接口路径、请求体原文（{}，注意不能多空格换行）及 opmBodySignature；",
            "  3) DTS 任务「响应校验与写入方式」中成功标识值必须为纯小写 true（不能带引号或大写 True）。",
        ],
        "DIAG_MISSING_TOP_LEVEL_SUCCESS": [
            "现象与现场完全吻合：ERP 返回 HTTP 200 JSON，但顶层根本没有 success 字段，所以 DTS 仅报“成功标识与配置不符”且不带 success/code 后缀。",
            "请查看上方 [4] 中脱敏打印的「顶层键名与脱敏包壳」：",
            "  1) 若包含网关报错字段（如 code/msg/error/flag 等），优先核查：",
            "     a. 前置 Nginx/网关是否漏配 `underscores_in_headers on;` 导致 access_token / client_id 丢失；",
            "     b. 请求头 signature 是否是用“同一 client_id + 请求体原文 {} + 单行公钥（无换行/无PEM头尾）”计算（可用同目录 OpmCredential.java 重算核对）；",
            "     c. 该 client_id 是否已在用友 OPM 后台授权调用该业务接口；",
            "  2) 若接口本身就是成功的业务数据，只是外层不用 success/code（或包在子字段里），需按实际字段名调整 DTS「响应校验与写入方式」，或让用友统一改为标准 APIReturnEntity 结构。",
        ],
        "DIAG_ENCRYPTED_OR_STRING_RESPONSE": [
            "响应体疑似加密密文，DTS 仅支持用友 OPM 安全等级 L0（明文传输，HTTPS 链路加密）。",
            "请联系用友 ERP 侧在 OPM 开放平台将该第三方应用的安全等级调整为 L0（关闭响应体加密）。",
        ],
        "DIAG_SUCCESS_IS_STRING_TRUE": [
            "ERP 返回了字符串 \"success\": \"true\"，而用友 V2.0 接口规范与 DTS 严格要求布尔值 true。",
            "建议让用友侧按标准 APIReturnEntity（boolean success）返回布尔值 true。",
        ],
        "DIAG_SUCCESS_FALSE_BIZ_ERROR": [
            "ERP 返回了标准失败包 success=false，请直接看上方脱敏包壳里的 code 和 message：",
            "  - 若提示签名错误：用同目录 OpmCredential.java 重新计算 signature，并核对请求体原文是否为 {}；",
            "  - 若提示令牌无效/缺失：核对 Nginx `underscores_in_headers on;` 及 tokenHeaderName=access_token；",
            "  - 若提示重复请求：核对上方对照测试中“去掉 repeat_check”是否恢复正常；",
            "  - 若提示无权限：在用友 OPM 后台给该 client_id 授权对应业务接口及账套。",
        ],
        "DIAG_NON_JSON_HTML": [
            "ERP 返回了 HTML 页面而非 JSON（HTTP 200），常见于单点登录拦截、网关错误页或接口路径填错。",
            "请核对 API Base URL、接口路径及反向代理转发规则。",
        ],
        "DIAG_REDIRECT_NOT_ALLOWED": [
            "ERP 返回了 301/302/307/308 重定向，DTS 禁止跟随重定向（防止跨源泄露令牌/凭据）。",
            "请把 API Base URL 改为重定向后的最终直达地址/协议（如 http -> https）。",
        ],
        "DIAG_CODE_MISMATCH": [
            "success=true 已通过，但 code 与期望值 1000000000 不一致。",
            "请确认用友现场实际成功码（例如是否为 1 或 0 或 200），并与用友确认后统一修改 DTS「业务成功状态码」。",
        ],
        "DIAG_TOTAL_INVALID": [
            "success 与 code 均通过，但记录总数路径（默认 data.total）缺失或不是非负整数。",
            "全量快照替换模式强依赖 data.total，请核对上方脱敏包壳中总数实际字段路径或让用友补齐 data.total。",
        ],
        "DIAG_RECORD_PATH_NOT_ARRAY": [
            "业务成功但记录路径（默认 data.datas）不是 JSON 数组，请核对上方脱敏包壳中数组实际路径。",
        ],
        "DIAG_SNAPSHOT_COUNT_MISMATCH": [
            "实际返回数组条数与 data.total 不一致（例如接口开了分页只返回了第 1 页），全量快照替换模式要求不分页全量返回且两者相等。",
        ],
    }
    for line in advice.get(code, ["请将本脱敏诊断报告发给研发与用友接口负责人联合确认。"]):
        print(f"  * {line}")


def main():
    base_url = env("ERP_BASE_URL").rstrip("/")
    biz_center = env("ERP_BIZ_CENTER")
    client_id = env("ERP_CLIENT_ID")
    enc_secret = env("ERP_ENCRYPTED_CLIENT_SECRET")
    login_sig = env("ERP_LOGIN_SIGNATURE")
    biz_sig = env("ERP_BIZ_SIGNATURE")
    login_url_tpl = env("ERP_LOGIN_URL")

    res_path = env("ERP_RESOURCE_PATH", "/nccloud/api/pim/bi/queryData")
    res_method = env("ERP_RESOURCE_METHOD", "POST").upper()
    req_body_str = env_raw("ERP_REQUEST_BODY", "{}")
    req_body_bytes = req_body_str.encode("utf-8")

    token_header = env("ERP_TOKEN_HEADER_NAME", "access_token")
    repeat_check = env("ERP_REPEAT_CHECK", "Y")
    ucg_flag = env("ERP_UCG_FLAG", "y")
    content_type = env("ERP_CONTENT_TYPE", "application/json;charset=utf-8")

    token_path = env("ERP_TOKEN_PATH", "data.access_token")
    expires_in_path = env("ERP_EXPIRES_IN_PATH", "data.expires_in")

    policy = {
        "successPath": env("ERP_SUCCESS_PATH", "success"),
        "successValue": env("ERP_SUCCESS_VALUE", "true"),
        "codePath": env("ERP_CODE_PATH", "code"),
        "successCode": env("ERP_SUCCESS_CODE", "1000000000"),
        "totalPath": env("ERP_TOTAL_PATH", "data.total"),
    }
    record_path = env("ERP_RECORD_PATH", "data.datas")
    timeout = float(env("ERP_TIMEOUT_SECONDS", "15") or "15")
    ca_file = env("ERP_CA_FILE")
    insecure = env("ERP_INSECURE_TLS", "false").lower() == "true"
    compare_variants = env("ERP_COMPARE_VARIANTS", "true").lower() == "true"
    report_file = env("ERP_REPORT_FILE")

    print("================================================================================")
    print("用友 ERP (YonBIP/NCC OPM) 现场接口全链路排查报告（已自动脱敏）")
    print(f"采集时间: {datetime.datetime.now().strftime('%Y-%m-%d %H:%M:%S')}")
    print(f"执行主机: {socket.gethostname()} | {platform.machine()} | Python {platform.python_version()}")
    print("================================================================================\n")

    # [1] Static config checks
    print("[1] 输入参数与格式静态核验")
    parsed = urllib.parse.urlsplit(base_url)
    print(f"  API Base URL      : {base_url}")
    print(f"  业务接口          : {res_method} {res_path}")
    print(f"  请求体原文        : {req_body_str!r} (utf8_bytes={len(req_body_bytes)})")
    print(f"  请求体指纹        : req_body_sha8={hashlib.sha256(req_body_bytes).hexdigest()[:8]}（与 DTS 日志 req_body_sha8、OpmCredential 输出的“业务请求体指纹”对照，三者应一致）")
    print(f"  client_id         : {client_id!r} | biz_center: {biz_center!r}")
    print(f"  tokenHeaderName   : {token_header!r} | repeat_check: {repeat_check!r} | ucg_flag: {ucg_flag!r}")
    print(f"  Content-Type      : {content_type!r}")
    print(f"  响应校验策略      : {json.dumps(policy, ensure_ascii=False)} | recordPath={record_path!r}")

    if parsed.scheme.lower() not in ("http", "https") or not parsed.hostname:
        print("  [ERROR] ERP_BASE_URL 格式无效，必须以 http:// 或 https:// 开头")
        sys.exit(2)

    for k in ("HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy"):
        if os.environ.get(k):
            print(f"  [WARN] 检测到系统代理环境变量 {k}={os.environ.get(k)}（注意：本脚本与 DTS 一样直连不走环境变量代理）")

    if login_sig:
        ok_ls = bool(OPM_SIGNATURE.match(login_sig))
        print(f"  登录签名格式      : len={len(login_sig)} -> {'OK (64位十六进制)' if ok_ls else 'WARN (不符合 64 位十六进制!)'}")
    if biz_sig:
        ok_bs = bool(OPM_SIGNATURE.match(biz_sig))
        print(f"  业务签名格式      : len={len(biz_sig)} -> {'OK (64位十六进制)' if ok_bs else 'WARN (不符合 64 位十六进制!)'}")
    if enc_secret:
        ok_es = bool(ENCODED_QUERY_VALUE.match(enc_secret))
        print(f"  加密密钥格式      : len={len(enc_secret)} -> {'OK (合法 URL 编码)' if ok_es else 'ERROR (含未 URL 编码字符如 + / = 空格，DTS 会直接拒绝!)'}")
    print("")

    # [2] DNS & TCP reachability
    print("[2] DNS 解析与 TCP 连通性检测")
    host = parsed.hostname
    port = parsed.port or (443 if parsed.scheme.lower() == "https" else 80)
    try:
        infos = socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)
        ips = sorted({info[4][0] for info in infos})
        for ip_str in ips:
            ip_obj = ipaddress.ip_address(ip_str)
            kind = "私网/内网" if (ip_obj.is_private or ip_obj.is_link_local or ip_obj.is_loopback) else "公网"
            if ip_obj.version == 4 and ip_obj in ipaddress.ip_network("100.64.0.0/10"):
                kind = "CGNAT/私网共享段(100.64.0.0/10)"
            print(f"  DNS 解析          : {host} -> {ip_str} ({kind})")
    except Exception as ex:
        print(f"  [FAIL] DNS 解析失败: {ex}")
        print_remediation("DIAG_NETWORK_UNREACHABLE", {}, None, [])
        sys.exit(1)

    t0 = time.monotonic()
    try:
        with socket.create_connection((host, port), timeout=min(timeout, 5.0)):
            tcp_ms = int((time.monotonic() - t0) * 1000)
            print(f"  TCP 建连          : OK ({host}:{port}, 耗时 {tcp_ms} ms)")
    except Exception as ex:
        tcp_ms = int((time.monotonic() - t0) * 1000)
        print(f"  [FAIL] TCP 建连失败 ({host}:{port}, 耗时 {tcp_ms} ms): {ex}")
        print_remediation("DIAG_NETWORK_UNREACHABLE", {}, None, [])
        sys.exit(1)
    print("")

    # [3] OPM Token Login
    print("[3] OPM 取令牌测试（POST /nccloud/opm/accesstoken）")
    if login_url_tpl:
        login_rel = login_url_tpl.replace("{{secrets.password}}", enc_secret)
    else:
        if not client_id or not biz_center or not enc_secret or not login_sig:
            print("  [ERROR] 缺少 ERP_CLIENT_ID / ERP_BIZ_CENTER / ERP_ENCRYPTED_CLIENT_SECRET / ERP_LOGIN_SIGNATURE")
            sys.exit(2)
        login_rel = (
            f"/nccloud/opm/accesstoken?grant_type=client_credentials"
            f"&client_id={urllib.parse.quote(client_id, safe='._~-')}"
            f"&biz_center={urllib.parse.quote(biz_center, safe='._~-')}"
            f"&client_secret={enc_secret}"
            f"&signature={login_sig}"
        )

    login_resp = http_request_no_redirect(
        base_url,
        login_rel,
        "POST",
        {"Content-Type": "application/x-www-form-urlencoded"},
        b"",
        timeout,
        ca_file,
        insecure,
    )
    if not login_resp["ok"]:
        print(f"  [FAIL] 取令牌网络/TLS 异常 (耗时 {login_resp['elapsed_ms']} ms): {login_resp['error_type']}: {login_resp['error']}")
        print("  提示：在 DTS 中，此阶段任意 IOException 都会显示为「JWT 登录调用失败」。")
        sys.exit(1)

    print(f"  HTTP 状态         : {login_resp['status']} {login_resp['reason']} | 耗时: {login_resp['elapsed_ms']} ms | 响应字节: {len(login_resp['body'])}")
    safe_lh = {k: v for k, v in login_resp["headers"].items() if k in SAFE_RESPONSE_HEADERS}
    print(f"  关键响应头        : {json.dumps(safe_lh, ensure_ascii=False)}")
    if 300 <= login_resp["status"] < 400:
        print(f"  [FAIL] 取令牌接口返回重定向 ({login_resp['status']} -> {login_resp['headers'].get('location', '?')})，DTS 不允许重定向！")
        print_remediation("DIAG_REDIRECT_NOT_ALLOWED", login_resp["headers"], None, [])
        sys.exit(1)

    login_json, login_parse_err = parse_json_strict(login_resp["body"])
    if login_parse_err:
        snippet = login_resp["body"][:240].decode("utf-8", errors="replace").replace("\n", "\\n")
        print(f"  [FAIL] 取令牌响应解析失败: {login_parse_err}")
        print(f"  响应前240字节     : {snippet}")
        sys.exit(1)

    print("  取令牌脱敏包壳    :")
    for line in json.dumps(sanitize_envelope(login_json), ensure_ascii=False, indent=4).splitlines():
        print("    " + line)

    tok_ok, tok_val = json_path_read(login_json, token_path)
    exp_ok, exp_val = json_path_read(login_json, expires_in_path)
    print(f"  expires_in 诊断   : path={expires_in_path} -> {explain_expires_in(exp_val if exp_ok else None)}")

    if login_resp["status"] < 200 or login_resp["status"] >= 300 or not tok_ok or not isinstance(tok_val, str) or not tok_val.strip():
        print(f"  [FAIL] 未能从 {token_path} 提取有效 access_token，停止后续业务接口测试。")
        sys.exit(1)

    access_token = tok_val.strip()
    print(f"  access_token 提取 : OK (len={len(access_token)}，已脱敏不输出明文)")
    print("")

    # [4] Business API call (exact DTS headers)
    print(f"[4] 业务接口实测（{res_method} {res_path}，1:1 复刻 DTS 请求头与请求体）")
    biz_headers = {
        "Content-Type": content_type,
        token_header: access_token,
    }
    if client_id:
        biz_headers["client_id"] = client_id
    if biz_sig:
        biz_headers["signature"] = biz_sig
    if repeat_check:
        biz_headers["repeat_check"] = repeat_check
    if ucg_flag:
        biz_headers["ucg_flag"] = ucg_flag

    print(f"  实际发送请求头名  : {list(biz_headers.keys())}")
    biz_resp = http_request_no_redirect(
        base_url,
        res_path,
        res_method,
        biz_headers,
        req_body_bytes if res_method not in ("GET", "HEAD", "DELETE") else b"",
        timeout,
        ca_file,
        insecure,
    )
    if not biz_resp["ok"]:
        print(f"  [FAIL] 业务接口网络/TLS 异常 (耗时 {biz_resp['elapsed_ms']} ms): {biz_resp['error_type']}: {biz_resp['error']}")
        sys.exit(1)

    print(f"  HTTP 状态         : {biz_resp['status']} {biz_resp['reason']} | 耗时: {biz_resp['elapsed_ms']} ms | 响应字节: {len(biz_resp['body'])}")
    safe_bh = {k: v for k, v in biz_resp["headers"].items() if k in SAFE_RESPONSE_HEADERS}
    print(f"  关键响应头        : {json.dumps(safe_bh, ensure_ascii=False)}")

    if 300 <= biz_resp["status"] < 400:
        print(f"  [FAIL] 业务接口返回重定向 ({biz_resp['status']} -> {biz_resp['headers'].get('location', '?')})")
        print_remediation("DIAG_REDIRECT_NOT_ALLOWED", biz_resp["headers"], None, [])
        sys.exit(1)

    biz_json, biz_parse_err = parse_json_strict(biz_resp["body"])
    if biz_parse_err:
        print(f"  JSON 解析结果     : FAIL ({biz_parse_err})")
        snippet = biz_resp["body"][:300].decode("utf-8", errors="replace").replace("\n", "\\n")
        print(f"  响应前300字节     : {snippet}")
    else:
        print(f"  JSON 解析结果     : OK (顶层类型={type_label(biz_json)})")
        print("  业务响应脱敏包壳  :")
        for line in json.dumps(sanitize_envelope(biz_json), ensure_ascii=False, indent=4).splitlines():
            print("    " + line)
        if isinstance(biz_json, dict):
            # Explicitly highlight any diagnostic error text fields
            diag_hits = {}
            for k in DIAGNOSTIC_MESSAGE_FIELDS:
                if k in biz_json and biz_json[k] not in (None, ""):
                    v = biz_json[k]
                    diag_hits[k] = (v[:300] + "...") if isinstance(v, str) and len(v) > 300 else v
            if diag_hits:
                print(f"  报错文案字段摘要  : {json.dumps(diag_hits, ensure_ascii=False)}")
    print("")

    # [5] Exact DTS responsePolicy simulation
    print("[5] DTS ApiHttpEngine 响应校验逐项模拟")
    diag_code, diag_summary, steps = simulate_dts_check(biz_json, biz_resp["body"], biz_resp["status"], policy, record_path)
    for st in steps:
        print("  " + st)
    print(f"  模拟结论          : {diag_summary}")

    # Optional read-only variant tests when standard call failed business validation
    variant_notes = []
    if compare_variants and diag_code != "PASS_ALL_CHECKS" and biz_resp["status"] == 200:
        print("\n[5.1] 自动只读对照测试（排查 repeat_check / ucg_flag / Content-Type 影响）")
        variants = []
        if "repeat_check" in biz_headers:
            h1 = dict(biz_headers)
            h1.pop("repeat_check", None)
            variants.append(("去掉 repeat_check 头", h1))
        if "ucg_flag" in biz_headers:
            h2 = dict(biz_headers)
            h2.pop("ucg_flag", None)
            variants.append(("去掉 ucg_flag 头", h2))
        if ";" in content_type:
            h3 = dict(biz_headers)
            h3["Content-Type"] = "application/json"
            variants.append(("Content-Type 改为 application/json", h3))

        for label, vh in variants:
            vr = http_request_no_redirect(
                base_url,
                res_path,
                res_method,
                vh,
                req_body_bytes if res_method not in ("GET", "HEAD", "DELETE") else b"",
                timeout,
                ca_file,
                insecure,
            )
            if not vr["ok"]:
                print(f"  - [{label}] 请求异常: {vr['error_type']}: {vr['error']}")
                continue
            vj, verr = parse_json_strict(vr["body"])
            vcode, vsummary, _ = simulate_dts_check(vj, vr["body"], vr["status"], policy, record_path)
            print(f"  - [{label}] HTTP {vr['status']} | {vr['elapsed_ms']} ms | 结果={vcode} | 顶层键={list(vj.keys()) if isinstance(vj, dict) else type_label(vj)}")
            if vcode == "PASS_ALL_CHECKS":
                variant_notes.append(f"【重大发现】「{label}」后校验全部通过！说明原请求该头导致用友侧拒绝。")
            elif vcode != diag_code:
                variant_notes.append(f"「{label}」改变了返回结果：{diag_code} -> {vcode}（{vsummary}）。")

    print_remediation(diag_code, biz_resp["headers"], biz_json, variant_notes)
    print("\n================================================================================")
    print(f"排查完成。脱敏诊断报告已保存: {report_file}")
    print("（安全确认：报告不含 client_secret / access_token / signature 明文及业务明细数据，可直接发给研发。）")
    print("================================================================================")
    sys.exit(0 if diag_code == "PASS_ALL_CHECKS" else 1)


if __name__ == "__main__":
    main()
PY
