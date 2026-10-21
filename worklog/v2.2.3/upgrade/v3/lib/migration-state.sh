#!/usr/bin/env bash
# Shared by diagnose/apply: observations are not proof of lock ownership.
# 诊断和执行使用同一协议；读取失败、结果不全时禁止推断为“锁空闲”。
DTS_PROBE_TIMEOUT_SECONDS=${DTS_PROBE_TIMEOUT_SECONDS:-10}
[[ $DTS_PROBE_TIMEOUT_SECONDS =~ ^[1-9][0-9]?$ && $DTS_PROBE_TIMEOUT_SECONDS -le 60 ]] || { echo 'STOP: DTS_PROBE_TIMEOUT_SECONDS must be 1..60' >&2; return 2; }

dts_pg_query() {
 local pg=$1; shift
 # 数据库超时负责取消服务端 SQL；外层 timeout 负责限制 Docker CLI/连接等待。
 # 只影响这一次 psql，不修改服务器配置，不影响 TDH 或其他数据库会话。
 timeout --foreground --kill-after=5s "$((DTS_PROBE_TIMEOUT_SECONDS+5))s" \
  docker exec -i "$pg" sh -c '
   dts_seconds=$1; shift
   export PGCONNECT_TIMEOUT=5
   export PGOPTIONS="-c statement_timeout=${dts_seconds}000 -c lock_timeout=3000"
   exec psql -X -q -At -F "|" -U "$POSTGRES_USER" -d dts_platform -v ON_ERROR_STOP=1 "$@"
  ' sh "$DTS_PROBE_TIMEOUT_SECONDS" "$@"
}

dts_probe_valid() {
 # Z 是最后一条查询的完成标记，防止只读到了 L 行便宣称检查成功。
 awk -F '|' '
  $1=="L" {l++; if(NF!=4)bad=1; next}
  $1=="H" {h++; if(NF!=4 || $2!~/^[0-9]+$/)bad=1; next}
  $1=="S" || $1=="B" {if(NF<6)bad=1; next}
  $1=="C" {if(NF!=7)bad=1; next}
  $0=="Z|probe-complete-v2" {z++; next}
  {bad=1}
  END {exit bad || l!=1 || z!=1 || h>1}' <<< "$1"
}

dts_lock_state() {
 if ! dts_probe_valid "$1"; then printf 'UNKNOWN\n'; return 0; fi
 # ACTIVE 只表示看到了 DDL/迁移过程 SQL，不将 SELECT 1 等普通查询当迁移。
 # WAITING 表示看到了读锁表的查询；调用方还须检查原锁持有者是否仍是当前进程。
 # STALE 仅为残留候选，清锁仍须停写、零客户端与数据库内的条件更新。
 awk -F '|' '
  $1=="L" {display=$4}
  $1=="H" {held=1; holder=$3; granted=$4; ip=holder; sub(/^[^(]*\(/,"",ip); sub(/\).*/,"",ip)}
  $1=="S" {
   q=$0; for(i=1;i<=5;i++)sub(/^[^|]*\|/,"",q); q=tolower(q); gsub(/"/,"",q)
   if($3!="active") {unknown=1; next}
   if(q ~ /^[[:space:]]*select[[:space:]]/ && q ~ /databasechangeloglock/) {waiter=1; next}
   if(q ~ /^[[:space:]]*(create|alter|drop|truncate|reindex|do)[[:space:]]/) active=1
   else unknown=1
  }
  $1=="C" {addresses[$2]=1; if($2=="local" || $2=="127.0.0.1" || $2=="::1")localclient=1}
  END {
   if(!held) {print display=="" ? "FREE" : "UNKNOWN"; exit}
   if(holder=="" || granted=="") {print "UNKNOWN"; exit}
   if(active) print "ACTIVE"
   else if(unknown || localclient) print "UNKNOWN"
   else if(waiter) print "WAITING"
   else if(ip in addresses) print "UNKNOWN"
   else print "STALE"
  }' <<< "$1"
}
