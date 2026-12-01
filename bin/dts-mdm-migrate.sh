#!/usr/bin/env bash
# DTS 独立主数据模块（dts-mdm）存量搬迁、对账与按行回退 CLI 包装脚本（V225-F6 / S5-T01）
# 支持子命令：import / reconcile / rollback，均支持 --dry-run，不直接跨库写业务表。
set -euo pipefail

DTS_MDM_BASE_URL="${DTS_MDM_BASE_URL:-http://127.0.0.1:8089}"
DTS_MDM_SERVICE="${DTS_MDM_SERVICE:-dts-mdm-cli}"
DTS_MDM_TOKEN="${DTS_MDM_TOKEN:-}"
DTS_MDM_TOKEN_FILE="${DTS_MDM_TOKEN_FILE:-}"
CURL_TIMEOUT="${DTS_MDM_CURL_TIMEOUT:-60}"

usage() {
  cat <<'EOF'
用法：
  bin/dts-mdm-migrate.sh <import|reconcile|rollback> [选项]

子命令：
  import     向 dts-mdm 导入存量组织/人员/导入明细快照（调用 POST /api/internal/mdm/v1/migration/import）
  reconcile  以源端预期快照与 dts-mdm 现态逐条对账（调用 POST /api/internal/mdm/v1/migration/reconcile）
  rollback   按 batchId 执行按行安全回退，自动跳过业务已修改行（调用 POST /api/internal/mdm/v1/migration/rollback）

通用选项：
  --base-url <url>        dts-mdm 地址（默认取 DTS_MDM_BASE_URL 或 http://127.0.0.1:8089）
  --service <name>        X-DTS-Service 调用方标识（默认 dts-mdm-cli）
  --token-file <path>     从文件读取 X-DTS-Service-Token（避免命令行参数泄露；也可设置环境变量 DTS_MDM_TOKEN）
  --dry-run               预演模式（import / rollback 生效，不修改 dts_mdm 数据）
  -h, --help              显示帮助

子命令选项：
  import:
    --file <path>         存量导出 JSON 文件路径（包含 orgs/persons/importDetails，支持 "-" 从 stdin 读取）
    --batch-id <id>       覆盖/指定迁移批次号 batchId（可选）
  reconcile:
    --file <path>         对账预期 JSON 文件路径（包含 expectedOrgs/expectedPersons，支持 "-" 从 stdin 读取）
  rollback:
    --batch-id <id>       待回退的迁移批次号（必填）

安全约束：
  - 禁止通过命令行 --token 参数传入服务令牌，请通过环境变量 DTS_MDM_TOKEN 或 --token-file 传入。
  - 复检（reconcile）通过前，请保持对外网关与业务写入口关闭；失败时返回非 0 退出码。
EOF
}

if [[ $# -lt 1 ]]; then
  usage >&2
  exit 2
fi

SUBCMD="$1"
shift

case "${SUBCMD}" in
  -h|--help)
    usage
    exit 0
    ;;
  import|reconcile|rollback)
    ;;
  *)
    echo "错误：不支持的子命令 '${SUBCMD}'，仅支持 import | reconcile | rollback。" >&2
    usage >&2
    exit 2
    ;;
esac

PAYLOAD_FILE=""
BATCH_ID=""
DRY_RUN="false"

while [[ $# -gt 0 ]]; do
  case "$1" in
    -h|--help)
      usage
      exit 0
      ;;
    --base-url)
      DTS_MDM_BASE_URL="${2:?--base-url 缺少参数}"
      shift 2
      ;;
    --service)
      DTS_MDM_SERVICE="${2:?--service 缺少参数}"
      shift 2
      ;;
    --token-file)
      DTS_MDM_TOKEN_FILE="${2:?--token-file 缺少参数}"
      shift 2
      ;;
    --token|--token=*)
      echo "错误：禁止通过命令行参数传入服务令牌，请使用环境变量 DTS_MDM_TOKEN 或 --token-file。" >&2
      exit 2
      ;;
    --file)
      PAYLOAD_FILE="${2:?--file 缺少参数}"
      shift 2
      ;;
    --batch-id)
      BATCH_ID="${2:?--batch-id 缺少参数}"
      shift 2
      ;;
    --dry-run)
      DRY_RUN="true"
      shift
      ;;
    *)
      echo "错误：未知参数 '$1'" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if ! command -v curl >/dev/null 2>&1; then
  echo "错误：未找到 curl 命令。" >&2
  exit 1
fi

if [[ -n "${DTS_MDM_TOKEN_FILE}" ]]; then
  if [[ ! -r "${DTS_MDM_TOKEN_FILE}" ]]; then
    echo "错误：无法读取令牌文件 '${DTS_MDM_TOKEN_FILE}'。" >&2
    exit 1
  fi
  DTS_MDM_TOKEN="$(tr -d '\r\n' < "${DTS_MDM_TOKEN_FILE}")"
fi

if [[ -z "${DTS_MDM_TOKEN}" ]]; then
  echo "错误：未提供服务令牌，请设置环境变量 DTS_MDM_TOKEN 或使用 --token-file。" >&2
  exit 2
fi

BASE_URL="${DTS_MDM_BASE_URL%/}"
TMP_REQ="$(mktemp)"
TMP_RESP="$(mktemp)"
cleanup() {
  rm -f "${TMP_REQ}" "${TMP_RESP}"
}
trap cleanup EXIT

