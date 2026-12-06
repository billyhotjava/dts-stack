package com.yuzhi.dts.platform.service.ops;

import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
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
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
    private static final int MAX_METRIC_SNAPSHOTS = 720;
    static final String SERVICE_HEADER = "X-DTS-Service";
    static final String SERVICE_TOKEN_HEADER = "X-DTS-Service-Token";
    private static final String DEFAULT_SERVICE_NAME = "dts-platform";
    public static final String DEFAULT_INGESTION_METRICS_URL = "http://dts-ingestion:8083/management/metrics";
    public static final String DEFAULT_DATASERVICE_METRICS_URL = "http://dts-dataservice:8084/management/metrics";
    public static final String DEFAULT_ANALYTICS_METRICS_URL = "http://dts-analytics:3000/actuator/metrics";
    public static final String DEFAULT_ADMIN_METRICS_URL = "http://dts-admin:8081/management/metrics";
    public static final String DEFAULT_MDM_METRICS_URL = "http://dts-mdm:8089/management/metrics";

    public record MetricSnapshot(
        Instant timestamp,
        double heapUsagePct,
        double cpuUsagePct,
        double diskUsagePct,
        long httpRequestCount,
        double httpTotalTimeMs,
        long apiRequestCount,
        long apiServerErrorCount
    ) {}

    private record ApiLatencyRaw(
        long requestCount,
        double totalTimeMs,
        double avgLatencyMs,
        double maxLatencyMs
    ) {}

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final MeterRegistry meterRegistry;
    private final OpsApiRequestMetrics apiRequestMetrics;
    private final PlatformOutboundAdminProperties outboundAdminProperties;
    private final RestTemplate restTemplate;
    private final Clock clock;
    private final Deque<Map<String, Object>> history = new ArrayDeque<>();
    private final Deque<MetricSnapshot> metricSnapshots = new ArrayDeque<>();

    @Value("${dts.ops.metrics.disk-path:/}")
    private String diskMonitorPath = "/";

    @Value("${dts.ops.metrics.sample-ms:60000}")
    private long sampleIntervalMs = 60_000L;

    @Value("${dts.ops.peers.ingestion-metrics-url:" + DEFAULT_INGESTION_METRICS_URL + "}")
    private String ingestionMetricsUrl = DEFAULT_INGESTION_METRICS_URL;

    @Value("${dts.ops.peers.dataservice-metrics-url:" + DEFAULT_DATASERVICE_METRICS_URL + "}")
    private String dataserviceMetricsUrl = DEFAULT_DATASERVICE_METRICS_URL;

    @Value("${dts.ops.peers.analytics-metrics-url:" + DEFAULT_ANALYTICS_METRICS_URL + "}")
    private String analyticsMetricsUrl = DEFAULT_ANALYTICS_METRICS_URL;

    @Value("${dts.ops.peers.admin-metrics-url:" + DEFAULT_ADMIN_METRICS_URL + "}")
    private String adminMetricsUrl = DEFAULT_ADMIN_METRICS_URL;

    @Value("${dts.ops.peers.mdm-metrics-url:" + DEFAULT_MDM_METRICS_URL + "}")
    private String mdmMetricsUrl = DEFAULT_MDM_METRICS_URL;

    @Autowired
    public OpsSystemMonitorService(
        DataSource dataSource,
        JdbcTemplate jdbcTemplate,
        ObjectProvider<MeterRegistry> meterRegistryProvider,
        ObjectProvider<PlatformOutboundAdminProperties> outboundAdminPropertiesProvider,
        OpsApiRequestMetrics apiRequestMetrics
    ) {
        this(
            dataSource,
            jdbcTemplate,
            meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null,
            outboundAdminPropertiesProvider != null ? outboundAdminPropertiesProvider.getIfAvailable() : null,
            null,
            Clock.systemUTC(),
            apiRequestMetrics
        );
    }

    public OpsSystemMonitorService(DataSource dataSource, JdbcTemplate jdbcTemplate) {
        this(dataSource, jdbcTemplate, (MeterRegistry) null);
    }

    public OpsSystemMonitorService(
        DataSource dataSource,
        JdbcTemplate jdbcTemplate,
        @Nullable MeterRegistry meterRegistry
    ) {
        this(dataSource, jdbcTemplate, meterRegistry, null, null, Clock.systemUTC(), null);
    }

    OpsSystemMonitorService(
        DataSource dataSource,
        JdbcTemplate jdbcTemplate,
        @Nullable MeterRegistry meterRegistry,
        @Nullable PlatformOutboundAdminProperties outboundAdminProperties,
        @Nullable RestTemplate restTemplate,
        @Nullable Clock clock,
        @Nullable OpsApiRequestMetrics apiRequestMetrics
    ) {
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
        this.meterRegistry = meterRegistry;
        this.apiRequestMetrics = apiRequestMetrics;
        this.outboundAdminProperties = outboundAdminProperties;
        this.clock = clock != null ? clock : Clock.systemUTC();
        if (restTemplate != null) {
            this.restTemplate = restTemplate;
        } else {
            SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
            rf.setConnectTimeout(1500);
            rf.setReadTimeout(1500);
            this.restTemplate = new RestTemplate(rf);
        }
    }

    public void setDiskMonitorPath(String diskMonitorPath) {
        this.diskMonitorPath = StringUtils.hasText(diskMonitorPath) ? diskMonitorPath.trim() : "/";
    }

    public String getIngestionMetricsUrl() {
        return ingestionMetricsUrl;
    }

    public String getDataserviceMetricsUrl() {
        return dataserviceMetricsUrl;
    }

    public String getAnalyticsMetricsUrl() {
        return analyticsMetricsUrl;
    }

    public String getAdminMetricsUrl() {
        return adminMetricsUrl;
    }

    public String getMdmMetricsUrl() {
        return mdmMetricsUrl;
    }

    void setIngestionMetricsUrl(String ingestionMetricsUrl) {
        this.ingestionMetricsUrl = ingestionMetricsUrl;
    }

    void setDataserviceMetricsUrl(String dataserviceMetricsUrl) {
        this.dataserviceMetricsUrl = dataserviceMetricsUrl;
    }

    void setAnalyticsMetricsUrl(String analyticsMetricsUrl) {
        this.analyticsMetricsUrl = analyticsMetricsUrl;
    }

    void setAdminMetricsUrl(String adminMetricsUrl) {
        this.adminMetricsUrl = adminMetricsUrl;
    }

    void setMdmMetricsUrl(String mdmMetricsUrl) {
        this.mdmMetricsUrl = mdmMetricsUrl;
    }

    @Scheduled(fixedDelayString = "${dts.ops.metrics.sample-ms:60000}")
    public void sampleSnapshot() {
        try {
            Instant now = clock.instant();
            double heapPct = currentHeapUsagePct();
            double cpuPct = currentCpuLoadPct();
            double diskPct = currentDiskUsagePct();
            ApiLatencyRaw latency = captureApiLatencyRaw();
            OpsApiRequestMetrics.Counts apiCounts = apiRequestMetrics == null
                ? new OpsApiRequestMetrics.Counts(0L, 0L)
                : apiRequestMetrics.counts();
            recordMetricSnapshot(
                new MetricSnapshot(now, heapPct, cpuPct, diskPct, latency.requestCount(), latency.totalTimeMs(),
                    apiCounts.requests(), apiCounts.serverErrors())
            );
            Map<String, Object> point = buildHistoryPoint(now, heapPct, cpuPct, diskPct, latency);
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

    void recordMetricSnapshot(MetricSnapshot snapshot) {
        if (snapshot == null || snapshot.timestamp() == null) {
            return;
        }
        synchronized (metricSnapshots) {
            metricSnapshots.addLast(snapshot);
            while (metricSnapshots.size() > MAX_METRIC_SNAPSHOTS) {
                metricSnapshots.removeFirst();
            }
        }
    }

    int metricSnapshotCount() {
        synchronized (metricSnapshots) {
            return metricSnapshots.size();
        }
    }

    /**
     * Computes a windowed metric average over {@code windowMinutes} from the bounded in-memory ring buffer.
     * Returns {@link Optional#empty()} when fewer than 2 samples exist inside the window so callers can fall back
     * to the current point-in-time snapshot.
     */
    public Optional<Double> getWindowAverageMetric(String metricType, int windowMinutes) {
        if (!StringUtils.hasText(metricType)) {
            return Optional.empty();
        }
        String normalized = metricType.trim().toUpperCase(Locale.ROOT);
        int effectiveWindow = windowMinutes > 0 ? windowMinutes : 60;
        Instant cutoff = clock.instant().minus(effectiveWindow, ChronoUnit.MINUTES);

        List<MetricSnapshot> inWindow;
        synchronized (metricSnapshots) {
            if (metricSnapshots.size() < 2) {
                return Optional.empty();
            }
            inWindow = new ArrayList<>();
            for (MetricSnapshot snapshot : metricSnapshots) {
                if (snapshot != null && snapshot.timestamp() != null && !snapshot.timestamp().isBefore(cutoff)) {
                    inWindow.add(snapshot);
                }
            }
        }
        if (inWindow.size() < 2) {
            return Optional.empty();
        }

        return switch (normalized) {
            case "JVM_MEMORY_PCT" -> Optional.of(round2(averageOf(inWindow, MetricSnapshot::heapUsagePct)));
            case "CPU_USAGE_PCT" -> Optional.of(round2(averageOf(inWindow, MetricSnapshot::cpuUsagePct)));
            case "DISK_USAGE", "DISK_USAGE_PCT" -> Optional.of(round2(averageOf(inWindow, MetricSnapshot::diskUsagePct)));
            case "API_LATENCY_MS" -> {
                long deltaCount = 0L;
                double deltaTimeMs = 0.0;
                for (int i = 1; i < inWindow.size(); i++) {
                    MetricSnapshot prev = inWindow.get(i - 1);
                    MetricSnapshot curr = inWindow.get(i);
                    long dc = curr.httpRequestCount() - prev.httpRequestCount();
                    double dt = curr.httpTotalTimeMs() - prev.httpTotalTimeMs();
                    if (dc >= 0L && dt >= 0.0) {
                        deltaCount += dc;
                        deltaTimeMs += dt;
                    }
                }
                yield Optional.of(deltaCount > 0L ? round2(deltaTimeMs / deltaCount) : 0.0);
            }
            default -> Optional.empty();
        };
    }

    private static double averageOf(List<MetricSnapshot> snapshots, java.util.function.ToDoubleFunction<MetricSnapshot> extractor) {
        double sum = 0.0;
        for (MetricSnapshot snapshot : snapshots) {
            sum += extractor.applyAsDouble(snapshot);
        }
        return snapshots.isEmpty() ? 0.0 : sum / snapshots.size();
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

    public Optional<Double> getWindowApiServerErrorRate(int windowMinutes) {
        Instant cutoff = clock.instant().minus(windowMinutes, ChronoUnit.MINUTES);
        Instant earliestBaseline = cutoff.minusMillis(sampleIntervalMs * 2);
        MetricSnapshot baseline;
        synchronized (metricSnapshots) {
            baseline = metricSnapshots.stream()
                .filter(snapshot -> !snapshot.timestamp().isBefore(earliestBaseline) && !snapshot.timestamp().isAfter(cutoff))
                .reduce((earlier, later) -> later)
                .orElse(null);
        }
        if (baseline == null || apiRequestMetrics == null) {
            return Optional.empty();
        }
        OpsApiRequestMetrics.Counts current = apiRequestMetrics.counts();
        long requests = current.requests() - baseline.apiRequestCount();
        long serverErrors = current.serverErrors() - baseline.apiServerErrorCount();
        if (requests <= 0 || serverErrors < 0 || serverErrors > requests) {
            return Optional.empty();
        }
        return Optional.of(round2(100.0 * serverErrors / requests));
    }

    long maximumApiErrorWindowMinutes() {
        return ((MAX_METRIC_SNAPSHOTS - 1L) * sampleIntervalMs) / 60_000L;
    }

    private ApiLatencyRaw captureApiLatencyRaw() {
        if (meterRegistry == null) {
            return new ApiLatencyRaw(0L, 0.0, 0.0, 0.0);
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
        return new ApiLatencyRaw(totalCount, totalTimeMs, avgLatencyMs, round2(maxTimeMs));
    }

    public Map<String, Object> currentApiLatencyStats() {
        ApiLatencyRaw raw = captureApiLatencyRaw();
        Map<String, Object> latency = new LinkedHashMap<>();
        latency.put("requestCount", raw.requestCount());
        latency.put("avgLatencyMs", raw.avgLatencyMs());
        latency.put("maxLatencyMs", raw.maxLatencyMs());
        return latency;
    }

    public double currentApiAvgLatencyMs() {
        return captureApiLatencyRaw().avgLatencyMs();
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
            probePeer("dts-admin", adminMetricsUrl),
            probePeer("dts-mdm", mdmMetricsUrl)
        );

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("collectedAt", clock.instant().toString());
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
        resp.put("generatedAt", clock.instant().toString());
        resp.put("points", series);
        resp.put("latest", series.get(series.size() - 1));
        return resp;
    }

    private Map<String, Object> captureCurrentPoint() {
        Instant now = clock.instant();
        return buildHistoryPoint(now, currentHeapUsagePct(), currentCpuLoadPct(), currentDiskUsagePct(), captureApiLatencyRaw());
    }

    private Map<String, Object> buildHistoryPoint(
        Instant timestamp,
        double heapPct,
        double cpuPct,
        double diskPct,
        ApiLatencyRaw apiLatency
    ) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("timestamp", timestamp.toString());
        p.put("heapUsagePct", heapPct);
        p.put("cpuUsagePct", cpuPct);
        p.put("diskUsagePct", diskPct);
        p.put("avgLatencyMs", apiLatency.avgLatencyMs());
        p.put("maxLatencyMs", apiLatency.maxLatencyMs());
        p.put("requestCount", apiLatency.requestCount());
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

    public Optional<Double> observePeerMetric(String serviceName, String metricType) {
        if (!StringUtils.hasText(serviceName) || !StringUtils.hasText(metricType)) {
            return Optional.empty();
        }
        String normalizedService = serviceName.trim().toLowerCase(Locale.ROOT);
        String metricsUrl = switch (normalizedService) {
            case "dts-ingestion" -> ingestionMetricsUrl;
            case "dts-dataservice" -> dataserviceMetricsUrl;
            case "dts-analytics" -> analyticsMetricsUrl;
            case "dts-admin" -> adminMetricsUrl;
            case "dts-mdm" -> mdmMetricsUrl;
            default -> null;
        };
        if (!StringUtils.hasText(metricsUrl)) {
            return Optional.empty();
        }
        Map<String, Object> info = probePeer(normalizedService, metricsUrl);
        if (!"UP".equals(info.get("status"))) {
            return Optional.empty();
        }
        String normalizedMetric = metricType.trim().toUpperCase(Locale.ROOT);
        Object value = switch (normalizedMetric) {
            case "JVM_MEMORY_PCT" -> info.get("heapUsagePct");
            case "CPU_USAGE_PCT" -> info.get("cpuUsagePct");
            default -> null;
        };
        return value instanceof Number n ? Optional.of(n.doubleValue()) : Optional.empty();
    }

    Map<String, Object> probePeer(String serviceName, String metricsBaseUrl) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("service", serviceName);
        if (!StringUtils.hasText(metricsBaseUrl)) {
            info.put("status", "UNCONFIGURED");
            return info;
        }
        boolean includeAdminAuth = "dts-admin".equalsIgnoreCase(serviceName);
        try {
            Double used = fetchMetricValue(metricsBaseUrl + "/jvm.memory.used", includeAdminAuth);
            Double max = fetchMetricValue(metricsBaseUrl + "/jvm.memory.max", includeAdminAuth);
            Double cpu = fetchMetricValue(metricsBaseUrl + "/process.cpu.usage", includeAdminAuth);
            Double threads = fetchMetricValue(metricsBaseUrl + "/jvm.threads.live", includeAdminAuth);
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
    private Double fetchMetricValue(String url, boolean includeAdminAuth) {
        HttpHeaders headers = buildMetricRequestHeaders(includeAdminAuth);
        ResponseEntity<Map> response = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), Map.class);
        Map<String, Object> body = response != null ? (Map<String, Object>) response.getBody() : null;
        if (body == null) return null;
        Object measurements = body.get("measurements");
        if (measurements instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> m) {
            Object v = m.get("value");
            if (v instanceof Number n) return n.doubleValue();
        }
        return null;
    }

    HttpHeaders buildMetricRequestHeaders(boolean includeAdminAuth) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (includeAdminAuth && outboundAdminProperties != null) {
            String serviceName = StringUtils.hasText(outboundAdminProperties.getServiceName())
                ? outboundAdminProperties.getServiceName().trim()
                : DEFAULT_SERVICE_NAME;
            headers.set(SERVICE_HEADER, serviceName);
            if (StringUtils.hasText(outboundAdminProperties.getServiceToken())) {
                headers.set(SERVICE_TOKEN_HEADER, stripBearerPrefix(outboundAdminProperties.getServiceToken()));
            }
        }
        return headers;
    }

    private static String stripBearerPrefix(String value) {
        String raw = value == null ? "" : value.trim();
        return raw.regionMatches(true, 0, "Bearer ", 0, "Bearer ".length()) ? raw.substring("Bearer ".length()).trim() : raw;
    }
}
