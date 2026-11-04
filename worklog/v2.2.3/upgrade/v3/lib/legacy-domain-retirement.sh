#!/usr/bin/env bash
# Retire only IDs explicitly exported from a known 06patch source. No model/reference deletion.
set -euo pipefail
umask 077
export LC_ALL=C
die() { printf 'STOP legacy-domain-ids: %s\n' "$*" >&2; exit 2; }
canonical_file() {
 [[ $1 == /* && $1 != *$'\n'* && $1 != *$'\t'* && $(readlink -m -- "$1") == "$1" && -f $1 && ! -L $1 ]]
}
meta_value() { awk -F= -v key="$2" '$1==key{print substr($0,length(key)+2)}' "$1"; }
validate_source() {
 canonical_file "$IDS" && canonical_file "$IDS.meta" || die 'IDs and matching .meta must be existing canonical regular files'
 awk -F= '
 BEGIN { allow["source_version"]=1; allow["source_evidence"]=1; allow["source_evidence_sha256"]=1; allow["ids_sha256"]=1 }
 NF<2 || !($1 in allow) || ++seen[$1]!=1 { bad=1 }
 END { if (bad || length(seen)!=4) exit 1 }
 ' "$IDS.meta" || die 'source metadata must contain exactly source_version/source_evidence/source_evidence_sha256/ids_sha256'
 [[ $(meta_value "$IDS.meta" source_version) == 06patch ]] || die 'only an explicitly evidenced 06patch source may be retired'
 EVIDENCE=$(meta_value "$IDS.meta" source_evidence)
 canonical_file "$EVIDENCE" && [[ -s $EVIDENCE && $EVIDENCE != "$IDS" && $EVIDENCE != "$IDS.meta" ]] || die 'source evidence must be an existing non-empty independent regular file'
 local ids_hash evidence_hash actual
 ids_hash=$(meta_value "$IDS.meta" ids_sha256); evidence_hash=$(meta_value "$IDS.meta" source_evidence_sha256)
 [[ $ids_hash =~ ^[0-9a-f]{64}$ && $evidence_hash =~ ^[0-9a-f]{64}$ ]] || die 'invalid source checksum'
 actual=$(sha256sum -- "$IDS"); [[ ${actual%% *} == "$ids_hash" ]] || die 'source ID list changed'
 actual=$(sha256sum -- "$EVIDENCE"); [[ ${actual%% *} == "$evidence_hash" ]] || die 'source evidence changed'
 if grep -aEqv '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' "$IDS"; then die 'ID list must contain only one canonical UUID per line'; fi
 [[ ! -s $IDS || -z $(tail -c 1 -- "$IDS") ]] || die 'ID list must end with a newline'
 [[ -z $(sort -- "$IDS" | uniq -d) ]] || die 'duplicate source UUID'
}
MODE=${1:-}
if [[ $MODE == --help || $MODE == -h || -z $MODE ]]; then
 cat <<'HELP'
Usage:
  bash legacy-domain-retirement.sh validate /absolute/ids
  bash legacy-domain-retirement.sh preview PG_CONTAINER DATABASE /absolute/ids NEW_EVIDENCE_DIR [--rehearsal]
  bash legacy-domain-retirement.sh apply   PG_CONTAINER DATABASE /absolute/ids NEW_EVIDENCE_DIR [--rehearsal]
IDs: canonical UUIDs exported from the explicit 06patch source, one per line (empty is valid).
IDs.meta: source_version=06patch, source_evidence=absolute source export/backup file,
source_evidence_sha256=SHA256, ids_sha256=SHA256. Metadata is data, never sourced as shell.
The official upgrade controller binds all inputs; apply runs only after the lifecycle migration.
No names/timestamps/current target inventory are used to guess source IDs. References are preserved.
--rehearsal accepts only dts_rehearsal_* databases in an explicitly selected test container.
HELP
 exit 0
fi
if [[ $MODE == validate ]]; then
 [[ $# == 2 ]] || die 'validate requires one ID file'
 IDS=$2; validate_source
 printf 'PASS legacy-domain-ids: source=06patch ids=%s\n' "$(wc -l < "$IDS")"
 exit 0
fi
[[ $MODE == preview || $MODE == apply ]] && [[ $# == 5 || $# == 6 ]] || die 'use validate, preview or apply (see --help)'
PG=$2; DB=$3; IDS=$4; OUT=$5; REHEARSAL=no
if [[ $# == 6 ]]; then [[ $6 == --rehearsal ]] || die 'unknown option'; REHEARSAL=yes; fi
[[ $PG =~ ^[A-Za-z0-9][A-Za-z0-9_.-]*$ ]] || die 'invalid PG container'
if [[ $REHEARSAL == yes ]]; then
 [[ $DB =~ ^dts_rehearsal_[a-z0-9_]+$ && ${#DB} -le 63 ]] || die 'rehearsal database must start with dts_rehearsal_'
else
 [[ $DB == dts_platform ]] || die 'only dts_platform is supported outside isolated rehearsal'
fi
validate_source
[[ $OUT == /* && $OUT != / && $OUT != *$'\n'* && $OUT != *$'\t'* && $(readlink -m -- "$OUT") == "$OUT" && ! -e $OUT && ! -L $OUT ]] || die 'evidence directory must be new and canonical'
[[ $(docker inspect "$PG" --format '{{.State.Running}}') == true ]] || die 'PG container is not running'
if [[ $REHEARSAL == no ]]; then
 PROJECT=$(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project"}}')
 ROOT=$(docker inspect "$PG" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')
 [[ $PROJECT =~ ^[A-Za-z0-9][A-Za-z0-9_-]*$ && $ROOT == /* && $ROOT != / ]] || die 'PG must belong to the formal Compose deployment'
 [[ $OUT != "$ROOT" && $OUT != "$ROOT"/* && $ROOT != "$OUT"/* ]] || die 'evidence must remain outside deployment'
fi
install -d -m 700 "$OUT"
cp -- "$IDS" "$OUT/source-ids"; cp -- "$IDS.meta" "$OUT/source-ids.meta"
IDS=$OUT/source-ids; validate_source
printf 'mode=%s\ndatabase=%s\nsource_version=06patch\n' "$MODE" "$DB" > "$OUT/run.meta"
ARCHIVE=dts_v223_domains_$(date -u +%Y%m%d%H%M%S)_$$
{
 if [[ $MODE == preview ]]; then printf 'BEGIN READ ONLY;\n'; else printf 'BEGIN;\n'; fi
 printf "SET LOCAL lock_timeout='5s';\nSELECT set_config('dts.legacy_domain_ids', ARRAY["
 DOMAIN_ID_SEPARATOR=''
 while IFS= read -r DOMAIN_ID; do
  printf "%s'%s'::uuid" "$DOMAIN_ID_SEPARATOR" "$DOMAIN_ID"
  DOMAIN_ID_SEPARATOR=','
 done < "$OUT/source-ids"
 printf "]::uuid[]::text, true);\n"
 cat <<'SQL'
SELECT set_config('dts.legacy_domain_apply', :'do_apply', true);
SELECT set_config('dts.legacy_domain_archive', :'archive', true);
SELECT 'SOURCE_ID' AS kind, id FROM unnest(current_setting('dts.legacy_domain_ids')::uuid[]) AS i(id) ORDER BY id;
DO $domains$
DECLARE
 do_apply boolean := current_setting('dts.legacy_domain_apply')::boolean;
 archive_name text := current_setting('dts.legacy_domain_archive');
 source_ids uuid[] := current_setting('dts.legacy_domain_ids')::uuid[];
 item record; reference_count bigint; affected bigint; matched bigint;
BEGIN
 IF to_regclass('public.catalog_domain') IS NULL THEN
  IF cardinality(source_ids)>0 THEN RAISE EXCEPTION 'Source IDs exist but catalog_domain is missing'; END IF;
  RAISE NOTICE 'NOOP legacy domains: no source domains'; RETURN;
 END IF;
 IF do_apply THEN
  IF NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='catalog_domain' AND column_name='lifecycle_status') THEN
   RAISE EXCEPTION 'Run the official catalog lifecycle migration before retiring domains';
  END IF;
  LOCK TABLE public.catalog_domain IN SHARE ROW EXCLUSIVE MODE;
 END IF;
 SELECT count(*) INTO matched FROM public.catalog_domain d WHERE d.id=ANY(source_ids);
 RAISE NOTICE 'DOMAIN_PLAN source_ids=% matched=% missing=%',cardinality(source_ids),matched,cardinality(source_ids)-matched;
 FOR item IN SELECT d.id,d.name,d.code,to_jsonb(d)->>'lifecycle_status' AS lifecycle
             FROM public.catalog_domain d WHERE d.id=ANY(source_ids) ORDER BY d.id LOOP
  RAISE NOTICE 'DOMAIN id=% code=% name=% lifecycle=%',item.id,item.code,item.name,coalesce(item.lifecycle,'MIGRATION_PENDING');
 END LOOP;
 FOR item IN
  SELECT n.nspname AS schema_name,t.relname AS table_name,a.attname AS column_name
  FROM pg_constraint c JOIN pg_class t ON t.oid=c.conrelid JOIN pg_namespace n ON n.oid=t.relnamespace
  JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attnum=c.conkey[1]
  WHERE c.contype='f' AND c.confrelid='public.catalog_domain'::regclass AND cardinality(c.conkey)=1
  ORDER BY n.nspname,t.relname,a.attname
 LOOP
  EXECUTE format('SELECT count(*) FROM %I.%I r WHERE r.%I=ANY($1)',item.schema_name,item.table_name,item.column_name)
   INTO reference_count USING source_ids;
  RAISE NOTICE 'DOMAIN_REFERENCE %.%.% rows=%',item.schema_name,item.table_name,item.column_name,reference_count;
 END LOOP;
 IF NOT do_apply THEN RAISE NOTICE 'PREVIEW_ONLY legacy domains: no writes'; RETURN; END IF;
 SELECT count(*) INTO affected FROM public.catalog_domain d WHERE d.id=ANY(source_ids) AND d.lifecycle_status='ACTIVE';
 IF affected=0 THEN RAISE NOTICE 'NOOP legacy domains: specified IDs are absent or already archived'; RETURN; END IF;
 EXECUTE format('CREATE SCHEMA %I',archive_name);
 EXECUTE format('REVOKE ALL ON SCHEMA %I FROM PUBLIC',archive_name);
 EXECUTE format('CREATE TABLE %I.catalog_domain AS SELECT d.* FROM public.catalog_domain d WHERE d.id=ANY($1) AND d.lifecycle_status=''ACTIVE''',archive_name)
  USING source_ids;
 EXECUTE format('REVOKE ALL ON ALL TABLES IN SCHEMA %I FROM PUBLIC',archive_name);
 UPDATE public.catalog_domain d SET lifecycle_status='ARCHIVED'
 WHERE d.id=ANY(source_ids) AND d.lifecycle_status='ACTIVE';
 GET DIAGNOSTICS reference_count=ROW_COUNT;
 IF reference_count<>affected THEN RAISE EXCEPTION 'Domain archive count changed during application'; END IF;
 RAISE NOTICE 'ARCHIVED_LEGACY_DOMAINS rows=% before_schema=%; IDs and all references retained',affected,archive_name;
END
$domains$;
COMMIT;
SQL
} > "$OUT/plan.sql"
DO_APPLY=false; [[ $MODE != apply ]] || DO_APPLY=true
docker exec -i "$PG" sh -c 'exec psql -X -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1 -v do_apply="$2" -v archive="$3"' sh "$DB" "$DO_APPLY" "$ARCHIVE" \
 < "$OUT/plan.sql" 2>&1 | tee "$OUT/plan.log"
(cd "$OUT"; sha256sum source-ids source-ids.meta run.meta plan.sql plan.log > SHA256SUMS)
printf 'PASS %s legacy domains: %s\n' "$MODE" "$OUT"
