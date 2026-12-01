package com.yuzhi.dts.platform.service.ops;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.ThreadMXBean;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

/**
 * Lightweight JVM, OS, PostgreSQL, and peer-service Actuator metrics aggregator (v2.2.5 S10/T02).
 */
@Service
public class OpsSystemMonitorService {

    private static final Logger log = LoggerFactory.getLogger(OpsSystemMonitorService.class);
    private static final int MAX_HISTORY_POINTS = 60;

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final RestTemplate restTemplate;
    private final Deque<Map<String, Object>> history = new ArrayDeque<>();

    @Value("${dts.ops.peers.ingestion-metrics-url:http://dts-ingestion:8082/management/metrics}")
    private String ingestionMetricsUrl;

    @Value("${dts.ops.peers.dataservice-metrics-url:http://dts-dataservice:8083/management/metrics}")
    private String dataserviceMetricsUrl;

    @Value("${dts.ops.peers.analytics-metrics-url:http://dts-analytics:3000/actuator/metrics}")
    private String analyticsMetricsUrl;

    @Value("${dts.ops.peers.admin-metrics-url:http://dts-admin:8081/management/metrics}")
    private String adminMetricsUrl;

    @Autowired
    public OpsSystemMonitorService(DataSource dataSource, JdbcTemplate jdbcTemplate) {
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(1500);
        rf.setReadTimeout(1500);
        this.restTemplate = new RestTemplate(rf);
    }

    @Scheduled(fixedDelayString = "${dts.ops.metrics.sample-ms:60000}")
    public void sampleSnapshot() {
        try {
            Map<String, Object> point = captureCurrentPoint();
            synchronized (history) {
                history.addLast(point);
                while (history.size() > MAX_HISTORY_POINTS) {
                    history.removeFirst();
                }
            }
        } catch (Exception ex) {
            log.debug("Metrics sample skipped: {}", ex.getMessage());
        }
    }

    public double currentHeapUsagePct() {
        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = mem.getHeapMemoryUsage();
        long max = heap.getMax() > 0 ? heap.getMax() : heap.getCommitted();
        if (max <= 0) return 0.0;
        return Math.round((heap.getUsed() * 10000.0 / max)) / 100.0;
    }

