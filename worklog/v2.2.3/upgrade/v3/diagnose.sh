#!/usr/bin/env bash
# Read-only field diagnosis of the v2.2.3 retirement halts; prints everything on screen.
set -uo pipefail
export LC_ALL=C
usage() {
 cat <<'HELP'
Usage: bash diagnose.sh [--target DIR] [--project NAME] [--evidence DIR]
Read-only: no stop/start, no data changes (one throwaway --network none container per image only
greps the jar's file list). Prints
  1. project containers and their status
  2. which program each dts-platform / dts-ingestion image really holds, and whether the container
     runs the image its imgversion.conf tag points to
  3. the last Liquibase failure in the dts-ingestion / dts-platform logs and its kind (stale lock,
     checksum mismatch, retirement halt, SQL error) with what to do
  4. which retirement changesets ran, how many rows block each one (with model_spec details),
     the Liquibase lock and the last executed changesets
  5. other database sessions (count per database; dts_platform and long transactions listed)
  6. ERROR/STOP/FAILED lines in a fix-platform-ingestion evidence directory (--evidence)
  --target DIR     deployment directory (default /data/dts-stack)
  --project NAME   Compose project (default: target directory name)
  --evidence DIR   evidence directory of a fix-platform-ingestion run, e.g. $E/fix-apply
HELP
}
TARGET=/data/dts-stack; PROJECT=''; EVID=''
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
[[ -f $SQL ]] || { echo "STOP: missing $SQL" >&2; exit 2; }
PROJECT=${PROJECT:-${TARGET##*/}}
LABEL="label=com.docker.compose.project=$PROJECT"

echo "== 1. 项目 $PROJECT 的容器"
docker ps -a --filter "$LABEL" --format '{{.Names}}\t{{.Status}}' | sort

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
 [[ $HOLDS == "$APP" ]] || echo "   <== 镜像装错：$SERVICE 应运行 $APP 程序。重新装载正确的 $REF 后，用 start.sh 重建容器"
 [[ -z $RUNID || -z $TAGID || $RUNID == "$TAGID" ]] || echo "   <== 容器用的不是 $REF 当前指向的镜像（标签已更新、容器未重建）：start.sh 会重建"
done

echo "== 3. ingestion / platform 日志中最近一次 Liquibase 失败（最近 5000 行，带时间）"
for SERVICE in dts-ingestion dts-platform; do
 CID=$(docker ps -aq --filter "$LABEL" --filter "label=com.docker.compose.service=$SERVICE" | head -n 1)
 if [[ -z $CID ]]; then echo "-- $SERVICE: 容器不存在（未创建，通常是它依赖的服务不健康）"; continue; fi
 echo "-- $SERVICE（$(docker inspect "$CID" --format '状态 {{.State.Status}}，最近启动 {{.State.StartedAt}}，重启 {{.RestartCount}} 次' 2>/dev/null)）"
 LOG=$(docker logs --timestamps --tail 5000 "$CID" 2>&1)
 AT=$(grep -n 'Migration failed for changeset' <<< "$LOG" | tail -n 1 | cut -d: -f1)
 if [[ -n $AT ]]; then sed -n "${AT},$((AT + 6))p" <<< "$LOG" | cut -c1-300 | sed 's/^/   /'; fi
 FOUND=no
 if grep -qE 'Waiting for changelog lock|Could not acquire change log lock' <<< "$LOG"; then FOUND=yes
  echo '   [锁未释放] 上次迁移被中断，Liquibase 锁一直被占用。fix-platform-ingestion apply 停服务后会自动释放；第 4 段可看锁状态。'; fi
 if grep -qE 'Validation Failed|check ?sum' <<< "$LOG"; then FOUND=yes
  echo '   [checksum 不符] 库里已执行的 changeset 与升级包内容不同，多因现场 06patch 版本与演练版本不一致。记下含 "was:" "but is now:" 的行。'
  grep -oE '[^ ]+\.xml::[^ ]+ was: [^ ]+ but is now: [^ ]+' <<< "$LOG" | sort -u | head -n 5 | cut -c1-300 | sed 's/^/     /'; fi
 if grep -qE '_BLOCKED|_UNEXPECTED|_RECHECK_FAILED|_REQUIRES_MIGRATION|_REQUIRES_ARCHIVE|Preconditions Failed' <<< "$LOG"; then FOUND=yes
  echo '   [退役拦截] 旧数据不满足 v2.2.3 的退役条件：看第 4 段标 <== 会 HALT 的项；旧模型全部不要时 apply 加 --drop-old-models。'
  grep -oE '[A-Za-z0-9_/.-]+\.xml::[A-Za-z0-9_.-]+|[A-Z][A-Z0-9_]*(BLOCKED|UNEXPECTED|REQUIRES_MIGRATION|REQUIRES_ARCHIVE|RECHECK_FAILED)[^"]{0,160}' <<< "$LOG" | sort | uniq -c | sort -rn | head -n 6 | sed 's/^/  /'; fi
 if grep -qE 'PSQLException|ERROR: ' <<< "$LOG"; then FOUND=yes
  echo '   [SQL 报错] 迁移 SQL 执行失败，多为现场数据违反新约束（唯一、非空、CHECK）。记下下面的 ERROR 行和上面的 changeset。'
  grep -oE 'ERROR: [^"]{0,200}' <<< "$LOG" | sort | uniq -c | sort -rn | head -n 4 | sed 's/^/  /'; fi
 [[ $FOUND == yes || -n $AT ]] || echo '   （没有 Liquibase 失败信息）'
done

echo "== 4. 退役 changeset 执行情况、各拦截条件、Liquibase 锁与数据库连接（只读事务）"
PG=$(docker ps -q --filter "$LABEL" --filter 'label=com.docker.compose.service=dts-pg' | head -n 1)
if [[ -z $PG ]]; then
 echo '   PG 未运行，跳过数据库检查'
else
 docker exec -i "$PG" sh -c 'exec psql -X -U "$POSTGRES_USER" -d dts_platform' < "$SQL" 2>&1 \
  | grep -vxE 'BEGIN|ROLLBACK|DO|Pager usage is off\.' | sed 's/^NOTICE:  //'
fi

echo "== 5. fix-platform-ingestion 证据中的失败原因"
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
exit 0
