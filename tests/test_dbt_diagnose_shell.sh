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
        printf 'DTS_FIELD\timage_ref\t%s\n' "${DIAG_TEST_IMAGE_REF:-dts-dbt:1.10.0}"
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
        elif [[ ${3:-} == sh ]]; then
            # docker exec <container> sh -c '[ -x verifier ] ...': the test -x receipt.
            printf '%s\n' "${DIAG_TEST_X:-X_OK}"
        elif [[ " $* " == *' /usr/local/bin/verify-dbt-runtime '* ]]; then
            printf 'verifier_direct\n' >> "$DIAG_TEST_DOCKER_CALLS"
            printf '{"status":"PASS","platform":"linux-aarch64","dbtCoreVersion":"1.10.0","dbtPostgresVersion":"1.9.0","lockedDistributionCount":42,"password":"%s"}\n' "$DIAG_TEST_SECRET"
        else
            printf 'unexpected_exec\n' >> "$DIAG_TEST_DOCKER_CALLS"
            exit 93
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

# ---- 诊断结论：问题编号、处理顺序和已填好现场值的处理命令 ----
conclusion_of() { sed -n '/^========== 诊断结论 ==========$/,$p' "$1"; }
first_finding_of() { conclusion_of "$1" | sed -nE 's/^---------- 首要问题 (D[0-9]+) 的处理步骤 ----------$/\1/p'; }

# 06patch 原地升级：部署目录仍声明并运行 dts-dbt:1.11.2，交付包声明 1.10.0。
PACKAGE="$TEST_TMP/package"
mkdir -p "$PACKAGE/dts-stack/services/dts-dbt" "$PACKAGE/images" "$PACKAGE/extra" "$TEST_TMP/old-stack"
printf '#!/bin/sh\n' > "$PACKAGE/dts-stack/services/dts-dbt/run-model-build.sh"
printf 'IMAGE_DBT=dts-dbt:1.10.0\n' > "$PACKAGE/dts-stack/imgversion.conf"
: > "$PACKAGE/images/dts-dbt_1.10.0-20261108.tar"
PACKAGE_IMAGE_ID=sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
cat > "$PACKAGE/extra/release-manifest.json" <<JSON
{
  "formatVersion": 1,
  "images": [
    {
      "archive": "dts-airflow_x-20261108.tar",
      "images": [
        {
          "imageId": "sha256:cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
          "tags": [
            "dts-airflow:x"
          ]
        }
      ]
    },
    {
      "archive": "dts-dbt_1.10.0-20261108.tar",
      "images": [
        {
          "imageId": "$PACKAGE_IMAGE_ID",
          "tags": [
            "dts-dbt:1.10.0"
          ]
        }
      ]
    }
  ]
}
JSON
printf 'IMAGE_DBT=dts-dbt:1.11.2\nLEGACY_STACK=true\n' > "$TEST_TMP/old-stack/.env"
printf 'IMAGE_DBT=dts-dbt:1.11.2\n' > "$TEST_TMP/old-stack/imgversion.conf"
export DIAG_TEST_DOCKER_MODE=probe-failure DIAG_TEST_IMAGE_REF=dts-dbt:1.11.2 DIAG_TEST_STACK_ROOT="$TEST_TMP/old-stack"
rm -f "$DIAG_TEST_DOCKER_CALLS"
run_diagnostic "$MOCK_PATH" --stack-root "$TEST_TMP/old-stack" --package-root "$PACKAGE" --job-id 835 --output "$TEST_TMP/old-image.log"
[[ $(first_finding_of "$TEST_TMP/stdout") == D2 ]] || fail "06patch dbt image must be the first finding (D2)"
conclusion_of "$TEST_TMP/stdout" | grep -Fq "docker load -i $PACKAGE/images/dts-dbt_1.10.0-20261108.tar" || fail "D2 did not name the package image archive"
conclusion_of "$TEST_TMP/stdout" | grep -Fq "应为 $PACKAGE_IMAGE_ID" || fail "D2 did not name the expected image ID"
conclusion_of "$TEST_TMP/stdout" | grep -Fq "s#^IMAGE_DBT=.*#IMAGE_DBT=dts-dbt:1.10.0#" || fail "D2 did not fill the formal dbt tag"
conclusion_of "$TEST_TMP/stdout" | grep -Fq "up -d --no-deps --force-recreate dts-dbt" || fail "D2 did not limit recreation to dts-dbt"
grep -Fq '[FAIL] legacy_dbt_image' "$TEST_TMP/old-image.log" || fail "06patch dbt image was not named"
grep -Fq '[FAIL] env_vs_package:IMAGE_DBT' "$TEST_TMP/old-image.log" || fail "deployed IMAGE_DBT was not compared with the package"
grep -Fq "[INFO] package_dbt_image tag=dts-dbt:1.10.0 image_id=$PACKAGE_IMAGE_ID" "$TEST_TMP/old-image.log" || fail "release manifest image was not read"
conclusion_of "$TEST_TMP/old-image.log" | grep -Fq '首要问题 D2' || fail "conclusion was not written to the diagnostic log"
assert_no_secret "$TEST_TMP/stdout" "$TEST_TMP/stderr" "$TEST_TMP/old-image.log"
passed conclusion-old-dbt-image-gives-filled-commands

