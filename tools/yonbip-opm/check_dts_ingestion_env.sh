#!/usr/bin/env bash
# ==============================================================================
# DTS dts-ingestion 容器与 ERP 数据源配置快速自检脚本（只读、全脱敏）
# 适用场景：在现场或 84.99 宿主机核对：
#   1. 当前运行的 dts-ingestion 容器镜像 ID / 源码提交 / 架构 / 健康状态
#   2. 容器内 ApiHttpEngine.class 字节码是否包含 API 修复与诊断日志
#   3. dts_platform 库中 HTTP API 数据源的非密文配置结构（自动脱敏密钥/签名）
#   4. dts-ingestion 的 API 诊断日志（event=api_*，默认最近 24 小时，全量另存文件）
#   5. 最近 30 分钟 dts-ingestion / dts-platform 其他告警摘录（脱敏）
# 用法: bash check_dts_ingestion_env.sh [报告文件]
#   报告: ./dts-ingestion-env-check-<时间>.txt
#   API 诊断日志全量: <报告文件去掉 .txt>-api-events.log（两个文件都需传回）
# 可选环境变量: DTS_INGESTION_CONTAINER / DTS_PLATFORM_CONTAINER / DTS_PG_CONTAINER /
#   DTS_PG_USER / DTS_PG_DB / DTS_LOG_SINCE（默认 30m）/ DTS_API_LOG_SINCE（默认 24h）
# ==============================================================================
set -euo pipefail

INGESTION_CONTAINER="${DTS_INGESTION_CONTAINER:-}"
PLATFORM_CONTAINER="${DTS_PLATFORM_CONTAINER:-}"
PG_CONTAINER="${DTS_PG_CONTAINER:-}"
PG_USER="${DTS_PG_USER:-postgres}"
PG_DB="${DTS_PG_DB:-dts_platform}"
SINCE_WINDOW="${DTS_LOG_SINCE:-30m}"
API_SINCE_WINDOW="${DTS_API_LOG_SINCE:-24h}"
REPORT_FILE="${1:-./dts-ingestion-env-check-$(date +%Y%m%d-%H%M%S).txt}"
API_EVENTS_FILE="${REPORT_FILE%.txt}-api-events.log"
# Lines that repeat every few seconds and would crowd out API diagnostics in short excerpts.
NOISE_EVENTS='event=(ingestion_cancel_stop_observation_failed|cancel_target_observation_failed)'
# Defence in depth: event=api_* lines are already sanitized by dts-ingestion; mask any stray secret-like value.
redact() {
  sed -E 's/(client_secret|signature|access_token|password|token)=[^&" ]+/\1=***REDACTED***/Ig'
}

find_container() {
  local pattern="$1"
  docker ps --format '{{.Names}}' 2>/dev/null | grep -E "$pattern" | head -n 1 || true
}

if [[ -z "$INGESTION_CONTAINER" ]]; then
  INGESTION_CONTAINER="$(find_container 'dts[-_]ingestion')"
fi
if [[ -z "$PLATFORM_CONTAINER" ]]; then
  PLATFORM_CONTAINER="$(find_container 'dts[-_]platform(_1|-1|$)')"
fi
if [[ -z "$PG_CONTAINER" ]]; then
  PG_CONTAINER="$(find_container 'dts[-_]pg')"
fi

