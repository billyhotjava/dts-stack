package com.yuzhi.dts.platform.config;

import com.yuzhi.dts.platform.config.JdbcWriteSqlClassifier.Kind;
import com.yuzhi.dts.platform.config.JdbcWriteTransactionGuardProperties.Mode;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Delegating {@link DataSource} that guards writes against silent rollback when Hikari runs with
 * {@code auto-commit: false} and no read-write Spring transaction is active.
 */
public final class JdbcWriteTransactionGuardDataSource implements DataSource {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcWriteTransactionGuardDataSource.class);
    private static final int MAX_WARN_DEDUP_ENTRIES = 2048;
    private static final String APP_PACKAGE_PREFIX = "com.yuzhi.dts.platform.";
    private static final String GUARD_CLASS_NAME = JdbcWriteTransactionGuardDataSource.class.getName();

    private final DataSource delegate;
    private final Mode mode;
    private final long warnDedupSeconds;
    private final boolean verifyPgTxid;
    private final AtomicReference<Boolean> postgresFlag = new AtomicReference<>();
    private final ConcurrentHashMap<String, Instant> warnDeduplication = new ConcurrentHashMap<>();

    public JdbcWriteTransactionGuardDataSource(
        DataSource delegate,
        Mode mode,
        long warnDedupSeconds,
        boolean verifyPgTxid
    ) {
        this.delegate = Objects.requireNonNull(delegate, "delegate DataSource");
        this.mode = mode == null ? Mode.WARN : mode;
        this.warnDedupSeconds = Math.max(0L, warnDedupSeconds);
        this.verifyPgTxid = verifyPgTxid;
    }

    /**
     * Unwraps any {@link JdbcWriteTransactionGuardDataSource} layers to obtain the underlying raw DataSource
     * (used e.g. by Liquibase startup migrations which manage transactions themselves).
     */
    public static DataSource unwrap(DataSource dataSource) {
        DataSource current = dataSource;
        while (current instanceof JdbcWriteTransactionGuardDataSource guarded) {
            current = guarded.delegate;
        }
        return current;
    }

    public DataSource getDelegate() {
        return delegate;
    }

    public Mode getMode() {
        return mode;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrapConnection(delegate.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrapConnection(delegate.getConnection(username, password));
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return delegate.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        delegate.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return delegate.getLoginTimeout();
    }

    @Override
    public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        if (iface.isInstance(delegate)) {
            return iface.cast(delegate);
        }
        return delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || iface.isInstance(delegate) || delegate.isWrapperFor(iface);
    }

    private Connection wrapConnection(Connection delegateConnection) {
        if (mode == Mode.OFF) {
            return delegateConnection;
        }
        ConnectionState state = new ConnectionState(delegateConnection);
        Connection proxy = (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[] { Connection.class },
            new ConnectionInvocationHandler(state)
        );
        state.proxy = proxy;
        return proxy;
    }

    private boolean isPostgres(Connection delegateConnection) {
        Boolean cached = postgresFlag.get();
        if (cached != null) {
            return cached;
        }
        boolean detected = false;
        try {
            String product = delegateConnection.getMetaData().getDatabaseProductName();
            detected = product != null && product.toLowerCase(Locale.ROOT).contains("postgres");
        } catch (SQLException ex) {
            LOG.debug("Unable to inspect database product name for write transaction guard: {}", ex.getMessage());
        }
        postgresFlag.compareAndSet(null, detected);
        return postgresFlag.get();
    }

    private Kind checkBeforeExecute(ConnectionState state, String sql, boolean callable) throws SQLException {
        Kind kind = callable ? Kind.WRITE_DML_DDL : JdbcWriteSqlClassifier.classify(sql);
        if (kind == Kind.READ_ONLY) {
            return kind;
        }
        boolean txActive = TransactionSynchronizationManager.isActualTransactionActive();
        if (!txActive) {
            if (!state.isAutoCommit()) {
                reportViolation(
                    "NO_ACTIVE_TRANSACTION",
                    kind == Kind.TRANSACTION_LOCK
                        ? "Transaction-scoped lock SQL executed without an active Spring transaction on an auto-commit=false connection; lock will be dropped immediately on pool return"
                        : "Write SQL executed without an active Spring transaction on an auto-commit=false connection; Hikari will roll it back when the connection returns to the pool",
                    sql
                );
            }
            return kind;
        }

        if (kind == Kind.WRITE_DML_DDL && TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            reportViolation(
                "READ_ONLY_TRANSACTION",
                "Write SQL executed inside a readOnly=true Spring transaction",
                sql
            );
        }
        return kind;
    }

    private void checkPgTxidAfterReadOnly(ConnectionState state, Statement delegateStatement, String sql) {
        if (!verifyPgTxid || mode == Mode.OFF) {
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return;
        }
        try {
            if (state.isAutoCommit() || !isPostgres(state.delegate)) {
                return;
            }
            if (delegateStatement.getFetchSize() > 0) {
                return;
            }
            Object xid = null;
            try (
                Statement probe = state.delegate.createStatement();
                ResultSet rs = probe.executeQuery("SELECT txid_current_if_assigned()")
            ) {
                if (rs.next()) {
                    xid = rs.getObject(1);
                }
            }
            if (xid != null) {
                reportViolation(
                    "UNCOMMITTED_PG_TXID",
                    "SQL classified as read-only assigned PostgreSQL transaction ID " + xid
                        + " without an active Spring transaction (e.g. mutating database function); Hikari will roll it back on pool return",
                    sql
                );
            }
        } catch (IllegalStateException violation) {
            throw violation;
        } catch (SQLException ex) {
            LOG.debug("Skipping PostgreSQL txid probe after SQL execution: {}", ex.getMessage());
        }
    }

    private void reportViolation(String reason, String explanation, String sql) {
        String caller = findCallerFrame();
        String sqlPreview = JdbcWriteSqlClassifier.abbreviate(sql, 240);
        String message = "[jdbc-write-tx-guard] " + reason + ": " + explanation
            + " | caller=" + caller
            + " | sql=" + sqlPreview;

        if (mode == Mode.FAIL) {
            throw new IllegalStateException(message);
        }
        if (mode == Mode.WARN && shouldEmitWarn(reason, caller, sql)) {
            LOG.warn("{} | trace={}", message, summarizeAppFrames());
        }
    }

    private boolean shouldEmitWarn(String reason, String caller, String sql) {
        if (warnDedupSeconds <= 0L) {
            return true;
        }
        String key = reason + "|" + caller + "|" + JdbcWriteSqlClassifier.dedupFingerprint(sql);
        Instant now = Instant.now();
        Instant previous = warnDeduplication.get(key);
        if (previous != null && now.isBefore(previous.plusSeconds(warnDedupSeconds))) {
            return false;
        }
        if (warnDeduplication.size() >= MAX_WARN_DEDUP_ENTRIES) {
            Instant cutoff = now.minusSeconds(warnDedupSeconds);
            warnDeduplication.entrySet().removeIf(entry -> entry.getValue().isBefore(cutoff));
            if (warnDeduplication.size() >= MAX_WARN_DEDUP_ENTRIES) {
                warnDeduplication.clear();
            }
        }
        warnDeduplication.put(key, now);
        return true;
    }

    private static boolean isGuardFrame(String className) {
        return className.equals(GUARD_CLASS_NAME) || className.startsWith(GUARD_CLASS_NAME + "$");
    }

    private static String findCallerFrame() {
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            String cls = frame.getClassName();
            if (cls.startsWith(APP_PACKAGE_PREFIX) && !isGuardFrame(cls)) {
                return shortClassName(cls) + "." + frame.getMethodName()
                    + (frame.getLineNumber() > 0 ? ":" + frame.getLineNumber() : "");
            }
        }
        return "unknown";
    }

    private static String summarizeAppFrames() {
        List<String> frames = new ArrayList<>();
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            String cls = frame.getClassName();
            if (cls.startsWith(APP_PACKAGE_PREFIX) && !isGuardFrame(cls)) {
                frames.add(
                    shortClassName(cls) + "." + frame.getMethodName()
                        + (frame.getLineNumber() > 0 ? ":" + frame.getLineNumber() : "")
                );
                if (frames.size() >= 6) {
                    break;
                }
            }
        }
        return String.join(" <- ", frames);
    }

    private static String shortClassName(String className) {
        int lastDot = className.lastIndexOf('.');
        return lastDot >= 0 ? className.substring(lastDot + 1) : className;
    }

    private static Object invokeDelegate(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            throw ex.getTargetException();
        }
    }

    private static final class ConnectionState {

        final Connection delegate;
        Connection proxy;
        Boolean cachedAutoCommit;

        ConnectionState(Connection delegate) {
            this.delegate = delegate;
        }

        boolean isAutoCommit() throws SQLException {
            if (cachedAutoCommit == null) {
                cachedAutoCommit = delegate.getAutoCommit();
            }
            return cachedAutoCommit;
        }
    }

    private final class ConnectionInvocationHandler implements InvocationHandler {

        private final ConnectionState state;

        ConnectionInvocationHandler(ConnectionState state) {
            this.state = state;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("equals".equals(name) && args != null && args.length == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name) && (args == null || args.length == 0)) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(name) && (args == null || args.length == 0)) {
                return "JdbcWriteTransactionGuardConnection(" + state.delegate + ")";
            }
            if ("unwrap".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                if (iface.isInstance(proxy)) {
                    return iface.cast(proxy);
                }
                if (iface.isInstance(state.delegate)) {
                    return iface.cast(state.delegate);
                }
            }
            if ("isWrapperFor".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                if (iface.isInstance(proxy) || iface.isInstance(state.delegate)) {
                    return true;
                }
            }

            Object result = invokeDelegate(state.delegate, method, args);

            if ("setAutoCommit".equals(name) && args != null && args.length == 1 && args[0] instanceof Boolean flag) {
                state.cachedAutoCommit = flag;
                return result;
            }
            if ("createStatement".equals(name) && result instanceof Statement stmt) {
                return wrapStatement(stmt, null, false);
            }
            if ("prepareStatement".equals(name) && result instanceof PreparedStatement ps) {
                String sql = args != null && args.length > 0 && args[0] instanceof String s ? s : null;
                return wrapStatement(ps, sql, false);
            }
            if ("prepareCall".equals(name) && result instanceof CallableStatement cs) {
                String sql = args != null && args.length > 0 && args[0] instanceof String s ? s : null;
                return wrapStatement(cs, sql, true);
            }
            return result;
        }

        private Statement wrapStatement(Statement delegateStmt, String preparedSql, boolean callable) {
            Class<?> iface;
            if (delegateStmt instanceof CallableStatement) {
                iface = CallableStatement.class;
            } else if (delegateStmt instanceof PreparedStatement) {
                iface = PreparedStatement.class;
            } else {
                iface = Statement.class;
            }
            return (Statement) Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[] { iface },
                new StatementInvocationHandler(state, delegateStmt, preparedSql, callable)
            );
        }
    }

    private final class StatementInvocationHandler implements InvocationHandler {

        private final ConnectionState state;
        private final Statement delegate;
        private final String preparedSql;
        private final boolean callable;
        private final List<String> batchSqls = new ArrayList<>();

        StatementInvocationHandler(ConnectionState state, Statement delegate, String preparedSql, boolean callable) {
            this.state = state;
            this.delegate = delegate;
            this.preparedSql = preparedSql;
            this.callable = callable;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("equals".equals(name) && args != null && args.length == 1) {
                return proxy == args[0];
            }
            if ("hashCode".equals(name) && (args == null || args.length == 0)) {
                return System.identityHashCode(proxy);
            }
            if ("getConnection".equals(name) && (args == null || args.length == 0)) {
                return state.proxy;
            }
            if ("unwrap".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                if (iface.isInstance(proxy)) {
                    return iface.cast(proxy);
                }
                if (iface.isInstance(delegate)) {
                    return iface.cast(delegate);
                }
            }
            if ("isWrapperFor".equals(name) && args != null && args.length == 1 && args[0] instanceof Class<?> iface) {
                if (iface.isInstance(proxy) || iface.isInstance(delegate)) {
                    return true;
                }
            }

            if ("addBatch".equals(name)) {
                if (args != null && args.length == 1 && args[0] instanceof String sql) {
                    batchSqls.add(sql);
                }
                return invokeDelegate(delegate, method, args);
            }
            if ("clearBatch".equals(name)) {
                batchSqls.clear();
                return invokeDelegate(delegate, method, args);
            }
            if ("executeBatch".equals(name) || "executeLargeBatch".equals(name)) {
                try {
                    if (preparedSql != null) {
                        checkBeforeExecute(state, preparedSql, callable);
                    } else {
                        for (String batchSql : batchSqls) {
                            checkBeforeExecute(state, batchSql, false);
                        }
                    }
                    return invokeDelegate(delegate, method, args);
                } finally {
                    batchSqls.clear();
                }
            }

            if (isExecuteMethod(name)) {
                String sql = resolveExecutionSql(args);
                boolean isCall = callable && (args == null || args.length == 0 || !(args[0] instanceof String));
                Kind kind = checkBeforeExecute(state, sql, isCall);
                Object result = invokeDelegate(delegate, method, args);
                if (kind == Kind.READ_ONLY && sql != null) {
                    checkPgTxidAfterReadOnly(state, delegate, sql);
                }
                return result;
            }

            return invokeDelegate(delegate, method, args);
        }

        private String resolveExecutionSql(Object[] args) {
            if (args != null && args.length > 0 && args[0] instanceof String sql) {
                return sql;
            }
            return preparedSql;
        }

        private boolean isExecuteMethod(String name) {
            return "execute".equals(name)
                || "executeUpdate".equals(name)
                || "executeLargeUpdate".equals(name)
                || "executeQuery".equals(name);
        }
    }
}
