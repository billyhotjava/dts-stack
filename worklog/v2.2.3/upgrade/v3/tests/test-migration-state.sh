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
# Waiter proof: samples "<n>|<probe line>" of one container's addresses (see dts_waiter_verdict).
H1='H|1|c0ffee000001 (172.28.0.17)|2026-10-21 09:00:00'
POOL="Q|4301|172.28.0.17|idle|900.000|SET application_name = 'PostgreSQL JDBC Driver'"
# sample N [extra lines...]: one probe of a container whose lock poll session last started at $T_N
sample() { local n=$1; shift; printf '%s|%s\n' "$n" 'L|100|last|c0ffee000001 (172.28.0.17) since 2026-10-21 09:00:00' "$n" "$H1" "$n" "$POOL"; for x in "$@"; do printf '%s|%s\n' "$n" "$x"; done; printf '%s|Z|probe-complete-v2\n' "$n"; }
poll() { printf 'Q|4300|172.28.0.17|idle|%s|ROLLBACK' "$1"; }
for CASE in proven select_then_rollback too_few fast busy_sql busy_idle catalog keepalive progress changed released; do
 case "$CASE" in
 proven) IN=$(sample 1 "$(poll 1000.010)"; sample 2 "$(poll 1000.010)"; sample 3 "$(poll 1010.012)"; sample 4 "$(poll 1020.011)"); EXPECT=PROVEN ;;
 # The poll caught running: SELECT, then its ROLLBACK milliseconds later, both one poll.
 select_then_rollback) IN=$(sample 1 'S|4300|active|-|0|SELECT LOCKED FROM public.databasechangeloglock WHERE ID=1' 'Q|4300|172.28.0.17|active|1000.001|SELECT LOCKED FROM public.databasechangeloglock WHERE ID=1'
   sample 2 "$(poll 1000.004)"; sample 3 "$(poll 1010.002)"; sample 4 "$(poll 1020.003)"); EXPECT=PROVEN ;;
 too_few) IN=$(sample 1 "$(poll 1000)"; sample 2 "$(poll 1010)"); EXPECT=UNDECIDED ;;
 fast) IN=$(sample 1 "$(poll 1000)"; sample 2 "$(poll 1003)"; sample 3 "$(poll 1013)"; sample 4 "$(poll 1023)"); EXPECT=UNDECIDED ;;
 busy_sql) IN=$(sample 1 "$(poll 1000)"; sample 2 'S|4302|active|-|40|UPDATE public.ingestion_task SET x = 1' "$(poll 1010)"); EXPECT=BUSY ;;
 busy_idle) IN=$(sample 1 'Q|4302|172.28.0.17|idle|1001.000|INSERT INTO public.t VALUES (1)'; sample 2 'Q|4302|172.28.0.17|idle|1004.500|INSERT INTO public.t VALUES (2)'); EXPECT=BUSY ;;
 catalog) IN=$(sample 1 "$(poll 1000)" 'S|4300|active|-|0|SELECT c.relname FROM pg_catalog.pg_class c WHERE c.relname = $1'; sample 2 "$(poll 1010)"; sample 3 "$(poll 1020)"); EXPECT=PROVEN ;;
 keepalive) IN=$(sample 1 "$(poll 1000)" 'Q|4303|172.28.0.17|idle|990.000|'; sample 2 "$(poll 1010)" 'Q|4303|172.28.0.17|idle|1005.000|'; sample 3 "$(poll 1020)"); EXPECT=PROVEN ;;
 progress) IN=$(sample 1 "$(poll 1000)"; sample 2 "$(poll 1010)" | sed 's/L|100|/L|101|/'); EXPECT=BUSY ;;
 changed) IN=$(sample 1 "$(poll 1000)"; sample 2 "$(poll 1010)" | sed 's/^2|H|1|c0ffee000001 (172.28.0.17)|.*/2|H|1|c0ffee000001 (172.28.0.17)|2026-10-21 09:10:00/'); EXPECT=CHANGED ;;
 released) IN=$(sample 1 "$(poll 1000)"; sample 2 "$(poll 1010)" | grep -v '^2|H|'); EXPECT=CHANGED ;;
 esac
 ACTUAL=$(dts_waiter_verdict <<< "$IN" || true)
 [[ ${ACTUAL%%|*} == "$EXPECT" ]] || { printf 'FAIL waiter %s: expected %s, got %s\n' "$CASE" "$EXPECT" "$ACTUAL" >&2; exit 1; }
 N=$((N+1))
done
# Progress while a service starts: work that is not the lock poll and not waiting on a lock.
dts_migration_busy $'S|4302|idle in transaction|Client:ClientRead|3|UPDATE public.t SET x = 1' || { echo 'FAIL busy: a transaction between statements is work' >&2; exit 1; }
! dts_migration_busy $'S|4300|active|-|0|SELECT LOCKED FROM public.databasechangeloglock WHERE ID=1' || { echo 'FAIL busy: the lock poll is no progress' >&2; exit 1; }
! dts_migration_busy $'S|4304|active|Lock:relation|90|ALTER TABLE t ADD COLUMN x int' || { echo 'FAIL busy: waiting on a lock is no progress' >&2; exit 1; }
N=$((N+3))
printf 'PASS %s migration-state cases; pure Bash, no Docker or database calls.\n' "$N"
