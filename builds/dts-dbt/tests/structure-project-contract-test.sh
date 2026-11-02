#!/usr/bin/env bash
# Managed wrapper contract: run-empty refuses old/tampered projects before invoking dbt.
# Uses the existing declared runtime image with fake dbt/verifier; no database, API, pull or build.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
# shellcheck disable=SC1091
source "$REPO_ROOT/imgversion.conf"
docker image inspect "$IMAGE_DBT" >/dev/null
WORK="$(mktemp -d /var/tmp/dts-structure-project-contract.XXXXXX)"
chmod 0755 "$WORK"
trap 'printf "structure-project-contract artifacts=%s\n" "$WORK"' EXIT
mkdir -p "$WORK/projects/.dts-scoped-runs" "$WORK/profiles" "$WORK/bin" "$WORK/evidence"
RUN_ID=11111111-1111-4111-8111-111111111111
mkdir "$WORK/profiles/$RUN_ID"
printf "qa:\n  target: qa\n  outputs: {}\n" > "$WORK/profiles/$RUN_ID/profiles.yml"
cat > "$WORK/bin/dbt" <<'SH'
#!/bin/sh
set -eu
printf '%s\n' "$@" > /qa/evidence/dbt.args
SH
cat > "$WORK/bin/verify-dbt-runtime" <<'SH'
#!/bin/sh
set -eu
printf '%s\n' "$@" > /qa/evidence/verifier.args
SH
chmod -R a+rX "$WORK"
chmod 0755 "$WORK/bin/dbt" "$WORK/bin/verify-dbt-runtime"
checks=0
failures=0
LAST_STATUS=0
LAST_LOG=""
BUNDLE=""
PROJECT=""

check_eq() {
  checks=$((checks + 1))
  if [ "$2" = "$3" ]; then
    printf '  PASS %s: %s\n' "$1" "$3"
  else
    printf '  FAIL %s: expected=%s actual=%s\n' "$1" "$2" "$3"
    failures=$((failures + 1))
  fi
}

prepare_project() {
  local label="$1" proof="$2" draft="$WORK/draft-$1"
  mkdir -p "$draft/models"
  printf "name: structure_contract\nversion: '1.0'\nconfig-version: 2\nprofile: qa\n" > "$draft/dbt_project.yml"
  printf '%s\n' "-- fixture: $label" "{{ config(materialized='table') }}" 'select 1 as id' > "$draft/models/main.sql"
  case "$proof" in
    absent) ;;
    valid)
      cat >> "$draft/dbt_project.yml" <<'YAML'
vars:
  dts_structure_build:
    purpose: STRUCTURE_BUILD
    schemaVersion: 1
    mode: CREATE_ONLY
YAML
      ;;
    obsolete)
      cat >> "$draft/dbt_project.yml" <<'YAML'
vars:
  dts_structure_build:
    purpose: STRUCTURE_BUILD
    schemaVersion: 0
    mode: CREATE_ONLY
YAML
      ;;
    wrong-purpose)
      cat >> "$draft/dbt_project.yml" <<'YAML'
vars:
  dts_structure_build:
    purpose: RELEASE_BUILD
    schemaVersion: 1
    mode: CREATE_ONLY
YAML
      ;;
    *) echo "unsupported fixture proof: $proof" >&2; exit 2 ;;
  esac
  # Same digest wire format as DbtScopedProjectService, including Java String path ordering.
  BUNDLE="$(python3 - "$draft" <<'PY'
import hashlib
import sys
from pathlib import Path

root = Path(sys.argv[1])
files = [path for path in root.rglob("*") if path.is_file()
         and path.name != ".dts-active" and path.relative_to(root).parts[0] not in ("target", "logs")]
digest = hashlib.sha256()
for path in sorted(files, key=lambda item: item.relative_to(root).as_posix().encode("utf-16-be")):
    digest.update(path.relative_to(root).as_posix().encode("utf-8"))
    digest.update(b"\0")
    digest.update(path.read_bytes())
    digest.update(b"\0")
print(digest.hexdigest())
PY
)"
  PROJECT="$WORK/projects/.dts-scoped-runs/candidate-$BUNDLE"
  mv "$draft" "$PROJECT"
}