# 升级器保留了 06patch 的 compose：dts-dbt 没有运行目录挂载和 seccomp 设置。
cat > "$TEST_TMP/old-stack/docker-compose.legacy.yml" <<'YAML'
services:
  dts-dbt:
    image: ${IMAGE_DBT:-dts-dbt:1.11.2}
    volumes:
      - ./services/dts-dbt:/opt/dbt
  dts-platform:
    image: dts-platform:1.0.0
YAML
rm -f "$DIAG_TEST_DOCKER_CALLS"
run_diagnostic "$MOCK_PATH" --stack-root "$TEST_TMP/old-stack" --package-root "$PACKAGE" --output "$TEST_TMP/old-compose.log"
grep -Fq '[FAIL] compose_dbt_service' "$TEST_TMP/old-compose.log" || fail "06patch compose was not detected"
[[ $(first_finding_of "$TEST_TMP/stdout") == D3 ]] || fail "old compose must be handled before the image (D3 first)"
conclusion_of "$TEST_TMP/stdout" | grep -Fq "diff -u $TEST_TMP/old-stack/docker-compose.legacy.yml $PACKAGE/dts-stack/docker-compose.legacy.yml" || fail "D3 did not compare with the package compose"
conclusion_of "$TEST_TMP/stdout" | grep -Eq '^  2\. D2 ' || fail "D2 must follow D3 in the processing order"
passed conclusion-old-compose-comes-first

# 麒麟 KySec：[ -x ] 失败但直接运行自检通过；任务日志里的 VERIFIER_UNAVAILABLE 不能算成镜像问题。
rm -f "$TEST_TMP/old-stack/docker-compose.legacy.yml"
export DIAG_TEST_X=X_FAIL DIAG_TEST_IMAGE_REF=dts-dbt:1.10.0 DIAG_TEST_STACK_ROOT="$TEST_TMP/stack"
rm -f "$DIAG_TEST_DOCKER_CALLS"
run_diagnostic "$MOCK_PATH" --stack-root "$TEST_TMP/stack" --job-id 835 --output "$TEST_TMP/kysec.log"
grep -Fq '[WARN] test_x_disagrees_with_execution' "$TEST_TMP/kysec.log" || fail "test -x disagreement was not recorded"
conclusion_of "$TEST_TMP/stdout" | grep -Eq '^  [0-9]+\. D5 ' || fail "[ -x ] misjudgement was not reported as D5"
! conclusion_of "$TEST_TMP/stdout" | grep -Eq '^  [0-9]+\. D2 ' || fail "log code alone turned a working verifier into an image finding"
assert_no_secret "$TEST_TMP/stdout" "$TEST_TMP/stderr" "$TEST_TMP/kysec.log"
passed conclusion-kysec-test-x-is-not-an-image-problem
unset DIAG_TEST_X DIAG_TEST_IMAGE_REF

# 每个问题编号都要有标题和处理步骤（现场指导页随交付单独提供，不在仓库中）。
codes=$(sed -nE 's/^finding_order=\((.*)\)$/\1/p' "$SCRIPT")
[[ $codes == 'D1 D3 D2 D7 D6 D5 D4 D8 D9 D10 D11' ]] || fail "unexpected finding order: $codes"
for code in $codes; do
    grep -Eq "^        $code\) printf " "$SCRIPT" || fail "script has no title for $code"
    grep -Eq "^        $code\) cat <<EOF$" "$SCRIPT" || fail "script has no steps for $code"
done
passed every-finding-has-title-and-steps

[[ ! -e "$DIAG_TEST_HOST_INTERPRETER_CALLS" ]] || fail "diagnostic used host Python/JQ"
passed no-host-python-or-jq
printf '%s Shell diagnostic safety groups passed.\n' "$TEST_PASSED"
