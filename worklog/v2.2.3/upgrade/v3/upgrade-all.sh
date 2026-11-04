#!/usr/bin/env bash
# One operator entry for the existing v3 backup/install and restartable migration steps.
set -euo pipefail
umask 077
export LC_ALL=C
usage() {
 cat <<'HELP'
06patch → v2.2.3：在解压后的 dts-upgrade-v3 目录执行。

正常升级：
  bash upgrade-all.sh check --legacy-domain-ids /absolute/06patch-domain-ids
  bash upgrade-all.sh apply --legacy-domain-ids /absolute/06patch-domain-ids --accept-compose --yes
  bash upgrade-all.sh status

中断后继续（保留首次备份，不重新执行 apply）：
  bash upgrade-all.sh resume --accept-compose --yes

需要回滚时，先用 status 核对升级记录，再执行：
  bash upgrade-all.sh rollback --yes
回滚会恢复升级前的整套冷备（含 PostgreSQL 数据），冷备后的新写入不会保留。

默认部署目录：/data/dts-stack。
默认交付目录：本脚本所在目录的上一级，包含 pkg/dts-stack、pkg/extra 和 images。
默认记录：交付目录 evidence/LATEST_RUN；status/resume/rollback 自动读取。
不需要修改或 source dts-upgrade.vars；不依赖宿主机 Python3、jq、psql。

特殊现场才需要：--target DIR、--bundle DIR、--output DIR、--project NAME。
指定历史记录：--run DIR；仅检查主机：check --host-only。
等待时间：--timeout 600、--classification-wait 600。
--yes 确认停机、外部停写及旧建模流程已停用；--accept-compose 确认正式 Compose 替换。
--legacy-domain-ids FILE：明确06patch来源的UUID清单及FILE.meta，完整check/apply必填；不从目标全量猜测旧域。
--drop-old-models 仅用于明确要求归档并清空全部旧模型的场景，默认不启用。
升级结束后 Airflow 保持停止，完成页面、数据和权限验收后再恢复。
详细说明见 ONE-COMMAND.md；手工排障见 MANUAL.md。
HELP
}
die() { printf 'STOP: %s\n' "$*" >&2; exit 2; }
canonical() { [[ $1 == /* && $1 != / && $1 != *$'\n'* && $1 != *$'\t'* && $(readlink -m -- "$1") == "$1" ]]; }
apart() { [[ $1 != "$2" && $1 != "$2"/* && $2 != "$1"/* ]]; }
((BASH_VERSINFO[0]>4 || (BASH_VERSINFO[0]==4 && BASH_VERSINFO[1]>=4))) || die 'Bash 4.4+ is required'
MODE=${1:-help}
case $MODE in -h|--help|help) usage; exit 0;; check|apply|resume|status|rollback) shift;; *) usage >&2; exit 2;; esac
TARGET=/data/dts-stack; BUNDLE=''; OUTPUT=''; RUN=''; PROJECT=''; YES=no; ACCEPT=no; DROP=no; HOST_ONLY=no; WAIT=600; CLASS_WAIT=600; LEGACY_DOMAIN_IDS=''
while (($#)); do
 case $1 in
 --yes) YES=yes; shift;; --accept-compose) ACCEPT=yes; shift;; --drop-old-models) DROP=yes; shift;; --host-only) HOST_ONLY=yes; shift;;
 --target|--bundle|--output|--run|--project|--timeout|--classification-wait|--legacy-domain-ids)
  (($#>=2)) && [[ -n $2 && $2 != --* ]] || die "missing value for $1"
  case $1 in --target) TARGET=$2;; --bundle) BUNDLE=$2;; --output) OUTPUT=$2;; --run) RUN=$2;; --project) PROJECT=$2;; --timeout) WAIT=$2;; --classification-wait) CLASS_WAIT=$2;; --legacy-domain-ids) LEGACY_DOMAIN_IDS=$2;; esac
  shift 2;;
 *) die "unknown option: $1";;
 esac
done
[[ $EUID == 0 ]] || die 'run as root'
[[ $WAIT =~ ^[1-9][0-9]{0,5}$ && $CLASS_WAIT =~ ^[0-9]{1,4}$ ]] && ((CLASS_WAIT<=3600)) || die 'invalid timeout/classification-wait'
case $MODE in apply|resume|rollback) [[ $YES == yes ]] || die "$MODE changes the deployment; add --yes";; esac
[[ $HOST_ONLY == no || $MODE == check ]] || die '--host-only is only available for check'
for tool in docker bash awk sed grep sort sha256sum tar find readlink install stat du df cp ln mv date cut cmp timeout tee diff xargs wc sleep; do command -v "$tool" >/dev/null || die "missing offline command: $tool"; done
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
BUNDLE=${BUNDLE:-$(dirname -- "$HERE")}
[[ -f $HERE/lib/release-images.sh ]] || die 'incomplete v3 directory: lib/release-images.sh'
if [[ -f $HERE/SHA256SUMS ]]; then
 (cd "$HERE"; sha256sum --quiet -c SHA256SUMS) || die 'v3 tool fails its formal checksums'
elif [[ $MODE != check ]]; then
 die 'execute changes from the formally packaged v3 attachment (SHA256SUMS required)'
fi
source "$HERE/lib/release-images.sh"
COMPOSE=(docker-compose)
if ! command -v docker-compose >/dev/null; then docker compose version >/dev/null 2>&1 || die 'offline Compose is unavailable'; COMPOSE=(docker compose); fi
compose() { (cd "$TARGET"; "${COMPOSE[@]}" -p "$PROJECT" --project-directory "$TARGET" -f "$TARGET/docker-compose.legacy.yml" "$@"); }
meta() { awk -F= -v k="$2" '$1==k{v=substr($0,length(k)+2)}END{print v}' "$1"; }

host_check() {
 local cid label path ref actual tagged type src dest writable volume
 canonical "$TARGET" && [[ -d $TARGET && ! -L $TARGET && -f $TARGET/.env && -f $TARGET/imgversion.conf && -f $TARGET/docker-compose.legacy.yml ]] || die 'target must be an existing canonical deployment'
 [[ $(stat -c %m -- "$TARGET") != "$TARGET" ]] || die 'target is a mount point; automatic directory rollback is not supported'
 if [[ -z $PROJECT ]]; then
  mapfile -t projects < <(docker ps -a --filter "label=com.docker.compose.project.working_dir=$TARGET" --format '{{.Label "com.docker.compose.project"}}' | sort -u)
  ((${#projects[@]}==1)) || die 'cannot determine one existing Compose project; give --project'
  PROJECT=${projects[0]}
 fi
 [[ $PROJECT =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ ]] || die 'invalid project name'
 docker ps -a --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT" > "$TMP/containers.txt"
 [[ -s $TMP/containers.txt ]] || die "project $PROJECT has no existing containers"
 : > "$TMP/containers.tsv"
 while IFS= read -r cid; do
  label=$(docker inspect "$cid" --format '{{index .Config.Labels "com.docker.compose.project"}}')
  path=$(docker inspect "$cid" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')
  [[ $label == "$PROJECT" && $(readlink -m -- "$path") == "$TARGET" ]] || die 'mixed Compose projects/deployment paths'
  ref=$(docker inspect "$cid" --format '{{.Config.Image}}'); actual=$(docker inspect "$cid" --format '{{.Image}}')
  tagged=$(docker image inspect "$ref" --format '{{.Id}}' 2>/dev/null || true)
  printf '%s\t%s\t%s\t%s\n' "$cid" "$ref" "$actual" "$tagged" >> "$TMP/containers.tsv"
  [[ $tagged == "$actual" ]] || printf 'WARN image tag drift: %s; container=%s tag=%s. Backup will save the container ID.\n' "$ref" "$actual" "${tagged:-missing}"
  docker inspect "$cid" --format '{{range .Mounts}}{{.Type}}{{"\t"}}{{.Source}}{{"\t"}}{{.Destination}}{{"\t"}}{{.RW}}{{"\t"}}{{.Name}}{{"\n"}}{{end}}' > "$TMP/mounts.tsv"
  while IFS=$'\t' read -r type src dest writable volume; do
   [[ -n $type ]] || continue
   case $type in
   bind)
    src=$(readlink -m -- "$src")
    case $src in
     /usr/share/zoneinfo/*) [[ $dest == /etc/localtime && $writable == false ]] || die "unsupported writable/system timezone mount: $src";;
     "$TARGET"|"$TARGET"/*|/var/run/docker.sock|/run/docker.sock|/dev/shm/dts-dbt-runtime|/dev/shm/dts-dbt-runtime/*|/etc/localtime|/etc/timezone|/etc/hosts) ;;
     *) die "external bind mount is outside the cold backup: $src -> $dest";; esac;;
   volume)
    if [[ $volume == "$PROJECT"_* ]]; then :
    elif [[ $volume =~ ^[0-9a-f]{64}$ && -d $src ]]; then
     entries=$(find "$src" -mindepth 1 -maxdepth 1 -print -quit) || die "cannot inspect anonymous volume: $volume"
     [[ -z $entries ]] || die "nonempty anonymous volume is outside the supported rollback: $volume"
     printf 'NOTE empty anonymous volume: %s -> %s; rechecked after services stop.\n' "$volume" "$dest"
    else die "external/anonymous volume is outside the supported rollback: $volume"; fi;;
   tmpfs) ;; *) die "unsupported persistent mount type: $type";;
   esac
  done < "$TMP/mounts.tsv"
 done < "$TMP/containers.txt"
 printf 'HOST CHECK PASS: project=%s target=%s; cold backup covers supported mounts.\n' "$PROJECT" "$TARGET"
 df -hP -- "$TARGET" | awk 'NR<=2'
}

bundle_check() {
 canonical "$BUNDLE" && [[ -d $BUNDLE ]] && apart "$TARGET" "$BUNDLE" || die 'bundle must be a canonical directory outside the target'
 [[ -d $BUNDLE/pkg/dts-stack && -d $BUNDLE/pkg/extra && -d $BUNDLE/images ]] || die 'bundle needs pkg/dts-stack, pkg/extra and images'
 release_inventory "$BUNDLE/pkg" "$BUNDLE/images" "$TMP/release"
 printf 'RELEASE CHECK PASS: source=%s; %s selected image(s), archive IDs and revisions verified.\n' "$RELEASE_SHA" "$(wc -l < "$TMP/release/catalog.tsv")"
 if cmp -s "$TARGET/docker-compose.legacy.yml" "$BUNDLE/pkg/dts-stack/docker-compose.legacy.yml"; then
  printf 'Product Compose: unchanged.\n'
 else
  # A site Compose may contain literal credentials. Do not print its raw diff into the console.
  printf 'Product Compose: DIFFERENT. Review the site settings before --accept-compose; the private plan/compose.diff is retained after backup.\n'
  sha256sum "$TARGET/docker-compose.legacy.yml" "$BUNDLE/pkg/dts-stack/docker-compose.legacy.yml"
 fi
}

load_run() {
 canonical "$RUN" && [[ -d $RUN && ! -L $RUN && -f $RUN/run.env && -f $RUN/run.sha256 ]] || die '--run must name an upgrade-all run directory'
 (cd "$RUN"; sha256sum --quiet -c run.sha256) || die 'run metadata/catalog changed'
 local accept_argument=$ACCEPT
 source "$RUN/run.env"
 [[ $accept_argument != yes ]] || ACCEPT=yes
}

select_run() {
 if [[ -n $RUN ]]; then load_run; return; fi
 local base=${OUTPUT:-$BUNDLE/evidence} pointer expected_target=$TARGET expected_bundle=$BUNDLE
 canonical "$BUNDLE" && [[ -d $BUNDLE ]] || die 'invalid release bundle; specify --bundle'
 canonical "$base" && apart "$TARGET" "$base" || die 'invalid evidence directory; specify --output or --run'
 pointer=$base/LATEST_RUN
 if [[ ! -e $pointer && ! -L $pointer ]]; then
  if [[ $MODE == status ]]; then printf '尚无升级记录。先执行 check，通过后再执行 apply；历史记录可用 --run 指定。\n'; exit 0; fi
  die '找不到最近升级记录；请用 --run 指定原运行目录，不要重新执行 apply'
 fi
 [[ -f $pointer && ! -L $pointer ]] && [[ $(wc -l < "$pointer") == 1 ]] || die 'invalid LATEST_RUN; specify the original --run directory'
 IFS= read -r RUN < "$pointer"
 load_run
 [[ $TARGET == "$expected_target" && $BUNDLE == "$expected_bundle" ]] || die '最近记录属于其他部署或交付目录；请核对后用 --run 明确指定'
 printf '使用升级记录：%s\n' "$RUN"
}

remember_run() {
 local pointer=$OUTPUT/.LATEST_RUN.$$
 printf '%s\n' "$RUN" > "$pointer"
 mv -fT -- "$pointer" "$OUTPUT/LATEST_RUN"
}

TMP=$(mktemp -d)
LOCK=''; TEE=''; PHASE=preflight; STEP=''; LOGGING=no
finish() {
 local rc=$?
 [[ -z $LOCK ]] || rmdir -- "$LOCK" 2>/dev/null || true
 rm -rf -- "$TMP"
 if [[ $LOGGING == yes ]]; then
  if ((rc)); then printf 'FAILED phase=%s step=%s exit=%s\n' "$PHASE" "$STEP" "$rc" | tee "$RUN/FAILED"; fi
  exec 1>&3 2>&4; wait "$TEE" 2>/dev/null || true
  if ((rc)); then
   printf 'STOP: phase=%s step=%s; evidence=%s/console.log\n' "$PHASE" "$STEP" "$RUN" >&2
   printf 'After review: bash %q resume --run %q --yes\nRollback: bash %q rollback --run %q --yes\n' "$HERE/upgrade-all.sh" "$RUN" "$HERE/upgrade-all.sh" "$RUN" >&2
  fi
 fi
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
if [[ $MODE == apply || ( $MODE == check && $HOST_ONLY == no ) ]]; then
 [[ -n $LEGACY_DOMAIN_IDS ]] || die '完整06patch升级需 --legacy-domain-ids FILE 及来源meta/hash；来源不明不执行旧域归档'
 bash "$HERE/lib/legacy-domain-retirement.sh" validate "$LEGACY_DOMAIN_IDS"
 DOMAIN_EVIDENCE=$(meta "$LEGACY_DOMAIN_IDS.meta" source_evidence)
 apart "$TARGET" "$LEGACY_DOMAIN_IDS" && apart "$TARGET" "$DOMAIN_EVIDENCE" || die 'legacy-domain-ids and source evidence must remain outside deployment'
fi
if [[ $MODE == check ]]; then
 host_check
 if [[ $HOST_ONLY == yes ]]; then printf 'HOST ONLY: release files, revisions and upgrade readiness were NOT checked.\n'; else bundle_check; fi
 exit 0
fi
if [[ $MODE == apply ]]; then
 host_check; bundle_check
 OUTPUT=${OUTPUT:-$BUNDLE/evidence}
 canonical "$OUTPUT" && apart "$TARGET" "$OUTPUT" || die 'output must be canonical and outside the deployment'
 RUN=$OUTPUT/upgrade-all-$(date +%Y%m%d-%H%M%S)-$$
 [[ ! -e $RUN ]] || die 'run directory already exists'
 install -d -m 700 "$RUN" "$RUN/done" "$RUN/selected-images" "$RUN/private"
 DOMAIN_INPUT=$LEGACY_DOMAIN_IDS
 cp -- "$DOMAIN_INPUT" "$RUN/private/legacy-domain-ids"
 cp -- "$DOMAIN_INPUT.meta" "$RUN/private/legacy-domain-ids.meta"
 LEGACY_DOMAIN_IDS=$RUN/private/legacy-domain-ids
 cp "$TMP/release/catalog.tsv" "$RUN/catalog.tsv"
 cp "$TMP/containers.tsv" "$RUN/containers-before.tsv"
 {
  printf 'declare -g TARGET=%q PROJECT=%q BUNDLE=%q OUTPUT=%q DROP=%q ACCEPT=%q WAIT=%q CLASS_WAIT=%q RELEASE_SHA=%q\n' "$TARGET" "$PROJECT" "$BUNDLE" "$OUTPUT" "$DROP" "$ACCEPT" "$WAIT" "$CLASS_WAIT" "$RELEASE_SHA"
 } > "$RUN/run.env"
 printf 'declare -g LEGACY_DOMAIN_IDS=%q\n' "$LEGACY_DOMAIN_IDS" >> "$RUN/run.env"
 (cd "$RUN"; sha256sum run.env catalog.tsv containers-before.tsv private/legacy-domain-ids private/legacy-domain-ids.meta > run.sha256)
 { printf '%s\0' "$DOMAIN_INPUT" "$DOMAIN_INPUT.meta" "$DOMAIN_EVIDENCE"
   find "$HERE" -type f -name '*.sh' -print0
   printf '%s\0' "$BUNDLE/pkg/extra/files-checksums.txt"
   (cd "$BUNDLE/pkg"; awk '{print $2}' extra/files-checksums.txt | while IFS= read -r f; do printf '%s\0' "$BUNDLE/pkg/$f"; done)
   find "$BUNDLE/images" -maxdepth 1 -type f -print0
 } | sort -zu | xargs -0 sha256sum > "$RUN/inputs.sha256"
 sha256sum "$TARGET/.env" "$TARGET/imgversion.conf" "$TARGET/docker-compose.legacy.yml" > "$RUN/target-before.sha256"
else
 select_run
fi
if [[ $MODE == status ]]; then
 printf 'Run: %s\nTarget: %s\nSource: %s\n' "$RUN" "$TARGET" "$RELEASE_SHA"
 for stage in backup plan install prerequisites migration; do [[ ! -f $RUN/done/$stage ]] || printf 'DONE %s\n' "$stage"; done
 if [[ -f $RUN/ROLLED_BACK ]]; then printf 'ROLLED BACK：已恢复旧版本，服务保持停止；核对后按旧版本启动方式启动。\n'; exit 0; fi
 [[ ! -f $RUN/FAILED ]] || cat "$RUN/FAILED"
 [[ ! -f $RUN/COMPLETE ]] || printf 'TECHNICAL COMPLETE; browser/user acceptance is separate.\n'
 exit 0
fi
if [[ -f $RUN/ROLLED_BACK ]]; then
 [[ $MODE == rollback ]] || die '该记录已回滚，不能 resume；请先核对旧版本运行状态'
 printf 'ROLLED BACK：该记录已回滚，不重复恢复。\n'; exit 0
fi
LOCK_PARENT=/data/dts-upgrade-evidence/upgrade-all-locks
install -d -m 700 "$LOCK_PARENT"
candidate=$LOCK_PARENT/$(printf '%s\n%s\n' "$TARGET" "$PROJECT" | sha256sum | cut -d' ' -f1)
mkdir -- "$candidate" 2>/dev/null || die "another/interrupted upgrade owns $candidate"
LOCK=$candidate
[[ $MODE != apply ]] || remember_run
exec 3>&1 4>&2
exec > >(trap '' INT; tee -a "$RUN/console.log") 2>&1
TEE=$!; LOGGING=yes
if [[ $MODE == rollback ]]; then
 PHASE=rollback
 bash "$HERE/inplace-upgrade.sh" rollback --backup "$RUN/backup" --yes
 printf '%s\n' "$(date -Iseconds)" > "$RUN/ROLLED_BACK"
 printf 'ROLLED BACK：已恢复整套冷备（含 PostgreSQL 数据）。服务保持停止，核对后按旧版本方式启动。\n'
 exit 0
fi
sha256sum --quiet -c "$RUN/inputs.sha256" || die 'tools/package/images changed since this run; restore the original inputs before resume'
if [[ -f $RUN/COMPLETE ]]; then printf 'TECHNICAL COMPLETE: %s (no upgrade steps repeated).\n' "$RUN"; exit 0; fi
printf 'Run %s; release source %s. Airflow remains stopped; failures require explicit recovery or rollback.\n' "$RUN" "$RELEASE_SHA"
for phase in backup plan install; do
 PHASE=$phase
 [[ ! -f $RUN/done/$phase ]] || continue
 case $phase in
 backup)
  sha256sum --quiet -c "$RUN/target-before.sha256" || die 'deployment changed after preflight'
  if [[ ! -f $RUN/backup/COMPLETE ]]; then
   bash "$HERE/inplace-upgrade.sh" backup --target "$TARGET" --backup "$RUN/backup" --project "$PROJECT" --yes
  fi
  (cd "$RUN/backup"; sha256sum --quiet -c SHA256SUMS) || die 'cold backup is incomplete/corrupt';;
 plan)
  if [[ ! -f $RUN/plan/STATE ]]; then
   bash "$HERE/inplace-upgrade.sh" plan --target "$TARGET" --backup "$RUN/backup" --package "$BUNDLE/pkg" --plan "$RUN/plan"
  fi
  [[ $(cat "$RUN/plan/STATE") == PLAN_READY ]] || die 'plan did not reach PLAN_READY';;
 install)
  [[ ! -s $RUN/plan/compose.diff || $ACCEPT == yes ]] || die "review $RUN/plan/compose.diff, then resume --run $RUN --accept-compose --yes"
  [[ ! -e $RUN/install.started ]] || die 'product installation was interrupted; inspect/rollback before continuing (no blind install replay)'
  (cd "$RUN/backup"; sha256sum --quiet -c SHA256SUMS) || die 'cold backup fails its checksums'
  while IFS=$'\t' read -r key ref id revision archive; do
   [[ $archive != - ]] || continue
   [[ -f $RUN/selected-images/$archive ]] || ln -- "$BUNDLE/images/$archive" "$RUN/selected-images/$archive" || cp -p -- "$BUNDLE/images/$archive" "$RUN/selected-images/$archive"
  done < "$RUN/catalog.tsv"
  cp "$RUN/catalog.tsv" "$RUN/selected-images/catalog.tsv"
  (cd "$RUN/selected-images"; sha256sum catalog.tsv > SHA256SUMS; for file in *.tar; do [[ ! -f $file ]] || sha256sum "$file" >> SHA256SUMS; done)
  printf 'accepted product Compose replacement %s\n' "$(date -Iseconds)" > "$RUN/compose-acceptance.txt"
  touch "$RUN/install.started"
  bash "$HERE/inplace-upgrade.sh" apply --plan "$RUN/plan" --images "$RUN/selected-images" --image-catalog "$RUN/catalog.tsv" --yes
  release_verify_loaded "$RUN/catalog.tsv"
  rm -f "$RUN/install.started";;
 esac
 printf 'done\n' > "$RUN/done/$phase"
done
release_verify_loaded "$RUN/catalog.tsv"
cmp -s "$TARGET/imgversion.conf" "$BUNDLE/pkg/dts-stack/imgversion.conf" || die 'installed imgversion.conf differs from the release'
compose config > "$TMP/compose.yml"
awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0} s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc)} s&&/^    image: / {r=$0;sub(/^    image: /,"",r);gsub(/["\047]/,"",r);print svc "\t" r}' "$TMP/compose.yml" > "$TMP/resolved.tsv"
while IFS=$'\t' read -r service ref; do
 [[ $ref != *'${'* ]] || die "Compose left an unresolved image for $service"
 grep -Fq $'\t'"$ref"$'\t' "$RUN/catalog.tsv" || die "effective Compose image is outside the release: $service=$ref"
done < "$TMP/resolved.tsv"
# Matching the set of tags is insufficient: platform and ingestion must not be swapped.
awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0} s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc)} s&&/^    image:.*\$\{IMAGE_/ {key=$0;sub(/^.*\$\{/,"",key);sub(/[:}].*$/,"",key);print svc "\t" key}' "$BUNDLE/pkg/dts-stack/docker-compose.legacy.yml" > "$TMP/service-keys.tsv"
while IFS=$'\t' read -r service key; do
 expected=$(awk -F '\t' -v key="$key" '$1==key{print $2}' "$RUN/catalog.tsv")
 actual=$(awk -F '\t' -v service="$service" '$1==service{print $2}' "$TMP/resolved.tsv")
 [[ -n $expected && $actual == "$expected" ]] || die "effective Compose image differs for $service ($key)"
done < "$TMP/service-keys.tsv"

wait_service() {
 local service=$1 end=$((SECONDS+WAIT)) cid state
 while ((SECONDS<end)); do
  cid=$(compose ps -q "$service")
  if [[ -n $cid ]]; then
   state=$(docker inspect "$cid" --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.State.ExitCode}}')
   case $state in 'running healthy'*|'running none'*|'exited none 0') return 0;; 'running unhealthy'*|'dead '*|'exited '*) die "prerequisite $service failed: $state";; esac
  fi
  sleep 3
 done
 die "prerequisite $service did not become ready"
}
PHASE=prerequisites
if [[ ! -f $RUN/done/prerequisites ]]; then
 # Reverse closure: none of the consumers of ingestion/platform may start them through depends_on.
 awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0} s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc);d=0;next} s&&/^    depends_on:/ {d=1;next} s&&d&&/^    [^ ]/ {d=0} s&&d&&/^      [A-Za-z0-9_.-]+:$/ {x=$0;sub(/^ +/,"",x);sub(/:$/,"",x);print svc "\t" x} s&&d&&/^      - [A-Za-z0-9_.-]+$/ {x=$0;sub(/^ +- /,"",x);print svc "\t" x}' "$TMP/compose.yml" > "$TMP/deps.tsv"
 declare -A LATER=([dts-platform]=1 [dts-ingestion]=1 [dts-platform-webapp]=1) STARTED=() WAITS=()
 while IFS=$'\t' read -r svc dep; do WAITS[$svc]="${WAITS[$svc]-} $dep"; done < "$TMP/deps.tsv"
 for ((changed=1;changed;)); do
  changed=0
  while IFS=$'\t' read -r svc dep; do
   if [[ -n ${LATER[$dep]-} && -z ${LATER[$svc]-} ]]; then LATER[$svc]=1; changed=1; fi
  done < "$TMP/deps.tsv"
 done
 PENDING=()
 while IFS= read -r svc; do
  [[ -z ${LATER[$svc]-} && $svc != dts-airflow-* ]] || continue
  PENDING+=("$svc")
 done < <(compose config --services)
 while ((${#PENDING[@]})); do
  NEXT=(); progressed=no
  for svc in "${PENDING[@]}"; do
   blocked=no
   for dep in ${WAITS[$svc]-}; do [[ -n ${STARTED[$dep]-} ]] || blocked=yes; done
   if [[ $blocked == yes ]]; then NEXT+=("$svc"); continue; fi
   compose up -d --no-deps --no-build "$svc"
   wait_service "$svc"; STARTED[$svc]=1; progressed=yes
  done
  [[ $progressed == yes ]] || die 'prerequisite graph has a cycle or needs an excluded/Airflow service; review it before starting anything else'
  PENDING=("${NEXT[@]}")
 done
 printf 'done\n' > "$RUN/done/prerequisites"
fi
PHASE=migration
if [[ ! -f $RUN/migration.path ]]; then
 out=$RUN/migration-$(date +%Y%m%d-%H%M%S)-$$
 install -d -m 700 "$out"
 extra=(--legacy-domain-ids "$LEGACY_DOMAIN_IDS"); [[ $DROP == no ]] || extra+=(--drop-old-models)
 STEP=01-check
 bash "$HERE/steps/01-check.sh" --target "$TARGET" --project "$PROJECT" --output "$out" --timeout "$WAIT" --classification-wait "$CLASS_WAIT" --hold-airflow "${extra[@]}"
 mapfile -t runs < <(find "$out" -mindepth 1 -maxdepth 1 -type d -name 'fix-platform-ingestion-steps-*')
 ((${#runs[@]}==1)) && [[ -f ${runs[0]}/steps/01-check.done ]] || die 'migration preflight did not create one completed run'
 printf '%s\n' "${runs[0]}" > "$RUN/migration.path"
fi
MIGRATION=$(cat "$RUN/migration.path")
canonical "$MIGRATION" && [[ $MIGRATION == "$RUN"/* && -d $MIGRATION/steps ]] || die 'invalid migration run path'
[[ ! -f $MIGRATION/backup.sha256 ]] || (cd "$MIGRATION"; sha256sum --quiet -c backup.sha256) || die 'migration database backup changed'
[[ ! -f $MIGRATION/scripts.sha256 ]] || sha256sum --quiet -c "$MIGRATION/scripts.sha256" || die 'migration scripts changed'
for STEP in 02-stop 03-backup 04-prepare 05-compare 06-resume 07-start 08-verify 09-dependents 10-airflow; do
 [[ ! -f $MIGRATION/steps/$STEP.done ]] || continue
 extra=(); case $STEP in 02-stop|04-prepare) extra+=(--yes);; esac
 bash "$HERE/steps/$STEP.sh" --run "$MIGRATION" "${extra[@]}"
done
[[ -f $MIGRATION/COMPLETE ]] || die 'migration steps did not reach COMPLETE'
printf 'done\n' > "$RUN/done/migration"
cp "$RUN/catalog.tsv" "$RUN/images-after.tsv"
(cd "$RUN"; sha256sum run.env catalog.tsv containers-before.tsv inputs.sha256 images-after.tsv migration.path > SHA256SUMS)
printf 'technical-complete\n' > "$RUN/COMPLETE"
rm -f "$RUN/FAILED"
printf 'TECHNICAL COMPLETE: %s; migration evidence: %s\n' "$RUN" "$MIGRATION"
printf '升级技术检查完成。请继续验收页面、数据和用户权限；Airflow 仍保持停止。\n'
if [[ -s $MIGRATION/screen-classification-failures.tsv ]]; then printf 'ATTENTION: screen configuration exceptions remain; review %s/screen-classification-failures.tsv.\n' "$MIGRATION"; fi
printf 'Airflow stays stopped. Browser/data/permission acceptance is still required.\n'
printf 'Original Airflow services to consider after acceptance:\n'
awk -F '\t' '$2~/^dts-airflow-/ && $5=="running"{print $2}' "$RUN/backup/containers.tsv" | sort -u
