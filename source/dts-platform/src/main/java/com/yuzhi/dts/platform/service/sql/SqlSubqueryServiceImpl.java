package com.yuzhi.dts.platform.service.sql;

import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator;
import com.yuzhi.dts.platform.service.sql.dto.ColumnMetaDto;
import com.yuzhi.dts.platform.service.sql.dto.TempViewDto;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.postgresql.util.PGobject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SqlSubqueryServiceImpl implements SqlSubqueryService {

    private static final Logger LOG = LoggerFactory.getLogger(SqlSubqueryServiceImpl.class);
    private static final Duration TTL = Duration.ofMinutes(30);
    private static final int MAX_VIEW_ROWS = 100_000;
    /**
     * Sweep period for expired temp-view cleanup.
     * <p>Picked to be < TTL/3 so an expired view never lingers more than ~10 min after TTL.
     */
    private static final long CLEANUP_FIXED_DELAY_MS = 10L * 60L * 1000L;
    /**
     * Sweep period for orphan-table reconciliation. Drops {@code sqlide_view_*} UNLOGGED
     * tables whose name no longer appears in the in-memory registry — these are typically
     * left over from process crashes or from a previous instance that owned the schema.
     */
    private static final long ORPHAN_SWEEP_FIXED_DELAY_MS = 60L * 60L * 1000L;

    private record ViewState(UUID executionId, String ownerLogin, Instant expiresAt) {}

    private final DataSource dataSource;
    private final SqlResultStreamService streamService;
    private volatile TransactionOperations txOps;
    /** name → ViewState (owner + expiry) */
    private final Map<String, ViewState> views = new ConcurrentHashMap<>();

    public SqlSubqueryServiceImpl(DataSource dataSource, SqlResultStreamService streamService) {
        this.dataSource = dataSource;
        this.txOps = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.streamService = streamService;
    }

    @Autowired(required = false)
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        if (transactionManager != null) {
            this.txOps = new TransactionTemplate(transactionManager);
        }
    }

    private String currentUser() {
        return SecurityUtils.getCurrentUserLogin().orElse("anonymous");
    }

    @Override
    public TempViewDto createTempView(UUID executionId) {
        var meta = streamService.getMeta(executionId);
        var rows = streamService.streamRange(executionId, 0, MAX_VIEW_ROWS).toList();
        var columns = SqlJsonCell.withLegacyTypes(meta.columns(), rows);
        if (columns.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "查询结果没有可复查的列");
        String name = "sqlide_view_" + UUID.randomUUID().toString().replace("-", "");
        String ownerLogin = currentUser();
        var created = txOps.execute(status -> {
            Connection conn = DataSourceUtils.getConnection(dataSource);
            try {
                // Use UNLOGGED (not TEMP) because Hikari pool means session changes between requests
                StringBuilder ddl = new StringBuilder("CREATE UNLOGGED TABLE " + name + " (");
                for (int i = 0; i < columns.size(); i++) {
                    if (i > 0) ddl.append(", ");
                    var column = columns.get(i);
                    String type = SqlJsonCell.jsonType(column.dataType());
                    ddl.append('"').append(column.name().replace("\"", "\"\"")).append("\" ")
                        .append(type == null ? "text" : type);
                }
                ddl.append(")");
                try (PreparedStatement create = conn.prepareStatement(ddl.toString())) {
                    create.execute();
                }
                // Insert rows in batches
                String placeholders = String.join(",", columns.stream().map(c -> "?").toList());
                String insertSql = "INSERT INTO " + name + " VALUES (" + placeholders + ")";
                try (PreparedStatement ins = conn.prepareStatement(insertSql)) {
                    for (var row : rows) insertOne(ins, row, columns);
                    ins.executeBatch();
                }
                Instant expiry = Instant.now().plus(TTL);
                return new TempViewDto(name, executionId, rows.size(), expiry);
            } catch (SQLException e) {
                throw new RuntimeException("temp view create failed", e);
            } finally {
                DataSourceUtils.releaseConnection(conn, dataSource);
            }
        });
        views.put(name, new ViewState(executionId, ownerLogin, created.expiresAt()));
        return created;
    }

    private void insertOne(PreparedStatement ps, Map<String, Object> row, List<ColumnMetaDto> cols) throws SQLException {
        for (int i = 0; i < cols.size(); i++) {
            var column = cols.get(i);
            Object v = row.get(column.name());
            String type = SqlJsonCell.jsonType(column.dataType());
            if (type != null) {
                PGobject value = new PGobject();
                value.setType(type);
                value.setValue(SqlJsonCell.text(v, column));
                ps.setObject(i + 1, value);
            } else {
                ps.setString(i + 1, v == null ? null : String.valueOf(v));
            }
        }
        ps.addBatch();
    }

    @Override
    public UUID sourceExecutionId(String viewName) {
        return requireOwnedView(viewName, currentUser()).executionId();
    }

    private ViewState requireOwnedView(String viewName, String ownerLogin) {
        ViewState state = views.get(viewName);
        if (state == null || !state.ownerLogin().equals(ownerLogin) || !state.expiresAt().isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "临时查询结果不存在或已过期");
        }
        return state;
    }

    @Override
    public Map<String, Object> executeOnView(String viewName, String sql) {
        return executeOnView(viewName, sql, currentUser());
    }

    @Override
    public Map<String, Object> executeOnView(String viewName, String sql, String ownerLogin) {
        requireOwnedView(viewName, ownerLogin);
        Set<String> tables;
        try {
            tables = QualitySqlScopeValidator.consumerReadTables(sql);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        if (!tables.equals(Set.of(viewName))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "结果复查只允许读取当前临时结果");
        }
        try (Connection conn = dataSource.getConnection()) {
            conn.setReadOnly(true);
            conn.setAutoCommit(false);
            try (Statement s = conn.createStatement()) {
                s.execute("SET TRANSACTION READ ONLY");
            }
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setQueryTimeout(30);
                ps.setMaxRows(MAX_VIEW_ROWS + 1);
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    int n = md.getColumnCount();
                    List<ColumnMetaDto> columns = new ArrayList<>(n);
                    for (int i = 1; i <= n; i++) {
                        columns.add(new ColumnMetaDto(md.getColumnLabel(i), md.getColumnTypeName(i),
                            md.isNullable(i) != ResultSetMetaData.columnNoNulls));
                    }
                    List<String> headers = columns.stream().map(ColumnMetaDto::name).toList();
                    List<Map<String, Object>> rows = new ArrayList<>();
                    while (rows.size() < MAX_VIEW_ROWS && rs.next()) {
                        Map<String, Object> r = new LinkedHashMap<>();
                        for (int i = 1; i <= n; i++) r.put(headers.get(i - 1), SqlJsonCell.fromJdbc(JdbcSqlExecutor.readValue(rs, i)));
                        rows.add(r);
                    }
                    boolean truncated = rows.size() == MAX_VIEW_ROWS && rs.next();
                    return Map.of("columns", headers, "headers", headers, "columnMeta", columns, "rows", rows, "truncated", truncated);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("subquery failed: " + e.getMessage(), e);
        }
    }

    @Override
    public void dropView(String viewName) {
        if (!viewName.startsWith("sqlide_view_")) return;
        // Fix 2: ownership check — silently no-op if not owner or not found (don't leak existence)
        String currentLogin = currentUser();
        ViewState state = views.get(viewName);
        if (state == null) return;
        if (!state.ownerLogin().equals(currentLogin)) return;
        dropViewInternal(viewName);
    }

    /** Bypasses ownership check — used only by the scheduler cleanup path. */
    private void dropViewInternal(String viewName) {
        try {
            txOps.executeWithoutResult(status -> {
                Connection conn = DataSourceUtils.getConnection(dataSource);
                try (PreparedStatement ps = conn.prepareStatement("DROP TABLE IF EXISTS " + viewName)) {
                    ps.execute();
                    views.remove(viewName);
                } catch (SQLException ignored) {
                    /* best effort */
                } finally {
                    DataSourceUtils.releaseConnection(conn, dataSource);
                }
            });
        } catch (RuntimeException ignored) {
            /* best effort */
        }
    }

    @Override
    public int cleanupExpired() {
        Instant now = Instant.now();
        int dropped = 0;
        for (var entry : List.copyOf(views.entrySet())) {
            if (entry.getValue().expiresAt().isBefore(now)) {
                dropViewInternal(entry.getKey());
                dropped++;
            }
        }
        return dropped;
    }

    /**
     * Periodic sweep of expired temp views. Runs at a fixed delay so that even a busy
     * IDE tenant cannot accumulate more than a few extra minutes of stale UNLOGGED tables
     * after their 30-minute TTL elapses.
     */
    @Scheduled(fixedDelay = CLEANUP_FIXED_DELAY_MS, initialDelay = CLEANUP_FIXED_DELAY_MS)
    public void scheduledCleanupExpired() {
        try {
            int dropped = cleanupExpired();
            if (dropped > 0) {
                LOG.info("[sql-ide] expired temp-view cleanup dropped {} table(s)", dropped);
            }
        } catch (Exception ex) {
            LOG.warn("[sql-ide] expired temp-view cleanup failed: {}", ex.getMessage());
        }
    }

    /**
     * Reconciles the in-memory registry against the database every hour: drops any
     * {@code sqlide_view_*} UNLOGGED table that has no entry in {@link #views}. This
     * catches tables left behind by a previous JVM instance (process crash, redeploy)
     * that the live registry does not know about.
     */
    @Scheduled(fixedDelay = ORPHAN_SWEEP_FIXED_DELAY_MS, initialDelay = ORPHAN_SWEEP_FIXED_DELAY_MS)
    public void scheduledOrphanSweep() {
        List<String> orphans = new ArrayList<>();
        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(
                "SELECT tablename FROM pg_tables WHERE tablename LIKE 'sqlide_view_%'"
            ); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (name != null && !views.containsKey(name)) {
                        orphans.add(name);
                    }
                }
            }
        } catch (SQLException ex) {
            // Probably running on a non-PostgreSQL backend; skip orphan sweep silently.
            LOG.debug("[sql-ide] orphan sweep skipped: {}", ex.getMessage());
            return;
        }
        for (String name : orphans) {
            dropViewInternal(name);
        }
        if (!orphans.isEmpty()) {
            LOG.info("[sql-ide] orphan temp-view sweep dropped {} table(s)", orphans.size());
        }
    }
}
