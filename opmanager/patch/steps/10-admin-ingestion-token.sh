#!/usr/bin/env bash
# services: dts-admin dts-ingestion
# 管理端调用接入服务的凭据 DTS_ADMIN_TO_INGESTION_TOKEN（1121 起 dts-admin 与 dts-ingestion 都需要）。
# 现场没有或为空时，为本现场单独生成 64 位十六进制值写入 .env；已有则保持不变。值不打印。
# compose 中的映射由同一补丁带来的 compose 文件提供（make-patch --include docker-compose.legacy.yml）。
# .env 由 upgrade.sh 在 apply 前整体备份、rollback 时整体恢复，这里不另做回滚。
set -euo pipefail

KEY=DTS_ADMIN_TO_INGESTION_TOKEN
ENV_FILE="$DTS_TARGET/.env"

current() {
  sed -n "s/^$KEY=//p" "$ENV_FILE" | tail -n 1 | tr -d '\r' | sed -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'$/\1/"
}

case "$1" in
  plan)
    if [[ -n "$(current)" ]]; then echo "现场已有 $KEY，保持不变"; else echo "现场没有 $KEY，apply 时为本现场生成"; fi
    ;;
  apply)
    if [[ -n "$(current)" ]]; then
      echo "  现场已有 $KEY，保持不变"
      exit 0
    fi
    token=$(od -An -N32 -tx1 /dev/urandom | tr -d '[:space:]')
    [[ ${#token} == 64 ]] || { echo "无法生成 $KEY" >&2; exit 1; }
    tmp=$(mktemp "$DTS_TARGET/.env.token-XXXXXX")
    { grep -v "^$KEY=" "$ENV_FILE" || true; printf '%s=%s\n' "$KEY" "$token"; } > "$tmp"
    chmod --reference="$ENV_FILE" "$tmp"
    mv "$tmp" "$ENV_FILE"
    : > "$DTS_STEP_BACKUP/generated"
    echo "  已为本现场生成 $KEY（写入 .env，不显示）"
    ;;
  check)
    value=$(current)
    [[ -n "$value" ]] || { echo "  .env 中没有 $KEY" >&2; exit 1; }
    for service in dts-admin dts-ingestion; do
      # shellcheck disable=SC2086 # DTS_COMPOSE_CMD 是 "docker compose" 或 "docker-compose"
      seen=$(cd "$DTS_TARGET" && $DTS_COMPOSE_CMD -f "$DTS_COMPOSE_FILE" exec -T "$service" printenv "$KEY" | tr -d '\r\n')
      if [[ "$seen" != "$value" ]]; then
        echo "  $service 中的 $KEY 与 .env 不一致（需要重建 $service）" >&2
        exit 1
      fi
    done
    echo "  dts-admin 与 dts-ingestion 使用同一份 $KEY"
    ;;
  rollback)
    echo "  .env 由补丁备份整体恢复"
    ;;
  *) echo "用法：$0 plan|apply|check|rollback" >&2; exit 2 ;;
esac