    public double currentCpuLoadPct() {
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean sunOs) {
            double cpu = sunOs.getCpuLoad();
            if (cpu >= 0) {
                return Math.round(cpu * 10000.0) / 100.0;
            }
        }
        double avg = os.getSystemLoadAverage();
        int cpus = Math.max(1, os.getAvailableProcessors());
        return avg >= 0 ? Math.min(100.0, Math.round((avg / cpus) * 10000.0) / 100.0) : 0.0;
    }

    public Map<String, Object> getResourceSummary() {
        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = mem.getHeapMemoryUsage();
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();

        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("heapUsedMb", heap.getUsed() / (1024 * 1024));
        jvm.put("heapMaxMb", (heap.getMax() > 0 ? heap.getMax() : heap.getCommitted()) / (1024 * 1024));
        jvm.put("heapUsagePct", currentHeapUsagePct());
        jvm.put("liveThreads", threads.getThreadCount());
        jvm.put("availableProcessors", os.getAvailableProcessors());
        jvm.put("systemLoadAverage", os.getSystemLoadAverage());
        jvm.put("cpuUsagePct", currentCpuLoadPct());
        jvm.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000L);

        Map<String, Object> pool = new LinkedHashMap<>();
        if (dataSource instanceof HikariDataSource hikari) {
            HikariPoolMXBean mx = hikari.getHikariPoolMXBean();
            if (mx != null) {
                pool.put("activeConnections", mx.getActiveConnections());
                pool.put("idleConnections", mx.getIdleConnections());
                pool.put("totalConnections", mx.getTotalConnections());
                pool.put("threadsAwaitingConnection", mx.getThreadsAwaitingConnection());
            }
            pool.put("maximumPoolSize", hikari.getMaximumPoolSize());
        }

        Map<String, Object> database = queryPgStats();

        List<Map<String, Object>> services = List.of(
            Map.of(
                "service", "dts-platform",
                "status", "UP",
                "heapUsagePct", currentHeapUsagePct(),
                "cpuUsagePct", currentCpuLoadPct(),
                "threads", threads.getThreadCount()
            ),
            probePeer("dts-ingestion", ingestionMetricsUrl),
            probePeer("dts-dataservice", dataserviceMetricsUrl),
            probePeer("dts-analytics", analyticsMetricsUrl),
            probePeer("dts-admin", adminMetricsUrl)
        );

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("collectedAt", Instant.now().toString());
        resp.put("jvm", jvm);
        resp.put("connectionPool", pool);
        resp.put("database", database);
        resp.put("services", services);
        return resp;
    }

    public Map<String, Object> getPerformanceTrends() {
        List<Map<String, Object>> series;
        synchronized (history) {
            if (history.isEmpty()) {
                history.addLast(captureCurrentPoint());
            }
            series = new ArrayList<>(history);
        }
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("generatedAt", Instant.now().toString());
        resp.put("points", series);
        resp.put("latest", series.get(series.size() - 1));
        return resp;
    }

    private Map<String, Object> captureCurrentPoint() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("timestamp", Instant.now().toString());
        p.put("heapUsagePct", currentHeapUsagePct());
        p.put("cpuUsagePct", currentCpuLoadPct());
        p.put("liveThreads", ManagementFactory.getThreadMXBean().getThreadCount());
        int activeConns = 0;
        if (dataSource instanceof HikariDataSource hikari && hikari.getHikariPoolMXBean() != null) {
            activeConns = hikari.getHikariPoolMXBean().getActiveConnections();
        }
        p.put("activeDbConnections", activeConns);
        return p;
    }

    private Map<String, Object> queryPgStats() {
        Map<String, Object> db = new LinkedHashMap<>();
        try {
            Long sizeBytes = jdbcTemplate.queryForObject("select pg_database_size(current_database())", Long.class);
            Integer activeSessions = jdbcTemplate.queryForObject(
                "select count(*) from pg_stat_activity where datname = current_database()",
                Integer.class
            );
            db.put("databaseSizeMb", sizeBytes != null ? Math.round(sizeBytes * 100.0 / (1024 * 1024)) / 100.0 : null);
            db.put("activeSessions", activeSessions != null ? activeSessions : 0);
            db.put("status", "UP");
        } catch (Exception ex) {
            db.put("status", "UNAVAILABLE");
            db.put("message", ex.getMessage());
        }
        return db;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> probePeer(String serviceName, String metricsBaseUrl) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("service", serviceName);
        if (!StringUtils.hasText(metricsBaseUrl)) {
            info.put("status", "UNCONFIGURED");
            return info;
        }
        try {
            Double used = fetchMetricValue(metricsBaseUrl + "/jvm.memory.used");
            Double max = fetchMetricValue(metricsBaseUrl + "/jvm.memory.max");
            Double cpu = fetchMetricValue(metricsBaseUrl + "/process.cpu.usage");
            Double threads = fetchMetricValue(metricsBaseUrl + "/jvm.threads.live");
            info.put("status", "UP");
            info.put("heapUsagePct", (used != null && max != null && max > 0) ? Math.round((used * 10000.0 / max)) / 100.0 : null);
            info.put("cpuUsagePct", cpu != null ? Math.round(cpu * 10000.0) / 100.0 : null);
            info.put("threads", threads != null ? threads.intValue() : null);
        } catch (Exception ex) {
            info.put("status", "UNREACHABLE");
        }
        return info;
    }

    @SuppressWarnings("unchecked")
    private Double fetchMetricValue(String url) {
        Map<String, Object> body = restTemplate.getForObject(url, Map.class);
        if (body == null) return null;
        Object measurements = body.get("measurements");
        if (measurements instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> m) {
            Object v = m.get("value");
            if (v instanceof Number n) return n.doubleValue();
        }
        return null;
    }
}
