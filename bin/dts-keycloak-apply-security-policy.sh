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

# Print field-by-field comparison against D-06 baseline and emit machine status (__META__ DIFF_COUNT=... COMPLIANT=...)
evaluate_policy_json() {
  local json_input="$1" stage_label="$2"
  if command -v python3 >/dev/null 2>&1; then
    local py_script
    py_script=$(cat <<'PY'
import json, sys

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

try:
    raw = json.loads(sys.stdin.read())
except Exception as exc:
    sys.stderr.write(f"[dts-kc-policy] ERROR: 解析 Realm 策略 JSON 失败: {exc}\n")
    sys.exit(2)

current = {
    "passwordPolicy": (raw.get("passwordPolicy") or "").strip() if isinstance(raw.get("passwordPolicy"), str) else "",
    "bruteForceProtected": bool(raw.get("bruteForceProtected", False)),
    "permanentLockout": bool(raw.get("permanentLockout", False)),
    "failureFactor": raw.get("failureFactor"),
    "waitIncrementSeconds": raw.get("waitIncrementSeconds"),
    "maxFailureWaitSeconds": raw.get("maxFailureWaitSeconds"),
    "maxDeltaTimeSeconds": raw.get("maxDeltaTimeSeconds"),
}

def is_compliant(p):
    if p["bruteForceProtected"] is not True:
        return False
    ff = p["failureFactor"]
    if not isinstance(ff, int) or isinstance(ff, bool) or ff < 1 or ff > 5:
        return False
    pp = p["passwordPolicy"]
    if not isinstance(pp, str) or not pp:
        return False
    required = ["length(", "upperCase", "lowerCase", "digits", "specialChars", "notUsername"]
    return all(token in pp for token in required)

print(f"=== Keycloak Realm 安全策略核查（{stage} | Realm={raw.get('realm', '?')}）===")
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

compliant = is_compliant(current)
print(f"--- 汇总：差异项={diff_count} | 合规状态={'已合规 (COMPLIANT)' if compliant else '未加固 (NON_COMPLIANT)'} ---")
print(f"__META__ DIFF_COUNT={diff_count} COMPLIANT={'true' if compliant else 'false'}")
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
  else
    # Fallback without python3: print raw JSON and detect basic compliance via grep
    echo "=== Keycloak Realm 安全策略核查（${stage_label} | 原始 JSON）==="
    echo "${json_input}"
    local compliant="false"
    if printf '%s' "${json_input}" | grep -q '"bruteForceProtected"[[:space:]]*:[[:space:]]*true' \
      && printf '%s' "${json_input}" | grep -qE '"failureFactor"[[:space:]]*:[[:space:]]*[1-5]([^0-9]|$)' \
      && printf '%s' "${json_input}" | grep -q 'length(' \
      && printf '%s' "${json_input}" | grep -q 'upperCase' \
      && printf '%s' "${json_input}" | grep -q 'lowerCase' \
      && printf '%s' "${json_input}" | grep -q 'digits' \
      && printf '%s' "${json_input}" | grep -q 'specialChars' \
      && printf '%s' "${json_input}" | grep -q 'notUsername'; then
      compliant="true"
    fi
    local diff_count="1"
    if [[ "${compliant}" == "true" ]] \
      && printf '%s' "${json_input}" | grep -Fq "${DTS_KC_PASSWORD_POLICY}" \
      && printf '%s' "${json_input}" | grep -q "\"failureFactor\"[[:space:]]*:[[:space:]]*${DTS_KC_FAILURE_FACTOR}" \
      && printf '%s' "${json_input}" | grep -q "\"waitIncrementSeconds\"[[:space:]]*:[[:space:]]*${DTS_KC_WAIT_INCREMENT_SECONDS}" \
      && printf '%s' "${json_input}" | grep -q "\"maxFailureWaitSeconds\"[[:space:]]*:[[:space:]]*${DTS_KC_MAX_FAILURE_WAIT_SECONDS}" \
      && printf '%s' "${json_input}" | grep -q "\"maxDeltaTimeSeconds\"[[:space:]]*:[[:space:]]*${DTS_KC_MAX_DELTA_TIME_SECONDS}"; then
      diff_count="0"
    fi
    echo "__META__ DIFF_COUNT=${diff_count} COMPLIANT=${compliant}"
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

BEFORE_EVAL="$(evaluate_policy_json "${BEFORE_JSON}" "当前现状")"
parse_eval_and_display "${BEFORE_EVAL}"
BEFORE_DIFF="$(extract_meta_field "${BEFORE_EVAL}" "DIFF_COUNT")"
BEFORE_COMPLIANT="$(extract_meta_field "${BEFORE_EVAL}" "COMPLIANT")"

if [[ "${MODE}" == "dry-run" ]]; then
  if [[ "${BEFORE_DIFF}" == "0" ]]; then
    log_info "[DRY-RUN] Realm '${KC_REALM}' 已与协议基线完全一致（合规状态=${BEFORE_COMPLIANT}），未执行任何修改。"
  else
    log_info "[DRY-RUN] 检测到 ${BEFORE_DIFF} 项基线差异（合规状态=${BEFORE_COMPLIANT}），未执行任何修改。如需加固请附加 --apply 执行。"
  fi
  exit 0
fi

# --apply mode (idempotent)
if [[ "${BEFORE_DIFF}" == "0" ]]; then
  log_info "Realm '${KC_REALM}' 已与协议基线完全一致，幂等跳过写入（合规状态=${BEFORE_COMPLIANT}）。"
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

AFTER_EVAL="$(evaluate_policy_json "${AFTER_JSON}" "应用后复查")"
parse_eval_and_display "${AFTER_EVAL}"
AFTER_DIFF="$(extract_meta_field "${AFTER_EVAL}" "DIFF_COUNT")"
AFTER_COMPLIANT="$(extract_meta_field "${AFTER_EVAL}" "COMPLIANT")"

if [[ "${AFTER_DIFF}" != "0" ]]; then
  log_err "应用后复查仍存在 ${AFTER_DIFF} 项差异，请检查 Keycloak 配置或日志。"
  exit 1
fi

log_info "Realm '${KC_REALM}' 安全策略基线应用并复查通过（合规状态=${AFTER_COMPLIANT}）。"
log_info "说明：修改口令复杂度策略仅影响后续新设密码或改密，不会强制踢出当前已登录会话。"
