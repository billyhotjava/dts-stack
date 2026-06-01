#!/usr/bin/env sh
set -eu

if [ "$#" -lt 1 ]; then
  echo "Usage: addax-env-runner.sh <job.json>" >&2
  exit 64
fi

job_file="$1"
if [ ! -r "$job_file" ]; then
  echo "ERROR: Addax job file is not readable: $job_file" >&2
  exit 66
fi

require_env() {
  name="$1"
  eval "value=\${$name:-}"
  if [ -z "$value" ]; then
    echo "ERROR: required Addax credential env var is missing: $name" >&2
    exit 78
  fi
}

escape_sed_replacement() {
  printf '%s' "$1" | sed 's/[\/&]/\\&/g'
}

require_env DTS_ADDAX_READER_PASSWORD
require_env DTS_TARGET_DB_PASSWORD

tmp_file="${TMPDIR:-/tmp}/addax-job-$(basename "$job_file").$$.json"
trap 'rm -f "$tmp_file"' EXIT HUP INT TERM

reader_password="$(escape_sed_replacement "$DTS_ADDAX_READER_PASSWORD")"
target_password="$(escape_sed_replacement "$DTS_TARGET_DB_PASSWORD")"

sed \
  -e "s|\${DTS_ADDAX_READER_PASSWORD}|$reader_password|g" \
  -e "s|\${DTS_TARGET_DB_PASSWORD}|$target_password|g" \
  "$job_file" > "$tmp_file"

/opt/addax/bin/addax.sh "$tmp_file"
