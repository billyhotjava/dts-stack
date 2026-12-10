package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ExternalDatabaseDataSourceRegistry {

    private final AnalyticsDatabaseRepository databaseRepository;
    private final ObjectMapper objectMapper;
    private final JdbcDetailsResolver jdbcDetailsResolver;

    private final String sessionTimeZone;

    private final Map<Long, DataSourceEntry> dataSources = new ConcurrentHashMap<>();

    public ExternalDatabaseDataSourceRegistry(
            AnalyticsDatabaseRepository databaseRepository,
            ObjectMapper objectMapper,
            JdbcDetailsResolver jdbcDetailsResolver,
            @Value("${dts.analytics.jdbc.session-time-zone:}") String sessionTimeZone) {
        this.databaseRepository = databaseRepository;
        this.objectMapper = objectMapper;
        this.jdbcDetailsResolver = jdbcDetailsResolver;
        this.sessionTimeZone = validSessionTimeZone(sessionTimeZone);
    }

    // The JVM runs in UTC (LocaleConfiguration) and PgJDBC sends that zone as the session TimeZone,
    // so CURRENT_DATE in screen SQL would follow the UTC day. Use the deployment time zone instead.
    private static String validSessionTimeZone(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String zone = value.trim();
        if (!ZoneId.getAvailableZoneIds().contains(zone)) {
            throw new IllegalStateException("dts.analytics.jdbc.session-time-zone 不是有效的时区名称（如 Asia/Shanghai）：" + zone);
        }
        return zone;
    }

    public HikariDataSource get(long databaseId) {
        AnalyticsDatabase database = databaseRepository
                .findById(databaseId)
                .orElseThrow(() -> new IllegalArgumentException("Database not found: " + databaseId));
        String fingerprint = database.getEngine() + ":" + database.getDetailsJson();

        DataSourceEntry cached = dataSources.get(databaseId);
        if (cached != null && cached.fingerprint().equals(fingerprint)) {
            return cached.dataSource();
        }

        JdbcDetailsResolver.JdbcDetails jdbcDetails = parseJdbcDetails(database);
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcDetails.jdbcUrl());
        if (jdbcDetails.username() != null) {
            config.setUsername(jdbcDetails.username());
        }
        if (jdbcDetails.password() != null) {
            config.setPassword(jdbcDetails.password());
        }
        config.setPoolName("analytics-db-" + databaseId);
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(10_000);
        config.setValidationTimeout(5_000);
        config.setIdleTimeout(60_000);
        config.setMaxLifetime(5 * 60_000L);
        // Avoid fail-fast startup exceptions when external DB is temporarily unavailable.
        // Connection failures should surface on query execution as SQL exceptions.
        config.setInitializationFailTimeout(-1);
        if (sessionTimeZone != null && jdbcDetails.jdbcUrl().startsWith("jdbc:postgresql:")) {
            config.setConnectionInitSql("SET TIME ZONE '" + sessionTimeZone + "'");
        }

        HikariDataSource created = new HikariDataSource(config);
        DataSourceEntry entry = new DataSourceEntry(fingerprint, created);

        DataSourceEntry previous = dataSources.put(databaseId, entry);
        if (previous != null) {
            previous.dataSource().close();
        }

        return created;
    }

    private JdbcDetailsResolver.JdbcDetails parseJdbcDetails(AnalyticsDatabase database) {
        JsonNode details;
        try {
            details = objectMapper.readTree(database.getDetailsJson());
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid database details_json for db " + database.getId(), e);
        }
        return jdbcDetailsResolver.resolve(database.getEngine(), details);
    }

    public void evict(long databaseId) {
        DataSourceEntry removed = dataSources.remove(databaseId);
        if (removed != null) {
            removed.dataSource().close();
        }
    }

    @PreDestroy
    public void shutdown() {
        for (DataSourceEntry entry : dataSources.values()) {
            entry.dataSource().close();
        }
        dataSources.clear();
    }

    private record DataSourceEntry(String fingerprint, HikariDataSource dataSource) {}
}
