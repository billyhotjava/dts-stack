#!/usr/bin/env bash
# Verify a failed monolithic apply after an official repair release; never stop/start or mutate a DB.
set -euo pipefail
umask 077
export LC_ALL=C
usage() {
 cat <<'HELP'
Usage: bash recover-classification.sh --from-evidence DIR --output NEW_DIR [options]
  --target DIR                       Formal deployment (default /data/dts-stack)
  --project NAME                     Compose project (default target basename)
  --compose-file FILE                Relative Compose file, repeat for overrides
  --source-sha SHA                    Expected 40-character source SHA of BOTH repaired images
  --classification-wait SECONDS       Default 0 (check once), at most 3600
  --accept-preservation-sha256 SHA    Explicitly reviewed content/identity differences from the old baseline
  --complete --yes                    Write COMPLETE in NEW_DIR after all checks pass; writes must be frozen
Default: verification only, no COMPLETE. Reuses classification and preservation checks from this bundle.
Does NOT deploy images, prepare/retire old models, run init, clear locks, edit DBs, or start Airflow.
Checks official image tags, running image IDs/revisions, health, retirement migrations, snapshots and
published database placeholders. Keeps old evidence intact. When original fingerprints differ, review
NEW_DIR/comparison/*.diff; completion requires their exact printed digest, never a generic bypass.
The bundle's SOURCE_COMMIT is the expected source unless --source-sha is supplied from a source checkout.
A completed recovery is technical verification; browser/permission acceptance is still required.
HELP
}
if [[ ${1:-} == --help || ${1:-} == -h ]]; then usage; exit 0; fi
TARGET=/data/dts-stack; PROJECT=''; FROM=''; OUT=''; EXPECTED=''; WAIT=0; COMPLETE=no; YES=no; ACCEPT=''; FILES=()
while (($#)); do
 case "$1" in
 --complete) COMPLETE=yes; shift ;;
 --yes) YES=yes; shift ;;
 --target|--project|--from-evidence|--output|--source-sha|--classification-wait|--accept-preservation-sha256|--compose-file)
  [[ $# -ge 2 && -n $2 && $2 != --* ]] || { echo "STOP: missing value for $1" >&2; exit 2; }
  case "$1" in
   --target) TARGET=$2;; --project) PROJECT=$2;; --from-evidence) FROM=$2;; --output) OUT=$2;;
   --source-sha) EXPECTED=$2;; --classification-wait) WAIT=$2;; --accept-preservation-sha256) ACCEPT=$2;; --compose-file) FILES+=("$2");;
  esac
  shift 2 ;;
 *) echo "STOP: unknown option $1" >&2; exit 2 ;;
 esac
done
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
[[ $COMPLETE != yes || $YES == yes ]] || { echo 'STOP: --complete requires --yes (freeze application edits and review the evidence first)' >&2; exit 2; }
[[ $WAIT =~ ^[0-9]{1,4}$ ]] && ((WAIT<=3600)) || { echo 'STOP: invalid wait' >&2; exit 2; }
[[ -z $ACCEPT || $ACCEPT =~ ^[a-f0-9]{64}$ ]] || exit 2
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
source "$HERE/lib/classification-check.sh"
if [[ -f $HERE/SOURCE_COMMIT ]]; then
 BUNDLE_SHA=$(cat "$HERE/SOURCE_COMMIT")
 [[ -z $EXPECTED || $EXPECTED == "$BUNDLE_SHA" ]] || { echo 'STOP: expected SHA differs from the formal tool bundle' >&2; exit 2; }
 EXPECTED=$BUNDLE_SHA
fi
[[ $EXPECTED =~ ^[a-f0-9]{40}$ ]] || { echo 'STOP: supply the formal release source SHA' >&2; exit 2; }
for DIR in "$TARGET" "$FROM"; do
 [[ $DIR == /* && $DIR != / && $(readlink -m -- "$DIR") == "$DIR" && -d $DIR && ! -L $DIR ]] || { echo 'STOP: canonical existing deployment and evidence directories required' >&2; exit 2; }
done
[[ $OUT == /* && $OUT != / && $(readlink -m -- "$OUT") == "$OUT" && ! -e $OUT && ! -L $OUT && $OUT != "$TARGET"/* && $TARGET != "$OUT"/* && $OUT != "$FROM"/* && $FROM != "$OUT"/* && $OUT != "$TARGET" && $OUT != "$FROM" ]] || { echo 'STOP: output must be a NEW directory outside deployment and original evidence' >&2; exit 2; }
PROJECT=${PROJECT:-${TARGET##*/}}
[[ $PROJECT =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ ]] || exit 2
[[ -f $FROM/run.meta && -f $FROM/console.log && -f $FROM/before/SHA256SUMS && -f $FROM/backup.sha256 ]] || { echo 'STOP: original apply evidence is incomplete' >&2; exit 2; }
grep -Fxq "target=$TARGET" "$FROM/run.meta"
grep -Fxq "project=$PROJECT" "$FROM/run.meta"
grep -Fxq 'mode=apply' "$FROM/run.meta"
grep -Fq 'FAILED stage=classification-check' "$FROM/console.log" || { echo 'STOP: recovery is only for an apply that reached classification-check' >&2; exit 2; }
(cd "$FROM/before"; sha256sum --status -c SHA256SUMS)
(cd "$FROM"; sha256sum --status -c backup.sha256)
install -d -m 700 "$OUT" "$OUT/private"
exec > >(tee "$OUT/console.log") 2>&1
trap 'RC=$?; if ((RC)); then printf "FAILED recovery exit=%s; original evidence unchanged; no COMPLETE.\n" "$RC"; fi' EXIT
printf 'source_sha=%s\ntarget=%s\nproject=%s\noriginal_evidence=%s\n' "$EXPECTED" "$TARGET" "$PROJECT" "$FROM" > "$OUT/run.meta"
sha256sum "$FROM/run.meta" "$FROM/console.log" "$FROM/before/SHA256SUMS" > "$OUT/original.sha256"
COMPOSE=(docker-compose)
if ! command -v docker-compose >/dev/null; then COMPOSE=(docker compose); fi
COMPOSE+=(-p "$PROJECT" --project-directory "$TARGET")
((${#FILES[@]})) || FILES=(docker-compose.legacy.yml)
for FILE in "${FILES[@]}"; do
 [[ $FILE != /* && $FILE != *..* && -f $TARGET/$FILE ]] || { echo 'STOP: invalid Compose file'; exit 2; }
 COMPOSE+=(-f "$TARGET/$FILE")
done
(cd "$TARGET"; "${COMPOSE[@]}" config) > "$OUT/private/compose.yml"
awk '/^services:$/ {s=1;next} s&&/^[^ ]/{s=0} s&&/^  [A-Za-z0-9_.-]+:$/ {svc=$0;sub(/^  /,"",svc);sub(/:$/,"",svc)} s&&/^    image: / {r=$0;sub(/^    image: /,"",r);gsub(/["\047]/,"",r);print svc "\t" r}' "$OUT/private/compose.yml" > "$OUT/private/images.tsv"
: > "$OUT/images.tsv"
for SERVICE in dts-platform dts-analytics dts-ingestion dts-pg; do
 CID=$(cd "$TARGET"; "${COMPOSE[@]}" ps -q "$SERVICE")
 [[ $CID =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo "STOP: missing running service $SERVICE"; exit 1; }
 [[ $(docker inspect "$CID" --format '{{index .Config.Labels "com.docker.compose.project"}}') == "$PROJECT" && $(readlink -m -- "$(docker inspect "$CID" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')") == "$TARGET" ]] || { echo "STOP: container ownership mismatch $SERVICE"; exit 1; }
 [[ $(docker inspect "$CID" --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}') == 'running healthy' ]] || { echo "STOP: $SERVICE is not healthy"; exit 1; }
 if [[ $SERVICE == dts-pg ]]; then PG=$CID; continue; fi
 KEY=IMAGE_${SERVICE^^}; KEY=${KEY//-/_}
 REF=$(awk -F= -v k="$KEY" '$1==k{v=substr($0,length(k)+2);n++}END{if(n!=1)exit 1;print v}' "$TARGET/imgversion.conf")
 RESOLVED=$(awk -F '\t' -v s="$SERVICE" '$1==s{v=$2;n++}END{if(n!=1)exit 1;print v}' "$OUT/private/images.tsv")
 [[ $REF == "$RESOLVED" ]] || { echo "STOP: Compose image differs from imgversion.conf for $SERVICE"; exit 1; }
 ID=$(docker image inspect "$REF" --format '{{.Id}}')
 [[ $(docker inspect "$CID" --format '{{.Image}}') == "$ID" && $(docker image inspect "$ID" --format '{{.Architecture}}') == arm64 ]] || { echo "STOP: running/tag image ID or architecture mismatch $SERVICE"; exit 1; }
 REV=$(docker image inspect "$ID" --format '{{index .Config.Labels "org.opencontainers.image.revision"}}')
 if [[ $SERVICE != dts-ingestion ]]; then
  [[ $REV == "$EXPECTED" ]] || { echo "STOP: $SERVICE revision differs from the repair release"; exit 1; }
 fi
 printf '%s\t%s\t%s\t%s\n' "$SERVICE" "$REF" "$ID" "$REV" >> "$OUT/images.tsv"
done
# Airflow is deliberately held throughout recovery; observing it running is an operator decision.
for CID in $(docker ps -q --filter "label=com.docker.compose.project=$PROJECT"); do
 SERVICE=$(docker inspect "$CID" --format '{{index .Config.Labels "com.docker.compose.service"}}')
 [[ $SERVICE != dts-airflow-* ]] || { echo "STOP: Airflow must remain stopped during recovery ($SERVICE)"; exit 1; }
done
docker exec -i "$PG" sh -c 'exec psql -X -qAt -F "|" -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d dts_platform' > "$OUT/migrations.tsv" <<'SQL'
BEGIN READ ONLY;
SET LOCAL statement_timeout='15s';
SELECT id,exectype FROM databasechangelog WHERE author='codex' AND id IN (
'20260801-03-retire-ingestion-task-direct-dbt','20260801-05-retire-modeling-plan-version-review','20260801-07-retire-legacy-modeling-plan-sql-model') ORDER BY id;
ROLLBACK;
SQL
awk -F '|' 'NF!=2 || ($2!="EXECUTED" && $2!="RERAN") {bad=1} {seen[$1]++;n++} END{if(n!=3)bad=1;for(k in seen)if(seen[k]!=1)bad=1;exit bad}' "$OUT/migrations.tsv" || { echo 'STOP: retirement migrations are not all executed'; exit 1; }
dts_classification_check "$PG" "$OUT" "$WAIT" || { echo 'STOP: classification is not ready'; exit 1; }
# A fixed draft does not silently rewrite immutable published versions. Require the normal publish flow.
python3 -B - "$PG" "$HERE" > "$OUT/published-bindings.tsv" <<'PY'
import importlib.util,json,subprocess,sys
from pathlib import Path
spec=importlib.util.spec_from_file_location('screen_bindings',Path(sys.argv[2])/'screen-bindings.py')
module=importlib.util.module_from_spec(spec); spec.loader.exec_module(module)
rows=module.query(sys.argv[1],"SELECT COALESCE(jsonb_agg(to_jsonb(v)),'[]'::jsonb) FROM analytics_screen_version v JOIN analytics_screen s ON s.id=v.screen_id WHERE v.current_published AND NOT s.archived;")
for row in rows:
    _,paths=module.patched_fields(row,1)
    if paths: print(str(row['screen_id'])+'\t'+str(row['id'])+'\t'+str(len(paths)))
PY
[[ ! -s $OUT/published-bindings.tsv ]] || { echo 'STOP: current published versions still have database placeholders; publish repaired drafts through the application'; cat "$OUT/published-bindings.tsv"; exit 1; }
# The completion assertion includes a maintenance freeze. Checks alone make only a diagnostic capture.
CAPTURE_ARGS=(); [[ $YES != yes ]] || CAPTURE_ARGS=(--writes-frozen)
bash "$HERE/lib/capture-preservation.sh" after "$PG" "$OUT/after" "${CAPTURE_ARGS[@]}" > "$OUT/capture.log"
# Verification uses the same immutable inventories, with explicit review for intentional binding edits.
cmp -s "$FROM/before/sql.sha256" "$OUT/after/sql.sha256" || { echo 'STOP: preservation SQL versions differ from the original evidence'; exit 1; }
install -d -m 700 "$OUT/comparison"
DIFFERENT=no
for KIND in screens admin keycloak dependencies identityextras; do
 if diff -u --label "before/$KIND.tsv" --label "after/$KIND.tsv" "$FROM/before/$KIND.tsv" "$OUT/after/$KIND.tsv" > "$OUT/comparison/$KIND.diff"; then :
 else RC=$?; [[ $RC == 1 ]] || exit "$RC"; DIFFERENT=yes; fi
done
REVIEW=$(cd "$OUT/comparison"; sha256sum *.diff | sha256sum | awk '{print $1}')
printf '%s\n' "$REVIEW" > "$OUT/preservation-review.sha256"
if [[ $DIFFERENT == yes ]]; then
 printf 'REVIEW preservation: differences in %s/comparison; digest=%s\n' "$OUT" "$REVIEW"
 [[ $COMPLETE != yes || $ACCEPT == "$REVIEW" ]] || { echo 'STOP: review the differences and supply their exact --accept-preservation-sha256'; exit 1; }
fi
(cd "$OUT"; sha256sum run.meta original.sha256 images.tsv migrations.tsv screen-classification.tsv published-bindings.tsv preservation-review.sha256 comparison/*.diff > SHA256SUMS)
if [[ $COMPLETE == yes ]]; then
 printf 'complete\n' > "$OUT/COMPLETE"
 echo 'PASS: technical recovery checks complete. Airflow stays stopped; browser, query and permission acceptance remains required.'
else
 echo 'PASS verification only: no COMPLETE written. Complete later with --complete --yes after reviewing differences and freezing edits.'
fi
