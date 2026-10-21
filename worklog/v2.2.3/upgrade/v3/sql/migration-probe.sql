-- liquibase:probe  Read-only; psql -At -F '|' -v ips='<container IPs, space separated>' on dts_platform.
-- L|<last orderexecuted>|<last changeset>|<lock holder and since, empty when free>   (reruns also advance it)
-- S|pid|state|wait|seconds|query            each working session (active or in a transaction) from ips
-- B|pid|blocker pid|address|state|seconds|query   each session blocking one of them
-- Q|pid|address|state|query start (epoch seconds)|last statement   every session from ips, idle ones too
-- C|address|application|sessions|active|in a transaction|oldest transaction seconds   all client backends, including local sockets
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SELECT 'L', coalesce((SELECT max(orderexecuted) FROM public.databasechangelog), 0),
       coalesce((SELECT id FROM public.databasechangelog ORDER BY orderexecuted DESC LIMIT 1), '-'),
       coalesce((SELECT string_agg(lockedby || ' since ' || lockgranted, ', ') FROM public.databasechangeloglock WHERE locked), '');
-- H is the generation used for compare-and-set release; NULL ownership stays UNKNOWN.
SELECT 'H', id, coalesce(lockedby,''), coalesce(lockgranted::text,'')
  FROM public.databasechangeloglock WHERE locked ORDER BY id;
SELECT 'S', pid, state, coalesce(wait_event_type || ':' || wait_event, '-'), extract(epoch FROM now() - query_start)::bigint,
       left(regexp_replace(query, '\s+', ' ', 'g'), 120)
  FROM pg_stat_activity
 WHERE datname = current_database() AND pid <> pg_backend_pid() AND state IN ('active', 'idle in transaction')
   AND host(client_addr) = ANY (string_to_array(:'ips', ' '))
 ORDER BY query_start;
SELECT 'B', a.pid, b.pid, coalesce(host(b.client_addr), 'local'), b.state,
       extract(epoch FROM now() - coalesce(b.xact_start, b.query_start))::bigint, left(regexp_replace(b.query, '\s+', ' ', 'g'), 100)
  FROM pg_stat_activity a CROSS JOIN LATERAL unnest(pg_blocking_pids(a.pid)) AS k(pid) JOIN pg_stat_activity b ON b.pid = k.pid
 WHERE a.datname = current_database() AND a.pid <> pg_backend_pid() AND a.state IN ('active', 'idle in transaction')
   AND host(a.client_addr) = ANY (string_to_array(:'ips', ' '));
-- An idle session keeps its last statement: a Liquibase waiter shows ROLLBACK, restarted every 10 seconds.
SELECT 'Q', pid, host(client_addr), coalesce(state, '-'), coalesce(round(extract(epoch FROM query_start), 3)::text, '-'),
       left(regexp_replace(query, '\s+', ' ', 'g'), 100)
  FROM pg_stat_activity
 WHERE datname = current_database() AND pid <> pg_backend_pid()
   AND host(client_addr) = ANY (string_to_array(:'ips', ' '))
 ORDER BY pid;
SELECT 'C', coalesce(host(client_addr),'local'), coalesce(nullif(replace(application_name, '|', '/'), ''), '-'), count(*),
       count(*) FILTER (WHERE state = 'active'), count(xact_start),
       coalesce(max(extract(epoch FROM now() - xact_start))::bigint, 0)
  FROM pg_stat_activity
 WHERE datname = current_database() AND pid <> pg_backend_pid() AND backend_type='client backend'
 GROUP BY 2, 3 ORDER BY 2, 3;

-- A partial/failed result must never be interpreted as FREE.
SELECT 'Z','probe-complete-v2';
COMMIT;