run_check() {
  echo "================================================================================"
  echo "DTS 运行环境与 ERP API 连接只读自检报告"
  echo "采集时间: $(date '+%Y-%m-%d %H:%M:%S %z')"
  echo "主机信息: $(hostname) | $(uname -m) | $(uname -r)"
  echo "================================================================================"
  echo ""

  echo "[1] 关键容器状态"
  docker ps --format 'table {{.Names}}\t{{.Image}}\t{{.Status}}' 2>/dev/null | grep -E 'NAMES|ingestion|platform|pg|proxy' || echo "  (未检测到 Docker 或无匹配容器)"
  echo ""

  echo "[2] dts-ingestion 镜像与字节码特性核验"
  if [[ -n "$INGESTION_CONTAINER" ]]; then
    echo "  容器名称: ${INGESTION_CONTAINER}"
    docker inspect "$INGESTION_CONTAINER" --format \
      '  运行状态: {{.State.Status}} | 健康状态: {{if .State.Health}}{{.State.Health.Status}}{{else}}N/A{{end}} | 启动时间: {{.State.StartedAt}}
  配置镜像: {{.Config.Image}}
  镜像 ID : {{.Image}}'
    local img_id
    img_id="$(docker inspect "$INGESTION_CONTAINER" --format '{{.Image}}')"
    docker inspect "$img_id" --format \
      '  镜像架构: {{.Architecture}} | 创建时间: {{.Created}} | RepoTags: {{.RepoTags}}
  镜像标签: {{json .Config.Labels}}'

    echo "  环境代理/私网目标配置（已过滤敏感项）:"
    docker inspect "$INGESTION_CONTAINER" --format '{{range .Config.Env}}{{println .}}{{end}}' \
      | grep -iE '^(HTTP_PROXY|HTTPS_PROXY|NO_PROXY|http_proxy|https_proxy|no_proxy|DTS_INGESTION_API|DTS_API_)' \
      | sed -E 's/(SECRET|TOKEN|PASSWORD|KEY)=.*/\1=***REDACTED***/Ig' \
      | sed 's/^/    /' || echo "    (无自定义代理或 API 覆盖变量)"

    echo "  ApiHttpEngine.class 字节码检查:"
    local tmp_jar
    tmp_jar="$(mktemp /tmp/dts-ing-check-XXXXXX.jar)"
    trap 'rm -f "$tmp_jar"' RETURN
    if docker cp "${INGESTION_CONTAINER}:/app/app.jar" "$tmp_jar" 2>/dev/null; then
      python3 - "$tmp_jar" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as zf:
    cls = "BOOT-INF/classes/com/yuzhi/dts/ingestion/service/etl/api/ApiHttpEngine.class"
    if cls not in zf.namelist():
        print("    [WARN] 未找到 ApiHttpEngine.class")
    else:
        data = zf.read(cls)
        checks = [
            ("cf166b3ca (诊断明细 businessFailureMessage)", b"businessFailureMessage"),
            ("cf166b3ca (纯数字错误码 DECIMAL_BUSINESS_CODE)", b"DECIMAL_BUSINESS_CODE"),
            ("47263610e (HTTP 200 令牌过期识别 hasTokenExpiredHint)", b"hasTokenExpiredHint"),
            ("47263610e (expires_in 毫秒/时间戳解析 resolveDeclaredExpiresAt)", b"resolveDeclaredExpiresAt"),
            ("47263610e (令牌过期消息正则 TOKEN_EXPIRED_MESSAGE)", b"TOKEN_EXPIRED_MESSAGE"),
            ("f8b959ccb (API 诊断日志 event=api_http_call_*)", b"event=api_http_call_validation_failed"),
            ("签名来源与请求体指纹 (sig_source / req_body_sha8)", b"req_body_sha8"),
        ]
        all_ok = True
        for label, needle in checks:
            ok = needle in data
            all_ok = all_ok and ok
            print(f"    - {label}: {'PRESENT (已包含)' if ok else 'ABSENT (缺失!)'}")
        if not all_ok:
            print("    [结论] 当前运行镜像缺少上面标为 ABSENT 的修复或诊断日志；第 4 节可能没有 API 诊断日志，请升级到包含这些提交的 dts-ingestion 镜像。")
        else:
            print("    [结论] 当前运行镜像已包含 API 修复和诊断日志（含签名来源与请求体指纹）。")
PY
    else
      echo "    [WARN] 无法读取容器内 /app/app.jar（容器路径不同或权限受限）"
    fi
    rm -f "$tmp_jar"
  else
    echo "  [WARN] 未找到运行中的 dts-ingestion 容器"
  fi
  echo ""

  echo "[3] dts_platform 中已登记的 HTTP API 数据源（已强制脱敏）"
  if [[ -n "$PG_CONTAINER" ]]; then
    local pg_rows=""
    pg_rows="$(docker exec "$PG_CONTAINER" psql -U "$PG_USER" -d "$PG_DB" -At -F $'\t' -c "
      SELECT id, name, type, connector_key, status, coalesce(last_verified_at::text, ''), (secure_props IS NOT NULL), coalesce(props, '{}')
      FROM infra_data_source
      WHERE lower(coalesce(type, '')) = 'httpreader' OR lower(coalesce(connector_key, '')) LIKE '%http%'
      ORDER BY last_modified_date DESC NULLS LAST;
    " 2>&1 || true)"
    PG_ROWS="$pg_rows" python3 - <<'PY'
import json, os

SENSITIVE_KEY_PARTS = ("secret", "password", "token", "signature", "pubkey", "appsecret", "apikey")
SAFE_KEYS = {"tokenPath", "tokenHeader", "tokenHeaderName", "tokenPlacement", "tokenPrefix", "expiresInPath", "connectorKey"}

def mask(obj):
    if isinstance(obj, dict):
        out = {}
        for k, v in obj.items():
            kl = k.lower()
            if k not in SAFE_KEYS and any(p in kl for p in SENSITIVE_KEY_PARTS):
                if isinstance(v, str) and v:
                    out[k] = f"***REDACTED(len={len(v)})***"
                elif isinstance(v, dict):
                    out[k] = {sk: "***REDACTED***" for sk in v.keys()}
                else:
                    out[k] = "***REDACTED***" if v else v
            else:
                out[k] = mask(v)
        return out
    if isinstance(obj, list):
        return [mask(x) for x in obj]
    if isinstance(obj, str) and "?" in obj and "=" in obj:
        base, q = obj.split("?", 1)
        pairs = []
        for item in q.split("&"):
            if "=" in item:
                k, v = item.split("=", 1)
                if k.lower() in {"client_secret", "signature", "password", "token", "access_token"}:
                    pairs.append(f"{k}={v if v.startswith('{{') else f'***REDACTED(len={len(v)})***'}")
                else:
                    pairs.append(item)
            else:
                pairs.append(item)
        return base + "?" + "&".join(pairs)
    return obj

raw = os.environ.get("PG_ROWS", "")
lines = [l for l in raw.splitlines() if l.strip()]
if not lines:
    print("  (未查询到 HTTP API 数据源，或库名/用户名不同)")
for idx, line in enumerate(lines, 1):
    parts = line.split("\t", 7)
    if len(parts) < 8:
        print(f"  [WARN] 查询输出: {line[:200]}")
        continue
    ds_id, name, ds_type, conn_key, status, verified, has_sec, props_raw = parts
    print(f"  --- 数据源 #{idx}: {name} (id={ds_id}) ---")
    print(f"  type={ds_type} | connector_key={conn_key} | status={status} | last_verified_at={verified or '-'} | has_secure_props={has_sec}")
    try:
        props = json.loads(props_raw)
        summary = {
            "baseUrl": props.get("baseUrl"),
            "authProvider": props.get("authProvider"),
            "auth": props.get("auth"),
            "requestPolicy": props.get("requestPolicy"),
            "tls": props.get("tls"),
            "defaultHeaders": props.get("defaultHeaders"),
            "resources": props.get("resources"),
        }
        print(json.dumps(mask(summary), ensure_ascii=False, indent=4))
    except Exception as e:
        print(f"  [WARN] props JSON 解析失败: {e}")
PY
  else
    echo "  [WARN] 未找到运行中的 PostgreSQL 容器（可通过 DTS_PG_CONTAINER 指定）"
  fi
  echo ""

  echo "[4] dts-ingestion API 诊断日志（最近 ${API_SINCE_WINDOW}，event=api_*）"
  set +o pipefail
  if [[ -n "$INGESTION_CONTAINER" ]]; then
    docker logs --since "$API_SINCE_WINDOW" "$INGESTION_CONTAINER" 2>&1 | grep -aE 'event=api_' | redact > "$API_EVENTS_FILE"
    local api_total
    api_total="$(wc -l < "$API_EVENTS_FILE" | tr -d ' ')"
    echo "  全量已另存: ${API_EVENTS_FILE}（${api_total} 行，请与本报告一起传回）"
    if [[ "$api_total" == "0" ]]; then
      echo "  (没有 event=api_ 日志：期间未做连接测试/采集，或第 2 节显示镜像缺少诊断日志)"
    else
      echo "  --- 各事件出现次数 ---"
      sed -nE 's/.*(event=api_[a-z0-9_]+).*/\1/p' "$API_EVENTS_FILE" | sort | uniq -c | sort -rn | sed 's/^/  /'
      echo "  --- 最近 30 条失败/异常事件（校验失败、HTTP 错误、登录失败、解析失败等） ---"
      grep -aE 'event=api_[a-z0-9_]*(failed|error|rejected|missing_token|blocked|too_large|incomplete|token_expired)' "$API_EVENTS_FILE" \
        | tail -n 30 | sed 's/^/  /'
      echo "  --- 最近 10 条业务调用（看 sig_source / req_body_sha8 / has_opm_sig / token_source） ---"
      grep -aE 'event=api_http_call_' "$API_EVENTS_FILE" | tail -n 10 | sed 's/^/  /'
      echo "  --- 最近 5 条登录 ---"
      grep -aE 'event=api_jwt_login_' "$API_EVENTS_FILE" | tail -n 5 | sed 's/^/  /'
    fi
  else
    echo "  [WARN] 未找到运行中的 dts-ingestion 容器"
  fi
  set -o pipefail
  echo ""

  echo "[5] 最近 ${SINCE_WINDOW} dts-ingestion / dts-platform 其他告警摘录（已过滤敏感串，已去掉 event=api_ 和高频重复告警）"
  set +o pipefail
  if [[ -n "$INGESTION_CONTAINER" ]]; then
    echo "  --- ${INGESTION_CONTAINER} ---"
    local ing_logs=""
    ing_logs="$(docker logs --since "$SINCE_WINDOW" "$INGESTION_CONTAINER" 2>&1 \
      | grep -avE "event=api_|${NOISE_EVENTS}" \
      | grep -iE 'API_RUNTIME|API_SNAPSHOT|jwt|opm|accesstoken|invalid_sample|ERROR|WARN' \
      | tail -n 40 \
      | redact)"
    if [[ -n "$ing_logs" ]]; then
      printf '%s\n' "$ing_logs" | sed 's/^/  /'
    else
      echo "  (最近 ${SINCE_WINDOW} 无匹配告警/报错日志)"
    fi
    local noise_count
    noise_count="$(docker logs --since "$SINCE_WINDOW" "$INGESTION_CONTAINER" 2>&1 | grep -acE "${NOISE_EVENTS}" || true)"
    echo "  (已略去高频重复告警 ${noise_count:-0} 条)"
  fi
  if [[ -n "$PLATFORM_CONTAINER" ]]; then
    echo "  --- ${PLATFORM_CONTAINER} (数据源测试审计) ---"
    local plat_logs=""
    plat_logs="$(docker logs --since "$SINCE_WINDOW" "$PLATFORM_CONTAINER" 2>&1 \
      | grep -iE '测试数据源连接|foundation\.dataSources|API_RUNTIME|invalid_sample|ERROR' \
      | tail -n 25)"
    if [[ -n "$plat_logs" ]]; then
      printf '%s\n' "$plat_logs" | sed 's/^/  /'
    else
      echo "  (最近 ${SINCE_WINDOW} 无匹配数据源测试日志)"
    fi
  fi
  set -o pipefail
  echo ""
  echo "================================================================================"
  echo "自检结束。报告已保存到: ${REPORT_FILE}"
  echo "================================================================================"
}

run_check | tee "$REPORT_FILE"
