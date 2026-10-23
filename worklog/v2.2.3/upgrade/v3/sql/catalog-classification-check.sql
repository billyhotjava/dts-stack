-- classification-check:catalog  Read-only; psql -X -q -At -F '|' on dts_platform after v2.2.3 started.
-- P|status|total|eligible|blocked|applied|failed|lowered|last error   the automatic legacy classification
--      migration (P|none when this build has not run it). It ends RECONCILIATION_FAILED whenever items are
--      BLOCKED (no trustworthy 06patch level), and its own mismatch count stops at 1000, so "lowered" counts
--      here, like its reconciliation, the items that are not BLOCKED but have no snapshot or a lower one.
-- L|table|rows with a 06patch classification                  each legacy table with a classification column
-- N|classification snapshots
-- Z|classification-check-v1                                   completion marker
BEGIN READ ONLY;
SELECT 'P', coalesce(r.status, 'none'), coalesce(r.total_items, 0), coalesce(r.eligible_items, 0), coalesce(r.blocked_items, 0),
       coalesce(r.applied_items, 0),
       (SELECT count(*) FROM public.catalog_classification_migration_item i WHERE i.run_id = r.id AND i.apply_status = 'FAILED'),
       (SELECT count(*) FROM public.catalog_classification_migration_item i
          LEFT JOIN public.catalog_classification_snapshot s ON s.subject_type = i.subject_type AND s.subject_key = i.subject_key
         WHERE i.run_id = r.id AND i.decision NOT LIKE 'BLOCKED\_%' AND r.status IN ('APPLY_COMPLETE', 'RECONCILIATION_FAILED')
           AND (s.id IS NULL
                OR public.catalog_classification_level_rank(s.effective_level) < public.catalog_classification_level_rank(i.computed_effective_level)
                OR public.catalog_classification_level_rank(s.effective_level) < public.catalog_classification_level_rank(i.legacy_level))),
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
-- Match CatalogConsumerClassificationService.requireCurrentConsumer: state CURRENT and every recorded
-- upstream still propagated with the same id/version/level. No dependencies is valid for legacy floors.
SELECT 'C', c.consumer_key, c.status, c.snapshot_id, c.snapshot_version, c.effective_level,
       NOT EXISTS (
           SELECT 1 FROM public.catalog_classification_dependency d
             LEFT JOIN public.catalog_classification_snapshot s
               ON s.subject_type=d.upstream_subject_type AND s.subject_key=d.upstream_subject_key
            WHERE d.consumer_type=c.consumer_type AND d.consumer_key=c.consumer_key
              AND (s.id IS DISTINCT FROM d.upstream_snapshot_id
                   OR coalesce(s.record_version, 0) IS DISTINCT FROM d.upstream_snapshot_version
                   OR s.effective_level IS DISTINCT FROM d.upstream_effective_level
                   OR s.propagation_status IS DISTINCT FROM 'PROPAGATED'))
  FROM public.catalog_classification_consumer_state c
 WHERE c.consumer_type='SCREEN';
SELECT 'N', count(*) FROM public.catalog_classification_snapshot;
SELECT 'Z', 'classification-check-v1';
ROLLBACK;
