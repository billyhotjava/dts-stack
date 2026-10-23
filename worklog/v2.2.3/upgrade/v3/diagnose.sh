#!/usr/bin/env bash
# Read-only field diagnosis of the v2.2.3 retirement halts; prints everything on screen.
set -uo pipefail
export LC_ALL=C
usage() {
 cat <<'HELP'
Usage: bash diagnose.sh [--target DIR] [--project NAME] [--evidence DIR]
Read-only: no stop/start, no data changes (one throwaway --network none container per image only
greps the jar's file list). Prints
  1. project containers and their status, and whether dts-platform still waits for dts-ingestion
  2. which program each dts-platform / dts-ingestion image really holds, and whether the container
     runs the image its imgversion.conf tag points to
  3. why dts-ingestion / dts-platform failed to start: the failed changeset, its HALT message, lock
     holder or SQL error and the innermost cause, for the first and the last failed start, and its kind
     (stale lock, checksum mismatch, retirement halt, SQL error) with what to do
  4. which retirement changesets ran, how many rows, foreign keys or views block each one (with
     model_spec details), the last executed changesets and the database sessions with their waits
  5. who holds the Liquibase lock platform and ingestion share: which container (also outside this
     project, e.g. k8s), and whether it is still migrating (with what blocks it) or the lock is left
     over from an interrupted migration. When the container with the holder's host name runs, its
     sessions are watched for up to DTS_WAITER_SECONDS (35) seconds: Liquibase polls a held lock every
     10 seconds, a holder never does. Then every client connected to dts_platform, flagging those
     outside this project
  6. ERROR/STOP/FAILED lines in a fix-platform-ingestion evidence directory (--evidence)
  7. screen classification after the upgrade: which screens have no classification snapshot (v2.2.3
     hides those from everyone, their creators included) and why, and whether the platform migrated
     its 06patch classifications
Lines that need attention are colored on a terminal (red: handle before apply, yellow: read;
DTS_COLOR=auto|always|never) and listed again at the end under "== 需要关注".
  --target DIR     deployment directory (default /data/dts-stack)
  --project NAME   Compose project (default: target directory name)
  --evidence DIR   evidence directory of a fix-platform-ingestion run, e.g. $E/fix-apply
HELP
}
TARGET=/data/dts-stack; PROJECT=''; EVID=''; DIAG_STATUS=0
while (( $# )); do
 case "$1" in
 -h|--help) usage; exit 0 ;;
 --target|--project|--evidence)
  [[ $# -ge 2 && -n $2 ]] || { echo "STOP: missing value for $1" >&2; exit 2; }
  case "$1" in --target) TARGET=$2;; --project) PROJECT=$2;; --evidence) EVID=$2;; esac
  shift 2 ;;
 *) echo "STOP: unknown option: $1" >&2; exit 2 ;;
 esac
