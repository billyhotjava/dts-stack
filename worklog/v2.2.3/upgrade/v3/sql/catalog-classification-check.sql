-- classification-check:catalog  Read-only; psql -X -q -At -F '|' on dts_platform after v2.2.3 started.
-- P|status|total|eligible|blocked|applied|failed|mismatches|last error   the automatic legacy classification
--      migration (P|none when this build has not run it). It ends RECONCILIATION_FAILED whenever items are
--      BLOCKED (no trustworthy 06patch level), so only mismatches beyond the blocked ones are real.
-- L|table|rows with a 06patch classification                  each legacy table with a classification column
-- N|classification snapshots
-- Z|classification-check-v1                                   completion marker
BEGIN READ ONLY;
SELECT 'P', coalesce(r.status, 'none'), coalesce(r.total_items, 0), coalesce(r.eligible_items, 0), coalesce(r.blocked_items, 0),
       coalesce(r.applied_items, 0),
       (SELECT count(*) FROM public.catalog_classification_migration_item i WHERE i.run_id = r.id AND i.apply_status = 'FAILED'),
       coalesce(r.mismatch_items, 0),
       regexp_replace(left(coalesce(r.last_error, ''), 300), '[|\r\n\t]', ' ', 'g')
  FROM (SELECT 1) one
  LEFT JOIN public.catalog_classification_migration_run r ON r.idempotency_key = 'upgrade-v2.2.3-legacy-catalog';
SELECT 'L', c.table_name,
       (xpath('/row/n/text()', query_to_xml(format('SELECT count(*) AS n FROM public.%I WHERE nullif(btrim(classification::text), %L) IS NOT NULL',
                                                    c.table_name, ''), false, true, '')))[1]::text
  FROM information_schema.columns c
 WHERE c.table_schema = 'public' AND c.column_name = 'classification'
   AND c.table_name IN ('catalog_dataset', 'catalog_table_schema', 'svc_api', 'svc_data_product', 'catalog_data_product',
                        'bi_report_link', 'infra_external_exchange_file')
 ORDER BY c.table_name;
SELECT 'N', count(*) FROM public.catalog_classification_snapshot;
SELECT 'Z', 'classification-check-v1';
ROLLBACK;
