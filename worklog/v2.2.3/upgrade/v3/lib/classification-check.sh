#!/usr/bin/env bash
# Screen and catalog classification check after v2.2.3 started; sourced by fix-platform-ingestion.sh,
# steps/ and diagnose.sh. Read-only: two SELECT-only transactions that are rolled back.
#
# v2.2.3 shows a screen to nobody, its creator included, until it has a classification snapshot. After an
# upgrade the analytics service derives one per 06patch screen in the background (one batch a minute),
# and the platform keeps the 06patch classifications of its own objects only when they are migrated.
DTS_CLASSIFY_HOME=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)

# dts_classification_read PG DIR: writes DIR/private/classification-{screens,catalog}.txt; non-zero when
# either cannot be read completely (stderr in DIR/private/classification.stderr).
dts_classification_read() {
 local pg=$1 dir=$2 db part
 : > "$dir/private/classification.stderr"
 for part in screens:dts_analytics catalog:dts_platform; do
  db=${part#*:}; part=${part%%:*}
  timeout 60 docker exec -i "$pg" sh -c 'exec psql -X -q -At -F "|" -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$1"' sh "$db" \
   < "$DTS_CLASSIFY_HOME/sql/$([[ $part == screens ]] && echo screen || echo catalog)-classification-check.sql" \
   > "$dir/private/classification-$part.txt" 2>> "$dir/private/classification.stderr" || return 1
  grep -qx 'Z|classification-check-v1' "$dir/private/classification-$part.txt" || return 1
 done
 # An analytics id alone does not prove that the platform guard would accept the snapshot.
 # Compare both read-only inventories, including upstream freshness; uncertain states fail closed.
 awk -F '|' -v OFS='|' '
  FILENAME == ARGV[1] {
   if ($1 == "C") { state[$2]=$3; snap[$2]=$4; version[$2]=$5; level[$2]=$6; fresh[$2]=$7 }
   next
  }
  $1 == "S" {
   key="screen:" $2; verdict="CURRENT"; reason=""
   if ($4 == "f" || $9 == "") { verdict="MISSING" }
   else if ($11 ~ /^BLOCKED/) { verdict="BLOCKED"; reason=$11 }
   else if (state[key] != "CURRENT" || fresh[key] != "t") {
    verdict="STALE"; reason="platform consumer is missing, pending or has stale upstreams"
   } else if ($9 != snap[key] || $10 != version[key] || $3 != level[key]) {
    verdict="STALE"; reason="analytics snapshot/version/level differs from the platform"
   }
   $12=verdict
   if (verdict != "CURRENT") { $4="f"; if (reason != "") $7=reason }
  }
  { print }
 ' "$dir/private/classification-catalog.txt" "$dir/private/classification-screens.txt" \
  > "$dir/private/classification-checked.txt" || return 1
 mv -- "$dir/private/classification-checked.txt" "$dir/private/classification-screens.txt"
}

# dts_classification_present PG: zero when both databases already have the v2.2.3 classification tables
# (before the v2.2.3 migrations ran, e.g. while diagnosing a halted upgrade, they do not).
dts_classification_present() {
 local db table out
 for db in dts_analytics:analytics_classification_migration_run dts_platform:catalog_classification_migration_run; do
  table=${db#*:}; db=${db%%:*}
  out=$(timeout 30 docker exec -i "$1" sh -c 'exec psql -X -q -At -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$1"' sh "$db" \
   <<< "BEGIN READ ONLY;
SELECT to_regclass('public.$table') IS NOT NULL;
ROLLBACK;" 2>/dev/null) || return 1
  [[ $out == t ]] || return 1
 done
}

# dts_classification_check PG DIR WAIT_SECONDS: waits up to WAIT_SECONDS (polling every
# DTS_CLASSIFY_POLL_SECONDS, default 30) while the background migrations can still make progress, then
# writes DIR/screen-classification.tsv (id, level, CURRENT|LEVEL_06PATCH|MISSING|STALE|BLOCKED, item status, reason, name)
# and prints the verdict; WARN/STOP lines also go to DIR/advisories.txt.
# Optional fourth argument continue-unresolved is only for the upgrade controllers: a FAILED screen
# without a snapshot and with a known unresolved-source configuration error is deferred to its own
# failure inventory. It stays inaccessible. Strict checks (diagnose/recovery) remain the default.
# Returns 0 when checks pass (with explicit configuration exceptions in upgrade mode), 1 when
# system/migration checks are not ready, 2 when the databases cannot be read or arguments are invalid.
dts_classification_check() {
 local pg=$1 dir=$2 wait=$3 policy=${4:-strict} poll=${DTS_CLASSIFY_POLL_SECONDS:-30} end read=no missing status cstatus total floor legacy
 local deferred=0 blocking run_failed=0 screens_ready run_ready
 local screens=$dir/private/classification-screens.txt catalog=$dir/private/classification-catalog.txt line rc=0
 [[ $wait =~ ^[0-9]{1,5}$ && $poll =~ ^[1-9][0-9]{0,3}$ ]] || { echo 'STOP classification: invalid wait' >&2; return 2; }
 case "$policy" in strict|continue-unresolved) ;; *) echo 'STOP classification: invalid screen failure policy'; return 2 ;; esac
 mkdir -p "$dir/private"
 : > "$dir/screen-classification-failures.tsv"
 end=$((SECONDS + wait))
 while :; do
  if dts_classification_read "$pg" "$dir"; then
   read=yes
   missing=$(awk -F '|' '$1 == "S" && $4 == "f"' "$screens" | wc -l)
   status=$(awk -F '|' '$1 == "R" { print $2 }' "$screens")
   cstatus=$(awk -F '|' '$1 == "P" { print $2 }' "$catalog")
   legacy=$(awk -F '|' '$1 == "L" { n += $3 } END { print n+0 }' "$catalog")
   deferred=0
   run_failed=$(awk -F '|' '$1 == "R" { print $5+0 }' "$screens")
   if [[ $policy == continue-unresolved && $status == FAILED ]]; then
    # Allow only this per-screen input failure. Generic contract/network errors, stale snapshots,
    # invalid evidence and failures in other consumer types must not become upgrade successes.
    deferred=$(awk -F '|' '$1 == "S" && $12 == "MISSING" && $6 == "FAILED" &&
      $7 ~ /^Screen contains data sources without classification identity:/ { n++ } END { print n+0 }' "$screens")
   fi
   blocking=$((missing - deferred))
   run_ready=yes
   if [[ $policy == continue-unresolved ]]; then
    case "$status" in
     none|APPLY_COMPLETE) ;;
     FAILED) ((deferred > 0 && run_failed == deferred)) || run_ready=no ;;
     *) run_ready=no ;;
    esac
   fi
   screens_ready=no
   if ((blocking == 0)) && [[ $run_ready == yes ]]; then screens_ready=yes; fi
   [[ $status != PAUSED ]] || break
   if [[ $policy == continue-unresolved ]]; then
    case "$status" in
     none|DRY_RUN_RUNNING|DRY_RUN_COMPLETE|APPLY_RUNNING|APPLY_COMPLETE|FAILED) ;;
     *) break ;;
    esac
   fi
   # Retry startup/system failures while other work can progress; known screen configuration
   # exceptions do not consume the wait budget once catalog migration has completed.
   case "$cstatus" in
    APPLY_COMPLETE|RECONCILIATION_FAILED) [[ $screens_ready == yes ]] && break ;;
    none) [[ $screens_ready == yes ]] && ((legacy == 0)) && break ;;
    DRY_RUN_RUNNING|DRY_RUN_COMPLETE|APPLY_RUNNING) : ;;
    *) break ;; # PAUSED/FAILED/unknown require an operator; none is accepted only with no old levels.
   esac
  else
   read=no
  fi
  (( SECONDS + poll <= end )) || break
  # A FAILED screen migration is retried by analytics every minute; while the services start it mostly
  # means the platform was not reachable yet. Say so, so the operator does not read it as a failed upgrade.
  local shown=${status:-unreadable} why
  if [[ $read == yes && $status == FAILED ]]; then
   why=$(awk -F '|' '$1 == "R" { print $6 }' "$screens")
   case $why in
   *ResourceAccessException*|*'I/O error'*|*'Connection refused'*|*'connect timed out'*) why='platform not reachable yet' ;;
   *) why=${why:0:100} ;;
   esac
   shown="retrying every minute after a failed batch (${why:-no reason recorded})"
  fi
  if ((deferred)); then
   shown="$deferred screen configuration failure(s) deferred; waiting for remaining work"
  fi
  printf '  ... screen classification: %s screen(s) without a snapshot, screen migration %s, catalog migration %s; next look in %ss\n' \
   "${missing:-?}" "$shown" "${cstatus:-unreadable}" "$poll"
  sleep "$poll"
 done
 if [[ $read == no ]]; then
  printf 'STOP classification: cannot read the screen/catalog classification state (v2.2.3 tables missing or PG busy); see %s/private/classification.stderr.\n' "$dir" | tee -a "$dir/advisories.txt"
  return 2
 fi
 awk -F '|' -v OFS='\t' '$1 == "S" {
   state = ($12 == "CURRENT") ? (($5 == "t") ? "LEVEL_06PATCH" : "CURRENT") : $12
   if (state == "") state = "MISSING"
   reason = $7; if (state == "MISSING" && reason == "") reason = ($6 == "-") ? "screen migration has not processed it yet" : $6
   print $2, $3, state, $6, reason, $8 }' "$screens" > "$dir/screen-classification.tsv"
 total=$(wc -l < "$dir/screen-classification.tsv")
 floor=$(awk -F '\t' '$3 == "LEVEL_06PATCH"' "$dir/screen-classification.tsv" | wc -l)
 if ((deferred)); then
  awk -F '\t' '$3 == "MISSING" && $4 == "FAILED" &&
    $5 ~ /^Screen contains data sources without classification identity:/' "$dir/screen-classification.tsv" \
    > "$dir/screen-classification-failures.tsv"
  printf 'WARN classification: %s screen(s) with unresolved source configuration deferred for individual repair; these screens stay unavailable. See %s/screen-classification-failures.tsv.\n' \
   "$deferred" "$dir" | tee -a "$dir/advisories.txt"
  printf 'classification: %s of %s screen(s) ready; %s deferred for individual repair.\n' "$((total - missing))" "$total" "$deferred"
  awk -F '\t' '{ if (++n <= 20) printf "  deferred screen %s %s (%s): %s\n", $1, $6, $2, $5 } END { if (n > 20) printf "  ... and %d more\n", n - 20 }' "$dir/screen-classification-failures.tsv"
 fi
 if [[ $status == PAUSED ]]; then
  rc=1
  printf 'STOP classification: the screen migration is PAUSED; resume it before completing the upgrade.\n' | tee -a "$dir/advisories.txt"
 fi
 if [[ $policy == continue-unresolved ]]; then
  case "$status" in
   none|APPLY_COMPLETE|PAUSED) ;;
   FAILED)
    if ((deferred == 0 || run_failed != deferred)); then
     rc=1
     printf 'STOP classification: the screen/consumer migration FAILED outside recognized per-screen configuration exceptions.\n' | tee -a "$dir/advisories.txt"
    fi ;;
   *)
    rc=1
    printf 'STOP classification: the screen migration is not complete (status=%s).\n' "$status" | tee -a "$dir/advisories.txt" ;;
  esac
 fi
 if ((missing > deferred)); then
  rc=1
  printf 'STOP classification: %s of %s screen(s) have no current classification snapshot; v2.2.3 blocks their consumption (screen migration %s). See %s/screen-classification.tsv.\n' \
   "$missing" "$total" "$status" "$dir" | tee -a "$dir/advisories.txt"
  awk -F '\t' '$3 != "CURRENT" && $3 != "LEVEL_06PATCH" { if (++n <= 20) printf "  screen %s %s (%s): %s\n", $1, $6, $2, $5 } END { if (n > 20) printf "  ... and %d more\n", n - 20 }' "$dir/screen-classification.tsv"
  if grep -Eq 'classification is missing|SOURCE_MISSING' "$dir/screen-classification.tsv"; then
   printf '  cause: the warehouse tables these screens read have no classification on the platform, and this build derives screen snapshots only from them. Upgrade to a build that falls back to the 06patch screen level (sprint107 F2/T09); do not edit the databases by hand.\n'
  fi
 elif ((total && missing == 0)); then
  printf 'classification: all %s screen(s) have a classification snapshot.\n' "$total"
 fi
 if ((floor)); then
  printf 'WARN classification: %s screen(s) kept their 06patch level because the tables they read have no classification yet; their snapshots are current and access still follows existing permissions. Classify those tables on the platform later; the screens are then recomputed and never lowered.\n' "$floor" | tee -a "$dir/advisories.txt"
 fi
 local blocked failed lowered perr
 IFS='|' read -r _ cstatus _ _ blocked _ failed lowered perr <<< "$(grep '^P|' "$catalog")"
 case "$cstatus" in
 none)
  line=$(awk -F '|' '$1 == "L" && $3 > 0 { s = s sep $2 " " $3; sep = ", " } END { print s }' "$catalog")
  if [[ -n $line ]]; then
   rc=1
   printf 'STOP classification: the platform has not migrated its 06patch classifications (%s); wait for its automatic migration or check the platform logs.\n' "$line" | tee -a "$dir/advisories.txt"
  fi ;;
 FAILED)
  rc=1
  printf 'STOP classification: the platform legacy classification migration FAILED: %s\n' "$perr" | tee -a "$dir/advisories.txt" ;;
 APPLY_COMPLETE|RECONCILIATION_FAILED) ;;
 *)
  rc=1
  printf 'STOP classification: platform legacy classification migration is not complete (status=%s); wait or resume it before completing the upgrade.\n' "$cstatus" | tee -a "$dir/advisories.txt" ;;
 esac
  if ((failed > 0)); then
   rc=1
   printf 'STOP classification: the platform legacy classification migration has %s failed item(s): %s\n' "$failed" "$perr" | tee -a "$dir/advisories.txt"
  fi
  if ((lowered > 0)); then
   rc=1
   printf 'STOP classification: the platform legacy classification migration found %s object(s) whose new classification is missing or lower than in 06patch; see its reconciliation (GET /api/catalog/classification-migrations/<run>/reconciliation).\n' "$lowered" | tee -a "$dir/advisories.txt"
  fi
  ((blocked == 0)) || printf 'WARN classification: %s platform object(s) have no trustworthy 06patch classification to migrate (BLOCKED); classify them on the platform.\n' "$blocked" | tee -a "$dir/advisories.txt"
 return "$rc"
}
