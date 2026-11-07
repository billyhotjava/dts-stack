#!/usr/bin/env bash
# Host-only safety checks: no real Docker daemon or host Python/JQ is used.
set -euo pipefail

SCRIPT_ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
SCRIPT="$SCRIPT_ROOT/bin/dts-dbt-diagnose.sh"
BASH_BIN=$(command -v bash)
TEST_TMP=$(mktemp -d)
trap 'rm -rf "$TEST_TMP"' EXIT
TEST_PASSED=0
TEST_SECRET=DIAG_PRIVATE_VALUE_MUST_NOT_APPEAR_2847
export DIAG_TEST_SECRET="$TEST_SECRET"
export DIAG_TEST_DOCKER_CALLS="$TEST_TMP/docker.calls"
export DIAG_TEST_HOST_INTERPRETER_CALLS="$TEST_TMP/interpreter.calls"
mkdir -p "$TEST_TMP/mock-bin" "$TEST_TMP/no-docker-bin" "$TEST_TMP/stack"

fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }
passed() { TEST_PASSED=$((TEST_PASSED + 1)); printf 'PASS: %s\n' "$*"; }
assert_no_secret() {
    local output
    for output in "$@"; do
        [[ ! -f "$output" ]] || ! grep -Fq "$TEST_SECRET" "$output" || fail "private value leaked to $output"
    done
}
run_diagnostic() {
    local executable_path=$1
    shift
    set +e
    PATH="$executable_path" "$BASH_BIN" "$SCRIPT" "$@" > "$TEST_TMP/stdout" 2> "$TEST_TMP/stderr"
    RESULT=$?
    set -e
}
assert_private_log() {
    [[ -f "$1" && ! -L "$1" ]] || fail "expected a regular diagnostic log"
    [[ $(stat -c %a "$1") == 600 ]] || fail "diagnostic log must have permissions 0600"
}

[[ -f "$SCRIPT" ]] || fail "missing $SCRIPT"
"$BASH_BIN" -n "$SCRIPT"
passed syntax

cat > "$TEST_TMP/mock-bin/docker" <<'MOCK'
#!/bin/bash
printf '%s' called >> "$DIAG_TEST_DOCKER_CALLS"
printf '%s' "$DIAG_TEST_SECRET" >&2
exit 42
MOCK
cat > "$TEST_TMP/mock-bin/python" <<'MOCK'
#!/bin/bash
printf '%s' 'host interpreter called' >> "$DIAG_TEST_HOST_INTERPRETER_CALLS"
printf '%s' "$DIAG_TEST_SECRET" >&2
exit 91
MOCK
chmod +x "$TEST_TMP/mock-bin/docker" "$TEST_TMP/mock-bin/python"
for interpreter in python3 jq; do ln -s python "$TEST_TMP/mock-bin/$interpreter"; done
MOCK_PATH="$TEST_TMP/mock-bin:$PATH"

run_diagnostic "$MOCK_PATH" --help --output "$TEST_TMP/help.log"
[[ $RESULT == 0 ]] || fail "--help returned $RESULT"
[[ ! -e "$TEST_TMP/help.log" && ! -e "$DIAG_TEST_DOCKER_CALLS" ]] || fail "--help performed diagnostic work"
passed help

for invalid_case in job-zero job-nonnumeric timeout-zero timeout-high timeout-nonnumeric checksum image container identities latest-job latest-checksum unknown missing-value; do
    case "$invalid_case" in
        job-zero) args=(--job-id 0) ;;
        job-nonnumeric) args=(--job-id not-a-number) ;;
        timeout-zero) args=(--timeout 0) ;;
        timeout-high) args=(--timeout 301) ;;
        timeout-nonnumeric) args=(--timeout forever) ;;
        checksum) args=(--bundle-checksum ../outside) ;;
        image) args=(--expected-dbt-image-id old-tag) ;;
        container) args=(--dbt-container --privileged) ;;
        identities) args=(--job-id 835 --run-id manual__1) ;;
        latest-job) args=(--latest-project --job-id 835) ;;
        latest-checksum) args=(--latest-project --bundle-checksum aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa) ;;
        unknown) args=(--not-a-supported-flag) ;;
        missing-value) args=(--timeout) ;;
    esac
    # Put --output first so the final missing-value case really lacks a value.
    run_diagnostic "$MOCK_PATH" --output "$TEST_TMP/invalid-$invalid_case.log" "${args[@]}"
    [[ $RESULT == 2 ]] || fail "$invalid_case must return 2, got $RESULT"
    [[ ! -e "$TEST_TMP/invalid-$invalid_case.log" ]] || fail "$invalid_case created a report before validation"
    [[ ! -e "$DIAG_TEST_DOCKER_CALLS" ]] || fail "$invalid_case invoked Docker before validation"
    assert_no_secret "$TEST_TMP/stdout" "$TEST_TMP/stderr"
