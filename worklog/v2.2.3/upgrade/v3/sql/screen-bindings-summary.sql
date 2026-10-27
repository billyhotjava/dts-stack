SELECT 'screen='||(item#>>'{before,id}')||' database='||(plan#>>'{database,id}')||
 ' bindings='||jsonb_array_length(item->'paths')::text||' republish_versions='||COALESCE(item->>'published_versions_requiring_republish','[]')
FROM (SELECT current_setting('dts.bindings.plan')::jsonb plan) p CROSS JOIN LATERAL jsonb_array_elements(plan->'items') a(item)
ORDER BY (item#>>'{before,id}')::bigint;
