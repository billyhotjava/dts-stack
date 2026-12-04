#!/usr/bin/env bash
# services: dts-pg dts-mdm
# 首次引入 dts-mdm：为现场建立 dts_mdm 库和用户。
# PG_DB_MDM、PG_USER_MDM、IMAGE_DTS_MDM、PG_PWD_MDM 由同一补丁的 env.add 写入 .env。compose 中 PG_PWD_MDM 为必填，
# upgrade.sh 在执行本步骤之前就用 .env + env.add 校验新 compose，所以出包时必须把为该现场单独生成的 PG_PWD_MDM
# 放进 env.add（包文件 chmod 600，不跨现场复用）。.env 已有该键时这里保持不变；仍缺失时才在这里生成，值不打印。
# 新 compose（make-patch --include docker-compose.legacy.yml）把 PG_*_MDM 传给 dts-pg。这里先用新配置重建 dts-pg，
# 再执行 dts-pg 自带的 99-ensure-users-runtime.sh 按 PG_DB_* 补齐库和用户；已有的库和用户保持不变，只刷新口令。
# .env 由 upgrade.sh 在 apply 前整体备份、rollback 时整体恢复；回滚不删除 dts_mdm 库，库里只有 dts-mdm 自己的数据。
set -euo pipefail

KEY=PG_PWD_MDM
ENV_FILE="$DTS_TARGET/.env"

env_value() {
  sed -n "s/^$1=//p" "$ENV_FILE" | tail -n 1 | tr -d '\r' | sed -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'$/\1/"
}

compose() {
  # shellcheck disable=SC2086 # DTS_COMPOSE_CMD 是 "docker compose" 或 "docker-compose"
  (cd "$DTS_TARGET" && $DTS_COMPOSE_CMD -f "$DTS_COMPOSE_FILE" "$@")
}

wait_pg_healthy() {
  local id health deadline=$((SECONDS + 300))
  while :; do
    id=$(compose ps -q dts-pg | sed -n '1p')
    health=$([[ -n "$id" ]] && docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{end}}' "$id" || true)
    [[ "$health" == healthy ]] && return 0
    (( SECONDS < deadline )) || { echo "  dts-pg 300 秒内未就绪（当前：${health:-无容器}）" >&2; return 1; }
    sleep 5
  done
}

db_exists() {
  local db
  db=$(env_value PG_DB_MDM)
  [[ -n "$db" ]] || return 1
  compose exec -T dts-pg sh -c 'psql -h 127.0.0.1 -U "$POSTGRES_USER" -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname = '"'$db'"'"' |
    grep -q 1
}

case "$1" in
  plan)
    if [[ -n "$(env_value "$KEY")" ]]; then echo "现场已有 $KEY，保持不变"; else echo "现场没有 $KEY，apply 时为本现场生成"; fi
    echo "apply 时用新配置重建 dts-pg，并补齐 PG_DB_* 声明的库和用户（含 dts_mdm）"
    ;;
  apply)
    if [[ -z "$(env_value "$KEY")" ]]; then
      pwd_value=$(od -An -N24 -tx1 /dev/urandom | tr -d '[:space:]')
      [[ ${#pwd_value} == 48 ]] || { echo "无法生成 $KEY" >&2; exit 1; }
      tmp=$(mktemp "$DTS_TARGET/.env.mdm-XXXXXX")
      { grep -v "^$KEY=" "$ENV_FILE" || true; printf '%s=%s\n' "$KEY" "$pwd_value"; } > "$tmp"
      chmod --reference="$ENV_FILE" "$tmp"
      mv "$tmp" "$ENV_FILE"
      : > "$DTS_STEP_BACKUP/generated"
      echo "  已为本现场生成 $KEY（写入 .env，不显示）"
    else
      echo "  现场已有 $KEY，保持不变"
    fi
    compose up -d --no-deps dts-pg
    wait_pg_healthy
    compose exec -T dts-pg bash /docker-entrypoint-initdb.d/99-ensure-users-runtime.sh
    db_exists || { echo "  补齐后仍没有数据库 $(env_value PG_DB_MDM)" >&2; exit 1; }
    echo "  数据库 $(env_value PG_DB_MDM) 与用户 $(env_value PG_USER_MDM) 已就绪"
    ;;
  check)
    [[ -n "$(env_value "$KEY")" ]] || { echo "  .env 中没有 $KEY" >&2; exit 1; }
    db_exists || { echo "  dts-pg 中没有数据库 $(env_value PG_DB_MDM)" >&2; exit 1; }
    echo "  dts-pg 中已有数据库 $(env_value PG_DB_MDM)"
    ;;
  rollback)
    echo "  .env 由补丁备份整体恢复；dts_mdm 库保留不删"
    ;;
  *) echo "用法：$0 plan|apply|check|rollback" >&2; exit 2 ;;
esac
