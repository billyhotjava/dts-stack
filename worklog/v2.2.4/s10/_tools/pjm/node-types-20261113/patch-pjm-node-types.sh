#!/usr/bin/env bash
# 现场纯 Bash + Docker/psql；不需要 Python、jq、dbt 或联网。
set -euo pipefail
umask 077
MODE=check
if (($#)); then MODE=$1; fi
[[ $# -le 1 && ( "$MODE" == check || "$MODE" == apply ) ]] || { echo "用法：bash patch-pjm-node-types.sh [check|apply]" >&2; exit 2; }
HERE=$(cd -- "$(dirname -- "$0")" && pwd)
SQL="$HERE/patch-pjm-node-types.sql"
SQL_SHA=8cad5d0490932fa297296a6f905f05599266494fa15c1bf5b323fe4038a1b3df
[[ -r "$SQL" && "$(sha256sum "$SQL" | awk '{print $1}')" == "$SQL_SHA" ]] || { echo "停止：SQL 文件缺失或校验不一致" >&2; exit 1; }
if [[ -v PG_CONTAINER ]]; then PG=$PG_CONTAINER
else PG=$(docker ps --filter label=com.docker.compose.service=dts-pg --format '{{.Names}}'); fi
[[ -n "$PG" && "$PG" != *$'\n'* ]] || { echo "停止：请用 PG_CONTAINER 指定唯一数据库容器" >&2; exit 1; }
[[ "$(docker inspect --format '{{.State.Running}}' "$PG")" == true ]] || { echo "停止：数据库容器未运行" >&2; exit 1; }
APPLY=false
if [[ "$MODE" == apply ]]; then
 [[ $(id -u) == 0 ]] || { echo "停止：apply 请使用 root" >&2; exit 1; }
 APPLY=true
fi
echo "模式：$MODE；容器：$PG；数据库：biadmin"
docker exec -i "$PG" sh -c 'user=$(printenv POSTGRES_USER); if [ -z "$user" ]; then user=postgres; fi; exec psql -XqAt -v ON_ERROR_STOP=1 -v pjm_apply="$1" -U "$user" -d biadmin' sh "$APPLY" < "$SQL"
