#!/usr/bin/env bash
# DTS 存量 Keycloak Realm 安全策略独立幂等加固脚本 (GAP-23 / F1 / S0 / T04)
#
# 功能：
#   - 默认 --dry-run：只读查询存量 Realm 的口令复杂度与防爆破策略，与 D-06 协议基线逐项比对，零修改。
#   - 指定 --apply：幂等应用 D-06 协议安全基线（passwordPolicy + bruteForceProtected 等参数），
#     应用后重新读取并复查合规结果；若已完全一致则幂等跳过写入。
#
# 安全与兼容性约束：
#   - 复用 bin/lib/dts-keycloak-realm.sh 的 kcadm 凭据传递方式：密码仅通过 stdin 传入容器，
#     严禁在命令行参数或 ps 中暴露密码，严禁使用 Docker 18.09 不支持的 `docker exec -e`。
#   - 修改口令策略仅影响后续新设/改密，不强制踢出当前已登录会话。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

MODE="dry-run"
MODE_EXPLICIT=""
ENV_FILE=""
ENV_FILE_EXPLICIT="false"
CLI_CONTAINER=""
CLI_REALM=""
CLI_ADMIN_USER=""
READ_PASSWORD_STDIN="false"

# Capture caller-provided environment overrides before reading .env
ENV_OVERRIDE_CONTAINER="${KC_CONTAINER:-${KEYCLOAK_CONTAINER:-${DTS_KEYCLOAK_CONTAINER:-}}}"
ENV_OVERRIDE_REALM="${KC_REALM:-${KEYCLOAK_REALM:-${OIDC_REALM:-}}}"
ENV_OVERRIDE_ADMIN="${KC_ADMIN:-${KEYCLOAK_ADMIN:-}}"
ENV_OVERRIDE_ADMIN_PWD="${KC_ADMIN_PWD:-${KEYCLOAK_ADMIN_PASSWORD:-}}"
ENV_OVERRIDE_ISSUER_URI="${OIDC_ISSUER_URI:-}"

ENV_OVERRIDE_PASSWORD_POLICY="${DTS_KC_PASSWORD_POLICY:-}"
ENV_OVERRIDE_BRUTE_FORCE_PROTECTED="${DTS_KC_BRUTE_FORCE_PROTECTED:-}"
ENV_OVERRIDE_PERMANENT_LOCKOUT="${DTS_KC_PERMANENT_LOCKOUT:-}"
ENV_OVERRIDE_FAILURE_FACTOR="${DTS_KC_FAILURE_FACTOR:-}"
ENV_OVERRIDE_WAIT_INCREMENT_SECONDS="${DTS_KC_WAIT_INCREMENT_SECONDS:-}"
ENV_OVERRIDE_MAX_FAILURE_WAIT_SECONDS="${DTS_KC_MAX_FAILURE_WAIT_SECONDS:-}"
ENV_OVERRIDE_MAX_DELTA_TIME_SECONDS="${DTS_KC_MAX_DELTA_TIME_SECONDS:-}"

usage() {
  cat <<'EOF'
用法：
  bin/dts-keycloak-apply-security-policy.sh [--dry-run | --apply] [options]

模式：
  --dry-run                  默认模式。仅查询现网 Realm 安全策略并与协议基线对比差异，不执行任何修改。
  --apply                    幂等更新 Realm 的 passwordPolicy 与防爆破参数，并复查打印更新后结果。

选项：
  --env-file <path>          指定 .env 配置文件路径（默认优先 /data/dts-stack/.env，其次仓库根目录 .env）
  --container <name>         指定 Keycloak 容器名称或 ID（默认取 .env 或 dts-keycloak）
  --realm <name>             指定目标 Realm 名称（默认取 .env KC_REALM 或 S10）
  --admin-user <user>        指定 Keycloak master 管理账号（默认取 .env KC_ADMIN 或 admin）
  --password-stdin           从标准输入读取管理员密码（禁止在命令行参数中传入密码）
  -h, --help                 显示帮助信息

环境变量：
  KC_CONTAINER               Keycloak 容器名称（默认 dts-keycloak）
  KC_REALM                   目标 Realm 名称（默认 S10）
  KC_ADMIN / KC_ADMIN_PWD    Keycloak master 管理凭据（默认从 /data/dts-stack/.env 自动读取）
  DTS_KC_PASSWORD_POLICY     可选覆盖目标口令复杂度策略
  DTS_KC_BRUTE_FORCE_PROTECTED / DTS_KC_PERMANENT_LOCKOUT
  DTS_KC_FAILURE_FACTOR / DTS_KC_WAIT_INCREMENT_SECONDS
  DTS_KC_MAX_FAILURE_WAIT_SECONDS / DTS_KC_MAX_DELTA_TIME_SECONDS

安全说明：
  1. 禁止通过命令行参数传入密码（--password / -p 会被拒绝）；请通过 .env、环境变量或 --password-stdin 提供。
  2. 兼容 Docker 18.09，不使用 `docker exec -e`；所有凭据与 JSON 载荷均通过 stdin 传递。
  3. 修改口令复杂度策略仅影响后续新设密码或改密，不会强制踢出当前已登录会话。
EOF
}

log_info() { echo "[dts-kc-policy] $*"; }
log_warn() { echo "[dts-kc-policy] WARNING: $*" >&2; }
log_err()  { echo "[dts-kc-policy] ERROR: $*" >&2; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --dry-run)
      if [[ "${MODE_EXPLICIT}" == "apply" ]]; then
        log_err "--dry-run 与 --apply 不能同时指定。"
        exit 2
      fi
      MODE="dry-run"
      MODE_EXPLICIT="dry-run"
      shift
      ;;
    --apply)
      if [[ "${MODE_EXPLICIT}" == "dry-run" ]]; then
        log_err "--dry-run 与 --apply 不能同时指定。"
        exit 2
      fi
      MODE="apply"
      MODE_EXPLICIT="apply"
      shift
      ;;
    --env-file)
      [[ $# -ge 2 ]] || { log_err "--env-file 需要路径参数。"; exit 2; }
      ENV_FILE="$2"
      ENV_FILE_EXPLICIT="true"
      shift 2
      ;;
    --env-file=*)
      ENV_FILE="${1#*=}"
      ENV_FILE_EXPLICIT="true"
      shift
      ;;
    --container)
      [[ $# -ge 2 ]] || { log_err "--container 需要容器名参数。"; exit 2; }
      CLI_CONTAINER="$2"
      shift 2
      ;;
    --container=*)
      CLI_CONTAINER="${1#*=}"
      shift
      ;;
    --realm)
      [[ $# -ge 2 ]] || { log_err "--realm 需要 Realm 名称参数。"; exit 2; }
      CLI_REALM="$2"
      shift 2
      ;;
    --realm=*)
      CLI_REALM="${1#*=}"
      shift
      ;;
    --admin-user)
      [[ $# -ge 2 ]] || { log_err "--admin-user 需要用户名参数。"; exit 2; }
      CLI_ADMIN_USER="$2"
      shift 2
      ;;
    --admin-user=*)
      CLI_ADMIN_USER="${1#*=}"
      shift
      ;;
    --password-stdin)
      READ_PASSWORD_STDIN="true"
      shift
      ;;
    -p|--password|--password=*|--admin-password|--admin-password=*)
      log_err "禁止通过命令行参数传递密码，请使用 /data/dts-stack/.env、KC_ADMIN_PWD 环境变量或 --password-stdin。"
      exit 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      log_err "未知参数：$1"
      usage >&2
      exit 2
      ;;
  esac