run_wrapper() {
  local label="$1" action="$2"
  LAST_LOG="$WORK/$label.log"
  rm -f "$WORK/evidence/dbt.args" "$WORK/evidence/verifier.args"
  if docker run --rm --network none --user 0:0 --security-opt seccomp=unconfined \
    -e PATH=/qa/bin:/usr/local/bin:/usr/bin:/bin \
    -v "$REPO_ROOT/services/dts-dbt/run-model-build.sh":/qa/run-model-build.sh:ro \
    -v "$WORK/projects":/opt/dbt:rw \
    -v "$WORK/profiles":/run/dts-dbt-runtime:ro \
    -v "$WORK/bin":/qa/bin:ro \
    -v "$WORK/bin/verify-dbt-runtime":/usr/local/bin/verify-dbt-runtime:ro \
    -v "$WORK/evidence":/qa/evidence:rw \
    --entrypoint /bin/sh "$IMAGE_DBT" /qa/run-model-build.sh \
    "$action" "$RUN_ID" "$BUNDLE" qa main /run/dts-dbt-runtime > "$LAST_LOG" 2>&1; then
    LAST_STATUS=0
  else
    LAST_STATUS=$?
  fi
}

assert_blocked() {
  local label="$1" code="$2" found=false called=false verified=false
  check_eq "$label exit" 64 "$LAST_STATUS"
  grep -Fq "$code" "$LAST_LOG" && found=true || true
  [ ! -e "$WORK/evidence/dbt.args" ] || called=true
  [ ! -e "$WORK/evidence/verifier.args" ] || verified=true
  check_eq "$label diagnostic" true "$found"
  check_eq "$label dbt not invoked" false "$called"
  check_eq "$label verifier not invoked" false "$verified"
}

prepare_project legacy-no-proof absent
run_wrapper legacy-no-proof run-empty
assert_blocked 'legacy structure project without proof' MODEL_STRUCTURE_PROJECT_OBSOLETE

prepare_project legacy-proof-version obsolete
run_wrapper legacy-proof-version run-empty
assert_blocked 'obsolete structure proof version' MODEL_STRUCTURE_PROJECT_OBSOLETE

prepare_project wrong-purpose wrong-purpose
run_wrapper wrong-purpose run-empty
assert_blocked 'correct hash with wrong purpose' MODEL_STRUCTURE_PROJECT_OBSOLETE

prepare_project valid valid
# Runtime outputs and active markers do not change immutable bundle identity.
mkdir -p "$PROJECT/target" "$PROJECT/logs" "$PROJECT/models/nested"
printf '{}\n' > "$PROJECT/target/manifest.json"
printf 'runtime output\n' > "$PROJECT/logs/dbt.log"
touch "$PROJECT/.dts-active" "$PROJECT/models/nested/.dts-active"
run_wrapper valid run-empty
check_eq 'valid structure project succeeds' 0 "$LAST_STATUS"
actual="$(head -n 1 "$WORK/evidence/dbt.args")"
check_eq 'valid structure project invokes dbt run' run "$actual"
has_empty=false
has_refresh=false
grep -Fxq -- --empty "$WORK/evidence/dbt.args" && has_empty=true || true
grep -Fxq -- --full-refresh "$WORK/evidence/dbt.args" && has_refresh=true || true
check_eq 'valid structure run keeps empty flag' true "$has_empty"
check_eq 'valid structure run keeps full-refresh flag' true "$has_refresh"

prepare_project tampered-purpose valid
sed -i 's/purpose: STRUCTURE_BUILD/purpose: RELEASE_BUILD/' "$PROJECT/dbt_project.yml"
run_wrapper tampered-purpose run-empty
assert_blocked 'purpose changed after bundle creation' MATERIALIZATION_BUNDLE_CONFLICT

prepare_project tampered-sql valid
printf 'union all select 2 as id\n' >> "$PROJECT/models/main.sql"
run_wrapper tampered-sql run-empty
assert_blocked 'SQL changed after bundle creation' MATERIALIZATION_BUNDLE_CONFLICT

prepare_project ordinary-legacy absent
run_wrapper ordinary-legacy build
check_eq 'ordinary legacy data project succeeds' 0 "$LAST_STATUS"
actual="$(head -n 1 "$WORK/evidence/dbt.args")"
check_eq 'ordinary legacy data project invokes dbt build' build "$actual"

printf 'structure-project-contract checks=%s failures=%s artifacts=%s\n' "$checks" "$failures" "$WORK"
[ "$failures" -eq 0 ]
