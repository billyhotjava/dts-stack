#!/usr/bin/env bash
# Keep only the legacy MDM registration and audit settings changed by the upgrade.
set -euo pipefail

case "$1" in
  plan) echo '备份旧项目档案空登记和审计设置，回退时按原状态恢复'; exit 0 ;;
  check) exit 0 ;;
  apply|rollback) ;;
  *) echo "用法：$0 plan|apply|check|rollback" >&2; exit 2 ;;
esac

compose() {
  # shellcheck disable=SC2086 # The runner supplies docker compose or docker-compose.
  (cd "$DTS_TARGET" && $DTS_COMPOSE_CMD -f "$DTS_COMPOSE_FILE" "$@")
}

sql() {
  compose exec -T dts-pg sh -c 'exec psql -X -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" "$@"' sh "$@"
}

database_exists() {
  sql -d postgres -Atq -v database="$1" <<< "SELECT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'database');"
}

applied() {
  sql -d "$1" -Atq -v author="$2" -v change="$3" <<'SQL'
SELECT EXISTS (SELECT 1 FROM databasechangelog WHERE author = :'author' AND id = :'change');
SQL
}

seed="$DTS_STEP_BACKUP/empty-project"
audit="$DTS_STEP_BACKUP/audit-settings.sql"
if [[ $1 == rollback && ! -f "$seed" && ! -f "$audit" ]]; then
  exit 0
fi

# stop.sh can remove the database container before apply. Start only PostgreSQL to take the snapshot.
pg_id=$(compose ps -q dts-pg)
if [[ -z "$pg_id" ]]; then
  compose up -d --no-deps dts-pg
fi
deadline=$((SECONDS + 120))
until compose exec -T dts-pg sh -c 'pg_isready -q -U "${POSTGRES_USER:-postgres}"'; do
  if (( SECONDS >= deadline )); then
    echo 'dts-pg 未就绪，无法处理主数据回退快照' >&2
    exit 1
  fi
  sleep 2
done

mdm_db=$(compose exec -T dts-pg sh -c 'printf %s "${PG_DB_MDM:-dts_mdm}"')
admin_db=$(compose exec -T dts-pg sh -c 'printf %s "${PG_DB_DTADMIN:-dts_admin}"')
seed_change=0008-retire-empty-project-registration
audit_change=20261207-02-retire-project-archive-audit

if [[ $1 == apply ]]; then
  exists=$(database_exists "$mdm_db")
  if [[ $exists == t ]]; then
    tables=$(sql -d "$mdm_db" -Atqc "SELECT to_regclass('mdm_business_record') IS NOT NULL;")
    if [[ $tables == t ]]; then
      retired=$(applied "$mdm_db" dts-mdm "$seed_change")
      if [[ $retired == f ]]; then
        empty_project=$(sql -d "$mdm_db" -Atq <<'SQL'
SELECT EXISTS (
    SELECT 1 FROM mdm_object_definition AS object
    WHERE object_code = 'PROJECT_ARCHIVE' AND domain_code = 'Domain_Prj'
      AND to_jsonb(object)->>'domain_id' IS NULL
      AND NOT EXISTS (SELECT 1 FROM mdm_object_definition_version WHERE object_code = object.object_code)
      AND NOT EXISTS (SELECT 1 FROM mdm_business_record WHERE object_code = object.object_code)
);
SQL
        )
        if [[ $empty_project == t ]]; then printf '%s\n' "$mdm_db" > "$seed"; fi
      fi
    fi
  fi

  exists=$(database_exists "$admin_db")
  if [[ $exists == t ]]; then
    tables=$(sql -d "$admin_db" -Atqc "SELECT to_regclass('audit_action_catalog') IS NOT NULL AND to_regclass('audit_resource_dictionary') IS NOT NULL;")
    if [[ $tables == t ]]; then
      retired=$(applied "$admin_db" dts "$audit_change")
      if [[ $retired == f ]]; then
        sql -d "$admin_db" -Atq > "$audit.tmp" <<'SQL'
SELECT format('UPDATE audit_action_catalog SET enabled = TRUE, updated_at = %L WHERE id = %L AND source_system = %L AND action_code = %L AND NOT enabled;',
    updated_at, id, source_system, action_code)
FROM audit_action_catalog
WHERE source_system = 'platform' AND enabled AND action_code IN (
    'PLATFORM_MDM_PROJECT_DEFINITION_VIEW', 'PLATFORM_MDM_PROJECT_TEMPLATE_VIEW', 'PLATFORM_MDM_PROJECT_DRAFT_CREATE',
    'PLATFORM_MDM_PROJECT_DRAFT_UPDATE', 'PLATFORM_MDM_PROJECT_SUBMIT', 'PLATFORM_MDM_PROJECT_APPROVE',
    'PLATFORM_MDM_PROJECT_REJECT', 'PLATFORM_MDM_PROJECT_PUBLISH', 'PLATFORM_MDM_TEMPLATES'
);
SELECT format('UPDATE audit_resource_dictionary SET enabled = %L, updated_at = %L WHERE id = %L AND resource_key = %L AND enabled IS FALSE;',
    enabled, updated_at, id, resource_key)
FROM audit_resource_dictionary WHERE resource_key = 'mdm.project-archive-definition' AND enabled IS DISTINCT FROM FALSE;
SQL
        printf '%s\n' "$admin_db" > "$DTS_STEP_BACKUP/audit-database"
        mv "$audit.tmp" "$audit"
      fi
    fi
  fi
  exit 0
fi

if [[ -f "$seed" ]]; then
  mdm_db=$(cat "$seed")
  retired=$(applied "$mdm_db" dts-mdm "$seed_change")
  if [[ $retired == t ]]; then
    occupied=$(sql -d "$mdm_db" -Atqc "SELECT EXISTS (SELECT 1 FROM mdm_object_definition WHERE object_code = 'PROJECT_ARCHIVE');")
    if [[ $occupied == t ]]; then
      echo '项目档案编码已被登记，已停止回退。请先保全新对象及其数据。' >&2
      exit 1
    fi
    compose stop dts-mdm
    sql -d "$mdm_db" -1q -f - <<'SQL'
ALTER TABLE mdm_object_definition ALTER COLUMN domain_id DROP NOT NULL;
INSERT INTO mdm_object_definition (object_code, domain_code) VALUES ('PROJECT_ARCHIVE', 'Domain_Prj');
DELETE FROM databasechangelog WHERE author = 'dts-mdm' AND id IN (
    '0008-retire-empty-project-registration', '0008-require-object-domain', '0010-require-bound-objects'
);
SQL
  fi
fi

if [[ -f "$audit" ]]; then
  admin_db=$(cat "$DTS_STEP_BACKUP/audit-database")
  retired=$(applied "$admin_db" dts "$audit_change")
  if [[ $retired == t ]]; then
    compose stop dts-admin
    {
      cat "$audit"
      printf '%s\n' "DELETE FROM databasechangelog WHERE author = 'dts' AND id = '20261207-02-retire-project-archive-audit';"
    } | sql -d "$admin_db" -1q -f -
  fi
fi