done

# Locate default .env file if not explicitly provided
if [[ "${ENV_FILE_EXPLICIT}" == "true" ]]; then
  if [[ ! -f "${ENV_FILE}" ]]; then
    log_err "指定的配置文件不存在：${ENV_FILE}"
    exit 1
  fi
else
  if [[ -f "/data/dts-stack/.env" ]]; then
    ENV_FILE="/data/dts-stack/.env"
  elif [[ -f "${SCRIPT_DIR}/../.env" ]]; then
    ENV_FILE="${SCRIPT_DIR}/../.env"
  fi
fi

# Safely parse whitelisted KEY=VALUE pairs from .env without eval/source side effects
DOTENV_CONTAINER=""
DOTENV_REALM=""
DOTENV_ADMIN=""
DOTENV_ADMIN_PWD=""
DOTENV_ISSUER_URI=""
DOTENV_PASSWORD_POLICY=""
DOTENV_BRUTE_FORCE_PROTECTED=""
DOTENV_PERMANENT_LOCKOUT=""
DOTENV_FAILURE_FACTOR=""
DOTENV_WAIT_INCREMENT_SECONDS=""
DOTENV_MAX_FAILURE_WAIT_SECONDS=""
DOTENV_MAX_DELTA_TIME_SECONDS=""

load_dotenv_safe() {
  local file="$1" line key val
  while IFS= read -r line || [[ -n "${line}" ]]; do
    line="${line%$'\r'}"
    # Skip leading spaces
    line="${line#"${line%%[![:space:]]*}"}"
    [[ -z "${line}" || "${line}" == \#* ]] && continue
    [[ "${line}" == export[[:space:]]* ]] && line="${line#export}" && line="${line#"${line%%[![:space:]]*}"}"
    [[ "${line}" == *=* ]] || continue
    key="${line%%=*}"
    val="${line#*=}"
    # Trim trailing spaces around key
    key="${key%"${key##*[![:space:]]}"}"
    # Strip matching single or double quotes around value
    if [[ ${#val} -ge 2 && "${val:0:1}" == '"' && "${val: -1}" == '"' ]]; then
      val="${val:1:${#val}-2}"
    elif [[ ${#val} -ge 2 && "${val:0:1}" == "'" && "${val: -1}" == "'" ]]; then
      val="${val:1:${#val}-2}"
    fi
    case "${key}" in
      KC_CONTAINER|KEYCLOAK_CONTAINER|DTS_KEYCLOAK_CONTAINER)
        [[ -z "${DOTENV_CONTAINER}" ]] && DOTENV_CONTAINER="${val}"
        ;;
      KC_REALM|KEYCLOAK_REALM|OIDC_REALM)
        [[ -z "${DOTENV_REALM}" ]] && DOTENV_REALM="${val}"
        ;;
      OIDC_ISSUER_URI)
        [[ -z "${DOTENV_ISSUER_URI}" ]] && DOTENV_ISSUER_URI="${val}"
        ;;
      KC_ADMIN|KEYCLOAK_ADMIN)
        [[ -z "${DOTENV_ADMIN}" ]] && DOTENV_ADMIN="${val}"
        ;;
      KC_ADMIN_PWD|KEYCLOAK_ADMIN_PASSWORD)
        [[ -z "${DOTENV_ADMIN_PWD}" ]] && DOTENV_ADMIN_PWD="${val}"
        ;;
      DTS_KC_PASSWORD_POLICY)
        DOTENV_PASSWORD_POLICY="${val}"
        ;;
      DTS_KC_BRUTE_FORCE_PROTECTED)
        DOTENV_BRUTE_FORCE_PROTECTED="${val}"
        ;;
      DTS_KC_PERMANENT_LOCKOUT)
        DOTENV_PERMANENT_LOCKOUT="${val}"
        ;;
      DTS_KC_FAILURE_FACTOR)
        DOTENV_FAILURE_FACTOR="${val}"
        ;;
      DTS_KC_WAIT_INCREMENT_SECONDS)
        DOTENV_WAIT_INCREMENT_SECONDS="${val}"
        ;;
      DTS_KC_MAX_FAILURE_WAIT_SECONDS)
        DOTENV_MAX_FAILURE_WAIT_SECONDS="${val}"
        ;;
      DTS_KC_MAX_DELTA_TIME_SECONDS)
        DOTENV_MAX_DELTA_TIME_SECONDS="${val}"
        ;;
    esac
  done < "${file}"
}

if [[ -n "${ENV_FILE}" && -f "${ENV_FILE}" ]]; then
  load_dotenv_safe "${ENV_FILE}"
fi

# Populate policy env vars before sourcing library so defaults resolve cleanly
DTS_KC_PASSWORD_POLICY="${ENV_OVERRIDE_PASSWORD_POLICY:-${DOTENV_PASSWORD_POLICY:-}}"
DTS_KC_BRUTE_FORCE_PROTECTED="${ENV_OVERRIDE_BRUTE_FORCE_PROTECTED:-${DOTENV_BRUTE_FORCE_PROTECTED:-}}"
DTS_KC_PERMANENT_LOCKOUT="${ENV_OVERRIDE_PERMANENT_LOCKOUT:-${DOTENV_PERMANENT_LOCKOUT:-false}}"
DTS_KC_FAILURE_FACTOR="${ENV_OVERRIDE_FAILURE_FACTOR:-${DOTENV_FAILURE_FACTOR:-}}"
DTS_KC_WAIT_INCREMENT_SECONDS="${ENV_OVERRIDE_WAIT_INCREMENT_SECONDS:-${DOTENV_WAIT_INCREMENT_SECONDS:-}}"
DTS_KC_MAX_FAILURE_WAIT_SECONDS="${ENV_OVERRIDE_MAX_FAILURE_WAIT_SECONDS:-${DOTENV_MAX_FAILURE_WAIT_SECONDS:-}}"
DTS_KC_MAX_DELTA_TIME_SECONDS="${ENV_OVERRIDE_MAX_DELTA_TIME_SECONDS:-${DOTENV_MAX_DELTA_TIME_SECONDS:-43200}}"

