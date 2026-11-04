#!/usr/bin/env bash
# An explicitly supplied disposable PG container; only a new dts_rehearsal_* database.
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
PG=${DTS_TEST_PG_CONTAINER:?Set DTS_TEST_PG_CONTAINER to an isolated test PG container}
[[ $PG =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || exit 2
DB=dts_rehearsal_legacy_domains_$$
T=$(mktemp -d)
cleanup() {
 docker exec "$PG" sh -c 'exec dropdb -U "$POSTGRES_USER" --if-exists "$1"' sh "$DB" >/dev/null 2>&1 || true
 rm -rf -- "$T"
}
trap cleanup EXIT
docker exec "$PG" sh -c 'exec createdb -U "$POSTGRES_USER" "$1"' sh "$DB"
sql() { docker exec -i "$PG" sh -c 'exec psql -X -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1' sh "$DB"; }
sql <<'SQL'
CREATE TABLE public.catalog_domain(id uuid PRIMARY KEY,name text,code text,parent_id uuid REFERENCES catalog_domain(id));
INSERT INTO public.catalog_domain(id,name,code,parent_id) VALUES
('11111111-1111-4111-8111-111111111111','Old root','OLD',null),
('22222222-2222-4222-8222-222222222222','Old domain','OLD_CHILD','11111111-1111-4111-8111-111111111111'),
('33333333-3333-4333-8333-333333333333','New child','NEW_CHILD','11111111-1111-4111-8111-111111111111'),
('44444444-4444-4444-8444-444444444444','New root','NEW',null);
CREATE TABLE public.modeling_data_mart_domain(id int PRIMARY KEY,domain_id uuid REFERENCES catalog_domain(id) ON DELETE RESTRICT);
CREATE TABLE public.gov_indicator_definition(id int PRIMARY KEY,catalog_domain_id uuid REFERENCES catalog_domain(id) ON DELETE RESTRICT);
CREATE TABLE public.catalog_asset_semantic_projection(id int PRIMARY KEY,catalog_domain_id uuid REFERENCES catalog_domain(id) ON DELETE SET NULL);
INSERT INTO public.modeling_data_mart_domain VALUES(1,'22222222-2222-4222-8222-222222222222');
INSERT INTO public.gov_indicator_definition VALUES(1,'22222222-2222-4222-8222-222222222222');
INSERT INTO public.catalog_asset_semantic_projection VALUES(1,'22222222-2222-4222-8222-222222222222');
SQL
ids=$T/ids
printf '11111111-1111-4111-8111-111111111111\n22222222-2222-4222-8222-222222222222\n' > "$ids"
printf '06patch source export fixture\n' > "$T/source-evidence"
cat > "$ids.meta" <<META
source_version=06patch
source_evidence=$T/source-evidence
source_evidence_sha256=$(sha256sum "$T/source-evidence" | cut -d' ' -f1)
ids_sha256=$(sha256sum "$ids" | cut -d' ' -f1)
META
bash "$HERE/lib/legacy-domain-retirement.sh" preview "$PG" "$DB" "$ids" "$T/preview" --rehearsal
grep -q '11111111-1111-4111-8111-111111111111' "$T/preview/plan.log"
for relation in modeling_data_mart_domain gov_indicator_definition catalog_asset_semantic_projection; do grep -q "$relation" "$T/preview/plan.log"; done
sql <<'SQL'
DO $$ BEGIN
 IF (SELECT count(*) FROM catalog_domain)<>4 THEN RAISE EXCEPTION 'preview mutated domains'; END IF;
 IF EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='catalog_domain' AND column_name='lifecycle_status') THEN RAISE EXCEPTION 'preview changed legacy schema'; END IF;
END $$;
-- Test fixture only: simulate the official platform lifecycle migration.
ALTER TABLE catalog_domain ADD COLUMN lifecycle_status text NOT NULL DEFAULT 'ACTIVE';
SQL
bash "$HERE/lib/legacy-domain-retirement.sh" apply "$PG" "$DB" "$ids" "$T/apply" --rehearsal
bash "$HERE/lib/legacy-domain-retirement.sh" apply "$PG" "$DB" "$ids" "$T/reapply" --rehearsal
# A proved empty source must not fall back to the target's current domain inventory.
: > "$T/empty-ids"
cp -- "$ids.meta" "$T/empty-ids.meta"
sed -i "s/^ids_sha256=.*/ids_sha256=$(sha256sum "$T/empty-ids" | cut -d' ' -f1)/" "$T/empty-ids.meta"
bash "$HERE/lib/legacy-domain-retirement.sh" apply "$PG" "$DB" "$T/empty-ids" "$T/empty-source" --rehearsal
sql <<'SQL'
DO $$
DECLARE archive_name text; archived_before bigint;
BEGIN
 IF (SELECT count(*) FROM catalog_domain)<>4 THEN RAISE EXCEPTION 'domain row removed'; END IF;
 IF (SELECT count(*) FROM catalog_domain WHERE lifecycle_status='ARCHIVED' AND id IN ('11111111-1111-4111-8111-111111111111','22222222-2222-4222-8222-222222222222'))<>2 THEN RAISE EXCEPTION 'old ids not archived'; END IF;
 IF (SELECT count(*) FROM catalog_domain WHERE lifecycle_status='ACTIVE' AND id IN ('33333333-3333-4333-8333-333333333333','44444444-4444-4444-8444-444444444444'))<>2 THEN RAISE EXCEPTION 'new ids changed'; END IF;
 IF (SELECT parent_id FROM catalog_domain WHERE id='33333333-3333-4333-8333-333333333333') IS DISTINCT FROM '11111111-1111-4111-8111-111111111111'::uuid THEN RAISE EXCEPTION 'new child reparented'; END IF;
 IF (SELECT count(*) FROM modeling_data_mart_domain WHERE domain_id='22222222-2222-4222-8222-222222222222')<>1 OR
    (SELECT count(*) FROM gov_indicator_definition WHERE catalog_domain_id='22222222-2222-4222-8222-222222222222')<>1 OR
    (SELECT count(*) FROM catalog_asset_semantic_projection WHERE catalog_domain_id='22222222-2222-4222-8222-222222222222')<>1 THEN RAISE EXCEPTION 'FK references changed'; END IF;
 IF (SELECT count(*) FROM pg_namespace WHERE nspname LIKE 'dts_v223_domains_%')<>1 THEN RAISE EXCEPTION 'idempotent replay created extra archive'; END IF;
 SELECT nspname INTO archive_name FROM pg_namespace WHERE nspname LIKE 'dts_v223_domains_%';
 EXECUTE format('SELECT count(*) FROM %I.catalog_domain WHERE lifecycle_status=''ACTIVE''',archive_name) INTO archived_before;
 IF archived_before<>2 THEN RAISE EXCEPTION 'before rows missing'; END IF;
END $$;
ALTER TABLE catalog_domain DROP COLUMN lifecycle_status;
SQL
if bash "$HERE/lib/legacy-domain-retirement.sh" apply "$PG" "$DB" "$ids" "$T/missing-lifecycle" --rehearsal; then echo 'FAIL: archived domains before official lifecycle migration'; exit 1; fi
printf 'PASS legacy-domain PG: read-only preview, exact IDs, retained parent/FKs, before rows, idempotence, migration prerequisite.\n'
