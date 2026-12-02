package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class JdbcDetailsResolver {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcDetailsResolver.class);

    private final PlatformInfraClient platformInfraClient;
    private final String pgHost;

    public JdbcDetailsResolver(PlatformInfraClient platformInfraClient, @Value("${PG_HOST:dts-pg}") String pgHost) {
        this.platformInfraClient = platformInfraClient;
        this.pgHost = pgHost;
    }

    public JdbcDetails resolve(String engine, JsonNode details) {
        if (details == null || !details.isObject()) {
            throw new IllegalArgumentException("details must be a map");
        }

        String platformId = resolvePlatformDataSourceId(details);
        if (platformId != null) {
            UUID id = parsePlatformUuid(platformId);
            PlatformInfraClient.DataSourceDetail detail = platformInfraClient.fetchDataSourceDetail(id);
            String jdbcUrl = normalizePlatformJdbcUrl(detail.jdbcUrl());
            if (!StringUtils.hasText(jdbcUrl)) {
                throw new IllegalArgumentException("平台数据源未配置 JDBC URL");
            }
            String username = detail.username();
            String password = resolvePlatformPassword(detail.secrets());
            String driverClassName = resolvePlatformDriverClass(detail, jdbcUrl);
            return new JdbcDetails(jdbcUrl, username, password, driverClassName);
        }

        if (engine == null || engine.isBlank()) {
            throw new IllegalArgumentException("engine is required");
        }

        String normalizedEngine = engine.trim().toLowerCase(Locale.ROOT);
        String jdbcUrl = firstText(details, "jdbc-url", "jdbc_url", "jdbcUrl", "url");
        if (jdbcUrl != null && jdbcUrl.startsWith("dbc:")) {
            jdbcUrl = "jdbc:" + jdbcUrl.substring(4);
        }
        String username = firstText(details, "user", "username");
        String password = firstText(details, "password");
        String explicitDriver = firstText(details, "driverClass", "driver-class", "driver_class", "driver");

        if (jdbcUrl == null && ("postgres".equals(normalizedEngine) || "postgresql".equals(normalizedEngine) || "pg".equals(normalizedEngine))) {
            String host = firstText(details, "host");
            Integer port = firstInt(details, "port").orElse(5432);
            String dbName = firstText(details, "dbname", "db", "database");
            if (host == null || dbName == null) {
                throw new IllegalArgumentException("Postgres database requires details.host and details.dbname");
            }
            jdbcUrl = "jdbc:postgresql://%s:%d/%s".formatted(host, port, dbName);
        }

        if (jdbcUrl == null && ("mysql".equals(normalizedEngine) || "mariadb".equals(normalizedEngine))) {
            String host = firstText(details, "host");
            Integer port = firstInt(details, "port").orElse(3306);
            String dbName = firstText(details, "dbname", "db", "database");
            if (host == null || dbName == null) {
                throw new IllegalArgumentException("MySQL database requires details.host and details.dbname");
            }
            jdbcUrl = "jdbc:mysql://%s:%d/%s".formatted(host, port, dbName);
        }

        if (jdbcUrl == null && "oracle".equals(normalizedEngine)) {
            String host = firstText(details, "host");
            Integer port = firstInt(details, "port").orElse(1521);
            String serviceName = firstText(details, "service-name", "service_name", "serviceName", "service");
            String sid = firstText(details, "sid", "database");
            if (host == null) {
                throw new IllegalArgumentException("Oracle database requires details.host");
            }
            if (serviceName != null) {
                jdbcUrl = "jdbc:oracle:thin:@//%s:%d/%s".formatted(host, port, serviceName);
            } else if (sid != null) {
                jdbcUrl = "jdbc:oracle:thin:@%s:%d:%s".formatted(host, port, sid);
            } else {
                throw new IllegalArgumentException("Oracle database requires details.service-name or details.sid");
            }
        }

        if (jdbcUrl == null && ("sqlserver".equals(normalizedEngine) || "mssql".equals(normalizedEngine))) {
            String host = firstText(details, "host");
            Integer port = firstInt(details, "port").orElse(1433);
            String dbName = firstText(details, "dbname", "db", "database", "databaseName");
            if (host == null || dbName == null) {
                throw new IllegalArgumentException("SQL Server database requires details.host and details.dbname");
            }
            jdbcUrl = "jdbc:sqlserver://%s:%d;databaseName=%s".formatted(host, port, dbName);
        }

        if (jdbcUrl == null && ("dm".equals(normalizedEngine) || "dameng".equals(normalizedEngine) || "dm8".equals(normalizedEngine) || "dameng8".equals(normalizedEngine))) {
            String host = firstText(details, "host");
            Integer port = firstInt(details, "port").orElse(5236);
            String schema = firstText(details, "schema", "dbname", "db", "database");
            if (host == null) {
                throw new IllegalArgumentException("DM database requires details.host");
            }
            jdbcUrl = schema != null
                ? "jdbc:dm://%s:%d/%s".formatted(host, port, schema)
                : "jdbc:dm://%s:%d".formatted(host, port);
        }

        if (jdbcUrl == null && ("kingbase".equals(normalizedEngine) || "kingbase8".equals(normalizedEngine) || "kingbasees".equals(normalizedEngine))) {
            String host = firstText(details, "host");
            Integer port = firstInt(details, "port").orElse(54321);
            String dbName = firstText(details, "dbname", "db", "database");
            if (host == null || dbName == null) {
                throw new IllegalArgumentException("Kingbase database requires details.host and details.dbname");
            }
            jdbcUrl = "jdbc:kingbase8://%s:%d/%s".formatted(host, port, dbName);
        }

        if (jdbcUrl == null && ("opengauss".equals(normalizedEngine) || "gaussdb".equals(normalizedEngine))) {
            String host = firstText(details, "host");
            Integer port = firstInt(details, "port").orElse(5432);
            String dbName = firstText(details, "dbname", "db", "database");
            if (host == null || dbName == null) {
                throw new IllegalArgumentException("openGauss database requires details.host and details.dbname");
            }
            jdbcUrl = "jdbc:opengauss://%s:%d/%s".formatted(host, port, dbName);
        }

        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("Missing details.jdbc-url for engine=" + engine);
        }

        String driverClassName = StringUtils.hasText(explicitDriver)
            ? explicitDriver.trim()
            : inferDriverClassName(jdbcUrl, normalizedEngine);
        return new JdbcDetails(jdbcUrl, username, password, driverClassName);
    }

    private static String firstText(JsonNode node, String... fieldNames) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String name : fieldNames) {
            JsonNode value = node.get(name);
            if (value != null && value.isTextual()) {
                String text = value.asText();
                if (text != null && !text.isBlank()) {
                    return text;
                }
            }
        }
        return null;
    }

    private static Optional<Integer> firstInt(JsonNode node, String... fieldNames) {
        if (node == null || !node.isObject()) {
            return Optional.empty();
        }
        for (String name : fieldNames) {
            JsonNode value = node.get(name);
            if (value == null) {
                continue;
            }
            if (value.canConvertToInt()) {
                return Optional.of(value.asInt());
            }
            if (value.isTextual()) {
                try {
                    return Optional.of(Integer.parseInt(value.asText()));
                } catch (NumberFormatException ignore) {
                    // ignore
                }
            }
        }
        return Optional.empty();
    }

    private String resolvePlatformDataSourceId(JsonNode details) {
        String direct = firstText(details, "platformDataSourceId", "platform_data_source_id", "platformDataSourceID");
        if (StringUtils.hasText(direct)) {
            return direct.trim();
        }
        JsonNode platform = details.get("platform");
        if (platform != null && platform.isObject()) {
            String nested = firstText(platform, "dataSourceId", "datasourceId", "id");
            if (StringUtils.hasText(nested)) {
                return nested.trim();
            }
        }
        return null;
    }

    private UUID parsePlatformUuid(String raw) {
        try {
            return UUID.fromString(raw.trim());
        } catch (Exception ex) {
            throw new IllegalArgumentException("无效的平台数据源 ID: " + raw);
        }
    }

    private String resolvePlatformPassword(Map<String, Object> secrets) {
        if (secrets == null || secrets.isEmpty()) {
            return null;
        }
        Object pwd = secrets.get("password");
        if (pwd == null) {
            pwd = secrets.get("pwd");
        }
        if (pwd == null) {
            pwd = secrets.get("pass");
        }
        if (pwd == null) {
            return null;
        }
        String text = pwd.toString().trim();
        return text.isEmpty() ? null : text;
    }

    /**
     * The admin default biadmin data-lake may expose an ephemeral docker bridge IP.
     * Convert it to PG_HOST so analytics remains stable across container IP changes.
     */
    private String normalizePlatformJdbcUrl(String rawJdbcUrl) {
        if (!StringUtils.hasText(rawJdbcUrl)) {
            return rawJdbcUrl;
        }
        String jdbcUrl = rawJdbcUrl.trim();
        String lower = jdbcUrl.toLowerCase();
        if (!lower.startsWith("jdbc:postgresql://") || !lower.contains("/biadmin")) {
            return jdbcUrl;
        }

        int hostStart = "jdbc:postgresql://".length();
        int slash = jdbcUrl.indexOf('/', hostStart);
        if (slash <= hostStart) {
            return jdbcUrl;
        }
        String hostPort = jdbcUrl.substring(hostStart, slash);
        if (!StringUtils.hasText(hostPort)) {
            return jdbcUrl;
        }

        String host = hostPort;
        String portPart = "";
        int colon = hostPort.lastIndexOf(':');
        if (colon > 0) {
            host = hostPort.substring(0, colon);
            portPart = hostPort.substring(colon);
        }

        if (!isDockerBridgeIpv4(host) || !StringUtils.hasText(pgHost)) {
            return jdbcUrl;
        }

        LOG.debug("Normalize platform JDBC host from {} to {} for biadmin", host, pgHost);
        return "jdbc:postgresql://" + pgHost.trim() + portPart + jdbcUrl.substring(slash);
    }

    private boolean isDockerBridgeIpv4(String host) {
        if (!StringUtils.hasText(host)) {
            return false;
        }
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        int first;
        int second;
        try {
            first = Integer.parseInt(parts[0]);
            second = Integer.parseInt(parts[1]);
        } catch (NumberFormatException ex) {
            return false;
        }
        return first == 172 && second >= 16 && second <= 31;
    }

    private String resolvePlatformDriverClass(PlatformInfraClient.DataSourceDetail detail, String jdbcUrl) {
        if (detail != null && detail.props() != null) {
            for (String key : new String[] { "driverClass", "driver_class", "driver" }) {
                Object value = detail.props().get(key);
                if (value != null && StringUtils.hasText(value.toString())) {
                    return value.toString().trim();
                }
            }
        }
        return inferDriverClassName(jdbcUrl, detail == null ? null : detail.type());
    }

    public static String inferDriverClassName(String jdbcUrl) {
        return inferDriverClassName(jdbcUrl, null);
    }

    public static String inferDriverClassName(String jdbcUrl, String engine) {
        if (StringUtils.hasText(jdbcUrl)) {
            String lower = jdbcUrl.trim().toLowerCase(Locale.ROOT);
            if (lower.startsWith("jdbc:postgresql:")) return "org.postgresql.Driver";
            if (lower.startsWith("jdbc:mysql:")) return "com.mysql.cj.jdbc.Driver";
            if (lower.startsWith("jdbc:mariadb:")) return "org.mariadb.jdbc.Driver";
            if (lower.startsWith("jdbc:oracle:")) return "oracle.jdbc.OracleDriver";
            if (lower.startsWith("jdbc:sqlserver:")) return "com.microsoft.sqlserver.jdbc.SQLServerDriver";
            if (lower.startsWith("jdbc:dm:")) return "dm.jdbc.driver.DmDriver";
            if (lower.startsWith("jdbc:kingbase8:") || lower.startsWith("jdbc:kingbase:")) return "com.kingbase8.Driver";
            if (lower.startsWith("jdbc:opengauss:")) return "org.opengauss.Driver";
            if (lower.startsWith("jdbc:clickhouse:")) return "com.clickhouse.jdbc.ClickHouseDriver";
            if (lower.startsWith("jdbc:hive2:")) return "org.apache.hive.jdbc.HiveDriver";
        }
        if (StringUtils.hasText(engine)) {
            String lower = engine.trim().toLowerCase(Locale.ROOT);
            return switch (lower) {
                case "postgres", "postgresql", "pg" -> "org.postgresql.Driver";
                case "mysql" -> "com.mysql.cj.jdbc.Driver";
                case "mariadb" -> "org.mariadb.jdbc.Driver";
                case "oracle" -> "oracle.jdbc.OracleDriver";
                case "sqlserver", "mssql" -> "com.microsoft.sqlserver.jdbc.SQLServerDriver";
                case "dm", "dameng", "dm8", "dameng8" -> "dm.jdbc.driver.DmDriver";
                case "kingbase", "kingbase8", "kingbasees" -> "com.kingbase8.Driver";
                case "opengauss", "gaussdb" -> "org.opengauss.Driver";
                case "clickhouse" -> "com.clickhouse.jdbc.ClickHouseDriver";
                case "hive" -> "org.apache.hive.jdbc.HiveDriver";
                default -> null;
            };
        }
        return null;
    }

    public record JdbcDetails(String jdbcUrl, String username, String password, String driverClassName) {
        public JdbcDetails(String jdbcUrl, String username, String password) {
            this(jdbcUrl, username, password, inferDriverClassName(jdbcUrl));
        }
    }
}
