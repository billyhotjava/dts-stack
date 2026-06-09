#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="${1:-$(cd "$(dirname "$0")/../.." && pwd)}"
DAG_DIR="$ROOT_DIR/services/dts-airflow/dags"

failures=0

scan_scope() {
  local name="$1"
  shift
  local pattern="$1"
  shift
  local output
  output="$(mktemp)"
  if rg -n "$pattern" "$@" > "$output"; then
    echo "FAIL	$name"
    sed 's/^/  /' "$output"
    failures=$((failures + 1))
  else
    echo "PASS	$name"
  fi
  rm -f "$output"
}

echo "# Sprint-30 credential scan"
echo

scan_scope \
  "Airflow ptr_mysql ODS Addax JSON has no exposed default password literal" \
  'Devops[0-9]+@' \
  "$DAG_DIR" --glob 'ptr_mysql_flow-*_ods_*.json'

scan_scope \
  "Airflow ptr_mysql ODS Addax JSON has no inline password values" \
  '"password"[[:space:]]*:[[:space:]]*"(?!\$\{DTS_ADDAX_READER_PASSWORD\}|\$\{DTS_TARGET_DB_PASSWORD\})[^"]+"' \
  "$DAG_DIR" --glob 'ptr_mysql_flow-*_ods_*.json' --pcre2

scan_scope \
  "Generated Addax/Airflow source does not embed exposed default password literal" \
  'Devops[0-9]+@' \
  "$ROOT_DIR/source/dts-ingestion/src/main/java" \
  "$ROOT_DIR/source/dts-ingestion/src/test/java"

if [[ "$failures" -gt 0 ]]; then
  echo
  echo "Credential scan failed: $failures scope(s) need cleanup." >&2
  exit 1
fi

echo
echo "Credential scan passed."
