#!/usr/bin/env bash
# =============================================================================
# 20-enable-incremental-backup.sh — Enable PG 17 WAL summarization for
# incremental base backups (Sprint 113 S6/T04, PG-042).
#
# Safe & idempotent:
#   - Only runs on PostgreSQL 17+ (server_version_num >= 170000).
#   - Can be opted out via DTS_PG_ENABLE_INCREMENTAL_BACKUP=false.
#   - Uses ALTER SYSTEM + pg_reload_conf() so existing data volumes upgrade
#     smoothly without hand-editing postgresql.conf.
# =============================================================================
set -Eeuo pipefail

ENABLE_INCR="${DTS_PG_ENABLE_INCREMENTAL_BACKUP:-true}"
WAL_SUMMARY_KEEP_TIME="${DTS_PG_WAL_SUMMARY_KEEP_TIME:-10d}"
POSTGRES_HOST="${POSTGRES_HOST:-127.0.0.1}"
POSTGRES_PORT="${POSTGRES_PORT:-5432}"
POSTGRES_USER="${POSTGRES_USER:-postgres}"
POSTGRES_DB="${POSTGRES_DB:-postgres}"

log() { echo "[$(date +'%F %T')] [init-pg17-backup] $*"; }

if [[ "${ENABLE_INCR,,}" == "false" || "${ENABLE_INCR}" == "0" ]]; then
  log "DTS_PG_ENABLE_INCREMENTAL_BACKUP=${ENABLE_INCR}; skipping WAL summarization setup"
  exit 0
fi

if [[ -n "${POSTGRES_PASSWORD:-}" ]]; then
  export PGPASSWORD="${POSTGRES_PASSWORD}"
fi

psqlb=(psql -v ON_ERROR_STOP=1 -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" -U "${POSTGRES_USER}" -d "${POSTGRES_DB}")

if ! pg_isready -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" >/dev/null 2>&1; then
  # During docker-entrypoint-initdb.d local socket is available even when TCP listener is off.
  if pg_isready -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" >/dev/null 2>&1; then
    psqlb=(psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER}" -d "${POSTGRES_DB}")
  else
    log "postgres not ready; skipping online WAL summarization setup (apply conf/pg17-incremental-backup.conf after startup)"
    exit 0
  fi
fi

ver_num="$("${psqlb[@]}" -Atc "SHOW server_version_num;" 2>/dev/null | tr -d '[:space:]' || echo 0)"
if [[ ! "${ver_num}" =~ ^[0-9]+$ || "${ver_num}" -lt 170000 ]]; then
  log "server_version_num=${ver_num} (< 170000); skipping PG 17 incremental backup parameters"
  exit 0
fi

cur_wal_level="$("${psqlb[@]}" -Atc "SHOW wal_level;" 2>/dev/null | tr -d '[:space:]' || echo "")"
cur_summarize="$("${psqlb[@]}" -Atc "SHOW summarize_wal;" 2>/dev/null | tr -d '[:space:]' || echo "")"

if [[ "${cur_wal_level}" == "minimal" ]]; then
  log "setting wal_level='replica' via ALTER SYSTEM (restart required to take effect)"
  "${psqlb[@]}" -c "ALTER SYSTEM SET wal_level = 'replica';" >/dev/null
fi

if [[ "${cur_summarize}" != "on" ]]; then
  log "enabling summarize_wal='on' and wal_summary_keep_time='${WAL_SUMMARY_KEEP_TIME}'"
  "${psqlb[@]}" <<SQL >/dev/null
ALTER SYSTEM SET summarize_wal = 'on';
ALTER SYSTEM SET wal_summary_keep_time = '${WAL_SUMMARY_KEEP_TIME}';
SELECT pg_reload_conf();
SQL
  log "PG 17 incremental backup parameters enabled"
else
  log "summarize_wal is already on (wal_level=${cur_wal_level})"
fi