done
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
command -v docker > /dev/null || { echo 'STOP: docker is not available' >&2; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
SQL=$HERE/sql/halt-diagnosis.sql
PROBE_SQL=$HERE/sql/migration-probe.sql
STATE_LIB=$HERE/lib/migration-state.sh
CONSOLE_LIB=$HERE/lib/console.sh
FAILURE_AWK=$HERE/lib/startup-failure.awk
CLASSIFY_LIB=$HERE/lib/classification-check.sh
for FILE in "$SQL" "$PROBE_SQL" "$STATE_LIB" "$CONSOLE_LIB" "$FAILURE_AWK" "$CLASSIFY_LIB" "$HERE"/sql/{screen,catalog}-classification-check.sql; do [[ -f $FILE ]] || { echo "STOP: missing $FILE" >&2; exit 2; }; done
command -v timeout >/dev/null || { echo 'STOP: GNU timeout is required' >&2; exit 2; }
source "$STATE_LIB" || exit 2
source "$CONSOLE_LIB" || exit 2
source "$CLASSIFY_LIB" || exit 2
# The screen gets everything (colored on a terminal); a temporary copy feeds the closing "== 需要关注"
# block and is removed on exit, so nothing is left on disk.
DIAG_LOG=$(mktemp) || exit 2
dts_paint_for 1
exec 3>&1 4>&2
exec > >(trap '' INT; tee -a "$DIAG_LOG" | dts_highlight) 2>&1
DIAG_TEE=$!
diag_finish() {
 exec 1>&3 2>&4
 wait "$DIAG_TEE" 2>/dev/null || true
 dts_attention_block "$DIAG_LOG" '上面的输出' | dts_highlight
 rm -f -- "$DIAG_LOG"
}
trap 'RC=$?; diag_finish; exit $RC' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
PROJECT=${PROJECT:-${TARGET##*/}}
LABEL="label=com.docker.compose.project=$PROJECT"

echo "== 1. 项目 $PROJECT 的容器"
docker ps -a --filter "$LABEL" --format '{{.Names}}\t{{.Status}}' | sort
# Commented-out entries count as removed. Without dts-ingestion, start.sh starts both services at once.
DEPS=$(awk '/^  dts-platform:$/ {p=1; next} p && /^  [^ ]/ {p=0} p && /^    depends_on:/ {d=1; next} p && d && /^    [^ ]/ {d=0}
 p && d && /^      [A-Za-z0-9_.-]+:$/ {x=$0; gsub(/[ :]/, "", x); printf " %s", x} p && d && /^      - [A-Za-z0-9_.-]+$/ {x=$0; sub(/^ +- /, "", x); printf " %s", x}' "$TARGET/docker-compose.legacy.yml" 2>/dev/null)
echo "-- docker-compose.legacy.yml 中 dts-platform 启动前等待：${DEPS:- （未找到）}"
if [[ -n $DEPS && " $DEPS " != *' dts-ingestion '* ]]; then
 echo '   <== 不再等 dts-ingestion（现场改过）：start.sh 会同时启动两者，同时迁移、争用同一把 Liquibase 锁，ingestion 失败时 platform 也照常启动。fix-platform-ingestion apply 不受影响，它总是等 ingestion 健康后才启动 platform'
fi

echo "== 2. 镜像与程序核对（两个镜像入口相同，只能看 jar 里装的是哪个程序）"
# Prints "<platform classes> <ingestion classes>" found in the image's /app/app.jar file list.
app_counts() { docker run --rm --network none --entrypoint sh "$1" -c 'p=$(grep -a -c BOOT-INF/classes/com/yuzhi/dts/platform/ /app/app.jar); i=$(grep -a -c BOOT-INF/classes/com/yuzhi/dts/ingestion/ /app/app.jar); echo "${p:-0} ${i:-0}"' 2>/dev/null; }
for SERVICE in dts-ingestion dts-platform; do
 APP=${SERVICE#dts-}; KEY=IMAGE_DTS_${APP^^}
 REF=$(awk -F= -v k="$KEY" '$1==k{v=substr($0,length(k)+2)}END{print v}' "$TARGET/imgversion.conf" 2>/dev/null)
 CID=$(docker ps -aq --filter "$LABEL" --filter "label=com.docker.compose.service=$SERVICE" | head -n 1)
 TAGID=''; [[ -z $REF ]] || TAGID=$(docker image inspect "$REF" --format '{{.Id}}' 2>/dev/null)
 RUNID=''; [[ -z $CID ]] || RUNID=$(docker inspect "$CID" --format '{{.Image}}' 2>/dev/null)
 IMG=${RUNID:-$TAGID}
 if [[ -z $IMG ]]; then echo "-- $SERVICE: 找不到镜像（imgversion.conf 中 $KEY=${REF:-空}，本机无此镜像）  <== 需装载镜像"; continue; fi
 read -r NP NI <<< "$(app_counts "$IMG")"
 if (( ${NP:-0} > 0 && ${NI:-0} == 0 )); then HOLDS=platform; elif (( ${NI:-0} > 0 && ${NP:-0} == 0 )); then HOLDS=ingestion; else HOLDS=未知; fi
 printf -- '-- %s: 标签 %s -> %s；容器镜像 %s；jar 内 platform 类 %s、ingestion 类 %s，装的是 %s\n' "$SERVICE" "${REF:-?}" "${TAGID:7:12}" "$([[ -n $RUNID ]] && echo "${RUNID:7:12}" || echo '（无容器）')" "${NP:-?}" "${NI:-?}" "$HOLDS"
 [[ $HOLDS == "$APP" ]] || echo "   <== 镜像装错：$SERVICE 应运行 $APP 程序。重新装载正确的 $REF 后，由 fix-platform-ingestion apply 重建并启动（升级期间不要用 start.sh）"
 [[ -z $RUNID || -z $TAGID || $RUNID == "$TAGID" ]] || echo "   <== 容器用的不是 $REF 当前指向的镜像（标签已更新、容器未重建）：fix-platform-ingestion apply 启动时会重建"
done

echo "== 3. ingestion / platform 启动失败原因（日志最近 5000 行。Liquibase 失败在日志里显示为 Unable to start web server，原因是下面几行）"
for SERVICE in dts-ingestion dts-platform; do
 CID=$(docker ps -aq --filter "$LABEL" --filter "label=com.docker.compose.service=$SERVICE" | head -n 1)
 if [[ -z $CID ]]; then echo "-- $SERVICE: 容器不存在（未创建，通常是它依赖的服务不健康）"; continue; fi
 echo "-- $SERVICE（$(docker inspect "$CID" --format '状态 {{.State.Status}}，最近启动 {{.State.StartedAt}}，重启 {{.RestartCount}} 次，上次退出码 {{.State.ExitCode}}{{if .State.OOMKilled}}，曾因内存不足被杀{{end}}' 2>/dev/null)）"
 LOG=$(docker logs --timestamps --tail 5000 "$CID" 2>&1)
 WHY=$(awk -f "$FAILURE_AWK" <<< "$LOG" | cut -c1-300)
 if [[ -z $WHY ]]; then echo '   （日志中没有启动失败；仍未就绪时看第 5 段是否有迁移正在执行）'; continue; fi
 sed 's/^/   /' <<< "$WHY"
 echo '   （start failed at 后的时间早于上面“最近启动”的，是以前几次启动的记录）'
 KIND=no
 if grep -q 'Could not acquire change log lock' <<< "$WHY"; then KIND=yes
  echo '   [锁未释放] 等 Liquibase 锁 5 分钟后失败：之前的迁移被中断（容器被停、重启或被杀），锁一直占着。持有者和它是否还在迁移见第 5 段。'; fi
 if grep -qE ' was: [^ ]+ but is now: ' <<< "$WHY"; then KIND=yes
  echo '   [checksum 不符] 库里已执行的 changeset 与升级包内容不同，多因现场 06patch 版本与演练版本不一致：'
  grep -oE '[^ ]+\.xml::[^ ]+ was: [^ ]+ but is now: [^ ]+' <<< "$LOG" | sort -u | head -n 5 | cut -c1-300 | sed 's/^/     /'; fi
 if grep -qE '_BLOCKED|_UNEXPECTED|_RECHECK_FAILED|Preconditions Failed' <<< "$WHY"; then KIND=yes
  echo '   [退役拦截] 旧数据不满足 v2.2.3 的退役条件：看第 4 段标 <== 会 HALT 的项；旧模型全部不要时 apply 加 --drop-old-models。'; fi
 if grep -q 'ERROR: ' <<< "$WHY"; then KIND=yes
  echo '   [SQL 报错] 迁移 SQL 执行失败，多为现场数据违反新约束（唯一、非空、CHECK）。记下上面的 changeset 和 ERROR 行。'; fi
 [[ $KIND == yes ]] || echo '   [其他] 看上面最后一行 Caused by。'
done

echo "== 4. 退役 changeset 执行情况、各拦截条件（行数、外键、视图）与数据库连接（只读事务）"
PG=$(docker ps -q --filter "$LABEL" --filter 'label=com.docker.compose.service=dts-pg' | head -n 1)
if [[ -z $PG ]]; then
 echo '   UNKNOWN：PG 未运行，跳过数据库检查'; DIAG_STATUS=2
else
 # Tables with headers; the counts on large tables get 120 seconds.
 if DETAILS=$(DTS_QUERY_SECONDS=120 dts_pg_query "$PG" -P format=aligned -P tuples_only=off < "$SQL" 2>&1); then
  printf '%s\n' "$DETAILS" | grep -vxE 'BEGIN|ROLLBACK|DO|Pager usage is off\.' | sed 's/^NOTICE:  //'
 else
  printf '   UNKNOWN：退役状态查询失败或超时：\n%s\n' "$DETAILS"; DIAG_STATUS=2
 fi
fi

echo "== 5. Liquibase 锁（platform 与 ingestion 共用；迁移被中断会留下它，之后每次启动都先等 5 分钟再失败）"
# "<name>（<status>[，不属于本项目]）" of the container with this host name or address; containers of this
# project first, then any other on this host (k8s pods included).
echo '   容器归属仅覆盖本 Docker 可见的映射；containerd、hostNetwork 和 NAT 需要现场补充核实。'
# One inspect for all containers: a k8s node can have hundreds. A container removed meanwhile only drops out.
IDS=$(docker ps -aq | xargs)
MAP=''
[[ -z $IDS ]] || MAP=$(docker inspect $IDS --format '{{.Config.Hostname}} {{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}|{{.Name}}|{{.State.Status}}|{{index .Config.Labels "com.docker.compose.project"}}' 2>/dev/null)
owner() {
 awk -F '|' -v h="$1" -v ip="$2" -v p="$PROJECT" '{ n = split($1, a, " "); hit = (h != "" && a[1] == h); for (i = 2; i <= n; i++) if (a[i] == ip) hit = 1 }
  hit { sub(/^\//, "", $2); x = $2 "（" $3 ($4 == p ? "" : "，不属于本项目") "）"; if ($4 == p) { print x; done = 1; exit } if (other == "") other = x }
  END { if (!done && other != "") print other }' <<< "$MAP"
}
# L/H/S/B/C/Z lines of sql/migration-probe.sql; S and B for the sessions of the given IPs.
probe() {
 local result rc
 if result=$(dts_pg_query "$PG" -v "ips=$1" < "$PROBE_SQL"); then
  dts_probe_valid "$result" || { echo 'UNKNOWN：锁探测结果不完整，不能判断为锁空闲' >&2; return 2; }
 else
  rc=$?; echo "UNKNOWN：锁查询失败或超时（exit=$rc）" >&2; return "$rc"
 fi
 printf '%s\n' "$result"
}
sessions() {
 awk -F '|' 'function rest(k,  i, p) { p = 1; for (i = 1; i < k; i++) p += length($i) + 1; return substr($0, p) }
  $1 == "S" { printf "     pid %s %s，等待 %s，已运行 %s 秒：%s\n", $2, $3, $4, $5, rest(6) }
  $1 == "B" { printf "       被 pid %s 阻塞（%s，%s，%s 秒）：%s\n", $3, $4, $5, $6, rest(7) }' <<< "$1"
}
# The lock is held and its address or something of this project is connected or working (WAITING or
# UNKNOWN): the same proof as fix-platform-ingestion apply. A running container carrying the holder's
# host name (a restarted container keeps it) is watched for the Liquibase poll; without one, nothing that
# runs here holds it, unless the holder's address is connected and belongs to no container here.
waiter_verdict() {
 local run name ips kind samples v rc n secs
 run=$(awk -F '|' -v h="$HOST" -v p="$PROJECT" '{ n = split($1, a, " ") } a[1] == h && $3 == "running" { ips = ""; for (i = 2; i <= n; i++) ips = ips " " a[i]; sub(/^\//, "", $2); print $2 "|" substr(ips, 2) "|" ($4 == p ? "own" : "other"); exit }' <<< "$MAP")
 if [[ -z $run ]]; then
  if [[ -n $(awk -F '|' -v ip="$IP" '$1 == "C" && $2 == ip' <<< "$W") && -z $(owner '' "$IP") ]]; then
   echo "   UNKNOWN：持有者的地址 $IP 仍连着 dts_platform，但本机 Docker 找不到它：可能是 k8s/containerd、hostNetwork 或其他主机上的进程，可能正在迁移。按下面的客户端列表核实它是什么，由其负责人停掉后再执行 apply"; DIAG_STATUS=2
  else
   echo '   持有者不是本机正在运行的容器（容器已重建或删除）。本项目的 platform/ingestion 若在运行，只可能在等这把锁；apply 会停掉它们，确认零连接后按条件释放'
  fi
  return
 fi
 IFS='|' read -r name ips kind <<< "$run"
 if [[ -z $ips ]]; then
  echo "   UNKNOWN：$name 带着持有者的主机名，但 Docker 看不到它的地址（k8s pod 的网络在其 pause 容器上），无法判断它是在等锁还是在迁移。由其负责人确认后停掉它，再执行 apply"; DIAG_STATUS=2; return
 fi
 echo "   $name 带着持有者的主机名（同一容器重启后主机名不变），观察它的数据库会话最多 $DTS_WAITER_SECONDS 秒，判断它是在等锁还是在迁移……"
 samples=$(mktemp) || { echo '   UNKNOWN：无法创建临时文件'; DIAG_STATUS=2; return; }
 v=$(dts_watch_waiter probe "$ips" "$samples"); rc=$?
 rm -f -- "$samples"
 case $rc in
 0) IFS='|' read -r _ _ n secs <<< "$v"
  echo "   WAITING（已证实）：$name 在 $secs 秒内轮询锁表 $n 次，没有执行别的 SQL，也没有记录新的 changeset。它只是在等锁，锁是它上一次运行留下的"
  if [[ $kind == own ]]; then echo '   apply 会停掉它，确认零连接后按条件释放这把锁'
  else echo "   <== $name 不属于本项目：apply 停不掉它，它会一直和本项目抢这把锁。先由其负责人停掉它，再执行 apply"; DIAG_STATUS=2; fi ;;
 3) echo "   ACTIVE：$name 在执行 SQL 或记录了新的 changeset（${v#*|}），可能正在迁移。不要停止或重启它，等它结束或失败" ;;
 4) echo "   锁在观察期间变了（${v#*|}），请重新运行 diagnose"; DIAG_STATUS=2 ;;
 *) echo "   UNKNOWN：$DTS_WAITER_SECONDS 秒内没看到 $name 轮询锁表（${v#*|}）。看它的日志（docker logs --tail 50 ${name}）：最后是 Waiting for changelog lock 或 Could not acquire change log lock，就是在等锁，可以停掉后交给 apply；否则先不要动它"; DIAG_STATUS=2 ;;
 esac
}

if [[ -z $PG ]]; then
 echo '   PG 未运行，跳过'
else
 if ! P=$(probe ''); then P=''; DIAG_STATUS=2; fi
 HOLDER=$(awk -F '|' '$1 == "L" { print $4 }' <<< "$P")
 if [[ -z $P ]]; then
  echo '   UNKNOWN：读取失败或超时，不能证明锁空闲'
 else
  echo "   最近执行的 changeset：#$(awk -F '|' '$1 == "L" { print $2 " " $3 }' <<< "$P")"
 fi
 if [[ -z $P ]]; then
  :
 elif [[ $(dts_lock_state "$P") == FREE ]]; then
  echo '   锁空闲：本次完整探测没有已占用的迁移锁（不等于升级已经成功）'
 elif [[ -z $HOLDER ]]; then
  echo '   UNKNOWN：锁行存在但持有者或加锁时间缺失，禁止判断为锁空闲'; DIAG_STATUS=2
 else
  # Liquibase records "<host name> (<address>)"; a container's host name is its short id, a k8s pod's its name.
  HOST=${HOLDER%% (*}; IP=$(sed -nE 's/^[^(]*\(([^)]*)\).*/\1/p' <<< "$HOLDER")
  OWNER=$(owner "$HOST" "$IP")
  echo "   持有者 $HOLDER；对应容器：${OWNER:-本机找不到（容器已删除或重建，或在其他主机、k8s 中）}"
  # 同时检查已观察到的客户端，避免只查旧 IP 而漏掉新容器的等锁 SQL。
  OBSERVED_IPS=$(awk -F '|' '$1=="C"{printf " %s",$2}' <<< "$P")
  if W=$(probe "$IP$OBSERVED_IPS"); then
   STATE=$(dts_lock_state "$W")
   case "$STATE" in
   ACTIVE)
    echo '   ACTIVE：有迁移正在执行（DDL）。不要停止或重启 platform/ingestion，中断会让锁残留、索引建到一半：'
    sessions "$W"
    if grep -q '^B|' <<< "$W"; then echo '   <== 迁移被上面的会话阻塞：先核实阻塞会话属于谁，由其负责人结束它，迁移会自行继续'; fi ;;
   STALE)
    echo '   STALE：持有者的地址没有连着 dts_platform，也没有迁移在执行：锁是被中断的迁移留下的。apply 停掉本项目、确认零连接后按条件释放它' ;;
   FREE) echo '   锁在两次探测之间已释放；请重新运行 diagnose 核对' ;;
   *) waiter_verdict ;;
   esac
  else
   echo '   UNKNOWN：持有者状态查询失败，禁止按残留锁处理'; DIAG_STATUS=2
  fi
 fi
 if [[ -n $P ]]; then
  echo '   连接 dts_platform 的客户端（地址、对应容器、程序、会话数）：'
  C=$(awk -F '|' '$1 == "C"' <<< "$P")
  [[ -n $C ]] || echo '     （无）'
  while IFS='|' read -r _ ADDR APPNAME N ACTIVE INTX OLDEST; do
   [[ -n $ADDR ]] || continue
   WHO=$(owner '' "$ADDR")
   printf '     %s  %s  %s：%s 个会话，%s 个执行中，%s 个在事务中（最久 %s 秒）\n' "$ADDR" "${WHO:-本机容器中找不到}" "$APPNAME" "$N" "$ACTIVE" "$INTX" "$OLDEST"
   [[ -n $WHO && $WHO != *不属于本项目* ]] || echo '       <== 来源未归属到本 Compose 项目；可能是 SQL 工具或经 NAT/hostNetwork 的客户端，不能据此认定为 TDH 或迁移进程。先核实账号、程序及 SQL；脚本不会自动停止 K8s/TDH。'
  done <<< "$C"
 fi
