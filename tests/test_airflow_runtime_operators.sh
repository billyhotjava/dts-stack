#!/usr/bin/env bash
# Offline unit & contract suite for Airflow runtime operators (ingestion + dbt).
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
TEST_DIR="${REPO_ROOT}/services/dts-airflow/extra/tests"

PYTHONPATH="${TEST_DIR}:${REPO_ROOT}/services/dts-airflow/extra" \
  python3 -m unittest discover -s "${TEST_DIR}" -p "test_*.py" -v
