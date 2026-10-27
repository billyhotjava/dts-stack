#!/usr/bin/env bash
# Explicit imported-screen binding repair, using only Bash/GNU tools and the formal PG container.
set -euo pipefail
umask 077
export LC_ALL=C
if [[ $# == 0 || ${1:-} == --help || ${1:-} == -h ]]; then
 cat <<'HELP'
Usage: bash fix-platform-ingestion.sh bindings <preview|apply|rollback> [options]
  --target DIR          Formal deployment (default /data/dts-stack)
  --project NAME        Existing Compose project (default target basename)
  --screen ID           Selected active screen; repeat (preview only, maximum 100)
  --database-id ID      Explicit business-approved database (preview only)
  --from-evidence DIR   Private preview/apply evidence (apply/rollback only)
  --output NEW_DIR      New private evidence directory outside deployment
  --yes                 Required for apply/rollback; freeze screen edits first
Requires root, Bash 4.4+, GNU tools and the running formal PostgreSQL container.
No host Python, jq or psql. Does not start services or change historical published versions.
HELP
 exit 0
fi
MODE=$1; shift
case "$MODE" in preview|apply|rollback) ;; *) echo 'STOP: expected preview, apply or rollback' >&2; exit 2;; esac
TARGET=/data/dts-stack; PROJECT=''; OUT=''; FROM=''; DATABASE=''; YES=no; SCREENS=()
while (($#)); do
 case "$1" in
 --yes) YES=yes; shift;;
 --target|--project|--output|--from-evidence|--screen|--database-id)
  [[ $# -ge 2 && -n $2 && $2 != --* ]] || { echo "STOP: missing value for $1" >&2; exit 2; }
  case "$1" in --target) TARGET=$2;; --project) PROJECT=$2;; --output) OUT=$2;; --from-evidence) FROM=$2;; --screen) SCREENS+=("$2");; --database-id) DATABASE=$2;; esac
  shift 2;;
 *) echo "STOP: unknown option $1" >&2; exit 2;;
 esac
