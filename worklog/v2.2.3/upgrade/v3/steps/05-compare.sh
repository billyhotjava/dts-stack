#!/usr/bin/env bash
# Step 05 (read-only): compare the five preservation inventories with the step 03 baseline.
if [[ ${1:-} == -h || ${1:-} == --help ]]; then
 cat <<'HELP'
Usage: bash steps/05-compare.sh --run DIR
Read-only. Captures the screen, user, Keycloak and dependency inventories again and compares them with
the baseline step 03 took before the cleanup; any difference stops here with the comparison in the
run directory. Needs the step 03 inventories (<run>/before). Can be rerun.
HELP
 exit 0
fi
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
RUN_ARG=''
while (( $# )); do
 case "$1" in
 --run) [[ $# -ge 2 ]] || { echo 'STOP: missing value for --run' >&2; exit 2; }; RUN_ARG=$2; shift 2 ;;
 *) echo "STOP: unknown option: $1 (see --help)" >&2; exit 2 ;;
 esac
done
[[ $EUID == 0 ]] || { echo 'STOP: run as root' >&2; exit 2; }
load_run "$RUN_ARG"
require_done 04-prepare
begin_step 'Compare the preservation inventories'
resolve_pg
STAGE=baseline
[[ -f $RUN/before/SHA256SUMS ]] || { echo "STOP: this run has no step 03 inventories ($RUN/before). Run step 03 again with --again, or, if you checked screens and users another way, record this step by hand." >&2; exit 2; }
N=1; AFTER_DIR=$RUN/after; CMP=$RUN/comparison
while [[ -e $AFTER_DIR || -e $CMP ]]; do N=$((N + 1)); AFTER_DIR=$RUN/after-$N; CMP=$RUN/comparison-$N; done
STAGE=inventories; LOGF=$AFTER_DIR.log
bash "$CAPTURE" after "$PG" "$AFTER_DIR" --writes-frozen > "$AFTER_DIR.log" 2>&1
STAGE=preservation-compare; LOGF=$CMP.log
bash "$COMPARE" "$RUN/before" "$AFTER_DIR" "$CMP" > "$CMP.log" 2>&1
printf '[05] Screens, users, identities and dependencies match.\n'
STAGE=done
