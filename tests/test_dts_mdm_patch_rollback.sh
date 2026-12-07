#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
WORK=$(mktemp -d)
CONTAINER=dts-test-mdm-rollback-${WORK##*.}
export DTS_TEST_DOCKER=$(command -v docker) DTS_TEST_PG="$CONTAINER"
trap '"$DTS_TEST_DOCKER" rm -f "$DTS_TEST_PG" >/dev/null 2>&1 || true; rm -rf "$WORK"' EXIT

"$DTS_TEST_DOCKER" run --rm -d --name "$CONTAINER" -e POSTGRES_PASSWORD=local-test \
  -e PG_DB_MDM=mdm_fixture -e PG_DB_DTADMIN=admin_fixture postgres:17.6 >/dev/null
deadline=$((SECONDS + 45))
until "$DTS_TEST_DOCKER" exec "$CONTAINER" pg_isready -q -h 127.0.0.1 -U postgres; do
  (( SECONDS < deadline )) || exit 1
  sleep 1
done

psql_fixture() { "$DTS_TEST_DOCKER" exec -i "$CONTAINER" psql -X -v ON_ERROR_STOP=1 -U postgres "$@"; }
psql_fixture -d postgres -q <<'SQL'
CREATE DATABASE mdm_fixture;
CREATE DATABASE admin_fixture;
SQL
psql_fixture -d mdm_fixture -q <<'SQL'
CREATE TABLE mdm_object_definition (object_code text PRIMARY KEY, domain_code text NOT NULL, domain_id uuid);
CREATE TABLE mdm_object_definition_version (object_code text);
CREATE TABLE mdm_business_record (object_code text);
CREATE TABLE databasechangelog (id text, author text);
INSERT INTO mdm_object_definition VALUES
  ('PROJECT_ARCHIVE', 'Domain_Prj', NULL), ('LIVE_OBJECT', 'Domain_Live', '31f823f6-dd68-4ef0-b35f-dd1d8a9066d1');
SQL
psql_fixture -d admin_fixture -q <<'SQL'
CREATE TABLE audit_action_catalog (id bigint, source_system text, action_code text, enabled boolean, updated_at timestamptz NOT NULL);
CREATE TABLE audit_resource_dictionary (id bigint, resource_key text, enabled boolean, updated_at timestamptz NOT NULL);
CREATE TABLE databasechangelog (id text, author text);
INSERT INTO audit_action_catalog VALUES
  (1, 'platform', 'PLATFORM_MDM_PROJECT_PUBLISH', TRUE, '2026-12-06 UTC'),
  (2, 'platform', 'PLATFORM_MDM_PROJECT_REJECT', FALSE, '2026-12-06 UTC'),
  (3, 'platform', 'UNRELATED', TRUE, '2026-12-06 UTC');
INSERT INTO audit_resource_dictionary VALUES (1, 'mdm.project-archive-definition', TRUE, '2026-12-06 UTC');
SQL

cat > "$WORK/compose" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
[[ $1 == -f ]]
shift 2
case "$1" in
  ps) printf '%s\n' "$DTS_TEST_PG" ;;
  exec) shift 3; exec "$DTS_TEST_DOCKER" exec -i "$DTS_TEST_PG" "$@" ;;
  stop) [[ "$2" == dts-mdm || "$2" == dts-admin ]] ;;
  *) exit 1 ;;
esac
SH
chmod +x "$WORK/compose"
export DTS_TARGET="$WORK" DTS_COMPOSE_FILE=fixture.yml DTS_COMPOSE_CMD="$WORK/compose" DTS_STEP_BACKUP="$WORK/snapshot"
mkdir "$DTS_STEP_BACKUP"
step="$ROOT/opmanager/patch/steps/30-mdm-legacy-rollback.sh"
bash "$step" plan >/dev/null
[[ -z $(ls -A "$DTS_STEP_BACKUP") ]]
bash "$step" apply

for migration in 0008_mdm_object_domain_required.sql 0010_mdm_require_bound_objects.sql; do
  psql_fixture -d mdm_fixture -q < "$ROOT/source/dts-mdm/src/main/resources/config/liquibase/changelog/$migration"
