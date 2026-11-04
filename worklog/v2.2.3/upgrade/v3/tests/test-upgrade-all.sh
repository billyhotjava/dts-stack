#!/usr/bin/env bash
# Offline controller contracts: real archives/checksums, fake Docker/Compose and migration steps.
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
[[ -f $HERE/upgrade-all.sh ]] || { echo 'FAIL: upgrade-all.sh entry point is missing'; exit 1; }
TMP=$(mktemp -d); trap 'rm -rf -- "$TMP"' EXIT
REV=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
export REV
fail() { echo "FAIL upgrade-all/$CASE: $*" >&2; tail -n 25 "$W/out" >&2; exit 1; }
archive() {
 local tag=$1 file=$2 revision=${3:-$REV} arch=${4:-arm64} id
 mkdir -p "$W/archive"
 printf '{"architecture":"%s","os":"linux","config":{"Labels":{"org.opencontainers.image.revision":"%s"}},"rootfs":{"type":"layers","diff_ids":[]}}' "$arch" "$revision" > "$W/archive/config"
 id=$(sha256sum "$W/archive/config" | cut -d' ' -f1)
 mv "$W/archive/config" "$W/archive/$id.json"
 printf '[{"Config":"%s.json","RepoTags":["%s"],"Layers":[]}]' "$id" "$tag" > "$W/archive/manifest.json"
 tar -cf "$B/images/$file" -C "$W/archive" manifest.json "$id.json"
 rm -f "$W/archive/manifest.json" "$W/archive/$id.json"
}
setup() {
 W=$TMP/$CASE; B=$W/bundle; TARGET=$W/target; TOOLS=$B/dts-upgrade-v3
 mkdir -p "$B/images" "$B/pkg/dts-stack" "$B/pkg/extra" "$TARGET/services/dts-pg/data" "$TOOLS/lib" "$TOOLS/steps" "$W/bin" "$W/state"
 cp "$HERE/upgrade-all.sh" "$TOOLS/"
 cp "$HERE/lib/release-images.sh" "$TOOLS/lib/"
 cp "$HERE/lib/legacy-domain-retirement.sh" "$TOOLS/lib/"
 : > "$W/source-domain-ids"
 printf 'explicit empty 06patch domain export fixture\n' > "$W/source-domain-evidence"
 cat > "$W/source-domain-ids.meta" <<META
source_version=06patch
source_evidence=$W/source-domain-evidence
source_evidence_sha256=$(sha256sum "$W/source-domain-evidence" | cut -d' ' -f1)
ids_sha256=$(sha256sum "$W/source-domain-ids" | cut -d' ' -f1)
META
 echo "$REV" > "$TOOLS/SOURCE_COMMIT"
 printf 'IMAGE_POSTGRES=postgres:17.6\nIMAGE_DTS_PLATFORM=dts-platform:1.0.0\nIMAGE_DTS_INGESTION=dts-ingestion:1.0.0\nIMAGE_DTS_PLATFORM_WEBAPP=dts-platform-webapp:1.0.0\n' > "$B/pkg/dts-stack/imgversion.conf"
 printf 'services:\n  dts-pg:\n    image: ${IMAGE_POSTGRES}\n  dts-platform:\n    image: ${IMAGE_DTS_PLATFORM}\n    depends_on:\n      dts-ingestion:\n        condition: service_healthy\n  dts-ingestion:\n    image: ${IMAGE_DTS_INGESTION}\n    depends_on:\n      dts-pg:\n        condition: service_healthy\n  dts-platform-webapp:\n    image: ${IMAGE_DTS_PLATFORM_WEBAPP}\n    depends_on:\n      dts-platform:\n        condition: service_healthy\n' > "$B/pkg/dts-stack/docker-compose.legacy.yml"
 cp "$B/pkg/dts-stack/"{imgversion.conf,docker-compose.legacy.yml} "$TARGET/"
 printf 'COMPOSE_PROJECT_NAME=fixture\nSITE_SECRET=must-not-print\n' > "$TARGET/.env"
 printf '{\n  "sourceCommit": "%s",\n  "architecture": "arm64"\n}\n' "$REV" > "$B/pkg/extra/release-manifest.json"
 (cd "$B/pkg"; sha256sum dts-stack/* extra/release-manifest.json > extra/files-checksums.txt)
 archive dts-platform:1.0.0 platform.tar
 archive dts-ingestion:1.0.0 ingestion.tar
 archive dts-platform-webapp:1.0.0 webapp.tar
 (cd "$B/images"; sha256sum *.tar > SHA256SUMS)
 printf 'postgres:17.6\tsha256:%064d\tarm64\t\n' 1 > "$W/state/images"
 export FAKE_STATE=$W/state FAKE_CALLS=$W/calls FAKE_TARGET=$TARGET FAKE_TOOLS=$TOOLS FAKE_BUNDLE=$B
 : > "$FAKE_CALLS"
 cat > "$W/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf 'docker %s\n' "$*" >> "$FAKE_CALLS"
case $1 in
 ps) if [[ $* == *--format* ]]; then echo fixture; else printf 'cid-pg\ncid-platform\n'; fi ;;
 inspect)
  case ${*: -1} in
  *Mounts*)
   if [[ ${FAKE_OUTSIDE:-} == bind ]]; then printf 'bind\t/outside/customer-data\t/customer-data\ttrue\t\n'
   elif [[ ${FAKE_OUTSIDE:-} == volume ]]; then printf 'volume\t/var/lib/docker/volumes/customer-data/_data\t/data\ttrue\tcustomer-data\n'
   elif [[ ${FAKE_OUTSIDE:-} == timezone ]]; then printf 'bind\t/usr/share/zoneinfo/Asia/Shanghai\t/etc/localtime\tfalse\t\n'
   elif [[ ${FAKE_OUTSIDE:-} == empty_anonymous ]]; then printf 'volume\t%s\t/etc/kafka/secrets\ttrue\t%064d\n' "$FAKE_STATE/empty-volume" 2; fi ;;
  *project.working_dir*) echo "$FAKE_TARGET" ;;
  *com.docker.compose.project*) echo "${FAKE_PROJECT:-fixture}" ;;
  *com.docker.compose.service*) [[ $2 != cid-pg ]] && echo dts-platform || echo dts-pg ;;
  *Config.Image*) [[ $2 != cid-pg ]] && echo dts-platform:1.0.0 || echo postgres:17.6 ;;
  *State.Status*) echo 'running healthy' ;;
  *State.Running*) echo true ;;
  *'{{.Image}}'*) printf 'sha256:%064d\n' 1 ;;
  *'{{.Id}}'*) echo "$2" ;;
  *) echo running ;;
  esac ;;
 image)
  row=$(awk -F '\t' -v ref="$3" '$1==ref || $2==ref {print;exit}' "$FAKE_STATE/images")
  [[ -n $row ]] || exit 1
  IFS=$'\t' read -r ref id arch revision <<< "$row"
  case ${*: -1} in *Architecture*) echo "$arch";; *'{{.Os}}'*) echo linux;; *revision*) echo "$revision";; *Size*) echo 1000;; *) echo "$id";; esac ;;
 load)
  manifest=$(tar -xOf "$3" manifest.json)
  config=$(grep -oE '"Config"[[:space:]]*:[[:space:]]*"[^"]+"' <<< "$manifest" | cut -d'"' -f4)
  tag=$(grep -oE '"RepoTags"[[:space:]]*:[[:space:]]*\[[^]]*\]' <<< "$manifest" | cut -d'"' -f4)
  id=sha256:${config%.json}
  [[ ${FAKE_LOAD_DRIFT:-0} != 1 ]] || id=sha256:bad
  awk -F '\t' -v ref="$tag" '$1!=ref' "$FAKE_STATE/images" > "$FAKE_STATE/i.tmp"
  printf '%s\t%s\tarm64\t%s\n' "$tag" "$id" "$REV" >> "$FAKE_STATE/i.tmp"
  mv "$FAKE_STATE/i.tmp" "$FAKE_STATE/images" ;;
 *) echo "unexpected Docker operation: $*" >&2; exit 99 ;;
esac
MOCK
 cat > "$W/bin/docker-compose" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
printf 'compose %s\n' "$*" >> "$FAKE_CALLS"
while (($#)); do case $1 in -p|--project-directory|-f|--env-file) shift 2;; *) break;; esac; done
case ${1:-} in
 version) echo 1.29.2 ;;
 config) if [[ ${2:-} == --services ]]; then printf 'dts-pg\ndts-ingestion\ndts-platform\ndts-platform-webapp\n'; else
   awk -F= 'FNR==NR{v[$1]=substr($0,length($1)+2);next} {line=$0;for(k in v)gsub("\\$\\{" k "\\}",v[k],line);if(ENVIRON["FAKE_COMPOSE_SWAP"]=="1" && line=="    image: dts-platform:1.0.0")line="    image: dts-ingestion:1.0.0";print line}' "$FAKE_TARGET/imgversion.conf" "$FAKE_TARGET/docker-compose.legacy.yml"
  fi ;;
 ps) echo "cid-${*: -1}" ;;
 up|start) ;;
 *) echo "unexpected Compose operation: $*" >&2; exit 99 ;;
esac
MOCK
 cat > "$TOOLS/inplace-upgrade.sh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
mode=$1; shift; echo "phase $mode" >> "$FAKE_CALLS"
while (($#)); do case $1 in --yes) shift;; --*) key=${1#--}; key=${key//-/_}; printf -v "$key" '%s' "$2"; shift 2;; esac; done
[[ ${FAKE_FAIL:-} != "$mode" ]] || exit 9
case $mode in
 backup)
  mkdir -p "$backup"; cp -a "$target" "$backup/dts-stack"
  printf 'target=%s\nproject=fixture\n' "$target" > "$backup/meta"
  printf '/cid-platform\tdts-platform\told\tdts-platform:1.0.0\trunning\n' > "$backup/containers.tsv"
  echo complete > "$backup/COMPLETE"; (cd "$backup"; sha256sum meta containers.tsv > SHA256SUMS) ;;
 plan)
  mkdir -p "$plan/private"; printf 'target=%s\nproject=fixture\nbackup=%s\npackage=%s\n' "$target" "$backup" "$package" > "$plan/plan.meta"
  echo expected-release-diff > "$plan/compose.diff"; echo PLAN_READY > "$plan/STATE" ;;
 apply)
  for file in "$images/"*.tar; do [[ ! -f $file ]] || docker load -i "$file"; done
  cp "$FAKE_BUNDLE/pkg/dts-stack/"{imgversion.conf,docker-compose.legacy.yml} "$FAKE_TARGET/"
  [[ ${FAKE_PARTIAL_INSTALL:-0} != 1 ]] || exit 8
  echo APPLIED > "$plan/STATE" ;;
 rollback) touch "$FAKE_STATE/rolled-back" ;;
esac
MOCK
 for name in 01-check 02-stop 03-backup 04-prepare 05-compare 06-resume 07-start 08-verify 09-dependents 10-airflow; do
  cat > "$TOOLS/steps/$name.sh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
step=$(basename "$0" .sh); echo "step $step $*" >> "$FAKE_CALLS"
run=''; output=''
while (($#)); do case $1 in --run) run=$2; shift 2;; --output) output=$2; shift 2;; --yes|--drop-old-models|--hold-airflow) shift;; *) shift 2;; esac; done
if [[ $step == 01-check ]]; then run=$output/fix-platform-ingestion-steps-fixture; mkdir -p "$run/steps"; echo fixture > "$run/run.env"; fi
if [[ ${FAKE_FAIL:-} == "$step" && ! -f $FAKE_STATE/failed-once ]]; then touch "$FAKE_STATE/failed-once"; exit 9; fi
if [[ $step == 03-backup ]]; then echo backup > "$run/pg-cluster.before.sql.gz"; (cd "$run"; sha256sum pg-cluster.before.sql.gz > backup.sha256); fi
[[ $step != 09-dependents || ${FAKE_EXCEPTIONS:-0} != 1 ]] || printf '2\tMISSING\n' > "$run/screen-classification-failures.tsv"
echo script > "$run/steps/$step.done"
[[ $step != 10-airflow ]] || echo complete > "$run/COMPLETE"
MOCK
 done
 for tool in python python3 jq; do
  cat > "$W/bin/$tool" <<'MOCK'
#!/usr/bin/env bash
printf 'forbidden-host-tool %s\n' "$0" >> "$FAKE_CALLS"
exit 127
MOCK
 done
 chmod +x "$W/bin/"* "$TOOLS/steps/"*.sh
 (cd "$TOOLS"; find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS)
 PATH=$W/bin:$ORIGINAL_PATH; export PATH
}
ORIGINAL_PATH=$PATH
run() {
 local args=("$@")
 if [[ $CASE != legacy_domains_missing_evidence && ( ${1:-} == check || ${1:-} == apply ) ]]; then
  args+=(--legacy-domain-ids "$W/source-domain-ids")
 fi
 set +e; bash "$TOOLS/upgrade-all.sh" "${args[@]}" > "$W/out" 2>&1; RC=$?; set -e
}
expect() { [[ $RC == "$1" ]] || fail "exit=$RC expected=$1"; }
find_run() { RUN=$(find "$B/evidence" -maxdepth 1 -type d -name 'upgrade-all-*' | sort | tail -1); [[ -n $RUN ]] || fail 'no run directory'; }
N=0
for CASE in help default_bundle no_args_help default_apply latest_status_empty latest_resume_empty latest_resume latest_status latest_rollback latest_invalid latest_target_mismatch latest_bundle_mismatch latest_custom_output rolled_back_resume needs_yes host_only host_timezone host_empty_anonymous check bad_checksum wrong_revision wrong_arch unknown_tag missing_dts checksum_omits package_tampered config_digest external_bind external_volume project_mismatch apply tool_tamper compose_swap backup_failure compose_review load_drift resume resume_drift partial_install status rollback rollback_needs_yes drop_models exceptions legacy_domains_missing_evidence legacy_domains_source_drift legacy_domains_copy_drift; do
 unset FAKE_OUTSIDE FAKE_PROJECT FAKE_FAIL FAKE_LOAD_DRIFT FAKE_PARTIAL_INSTALL FAKE_EXCEPTIONS FAKE_COMPOSE_SWAP
 setup
 case $CASE in
 legacy_domains_source_drift|legacy_domains_copy_drift)
  export FAKE_FAIL=07-start
  run apply --target "$TARGET" --bundle "$B" --accept-compose --yes
  [[ $RC != 0 ]] || fail 'failure injection ineffective'; find_run
  [[ -f $RUN/private/legacy-domain-ids && -f $RUN/private/legacy-domain-ids.meta ]] || fail 'source facts were not retained'
  grep -q '^step 01-check .*--legacy-domain-ids' "$FAKE_CALLS" || fail 'domain source not passed into migration plan'
  before=$(grep -c '^step 07-start ' "$FAKE_CALLS")
  if [[ $CASE == legacy_domains_source_drift ]]; then
   printf 'changed\n' >> "$W/source-domain-evidence"
  else
   printf '11111111-1111-4111-8111-111111111111\n' >> "$RUN/private/legacy-domain-ids"
  fi
  run resume --run "$RUN" --yes; expect 2
  [[ $(grep -c '^step 07-start ' "$FAKE_CALLS") == "$before" ]] || fail 'migration resumed after source drift' ;;
 legacy_domains_missing_evidence)
  run apply --target "$TARGET" --bundle "$B" --accept-compose --yes
  expect 2
  ! grep -q '^phase backup$' "$FAKE_CALLS" || fail 'stopped deployment before proving legacy domain source'
  grep -q 'legacy-domain-ids' "$W/out" || fail 'missing source evidence is not explained' ;;
 help) run --help; expect 0 ;;
 no_args_help) run; expect 0; grep -q 'apply' "$W/out" || fail 'no-argument invocation lacks operator help' ;;
 default_bundle)
  run check --target "$TARGET"; expect 0
  [[ ! -e $B/evidence ]] || fail 'read-only check created evidence or a latest-run pointer' ;;
 default_apply)
  run apply --target "$TARGET" --accept-compose --yes; expect 0; find_run
  [[ $(cat "$B/evidence/LATEST_RUN") == "$RUN" ]] || fail 'latest run was not recorded'
  [[ $(stat -c %a "$B/evidence/LATEST_RUN") == 600 ]] || fail 'latest pointer is not private'
  [[ -f $RUN/COMPLETE ]] || fail 'default bundle upgrade incomplete' ;;
 latest_status_empty)
  run status --target "$TARGET"; expect 0
  [[ ! -e $B/evidence ]] || fail 'status created an evidence directory'
  grep -q '尚无升级记录' "$W/out" || fail 'empty status lacks a clear explanation' ;;
 latest_resume_empty)
  run resume --target "$TARGET" --yes; expect 2
  ! grep -q '^phase ' "$FAKE_CALLS" || fail 'resume without a run changed state' ;;
 latest_custom_output)
  run apply --target "$TARGET" --output "$W/custom-evidence" --accept-compose --yes; expect 0
  [[ -f $W/custom-evidence/LATEST_RUN ]] || fail 'custom output lacks latest pointer'
  run status --target "$TARGET" --output "$W/custom-evidence"; expect 0
  grep -q 'TECHNICAL COMPLETE' "$W/out" || fail 'custom-output status cannot find its run' ;;
 latest_resume|latest_status|latest_rollback|latest_invalid|latest_target_mismatch|latest_bundle_mismatch|rolled_back_resume)
  export FAKE_FAIL=07-start
  run apply --target "$TARGET" --accept-compose --yes; [[ $RC != 0 ]] || fail 'failure injection ineffective'; find_run
  case $CASE in
   latest_resume)
    run resume --target "$TARGET" --yes; expect 0
    [[ -f $RUN/COMPLETE ]] || fail 'automatic resume did not complete'
    [[ $(grep -c '^phase backup$' "$FAKE_CALLS") == 1 ]] || fail 'automatic resume repeated the original backup' ;;
   latest_status)
    run status --target "$TARGET"; expect 0; grep -q '07-start' "$W/out" || fail 'automatic status missed the failed step' ;;
   latest_rollback)
    run rollback --target "$TARGET" --yes; expect 0
    [[ -f $FAKE_STATE/rolled-back && -f $RUN/ROLLED_BACK ]] || fail 'automatic rollback lacks its completion record'
    run status --target "$TARGET"; expect 0; grep -q 'ROLLED BACK' "$W/out" || fail 'status misreports a rolled-back run' ;;
   latest_invalid)
    printf '../wrong-run\n' > "$B/evidence/LATEST_RUN"
    run resume --target "$TARGET" --yes; expect 2 ;;
   latest_target_mismatch)
    run rollback --target "$W/another-target" --yes; expect 2
    [[ ! -f $FAKE_STATE/rolled-back ]] || fail 'latest pointer selected a different deployment' ;;
   latest_bundle_mismatch)
    mkdir -p "$W/another-bundle/evidence"
    cp "$B/evidence/LATEST_RUN" "$W/another-bundle/evidence/"
    run rollback --target "$TARGET" --bundle "$W/another-bundle" --yes; expect 2
    [[ ! -f $FAKE_STATE/rolled-back ]] || fail 'latest pointer selected a different release bundle' ;;
   rolled_back_resume)
    run rollback --target "$TARGET" --yes; expect 0
    before=$(wc -l < "$FAKE_CALLS")
    run resume --target "$TARGET" --yes; expect 2
    [[ $(wc -l < "$FAKE_CALLS") == "$before" ]] || fail 'resume re-entered a rolled-back deployment' ;;
  esac ;;
 needs_yes) run apply --target "$TARGET" --bundle "$B"; expect 2; ! grep -q '^phase ' "$FAKE_CALLS" || fail 'changed without confirmation' ;;
 host_only) run check --target "$TARGET" --host-only; expect 0; ! grep -q '^phase ' "$FAKE_CALLS" || fail 'host-only mutated deployment' ;;
 host_timezone) export FAKE_OUTSIDE=timezone; run check --target "$TARGET" --host-only; expect 0 ;;
 host_empty_anonymous) export FAKE_OUTSIDE=empty_anonymous; mkdir -p "$FAKE_STATE/empty-volume"; run check --target "$TARGET" --host-only; expect 0 ;;
 check) run check --target "$TARGET" --bundle "$B"; expect 0; ! grep -q '^phase ' "$FAKE_CALLS" || fail 'check mutated deployment' ;;
 bad_checksum) echo corruption >> "$B/images/platform.tar" ;;
 wrong_revision) archive dts-platform:1.0.0 platform.tar bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb; (cd "$B/images"; sha256sum *.tar > SHA256SUMS) ;;
 wrong_arch) archive dts-platform:1.0.0 platform.tar "$REV" amd64; (cd "$B/images"; sha256sum *.tar > SHA256SUMS) ;;
 unknown_tag) archive dts-foreign:1.0.0 other.tar; (cd "$B/images"; sha256sum *.tar > SHA256SUMS) ;;
 missing_dts) rm "$B/images/ingestion.tar"; (cd "$B/images"; sha256sum *.tar > SHA256SUMS) ;;
 checksum_omits) sed -i '/platform.tar/d' "$B/images/SHA256SUMS" ;;
 package_tampered) echo tampered >> "$B/pkg/dts-stack/imgversion.conf" ;;
 config_digest) mkdir -p "$W/bad"; tar -xf "$B/images/platform.tar" -C "$W/bad"; config=$(find "$W/bad" -type f -name '*.json' ! -name manifest.json | head -1); echo corrupt >> "$config"; tar -cf "$B/images/platform.tar" -C "$W/bad" manifest.json "$(basename "$config")"; (cd "$B/images"; sha256sum *.tar > SHA256SUMS) ;;
 external_bind) export FAKE_OUTSIDE=bind ;;
 external_volume) export FAKE_OUTSIDE=volume ;;
 project_mismatch) export FAKE_PROJECT=another ;;
 apply|drop_models|exceptions)
  EXTRA=(); [[ $CASE != drop_models ]] || EXTRA+=(--drop-old-models)
  [[ $CASE != exceptions ]] || export FAKE_EXCEPTIONS=1
  run apply --target "$TARGET" --bundle "$B" --accept-compose --yes "${EXTRA[@]}"; expect 0; find_run
  [[ -f $RUN/COMPLETE ]] || fail 'no complete marker'
  [[ $(grep -c '^phase backup$' "$FAKE_CALLS") == 1 ]] || fail 'backup count'
  grep -q '^step 10-airflow ' "$FAKE_CALLS" || fail 'migration did not finish'
  ! grep -q 'compose .*up.*dts-platform' "$FAKE_CALLS" || fail 'dependency startup started platform early'
  [[ $CASE != drop_models ]] || grep -q '^step 01-check .*--drop-old-models' "$FAKE_CALLS" || fail 'model-retirement choice lost'
  [[ $CASE != exceptions ]] || grep -q 'exception' "$W/out" || fail 'screen exceptions hidden' ;;
 tool_tamper) echo changed >> "$TOOLS/lib/release-images.sh"; run check --target "$TARGET" --bundle "$B"; [[ $RC != 0 ]] || fail 'changed formal tool checksum ignored'; grep -q 'v3 tool fails its formal checksums' "$W/out" || fail 'changed code was executed before tool checksum verification' ;;
 compose_swap) export FAKE_COMPOSE_SWAP=1; run apply --target "$TARGET" --bundle "$B" --accept-compose --yes; [[ $RC != 0 ]] || fail 'Compose service mapped to a different official image'; ! grep -q '^step ' "$FAKE_CALLS" || fail 'migration started with swapped Compose service images' ;;
 backup_failure) export FAKE_FAIL=backup; run apply --target "$TARGET" --bundle "$B" --accept-compose --yes; [[ $RC != 0 ]] || fail 'backup error ignored'; ! grep -q '^phase apply$' "$FAKE_CALLS" || fail 'installed after failed backup' ;;
 compose_review) run apply --target "$TARGET" --bundle "$B" --yes; [[ $RC != 0 ]] || fail 'unreviewed Compose installed'; ! grep -q '^phase apply$' "$FAKE_CALLS" || fail 'installed before Compose review' ;;
 load_drift) export FAKE_LOAD_DRIFT=1; run apply --target "$TARGET" --bundle "$B" --accept-compose --yes; [[ $RC != 0 ]] || fail 'loaded image drift accepted'; ! grep -q '^step ' "$FAKE_CALLS" || fail 'migration started with wrong image' ;;
 resume|resume_drift|status|rollback|rollback_needs_yes)
  export FAKE_FAIL=07-start
  run apply --target "$TARGET" --bundle "$B" --accept-compose --yes; [[ $RC != 0 ]] || fail 'failure injection ineffective'; find_run
  case $CASE in
   resume) run resume --run "$RUN" --yes; expect 0; [[ -f $RUN/COMPLETE ]] || fail 'resume incomplete'; [[ $(grep -c '^phase backup$' "$FAKE_CALLS") == 1 ]] || fail 'resume repeated backup'; [[ $(grep -c '^step 03-backup ' "$FAKE_CALLS") == 1 ]] || fail 'resume repeated database backup' ;;
   resume_drift) echo drift >> "$B/pkg/dts-stack/imgversion.conf"; run resume --run "$RUN" --yes; [[ $RC != 0 ]] || fail 'resume ignored input drift' ;;
   status) run status --run "$RUN"; expect 0; grep -q '07-start' "$W/out" || fail 'status lacks failed step' ;;
   rollback) run rollback --run "$RUN" --yes; expect 0; [[ -f $FAKE_STATE/rolled-back ]] || fail 'rollback not called' ;;
   rollback_needs_yes) run rollback --run "$RUN"; expect 2; [[ ! -f $FAKE_STATE/rolled-back ]] || fail 'unconfirmed rollback' ;;
  esac ;;
 partial_install)
  export FAKE_PARTIAL_INSTALL=1; run apply --target "$TARGET" --bundle "$B" --accept-compose --yes; [[ $RC != 0 ]] || fail 'partial install ignored'; find_run
  unset FAKE_PARTIAL_INSTALL
  run resume --run "$RUN" --yes; [[ $RC != 0 ]] || fail 'unsafe partial install was automatically replayed' ;;
 esac
 case $CASE in bad_checksum|wrong_revision|wrong_arch|unknown_tag|missing_dts|checksum_omits|package_tampered|config_digest|external_bind|external_volume|project_mismatch)
  run check --target "$TARGET" --bundle "$B"; [[ $RC != 0 ]] || fail 'invalid preflight passed'
  ! grep -qE '^phase |^docker (load|run|stop|tag|pull)' "$FAKE_CALLS" || fail 'invalid/check preflight changed state' ;;
 esac
 ! grep -q 'must-not-print' "$W/out" || fail 'site secret leaked'
 ! grep -q '^forbidden-host-tool ' "$FAKE_CALLS" || fail 'controller requires host Python or jq'
 ! grep -qE '^docker (pull|build|commit|cp)|prune|compose .*down' "$FAKE_CALLS" || fail 'controller performed an unexpected operation'
 N=$((N+1))
done
printf 'PASS %s upgrade-all cases; real archive metadata/checksums, fake deployment and migration steps.\n' "$N"