# Use per-invocation temp kcadm config inside the container so concurrent runs never collide
DTS_KC_CONFIG="/tmp/dts-kc-policy-$$.config"

# Reuse bin/lib/dts-keycloak-realm.sh (credential passing over stdin, zero docker exec -e)
REALM_LIB=""
if [[ -f "${SCRIPT_DIR}/lib/dts-keycloak-realm.sh" ]]; then
  REALM_LIB="${SCRIPT_DIR}/lib/dts-keycloak-realm.sh"
elif [[ -n "${ENV_FILE}" && -f "$(dirname "${ENV_FILE}")/bin/lib/dts-keycloak-realm.sh" ]]; then
  REALM_LIB="$(dirname "${ENV_FILE}")/bin/lib/dts-keycloak-realm.sh"
fi

if [[ -n "${REALM_LIB}" ]]; then
  # shellcheck disable=SC1090
  source "${REALM_LIB}"
else
  # Minimal standalone fallback mirroring bin/lib/dts-keycloak-realm.sh
  DTS_KC_KCADM="${DTS_KC_KCADM:-/opt/keycloak/bin/kcadm.sh}"
  DTS_KC_SERVER="${DTS_KC_SERVER:-http://127.0.0.1:8080}"
  DTS_KC_PASSWORD_POLICY="${DTS_KC_PASSWORD_POLICY:-length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername}"
  DTS_KC_BRUTE_FORCE_PROTECTED="${DTS_KC_BRUTE_FORCE_PROTECTED:-true}"
  DTS_KC_FAILURE_FACTOR="${DTS_KC_FAILURE_FACTOR:-5}"
  DTS_KC_WAIT_INCREMENT_SECONDS="${DTS_KC_WAIT_INCREMENT_SECONDS:-900}"
  DTS_KC_MAX_FAILURE_WAIT_SECONDS="${DTS_KC_MAX_FAILURE_WAIT_SECONDS:-1800}"

  dts_kc_json_string() {
    local s="${1-}"
    s="${s//\\/\\\\}"
    s="${s//\"/\\\"}"
    s="${s//$'\n'/\\n}"
    s="${s//$'\r'/\\r}"
    s="${s//$'\t'/\\t}"
    printf '"%s"' "${s}"
  }

  dts_kc_kcadm() {
    local cid="$1"
    shift
    docker exec -i "${cid}" "${DTS_KC_KCADM}" "$@" --config "${DTS_KC_CONFIG}"
  }

  dts_kc_login() {
    local cid="$1" user="$2" password="$3" attempts="${4:-${DTS_KC_LOGIN_ATTEMPTS:-5}}" i
    for ((i = 1; i <= attempts; i++)); do
      if printf 'export KC_CLI_PASSWORD=%q\nexec %q config credentials --config %q --server %q --realm master --user %q\n' \
          "${password}" "${DTS_KC_KCADM}" "${DTS_KC_CONFIG}" "${DTS_KC_SERVER}" "${user}" \
          | docker exec -i "${cid}" bash -s >/dev/null 2>&1; then
        return 0
      fi
      sleep 2
    done
    return 1
  }

  dts_kc_logout() {
    local cid="$1"
    docker exec -i "${cid}" rm -f "${DTS_KC_CONFIG}" >/dev/null 2>&1 || true
  }
fi