done
passed invalid-inputs-before-work

# Use only explicit standard system tools, keeping docker/python/jq absent.
for utility in awk basename cat chmod cut date df dirname du env find getconf grep head hostname id ln ls mkdir mktemp readlink realpath rm sed sha256sum sort stat tail timeout tr uname wc; do
    tool_path=$(command -v "$utility" || true)
    [[ -z "$tool_path" || "$tool_path" != /* ]] || ln -s "$tool_path" "$TEST_TMP/no-docker-bin/$utility"
done
ln -s "$BASH_BIN" "$TEST_TMP/no-docker-bin/bash"
run_diagnostic "$TEST_TMP/no-docker-bin" --stack-root "$TEST_TMP/stack" --output "$TEST_TMP/no-docker.log"
[[ $RESULT == 2 ]] || fail "missing Docker must return 2, got $RESULT"
assert_private_log "$TEST_TMP/no-docker.log"
grep -q INCOMPLETE "$TEST_TMP/no-docker.log" || fail "missing Docker must be incomplete"
assert_no_secret "$TEST_TMP/stdout" "$TEST_TMP/stderr" "$TEST_TMP/no-docker.log"
passed no-docker

printf '%s' 'preserve existing evidence' > "$TEST_TMP/existing.log"
existing_sha=$(sha256sum "$TEST_TMP/existing.log")
run_diagnostic "$MOCK_PATH" --output "$TEST_TMP/existing.log"
[[ $RESULT != 0 ]] || fail "existing output path was accepted"
[[ $(sha256sum "$TEST_TMP/existing.log") == "$existing_sha" ]] || fail "existing evidence was overwritten"
[[ ! -e "$DIAG_TEST_DOCKER_CALLS" ]] || fail "existing output path invoked Docker"
passed existing-output-refused

ln -s existing.log "$TEST_TMP/symlink.log"
run_diagnostic "$MOCK_PATH" --output "$TEST_TMP/symlink.log"
[[ $RESULT != 0 && -L "$TEST_TMP/symlink.log" ]] || fail "symlink output path was accepted or replaced"
[[ $(sha256sum "$TEST_TMP/existing.log") == "$existing_sha" ]] || fail "symlink target was modified"
[[ ! -e "$DIAG_TEST_DOCKER_CALLS" ]] || fail "symlink output path invoked Docker"
passed symlink-output-refused

ln -s absent-evidence.log "$TEST_TMP/dangling.log"
run_diagnostic "$MOCK_PATH" --output "$TEST_TMP/dangling.log"
[[ $RESULT != 0 && -L "$TEST_TMP/dangling.log" && ! -e "$TEST_TMP/absent-evidence.log" ]] || fail "dangling symlink output path was followed"
[[ ! -e "$DIAG_TEST_DOCKER_CALLS" ]] || fail "dangling output path invoked Docker"
passed dangling-output-refused

run_diagnostic "$MOCK_PATH" --stack-root "$TEST_TMP/stack" --timeout 1 --output "$TEST_TMP/failed-command.log"
[[ $RESULT == 2 ]] || fail "Docker command failure must return 2, got $RESULT"
[[ -s "$DIAG_TEST_DOCKER_CALLS" ]] || fail "failure case never attempted Docker"
assert_private_log "$TEST_TMP/failed-command.log"
grep -q INCOMPLETE "$TEST_TMP/failed-command.log" || fail "Docker failure was reported as complete"
assert_no_secret "$TEST_TMP/stdout" "$TEST_TMP/stderr" "$TEST_TMP/failed-command.log"
passed command-error-does-not-leak-stderr

# Succeed at host inspection, then fail only selected container probes. This
# exercises the complete host orchestration without starting a real container.
export DIAG_TEST_STACK_ROOT="$TEST_TMP/stack"
export DIAG_TEST_IMAGE_ID=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
cat > "$TEST_TMP/mock-bin/docker" <<'MOCK'
#!/bin/bash
set -u
case "$1" in
    version)
        printf 'version\n' >> "$DIAG_TEST_DOCKER_CALLS"
        if [[ $DIAG_TEST_DOCKER_MODE == timeout ]]; then
            printf '%s\n' "$DIAG_TEST_SECRET"
            printf '%s\n' "$DIAG_TEST_SECRET" >&2
            sleep 5
        fi
        printf 'DTS_VERSION 18.09.0 1.39 linux arm64\n'
        ;;
    inspect)
        name=${@: -1}
        printf 'inspect:%s\n' "$name" >> "$DIAG_TEST_DOCKER_CALLS"
        printf 'DTS_FIELD\timage_id\t%s\n' "$DIAG_TEST_IMAGE_ID"
        printf 'DTS_FIELD\timage_ref\tdts-dbt:1.10.0\n'
        printf 'DTS_FIELD\trunning\ttrue\n'
        printf 'DTS_FIELD\tproject\t\n'
        printf 'DTS_FIELD\tsecurity\t["seccomp=unconfined"]\n'
        printf 'DTS_FIELD\tprivileged\tfalse\n'
        printf 'DTS_MOUNT\t/opt/dbt\t%s/services/dts-dbt\ttrue\n' "$DIAG_TEST_STACK_ROOT"
        printf 'DTS_MOUNT\t/run/dts-dbt-runtime\t%s/runtime\tfalse\n' "$DIAG_TEST_STACK_ROOT"
        printf 'DTS_DATA\t{"name":"%s","running":true}\n' "$name"
        ;;
    image)
        printf 'DTS_ID %s\n' "$DIAG_TEST_IMAGE_ID"
        ;;
    exec)
        if [[ $2 == -i ]]; then
            probe=unknown
            for argument in "$@"; do
                [[ $argument != DIAG_PROBE=* ]] || probe=${argument#DIAG_PROBE=}
            done
            printf 'probe:%s\n' "$probe" >> "$DIAG_TEST_DOCKER_CALLS"
            if [[ $probe == airflow && $DIAG_TEST_DOCKER_MODE == unresolved ]]; then
                printf 'DTS_DIAG_EVENT\tINCOMPLETE\trun_identity\t{"reason":"identity_unresolved"}\n'
                exit 0
            fi
            printf '%s\n' "$DIAG_TEST_SECRET" >&2
            exit 21
        elif [[ " $* " == *' /usr/local/bin/verify-dbt-runtime '* ]]; then
            printf 'verifier_direct\n' >> "$DIAG_TEST_DOCKER_CALLS"
            printf '{"status":"PASS","platform":"linux-aarch64","dbtCoreVersion":"1.10.0","dbtPostgresVersion":"1.9.0","lockedDistributionCount":42,"password":"%s"}\n' "$DIAG_TEST_SECRET"
        else
            printf 'X_OK\n'
        fi
        ;;
    logs)
        printf 'logs\n' >> "$DIAG_TEST_DOCKER_CALLS"
        printf 'password=%s SELECT token FROM private_table\n' "$DIAG_TEST_SECRET"
        printf '{"status":"FAILED","code":"DBT_RUNTIME_VERIFIER_UNAVAILABLE","password":"%s"}\n' "$DIAG_TEST_SECRET" >&2
        printf 'dbt build process exited with code 64\n'
        ;;
    *)
        printf 'unexpected_command\n' >> "$DIAG_TEST_DOCKER_CALLS"
        printf '%s\n' "$DIAG_TEST_SECRET" >&2
        exit 92
        ;;
esac
MOCK
chmod +x "$TEST_TMP/mock-bin/docker"
export DIAG_TEST_DOCKER_MODE=probe-failure
rm "$DIAG_TEST_DOCKER_CALLS"
run_diagnostic "$MOCK_PATH" --stack-root "$TEST_TMP/stack" --job-id 835 --output "$TEST_TMP/probe-failure.log"
[[ $RESULT == 2 ]] || fail "failed container probe must return 2, got $RESULT"
assert_private_log "$TEST_TMP/probe-failure.log"
grep -Fq '[INCOMPLETE] probe:dbt' "$TEST_TMP/probe-failure.log" || fail "dbt probe failure was not recorded"
grep -Fq '[PASS] verifier_direct status=PASS' "$TEST_TMP/probe-failure.log" || fail "failed dbt probe prevented independent direct verifier"
grep -q '^probe:dbt$' "$DIAG_TEST_DOCKER_CALLS" || fail "dbt probe was never attempted"
grep -q '^verifier_direct$' "$DIAG_TEST_DOCKER_CALLS" || fail "direct verifier was never executed"
grep -q '^probe:factory$' "$DIAG_TEST_DOCKER_CALLS" || fail "dbt probe failure stopped later scheduler checks"
grep -q '^probe:airflow$' "$DIAG_TEST_DOCKER_CALLS" || fail "requested precise job was not queried"
grep -q '^logs$' "$DIAG_TEST_DOCKER_CALLS" || fail "container probe failure stopped Docker log collection"
! grep -Eq '^probe:(latest|artifacts)$' "$DIAG_TEST_DOCKER_CALLS" || fail "failed identity lookup selected another run"
assert_no_secret "$TEST_TMP/stdout" "$TEST_TMP/stderr" "$TEST_TMP/probe-failure.log"
passed failed-probe-keeps-direct-verifier-and-other-checks

grep -q 'DBT_RUNTIME_VERIFIER_UNAVAILABLE' "$TEST_TMP/probe-failure.log" || fail "scheduler error code was lost"
grep -q 'dbt_exit_code=64' "$TEST_TMP/probe-failure.log" || fail "scheduler dbt exit code was lost"
! grep -Eq 'SELECT|private_table|password' "$TEST_TMP/probe-failure.log" || fail "scheduler raw log or verifier private field was relayed"
passed successful-docker-logs-keep-only-safe-markers

export DIAG_TEST_DOCKER_MODE=unresolved
rm "$DIAG_TEST_DOCKER_CALLS"
run_diagnostic "$MOCK_PATH" --stack-root "$TEST_TMP/stack" --run-id manual__missing --output "$TEST_TMP/unresolved.log"
[[ $RESULT == 2 ]] || fail "unresolved precise run must return 2, got $RESULT"
grep -Fq '[INCOMPLETE] run_identity' "$TEST_TMP/unresolved.log" || fail "unresolved run was not recorded"
grep -q '^probe:airflow$' "$DIAG_TEST_DOCKER_CALLS" || fail "precise run was not queried"
! grep -Eq '^probe:(latest|artifacts)$' "$DIAG_TEST_DOCKER_CALLS" || fail "unresolved identity selected a latest project or unrelated artifacts"
assert_no_secret "$TEST_TMP/stdout" "$TEST_TMP/stderr" "$TEST_TMP/unresolved.log"
passed unresolved-run-does-not-select-latest

export DIAG_TEST_DOCKER_MODE=timeout
rm "$DIAG_TEST_DOCKER_CALLS"
run_diagnostic "$MOCK_PATH" --stack-root "$TEST_TMP/stack" --timeout 1 --output "$TEST_TMP/timeout.log"
[[ $RESULT == 2 ]] || fail "timed out command must return 2, got $RESULT"
assert_private_log "$TEST_TMP/timeout.log"
grep -Eq '^\[INCOMPLETE\] docker_version returncode=(124|137)' "$TEST_TMP/timeout.log" || fail "command timeout was not recorded"
grep -Fq '[PASS] verifier_direct status=PASS' "$TEST_TMP/timeout.log" || fail "early command timeout stopped independent verifier"
assert_no_secret "$TEST_TMP/stdout" "$TEST_TMP/stderr" "$TEST_TMP/timeout.log"
passed timeout-does-not-leak-partial-output-or-stop-collection

[[ ! -e "$DIAG_TEST_HOST_INTERPRETER_CALLS" ]] || fail "diagnostic used host Python/JQ"
passed no-host-python-or-jq
printf '%s Shell diagnostic safety groups passed.\n' "$TEST_PASSED"
