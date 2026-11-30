package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtRuntimeTargetException;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory.RuntimeTarget;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Structure builds and data runs compile every imported STG node into the models that use it, so no current run
 * creates or reads an STG view. Views that earlier releases built for those nodes stay in the warehouse and keep
 * depending on ODS tables. On startup each such view that no other relation reads is dropped; a view something still
 * reads is kept and logged, and a later start drops it once its readers have been rebuilt.
 *
 * <p>The view names are the imported STG nodes recorded by the platform, never a name pattern, and the database and
 * schema come from the configured model build target.
 */
@Component
public class RetiredStagingViewCleaner {

    private static final Logger LOG = LoggerFactory.getLogger(RetiredStagingViewCleaner.class);
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final String DEPENDENT_OBJECTS_STILL_EXIST = "2BP01";
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    // A node name that is also a business model keeps its relation: that relation belongs to the model.
    private static final String STAGING_NAMES = """
        select regexp_replace(regexp_replace(a.path, '^.*/', ''), '\\.sql$', '', 'i')
          from modeling_dbt_artifact a
         where a.node_kind = 'STG'
           and a.artifact_type in ('SQL', 'STG_SQL')
           and lower(a.path) like 'models/%.sql'
        except
        select regexp_replace(regexp_replace(m.path, '^.*/', ''), '\\.sql$', '', 'i')
          from modeling_dbt_artifact m
         where m.node_kind = 'MODEL'
           and lower(m.path) like 'models/%.sql'
         order by 1
        """;

    private static final String VIEWS = """
        select c.relname,
               coalesce(array_agg(distinct quote_ident(rn.nspname) || '.' || quote_ident(rc.relname))
                        filter (where rc.oid is not null), '{}') as readers
          from pg_catalog.pg_class c
          join pg_catalog.pg_namespace n on n.oid = c.relnamespace
          left join pg_catalog.pg_depend d on d.refclassid = 'pg_catalog.pg_class'::regclass and d.refobjid = c.oid
           and d.classid = 'pg_catalog.pg_rewrite'::regclass
          left join pg_catalog.pg_rewrite r on r.oid = d.objid and r.ev_class <> c.oid
          left join pg_catalog.pg_class rc on rc.oid = r.ev_class
          left join pg_catalog.pg_namespace rn on rn.oid = rc.relnamespace
         where n.nspname = ? and c.relkind = 'v' and c.relname = any(?)
         group by c.relname
         order by c.relname
        """;

    private final JdbcTemplate jdbc;
    private final DbtTargetConnectionFactory targets;

    @Value("${dts.modeling.retired-staging-views.cleanup-on-startup:true}")
    private boolean cleanupOnStartup = true;

    @Value("${dts.modeling.retired-staging-views.lock-timeout-ms:2000}")
    private int lockTimeoutMs = 2000;

    public RetiredStagingViewCleaner(JdbcTemplate jdbc, DbtTargetConnectionFactory targets) {
        this.jdbc = jdbc;
        this.targets = targets;
    }

    /** Views dropped, and views kept with the relations that still read them. */
    public record Result(List<String> dropped, Map<String, List<String>> kept) {
        static final Result NOTHING = new Result(List.of(), Map.of());
    }

    @EventListener(ApplicationReadyEvent.class)
    public void cleanAfterStartup() {
        if (!cleanupOnStartup) return;
        try {
            Result result = clean();
            result.kept().forEach((view, readers) ->
                LOG.warn("event=retired_staging_view_kept view={} readers={}", view, String.join(",", readers)));
            if (!result.dropped().isEmpty() || !result.kept().isEmpty()) {
                LOG.info("event=retired_staging_views_cleaned dropped={} kept={} views={}",
                    result.dropped().size(), result.kept().size(), String.join(",", result.dropped()));
            }
        } catch (DbtRuntimeTargetException unavailable) {
            LOG.warn("event=retired_staging_views_cleanup_skipped code={} reason=\"{}\"",
                unavailable.code(), unavailable.getMessage());
        } catch (SQLException | RuntimeException failure) {
            // A startup sweep must not keep the platform from starting; the next start tries again.
            LOG.error("event=retired_staging_views_cleanup_failed", failure);
        }
    }

    Result clean() throws SQLException {
        List<String> names = jdbc.queryForList(STAGING_NAMES, String.class).stream()
            .filter(name -> name != null && IDENTIFIER.matcher(name).matches())
            .toList();
        if (names.isEmpty()) return Result.NOTHING;
        RuntimeTarget target = targets.resolveRuntimeTarget();
        if (!"postgres".equals(target.type()) || !StringUtils.hasText(target.schema())) {
            LOG.info("event=retired_staging_views_cleanup_not_applicable type={} schemaConfigured={}",
                target.type(), StringUtils.hasText(target.schema()));
            return Result.NOTHING;
        }
        List<String> dropped = new ArrayList<>();
        Map<String, List<String>> kept = new LinkedHashMap<>();
        try (Connection connection = targets.open(target)) {
            Map<String, List<String>> views = views(connection, target.schema(), names);
            connection.setAutoCommit(false);
            for (var view : views.entrySet()) {
                String qualified = quote(target.schema()) + "." + quote(view.getKey());
                if (!view.getValue().isEmpty()) {
                    kept.put(qualified, view.getValue());
                } else if (drop(connection, qualified)) {
                    dropped.add(qualified);
                } else {
                    kept.put(qualified, List.of("(dependency or lock appeared while dropping)"));
                }
            }
        }
        return new Result(List.copyOf(dropped), Map.copyOf(kept));
    }

    private static Map<String, List<String>> views(Connection connection, String schema, List<String> names)
        throws SQLException {
        Map<String, List<String>> views = new LinkedHashMap<>();
        try (var statement = connection.prepareStatement(VIEWS)) {
            statement.setString(1, schema);
            statement.setArray(2, connection.createArrayOf("text", names.toArray()));
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    views.put(rows.getString(1), List.of((String[]) rows.getArray(2).getArray()));
                }
            }
        }
        return views;
    }

    /** RESTRICT leaves a view that gained a reader since the lookup; a lock held by a running build waits for a later start. */
    private boolean drop(Connection connection, String qualified) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("SET LOCAL lock_timeout = " + lockTimeoutMs);
            statement.execute("DROP VIEW IF EXISTS " + qualified + " RESTRICT");
            connection.commit();
            return true;
        } catch (SQLException refused) {
            connection.rollback();
            if (DEPENDENT_OBJECTS_STILL_EXIST.equals(refused.getSQLState()) || LOCK_NOT_AVAILABLE.equals(refused.getSQLState())) {
                return false;
            }
            throw refused;
        }
    }

    private static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }
}