prepare_import_payload() {
  if [[ -z "${PAYLOAD_FILE}" ]]; then
    echo "错误：import 子命令必须提供 --file <json路径|->。" >&2
    exit 2
  fi
  if [[ "${PAYLOAD_FILE}" == "-" ]]; then
    cat > "${TMP_REQ}"
  else
    if [[ ! -r "${PAYLOAD_FILE}" ]]; then
      echo "错误：无法读取文件 '${PAYLOAD_FILE}'。" >&2
      exit 1
    fi
    cp "${PAYLOAD_FILE}" "${TMP_REQ}"
  fi
  if command -v python3 >/dev/null 2>&1; then
    python3 - "${TMP_REQ}" "${BATCH_ID}" "${DRY_RUN}" <<'PY'
import json, sys
path, batch_id, dry_run = sys.argv[1], sys.argv[2], sys.argv[3] == "true"
with open(path, "r", encoding="utf-8") as fh:
    data = json.load(fh)
if not isinstance(data, dict):
    raise SystemExit("错误：import 输入 JSON 顶层必须是对象")
if batch_id:
    data["batchId"] = batch_id
data["dryRun"] = dry_run
with open(path, "w", encoding="utf-8") as fh:
    json.dump(data, fh, ensure_ascii=False)
PY
  elif [[ "${DRY_RUN}" == "true" || -n "${BATCH_ID}" ]]; then
    echo "警告：未检测到 python3，将按原始 JSON 原样发送（请确认文件中已包含 dryRun 与 batchId）。" >&2
  fi
}

prepare_reconcile_payload() {
  if [[ -z "${PAYLOAD_FILE}" ]]; then
    echo "错误：reconcile 子命令必须提供 --file <json路径|->。" >&2
    exit 2
  fi
  if [[ "${PAYLOAD_FILE}" == "-" ]]; then
    cat > "${TMP_REQ}"
  else
    if [[ ! -r "${PAYLOAD_FILE}" ]]; then
      echo "错误：无法读取文件 '${PAYLOAD_FILE}'。" >&2
      exit 1
    fi
    cp "${PAYLOAD_FILE}" "${TMP_REQ}"
  fi
}

prepare_rollback_payload() {
  if [[ -z "${BATCH_ID}" ]]; then
    echo "错误：rollback 子命令必须提供 --batch-id <批次号>。" >&2
    exit 2
  fi
  if command -v python3 >/dev/null 2>&1; then
    python3 - "${TMP_REQ}" "${BATCH_ID}" "${DRY_RUN}" <<'PY'
import json, sys
path, batch_id, dry_run = sys.argv[1], sys.argv[2], sys.argv[3] == "true"
with open(path, "w", encoding="utf-8") as fh:
    json.dump({"batchId": batch_id, "dryRun": dry_run}, fh, ensure_ascii=False)
PY
  else
    printf '{"batchId":"%s","dryRun":%s}\n' "${BATCH_ID}" "${DRY_RUN}" > "${TMP_REQ}"
  fi
}

ENDPOINT=""
case "${SUBCMD}" in
  import)
    ENDPOINT="${BASE_URL}/api/internal/mdm/v1/migration/import"
    prepare_import_payload
    ;;
  reconcile)
    ENDPOINT="${BASE_URL}/api/internal/mdm/v1/migration/reconcile"
    prepare_reconcile_payload
    ;;
  rollback)
    ENDPOINT="${BASE_URL}/api/internal/mdm/v1/migration/rollback"
    prepare_rollback_payload
    ;;
esac

HTTP_CODE="$(curl -sS --max-time "${CURL_TIMEOUT}" \
  -o "${TMP_RESP}" \
  -w '%{http_code}' \
  -X POST "${ENDPOINT}" \
  -H "Content-Type: application/json" \
  -H "Accept: application/json" \
  -H "X-DTS-Service: ${DTS_MDM_SERVICE}" \
  -H "X-DTS-Service-Token: ${DTS_MDM_TOKEN}" \
  --data-binary "@${TMP_REQ}")"

cat "${TMP_RESP}"
echo ""

if [[ "${HTTP_CODE}" -lt 200 || "${HTTP_CODE}" -ge 300 ]]; then
  echo "错误：dts-mdm ${SUBCMD} 请求失败（HTTP ${HTTP_CODE}）。" >&2
  exit 1
fi

if command -v python3 >/dev/null 2>&1; then
  python3 - "${SUBCMD}" "${TMP_RESP}" "${DRY_RUN}" <<'PY'
import json, sys
subcmd, resp_path, dry_run = sys.argv[1], sys.argv[2], sys.argv[3] == "true"
with open(resp_path, "r", encoding="utf-8") as fh:
    body = json.load(fh)
if body.get("status") != 200:
    sys.stderr.write(f"错误：接口返回失败状态 status={body.get('status')} code={body.get('code')}\n")
    sys.exit(1)
data = body.get("data") or {}
if subcmd == "import":
    conflicts = data.get("conflicts") or []
    if conflicts:
        sys.stderr.write(f"错误：存量迁移检测到 {len(conflicts)} 项冲突，未写入目标库。\n")
        sys.exit(3)
    if not dry_run and not data.get("applied"):
        sys.stderr.write("错误：存量迁移未应用。\n")
        sys.exit(3)
elif subcmd == "reconcile":
    if not data.get("matched"):
        diffs = data.get("diffs") or []
        sys.stderr.write(f"错误：对账未通过，存在 {len(diffs)} 处差异，请勿开启对外入口。\n")
        sys.exit(4)
PY
fi
