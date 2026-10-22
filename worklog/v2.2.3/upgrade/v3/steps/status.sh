#!/usr/bin/env bash
# Shows where a step run stands and the command to run next.
if [[ ${1:-} == -h || ${1:-} == --help || $# == 0 ]]; then
 cat <<'HELP'
Usage: bash steps/status.sh --run DIR
       bash steps/status.sh --output DIR     (the newest fix-platform-ingestion-steps-* run in DIR)
Lists every step as done (by the script or by hand, with the note), FAILED (exit code, stage and the
attention file to read) or not run, and prints the next command. Read-only.
HELP
 exit 0
fi
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
RUN_ARG=''; ROOT=''
while (( $# )); do
 case "$1" in
 --run|--output)
  [[ $# -ge 2 && -n $2 ]] || { echo "STOP: missing value for $1" >&2; exit 2; }
  case "$1" in --run) RUN_ARG=$2;; --output) ROOT=$2;; esac
  shift 2 ;;
 *) echo "STOP: unknown option: $1 (see --help)" >&2; exit 2 ;;
 esac
done
if [[ -z $RUN_ARG ]]; then
 [[ -n $ROOT ]] || { echo 'STOP: give --run DIR or --output DIR' >&2; exit 2; }
 RUN_ARG=$(ls -d -- "$ROOT"/fix-platform-ingestion-steps-* 2>/dev/null | sort | tail -n 1)
 [[ -n $RUN_ARG ]] || { echo "STOP: no fix-platform-ingestion-steps-* run under $ROOT" >&2; exit 2; }
fi
load_run "$RUN_ARG"
printf 'Run %s\n  target %s, project %s, drop old models: %s, Airflow hold: %s\n' "$RUN" "$TARGET" "$PROJECT" "$DROP" "$HOLD_AIRFLOW"
NEXT=''
for S in "${STEP_NAMES[@]}"; do
 if [[ -f $RUN/steps/$S.done ]]; then
  if grep -q 'how=manual' "$RUN/steps/$S.done"; then printf '  %-14s done by hand  %s\n' "$S" "$(sed 's/^time=//; s/ how=manual note=/: /' "$RUN/steps/$S.done")"
  else printf '  %-14s done          %s\n' "$S" "$(sed 's/^time=//; s/ how=script//' "$RUN/steps/$S.done")"; fi
 elif [[ -f $RUN/steps/$S.failed ]]; then
  printf '  %-14s FAILED        %s; read steps/%s.attention.txt and steps/%s.log\n' "$S" "$(cat "$RUN/steps/$S.failed")" "$S" "$S"
  [[ -n $NEXT ]] || NEXT=$S
 else
  printf '  %-14s not run\n' "$S"
  [[ -n $NEXT ]] || NEXT=$S
 fi
done
if [[ -n $NEXT ]]; then printf 'Next:\n  %s\n' "$(step_command "$NEXT")"
else printf 'All steps are done%s.\n' "$([[ -f $RUN/COMPLETE ]] && echo '; the run is COMPLETE')"; fi