done
psql_fixture -d mdm_fixture -q <<'SQL'
INSERT INTO databasechangelog VALUES
  ('0008-retire-empty-project-registration', 'dts-mdm'), ('0008-require-object-domain', 'dts-mdm'), ('0010-require-bound-objects', 'dts-mdm');
INSERT INTO mdm_object_definition VALUES ('PROJECT_ARCHIVE', 'New', '3eece76f-4e73-4f43-b46c-bf806b004fb0');
SQL
awk '/<!\[CDATA\[/{copy=1;next} /]]>/{copy=0} copy' \
  "$ROOT/source/dts-admin/src/main/resources/config/liquibase/changelog/20261207_02_retire_project_archive_audit.xml" |
  psql_fixture -d admin_fixture -q
psql_fixture -d admin_fixture -qc "INSERT INTO databasechangelog VALUES ('20261207-02-retire-project-archive-audit', 'dts'); UPDATE audit_action_catalog SET enabled = FALSE WHERE id = 3;"

if bash "$step" rollback; then echo '回退覆盖了新项目对象' >&2; exit 1; fi
[[ $(psql_fixture -d mdm_fixture -Atqc "SELECT domain_code FROM mdm_object_definition WHERE object_code = 'PROJECT_ARCHIVE';") == New ]]
[[ $(psql_fixture -d admin_fixture -Atqc 'SELECT count(*) FROM audit_action_catalog WHERE enabled;') == 0 ]]
psql_fixture -d mdm_fixture -qc "DELETE FROM mdm_object_definition WHERE object_code = 'PROJECT_ARCHIVE';"
bash "$step" rollback
bash "$step" rollback

[[ $(psql_fixture -d mdm_fixture -Atqc "SELECT domain_id IS NULL FROM mdm_object_definition WHERE object_code = 'PROJECT_ARCHIVE' AND domain_code = 'Domain_Prj';") == t ]]
[[ $(psql_fixture -d mdm_fixture -Atqc "SELECT count(*) FROM mdm_object_definition WHERE object_code = 'LIVE_OBJECT';") == 1 ]]
[[ $(psql_fixture -d mdm_fixture -Atqc 'SELECT count(*) FROM databasechangelog;') == 0 ]]
[[ $(psql_fixture -d admin_fixture -Atqc 'SELECT id FROM audit_action_catalog WHERE enabled;') == 1 ]]
[[ $(psql_fixture -d admin_fixture -Atqc 'SELECT enabled FROM audit_resource_dictionary;') == t ]]
[[ $(psql_fixture -d admin_fixture -Atqc 'SELECT count(*) FROM databasechangelog;') == 0 ]]

# The normal packaging entry point must include the step when crossing the retirement.
repo="$WORK/repo"
mkdir -p "$repo/opmanager/patch/steps" "$repo/bin/lib"
git -C "$repo" init -q
git -C "$repo" config user.email patch-test@example.invalid
git -C "$repo" config user.name 'Patch fixture'
cp "$ROOT/opmanager/patch/"{make-patch.sh,upgrade.sh} "$repo/opmanager/patch/"
cp "$ROOT/bin/lib/dts-runtime-files.sh" "$repo/bin/lib/"
git -C "$repo" add .
git -C "$repo" commit -qm legacy
from=$(git -C "$repo" rev-parse HEAD)
retirement=source/dts-mdm/src/main/resources/config/liquibase/changelog/0008_mdm_object_domain_required.sql
install -D "$ROOT/$retirement" "$repo/$retirement"
cp "$step" "$repo/opmanager/patch/steps/"
git -C "$repo" add .
git -C "$repo" commit -qm upgraded
bash "$repo/opmanager/patch/make-patch.sh" --from "$from" --name mdm-fixture --output "$WORK/packages" >/dev/null
cmp "$step" "$WORK/packages/dts-patch-mdm-fixture/steps/30-mdm-legacy-rollback.sh"
echo '主数据补丁回退保留新数据并恢复旧项目登记和审计设置。'
