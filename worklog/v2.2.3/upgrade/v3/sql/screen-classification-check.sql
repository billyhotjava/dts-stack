-- classification-check:screens  Read-only; psql -X -q -At -F '|' on dts_analytics after v2.2.3 started.
-- R|status|total|applied|failed|last error        the v2.2.3 legacy screen migration (R|none before it ran)
-- S|id|level|snapshot t/f|06patch level used t/f|item status|item error|name|snapshot id|version|blocked status
-- Snapshot id/version are compared with the platform consumer state, not assumed CURRENT from existence.
-- Z|classification-check-v1                       completion marker; output without it is unreadable
-- v2.2.3 shows a screen to nobody, its creator included, until it has a classification snapshot.
BEGIN READ ONLY;
SELECT 'R', coalesce(r.status, 'none'), coalesce(r.total_items, 0), coalesce(r.applied_items, 0), coalesce(r.failed_items, 0),
       regexp_replace(left(coalesce(r.last_error, ''), 300), '[|\r\n\t]', ' ', 'g')
  FROM (SELECT 1) one
  LEFT JOIN public.analytics_classification_migration_run r ON r.idempotency_key = 'upgrade-v2.2.3-legacy-consumers';
SELECT 'S', s.id,
       upper(coalesce(nullif(btrim(coalesce(s.classification, '')), ''), nullif(btrim(coalesce(s.manual_classification_floor, '')), ''), '-')),
       CASE WHEN s.classification_snapshot_id IS NULL THEN 'f' ELSE 't' END,
       CASE WHEN coalesce(s.classification_evidence_json::text, '') ~ '"legacyFloor"[[:space:]]*:[[:space:]]*true' THEN 't' ELSE 'f' END,
       coalesce(i.status, '-'),
       regexp_replace(left(coalesce(i.error_message, ''), 300), '[|\r\n\t]', ' ', 'g'),
       regexp_replace(coalesce(s.name, ''), '[|\r\n\t]', ' ', 'g'),
       coalesce(s.classification_snapshot_id, ''), coalesce(s.classification_snapshot_version::text, ''),
       -- Evidence the service cannot parse blocks the screen there too; one such row must not make the
       -- whole check unreadable, so it is reported per screen (IS JSON needs PG 16+; sites run 17.6).
       CASE WHEN nullif(btrim(coalesce(s.classification_evidence_json, '')), '') IS NULL THEN ''
            WHEN s.classification_evidence_json IS JSON OBJECT
            THEN regexp_replace(coalesce(s.classification_evidence_json::jsonb ->> 'status', ''), '[|\r\n\t]', ' ', 'g')
            ELSE 'BLOCKED_INVALID_EVIDENCE' END
  FROM public.analytics_screen s
  LEFT JOIN LATERAL (
       SELECT it.status, it.error_message
         FROM public.analytics_classification_migration_item it
         JOIN public.analytics_classification_migration_run r ON r.id = it.run_id
        WHERE r.idempotency_key = 'upgrade-v2.2.3-legacy-consumers' AND it.entity_type = 'SCREEN' AND it.entity_id::text = s.id::text
        ORDER BY it.sequence_no DESC LIMIT 1) i ON true
 WHERE NOT s.archived
 ORDER BY s.id;
SELECT 'Z', 'classification-check-v1';
ROLLBACK;
