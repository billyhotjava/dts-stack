#!/usr/bin/env bash
# 06patch -> v2.2.3 in-place upgrade on the production host: back up, plan, apply, roll back.
# Product files and compose are replaced from the package; .env values and config/ (MDM) are kept,
# and only the keys v2.2.3 adds to .env are generated, using the rules of the package's init.sh.
set -euo pipefail
umask 077
export LC_ALL=C
usage() {
 cat <<'HELP'
Usage:
  bash inplace-upgrade.sh backup   --target DIR --backup NEW_DIR [--project NAME] --yes
  bash inplace-upgrade.sh plan     --target DIR --backup DIR --package DIR --plan NEW_DIR
  bash inplace-upgrade.sh apply    --plan DIR --images DIR [--image-catalog FILE] --yes
  bash inplace-upgrade.sh rollback --backup DIR --yes
backup   Stops the project (compose down, volumes kept), saves the actual container image IDs and their original tag mappings,
         cold-copies the deployment directory and its named volumes, and verifies the copies.
plan     Read-only. Verifies the extracted v2.2.3 package (dts-stack/ + extra/), lists the product
         files to add or replace (config/ and services/certs/ stay as on site), the old Airflow
         DAG files to archive, and prepares the merged .env: existing lines kept, missing
         template keys generated per init.sh, service credentials rotated and paired as
         init.sh ensure_distinct_service_tokens does, IMAGE_* from the new imgversion.conf.
apply    Loads and checks the v2.2.3 images, archives the old DAGs, installs the product files and
         the merged .env, prepares runtime permissions and the dbt runtime profile root as
         init.sh does in legacy mode. It does not start services.
rollback Stops the project and restores the directory, named volumes and old images from backup.
After apply: start every service except dts-platform, dts-ingestion and dts-platform-webapp (README,
om.html), then fix-platform-ingestion.sh check and apply, which starts those three.
Requires root, Bash 4.4+, GNU coreutils/findutils, Docker and an offline Compose; no Python.
HELP
}
die() { printf 'STOP: %s\n' "$*" >&2; exit 2; }
fail() { printf 'FAILED: %s\n' "$*" >&2; exit 1; }
canon() { [[ $1 == /* && $1 != / && $1 != *$'\n'* && $1 != *$'\t'* && $(readlink -m -- "$1") == "$1" ]]; }
fresh() { canon "$1" && [[ ! -e $1 && ! -L $1 ]]; }
# Dies unless the filesystem of $1 has $2 bytes plus 1 GiB free; $3 names what needs the room.
need_space() {
 local free; free=$(df -PB1 -- "$1" | awk 'NR == 2 { print $4 }')
 (( free >= $2 + (1 << 30) )) || die "not enough free disk space for $3 under $1: $(( free / 1048576 )) MB free, $(( ($2 + (1 << 30)) / 1048576 )) MB needed (with 1 GB to spare); free space or use another disk"
}
apart() { [[ $1 != "$2" && $1 != "$2"/* && $2 != "$1"/* ]]; }
meta() { awk -F= -v k="$2" '$1==k{v=substr($0,length(k)+2)}END{print v}' "$1"; }
# Last value of KEY in an env file, without surrounding quotes.
env_get() { awk -F= -v k="$2" '$1==k{v=substr($0,length(k)+2)}END{gsub(/^["\047]|["\047]$/,"",v);print v}' "$1"; }
# Type, numeric owner, mode and path of every entry, then the content of every file.
manifest() { (cd "$1" && find . -printf '%y %U:%G %m %p\n' | sort -k4 && find . -type f -print0 | sort -z | xargs -0 -r sha256sum); }
running() { docker ps --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT"; }
compose() { (cd "$TARGET" && "${COMPOSE[@]}" -p "$PROJECT" --project-directory "$TARGET" -f "$TARGET/docker-compose.legacy.yml" "$@"); }
fernet() { head -c 32 /dev/urandom | base64 -w0 | tr '+/' '-_'; }
# Package modes follow the builder's umask (a root umask 077 build ships 0600/0700). New product
# files get the owner's read/execute bits for group and other; replaced files keep the site mode.
public_mode() { local m; m=$(stat -c %a -- "$1"); m=${m: -3}; printf '%s%s%s' "${m:0:1}" "$((${m:0:1} & 5))" "$((${m:0:1} & 5))"; }
x_where_readable() { local m=${1: -3} out='' d; for d in "${m:0:1}" "${m:1:1}" "${m:2:1}"; do out+=$((d | ((d & 4) >> 2))); done; printf '%s' "$out"; }
aeskey() { head -c 32 /dev/urandom | base64 -w0; }

(( BASH_VERSINFO[0] > 4 || (BASH_VERSINFO[0] == 4 && BASH_VERSINFO[1] >= 4) )) || die 'Bash 4.4+ required'
MODE=${1:-}
case "$MODE" in -h|--help|'') usage; exit 0 ;; backup|plan|apply|rollback) shift ;; *) usage >&2; exit 2 ;; esac
TARGET=''; BACKUP=''; PROJECT=''; PACKAGE=''; PLAN=''; IMAGES=''; CATALOG=''; YES=no
while (( $# )); do
 case "$1" in
 --yes) YES=yes; shift ;;
 --target|--backup|--project|--package|--plan|--images|--image-catalog)
  [[ $# -ge 2 && -n $2 && $2 != --* ]] || die "missing value for $1"
  case "$1" in --target) TARGET=$2;; --backup) BACKUP=$2;; --project) PROJECT=$2;; --package) PACKAGE=$2;; --plan) PLAN=$2;; --images) IMAGES=$2;; --image-catalog) CATALOG=$2;; esac
  shift 2 ;;
 *) die "unknown option: $1" ;;
 esac
done
[[ $EUID == 0 ]] || die 'run as root'
for TOOL in docker df du cut awk sort sha256sum base64 head tr cp mv find xargs cmp diff stat install readlink comm grep sed mktemp date chmod chown id; do
 command -v "$TOOL" >/dev/null || die "missing offline command: $TOOL"
done
COMPOSE=(docker-compose)
if ! command -v docker-compose >/dev/null; then
 docker compose version >/dev/null 2>&1 || die 'offline Compose is unavailable'
 COMPOSE=(docker compose)
fi

load_backup_meta() {
 canon "$BACKUP" && [[ -f $BACKUP/COMPLETE && -f $BACKUP/meta ]] || die 'backup must be a complete backup directory'
 TARGET=$(meta "$BACKUP/meta" target); PROJECT=$(meta "$BACKUP/meta" project)
 canon "$TARGET" && [[ $PROJECT =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ ]] || die 'backup meta is invalid'
}

do_backup() {
 [[ $YES == yes ]] || die 'backup stops the project; add --yes'
 canon "$TARGET" && [[ -d $TARGET && -f $TARGET/.env && -f $TARGET/docker-compose.legacy.yml ]] || die 'target must be an existing deployment with .env and docker-compose.legacy.yml'
 fresh "$BACKUP" && apart "$BACKUP" "$TARGET" || die 'backup must be a NEW canonical directory outside the target'
 if [[ -z $PROJECT ]]; then
  mapfile -t FOUND < <(docker ps -a --filter "label=com.docker.compose.project.working_dir=$TARGET" --format '{{.Label "com.docker.compose.project"}}' | sort -u)
  (( ${#FOUND[@]} == 1 )) || die "cannot tell the Compose project of $TARGET from its containers; pass --project"
  PROJECT=${FOUND[0]}
 fi
 [[ $PROJECT =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ ]] || die 'invalid project name'
 install -d -m 700 "$BACKUP" "$BACKUP/private" "$BACKUP/images" "$BACKUP/volumes"
 printf 'target=%s\nproject=%s\ncreated=%s\n' "$TARGET" "$PROJECT" "$(date '+%F %T %z')" > "$BACKUP/meta"
 echo "[1/5] Inventory of project $PROJECT"
 : > "$BACKUP/containers.tsv"; : > "$BACKUP/private/volumes.raw"
 while IFS= read -r ID; do
  [[ -n $ID ]] || continue
  docker inspect "$ID" --format '{{.Name}}{{"\t"}}{{index .Config.Labels "com.docker.compose.service"}}{{"\t"}}{{.Image}}{{"\t"}}{{.Config.Image}}{{"\t"}}{{.State.Status}}' >> "$BACKUP/containers.tsv"
  docker inspect "$ID" --format '{{range .Mounts}}{{if eq .Type "volume"}}{{.Name}}{{"\n"}}{{end}}{{end}}' >> "$BACKUP/private/volumes.raw"
 done < <(docker ps -a --no-trunc -q --filter "label=com.docker.compose.project=$PROJECT")
 [[ -s $BACKUP/containers.tsv ]] || die "project $PROJECT has no containers; check --project"
 # A build/docker load may already have moved a tag while its old container still exists.
 # Keep the actual container IDs; two distinct originals behind one tag cannot be rolled back unambiguously.
 compose config > "$BACKUP/private/compose.before.yml" 2> "$BACKUP/private/compose.before.stderr" || die 'cannot resolve the original Compose images'
 awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0} s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc)} s&&/^    image: / {r=$0;sub(/^    image: /,"",r);gsub(/["\047]/,"",r);print svc "\t" r}' "$BACKUP/private/compose.before.yml" > "$BACKUP/private/service-images.tsv"
 declare -A ORIGINAL_IDS=()
 local CNAME CSERVICE CID CREF CSTATE DECLARED ALIAS
 while IFS=$'\t' read -r CNAME CSERVICE CID CREF CSTATE; do
  [[ -n $CID && -n $CREF && $CREF != *@* ]] || die "unsupported original image reference: $CREF"
  DECLARED=$(awk -F '\t' -v svc="$CSERVICE" '$1==svc{print $2}' "$BACKUP/private/service-images.tsv")
  [[ $DECLARED != *$'\n'* && $DECLARED != *'${'* && $DECLARED != *@* ]] || die "unsupported Compose reference for $CSERVICE"
  # A container created from an ID/older alias still needs its actual image restored under the
  # service reference which the saved Compose will use when the old deployment is started again.
  for ALIAS in "$CREF" "$DECLARED"; do
   [[ -n $ALIAS ]] || continue
   [[ -z ${ORIGINAL_IDS[$ALIAS]-} || ${ORIGINAL_IDS[$ALIAS]} == "$CID" ]] || die "multiple container image IDs use $ALIAS; review before backup"
   ORIGINAL_IDS[$ALIAS]=$CID
  done
 done < "$BACKUP/containers.tsv"
 # Compose named volumes only; anonymous volumes are not reattached after down.
 { grep -E "^${PROJECT}_[A-Za-z0-9_.-]+$" "$BACKUP/private/volumes.raw" || true; } | sort -u > "$BACKUP/volumes.txt"
 { grep -vE "^(${PROJECT}_[A-Za-z0-9_.-]+)?$" "$BACKUP/private/volumes.raw" || true; } | sort -u > "$BACKUP/private/anonymous-volumes.txt"
 while IFS= read -r VOL; do
  [[ $VOL =~ ^[0-9a-f]{64}$ ]] || die "external volume requires a separate recovery plan: $VOL"
 done < "$BACKUP/private/anonymous-volumes.txt"
 { cut -f4 "$BACKUP/containers.tsv"
   printf '%s\n' "${!ORIGINAL_IDS[@]}"
   for FILE in "$TARGET/imgversion.conf" "$TARGET/.env"; do [[ ! -f $FILE ]] || awk -F= '/^IMAGE_[A-Z0-9_]+=/{v=substr($0,length($1)+2);gsub(/^["\047]|["\047]$/,"",v);if(v!="")print v}' "$FILE"; done
 } | sort -u > "$BACKUP/private/image-refs.txt"
 : > "$BACKUP/images.tsv"
 while IFS= read -r REF; do
  if [[ -n ${ORIGINAL_IDS[$REF]-} ]]; then
   ID=${ORIGINAL_IDS[$REF]}
   [[ $(docker image inspect "$ID" --format '{{.Id}}') == "$ID" ]] || die "original container image is unavailable: $REF ($ID)"
   printf '%s\t%s\n' "$REF" "$ID" >> "$BACKUP/images.tsv"
  elif ID=$(docker image inspect "$REF" --format '{{.Id}}' 2>/dev/null); then
   printf '%s\t%s\n' "$REF" "$ID" >> "$BACKUP/images.tsv"
  fi
 done < "$BACKUP/private/image-refs.txt"
 # The images, a full copy of the deployment (PG data included) and the named volumes all go to $BACKUP.
 # Shared image layers are counted once per image, so the estimate errs on the safe side.
 NEED=$(du -sb -- "$TARGET" | cut -f1)
 while IFS=$'\t' read -r REF ID; do NEED=$((NEED + $(docker image inspect "$ID" --format '{{.Size}}'))); done < "$BACKUP/images.tsv"
 while IFS= read -r VOL; do NEED=$((NEED + $(du -sb -- "$(docker volume inspect "$VOL" --format '{{.Mountpoint}}')" | cut -f1))); done < "$BACKUP/volumes.txt"
 # Only the inventory exists yet and the project still runs; remove this run's own new directory so a
 # retry can use the same path.
 ( need_space "$BACKUP" "$NEED" 'the backup' ) || { rm -rf -- "$BACKUP"; exit 2; }
 echo "[2/5] Save $(wc -l < "$BACKUP/images.tsv") image tags (same tags are overwritten by the new version)"
 mapfile -t REFS < <(cut -f2 "$BACKUP/images.tsv" | sort -u)
 docker save -o "$BACKUP/images/images.tar" "${REFS[@]}"
 [[ -s $BACKUP/images/images.tar ]] || fail 'image archive is empty'
 echo "[3/5] Stop project $PROJECT (compose down; named volumes are kept)"
 # PostgreSQL needs time for its shutdown checkpoint; the default 10 s ends a large cluster with SIGKILL.
 # Preserve container definitions until empty anonymous volumes are verified with all writers stopped.
 compose stop -t 120 > "$BACKUP/private/stop.log" 2>&1 || fail "compose stop failed; see $BACKUP/private/stop.log"
 [[ -z $(running) ]] || fail 'project containers are still running after stop'
 while IFS= read -r VOL; do
  local MOUNT ENTRY
  MOUNT=$(docker volume inspect "$VOL" --format '{{.Mountpoint}}') || die "cannot inspect anonymous volume: $VOL"
  [[ -d $MOUNT ]] || die "anonymous volume path is unavailable: $VOL"
  ENTRY=$(find "$MOUNT" -mindepth 1 -maxdepth 1 -print -quit) || die "cannot read anonymous volume: $VOL"
  [[ -z $ENTRY ]] || die "nonempty anonymous volume $VOL: original containers kept stopped; review before down/upgrade"
 done < "$BACKUP/private/anonymous-volumes.txt"
 compose down -t 120 >> "$BACKUP/private/stop.log" 2>&1 || fail "compose down failed; see $BACKUP/private/stop.log"
 [[ -z $(running) ]] || fail 'project containers are still running after down'
 [[ -z $(find "$TARGET/services/dts-pg/data" -name postmaster.pid 2>/dev/null) ]] || fail 'PostgreSQL did not shut down cleanly (postmaster.pid present): start dts-pg alone, wait until it is healthy, stop it with "docker-compose -f docker-compose.legacy.yml stop -t 300 dts-pg", then run backup again with a new --backup directory'
 echo "[4/5] Cold copy of $TARGET"
 cp -a --reflink=never -- "$TARGET" "$BACKUP/dts-stack"
 manifest "$TARGET" > "$BACKUP/private/target.manifest"
 manifest "$BACKUP/dts-stack" > "$BACKUP/private/backup.manifest"
 cmp -s "$BACKUP/private/target.manifest" "$BACKUP/private/backup.manifest" || fail 'directory copy differs from the target'
 echo "[5/5] Named volumes: $(tr '\n' ' ' < "$BACKUP/volumes.txt")"
 PGIMG=$(awk -F '\t' '$2=="dts-pg"{print $4; exit}' "$BACKUP/containers.tsv")
 if [[ -s $BACKUP/volumes.txt ]]; then
  [[ -n $PGIMG ]] || fail 'no dts-pg image to archive volumes with'
  while IFS= read -r VOL; do
   docker run --rm --security-opt seccomp=unconfined --entrypoint tar -v "$VOL:/v:ro" -v "$BACKUP/volumes:/b" "$PGIMG" -C /v -cpf "/b/$VOL.tar" . || fail "volume backup failed: $VOL"
  done < "$BACKUP/volumes.txt"
 fi
 (cd "$BACKUP" && find images volumes -type f -name '*.tar' -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS && sha256sum meta containers.tsv images.tsv volumes.txt private/backup.manifest >> SHA256SUMS)
 printf 'complete\n' > "$BACKUP/COMPLETE"
 printf 'BACKUP COMPLETE: %s (services stay stopped)\n' "$BACKUP"
}

do_plan() {
 load_backup_meta
 fresh "$PLAN" && apart "$PLAN" "$TARGET" || die 'plan must be a NEW canonical directory outside the target'
 canon "$PACKAGE" && [[ -d $PACKAGE/dts-stack && -d $PACKAGE/extra ]] || die 'package must be the extracted package root (dts-stack/ and extra/)'
 apart "$PACKAGE" "$TARGET" || die 'package must be outside the target'
 PKG=$PACKAGE/dts-stack
 [[ -z $(running) ]] || die 'project must be stopped; run backup first'
 install -d -m 700 "$PLAN" "$PLAN/private" "$PLAN/site-diff"
 printf 'target=%s\nproject=%s\nbackup=%s\npackage=%s\n' "$TARGET" "$PROJECT" "$BACKUP" "$PACKAGE" > "$PLAN/plan.meta"
 # The package's own helpers check it against its file list; the operator checks the package digest.
source "$PKG/bin/lib/dts-runtime-files.sh"
dts_verify_package_files "$PKG" "$PACKAGE/extra" > "$PLAN/package-verify.log" 2>&1 || fail "package verification failed; see $PLAN/package-verify.log"
 echo "[1/3] Package verified against extra/files-checksums.txt"
 # .env: keep every site line, add the template keys init.sh would generate, refresh IMAGE_*.
 awk '/cat > "\$\{env_tmp\}" <<EOF$/{s=1;next} s&&/^EOF$/{exit} s&&/^[A-Z][A-Z0-9_]*=/{sub(/=.*/,"");print}' "$PKG/init.sh" | sort -u > "$PLAN/private/template.keys"
 (( $(wc -l < "$PLAN/private/template.keys") > 100 )) || fail 'cannot read the .env template from the package init.sh'
 grep -oE '^[A-Z][A-Z0-9_]*=' "$TARGET/.env" | tr -d = | sort -u > "$PLAN/private/site.keys"
 comm -23 "$PLAN/private/template.keys" "$PLAN/private/site.keys" > "$PLAN/private/missing.keys"
 declare -A NEW=() HOW=() COPY=()
 local KEY RULE RHS UNKNOWN=()
 while IFS= read -r KEY; do
  if [[ $KEY == COMPOSE_PROJECT_NAME ]]; then NEW[$KEY]=$PROJECT; HOW[$KEY]=project; continue; fi
  RULE=$(grep -m1 -E "^[[:space:]]*: \"\\\$\{$KEY:=" "$PKG/init.sh" || true)
  if [[ -n $RULE ]]; then
   RHS=$(sed -E "s/^[[:space:]]*: \"\\\$\{$KEY:=(.*)\}\"[[:space:]]*$/\1/" <<< "$RULE")
   case "$RHS" in
   '$(generate_fernet)') NEW[$KEY]=$(fernet); HOW[$KEY]=generated ;;
   '$(generate_aes_key)') NEW[$KEY]=$(aeskey); HOW[$KEY]=generated ;;
   '$(id -u)') NEW[$KEY]=$(id -u); HOW[$KEY]=default ;;
   *)
    if [[ $RHS =~ ^\$\{([A-Z][A-Z0-9_]*)\}$ ]]; then COPY[$KEY]=${BASH_REMATCH[1]}; HOW[$KEY]="copy:${BASH_REMATCH[1]}"
    elif [[ $RHS != *'$'* && $RHS != *'`'* && $RHS != *'"'* ]]; then NEW[$KEY]=$RHS; HOW[$KEY]=default
    else UNKNOWN+=("$KEY"); fi ;;
   esac
  elif RULE=$(grep -m1 -E "^[[:space:]]*$KEY=\"\\\$\{[A-Z][A-Z0-9_]*\}\"[[:space:]]*$" "$PKG/init.sh"); then
   # Outbound tokens are forced to equal the receiving service's inbound token.
   COPY[$KEY]=$(sed -E 's/.*\$\{([A-Z][A-Z0-9_]*)\}.*/\1/' <<< "$RULE"); HOW[$KEY]="pair:${COPY[$KEY]}"
  else UNKNOWN+=("$KEY"); fi
 done < "$PLAN/private/missing.keys"
 ((${#UNKNOWN[@]} == 0)) || die "new .env keys without a supported init.sh rule; review them: ${UNKNOWN[*]}"
 for KEY in "${!COPY[@]}"; do
  if [[ -n ${NEW[${COPY[$KEY]}]+x} ]]; then NEW[$KEY]=${NEW[${COPY[$KEY]}]}; else NEW[$KEY]=$(env_get "$TARGET/.env" "${COPY[$KEY]}"); fi
 done
 [[ -z $(env_get "$TARGET/.env" COMPOSE_PROJECT_NAME) || $(env_get "$TARGET/.env" COMPOSE_PROJECT_NAME) == "$PROJECT" ]] || die 'COMPOSE_PROJECT_NAME in .env differs from the running project'
 # Mirror init.sh ensure_distinct_service_tokens: before credential version 2 (06patch reused the
 # 10-character installation password, which v2.2.3 services reject below 32) every service token is
 # rotated; afterwards empty, short or duplicate ones are. Outbound tokens then follow their pair.
 declare -A SET=() SEEN=()
 local VERSION VALUE OTHER GS GE ADMIN_SHARED TOKENS=()
 mapfile -t TOKENS < <(awk '/local -a token_names=\(/{s=1;next} s&&/^[[:space:]]*\)/{exit} s{gsub(/[[:space:]]/,"");if($0!="")print}' "$PKG/init.sh")
 VERSION=$(env_get "$TARGET/.env" DTS_SERVICE_TOKEN_VERSION); VERSION=${VERSION:-${NEW[DTS_SERVICE_TOKEN_VERSION]-1}}
 ADMIN_SHARED=$(env_get "$TARGET/.env" DTS_ADMIN_SERVICE_TOKEN)
 if ((${#TOKENS[@]})); then
  if [[ $VERSION != 2 ]]; then
   for KEY in "${TOKENS[@]}"; do SET[$KEY]=$(fernet); HOW[$KEY]=rotated; done
   SET[DTS_SERVICE_TOKEN_VERSION]=2; HOW[DTS_SERVICE_TOKEN_VERSION]=rotated
  else
   for KEY in "${TOKENS[@]}"; do
    VALUE=${NEW[$KEY]-$(env_get "$TARGET/.env" "$KEY")}
    if [[ -z $VALUE || ${#VALUE} -lt 32 || -n ${SEEN[$VALUE]+x} || ( -n $ADMIN_SHARED && $VALUE == "$ADMIN_SHARED" ) ]]; then
     VALUE=$(fernet); SET[$KEY]=$VALUE; HOW[$KEY]=rotated
    fi
    SEEN[$VALUE]=1
   done
  fi
 fi
 GS=$(grep -n -m1 '^generate_env_base' "$PKG/init.sh" | cut -d: -f1); GE=$(grep -n -m1 'cat > "${env_tmp}" <<EOF' "$PKG/init.sh" | cut -d: -f1)
 if [[ -n $GS && -n $GE ]]; then
  while IFS=$'\t' read -r KEY OTHER; do
   SET[$KEY]=${SET[$OTHER]-${NEW[$OTHER]-$(env_get "$TARGET/.env" "$OTHER")}}; HOW[$KEY]="pair:$OTHER"
  done < <(sed -n "${GS},${GE}p" "$PKG/init.sh" | sed -nE 's/^[[:space:]]*([A-Z][A-Z0-9_]*)="\$\{([A-Z][A-Z0-9_]*)\}"[[:space:]]*$/\1\t\2/p')
 fi
 cp -p -- "$TARGET/.env" "$PLAN/private/after.env"
 [[ -z $(tail -c1 "$PLAN/private/after.env") ]] || printf '\n' >> "$PLAN/private/after.env"
 : > "$PLAN/env-plan.tsv"
 local VAL OLD
 while IFS= read -r LINE; do
  [[ $LINE =~ ^(IMAGE_[A-Z0-9_]+)=(.*)$ ]] || continue
  KEY=${BASH_REMATCH[1]}; VAL=${BASH_REMATCH[2]}; OLD=$(env_get "$TARGET/.env" "$KEY")
  if grep -qE "^$KEY=" "$PLAN/private/after.env"; then
   [[ $OLD == "$VAL" ]] && continue
   awk -v k="$KEY" -v line="$KEY=$VAL" -F= '$1==k{print line;next}{print}' "$PLAN/private/after.env" > "$PLAN/private/after.tmp"
   cat "$PLAN/private/after.tmp" > "$PLAN/private/after.env"; rm -f "$PLAN/private/after.tmp"
   printf '%s\tIMAGE_UPDATE\t%s -> %s\n' "$KEY" "$OLD" "$VAL" >> "$PLAN/env-plan.tsv"
  else
   printf '%s=%s\n' "$KEY" "$VAL" >> "$PLAN/private/after.env"; printf '%s\tIMAGE_ADD\t%s\n' "$KEY" "$VAL" >> "$PLAN/env-plan.tsv"
  fi
 done < <(grep -E '^IMAGE_[A-Z0-9_]+=' "$PKG/imgversion.conf")
 for KEY in $(printf '%s\n' "${!SET[@]}" | sort); do
  if grep -qE "^$KEY=" "$PLAN/private/after.env"; then
   [[ $(env_get "$PLAN/private/after.env" "$KEY") != "${SET[$KEY]}" ]] || continue
   awk -v k="$KEY" -v line="$KEY=${SET[$KEY]}" -F= '$1==k{print line;next}{print}' "$PLAN/private/after.env" > "$PLAN/private/after.tmp"
   cat "$PLAN/private/after.tmp" > "$PLAN/private/after.env"; rm -f "$PLAN/private/after.tmp"
   printf '%s\tUPDATE\t%s\n' "$KEY" "${HOW[$KEY]}" >> "$PLAN/env-plan.tsv"
  else
   NEW[$KEY]=${SET[$KEY]}
  fi
 done
 if [[ -s $PLAN/private/missing.keys ]]; then
  printf '# Added by the v2.2.3 in-place upgrade on %s\n' "$(date +%F)" >> "$PLAN/private/after.env"
  while IFS= read -r KEY; do
   printf '%s=%s\n' "$KEY" "${NEW[$KEY]}" >> "$PLAN/private/after.env"
   printf '%s\tADD\t%s\n' "$KEY" "${HOW[$KEY]}" >> "$PLAN/env-plan.tsv"
  done < "$PLAN/private/missing.keys"
 fi
 chmod 600 "$PLAN/private/after.env"
 echo "[2/3] .env: $(grep -c $'\tADD\t' "$PLAN/env-plan.tsv" || true) keys to add, $(grep -c $'\tUPDATE\t' "$PLAN/env-plan.tsv" || true) credentials to rotate or re-pair, $(grep -c IMAGE_ "$PLAN/env-plan.tsv" || true) image entries to update; see env-plan.tsv"
 # Product files replace the site copies; config/ and services/certs/ stay as on site.
 : > "$PLAN/files.tsv"
 local REL ACT
 while IFS= read -r -d '' REL; do
  REL=${REL#./}
  # Site data lives directly under services/<service>/data; deeper */data/* paths (for example the
  # OpenMetadata schema modules in the Airflow runtime) are product code.
  if [[ $REL == .env || $REL == logs/* || $REL =~ ^services/[^/]+/data/ ]]; then printf 'SKIP_SITE_DATA\t%s\n' "$REL" >> "$PLAN/files.tsv"; continue; fi
  dts_no_symlink_path "$TARGET" "$REL" || fail "unsafe target path (symlink): $REL"
  if [[ ! -e $TARGET/$REL ]]; then ACT=ADD
  elif cmp -s -- "$PKG/$REL" "$TARGET/$REL"; then ACT=SAME
  else
   case "$REL" in
   config/*|services/certs/*) ACT=KEEP_SITE; install -D -m 600 -- "$PKG/$REL" "$PLAN/site-diff/$REL.new" ;;
   *) ACT=REPLACE ;;
   esac
  fi
  printf '%s\t%s\n' "$ACT" "$REL" >> "$PLAN/files.tsv"
 done < <(cd "$PKG" && find . -type f -print0 | sort -z)
 # Old DAGs were generated by 06patch for the retired direct-dbt flow; the package ships none.
 # Only Python DAG files move; .airflowignore and other files stay (init.sh writes .airflowignore).
 : > "$PLAN/archive.tsv"
 if [[ -d $TARGET/services/dts-airflow/dags ]]; then
  while IFS= read -r -d '' REL; do
   [[ $REL == *.py ]] || continue
   REL=services/dts-airflow/dags/${REL#./}
   [[ -e $PKG/$REL ]] || printf 'ARCHIVE\t%s\n' "$REL" >> "$PLAN/archive.tsv"
  done < <(cd "$TARGET/services/dts-airflow/dags" && find . -type f -print0 | sort -z)
 fi
 diff -u "$TARGET/docker-compose.legacy.yml" "$PKG/docker-compose.legacy.yml" > "$PLAN/compose.diff" || true
 (cd "$PLAN" && sha256sum plan.meta env-plan.tsv files.tsv archive.tsv private/after.env > plan.sha256)
 sha256sum "$TARGET/.env" "$TARGET/docker-compose.legacy.yml" "$TARGET/imgversion.conf" "$BACKUP/COMPLETE" "$BACKUP/SHA256SUMS" "$PACKAGE/extra/files-checksums.txt" > "$PLAN/private/inputs.sha256"
 printf 'PLAN_READY\n' > "$PLAN/STATE"
 echo "[3/3] Files: $(awk -F '\t' '{n[$1]++}END{for(k in n)printf "%s=%d ",k,n[k]}' "$PLAN/files.tsv"); DAGs to archive: $(wc -l < "$PLAN/archive.tsv")"
 printf 'PLAN READY: %s. Review env-plan.tsv, files.tsv (KEEP_SITE copies in site-diff/), archive.tsv and compose.diff before apply.\n' "$PLAN"
}

do_apply() {
 [[ $YES == yes ]] || die 'apply changes the deployment; add --yes'
 canon "$PLAN" && [[ -f $PLAN/plan.meta && $(cat "$PLAN/STATE" 2>/dev/null) == PLAN_READY ]] || die 'plan must be a PLAN_READY directory'
 TARGET=$(meta "$PLAN/plan.meta" target); PROJECT=$(meta "$PLAN/plan.meta" project)
 BACKUP=$(meta "$PLAN/plan.meta" backup); PACKAGE=$(meta "$PLAN/plan.meta" package); PKG=$PACKAGE/dts-stack
 (cd "$PLAN" && sha256sum --quiet -c plan.sha256) || die 'plan files changed since planning'
 sha256sum --quiet -c "$PLAN/private/inputs.sha256" || die 'target, backup or package changed since planning; plan again'
 [[ -z $(running) ]] || die 'project must be stopped'
 canon "$IMAGES" && [[ -f $IMAGES/SHA256SUMS ]] || die 'images must be a directory with SHA256SUMS'
 (cd "$IMAGES" && sha256sum --quiet -c SHA256SUMS) || die 'image archives fail their checksums'
 echo "[1/6] Load v2.2.3 images"
 while IFS= read -r TAR; do
  docker load -i "$IMAGES/$TAR" > /dev/null || fail "docker load failed: $TAR"
 done < <(awk '$2 ~ /\.tar$/ {print $2}' "$IMAGES/SHA256SUMS")
 if [[ -n $CATALOG ]]; then
  canon "$CATALOG" && [[ -f $CATALOG && ! -L $CATALOG ]] || die 'image catalog must be a canonical regular file'
  source "$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)/lib/release-images.sh"
  release_verify_loaded "$CATALOG"
 fi
 : > "$PLAN/images-after.tsv"
 local KEY REF ARCH
 while IFS= read -r KEY; do
  REF=$(env_get "$PLAN/private/after.env" "$KEY")
  [[ -n $REF ]] || fail "$KEY has no value in the merged .env"
  ARCH=$(docker image inspect "$REF" --format '{{.Architecture}}' 2>/dev/null) || fail "image missing after load: $REF ($KEY)"
  [[ $ARCH == arm64 ]] || fail "image is not arm64: $REF"
  printf '%s\t%s\t%s\n' "$KEY" "$REF" "$(docker image inspect "$REF" --format '{{.Id}}')" >> "$PLAN/images-after.tsv"
 done < <(grep -oE '\$\{IMAGE_[A-Z0-9_]+' "$PKG/docker-compose.legacy.yml" | cut -c3- | sort -u)
 echo "[2/6] Archive $(wc -l < "$PLAN/archive.tsv") old DAG file(s) into $PLAN/archived-dags"
 local REL ACT TMP MODE_NEW
 while IFS=$'\t' read -r ACT REL; do
  install -d -m 700 "$(dirname -- "$PLAN/archived-dags/$REL")"
  mv -- "$TARGET/$REL" "$PLAN/archived-dags/$REL"
 done < "$PLAN/archive.tsv"
 echo "[3/6] Install product files"
 # Create only missing directories, with the package's modes; existing site directories keep theirs.
 while IFS= read -r -d '' REL; do
  REL=${REL#./}
  [[ -d $TARGET/$REL ]] || install -d -m "$(public_mode "$PKG/$REL")" -- "$TARGET/$REL"
 done < <(cd "$PKG" && find . -mindepth 1 -type d ! -path './logs' ! -path './logs/*' ! -regex '\./services/[^/]+/data\(/.*\)?' -print0 | sort -z)
 while IFS=$'\t' read -r ACT REL; do
  [[ $ACT == ADD || $ACT == REPLACE ]] || continue
  cp -- "$PKG/$REL" "$TARGET/$REL.inplace-new"
  if [[ $ACT == REPLACE ]]; then
   MODE_NEW=$(stat -c %a -- "$TARGET/$REL")
   [[ ! -x $PKG/$REL ]] || MODE_NEW=$(x_where_readable "$MODE_NEW")
   chown --reference="$TARGET/$REL" -- "$TARGET/$REL.inplace-new"
  else
   MODE_NEW=$(public_mode "$PKG/$REL")
  fi
  chmod "$MODE_NEW" -- "$TARGET/$REL.inplace-new"
  mv -f -- "$TARGET/$REL.inplace-new" "$TARGET/$REL"
 done < "$PLAN/files.tsv"
 echo "[4/6] Install merged .env"
 TMP=$(mktemp "$TARGET/.env.inplace.XXXXXX")
 cat "$PLAN/private/after.env" > "$TMP"
 chown --reference="$TARGET/.env" "$TMP"; chmod 600 "$TMP"
 mv -T -- "$TMP" "$TARGET/.env"
 echo "[5/6] Prepare runtime permissions (package dts_prepare_runtime_permissions)"
 (source "$TARGET/bin/lib/dts-runtime-files.sh" && dts_prepare_runtime_permissions "$TARGET") || fail 'runtime permission preparation failed'
 # Same privileged preflight as init.sh prepare_dbt_runtime_profile_root in legacy mode.
 echo "[6/6] Prepare the dbt runtime profile root under /dev/shm"
 [[ $(env_get "$TARGET/.env" DTS_DBT_RUNTIME_PROFILE_EXPECTED_UID) =~ ^[0-9]+$ && -n $(env_get "$TARGET/.env" IMAGE_DTS_PLATFORM) ]] \
  || fail 'merged .env lacks DTS_DBT_RUNTIME_PROFILE_EXPECTED_UID or IMAGE_DTS_PLATFORM'
 docker run --rm --network none --read-only --user 0:0 --cap-drop ALL --cap-add CHOWN --cap-add FOWNER \
  --security-opt label=disable --security-opt no-new-privileges \
  -e "DTS_DBT_RUNTIME_PROFILE_EXPECTED_UID=$(env_get "$TARGET/.env" DTS_DBT_RUNTIME_PROFILE_EXPECTED_UID)" \
  -e DTS_DBT_RUNTIME_PROFILE_REPAIR_DOCKER_CREATED_ROOT=true \
  -e DTS_DBT_RUNTIME_PROFILE_ROOT=/host-dev-shm/dts-dbt-runtime \
  -v /dev/shm:/host-dev-shm \
  -v "$TARGET/services/dts-platform/prepare-dbt-runtime-profile-root.sh:/opt/dts/bin/prepare-dbt-runtime-profile-root.sh:ro" \
  --entrypoint /bin/sh "$(env_get "$TARGET/.env" IMAGE_DTS_PLATFORM)" /opt/dts/bin/prepare-dbt-runtime-profile-root.sh \
  > "$PLAN/dbt-runtime-root.log" 2>&1 || fail "dbt runtime profile root preparation failed; see $PLAN/dbt-runtime-root.log"
 printf 'APPLIED\n' > "$PLAN/STATE"
 printf 'APPLIED: services not started. Next in %s: start every service except dts-platform, dts-ingestion and dts-platform-webapp (README, om.html), then fix-platform-ingestion.sh check and apply. Roll back with: inplace-upgrade.sh rollback --backup %s --yes\n' "$TARGET" "$BACKUP"
}

do_rollback() {
 [[ $YES == yes ]] || die 'rollback replaces the deployment; add --yes'
 load_backup_meta
 (cd "$BACKUP" && sha256sum --quiet -c SHA256SUMS) || die 'backup fails its checksums'
 echo "[1/4] Stop project $PROJECT"
 if [[ -n $(docker ps -a -q --filter "label=com.docker.compose.project=$PROJECT") && -f $TARGET/docker-compose.legacy.yml ]]; then
  compose down -t 120 > "$BACKUP/private/rollback-stop.log" 2>&1 || true
 fi
 while IFS= read -r ID; do [[ -z $ID ]] || docker stop "$ID" > /dev/null; done < <(running)
 [[ -z $(running) ]] || fail 'project containers are still running'
 echo "[2/4] Restore $TARGET from backup"
 [[ $(stat -c %m -- "$TARGET") != "$TARGET" ]] || fail 'target is a mount point; restore its contents manually from the backup'
 local ASIDE="$TARGET.rollback-$(date +%Y%m%d-%H%M%S)"
 [[ ! -e $ASIDE ]] || fail "exists: $ASIDE"
 mv -T -- "$TARGET" "$ASIDE"
 cp -a --reflink=never -- "$BACKUP/dts-stack" "$TARGET"
 manifest "$TARGET" | cmp -s - "$BACKUP/private/backup.manifest" || fail 'restored directory differs from the backup'
 echo "[3/4] Restore old images"
 docker load -i "$BACKUP/images/images.tar" > /dev/null
 while IFS=$'\t' read -r REF ID; do
  [[ $(docker image inspect "$ID" --format '{{.Id}}') == "$ID" ]] || fail "original image ID not restored: $ID"
  # Only restore the original references recorded before the outage; no new release tags are invented.
  if [[ $(docker image inspect "$REF" --format '{{.Id}}' 2>/dev/null || true) != "$ID" ]]; then
   case $REF in sha256:*|*@*) fail "immutable original reference was not restored: $REF";; esac
   docker tag "$ID" "$REF" || fail "cannot restore original image reference: $REF"
  fi
  [[ $(docker image inspect "$REF" --format '{{.Id}}') == "$ID" ]] || fail "image tag not restored: $REF"
 done < "$BACKUP/images.tsv"
 echo "[4/4] Restore named volumes"
 local PGIMG VOL
 PGIMG=$(awk -F '\t' '$2=="dts-pg"{print $4; exit}' "$BACKUP/containers.tsv")
 while IFS= read -r VOL; do
  [[ -n $VOL ]] || continue
  docker volume inspect "$VOL" > /dev/null 2>&1 || docker volume create "$VOL" > /dev/null
  docker run --rm --security-opt seccomp=unconfined --entrypoint sh -v "$VOL:/v" -v "$BACKUP/volumes:/b:ro" "$PGIMG" \
   -c 'find /v -mindepth 1 -delete && tar -C /v -xpf "/b/$1.tar"' sh "$VOL" || fail "volume restore failed: $VOL"
 done < "$BACKUP/volumes.txt"
 printf 'rolled back %s; upgraded tree kept at %s\n' "$(date '+%F %T')" "$ASIDE" >> "$BACKUP/ROLLBACKS"
 printf 'ROLLED BACK: start the old version with: cd %s && ./start.sh legacy (upgraded tree kept at %s)\n' "$TARGET" "$ASIDE"
}

case "$MODE" in backup) do_backup ;; plan) do_plan ;; apply) do_apply ;; rollback) do_rollback ;; esac
