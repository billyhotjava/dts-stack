#!/usr/bin/env bash
# Shared by diagnose/apply: observations are not proof of lock ownership.
# 诊断和执行使用同一协议；读取失败、结果不全时禁止推断为“锁空闲”。
DTS_PROBE_TIMEOUT_SECONDS=${DTS_PROBE_TIMEOUT_SECONDS:-10}
[[ $DTS_PROBE_TIMEOUT_SECONDS =~ ^[1-9][0-9]?$ && $DTS_PROBE_TIMEOUT_SECONDS -le 60 ]] || { echo 'STOP: DTS_PROBE_TIMEOUT_SECONDS must be 1..60' >&2; return 2; }
# How long dts_watch_waiter watches a lock holder's container; Liquibase polls a held lock every 10 seconds.
DTS_WAITER_SECONDS=${DTS_WAITER_SECONDS:-35}
[[ $DTS_WAITER_SECONDS =~ ^[1-9][0-9]{0,2}$ && $DTS_WAITER_SECONDS -ge 4 && $DTS_WAITER_SECONDS -le 120 ]] || { echo 'STOP: DTS_WAITER_SECONDS must be 4..120' >&2; return 2; }

# DTS_QUERY_SECONDS=N before a call gives that one call a longer statement limit (e.g. diagnose's counts).
dts_pg_query() {
 local pg=$1 seconds=${DTS_QUERY_SECONDS:-$DTS_PROBE_TIMEOUT_SECONDS}; shift
 # 数据库超时负责取消服务端 SQL；外层 timeout 负责限制 Docker CLI/连接等待。
 # 只影响这一次 psql，不修改服务器配置，不影响 TDH 或其他数据库会话。
 timeout --foreground --kill-after=5s "$((DTS_PROBE_TIMEOUT_SECONDS+5))s" \
  docker exec -i "$pg" sh -c '
   dts_seconds=$1; shift
   export PGCONNECT_TIMEOUT=5
   export PGOPTIONS="-c statement_timeout=${dts_seconds}000 -c lock_timeout=3000"
   exec psql -X -q -At -F "|" -U "$POSTGRES_USER" -d dts_platform -v ON_ERROR_STOP=1 "$@"
  ' sh "$seconds" "$@"
}