# Resolve final connection parameters (CLI > env > .env > default)
extract_realm_from_issuer() {
  local uri="$1"
  if [[ "${uri}" =~ /realms/([^/?#]+) ]]; then
    printf '%s' "${BASH_REMATCH[1]}"
  fi
}

ISSUER_REALM="$(extract_realm_from_issuer "${ENV_OVERRIDE_ISSUER_URI:-${DOTENV_ISSUER_URI:-}}")"
KC_CONTAINER="${CLI_CONTAINER:-${ENV_OVERRIDE_CONTAINER:-${DOTENV_CONTAINER:-dts-keycloak}}}"
KC_REALM="${CLI_REALM:-${ENV_OVERRIDE_REALM:-${DOTENV_REALM:-${ISSUER_REALM:-S10}}}}"
KC_ADMIN_USER="${CLI_ADMIN_USER:-${ENV_OVERRIDE_ADMIN:-${DOTENV_ADMIN:-admin}}}"
KC_ADMIN_PASSWORD="${ENV_OVERRIDE_ADMIN_PWD:-${DOTENV_ADMIN_PWD:-}}"

if [[ "${READ_PASSWORD_STDIN}" == "true" ]]; then
  IFS= read -r KC_ADMIN_PASSWORD || true
fi

if [[ -z "${KC_ADMIN_PASSWORD}" ]]; then
  log_err "未找到 Keycloak 管理密码（KC_ADMIN_PWD）。请检查 ${ENV_FILE:-/data/dts-stack/.env}、导出 KC_ADMIN_PWD 或使用 --password-stdin。"
  exit 1
fi

# Validate target baseline parameters
validate_bool() {
  local name="$1" val="$2"
  case "${val}" in
    true|false) return 0 ;;
    *) log_err "${name} 必须为 true 或 false（当前：${val}）"; exit 2 ;;
  esac
}

validate_int_range() {
  local name="$1" val="$2" min="$3" max="$4"
  if [[ ! "${val}" =~ ^[0-9]+$ ]] || (( val < min || val > max )); then
    log_err "${name} 必须为 ${min}..${max} 之间的整数（当前：${val}）"
    exit 2
  fi
}

validate_bool "DTS_KC_BRUTE_FORCE_PROTECTED" "${DTS_KC_BRUTE_FORCE_PROTECTED}"
validate_bool "DTS_KC_PERMANENT_LOCKOUT" "${DTS_KC_PERMANENT_LOCKOUT}"
validate_int_range "DTS_KC_FAILURE_FACTOR" "${DTS_KC_FAILURE_FACTOR}" 1 20
validate_int_range "DTS_KC_WAIT_INCREMENT_SECONDS" "${DTS_KC_WAIT_INCREMENT_SECONDS}" 60 86400
validate_int_range "DTS_KC_MAX_FAILURE_WAIT_SECONDS" "${DTS_KC_MAX_FAILURE_WAIT_SECONDS}" 60 86400
validate_int_range "DTS_KC_MAX_DELTA_TIME_SECONDS" "${DTS_KC_MAX_DELTA_TIME_SECONDS}" 60 86400

if ! command -v docker >/dev/null 2>&1; then
  log_err "未找到 docker 命令。"
  exit 1
fi

RUNNING="$(docker inspect -f '{{.State.Running}}' "${KC_CONTAINER}" 2>/dev/null || true)"
if [[ "${RUNNING}" != "true" ]]; then
  log_err "Keycloak 容器 '${KC_CONTAINER}' 未运行（状态：${RUNNING:-not-found}）。可通过 --container 指定容器名。"
  exit 1
fi

LOGGED_IN="false"
cleanup() {
  if [[ "${LOGGED_IN}" == "true" ]]; then
    dts_kc_logout "${KC_CONTAINER}"
  fi
}
trap cleanup EXIT

log_info "模式=${MODE} | 容器=${KC_CONTAINER} | Realm=${KC_REALM} | 配置源=${ENV_FILE:-<env/cli>}"

if ! dts_kc_login "${KC_CONTAINER}" "${KC_ADMIN_USER}" "${KC_ADMIN_PASSWORD}" "${DTS_KC_LOGIN_ATTEMPTS:-5}"; then
  log_err "Keycloak master 管理登录失败（账号：${KC_ADMIN_USER}，容器：${KC_CONTAINER}）。请确认 KC_ADMIN/KC_ADMIN_PWD 与运行态一致。"
  exit 1
fi
LOGGED_IN="true"

fetch_realm_policy_json() {
  dts_kc_kcadm "${KC_CONTAINER}" get "realms/${KC_REALM}" \
    --fields realm,passwordPolicy,bruteForceProtected,permanentLockout,failureFactor,waitIncrementSeconds,maxFailureWaitSeconds,maxDeltaTimeSeconds
}

# Print field-by-field comparison against D-06 baseline and emit machine status
# (__META__ READBACK_VERIFIED=... DIFF_COUNT=... COMPLIANT=...)
evaluate_policy_json_python() {
  local json_input="$1" stage_label="$2"
  local py_script
  py_script=$(cat <<'PY'
import json, re, sys

stage = sys.argv[1]
target = {
    "passwordPolicy": sys.argv[2],
    "bruteForceProtected": sys.argv[3].lower() == "true",
    "permanentLockout": sys.argv[4].lower() == "true",
    "failureFactor": int(sys.argv[5]),
    "waitIncrementSeconds": int(sys.argv[6]),
    "maxFailureWaitSeconds": int(sys.argv[7]),
    "maxDeltaTimeSeconds": int(sys.argv[8]),
}

raw_text = sys.stdin.read()
if not raw_text or not raw_text.strip():
    sys.stderr.write("[dts-kc-policy] ERROR: 从 Keycloak 读回的 Realm 策略为空，无法核实合规状态。\n")
    sys.exit(2)

try:
    raw = json.loads(raw_text)
except Exception as exc:
    sys.stderr.write(f"[dts-kc-policy] ERROR: 解析 Realm 策略 JSON 失败: {exc}\n")
    sys.exit(2)

if not isinstance(raw, dict) or not raw:
    sys.stderr.write("[dts-kc-policy] ERROR: 从 Keycloak 读回的 Realm 策略 JSON 为空对象，无法核实合规状态。\n")
    sys.exit(2)

realm_name = raw.get("realm")
if not isinstance(realm_name, str) or not realm_name.strip():
    sys.stderr.write("[dts-kc-policy] ERROR: 从 Keycloak 读回的 Realm 策略缺少有效 realm 字段，无法核实合规状态。\n")
    sys.exit(2)

def strict_bool(value):
    return value if isinstance(value, bool) else None

def strict_int(value):
    return value if isinstance(value, int) and not isinstance(value, bool) else None

current = {
    "passwordPolicy": raw.get("passwordPolicy").strip() if isinstance(raw.get("passwordPolicy"), str) else "",
    "bruteForceProtected": strict_bool(raw.get("bruteForceProtected")),
    "permanentLockout": strict_bool(raw.get("permanentLockout")),
    "failureFactor": strict_int(raw.get("failureFactor")),
    "waitIncrementSeconds": strict_int(raw.get("waitIncrementSeconds")),
    "maxFailureWaitSeconds": strict_int(raw.get("maxFailureWaitSeconds")),
    "maxDeltaTimeSeconds": strict_int(raw.get("maxDeltaTimeSeconds")),
}

TOKEN_RE = re.compile(r"^([A-Za-z][A-Za-z0-9_-]*)(?:\(([^()]*)\))?$")
INT_RE = re.compile(r"^\d+$")
NUMERIC_THRESHOLDS = (
    ("length", "口令最小长度", 10),
    ("upperCase", "口令大写字母数", 1),
    ("lowerCase", "口令小写字母数", 1),
    ("digits", "口令数字位数", 1),
    ("specialChars", "口令特殊字符数", 1),
    ("passwordHistory", "口令历史限制", 5),
)
TRACKED_NUMERIC_KEYS = {item[0] for item in NUMERIC_THRESHOLDS}

def evaluate_non_compliant_reasons(p):
    reasons = []
    pp = p["passwordPolicy"]
    if not isinstance(pp, str) or not pp.strip():
        reasons.append("口令策略 passwordPolicy 未配置")
    else:
        numeric_values = {}
        invalid_numeric = set()
        has_not_username = False
        invalid_not_username = False
        for raw_clause in re.split(r"\s+and\s+", pp.strip(), flags=re.IGNORECASE):
            clause = raw_clause.strip()
            if not clause:
                continue
            m = TOKEN_RE.fullmatch(clause)
            if not m:
                continue
            name, raw_arg = m.group(1), m.group(2)
            if name.lower() == "notusername":
                if raw_arg is None:
                    has_not_username = True
                else:
                    arg_trimmed = raw_arg.strip()
                    if arg_trimmed == "" or arg_trimmed.lower() in ("undefined", "true"):
                        has_not_username = True
                    else:
                        invalid_not_username = True
                continue
            if name in TRACKED_NUMERIC_KEYS:
                if raw_arg is None or not INT_RE.fullmatch(raw_arg.strip()):
                    invalid_numeric.add(name)
                else:
                    val = int(raw_arg.strip())
                    numeric_values[name] = val if name not in numeric_values else min(numeric_values[name], val)

        for key, label, minimum in NUMERIC_THRESHOLDS:
            if key in invalid_numeric:
                reasons.append(f"{label} {key} 配置无效（需为 >= {minimum} 的整数）")
            elif key not in numeric_values:
                reasons.append(f"{label} {key} 需 >= {minimum}（当前：未配置）")
            elif numeric_values[key] < minimum:
                reasons.append(f"{label} {key} 需 >= {minimum}（当前：{numeric_values[key]}）")

        if not (has_not_username and not invalid_not_username):
            reasons.append("口令策略缺少 notUsername（禁止与用户名相同）")

    if p["bruteForceProtected"] is not True:
        disp = "未配置" if p["bruteForceProtected"] is None else str(p["bruteForceProtected"])
        reasons.append(f"防爆破保护 bruteForceProtected 需为 true（当前：{disp}）")

    if p["permanentLockout"] is None:
        reasons.append("锁定模式 permanentLockout 未配置（需为 false 临时锁定）")
    elif p["permanentLockout"] is not False:
        reasons.append(f"锁定模式 permanentLockout 需为 false（当前：{p['permanentLockout']}）")

    ff = p["failureFactor"]
    if ff is None:
        reasons.append("连续失败阈值 failureFactor 未配置（需在 1..5 之间）")
    elif ff < 1 or ff > 5:
        reasons.append(f"连续失败阈值 failureFactor 需在 1..5 之间（当前：{ff}）")

    wait_inc = p["waitIncrementSeconds"]
    if wait_inc is None:
        reasons.append("递增锁定等待 waitIncrementSeconds 未配置（需 >= 900 秒）")
    elif wait_inc < 900:
        reasons.append(f"递增锁定等待 waitIncrementSeconds 需 >= 900 秒（当前：{wait_inc} 秒）")

    max_wait = p["maxFailureWaitSeconds"]
    if max_wait is None:
        reasons.append("最大锁定等待 maxFailureWaitSeconds 未配置（需 >= 1800 秒）")
    elif max_wait < 1800:
        reasons.append(f"最大锁定等待 maxFailureWaitSeconds 需 >= 1800 秒（当前：{max_wait} 秒）")

    max_delta = p["maxDeltaTimeSeconds"]
    if max_delta is None:
        reasons.append("失败计数窗口 maxDeltaTimeSeconds 未配置（需 >= 43200 秒）")
    elif max_delta < 43200:
        reasons.append(f"失败计数窗口 maxDeltaTimeSeconds 需 >= 43200 秒（当前：{max_delta} 秒）")

    return reasons

print(f"=== Keycloak Realm 安全策略核查（{stage} | Realm={realm_name.strip()}）===")
diff_count = 0
for key in (
    "passwordPolicy",
    "bruteForceProtected",
    "permanentLockout",
    "failureFactor",
    "waitIncrementSeconds",
    "maxFailureWaitSeconds",
    "maxDeltaTimeSeconds",
):
    cur_val = current[key]
    tgt_val = target[key]
    matched = (cur_val == tgt_val)
    if not matched:
        diff_count += 1
    status = "MATCH" if matched else "DIFF "
    cur_disp = "<empty>" if cur_val == "" else ("<unset>" if cur_val is None else str(cur_val))
    print(f"  [{status}] {key}:")
    print(f"           当前值 = {cur_disp}")
    print(f"           基线值 = {tgt_val}")

reasons = evaluate_non_compliant_reasons(current)
compliant = (len(reasons) == 0)
if reasons:
    print("  [不合规项]:")
    for item in reasons:
        print(f"    - {item}")
print(f"--- 汇总：差异项={diff_count} | 合规状态={'已合规 (COMPLIANT)' if compliant else '未加固 (NON_COMPLIANT)'} ---")
print(f"__META__ READBACK_VERIFIED=true DIFF_COUNT={diff_count} COMPLIANT={'true' if compliant else 'false'}")
PY
)
  printf '%s' "${json_input}" | python3 -c "${py_script}" \
    "${stage_label}" \
    "${DTS_KC_PASSWORD_POLICY}" \
    "${DTS_KC_BRUTE_FORCE_PROTECTED}" \
    "${DTS_KC_PERMANENT_LOCKOUT}" \
    "${DTS_KC_FAILURE_FACTOR}" \
    "${DTS_KC_WAIT_INCREMENT_SECONDS}" \
    "${DTS_KC_MAX_FAILURE_WAIT_SECONDS}" \
    "${DTS_KC_MAX_DELTA_TIME_SECONDS}"
}

evaluate_policy_json_fallback() {
  local json_input="$1" stage_label="$2"
  local parsed_fields
  if ! parsed_fields="$(printf '%s' "${json_input}" | awk '
    BEGIN { buf = "" }
    { buf = buf $0 "\n" }
    END {
      n = length(buf)
      pos = 1
      while (pos <= n && substr(buf, pos, 1) ~ /[ \t\r\n]/) pos++
      if (pos > n || substr(buf, pos, 1) != "{") exit 2
      pos++
      found_close = 0
      while (pos <= n) {
        while (pos <= n && substr(buf, pos, 1) ~ /[ \t\r\n,]/) pos++
        if (pos > n) exit 2
        if (substr(buf, pos, 1) == "}") { found_close = 1; break }
        if (substr(buf, pos, 1) != "\"") exit 2
        pos++
        key = ""
        while (pos <= n) {
          c = substr(buf, pos, 1)
          if (c == "\\") {
            pos++
            if (pos > n) exit 2
            key = key substr(buf, pos, 1)
          } else if (c == "\"") {
            pos++
            break
          } else {
            key = key c
          }
          pos++
        }
        while (pos <= n && substr(buf, pos, 1) ~ /[ \t\r\n]/) pos++
        if (pos > n || substr(buf, pos, 1) != ":") exit 2
        pos++
        while (pos <= n && substr(buf, pos, 1) ~ /[ \t\r\n]/) pos++
        if (pos > n) exit 2
        c = substr(buf, pos, 1)
        if (c == "\"") {
          pos++
          val = ""
          while (pos <= n) {
            c = substr(buf, pos, 1)
            if (c == "\\") {
              pos++
              if (pos > n) exit 2
              esc = substr(buf, pos, 1)
              if (esc == "n") val = val " "
              else if (esc == "r") val = val " "
              else if (esc == "t") val = val " "
              else val = val esc
            } else if (c == "\"") {
              pos++
              break
            } else {
              val = val c
            }
            pos++
          }
          gsub(/\t/, " ", val)
          printf "%s\tstr\t%s\n", key, val
        } else if (c == "{" || c == "[") {
          open_c = c
          close_c = (c == "{" ? "}" : "]")
          depth = 0
          in_str = 0
          while (pos <= n) {
            c = substr(buf, pos, 1)
            if (in_str) {
              if (c == "\\") pos++
              else if (c == "\"") in_str = 0
            } else {
              if (c == "\"") in_str = 1
              else if (c == open_c) depth++
              else if (c == close_c) {
                depth--
                if (depth == 0) { pos++; break }
              }
            }
            pos++
          }
          printf "%s\tother\t\n", key
        } else {
          tok = ""
          while (pos <= n && substr(buf, pos, 1) !~ /[,}\r\n]/) {
            tok = tok substr(buf, pos, 1)
            pos++
          }
          gsub(/^[ \t]+|[ \t]+$/, "", tok)
          if (tok == "true" || tok == "false") printf "%s\tbool\t%s\n", key, tok
          else if (tok == "null") printf "%s\tnull\t\n", key
          else if (tok ~ /^-?[0-9]+$/) printf "%s\tint\t%s\n", key, tok
          else printf "%s\tother\t%s\n", key, tok
        }
      }
      if (!found_close) exit 2
    }
  ')"; then
    log_err "解析 Realm 策略 JSON 失败（无 python3 降级模式）。"
    return 2
  fi

  local cur_realm="" cur_pp="" cur_bf="" cur_perm="" cur_ff="" cur_wait="" cur_max_wait="" cur_max_delta=""
  local k t v
  while IFS=$'\t' read -r k t v; do
    case "${k}" in
      realm) if [[ "${t}" == "str" ]]; then cur_realm="${v}"; fi ;;
      passwordPolicy) if [[ "${t}" == "str" ]]; then cur_pp="${v}"; fi ;;
      bruteForceProtected) if [[ "${t}" == "bool" ]]; then cur_bf="${v}"; fi ;;
      permanentLockout) if [[ "${t}" == "bool" ]]; then cur_perm="${v}"; fi ;;
      failureFactor) if [[ "${t}" == "int" ]]; then cur_ff="${v}"; fi ;;
      waitIncrementSeconds) if [[ "${t}" == "int" ]]; then cur_wait="${v}"; fi ;;
      maxFailureWaitSeconds) if [[ "${t}" == "int" ]]; then cur_max_wait="${v}"; fi ;;
      maxDeltaTimeSeconds) if [[ "${t}" == "int" ]]; then cur_max_delta="${v}"; fi ;;
    esac
  done <<< "${parsed_fields}"

  cur_realm="${cur_realm#"${cur_realm%%[![:space:]]*}"}"
  cur_realm="${cur_realm%"${cur_realm##*[![:space:]]}"}"
  cur_pp="${cur_pp#"${cur_pp%%[![:space:]]*}"}"
  cur_pp="${cur_pp%"${cur_pp##*[![:space:]]}"}"

  if [[ -z "${cur_realm}" ]]; then
    log_err "从 Keycloak 读回的 Realm 策略为空或缺少有效 realm 字段，无法核实合规状态。"
    return 2
  fi

  local -a reasons=()
  if [[ -z "${cur_pp}" ]]; then
    reasons+=("口令策略 passwordPolicy 未配置")
  else
    local pp_length="" pp_upper="" pp_lower="" pp_digits="" pp_special="" pp_history=""
    local inv_length="false" inv_upper="false" inv_lower="false" inv_digits="false" inv_special="false" inv_history="false"
    local has_not_username="false" inv_not_username="false"
    local clauses_text clause name has_parens arg name_lower arg_lower val
    clauses_text="$(printf '%s' "${cur_pp}" | awk '{ gsub(/[[:space:]]+[Aa][Nn][Dd][[:space:]]+/, "\n"); print }')"
    while IFS= read -r clause || [[ -n "${clause}" ]]; do
      clause="${clause#"${clause%%[![:space:]]*}"}"
      clause="${clause%"${clause##*[![:space:]]}"}"
      if [[ -z "${clause}" ]]; then
        continue
      fi
      if [[ "${clause}" =~ ^([A-Za-z][A-Za-z0-9_-]*)(\(([^()]*)\))?$ ]]; then
        name="${BASH_REMATCH[1]}"
        has_parens="${BASH_REMATCH[2]}"
        arg="${BASH_REMATCH[3]}"
        arg="${arg#"${arg%%[![:space:]]*}"}"
        arg="${arg%"${arg##*[![:space:]]}"}"
        name_lower="$(printf '%s' "${name}" | tr '[:upper:]' '[:lower:]')"
        if [[ "${name_lower}" == "notusername" ]]; then
          if [[ -z "${has_parens}" || -z "${arg}" ]]; then
            has_not_username="true"
          else
            arg_lower="$(printf '%s' "${arg}" | tr '[:upper:]' '[:lower:]')"
            if [[ "${arg_lower}" == "undefined" || "${arg_lower}" == "true" ]]; then
              has_not_username="true"
            else
              inv_not_username="true"
            fi
          fi
          continue
        fi
        case "${name}" in
          length|upperCase|lowerCase|digits|specialChars|passwordHistory)
            if [[ -z "${has_parens}" || ! "${arg}" =~ ^[0-9]+$ || ${#arg} -gt 9 ]]; then
              case "${name}" in
                length) inv_length="true" ;;
                upperCase) inv_upper="true" ;;
                lowerCase) inv_lower="true" ;;
                digits) inv_digits="true" ;;
                specialChars) inv_special="true" ;;
                passwordHistory) inv_history="true" ;;
              esac
            else
              val=$((10#${arg}))
              case "${name}" in
                length) if [[ -z "${pp_length}" ]] || (( val < pp_length )); then pp_length="${val}"; fi ;;
                upperCase) if [[ -z "${pp_upper}" ]] || (( val < pp_upper )); then pp_upper="${val}"; fi ;;
                lowerCase) if [[ -z "${pp_lower}" ]] || (( val < pp_lower )); then pp_lower="${val}"; fi ;;
                digits) if [[ -z "${pp_digits}" ]] || (( val < pp_digits )); then pp_digits="${val}"; fi ;;
                specialChars) if [[ -z "${pp_special}" ]] || (( val < pp_special )); then pp_special="${val}"; fi ;;
                passwordHistory) if [[ -z "${pp_history}" ]] || (( val < pp_history )); then pp_history="${val}"; fi ;;
              esac
            fi
            ;;
        esac
      fi
    done <<< "${clauses_text}"

    check_pp_min() {
      local key="$1" label="$2" min_req="$3" inv="$4" cur="$5"
      if [[ "${inv}" == "true" ]]; then
        reasons+=("${label} ${key} 配置无效（需为 >= ${min_req} 的整数）")
      elif [[ -z "${cur}" ]]; then
        reasons+=("${label} ${key} 需 >= ${min_req}（当前：未配置）")
      elif (( cur < min_req )); then
        reasons+=("${label} ${key} 需 >= ${min_req}（当前：${cur}）")
      fi
    }
    check_pp_min "length" "口令最小长度" 10 "${inv_length}" "${pp_length}"
    check_pp_min "upperCase" "口令大写字母数" 1 "${inv_upper}" "${pp_upper}"
    check_pp_min "lowerCase" "口令小写字母数" 1 "${inv_lower}" "${pp_lower}"
    check_pp_min "digits" "口令数字位数" 1 "${inv_digits}" "${pp_digits}"
    check_pp_min "specialChars" "口令特殊字符数" 1 "${inv_special}" "${pp_special}"
    check_pp_min "passwordHistory" "口令历史限制" 5 "${inv_history}" "${pp_history}"

    if [[ "${has_not_username}" != "true" || "${inv_not_username}" == "true" ]]; then
      reasons+=("口令策略缺少 notUsername（禁止与用户名相同）")
    fi
  fi

  local int_re='^-?(0|[1-9][0-9]{0,8})$'
  if [[ "${cur_bf}" != "true" ]]; then
    reasons+=("防爆破保护 bruteForceProtected 需为 true（当前：${cur_bf:-未配置}）")
  fi
  if [[ -z "${cur_perm}" ]]; then
    reasons+=("锁定模式 permanentLockout 未配置（需为 false 临时锁定）")
  elif [[ "${cur_perm}" != "false" ]]; then
    reasons+=("锁定模式 permanentLockout 需为 false（当前：${cur_perm}）")
  fi
  if [[ -z "${cur_ff}" || ! "${cur_ff}" =~ ${int_re} ]]; then
    reasons+=("连续失败阈值 failureFactor 未配置（需在 1..5 之间）")
  elif (( cur_ff < 1 || cur_ff > 5 )); then
    reasons+=("连续失败阈值 failureFactor 需在 1..5 之间（当前：${cur_ff}）")
  fi
  if [[ -z "${cur_wait}" || ! "${cur_wait}" =~ ${int_re} ]]; then
    reasons+=("递增锁定等待 waitIncrementSeconds 未配置（需 >= 900 秒）")
  elif (( cur_wait < 900 )); then
    reasons+=("递增锁定等待 waitIncrementSeconds 需 >= 900 秒（当前：${cur_wait} 秒）")
  fi
  if [[ -z "${cur_max_wait}" || ! "${cur_max_wait}" =~ ${int_re} ]]; then
    reasons+=("最大锁定等待 maxFailureWaitSeconds 未配置（需 >= 1800 秒）")
  elif (( cur_max_wait < 1800 )); then
    reasons+=("最大锁定等待 maxFailureWaitSeconds 需 >= 1800 秒（当前：${cur_max_wait} 秒）")
  fi
  if [[ -z "${cur_max_delta}" || ! "${cur_max_delta}" =~ ${int_re} ]]; then
    reasons+=("失败计数窗口 maxDeltaTimeSeconds 未配置（需 >= 43200 秒）")
  elif (( cur_max_delta < 43200 )); then
    reasons+=("失败计数窗口 maxDeltaTimeSeconds 需 >= 43200 秒（当前：${cur_max_delta} 秒）")
  fi

  echo "=== Keycloak Realm 安全策略核查（${stage_label} | Realm=${cur_realm}）==="
  local diff_count=0
  print_field_diff() {
    local field="$1" cur="$2" tgt="$3" is_str="${4:-false}"
    local status="DIFF " cur_disp
    if [[ "${cur}" == "${tgt}" ]]; then
      status="MATCH"
    else
      diff_count=$((diff_count + 1))
    fi
    if [[ -z "${cur}" ]]; then
      if [[ "${is_str}" == "true" ]]; then
        cur_disp="<empty>"
      else
        cur_disp="<unset>"
      fi
    else
      cur_disp="${cur}"
    fi
    echo "  [${status}] ${field}:"
    echo "           当前值 = ${cur_disp}"
    echo "           基线值 = ${tgt}"
  }

  print_field_diff "passwordPolicy" "${cur_pp}" "${DTS_KC_PASSWORD_POLICY}" "true"
  print_field_diff "bruteForceProtected" "${cur_bf}" "${DTS_KC_BRUTE_FORCE_PROTECTED}"
  print_field_diff "permanentLockout" "${cur_perm}" "${DTS_KC_PERMANENT_LOCKOUT}"
  print_field_diff "failureFactor" "${cur_ff}" "${DTS_KC_FAILURE_FACTOR}"
  print_field_diff "waitIncrementSeconds" "${cur_wait}" "${DTS_KC_WAIT_INCREMENT_SECONDS}"
  print_field_diff "maxFailureWaitSeconds" "${cur_max_wait}" "${DTS_KC_MAX_FAILURE_WAIT_SECONDS}"
  print_field_diff "maxDeltaTimeSeconds" "${cur_max_delta}" "${DTS_KC_MAX_DELTA_TIME_SECONDS}"

  local compliant="true"
  if (( ${#reasons[@]} > 0 )); then
    compliant="false"
    echo "  [不合规项]:"
    local r
    for r in "${reasons[@]}"; do
      echo "    - ${r}"
    done
  fi
  local compliant_label="未加固 (NON_COMPLIANT)"
  if [[ "${compliant}" == "true" ]]; then
    compliant_label="已合规 (COMPLIANT)"
  fi
  echo "--- 汇总：差异项=${diff_count} | 合规状态=${compliant_label} ---"
  echo "__META__ READBACK_VERIFIED=true DIFF_COUNT=${diff_count} COMPLIANT=${compliant}"
}

evaluate_policy_json() {
  local json_input="$1" stage_label="$2"
  if [[ -z "${json_input//[[:space:]]/}" ]]; then
    log_err "从 Keycloak 读回的 Realm 策略为空，无法核实合规状态。"
    return 2
  fi
  if command -v python3 >/dev/null 2>&1; then
    evaluate_policy_json_python "${json_input}" "${stage_label}"
  else
    evaluate_policy_json_fallback "${json_input}" "${stage_label}"
  fi
}

parse_eval_and_display() {
  local output="$1"
  printf '%s\n' "${output}" | grep -v '^__META__ ' || true
}

extract_meta_field() {
  local output="$1" field="$2"
  printf '%s\n' "${output}" | awk -v key="${field}=" '
    /^__META__ / {
      for (i = 2; i <= NF; i++) {
        if (index($i, key) == 1) {
          print substr($i, length(key) + 1)
          exit
        }
      }
    }
  '
}

apply_policy_patch() {
  printf '{"passwordPolicy":%s,"bruteForceProtected":%s,"permanentLockout":%s,"failureFactor":%s,"waitIncrementSeconds":%s,"maxFailureWaitSeconds":%s,"maxDeltaTimeSeconds":%s}\n' \
    "$(dts_kc_json_string "${DTS_KC_PASSWORD_POLICY}")" \
    "${DTS_KC_BRUTE_FORCE_PROTECTED}" \
    "${DTS_KC_PERMANENT_LOCKOUT}" \
    "${DTS_KC_FAILURE_FACTOR}" \
    "${DTS_KC_WAIT_INCREMENT_SECONDS}" \
    "${DTS_KC_MAX_FAILURE_WAIT_SECONDS}" \
    "${DTS_KC_MAX_DELTA_TIME_SECONDS}" \
    | dts_kc_kcadm "${KC_CONTAINER}" update "realms/${KC_REALM}" --merge -f - >/dev/null
}

if ! BEFORE_JSON="$(fetch_realm_policy_json 2>&1)"; then
  log_err "读取 Realm '${KC_REALM}' 安全策略失败：${BEFORE_JSON}"
  exit 1
fi
if [[ -z "${BEFORE_JSON//[[:space:]]/}" ]]; then
  log_err "读取 Realm '${KC_REALM}' 安全策略失败：Keycloak 读回为空响应。"
  exit 1
fi

if ! BEFORE_EVAL="$(evaluate_policy_json "${BEFORE_JSON}" "当前现状")"; then
  log_err "核查 Realm '${KC_REALM}' 安全策略失败（读回验证未通过）。"
  exit 1
fi
parse_eval_and_display "${BEFORE_EVAL}"
BEFORE_READBACK="$(extract_meta_field "${BEFORE_EVAL}" "READBACK_VERIFIED")"
BEFORE_DIFF="$(extract_meta_field "${BEFORE_EVAL}" "DIFF_COUNT")"
BEFORE_COMPLIANT="$(extract_meta_field "${BEFORE_EVAL}" "COMPLIANT")"
if [[ "${BEFORE_READBACK}" != "true" || ! "${BEFORE_DIFF}" =~ ^[0-9]+$ || ( "${BEFORE_COMPLIANT}" != "true" && "${BEFORE_COMPLIANT}" != "false" ) ]]; then
  log_err "核查 Realm '${KC_REALM}' 安全策略失败：读回校验元数据不完整。"
  exit 1
fi

if [[ "${MODE}" == "dry-run" ]]; then
  if [[ "${BEFORE_DIFF}" == "0" ]]; then
    log_info "[DRY-RUN] Realm '${KC_REALM}' 已与协议基线完全一致（合规状态=${BEFORE_COMPLIANT}），未执行任何修改。"
  else
    log_info "[DRY-RUN] 检测到 ${BEFORE_DIFF} 项基线差异（合规状态=${BEFORE_COMPLIANT}），未执行任何修改。如需加固请附加 --apply 执行。"
  fi
  exit 0
fi

# --apply mode (idempotent)
if [[ "${BEFORE_DIFF}" == "0" && "${BEFORE_COMPLIANT}" == "true" ]]; then
  log_info "Realm '${KC_REALM}' 已与协议基线完全一致且合规，幂等跳过写入（合规状态=${BEFORE_COMPLIANT}）。"
  exit 0
fi

log_info "正在幂等应用安全策略基线到 Realm '${KC_REALM}' ..."
if ! apply_policy_patch; then
  log_err "更新 Realm '${KC_REALM}' 安全策略失败，请检查容器日志：docker logs ${KC_CONTAINER}"
  exit 1
fi

if ! AFTER_JSON="$(fetch_realm_policy_json 2>&1)"; then
  log_err "策略写入成功但复查读取失败：${AFTER_JSON}"
  exit 1
fi
if [[ -z "${AFTER_JSON//[[:space:]]/}" ]]; then
  log_err "策略已提交但从 Keycloak 读回验证失败：返回空响应。"
  exit 1
fi

if ! AFTER_EVAL="$(evaluate_policy_json "${AFTER_JSON}" "应用后复查")"; then
  log_err "策略已提交但应用后读回验证失败，请检查 Keycloak 配置或日志。"
  exit 1
fi
parse_eval_and_display "${AFTER_EVAL}"
AFTER_READBACK="$(extract_meta_field "${AFTER_EVAL}" "READBACK_VERIFIED")"
AFTER_DIFF="$(extract_meta_field "${AFTER_EVAL}" "DIFF_COUNT")"
AFTER_COMPLIANT="$(extract_meta_field "${AFTER_EVAL}" "COMPLIANT")"

if [[ "${AFTER_READBACK}" != "true" ]]; then
  log_err "策略已提交但未能从 Keycloak 读回核实，请检查 Keycloak 配置或日志。"
  exit 1
fi
if [[ "${AFTER_DIFF}" != "0" ]]; then
  log_err "应用后复查仍存在 ${AFTER_DIFF} 项差异，请检查 Keycloak 配置或日志。"
  exit 1
fi
if [[ "${AFTER_COMPLIANT}" != "true" ]]; then
  log_err "应用后复查未通过 D-06 合规基线检查（合规状态=${AFTER_COMPLIANT}），请检查策略配置。"
  exit 1
fi

log_info "Realm '${KC_REALM}' 安全策略基线应用并复查通过（读回校验=${AFTER_READBACK}，合规状态=${AFTER_COMPLIANT}）。"
log_info "说明：修改口令复杂度策略仅影响后续新设密码或改密，不会强制踢出当前已登录会话。"
