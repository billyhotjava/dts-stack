#!/usr/bin/env bash
# Offline tests: real files, tar, sha256 and the package's own runtime-file helpers; Docker and
# Compose are fakes that keep containers, image tags and named volumes in a state directory.
set -euo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Run as root for the root-only operator entry point'; exit 2; }
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
SCRIPT=$HERE/inplace-upgrade.sh
# Runtime-file helpers come from DTS_PKG (an extracted deploy package root) when set, else from the dev tree.
if [[ -n ${DTS_PKG:-} ]]; then
 HELPER=$DTS_PKG/dts-stack/bin/lib/dts-runtime-files.sh
 [[ -f $HELPER ]] || { echo "DTS_PKG has no dts-stack/bin/lib/dts-runtime-files.sh: $DTS_PKG"; exit 2; }
elif [[ -f $HERE/tests/fixtures/dts-runtime-files.sh ]]; then
 HELPER=$HERE/tests/fixtures/dts-runtime-files.sh
else
 ROOT=$(cd -- "$HERE/../../../.." && pwd)
 HELPER=$ROOT/bin/lib/dts-runtime-files.sh
 if [[ ! $ROOT/worklog/v2.2.3/upgrade/v3 -ef $HERE || ! -f $HELPER ]]; then
  echo 'SKIP in-place cases: outside the dev tree; set DTS_PKG to the extracted deploy package root (dts-stack/ and extra/)'
  exit 0
 fi
fi
T0=$(mktemp -d)
trap 'rm -rf -- "$T0"' EXIT
mkdir -p "$T0/bin"
cat > "$T0/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf 'docker %s\n' "$*" >> "$FAKE_CALLS"
S=$FAKE_STATE
case "$1" in
 ps)
  shift; ALL=no; QUIET=no; FILTERS=(); FMT=''
  while (( $# )); do case "$1" in -a) ALL=yes;; -q) QUIET=yes;; --no-trunc) ;; --filter) FILTERS+=("$2"); shift;; --format) FMT=$2; shift;; esac; shift; done
  while IFS='|' read -r ID PROJ SVC IID REF ST VOLS WD; do
   [[ $ALL == yes || $ST == running ]] || continue
   OK=yes
   for F in "${FILTERS[@]}"; do
    case "$F" in
    label=com.docker.compose.project.working_dir=*) [[ $WD == "${F#label=com.docker.compose.project.working_dir=}" ]] || OK=no ;;
    label=com.docker.compose.project=*) [[ $PROJ == "${F#label=com.docker.compose.project=}" ]] || OK=no ;;
    esac
   done
   [[ $OK == yes ]] || continue
   if [[ $FMT == *com.docker.compose.project* ]]; then echo "$PROJ"; else echo "$ID"; fi
  done < "$S/containers" ;;
 inspect)
  LINE=$(grep -E "^$2\|" "$S/containers")
  IFS='|' read -r ID PROJ SVC IID REF ST VOLS WD <<< "$LINE"
  case "${@: -1}" in
  *Mounts*) tr ',' '\n' <<< "$VOLS" ;;
  *.Name*) printf '/%s\t%s\t%s\t%s\t%s\n' "$ID" "$SVC" "$IID" "$REF" "$ST" ;;
  esac ;;
 image)
  LINE=$(awk -F "|" -v ref="$3" '$1==ref || $2==ref {print;exit}' "$S/images")
  [[ -n $LINE ]] || exit 1
  IFS='|' read -r REF IID ARCH <<< "$LINE"
  case "${@: -1}" in *Architecture*) echo "$ARCH" ;; *'{{.Os}}'*) echo linux ;; *Size*) echo 1000 ;; *) echo "$IID" ;; esac ;;
 save)
  OUT=$3; shift 3; : > "$OUT"
  for REF in "$@"; do awk -F "|" -v ref="$REF" '$1==ref || $2==ref {print "image " $0;exit}' "$S/images" >> "$OUT"; done ;;
 tag)
  LINE=$(awk -F "|" -v ref="$2" '$1==ref || $2==ref {print;exit}' "$S/images"); [[ -n $LINE ]] || exit 1
  IFS="|" read -r _ IID ARCH <<< "$LINE"
  awk -F "|" -v ref="$3" '$1!=ref' "$S/images" > "$S/images.tmp"
  printf "%s|%s|%s\n" "$3" "$IID" "$ARCH" >> "$S/images.tmp"; mv "$S/images.tmp" "$S/images" ;;
 load)
  while read -r KIND REST; do
   [[ $KIND == image ]] || continue
   REF=${REST%%|*}
   grep -vE "^$REF\|" "$S/images" > "$S/images.tmp" || true
   printf '%s\n' "$REST" >> "$S/images.tmp"; mv "$S/images.tmp" "$S/images"
  done < "$3" ;;
 run)
  VOL=''; HOSTB=''; MODE=''
  while (( $# )); do
   case "$1" in
   -v) case "$2" in *:/v|*:/v:ro) VOL=${2%%:/v*};; *:/b|*:/b:ro) HOSTB=${2%%:/b*};; esac; shift ;;
   --entrypoint) MODE=$2; shift ;;
   esac; shift
  done
  [[ -d $S/vols/$VOL || $MODE == sh || $MODE == /bin/sh ]] || exit 7
  if [[ $MODE == /bin/sh ]]; then exit "${FAKE_RUNTIME_ROOT_RC:-0}"
  elif [[ $MODE == tar ]]; then tar -C "$S/vols/$VOL" -cpf "$HOSTB/$VOL.tar" .
  else rm -rf "$S/vols/$VOL"; mkdir -p "$S/vols/$VOL"; tar -C "$S/vols/$VOL" -xpf "$HOSTB/$VOL.tar"; fi ;;
 stop) sed -i -E "s/^($2\|[^|]*\|[^|]*\|[^|]*\|[^|]*\|)running/\1exited/" "$S/containers" ;;
 volume)
  case "$2" in inspect) [[ -d $S/vols/$3 ]] && { [[ ${@: -1} != *Mountpoint* ]] || echo "$S/vols/$3"; } ;; create) mkdir -p "$S/vols/$3" ;; esac ;;
 compose) [[ ${2:-} == version ]] ;;
 *) exit 98 ;;