dts_probe_valid() {
 # Z 是最后一条查询的完成标记，防止只读到了 L 行便宣称检查成功。
 awk -F '|' '
  $1=="L" {l++; if(NF!=4)bad=1; next}
  $1=="H" {h++; if(NF!=4 || $2!~/^[0-9]+$/)bad=1; next}
  $1=="S" || $1=="B" || $1=="Q" {if(NF<6)bad=1; next}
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

# Exit 0 when the S lines of a probe show platform/ingestion working on a migration: a session that is
# running or inside a transaction, not waiting on a lock and not the lock poll. While a service starts,
# this extends its wait; it is never evidence that a lock may be released.
dts_migration_busy() {
 awk -F '|' '$1 == "S" && $4 !~ /^Lock:/ {
   q = $0; for (i = 1; i <= 5; i++) sub(/^[^|]*\|/, "", q); q = tolower(q); gsub(/"/, "", q)
   if (!(q ~ /^[[:space:]]*select[[:space:]]/ && q ~ /databasechangeloglock/)) f = 1 }
  END { exit !f }' <<< "$1"
}

# Liquibase (4.29) waits for a held lock on one connection: every 10 seconds it runs
# SELECT LOCKED FROM databasechangeloglock and then ROLLBACK, so between polls that session is idle with
# ROLLBACK as its last statement. A process holding the lock never polls it. Reads samples
# "<n>|<probe line>" of probes of one container's addresses (the Q lines carry every session's last
# statement and its start) and prints
#   PROVEN|<pid>|<polls>|<seconds>   one session repeated the poll at least twice, 5 or more seconds apart,
#                                    the lock and the last changeset stayed the same and nothing else ran
#   BUSY|<what>                      the container ran other SQL or a changeset was recorded: it may migrate
#   CHANGED|<what>                   the lock was released or taken by someone else meanwhile
#   UNDECIDED|<polls>                not enough polls seen yet
# with exit 0, 3, 4 and 1. Catalog reads, SET/SHOW and the pool's keep-alive are not counted as work.
dts_waiter_verdict() {
 awk -F '|' '
  function rest(k,  i, p) { p = 1; for (i = 1; i < k; i++) p += length($i) + 1; return substr($0, p) }
  function norm(q) { q = tolower(q); gsub(/"/, "", q); sub(/^[[:space:]]+/, "", q); sub(/[[:space:];]+$/, "", q); return q }
  function poll(q) { return q == "rollback" || (q ~ /^select[[:space:]]/ && q ~ /databasechangeloglock/) }
  function harmless(q) { return q == "" || q ~ /^(set|show|reset)[[:space:]]/ || q ~ /^select[[:space:]]+(1|version\(\))$/ \
   || (q ~ /^select[[:space:]]/ && q ~ /(pg_catalog|information_schema)/) }
  function say(x, rc) { print x; code = rc; quit = 1; exit }
  { seen[$1] = 1 }
  $2 == "L" { if (l != "" && $3 != l) say("BUSY|changeset #" l " -> #" $3 " recorded", 3); l = $3 }
  $2 == "H" { g = $3 "|" $4 "|" $5; if (h != "" && g != h) say("CHANGED|the lock was taken again: " $4 " since " $5, 4); h = g; held[$1] = 1 }
  $2 == "S" { q = norm(rest(7)); if (!poll(q) && !harmless(q)) say("BUSY|pid " $3 " " $4 ": " substr(rest(7), 1, 100), 3) }
  $2 == "Q" && $6 != "-" { q = norm(rest(7)); pid = $3; t = $6 + 0
   if (poll(q)) {
    # SELECT and ROLLBACK of one poll start milliseconds apart; a new poll comes 10 seconds later.
    if (!(pid in cyc)) { cyc[pid] = t; first[pid] = t; polls[pid] = 1 }
    else if (t - cyc[pid] >= 5) { cyc[pid] = t; polls[pid]++ }
    else if (t - cyc[pid] >= 2) fast[pid] = 1
   } else if (!harmless(q)) {
    if ((pid in other) && t != other[pid]) say("BUSY|pid " pid " ran " substr(rest(7), 1, 100), 3)
    other[pid] = t
   } }
  END {
   if (quit) exit code
   for (n in seen) if (!(n in held)) { print "CHANGED|the lock was released meanwhile"; exit 4 }
   best = ""; for (pid in polls) if (!(pid in fast) && polls[pid] >= 3 && (best == "" || polls[pid] > polls[best])) best = pid
   if (best != "") { printf "PROVEN|%s|%d|%d\n", best, polls[best], cyc[best] - first[best]; exit 0 }
   n = 0; for (pid in polls) if (polls[pid] > n) n = polls[pid]
   print "UNDECIDED|" n; exit 1
  }'
}

# Watches the sessions of a container at the given addresses for up to DTS_WAITER_SECONDS, probing with
# PROBE_FUNCTION <addresses> every 2 seconds, until dts_waiter_verdict decides. Prints the verdict line and
# returns its exit code; 2 when a probe fails. The samples stay in FILE.
dts_watch_waiter() {
 local probe=$1 ips=$2 file=$3 n=0 end=$((SECONDS + DTS_WAITER_SECONDS)) p verdict rc
 : > "$file"
 while :; do
  n=$((n + 1))
  p=$("$probe" "$ips") && dts_probe_valid "$p" || { echo 'UNDECIDED|probe failed'; return 2; }
  awk -v n="$n" '{ print n "|" $0 }' <<< "$p" >> "$file"
  verdict=$(dts_waiter_verdict < "$file"); rc=$?
  if (( rc != 1 || SECONDS >= end )); then printf '%s\n' "$verdict"; return "$rc"; fi
  sleep 2
 done
}