fi

echo "== 6. fix-platform-ingestion 证据中的失败原因"
if [[ -z $EVID ]]; then
 echo '   （未指定 --evidence）'
elif [[ ! -d $EVID ]]; then
 echo "   目录不存在：$EVID"
else
 [[ ! -f $EVID/COMPLETE ]] || echo '   该次运行已完成（COMPLETE）'
 LINES=$(grep -rnE 'ERROR|STOP:|FAILED' --include='*.log' -- "$EVID" 2>/dev/null | cut -c1-300 | head -n 30)
 if [[ -n $LINES ]]; then printf '%s\n' "$LINES"; else echo '   日志中没有 ERROR/STOP/FAILED 行'; fi
 if [[ -d $EVID/prepare ]]; then echo "   第 4 步目录 prepare/：$(ls -- "$EVID/prepare" | tr '\n' ' ')"; fi
fi

echo "== 7. 大屏密级快照（v2.2.3 中没有快照的大屏对所有人隐藏，包括创建者；只读事务）"
if [[ -z ${PG:-} ]]; then
 echo '   没有运行中的 dts-pg，跳过'
elif ! dts_classification_present "$PG"; then
 echo '   dts_analytics/dts_platform 还没有 v2.2.3 的密级表（升级迁移尚未完成或读取失败），跳过'
else
 CLS_DIR=$(mktemp -d) || exit 2
 # Only the verdict is wanted here: no waiting, nothing kept on disk.
 dts_classification_check "$PG" "$CLS_DIR" 0 || DIAG_STATUS=1
 [[ ! -s $CLS_DIR/screen-classification.tsv ]] || awk -F '\t' '{ printf "   %s\t%s\t%s\t%s\n", $1, $2, $3, $6 }' "$CLS_DIR/screen-classification.tsv"
 rm -rf -- "$CLS_DIR"
fi
exit "$DIAG_STATUS"
