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
# writes DIR/screen-classification.tsv (id, level, CURRENT|LEVEL_06PATCH|MISSING, item status, reason, name)
# and prints the verdict; WARN/STOP lines also go to DIR/advisories.txt.
# Returns 0 when every screen has a snapshot (WARN lines may remain), 1 when a screen has none or the
# catalog migration failed, 2 when the check cannot read the databases.
dts_classification_check() {
 local pg=$1 dir=$2 wait=$3 poll=${DTS_CLASSIFY_POLL_SECONDS:-30} end read=no missing status cstatus total floor
 local screens=$dir/private/classification-screens.txt catalog=$dir/private/classification-catalog.txt line rc=0
 [[ $wait =~ ^[0-9]{1,5}$ && $poll =~ ^[1-9][0-9]{0,3}$ ]] || { echo 'STOP classification: invalid wait' >&2; return 2; }
 mkdir -p "$dir/private"
 end=$((SECONDS + wait))
 while :; do
  if dts_classification_read "$pg" "$dir"; then
   read=yes
   missing=$(awk -F '|' '$1 == "S" && $4 == "f"' "$screens" | wc -l)
   status=$(awk -F '|' '$1 == "R" { print $2 }' "$screens")
   cstatus=$(awk -F '|' '$1 == "P" { print $2 }' "$catalog")
   # Done once every screen has one; the v2.2.3 workers retry nothing after FAILED/complete/paused.
   if ((missing == 0)) && [[ $cstatus != DRY_RUN_COMPLETE && $cstatus != APPLY_RUNNING && $cstatus != DRY_RUN_RUNNING ]]; then break; fi
   if ((missing)) && [[ $status == FAILED || $status == APPLY_COMPLETE || $status == PAUSED ]]; then break; fi
  else
   read=no
  fi
  (( SECONDS + poll <= end )) || break
  printf '  ... screen classification: %s screen(s) without a snapshot, screen migration %s, catalog migration %s; next look in %ss\n' \
   "${missing:-?}" "${status:-unreadable}" "${cstatus:-unreadable}" "$poll"
  sleep "$poll"
 done
 if [[ $read == no ]]; then
  printf 'STOP classification: cannot read the screen/catalog classification state (v2.2.3 tables missing or PG busy); see %s/private/classification.stderr.\n' "$dir" | tee -a "$dir/advisories.txt"
  return 2
 fi
 awk -F '|' -v OFS='\t' '$1 == "S" {
   state = ($4 == "f") ? "MISSING" : (($5 == "t") ? "LEVEL_06PATCH" : "CURRENT")
   reason = $7; if (state == "MISSING" && reason == "") reason = ($6 == "-") ? "screen migration has not processed it yet" : $6
   print $2, $3, state, $6, reason, $8 }' "$screens" > "$dir/screen-classification.tsv"
 total=$(wc -l < "$dir/screen-classification.tsv")
 floor=$(awk -F '\t' '$3 == "LEVEL_06PATCH"' "$dir/screen-classification.tsv" | wc -l)
 if ((missing)); then
  rc=1
  printf 'STOP classification: %s of %s screen(s) have no classification snapshot; v2.2.3 hides them from everyone, their creators included (screen migration %s). See %s/screen-classification.tsv.\n' \
   "$missing" "$total" "$status" "$dir" | tee -a "$dir/advisories.txt"
  awk -F '\t' '$3 == "MISSING" { if (++n <= 20) printf "  screen %s %s (%s): %s\n", $1, $6, $2, $5 } END { if (n > 20) printf "  ... and %d more\n", n - 20 }' "$dir/screen-classification.tsv"
  if grep -Eq 'classification is missing|contract call failed|SOURCE_MISSING' "$dir/screen-classification.tsv"; then
   printf '  cause: the warehouse tables these screens read have no classification on the platform, and this build derives screen snapshots only from them. Upgrade to a build that falls back to the 06patch screen level (sprint107 F2/T09); do not edit the databases by hand.\n'
  fi
 elif ((total)); then
  printf 'classification: all %s screen(s) have a classification snapshot.\n' "$total"
 fi
 if ((floor)); then
  printf 'WARN classification: %s screen(s) kept their 06patch level because the tables they read have no classification yet; they are visible. Classify those tables on the platform later; the screens are then recomputed and never lowered.\n' "$floor" | tee -a "$dir/advisories.txt"
 fi
 local blocked failed mismatches perr
 IFS='|' read -r _ cstatus _ _ blocked _ failed mismatches perr <<< "$(grep '^P|' "$catalog")"
 case "$cstatus" in
 none)
  line=$(awk -F '|' '$1 == "L" && $3 > 0 { s = s sep $2 " " $3; sep = ", " } END { print s }' "$catalog")
  [[ -z $line ]] || printf 'WARN classification: the platform has not migrated its 06patch classifications (%s); this build has no automatic migration (sprint107 F2/T10).\n' "$line" | tee -a "$dir/advisories.txt" ;;
 FAILED)
  rc=1
  printf 'STOP classification: the platform legacy classification migration FAILED: %s\n' "$perr" | tee -a "$dir/advisories.txt" ;;
 *)
  if ((failed > 0)); then
   rc=1
   printf 'STOP classification: the platform legacy classification migration has %s failed item(s): %s\n' "$failed" "$perr" | tee -a "$dir/advisories.txt"
  fi
  if [[ $cstatus == RECONCILIATION_FAILED ]] && ((mismatches > blocked)); then
   rc=1
   printf 'STOP classification: the platform legacy classification migration found %s object(s) whose new classification is missing or lower than in 06patch; see its reconciliation (GET /api/catalog/classification-migrations/<run>/reconciliation).\n' "$((mismatches - blocked))" | tee -a "$dir/advisories.txt"
  fi
  ((blocked == 0)) || printf 'WARN classification: %s platform object(s) have no trustworthy 06patch classification to migrate (BLOCKED); classify them on the platform.\n' "$blocked" | tee -a "$dir/advisories.txt" ;;
 esac
 return "$rc"
}
