#!/usr/bin/env bash
# DTS 全平台统一部门编码迁移与回退正式 CLI 包装脚本 (V225-F5 / F10 S3)
# 命令：report | migrate [--dry-run] [--no-backfill] [--batch <id>] | rollback --batch <id> | complete
set -euo pipefail

BASE_URL="${DTS_ADMIN_BASE_URL:-http://127.0.0.1:8081}"
ADMIN_TOKEN="${DTS_ADMIN_TOKEN:-}"
SERVICE_NAME="${DTS_SERVICE_NAME:-}"
SERVICE_SECRET="${DTS_SERVICE_SECRET:-}"
INSECURE="false"
FAIL_ON_CONFLICTS="false"
DRY_RUN="false"
BACKFILL_LOCAL="true"
BATCH_ID=""
COMMAND=""

usage() {
  cat <<'EOF'
用法：
  bin/dts-dept-code-unify.sh <command> [options]

命令：
  report                                只读盘点组织与人员部门编码冲突（不改写任何数据）
  migrate [--dry-run] [--no-backfill] [--batch <id>]
                                        执行可恢复、幂等按行日志迁移（默认回填缺失本地 DTS- 编码）
  rollback --batch <id>                 按行原子回退指定批次（仅恢复全部迁移列未被业务修改的行）
  complete                              校验零阻断冲突后将 DEPT_CODE_UNIFIED 置为 COMPLETE

通用参数：
  --base-url <url>                      dts-admin 地址（默认 $DTS_ADMIN_BASE_URL 或 http://127.0.0.1:8081）
  --token-stdin                         从标准输入读取管理员 Bearer Token（避免在命令行暴露令牌）
  --fail-on-conflicts                   仅 report：当存在阻断冲突时以非零退出码返回
  --insecure                            跳过 HTTPS 证书校验（仅自签名测试环境）
  -h, --help                            显示帮助

环境变量：
  DTS_ADMIN_BASE_URL                    dts-admin 服务地址
  DTS_ADMIN_TOKEN                       管理员 JWT Bearer Token（ROLE_SYS_ADMIN）
  DTS_SERVICE_NAME / DTS_SERVICE_SECRET 可选内部服务头

说明：
  1. 禁止通过命令行参数直接传递令牌或密码；请使用 DTS_ADMIN_TOKEN 环境变量或 --token-stdin。
  2. 任一命令遇 HTTP 非 2xx、网络异常、接口错误或存在未解决阻断冲突（complete 返回 409）时，
     均返回非零退出码，便于停写升级流程自动阻断放行。
EOF
}

if [[ $# -eq 0 ]]; then
  usage >&2
  exit 2
fi

while [[ $# -gt 0 ]]; do
  case "$1" in
    report|migrate|rollback|complete)
      if [[ -n "${COMMAND}" ]]; then
        echo "错误：只能指定一个子命令（已指定 ${COMMAND}，收到 $1）" >&2
        exit 2
      fi
      COMMAND="$1"
      shift
      ;;
    --base-url)
      [[ $# -ge 2 ]] || { echo "错误：--base-url 需要参数" >&2; exit 2; }
      BASE_URL="$2"
      shift 2
      ;;
    --base-url=*)
      BASE_URL="${1#*=}"
      shift
      ;;
    --token-stdin)
      IFS= read -r ADMIN_TOKEN || true
      shift
      ;;
    --token|--token=*|--password|--password=*)
      echo "错误：禁止通过命令行参数传入令牌或密码，请使用 DTS_ADMIN_TOKEN 环境变量或 --token-stdin。" >&2
      exit 2
      ;;
    --dry-run)
      DRY_RUN="true"
      shift
      ;;
    --no-backfill)
      BACKFILL_LOCAL="false"
      shift
      ;;
    --batch)
      [[ $# -ge 2 ]] || { echo "错误：--batch 需要批次号参数" >&2; exit 2; }
      BATCH_ID="$2"
      shift 2
      ;;
    --batch=*)
      BATCH_ID="${1#*=}"
      shift
      ;;
    --fail-on-conflicts)
      FAIL_ON_CONFLICTS="true"
      shift
      ;;
    --insecure)
      INSECURE="true"
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "错误：未知参数 $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if [[ -z "${COMMAND}" ]]; then
  echo "错误：缺少子命令（report / migrate / rollback / complete）" >&2
  usage >&2
  exit 2
fi

if ! command -v curl >/dev/null 2>&1; then
  echo "错误：未找到 curl 命令，无法调用管理端接口。" >&2
  exit 1
fi