done
[[ $MODE == preview || $YES == yes ]] || { echo 'STOP: apply/rollback requires --yes after reviewing the plan' >&2; exit 2; }
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
(( BASH_VERSINFO[0] > 4 || (BASH_VERSINFO[0] == 4 && BASH_VERSINFO[1] >= 4) )) || exit 2
[[ $TARGET == /* && $TARGET != / && $TARGET != *$'\n'* && $TARGET != *$'\t'* && $(readlink -m -- "$TARGET") == "$TARGET" && -d $TARGET && ! -L $TARGET ]] || { echo 'STOP: canonical existing deployment required' >&2; exit 2; }
[[ $OUT == /* && $OUT != / && $OUT != *$'\n'* && $OUT != *$'\t'* && $(readlink -m -- "$OUT") == "$OUT" && ! -e $OUT && ! -L $OUT && $OUT != "$TARGET" && $OUT != "$TARGET"/* && $TARGET != "$OUT"/* ]] || { echo 'STOP: output must be a NEW directory outside deployment' >&2; exit 2; }
PROJECT=${PROJECT:-${TARGET##*/}}
[[ $PROJECT =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ ]] || exit 2
IDS=''
if [[ $MODE == preview ]]; then
 [[ -z $FROM && $DATABASE =~ ^[1-9][0-9]{0,17}$ && ${#SCREENS[@]} -gt 0 && ${#SCREENS[@]} -le 100 ]] || { echo 'STOP: preview requires --screen and --database-id' >&2; exit 2; }
 declare -A SEEN=()
 for ID in "${SCREENS[@]}"; do
  [[ $ID =~ ^[1-9][0-9]{0,17}$ && -z ${SEEN[$ID]:-} ]] || { echo 'STOP: screen IDs must be distinct positive numbers' >&2; exit 2; }
  SEEN[$ID]=1; IDS+=${IDS:+,}$ID
 done
else
 [[ ${#SCREENS[@]} == 0 && -z $DATABASE && $FROM == /* && $(readlink -m -- "$FROM") == "$FROM" && -d $FROM && ! -L $FROM && $OUT != "$FROM" && $OUT != "$FROM"/* && $FROM != "$OUT"/* ]] || { echo 'STOP: apply/rollback accepts private --from-evidence only' >&2; exit 2; }
fi
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
for SQL in screen-bindings-functions screen-bindings-preview screen-bindings-write screen-bindings-summary; do
 [[ -f $HERE/sql/$SQL.sql && ! -L $HERE/sql/$SQL.sql ]] || { echo 'STOP: incomplete v3 tool directory' >&2; exit 2; }
done
PG=$(docker ps -q --filter "label=com.docker.compose.project=$PROJECT" --filter label=com.docker.compose.service=dts-pg)
[[ $PG =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || { echo 'STOP: exactly one running formal PG container required' >&2; exit 2; }
[[ $(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}') == "$TARGET" && $(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project"}}') == "$PROJECT" ]] || { echo 'STOP: PG deployment ownership mismatch' >&2; exit 2; }
[[ $(docker inspect "$PG" --format '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{println .Source}}{{end}}{{end}}') == "$TARGET/services/dts-pg/data" ]] || { echo 'STOP: PG persistent data mount mismatch' >&2; exit 2; }
SB_INPUT=''
if [[ $MODE != preview ]]; then
 NAME=plan.json; [[ $MODE != rollback ]] || NAME=applied.json
 SB_INPUT=$FROM/$NAME
 for PRIVATE in "$FROM" "$SB_INPUT" "$SB_INPUT.sha256"; do
  [[ -e $PRIVATE && ! -L $PRIVATE && $(stat -c %u -- "$PRIVATE") == 0 ]] && (( (8#$(stat -c %a -- "$PRIVATE") & 077) == 0 )) || { echo 'STOP: evidence must be root-owned and private' >&2; exit 2; }
 done
 [[ -f $SB_INPUT && $(stat -c %s -- "$SB_INPUT") -le 25000000 ]] || exit 2
 DIGEST=$(cat "$SB_INPUT.sha256")
 [[ $DIGEST =~ ^[a-f0-9]{64}$ && $(sha256sum -- "$SB_INPUT" | cut -d ' ' -f1) == "$DIGEST" ]] || { echo 'STOP: evidence checksum mismatch' >&2; exit 2; }
fi
# All untrusted strings enter SQL as base64 data, never as SQL or psql commands.
sb_setting() {
 local encoded
 encoded=$(printf '%s' "$2" | base64 -w0)
 cat <<SQL
DO \$setting\$ BEGIN PERFORM set_config('dts.bindings.$1',convert_from(decode('$encoded','base64'),'UTF8'),true); END \$setting\$;
SQL
}
sb_query() {
 local sql=$1 summary=${2:-no}
 {
  printf "BEGIN; SET LOCAL standard_conforming_strings=on; SET LOCAL statement_timeout='30s'; SET LOCAL lock_timeout='3s';\n"
  sb_setting target "$TARGET"; sb_setting project "$PROJECT"; sb_setting mode "$MODE"
  if [[ -n $SB_INPUT ]]; then sb_setting plan "$(cat -- "$SB_INPUT")"; fi
  if [[ $summary == no ]]; then
   cat "$HERE/sql/screen-bindings-functions.sql"
   if [[ $MODE == preview ]]; then sb_setting database "$DATABASE"; sb_setting screens "$IDS"; fi
  fi
  cat "$HERE/sql/$sql.sql"
  if [[ $MODE == preview || $summary == yes ]]; then printf '\nROLLBACK;\n'; else printf '\nCOMMIT;\n'; fi
 } | timeout 60 docker exec -i "$PG" sh -c 'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d dts_analytics'
}
install -d -m 700 "$OUT"
printf 'mode=%s\ntarget=%s\nproject=%s\n' "$MODE" "$TARGET" "$PROJECT" > "$OUT/run.meta"
if [[ $MODE == preview ]]; then
 if ! sb_query screen-bindings-preview > "$OUT/plan.json" 2> "$OUT/operation.stderr"; then
  echo "STOP: binding preview failed; review $OUT/operation.stderr (already repaired screens have no placeholders)" >&2
  exit 1
 fi
 sha256sum "$OUT/plan.json" | cut -d ' ' -f1 > "$OUT/plan.json.sha256"
 SB_INPUT=$OUT/plan.json
else
 cp -- "$SB_INPUT" "$OUT/input.json"
 sha256sum "$OUT/input.json" | cut -d ' ' -f1 > "$OUT/input.json.sha256"
 SB_INPUT=$OUT/input.json
 if ! sb_query screen-bindings-write > "$OUT/result.pending.json" 2> "$OUT/operation.stderr"; then
  echo "STOP: binding transaction failed or its commit result is uncertain; review $OUT/operation.stderr and audit before retrying" >&2
  exit 1
 fi
 NAME=applied.json; [[ $MODE != rollback ]] || NAME=rolled-back.json
 mv -- "$OUT/result.pending.json" "$OUT/$NAME"
 sha256sum "$OUT/$NAME" | cut -d ' ' -f1 > "$OUT/$NAME.sha256"
 SB_INPUT=$OUT/$NAME
fi
sb_query screen-bindings-summary yes > "$OUT/summary.tsv" 2>> "$OUT/operation.stderr"
cat "$OUT/summary.tsv"
printf 'PASS %s; evidence=%s; existing classification and published history preserved\n' "$MODE" "$OUT"
[[ $MODE != apply ]] || echo 'ACTION: publish repaired drafts using the platform; background migration recomputes snapshots.'
