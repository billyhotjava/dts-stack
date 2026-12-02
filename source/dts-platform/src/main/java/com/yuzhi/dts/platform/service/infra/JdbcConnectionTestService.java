package com.yuzhi.dts.platform.service.infra;

import com.yuzhi.dts.platform.web.rest.infra.JdbcConnectionTestRequest;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class JdbcConnectionTestService {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcConnectionTestService.class);
    private static final Set<String> REGISTERED_DRIVERS = ConcurrentHashMap.newKeySet();
    private static final Pattern SEMVER_LIKE = Pattern.compile("^[0-9]+(?:\\.[0-9A-Za-z_-]+)*$");

    private final HiveConnectionService hiveConnectionService;

    @Value("${dts.jdbc.login-timeout-seconds:20}")
    private int loginTimeoutSeconds;

    public JdbcConnectionTestService(HiveConnectionService hiveConnectionService) {
        this.hiveConnectionService = hiveConnectionService;
    }

    public HiveConnectionTestResult testConnection(JdbcConnectionTestRequest request) {
        Objects.requireNonNull(request, "request");
        long start = System.nanoTime();
        String url = StringUtils.trimWhitespace(request.getJdbcUrl());
        if (!StringUtils.hasText(url)) {
            return HiveConnectionTestResult.failure("JDBC URL 不能为空", 0L, "VALIDATION", "填写 JDBC URL 后重新测试。");
        }

        ClassLoader previousCl = Thread.currentThread().getContextClassLoader();
        ClassLoader jdbcLoader = null;
        String loaderWarning = null;
        String rawDriverHint = StringUtils.trimWhitespace(request.getDriverVersion());
        String driverHint = normalizeDriverHint(rawDriverHint);
        try {
            jdbcLoader = hiveConnectionService != null ? hiveConnectionService.resolveJdbcDriverClassLoader(driverHint) : null;
        } catch (IllegalArgumentException ex) {
            // For JDBC tests, treat unresolved external driver as a soft warning and keep trying with classpath/default drivers.
            loaderWarning = ex.getMessage();
            LOG.warn("JDBC test driver hint '{}' unresolved, fallback to default classpath: {}", rawDriverHint, ex.getMessage());
            jdbcLoader = null;
        }
        if (jdbcLoader != null) {
            Thread.currentThread().setContextClassLoader(jdbcLoader);
        }
        try {
            try {
                DriverManager.setLoginTimeout(Math.max(1, loginTimeoutSeconds));
            } catch (Throwable ignored) {}

            String driverClass = StringUtils.trimWhitespace(request.getDriverClass());
            if (!StringUtils.hasText(driverClass)) {
                driverClass = inferDriverClass(url);
            }

            if (StringUtils.hasText(driverClass)) {
                try {
                    Class<?> driverClazz = jdbcLoader != null
                        ? Class.forName(driverClass, true, jdbcLoader)
                        : Class.forName(driverClass);
                    registerDriverIfNeeded(driverClazz);
                } catch (Throwable ex) {
                    LOG.warn("Failed to load JDBC driver class {}: {}", driverClass, ex.getMessage());
                }
            }

            Properties props = new Properties();
            if (StringUtils.hasText(request.getUsername())) {
                props.setProperty("user", request.getUsername());
            }
            if (StringUtils.hasText(request.getPassword())) {
                props.setProperty("password", request.getPassword());
            }
            // Add short connect timeout for PostgreSQL-compatible drivers to avoid long hangs in UI tests.
            String lowerUrl = url.toLowerCase(Locale.ROOT);
            if (
                (lowerUrl.startsWith("jdbc:postgresql:") ||
                    lowerUrl.startsWith("jdbc:kingbase8:") ||
                    lowerUrl.startsWith("jdbc:kingbase:") ||
                    lowerUrl.startsWith("jdbc:opengauss:")) &&
                !props.containsKey("connectTimeout")
            ) {
                props.setProperty("connectTimeout", "5");
            }
            request.getJdbcProperties().forEach((k, v) -> {
                if (k != null && v != null) {
                    props.setProperty(k, v);
                }
            });

            long connectStart = System.nanoTime();
            try (Connection connection = props.isEmpty() ? DriverManager.getConnection(url) : DriverManager.getConnection(url, props)) {
                long connectMillis = elapsedMillis(connectStart);
                DatabaseMetaData meta = connection.getMetaData();
                runValidationQuery(connection, request.getTestQuery());
                List<String> warnings = collectWarnings(connection.getWarnings());
                if (StringUtils.hasText(loaderWarning)) {
                    warnings.add("驱动提示已忽略并回退默认加载: " + loaderWarning);
                }
                return HiveConnectionTestResult.success(
                    "连接成功",
                    connectMillis,
                    safe(meta::getDatabaseProductVersion),
                    safe(meta::getDriverVersion),
                    warnings
                );
            }
        } catch (Exception ex) {
            LOG.debug("JDBC connection test failed. url={}, driverClass={}", url, request.getDriverClass(), ex);
            String message = sanitizeMessage(ex);
            return HiveConnectionTestResult.failure(message, elapsedMillis(start), classifyError(ex, message), suggestFix(ex, message));
        } finally {
            Thread.currentThread().setContextClassLoader(previousCl);
        }
    }

    static String inferDriverClass(String jdbcUrl) {
        if (!StringUtils.hasText(jdbcUrl)) return null;
        String url = jdbcUrl.trim().toLowerCase(Locale.ROOT);
        if (url.startsWith("jdbc:dm:")) return "dm.jdbc.driver.DmDriver";
        if (url.startsWith("jdbc:kingbase8:") || url.startsWith("jdbc:kingbase:")) return "com.kingbase8.Driver";
        if (url.startsWith("jdbc:opengauss:")) return "org.opengauss.Driver";
        if (url.startsWith("jdbc:postgresql:")) return "org.postgresql.Driver";
        if (url.startsWith("jdbc:mysql:")) return "com.mysql.cj.jdbc.Driver";
        if (url.startsWith("jdbc:oracle:")) return "oracle.jdbc.OracleDriver";
        if (url.startsWith("jdbc:sqlserver:")) return "com.microsoft.sqlserver.jdbc.SQLServerDriver";
        if (url.startsWith("jdbc:hive2:") || url.startsWith("jdbc:inceptor") || url.startsWith("jdbc:inceptor2:")) {
            // Prefer the explicit external driver if configured in HiveConnectionService; otherwise rely on classpath.
            return "org.apache.hive.jdbc.HiveDriver";
        }
        return null;
    }

    private static String normalizeDriverHint(String rawHint) {
        if (!StringUtils.hasText(rawHint)) {
            return null;
        }
        String hint = rawHint.trim();
        String lower = hint.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jar")) {
            return hint;
        }
        // Pure semantic versions like 42.7.5 are metadata, not concrete jar hints.
        if (SEMVER_LIKE.matcher(hint).matches()) {
            return null;
        }
        return hint;
    }

    private void registerDriverIfNeeded(Class<?> driverClazz) throws Exception {
        if (driverClazz == null || !Driver.class.isAssignableFrom(driverClazz)) {
            return;
        }
        ClassLoader loader = driverClazz.getClassLoader();
        String driverName = driverClazz.getName();
        String key = driverName + "@" + Integer.toHexString(System.identityHashCode(loader));
        if (!REGISTERED_DRIVERS.add(key)) {
            return;
        }
        try {
            Driver driver = (Driver) driverClazz.getDeclaredConstructor().newInstance();
            DriverManager.registerDriver(new DriverShim(driver));
        } catch (SQLException ex) {
            REGISTERED_DRIVERS.remove(key);
            throw ex;
        }
    }

    private void runValidationQuery(Connection connection, String testQuery) throws Exception {
        String sql = StringUtils.hasText(testQuery) ? testQuery.trim() : "SELECT 1";
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static long elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private List<String> collectWarnings(SQLWarning warning) {
        List<String> warnings = new ArrayList<>();
        SQLWarning current = warning;
        int guard = 0;
        while (current != null && guard++ < 20) {
            String message = StringUtils.trimWhitespace(current.getMessage());
            if (StringUtils.hasText(message)) {
                warnings.add(message);
            }
            current = current.getNextWarning();
        }
        return warnings;
    }

    private static <T> T safe(ThrowingSupplier<T> supplier) {
        try {
            return supplier.get();
        } catch (Exception ignore) {
            return null;
        }
    }

    private static final class DriverShim implements Driver {
        private final Driver delegate;

        private DriverShim(Driver delegate) {
            this.delegate = delegate;
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            return delegate.connect(url, info);
        }

        @Override
        public boolean acceptsURL(String url) throws SQLException {
            return delegate.acceptsURL(url);
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) throws SQLException {
            return delegate.getPropertyInfo(url, info);
        }

        @Override
        public int getMajorVersion() {
            return delegate.getMajorVersion();
        }

        @Override
        public int getMinorVersion() {
            return delegate.getMinorVersion();
        }

        @Override
        public boolean jdbcCompliant() {
            return delegate.jdbcCompliant();
        }

        @Override
        public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return delegate.getParentLogger();
        }
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    private String sanitizeMessage(Throwable throwable) {
        if (throwable == null) {
            return "未知错误";
        }
        StringBuilder sb = new StringBuilder();
        if (throwable instanceof SQLException se) {
            if (se.getSQLState() != null && !se.getSQLState().isBlank()) {
                sb.append("SQLState=").append(se.getSQLState()).append("; ");
            }
            if (se.getErrorCode() != 0) {
                sb.append("ErrorCode=").append(se.getErrorCode()).append("; ");
            }
        }
        sb.append(oneLine(throwable));
        Throwable cause = throwable.getCause();
        int depth = 0;
        while (cause != null && cause != throwable && depth++ < 5) {
            String causeLine = oneLine(cause);
            if (!causeLine.isBlank() && sb.indexOf(causeLine) < 0) {
                sb.append(" | Caused by: ").append(causeLine);
            }
            cause = cause.getCause();
        }
        String msg = sb.toString();
        return msg.length() > 900 ? msg.substring(0, 900) : msg;
    }

    private String classifyError(Throwable throwable, String message) {
        String text = (message == null ? "" : message).toLowerCase(Locale.ROOT);
        if (throwable instanceof ClassNotFoundException || text.contains("no suitable driver") || text.contains("classnotfound")) {
            return "DRIVER";
        }
        if (text.contains("connection refused") || text.contains("timeout") || text.contains("unknown host") || text.contains("network")) {
            return "NETWORK";
        }
        if (text.contains("password") || text.contains("authentication") || text.contains("access denied") || text.contains("login failed")) {
            return "AUTH";
        }
        if (throwable instanceof SQLException se) {
            String state = se.getSQLState();
            if (state != null && state.startsWith("28")) {
                return "AUTH";
            }
            if (state != null && state.startsWith("08")) {
                return "NETWORK";
            }
            return "SQL";
        }
        return "UNKNOWN";
    }

    private String suggestFix(Throwable throwable, String message) {
        String type = classifyError(throwable, message);
        return switch (type) {
            case "DRIVER" -> "检查 JDBC 驱动是否已上传，并确认驱动主类和驱动文件/版本填写正确。";
            case "NETWORK" -> "检查主机、端口、防火墙、容器网络和数据库监听状态。";
            case "AUTH" -> "检查用户名、密码、认证方式和账号访问权限。";
            case "SQL" -> "检查测试 SQL、默认库/schema 权限以及数据库兼容性。";
            case "VALIDATION" -> "补齐必填连接参数后重新测试。";
            default -> "查看错误摘要并确认网络、驱动、账号和目标库状态。";
        };
    }

    private static String oneLine(Throwable t) {
        String msg = Optional.ofNullable(t.getMessage()).orElse("");
        msg = msg.replaceAll("\\s+", " ").trim();
        if (msg.isEmpty()) {
            return t.getClass().getSimpleName();
        }
        return msg;
    }
}