BASE_URL="${BASE_URL%/}"
API_PREFIX="${BASE_URL}/api/admin/dept-code-unification"

METHOD="GET"
ENDPOINT=""
PAYLOAD=""

case "${COMMAND}" in
  report)
    METHOD="GET"
    ENDPOINT="${API_PREFIX}/report"
    ;;
  migrate)
    METHOD="POST"
    ENDPOINT="${API_PREFIX}/migrate"
    if [[ -n "${BATCH_ID}" ]]; then
      SAFE_BATCH="${BATCH_ID//\"/}"
      PAYLOAD="{\"dryRun\":${DRY_RUN},\"backfillMissingLocalCodes\":${BACKFILL_LOCAL},\"batchId\":\"${SAFE_BATCH}\"}"
    else
      PAYLOAD="{\"dryRun\":${DRY_RUN},\"backfillMissingLocalCodes\":${BACKFILL_LOCAL}}"
    fi
    ;;
  rollback)
    if [[ -z "${BATCH_ID}" ]]; then
      echo "错误：rollback 必须提供 --batch <id>" >&2
      exit 2
    fi
    METHOD="POST"
    ENDPOINT="${API_PREFIX}/rollback"
    SAFE_BATCH="${BATCH_ID//\"/}"
    PAYLOAD="{\"batchId\":\"${SAFE_BATCH}\"}"
    ;;
  complete)
    METHOD="POST"
    ENDPOINT="${API_PREFIX}/complete"
    PAYLOAD="{}"
    ;;
esac

CURL_ARGS=(-sS -X "${METHOD}" -H "Accept: application/json")
if [[ "${INSECURE}" == "true" ]]; then
  CURL_ARGS+=(-k)
fi
if [[ -n "${ADMIN_TOKEN}" ]]; then
  CURL_ARGS+=(-H "Authorization: Bearer ${ADMIN_TOKEN}")
fi
if [[ -n "${SERVICE_NAME}" ]]; then
  CURL_ARGS+=(-H "X-DTS-Service: ${SERVICE_NAME}")
fi
if [[ -n "${SERVICE_SECRET}" ]]; then
  CURL_ARGS+=(-H "X-DTS-Service-Secret: ${SERVICE_SECRET}")
fi
if [[ "${METHOD}" == "POST" ]]; then
  CURL_ARGS+=(-H "Content-Type: application/json" -d "${PAYLOAD}")
fi

BODY_FILE="$(mktemp)"
trap 'rm -f "${BODY_FILE}"' EXIT

HTTP_CODE="$(curl "${CURL_ARGS[@]}" -o "${BODY_FILE}" -w '%{http_code}' "${ENDPOINT}")" || {
  echo "错误：调用 ${ENDPOINT} 失败（网络异常或服务不可达）" >&2
  exit 1
}

cat "${BODY_FILE}"
echo ""

if [[ ! "${HTTP_CODE}" =~ ^[0-9]+$ ]] || (( HTTP_CODE < 200 || HTTP_CODE >= 300 )); then
  echo "错误：${COMMAND} 执行失败，HTTP 状态码=${HTTP_CODE}" >&2
  exit 1
fi

if command -v python3 >/dev/null 2>&1; then
  python3 - "${COMMAND}" "${FAIL_ON_CONFLICTS}" "${BODY_FILE}" <<'PY'
import json, sys

command = sys.argv[1]
fail_on_conflicts = sys.argv[2] == "true"
body_path = sys.argv[3]

try:
    with open(body_path, "r", encoding="utf-8") as fh:
        payload = json.load(fh)
except Exception as exc:
    sys.stderr.write(f"错误：响应不是有效 JSON: {exc}\n")
    sys.exit(1)

status = str(payload.get("status", "")).upper()
if status and status not in ("SUCCESS", "200", "OK"):
    msg = payload.get("message") or "接口返回失败状态"
    sys.stderr.write(f"错误：{command} 返回失败状态 ({status}): {msg}\n")
    sys.exit(1)

data = payload.get("data") or {}
if command == "report" and fail_on_conflicts:
    summary = data.get("summary") or {}
    blocking = int(summary.get("blockingConflicts", 0) or 0)
    if blocking > 0:
        sys.stderr.write(f"错误：检测到 {blocking} 项阻断冲突，未通过只读预检。\n")
        sys.exit(3)

if command == "migrate":
    conflicts = int(data.get("conflictsSkipped", 0) or 0)
    if conflicts > 0:
        sys.stderr.write(f"警告：迁移跳过 {conflicts} 条冲突记录，请人工核对后再执行 complete。\n")
PY
fi