esac
MOCK
cat > "$T0/bin/docker-compose" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf 'compose %s\n' "$*" >> "$FAKE_CALLS"
P=''
while (( $# )); do case "$1" in -p) P=$2; shift 2;; --project-directory|-f) shift 2;; *) break;; esac; done
case "${1:-}" in
 version) echo 'docker-compose version 1.29.2' ;;
 config) printf 'services:\n  dts-pg:\n    image: postgres:17.6\n  dts-platform:\n    image: dts-platform:0.9\n  dts-kafka:\n    image: apache/kafka:4\n' ;;
 stop) sed -i 's/|running|/|exited|/g' "$FAKE_STATE/containers" ;;
 down) [[ ${FAKE_DOWN_FAILS:-0} == 0 ]] || exit 4; grep -vE "^[^|]*\|$P\|" "$FAKE_STATE/containers" > "$FAKE_STATE/c.tmp" || true; mv "$FAKE_STATE/c.tmp" "$FAKE_STATE/containers" ;;
 *) exit 97 ;;
esac
MOCK
chmod +x "$T0/bin/"*
export PATH="$T0/bin:$PATH"
fail() { echo "FAIL $CASE: $*" >&2; exit 1; }
# Fixture: a 06patch-like deployment, its project containers and a v2.2.3-like package.
setup() {
 W=$T0/$CASE; TGT=$W/target; PK=$W/pkg; S=$W/state
 mkdir -p "$TGT" "$PK/dts-stack" "$PK/extra" "$S/vols/fixture_dts-kafka-data" "$S/vols/0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef" "$W/images"
 export FAKE_STATE=$S FAKE_CALLS=$W/calls; : > "$FAKE_CALLS"
 { printf 'LEGACY_STACK=true\nEXISTING_A=alpha\nIMAGE_DTS_PLATFORM=dts-platform:0.9\nSITE_ONLY=keep me\nPG_PWD_BIADMIN=pgsecret\n'
   printf 'DTS_PLATFORM_TO_ADMIN_TOKEN=shortpass1\nDTS_INBOUND_FROM_INGESTION=shortpass1\nDTS_INGESTION_TO_PLATFORM=shortpass1\n'
   for i in $(seq -w 1 120); do printf 'FILL_%s=f%s\n' "$i" "$i"; done; } > "$TGT/.env"
 chmod 600 "$TGT/.env"
 printf 'services:\n  dts-platform:\n    image: ${IMAGE_DTS_PLATFORM}\n' > "$TGT/docker-compose.legacy.yml"
 printf 'IMAGE_DTS_PLATFORM=dts-platform:0.9\n' > "$TGT/imgversion.conf"
 printf '#!/bin/sh\necho old\n' > "$TGT/start.sh"; chmod 755 "$TGT/start.sh"
 mkdir -p "$TGT/config/mdm" "$TGT/services/certs" "$TGT/services/dts-pg/data" "$TGT/services/dts-airflow/dags/dwh" "$TGT/services/dts-dbt/macros"
 echo 'site: mdm' > "$TGT/config/mdm/mdm-gateway.yml"
 echo 'site key' > "$TGT/services/certs/server.key"
 echo 17 > "$TGT/services/dts-pg/data/PG_VERSION"
 echo 'old dag' > "$TGT/services/dts-airflow/dags/dwh/old_dbt_manual.py"
 echo '^.*\.json$' > "$TGT/services/dts-airflow/dags/.airflowignore"
 echo 'site macro' > "$TGT/services/dts-dbt/macros/site_only.sql"
 mkdir -p "$TGT/services/dts-openmetadata/ingestion"
 printf '#!/bin/sh\necho old\n' > "$TGT/services/dts-openmetadata/ingestion/run.sh"; chmod 755 "$TGT/services/dts-openmetadata/ingestion/run.sh"
 echo 'old: cfg' > "$TGT/services/dts-openmetadata/ingestion/dbt.yml"; chmod 644 "$TGT/services/dts-openmetadata/ingestion/dbt.yml"
 echo 'same' > "$TGT/services/dts-openmetadata/ingestion/same.txt"; chmod 644 "$TGT/services/dts-openmetadata/ingestion/same.txt"
 echo 'was data' > "$TGT/services/dts-openmetadata/ingestion/becomes-script.sh"; chmod 644 "$TGT/services/dts-openmetadata/ingestion/becomes-script.sh"
 echo 'topic' > "$S/vols/fixture_dts-kafka-data/topic.txt"
 printf 'pg|fixture|dts-pg|sha256:pg|postgres:17.6|running||%s\n' "$TGT" > "$S/containers"
 printf 'plat|fixture|dts-platform|sha256:old|dts-platform:0.9|running||%s\n' "$TGT" >> "$S/containers"
 printf 'kafka|fixture|dts-kafka|sha256:k|apache/kafka:4|running|fixture_dts-kafka-data,0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef|%s\n' "$TGT" >> "$S/containers"
 printf 'postgres:17.6|sha256:pg|arm64\ndts-platform:0.9|sha256:old|arm64\napache/kafka:4|sha256:k|arm64\n' > "$S/images"
 local P=$PK/dts-stack
 mkdir -p "$P/bin/lib" "$P/config/mdm" "$P/services/certs" "$P/services/dts-dbt/macros" "$P/services/dts-airflow/dags" "$P/logs"
 cp "$HELPER" "$P/bin/lib/"
 { printf 'ensure_distinct_service_tokens(){\n  local -a token_names=(\n    DTS_PLATFORM_TO_ADMIN_TOKEN\n    DTS_INBOUND_FROM_INGESTION\n    DTS_INBOUND_FROM_ADMIN\n  )\n}\n'
   echo 'generate_env_base(){'
   echo '  : "${NEW_FERNET:=$(generate_fernet)}"'
   echo '  : "${NEW_AES:=$(generate_aes_key)}"'
   echo '  : "${NEW_LITERAL:=v1}"'
   echo '  : "${NEW_COPY:=${EXISTING_A}}"'
   echo '  : "${NEW_PG:=${PG_PWD_BIADMIN}}"'
   echo '  : "${DTS_DBT_RUNTIME_PROFILE_EXPECTED_UID:=$(id -u)}"'
   echo '  : "${DTS_INBOUND_FROM_ADMIN:=$(generate_fernet)}"'
   echo '  : "${DTS_PLATFORM_TO_ADMIN_TOKEN:=$(generate_fernet)}"'
   echo '  : "${DTS_INBOUND_FROM_INGESTION:=$(generate_fernet)}"'
   echo '  : "${DTS_SERVICE_TOKEN_VERSION:=1}"'
   echo '  ensure_distinct_service_tokens'
   echo '  DTS_INGESTION_TO_PLATFORM="${DTS_INBOUND_FROM_INGESTION}"'
   echo '  DTS_ADMIN_TO_PLATFORM="${DTS_INBOUND_FROM_ADMIN}"'
   [[ ${EXTRA_RULE:-} == '' ]] || echo "$EXTRA_RULE"
   echo '  cat > "${env_tmp}" <<EOF'
   echo 'COMPOSE_PROJECT_NAME=${COMPOSE_PROJECT_NAME:-dts-stack}'
   for K in LEGACY_STACK EXISTING_A SITE_ONLY PG_PWD_BIADMIN NEW_FERNET NEW_AES NEW_LITERAL NEW_COPY NEW_PG DTS_DBT_RUNTIME_PROFILE_EXPECTED_UID DTS_INBOUND_FROM_ADMIN DTS_ADMIN_TO_PLATFORM DTS_PLATFORM_TO_ADMIN_TOKEN DTS_INBOUND_FROM_INGESTION DTS_INGESTION_TO_PLATFORM DTS_SERVICE_TOKEN_VERSION ${EXTRA_KEY:-}; do echo "$K=\${$K}"; done
   for i in $(seq -w 1 120); do echo "FILL_$i=\${FILL_$i}"; done
   echo 'EOF'; echo '}'; } > "$P/init.sh"
 printf 'services:\n  dts-platform:\n    image: ${IMAGE_DTS_PLATFORM}\n  dts-dbt:\n    image: ${IMAGE_DBT}\n' > "$P/docker-compose.legacy.yml"
 printf 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0\nIMAGE_DBT=dts-dbt:1.10.0\n' > "$P/imgversion.conf"
 printf '#!/bin/sh\necho new\n' > "$P/start.sh"; chmod 755 "$P/start.sh"
 echo 'package: mdm' > "$P/config/mdm/mdm-gateway.yml"
 echo 'new: mdm' > "$P/config/mdm/new.yml"
 printf '#!/bin/sh\n' > "$P/services/certs/gen-cert.sh"
 echo 'product macro' > "$P/services/dts-dbt/macros/product.sql"
 mkdir -p "$P/services/dts-airflow/extra/metadata/schema/data" "$P/services/dts-analytics/data" "$P/services/dts-openmetadata/ingestion" "$P/tools/newdir"
 # A package built as root with umask 077 ships 0600/0700 modes.
 printf '#!/bin/sh\necho new\n' > "$P/services/dts-openmetadata/ingestion/run.sh"; chmod 700 "$P/services/dts-openmetadata/ingestion/run.sh"
 echo 'new: cfg' > "$P/services/dts-openmetadata/ingestion/dbt.yml"; chmod 600 "$P/services/dts-openmetadata/ingestion/dbt.yml"
 echo 'same' > "$P/services/dts-openmetadata/ingestion/same.txt"; chmod 600 "$P/services/dts-openmetadata/ingestion/same.txt"
 printf '#!/bin/sh\n' > "$P/services/dts-openmetadata/ingestion/becomes-script.sh"; chmod 700 "$P/services/dts-openmetadata/ingestion/becomes-script.sh"
 echo 'tool' > "$P/tools/newdir/readme.txt"; chmod 600 "$P/tools/newdir/readme.txt"
 printf '#!/bin/sh\n' > "$P/tools/newdir/run.sh"; chmod 700 "$P/tools/newdir/run.sh"; chmod 700 "$P/tools/newdir"
 echo 'schema module' > "$P/services/dts-airflow/extra/metadata/schema/data/table.py"
 echo 'placeholder' > "$P/services/dts-analytics/data/.keep"
 (cd "$PK" && find dts-stack -type f -print0 | sort -z | xargs -0 sha256sum > extra/files-checksums.txt)
 printf 'image dts-platform:1.0.0|sha256:new|arm64\n' > "$W/images/platform.tar"
 [[ ${SKIP_DBT_IMAGE:-0} == 1 ]] || printf 'image dts-dbt:1.10.0|sha256:dbt|arm64\n' > "$W/images/dbt.tar"
 (cd "$W/images" && sha256sum *.tar > SHA256SUMS)
}
run() { set +e; "$@" > "$W/out" 2>&1; RC=$?; set -e; }
expect_rc() { [[ $RC == "$1" ]] || { cat "$W/out" >&2; fail "exit $RC, expected $1"; }; }
backup() { run bash "$SCRIPT" backup --target "$TGT" --backup "$W/backup" --yes; }
plan() { run bash "$SCRIPT" plan --target "$TGT" --backup "$W/backup" --package "$PK" --plan "$W/plan"; }
apply() { run bash "$SCRIPT" apply --plan "$W/plan" --images "$W/images" --yes; }
N=0
for CASE in help backup_needs_yes backup backup_no_space backup_output_exists backup_tag_drift rollback_tag_drift backup_container_id_ref backup_ambiguous backup_anonymous_data plan plan_unknown_rule plan_running apply apply_drift apply_catalog_drift apply_missing_image rollback rollback_corrupt; do
 unset EXTRA_RULE EXTRA_KEY SKIP_DBT_IMAGE FAKE_DOWN_FAILS
 case "$CASE" in plan_unknown_rule) export EXTRA_RULE='  : "${NEW_WEIRD:=$(curl -s x)}"' EXTRA_KEY=NEW_WEIRD ;; apply_missing_image) export SKIP_DBT_IMAGE=1 ;; esac
 setup
 if [[ $CASE == backup_tag_drift || $CASE == rollback_tag_drift || $CASE == backup_container_id_ref ]]; then
  # A build/load moved the tag, but the existing container still uses the old image.
  sed -i 's/^dts-platform:0.9|.*/dts-platform:0.9|sha256:loaded-new|arm64/' "$S/images"
  printf 'sha256:old|sha256:old|arm64\n' >> "$S/images"
 fi
 [[ $CASE != backup_ambiguous ]] || printf 'plat-old|fixture|dts-platform|sha256:another|dts-platform:0.9|exited||%s\n' "$TGT" >> "$S/containers"
 [[ $CASE != backup_container_id_ref ]] || sed -i 's/|dts-platform:0.9|/|sha256:old|/' "$S/containers"
 case "$CASE" in
 help) run bash "$SCRIPT" --help; expect_rc 0; grep -q 'rollback --backup' "$W/out" ;;
 backup_needs_yes)
  run bash "$SCRIPT" backup --target "$TGT" --backup "$W/backup"; expect_rc 2
  [[ ! -e $W/backup ]] || fail 'backup dir created'
  grep -q running "$S/containers" || fail 'containers stopped without --yes' ;;
 backup)
  backup; expect_rc 0
  [[ -f $W/backup/COMPLETE ]] || fail 'no COMPLETE'
  [[ ! -s $S/containers ]] || fail 'project still has containers after down'
  diff -r "$TGT" "$W/backup/dts-stack" > /dev/null || fail 'backup copy differs'
  grep -qx 'image dts-platform:0.9|sha256:old|arm64' "$W/backup/images/images.tar" || fail 'old platform image not saved'
  [[ $(cat "$W/backup/volumes.txt") == fixture_dts-kafka-data ]] || fail 'named volumes wrong (anonymous must be skipped)'
  tar -tf "$W/backup/volumes/fixture_dts-kafka-data.tar" | grep -q topic.txt || fail 'volume content missing'
  (cd "$W/backup" && sha256sum --quiet -c SHA256SUMS) || fail 'SHA256SUMS' ;;
 backup_anonymous_data)
  echo must-keep > "$S/vols/0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef/important"
  backup; expect_rc 2
  ! grep -q '^compose .*down' "$FAKE_CALLS" || fail 'removed containers with nonempty anonymous data'
  [[ -s $S/containers ]] || fail 'original container definitions lost' ;;
 backup_tag_drift|rollback_tag_drift|backup_container_id_ref)
  backup; expect_rc 0
  grep -qx $'dts-platform:0.9\tsha256:old' "$W/backup/images.tsv" || fail 'backup followed the moved tag instead of the container image'
  grep -q '|sha256:old|arm64' "$W/backup/images/images.tar" || fail 'actual old image absent from archive'
  if [[ $CASE == rollback_tag_drift ]]; then
   run bash "$SCRIPT" rollback --backup "$W/backup" --yes; expect_rc 0
   grep -qx 'dts-platform:0.9|sha256:old|arm64' "$S/images" || fail 'rollback did not restore the original tag to the container image'
  fi ;;
 backup_ambiguous)
  backup; expect_rc 2
  ! grep -q '^compose .*down' "$FAKE_CALLS" || fail 'ambiguous original images stopped the project' ;;
 backup_no_space)
  # A (sparse) 10 TiB file in the deployment: the copy would not fit. Stops before stopping anything.
  truncate -s 10T "$TGT/huge.bin"; backup; expect_rc 2
  grep -q '^STOP: not enough free disk space for the backup under ' "$W/out" || fail 'no space STOP'
  ! grep -q '^compose .*down' "$FAKE_CALLS" || fail 'project stopped despite the STOP'
  [[ ! -e $W/backup ]] || fail 'backup directory left behind' ;;
 backup_output_exists)
  mkdir "$W/backup"; backup; expect_rc 2
  grep -q running "$S/containers" || fail 'stopped despite refusal' ;;
 plan|plan_unknown_rule|plan_running|apply|apply_drift|apply_catalog_drift|apply_missing_image|rollback|rollback_corrupt)
  backup; expect_rc 0
  [[ $CASE != plan_running ]] || { echo "pg|fixture|dts-pg|sha256:pg|postgres:17.6|running||$TGT" >> "$S/containers"; plan; expect_rc 2; continue_case=1; }
  if [[ $CASE == plan_running ]]; then N=$((N+1)); printf 'PASS %s\n' "$CASE"; continue; fi
  plan
  if [[ $CASE == plan_unknown_rule ]]; then
   expect_rc 2; grep -q 'NEW_WEIRD' "$W/out" || fail 'unknown key not named'
   [[ $(cat "$W/plan/STATE" 2>/dev/null) != PLAN_READY ]] || fail 'plan marked ready'
   N=$((N+1)); printf 'PASS %s\n' "$CASE"; continue
  fi
  expect_rc 0
  A=$W/plan/private/after.env
  [[ $(cat "$W/plan/STATE") == PLAN_READY ]] || fail 'not PLAN_READY'
  diff -r "$TGT" "$W/backup/dts-stack" > /dev/null || fail 'plan modified the target'
  while IFS= read -r L; do [[ $L == IMAGE_DTS_PLATFORM=* || $L == *=shortpass1 ]] || grep -qxF -- "$L" "$A" || fail "site line lost: $L"; done < "$TGT/.env"
  # The 06patch password-derived credentials are rotated (version 2) and the outbound one re-paired.
  for K in DTS_PLATFORM_TO_ADMIN_TOKEN DTS_INBOUND_FROM_INGESTION DTS_INBOUND_FROM_ADMIN; do
   grep -qE "^$K=[A-Za-z0-9_-]{43}=$" "$A" || fail "$K not rotated to a 32-byte credential"
  done
  [[ $(grep -c '^DTS_PLATFORM_TO_ADMIN_TOKEN=' "$A") == 1 ]] || fail 'rotated key duplicated'
  [[ $(grep '^DTS_INGESTION_TO_PLATFORM=' "$A" | cut -d= -f2-) == "$(grep '^DTS_INBOUND_FROM_INGESTION=' "$A" | cut -d= -f2-)" ]] || fail 'existing outbound token not re-paired'
  [[ $(grep -E '^(DTS_PLATFORM_TO_ADMIN_TOKEN|DTS_INBOUND_FROM_INGESTION|DTS_INBOUND_FROM_ADMIN)=' "$A" | cut -d= -f2- | sort -u | wc -l) == 3 ]] || fail 'service credentials not distinct'
  grep -qx 'DTS_SERVICE_TOKEN_VERSION=2' "$A" || fail 'credential version not 2'
  grep -qx $'DTS_PLATFORM_TO_ADMIN_TOKEN\tUPDATE\trotated' "$W/plan/env-plan.tsv" || fail 'rotation not reported'
  grep -qx $'DTS_INGESTION_TO_PLATFORM\tUPDATE\tpair:DTS_INBOUND_FROM_INGESTION' "$W/plan/env-plan.tsv" || fail 're-pair not reported'
  grep -qx 'IMAGE_DTS_PLATFORM=dts-platform:1.0.0' "$A" || fail 'image not updated'
  grep -qx 'IMAGE_DBT=dts-dbt:1.10.0' "$A" || fail 'image not added'
  grep -qx 'COMPOSE_PROJECT_NAME=fixture' "$A" || fail 'project name'
  grep -qE '^NEW_FERNET=[A-Za-z0-9_-]{43}=$' "$A" || fail 'fernet shape'
  [[ $(grep '^NEW_AES=' "$A" | cut -d= -f2- | base64 -d | wc -c) == 32 ]] || fail 'aes key length'
  grep -qx 'NEW_LITERAL=v1' "$A" && grep -qx 'NEW_COPY=alpha' "$A" && grep -qx 'NEW_PG=pgsecret' "$A" && grep -qx "DTS_DBT_RUNTIME_PROFILE_EXPECTED_UID=$(id -u)" "$A" || fail 'defaults/copies'
  [[ $(grep '^DTS_ADMIN_TO_PLATFORM=' "$A" | cut -d= -f2-) == "$(grep '^DTS_INBOUND_FROM_ADMIN=' "$A" | cut -d= -f2-)" ]] || fail 'token pair differs'
  ! grep -qF -- "$(grep '^NEW_FERNET=' "$A" | cut -d= -f2-)" "$W/plan/env-plan.tsv" || fail 'secret value leaked into env-plan.tsv'
  [[ $(stat -c %a "$A") == 600 ]] || fail 'after.env mode'
  grep -qx $'REPLACE\tstart.sh' "$W/plan/files.tsv" || fail 'start.sh not REPLACE'
  grep -qx $'KEEP_SITE\tconfig/mdm/mdm-gateway.yml' "$W/plan/files.tsv" || fail 'mdm not kept'
  grep -qx $'ADD\tconfig/mdm/new.yml' "$W/plan/files.tsv" || fail 'new config not added'
  grep -qx $'ADD\tservices/certs/gen-cert.sh' "$W/plan/files.tsv" || fail 'cert script not added'
  grep -qx $'SAME\tservices/dts-openmetadata/ingestion/same.txt' "$W/plan/files.tsv" || fail 'mode-only difference must be SAME'
  [[ -f $W/plan/site-diff/config/mdm/mdm-gateway.yml.new ]] || fail 'no site-diff copy'
  grep -qx $'ARCHIVE\tservices/dts-airflow/dags/dwh/old_dbt_manual.py' "$W/plan/archive.tsv" || fail 'old DAG not archived'
  ! grep -q 'airflowignore' "$W/plan/archive.tsv" || fail '.airflowignore must stay'
  grep -qx $'ADD\tservices/dts-airflow/extra/metadata/schema/data/table.py' "$W/plan/files.tsv" || fail 'nested data/ product file skipped'
  grep -qx $'SKIP_SITE_DATA\tservices/dts-analytics/data/.keep' "$W/plan/files.tsv" || fail 'service data/ not treated as site data'
  case "$CASE" in
  plan) ;;
  apply_drift)
   echo 'DRIFT=1' >> "$TGT/.env"; apply; expect_rc 2
   grep -q 'echo old' "$TGT/start.sh" || fail 'files changed despite drift' ;;
  apply_catalog_drift)
   printf 'IMAGE_DTS_PLATFORM\tdts-platform:1.0.0\tsha256:wrong\t-\tplatform.tar\n' > "$W/catalog.tsv"
   run bash "$SCRIPT" apply --plan "$W/plan" --images "$W/images" --image-catalog "$W/catalog.tsv" --yes
   expect_rc 2
   grep -q 'loaded image ID/architecture differs' "$W/out" || fail 'catalog ID mismatch was not detected'
   grep -q 'echo old' "$TGT/start.sh" && [[ -f $TGT/services/dts-airflow/dags/dwh/old_dbt_manual.py ]] || fail 'product files changed before catalog validation' ;;
  apply_missing_image)
   apply; expect_rc 1; grep -q 'dts-dbt:1.10.0' "$W/out" || fail 'missing image not named'
   grep -q 'echo old' "$TGT/start.sh" && [[ -f $TGT/services/dts-airflow/dags/dwh/old_dbt_manual.py ]] || fail 'target changed before images were verified' ;;
  apply|rollback|rollback_corrupt)
   apply; expect_rc 0
   [[ $(cat "$W/plan/STATE") == APPLIED ]] || fail 'not APPLIED'
   grep -q 'echo new' "$TGT/start.sh" && [[ $(stat -c %a "$TGT/start.sh") == 755 ]] || fail 'start.sh not installed'
   grep -qx 'site: mdm' "$TGT/config/mdm/mdm-gateway.yml" || fail 'site MDM overwritten'
   grep -qx 'new: mdm' "$TGT/config/mdm/new.yml" && grep -qx 'site key' "$TGT/services/certs/server.key" || fail 'config/certs handling'
   [[ ! -e $TGT/services/dts-airflow/dags/dwh/old_dbt_manual.py && -f $W/plan/archived-dags/services/dts-airflow/dags/dwh/old_dbt_manual.py ]] || fail 'DAG not archived'
   [[ -f $TGT/services/dts-dbt/macros/site_only.sql && -f $TGT/services/dts-dbt/macros/product.sql ]] || fail 'macros'
   [[ -f $TGT/services/dts-airflow/extra/metadata/schema/data/table.py && -f $TGT/services/dts-airflow/dags/.airflowignore ]] || fail 'nested product data or .airflowignore'
   [[ ! -e $TGT/services/dts-analytics/data ]] || fail 'service data directory created from the package'
   # Replaced files keep the site mode (plus x where readable when the package marks them executable);
   # new files and directories are public like a normal release, whatever the builder's umask was.
   I=$TGT/services/dts-openmetadata/ingestion
   [[ $(stat -c %a "$I/run.sh") == 755 ]] && grep -q 'echo new' "$I/run.sh" || fail 'replaced script lost its site mode'
   [[ $(stat -c %a "$I/dbt.yml") == 644 ]] && grep -qx 'new: cfg' "$I/dbt.yml" || fail 'replaced config lost its site mode'
   [[ $(stat -c %a "$I/same.txt") == 644 ]] || fail 'unchanged file mode touched'
   [[ $(stat -c %a "$I/becomes-script.sh") == 755 ]] || fail 'new executable bit not added where readable'
   [[ $(stat -c %a "$TGT/tools/newdir") == 755 && $(stat -c %a "$TGT/tools/newdir/readme.txt") == 644 && $(stat -c %a "$TGT/tools/newdir/run.sh") == 755 ]] || fail 'new files/dirs not public'
   cmp -s "$TGT/.env" "$W/plan/private/after.env" && [[ $(stat -c %a "$TGT/.env") == 600 ]] || fail '.env not installed'
   grep -qx 'dts-platform:1.0.0|sha256:new|arm64' "$S/images" || fail 'new image not loaded'
   [[ $(stat -c %a "$TGT/services/dts-dbt") == 711 ]] || fail 'runtime permissions not prepared'
   grep -q -- '--entrypoint /bin/sh dts-platform:1.0.0 /opt/dts/bin/prepare-dbt-runtime-profile-root.sh' "$FAKE_CALLS" || fail 'dbt runtime root preflight not run with the new platform image'
   grep -q -- "-e DTS_DBT_RUNTIME_PROFILE_EXPECTED_UID=$(id -u) " "$FAKE_CALLS" || fail 'preflight without the merged expected UID'
   if [[ $CASE != apply ]]; then
    printf 'plat2|fixture|dts-platform|sha256:new|dts-platform:1.0.0|running||%s\n' "$TGT" >> "$S/containers"
    echo 'changed by new version' > "$S/vols/fixture_dts-kafka-data/topic.txt"
    sed -i 's/^dts-platform:0.9|.*/dts-platform:0.9|sha256:dangling|arm64/' "$S/images"
    [[ $CASE != rollback_corrupt ]] || echo corrupt >> "$W/backup/images/images.tar"
    run bash "$SCRIPT" rollback --backup "$W/backup" --yes
    if [[ $CASE == rollback_corrupt ]]; then
     expect_rc 2; grep -q 'echo new' "$TGT/start.sh" || fail 'target touched with a corrupt backup'
    else
     expect_rc 0
     diff -r "$TGT" "$W/backup/dts-stack" > /dev/null || fail 'restored target differs from backup'
     ls -d "$TGT".rollback-* > /dev/null || fail 'upgraded tree not kept aside'
     grep -qx 'dts-platform:0.9|sha256:old|arm64' "$S/images" || fail 'old image tag not restored'
     grep -qx topic "$S/vols/fixture_dts-kafka-data/topic.txt" || fail 'volume not restored'
     ! grep -q '|running|' "$S/containers" || fail 'containers left running'
    fi
   fi ;;
  esac ;;
 esac
 N=$((N+1)); printf 'PASS %s\n' "$CASE"
done
printf 'PASS %s in-place cases; fake Docker/Compose, real files, tar, sha256 and package helpers.\n' "$N"
