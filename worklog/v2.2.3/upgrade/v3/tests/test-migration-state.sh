#!/usr/bin/env bash
# Pure Bash protocol/classification tests. No Docker, network or database calls.
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
source "$HERE/lib/migration-state.sh"
FREE=$'L|100|last|\nZ|probe-complete-v2'
HELD=$'L|100|last|old-host (172.28.0.99) since 2026-10-20 12:00:00\nH|1|old-host (172.28.0.99)|2026-10-20 12:00:00'
N=0
for CASE in free stale waiter active mixed ordinary idle_holder malformed partial null_holder local_client; do
 P=$FREE; EXPECT=FREE
 case "$CASE" in
 stale) P=$HELD$'\nZ|probe-complete-v2'; EXPECT=STALE ;;
 waiter) P=$HELD$'\nS|42|active|-|0|SELECT LOCKED FROM public.databasechangeloglock WHERE ID=1\nC|172.28.0.11|JDBC|3|1|0|0\nZ|probe-complete-v2'; EXPECT=WAITING ;;
 active) P=$HELD$'\nS|42|active|Lock:relation|30|CREATE INDEX CONCURRENTLY ux ON t(id)\nZ|probe-complete-v2'; EXPECT=ACTIVE ;;
 mixed) P=$HELD$'\nS|42|active|-|0|SELECT LOCKED FROM public.databasechangeloglock\nS|43|active|IO:DataFileRead|30|ALTER TABLE t ADD COLUMN x int\nZ|probe-complete-v2'; EXPECT=ACTIVE ;;
 ordinary) P=$HELD$'\nS|42|active|-|0|SELECT 1\nZ|probe-complete-v2'; EXPECT=UNKNOWN ;;
 idle_holder) P=$HELD$'\nC|172.28.0.99|JDBC|3|0|0|0\nZ|probe-complete-v2'; EXPECT=UNKNOWN ;;
 malformed) P='garbled SQL output'; EXPECT=UNKNOWN ;;
 partial) P='L|100|last|'; EXPECT=UNKNOWN ;;
 null_holder) P=$'L|100|last|\nH|1||\nZ|probe-complete-v2'; EXPECT=UNKNOWN ;;
 local_client) P=$HELD$'\nC|local|psql|1|0|1|90\nZ|probe-complete-v2'; EXPECT=UNKNOWN ;;
 esac
 ACTUAL=$(dts_lock_state "$P")
 [[ $ACTUAL == "$EXPECT" ]] || { printf 'FAIL %s: expected %s, got %s\n' "$CASE" "$EXPECT" "$ACTUAL" >&2; exit 1; }
 N=$((N+1))
done
printf 'PASS %s migration-state cases; pure Bash, no Docker or database calls.\n' "$N"
