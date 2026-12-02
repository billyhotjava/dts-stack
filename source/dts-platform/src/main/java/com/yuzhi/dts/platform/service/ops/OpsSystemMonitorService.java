package com.yuzhi.dts.platform.service.ops;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.ThreadMXBean;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

/**
 * Lightweight JVM, OS, Disk, HTTP latency, PostgreSQL, and peer-service Actuator metrics aggregator (v2.2.5 S10/T02).
 */
@Service
public class OpsSystemMonitorService {

    private static final Logger log = LoggerFactory.getLogger(OpsSystemMonitorService.class);
    private static final int MAX_HISTORY_POINTS = 60;

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final MeterRegistry meterRegistry;
    private final RestTemplate restTemplate;
    private final Deque<Map<String, Object>> history = new ArrayDeque<>();

    @Value("${dts.ops.metrics.disk-path:/}")
    private String diskMonitorPath = "/";

    @Value("${dts.ops.peers.ingestion-metrics-url:http://dts-ingestion:8082/management/metrics}")
    private String ingestionMetricsUrl;

    @Value("${dts.ops.peers.dataservice-metrics-url:http://dts-dataservice:8083/management/metrics}")
    private String dataserviceMetricsUrl;

    @Value("${dts.ops.peers.analytics-metrics-url:http://dts-analytics:3000/actuator/metrics}")
    private String analyticsMetricsUrl;

    @Value("${dts.ops.peers.admin-metrics-url:http://dts-admin:8081/management/metrics}")
    private String adminMetricsUrl;

    @Autowired
    public OpsSystemMonitorService(
        DataSource dataSource,
        JdbcTemplate jdbcTemplate,
        ObjectProvider<MeterRegistry> meterRegistryProvider
    ) {
        this(dataSource, jdbcTemplate, meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null);
    }

    public OpsSystemMonitorService(DataSource dataSource, JdbcTemplate jdbcTemplate) {
        this(dataSource, jdbcTemplate, (MeterRegistry) null);
    }

    public OpsSystemMonitorService(
        DataSource dataSource,
        JdbcTemplate jdbcTemplate,
        @Nullable MeterRegistry meterRegistry
    ) {
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
        this.meterRegistry = meterRegistry;
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(1500);
        rf.setReadTimeout(1500);
        this.restTemplate = new RestTemplate(rf);
    }

    public void setDiskMonitorPath(String diskMonitorPath) {
        this.diskMonitorPath = StringUtils.hasText(diskMonitorPath) ? diskMonitorPath.trim() : "/";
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

    public Map<String, Object> currentDiskStats() {
        String pathStr = StringUtils.hasText(diskMonitorPath) ? diskMonitorPath.trim() : "/";
        File target = Path.of(pathStr).toFile();
        if (!target.exists()) {
            target = Path.of("/").toFile();
        }
        long totalBytes = target.getTotalSpace();
        long usableBytes = target.getUsableSpace();
        long usedBytes = Math.max(0L, totalBytes - usableBytes);
        double totalGb = round2(totalBytes / (1024.0 * 1024.0 * 1024.0));
        double usableGb = round2(usableBytes / (1024.0 * 1024.0 * 1024.0));
        double usedGb = round2(usedBytes / (1024.0 * 1024.0 * 1024.0));
        double diskUsagePct = totalBytes > 0 ? round2((usedBytes * 100.0) / totalBytes) : 0.0;

        Map<String, Object> disk = new LinkedHashMap<>();
        disk.put("path", target.getAbsolutePath());
        disk.put("totalGb", totalGb);
        disk.put("usableGb", usableGb);
        disk.put("usedGb", usedGb);
        disk.put("diskUsagePct", diskUsagePct);
        return disk;
    }

    public double currentDiskUsagePct() {
        Object pct = currentDiskStats().get("diskUsagePct");
        return pct instanceof Number n ? n.doubleValue() : 0.0;
    }

    public Map<String, Object> currentApiLatencyStats() {
        Map<String, Object> latency = new LinkedHashMap<>();
        if (meterRegistry == null) {
            latency.put("requestCount", 0L);
            latency.put("avgLatencyMs", 0.0);
            latency.put("maxLatencyMs", 0.0);
            return latency;
        }
        Collection<Timer> timers = meterRegistry.find("http.server.requests").timers();
        long totalCount = 0L;
        double totalTimeMs = 0.0;
        double maxTimeMs = 0.0;
        for (Timer timer : timers) {
            if (timer == null) continue;
            totalCount += timer.count();
            totalTimeMs += timer.totalTime(TimeUnit.MILLISECONDS);
            double max = timer.max(TimeUnit.MILLISECONDS);
            if (max > maxTimeMs) {
                maxTimeMs = max;
            }
        }
        double avgLatencyMs = totalCount > 0 ? round2(totalTimeMs / totalCount) : 0.0;
        latency.put("requestCount", totalCount);
        latency.put("avgLatencyMs", avgLatencyMs);
        latency.put("maxLatencyMs", round2(maxTimeMs));
        return latency;
    }

    public double currentApiAvgLatencyMs() {
        Object avg = currentApiLatencyStats().get("avgLatencyMs");
        return avg instanceof Number n ? n.doubleValue() : 0.0;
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

        Map<String, Object> disk = currentDiskStats();
        Map<String, Object> apiLatency = currentApiLatencyStats();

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

        Map<String, Object> platformService = new LinkedHashMap<>();
        platformService.put("service", "dts-platform");
        platformService.put("status", "UP");
        platformService.put("heapUsagePct", currentHeapUsagePct());
        platformService.put("cpuUsagePct", currentCpuLoadPct());
        platformService.put("diskUsagePct", disk.get("diskUsagePct"));
        platformService.put("avgLatencyMs", apiLatency.get("avgLatencyMs"));
        platformService.put("threads", threads.getThreadCount());

        List<Map<String, Object>> services = List.of(
            platformService,
            probePeer("dts-ingestion", ingestionMetricsUrl),
            probePeer("dts-dataservice", dataserviceMetricsUrl),
            probePeer("dts-analytics", analyticsMetricsUrl),
            probePeer("dts-admin", adminMetricsUrl)
        );

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("collectedAt", Instant.now().toString());
        resp.put("jvm", jvm);
        resp.put("disk", disk);
        resp.put("apiLatency", apiLatency);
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
        Map<String, Object> apiLatency = currentApiLatencyStats();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("timestamp", Instant.now().toString());
        p.put("heapUsagePct", currentHeapUsagePct());
        p.put("cpuUsagePct", currentCpuLoadPct());
        p.put("diskUsagePct", currentDiskUsagePct());
        p.put("avgLatencyMs", apiLatency.get("avgLatencyMs"));
        p.put("maxLatencyMs", apiLatency.get("maxLatencyMs"));
        p.put("requestCount", apiLatency.get("requestCount"));
        p.put("liveThreads", ManagementFactory.getThreadMXBean().getThreadCount());
        int activeConns = 0;
        if (dataSource instanceof HikariDataSource hikari && hikari.getHikariPoolMXBean() != null) {
            activeConns = hikari.getHikariPoolMXBean().getActiveConnections();
        }
        p.put("activeDbConnections", activeConns);
        return p;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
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
