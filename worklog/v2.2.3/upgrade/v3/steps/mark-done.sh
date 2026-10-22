#!/usr/bin/env bash
# Records that a step was finished by hand, so that the next step can go on.
if [[ ${1:-} == -h || ${1:-} == --help || $# == 0 ]]; then
 cat <<'HELP'
Usage: bash steps/mark-done.sh --run DIR --step NN --note "what you did"
Use it when a step failed and you finished its work yourself (for example backed up the databases
another way, or archived the old models by hand). Only the record changes: steps/<step>.done gets
how=manual and your note, and summary.txt and console.log get a line. Nothing is checked or run, so
make sure the work is really done; the next step relies on it. A failed record is kept as
steps/<step>.failed.<time>. NN is the number (04) or the full name (04-prepare).
HELP
 exit 0
fi
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
RUN_ARG=''; WHICH=''; TEXT=''
while (( $# )); do
 case "$1" in
 --run|--step|--note)
  [[ $# -ge 2 && -n $2 ]] || { echo "STOP: missing value for $1" >&2; exit 2; }
  case "$1" in --run) RUN_ARG=$2;; --step) WHICH=$2;; --note) TEXT=$2;; esac
  shift 2 ;;
 *) echo "STOP: unknown option: $1 (see --help)" >&2; exit 2 ;;
 esac
done
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
[[ -n $TEXT && $TEXT != *$'\n'* ]] || { echo 'STOP: --note must say, on one line, what was done by hand' >&2; exit 2; }
load_run "$RUN_ARG"
NAME=''
for S in "${STEP_NAMES[@]}"; do [[ $WHICH != "$S" && $WHICH != "${S%%-*}" ]] || NAME=$S; done
[[ -n $NAME ]] || { echo "STOP: unknown step $WHICH; one of: ${STEP_NAMES[*]}" >&2; exit 2; }
NOW=$(date '+%F %T')
[[ ! -f $RUN/steps/$NAME.failed ]] || mv -- "$RUN/steps/$NAME.failed" "$RUN/steps/$NAME.failed.$(date +%Y%m%d-%H%M%S)"
printf 'time=%s how=manual note=%s\n' "$NOW" "$TEXT" > "$RUN/steps/$NAME.done"
LINE="  > step $NAME done by hand ($NOW): $TEXT"
printf '%s\n' "$LINE" | tee -a "$RUN/console.log" >> "$RUN/summary.txt"
printf '%s\nNext:\n  %s\n' "$LINE" "$(step_command "$(next_step "$NAME")")"
