#!/usr/bin/env bash
# Step 10: Airflow stays stopped by default; resume what ran before step 02 when asked. Finishes the run.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/10-airflow.sh --run DIR [--resume-airflow|--hold-airflow]
Finishes the run (COMPLETE, SHA256SUMS, PASS). Airflow follows the choice made in step 01 (hold by
default): held, it stays stopped so old DAGs cannot run before the screens and users are accepted.
After the acceptance, run this step again with --resume-airflow to start only the Airflow services
that ran before step 02 and wait until they are ready. DAG pause flags are not changed.
HELP
 exit 0
fi
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
RUN_ARG=''; CHOICE=''
while (( $# )); do
 case "$1" in
 --run) [[ $# -ge 2 ]] || { echo 'STOP: missing value for --run' >&2; exit 2; }; RUN_ARG=$2; shift 2 ;;
 --resume-airflow) CHOICE=no; shift ;;
 --hold-airflow) CHOICE=yes; shift ;;
 *) echo "STOP: unknown option: $1 (see --help)" >&2; exit 2 ;;
 esac
done
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
load_run "$RUN_ARG"
HOLD_AIRFLOW=${CHOICE:-$HOLD_AIRFLOW}
require_done 09-dependents
begin_step 'Airflow and the end of the run' changes
resolve_pg
STAGE=resume-airflow; LOGF=$RUN/airflow.start.log
: > "$RUN/airflow.tsv"
mapfile -t HELD < <(grep -v '^#' "$RUN/held-services.txt" 2>/dev/null || true)
if ((${#HELD[@]})) && [[ $HOLD_AIRFLOW == no ]]; then
 printf '[10] Resume the Airflow services that were running; DAG pause flags unchanged.\n'
 (cd "$TARGET"; "${COMPOSE[@]}" start "${HELD[@]}") >> "$RUN/airflow.start.log" 2>&1
 for SERVICE in "${HELD[@]}"; do
  STATE=$(wait_ready "$SERVICE") || { echo "STOP: Airflow service $SERVICE is not ready ($STATE); see $RUN/airflow.start.log" >&2; exit 1; }
  printf '%s\tresumed\n' "$SERVICE" >> "$RUN/airflow.tsv"
  note "$SERVICE resumed"
 done
else
 REASON='none was running'; [[ $HOLD_AIRFLOW == no ]] || REASON='default hold; run this step again with --resume-airflow after the acceptance'
 printf '[10] Airflow not resumed (%s).\n' "$REASON"
 for SERVICE in "${HELD[@]}"; do printf '%s\theld\n' "$SERVICE" >> "$RUN/airflow.tsv"; done
fi
STAGE=complete
(cd "$RUN"; sha256sum run.meta scripts.sha256 images.tsv depends-on.tsv airflow.tsv $(for F in migrations.tsv runtime.tsv dependents.tsv backup.sha256; do [[ ! -f $F ]] || echo "$F"; done) > SHA256SUMS)
printf 'complete\n' > "$RUN/COMPLETE"
MANUAL=$( { grep -l 'how=manual' "$RUN"/steps/*.done 2>/dev/null || true; } | xargs -r -n1 basename | sed 's/\.done$//' | xargs)
[[ -z $MANUAL ]] || note "steps done by hand: $MANUAL (see steps/*.done)"
note "result: PASS"
printf 'PASS: platform and ingestion healthy; retirement migrations executed. Evidence: %s (summary.txt has the > lines)\n' "$RUN"
if grep -q $'\theld$' "$RUN/airflow.tsv"; then
 printf 'Airflow remains stopped (default). After the acceptance, start what ran before:\n  bash %s/10-airflow.sh --run %s --resume-airflow\n' "$STEPS_DIR" "$RUN"
fi
printf 'Browser validation of original screens, queries, resources and user permissions is still required.\n'
STAGE=done
