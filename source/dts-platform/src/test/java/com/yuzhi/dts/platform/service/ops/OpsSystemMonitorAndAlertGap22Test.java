package com.yuzhi.dts.platform.service.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.domain.ops.OpsAlertEvent;
import com.yuzhi.dts.platform.domain.ops.OpsAlertRule;
import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import com.yuzhi.dts.platform.repository.ops.OpsAlertEventRepository;
import com.yuzhi.dts.platform.repository.ops.OpsAlertRuleRepository;
import com.yuzhi.dts.platform.repository.security.SecurityBackupRunRepository;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

class OpsSystemMonitorAndAlertGap22Test {

    @Test
    @DisplayName("GAP-22: 默认 peer metrics 端口与 dts-ingestion(8083)/dts-dataservice(8084)/dts-admin(8081)/dts-mdm(8089) 对齐")
    void defaultPeerMetricsUrlsMatchActualServicePorts() {
        OpsSystemMonitorService monitor = new OpsSystemMonitorService(mock(DataSource.class), mock(JdbcTemplate.class));
        assertThat(monitor.getIngestionMetricsUrl()).isEqualTo("http://dts-ingestion:8083/management/metrics");
        assertThat(monitor.getDataserviceMetricsUrl()).isEqualTo("http://dts-dataservice:8084/management/metrics");
        assertThat(monitor.getAdminMetricsUrl()).isEqualTo("http://dts-admin:8081/management/metrics");
        assertThat(monitor.getMdmMetricsUrl()).isEqualTo("http://dts-mdm:8089/management/metrics");
    }

    @Test
    @DisplayName("T054: getResourceSummary 探测含 dts-mdm 在内的 6 个服务且不向 dts-mdm 发送 admin 令牌")
    void getResourceSummaryIncludesDtsMdmWithoutAdminToken() {
        PlatformOutboundAdminProperties adminProps = new PlatformOutboundAdminProperties();
        adminProps.setServiceName("dts-platform");
        adminProps.setServiceToken("Bearer platform-admin-secret-token-0123456789abcdef");

        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        for (String baseUrl : List.of(
            "http://dts-ingestion:8083/management/metrics",
            "http://dts-dataservice:8084/management/metrics",
            "http://dts-analytics:3000/actuator/metrics"
        )) {
            for (String metric : List.of("jvm.memory.used", "jvm.memory.max", "process.cpu.usage", "jvm.threads.live")) {
                server
                    .expect(requestTo(baseUrl + "/" + metric))
                    .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
                    .andRespond(withSuccess("{\"measurements\":[{\"value\":10.0}]}", MediaType.APPLICATION_JSON));
            }
        }
        for (String metric : List.of("jvm.memory.used", "jvm.memory.max", "process.cpu.usage", "jvm.threads.live")) {
            server
                .expect(requestTo("http://dts-admin:8081/management/metrics/" + metric))
                .andExpect(header("X-DTS-Service-Token", "platform-admin-secret-token-0123456789abcdef"))
                .andRespond(withSuccess("{\"measurements\":[{\"value\":10.0}]}", MediaType.APPLICATION_JSON));
        }
        server
            .expect(requestTo("http://dts-mdm:8089/management/metrics/jvm.memory.used"))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":600.0}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-mdm:8089/management/metrics/jvm.memory.max"))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":1000.0}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-mdm:8089/management/metrics/process.cpu.usage"))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":0.42}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-mdm:8089/management/metrics/jvm.threads.live"))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":25.0}]}", MediaType.APPLICATION_JSON));

        OpsSystemMonitorService monitor = new OpsSystemMonitorService(
            mock(DataSource.class),
            mock(JdbcTemplate.class),
            null,
            adminProps,
            restTemplate,
            Clock.systemUTC(),
            null
        );

        Map<String, Object> summary = monitor.getResourceSummary();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> services = (List<Map<String, Object>>) summary.get("services");
        assertThat(services).hasSize(6);
        assertThat(services)
            .extracting(s -> s.get("service"))
            .containsExactly("dts-platform", "dts-ingestion", "dts-dataservice", "dts-analytics", "dts-admin", "dts-mdm");
        assertThat(services.get(5))
            .containsEntry("service", "dts-mdm")
            .containsEntry("status", "UP")
            .containsEntry("heapUsagePct", 60.0)
            .containsEntry("cpuUsagePct", 42.0)
            .containsEntry("threads", 25);
        server.verify();
    }

    @Test
    @DisplayName("T054: 系统指标校验与评估支持按 targetFilter 路由至对应微服务或本机")
    void systemMetricsRespectTargetFilterValidationAndPeerRouting() {
        OpsAlertRuleRepository ruleRepo = mock(OpsAlertRuleRepository.class);
        OpsAlertEventRepository eventRepo = mock(OpsAlertEventRepository.class);
        OpsSystemMonitorService monitorService = mock(OpsSystemMonitorService.class);
        when(ruleRepo.save(any(OpsAlertRule.class))).thenAnswer(inv -> inv.getArgument(0));
        when(eventRepo.existsByRuleIdAndStatus(any(UUID.class), anyString())).thenReturn(false);
        when(eventRepo.save(any(OpsAlertEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        OpsAlertRuleService service = new OpsAlertRuleService(ruleRepo, eventRepo, mock(JdbcTemplate.class), monitorService, null);

        OpsAlertRule invalidSvc = rule("未知服务", "JVM_MEMORY_PCT", "unknown-svc", "GT", 80.0, 10);
        assertThatThrownBy(() -> service.createRule(invalidSvc, "opadmin"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode().value()).isEqualTo(400));

        OpsAlertRule diskPeer = rule("远端磁盘", "DISK_USAGE_PCT", "dts-ingestion", "GT", 80.0, 10);
        assertThatThrownBy(() -> service.createRule(diskPeer, "opadmin"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode().value()).isEqualTo(400));

        OpsAlertRule mdmHeap = service.createRule(rule("MDM堆内存", "JVM_MEMORY_PCT", "dts-mdm", "GT", 70.0, 10), "opadmin");
        OpsAlertRule ingestionCpu = service.createRule(rule("接入CPU", "CPU_USAGE_PCT", "dts-ingestion", "GT", 70.0, 10), "opadmin");
        OpsAlertRule legacyDisk = rule("历史不兼容磁盘", "DISK_USAGE_PCT", "dts-mdm", "GT", 80.0, 10);

        when(monitorService.observePeerMetric("dts-mdm", "JVM_MEMORY_PCT")).thenReturn(Optional.of(85.0));
        when(monitorService.observePeerMetric("dts-ingestion", "CPU_USAGE_PCT")).thenReturn(Optional.empty());
        when(ruleRepo.findByEnabledTrueOrderByUpdatedAtDesc()).thenReturn(List.of(mdmHeap, ingestionCpu, legacyDisk));

        Map<String, Object> eval = service.evaluateAllRules();
        assertThat(eval).containsEntry("evaluated", 3).containsEntry("triggered", 1).containsEntry("insufficientData", 2);
        verify(monitorService).observePeerMetric("dts-mdm", "JVM_MEMORY_PCT");
        verify(monitorService).observePeerMetric("dts-ingestion", "CPU_USAGE_PCT");
        verify(monitorService, never()).currentDiskUsagePct();
    }

    @Test
    @DisplayName("GAP-22: 探测 dts-admin metrics 时携带内部服务认证头，不向非 admin peer 泄露 admin 凭据")
    void probePeerSendsInternalServiceHeadersOnlyToDtsAdmin() {
        PlatformOutboundAdminProperties adminProps = new PlatformOutboundAdminProperties();
        adminProps.setServiceName("dts-platform");
        adminProps.setServiceToken("Bearer platform-admin-secret-token-0123456789abcdef");

        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();

        server
            .expect(requestTo("http://dts-admin:8081/management/metrics/jvm.memory.used"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-Service", "dts-platform"))
            .andExpect(header("X-DTS-Service-Token", "platform-admin-secret-token-0123456789abcdef"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":500.0}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-admin:8081/management/metrics/jvm.memory.max"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-Service", "dts-platform"))
            .andExpect(header("X-DTS-Service-Token", "platform-admin-secret-token-0123456789abcdef"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":1000.0}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-admin:8081/management/metrics/process.cpu.usage"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-Service", "dts-platform"))
            .andExpect(header("X-DTS-Service-Token", "platform-admin-secret-token-0123456789abcdef"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":0.25}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-admin:8081/management/metrics/jvm.threads.live"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-Service", "dts-platform"))
            .andExpect(header("X-DTS-Service-Token", "platform-admin-secret-token-0123456789abcdef"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":42.0}]}", MediaType.APPLICATION_JSON));

        server
            .expect(requestTo("http://dts-ingestion:8083/management/metrics/jvm.memory.used"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":200.0}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-ingestion:8083/management/metrics/jvm.memory.max"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":1000.0}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-ingestion:8083/management/metrics/process.cpu.usage"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":0.10}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-ingestion:8083/management/metrics/jvm.threads.live"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(headerDoesNotExist("X-DTS-Service-Token"))
            .andRespond(withSuccess("{\"measurements\":[{\"value\":18.0}]}", MediaType.APPLICATION_JSON));

        OpsSystemMonitorService monitor = new OpsSystemMonitorService(
            mock(DataSource.class),
            mock(JdbcTemplate.class),
            null,
            adminProps,
            restTemplate,
            Clock.systemUTC(),
            null
        );

        Map<String, Object> adminInfo = monitor.probePeer("dts-admin", monitor.getAdminMetricsUrl());
        assertThat(adminInfo)
            .containsEntry("service", "dts-admin")
            .containsEntry("status", "UP")
            .containsEntry("heapUsagePct", 50.0)
            .containsEntry("cpuUsagePct", 25.0)
            .containsEntry("threads", 42);

        Map<String, Object> ingestionInfo = monitor.probePeer("dts-ingestion", monitor.getIngestionMetricsUrl());
        assertThat(ingestionInfo)
            .containsEntry("service", "dts-ingestion")
            .containsEntry("status", "UP")
            .containsEntry("heapUsagePct", 20.0)
            .containsEntry("cpuUsagePct", 10.0)
            .containsEntry("threads", 18);

        server.verify();
    }

    @Test
    @DisplayName("GAP-22: 环形缓冲按窗口计算均值与接口耗时增量，样本不足2个时返回 empty，容量上限 720")
    void ringBufferComputesWindowedAveragesAndHttpLatencyDelta() {
        Instant base = Instant.parse("2026-12-02T10:00:00Z");
        MutableClock clock = new MutableClock(base);
        OpsSystemMonitorService monitor = new OpsSystemMonitorService(
            mock(DataSource.class),
            mock(JdbcTemplate.class),
            null,
            null,
            new RestTemplate(),
            clock,
            null
        );

        // < 2 samples -> empty
        monitor.recordMetricSnapshot(new OpsSystemMonitorService.MetricSnapshot(base.minus(30, ChronoUnit.MINUTES), 30.0, 20.0, 40.0, 100L, 10_000.0, 0L, 0L));
        assertThat(monitor.getWindowAverageMetric("JVM_MEMORY_PCT", 60)).isEmpty();
        assertThat(monitor.getWindowAverageMetric("API_LATENCY_MS", 60)).isEmpty();

        // Add samples: old baseline (t-30m), recent window (t-8m, t-2m) with latency spike
        monitor.recordMetricSnapshot(new OpsSystemMonitorService.MetricSnapshot(base.minus(8, ChronoUnit.MINUTES), 60.0, 50.0, 70.0, 200L, 20_000.0, 0L, 0L));
        monitor.recordMetricSnapshot(new OpsSystemMonitorService.MetricSnapshot(base.minus(2, ChronoUnit.MINUTES), 80.0, 70.0, 90.0, 210L, 25_000.0, 0L, 0L));

        // 10-minute window includes only t-8m and t-2m
        assertThat(monitor.getWindowAverageMetric("JVM_MEMORY_PCT", 10)).contains(70.0);
        assertThat(monitor.getWindowAverageMetric("CPU_USAGE_PCT", 10)).contains(60.0);
        assertThat(monitor.getWindowAverageMetric("DISK_USAGE", 10)).contains(80.0);
        assertThat(monitor.getWindowAverageMetric("DISK_USAGE_PCT", 10)).contains(80.0);
        // Delta in 10m window: +10 requests taking +5000ms => 500.0ms (NOT process lifetime 25000/210=119ms)
        assertThat(monitor.getWindowAverageMetric("API_LATENCY_MS", 10)).contains(500.0);

        // 60-minute window includes all 3 samples: +110 requests taking +15000ms => 136.36ms
        assertThat(monitor.getWindowAverageMetric("JVM_MEMORY_PCT", 60)).contains(56.67);
        assertThat(monitor.getWindowAverageMetric("API_LATENCY_MS", 60)).contains(136.36);

        // 0 new requests inside a short window => 0.0ms latency (allows recovery)
        monitor.recordMetricSnapshot(new OpsSystemMonitorService.MetricSnapshot(base.minus(1, ChronoUnit.MINUTES), 40.0, 10.0, 50.0, 210L, 25_000.0, 0L, 0L));
        assertThat(monitor.getWindowAverageMetric("API_LATENCY_MS", 3)).contains(0.0);

        // Ring buffer is bounded at 720 entries
        for (int i = 0; i < 800; i++) {
            monitor.recordMetricSnapshot(new OpsSystemMonitorService.MetricSnapshot(base.plusSeconds(i), 50.0, 20.0, 60.0, 300L + i, 30_000.0 + i * 10.0, 0L, 0L));
        }
        assertThat(monitor.metricSnapshotCount()).isEqualTo(720);
    }

    @Test
    @DisplayName("GAP-22: sampleSnapshot 通过真实 Micrometer Timer 记录增量耗时窗口")
    void sampleSnapshotRecordsMicrometerLatencyDeltaAcrossWindow() {
        Instant t0 = Instant.parse("2026-12-02T11:00:00Z");
        MutableClock clock = new MutableClock(t0);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Timer timer = Timer.builder("http.server.requests").tag("uri", "/api/catalog").register(registry);

        OpsSystemMonitorService monitor = new OpsSystemMonitorService(
            mock(DataSource.class),
            mock(JdbcTemplate.class),
            registry,
            null,
            new RestTemplate(),
            clock,
            null
        );

        // Historical fast requests before window
        for (int i = 0; i < 10; i++) {
            timer.record(50, TimeUnit.MILLISECONDS);
        }
        monitor.sampleSnapshot();

        // Advance 20 minutes and record slow requests inside a 5-minute window
        clock.set(t0.plus(20, ChronoUnit.MINUTES));
        monitor.sampleSnapshot();
        timer.record(400, TimeUnit.MILLISECONDS);
        timer.record(600, TimeUnit.MILLISECONDS);
        clock.set(t0.plus(22, ChronoUnit.MINUTES));
        monitor.sampleSnapshot();

        // Cumulative avg is (500 + 1000) / 12 = 125ms, whereas 5m window delta avg is 1000 / 2 = 500ms!
        assertThat(monitor.currentApiAvgLatencyMs()).isEqualTo(125.0);
        assertThat(monitor.getWindowAverageMetric("API_LATENCY_MS", 5)).contains(500.0);
    }

    @Test
    void apiServerErrorRuleUsesWindowTrafficAndOnlyRecoversWithObservedRequests() throws IOException, ServletException {
        Instant t0 = Instant.parse("2026-12-02T11:00:00Z");
        MutableClock clock = new MutableClock(t0);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        registry.config().meterFilter(MeterFilter.deny());
        OpsApiRequestMetrics filter = new OpsApiRequestMetrics(registry);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OpsSystemMonitorService monitor = new OpsSystemMonitorService(mock(DataSource.class), jdbc, registry, null, null, clock, filter);
        OpsAlertRuleRepository rules = mock(OpsAlertRuleRepository.class);
        OpsAlertEventRepository events = mock(OpsAlertEventRepository.class);
        OpsAlertRuleService service = new OpsAlertRuleService(rules, events, jdbc, monitor);
        OpsAlertRule rule = new OpsAlertRule();
        rule.setName("平台 API 5xx");
        rule.setMetricType("API_ERROR_RATE");
        rule.setOperator("GTE");
        rule.setThresholdValue(25.0);
        rule.setWindowMinutes(1_440);
        assertThatThrownBy(() -> service.createRule(rule, "operator"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("统计窗口至多");
        rule.setWindowMinutes(5);
        service.createRule(rule, "operator");
        when(rules.findByEnabledTrueOrderByUpdatedAtDesc()).thenReturn(List.of(rule));

        recordHttpResponse(filter, "/api/catalog", 503);
        monitor.sampleSnapshot();
        clock.set(t0.plus(20, ChronoUnit.MINUTES));
        monitor.sampleSnapshot();
        clock.set(t0.plus(25, ChronoUnit.MINUTES));
        recordHttpResponse(filter, "/api/catalog", 200);
        recordHttpResponse(filter, "/api/catalog", 400);
        recordHttpResponse(filter, "/api/another-route", 503);
        recordHttpResponse(filter, "/management/health", 503);
        assertThat(service.evaluateAllRules()).containsEntry("triggered", 1).containsEntry("insufficientData", 0);
        ArgumentCaptor<OpsAlertEvent> captured = ArgumentCaptor.forClass(OpsAlertEvent.class);
        verify(events).save(captured.capture());
        OpsAlertEvent event = captured.getValue();
        assertThat(event.getObservedValue()).isEqualTo(33.33);
        when(events.existsByRuleIdAndStatus(rule.getId(), "OPEN")).thenReturn(true);
        when(events.findByRuleIdAndStatusIn(rule.getId(), List.of("OPEN", "ACKED"))).thenReturn(List.of(event));

        monitor.sampleSnapshot();
        clock.set(t0.plus(31, ChronoUnit.MINUTES));
        assertThat(service.evaluateAllRules()).containsEntry("resolved", 0).containsEntry("insufficientData", 1);
        assertThat(event.getStatus()).isEqualTo("OPEN");

        recordHttpResponse(filter, "/api/catalog", 200);
        assertThat(service.evaluateAllRules()).containsEntry("resolved", 1).containsEntry("insufficientData", 0);
        assertThat(event.getStatus()).isEqualTo("RESOLVED");
    }

    @Test
    void countsAsyncRequestOnceWithItsFinalStatus() throws IOException, ServletException {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OpsApiRequestMetrics filter = new OpsApiRequestMetrics(registry);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/platform/api/catalog");
        request.setContextPath("/platform");
        request.setAsyncSupported(true);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> req.startAsync(req, res));

        MockAsyncContext async = (MockAsyncContext) request.getAsyncContext();
        async.getListeners().getFirst().onTimeout(new AsyncEvent(async));
        assertThat(filter.counts()).isEqualTo(new OpsApiRequestMetrics.Counts(0L, 0L));

        response.setStatus(503);
        async.complete();
        assertThat(filter.counts()).isEqualTo(new OpsApiRequestMetrics.Counts(1L, 1L));
        assertThat(registry.get(OpsApiRequestMetrics.METER).tag(OpsApiRequestMetrics.RESULT, OpsApiRequestMetrics.SERVER_ERROR)
            .functionCounter().count()).isEqualTo(1.0);
    }

    @Test
    void recordsUnhandledRequestFailureWithoutSuppressingIt() {
        OpsApiRequestMetrics filter = new OpsApiRequestMetrics(new SimpleMeterRegistry());
        ServletException failure = new ServletException("unexpected controller failure");
        assertThatThrownBy(() -> filter.doFilter(
            new MockHttpServletRequest("GET", "/api/catalog"),
            new MockHttpServletResponse(),
            (request, response) -> { throw failure; }
        )).isSameAs(failure);
        assertThat(filter.counts()).isEqualTo(new OpsApiRequestMetrics.Counts(1L, 1L));
    }

    private static void recordHttpResponse(OpsApiRequestMetrics filter, String path, int status)
        throws IOException, ServletException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", path), response, (request, result) -> response.setStatus(status));
    }

    @Test
    @DisplayName("GAP-22: 超过 200 条其他告警后，规则对应的旧 OPEN/ACKED 告警仍可自动恢复，不永久锁死规则")
    void autoResolveResolvesActiveAlertsOlderThan200OtherEvents() {
        OpsAlertRuleRepository ruleRepo = mock(OpsAlertRuleRepository.class);
        OpsAlertEventRepository eventRepo = mock(OpsAlertEventRepository.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        OpsSystemMonitorService monitorService = mock(OpsSystemMonitorService.class);

        UUID targetRuleId = UUID.randomUUID();
        OpsAlertRule rule = new OpsAlertRule();
        rule.setId(targetRuleId);
        rule.setName("CPU 高负载告警");
        rule.setMetricType("CPU_USAGE_PCT");
        rule.setOperator("GT");
        rule.setThresholdValue(80.0);
        rule.setWindowMinutes(10);
        rule.setSeverity("CRITICAL");
        rule.setEnabled(Boolean.TRUE);

        List<OpsAlertEvent> allEvents = new ArrayList<>();
        // Old active event at position 0 (250 newer events follow it!)
        OpsAlertEvent oldOpen = new OpsAlertEvent();
        oldOpen.setId(UUID.randomUUID());
        oldOpen.setRuleId(targetRuleId);
        oldOpen.setRuleName(rule.getName());
        oldOpen.setMetricType("CPU_USAGE_PCT");
        oldOpen.setStatus("OPEN");
        oldOpen.setOccurredAt(Instant.now().minus(5, ChronoUnit.HOURS));
        allEvents.add(oldOpen);

        for (int i = 0; i < 250; i++) {
            OpsAlertEvent other = new OpsAlertEvent();
            other.setId(UUID.randomUUID());
            other.setRuleId(UUID.randomUUID());
            other.setMetricType("FAILURE_COUNT");
            other.setStatus("RESOLVED");
            other.setOccurredAt(Instant.now().minus(250 - i, ChronoUnit.SECONDS));
            allEvents.add(other);
        }

        when(ruleRepo.findByEnabledTrueOrderByUpdatedAtDesc()).thenReturn(List.of(rule));
        when(eventRepo.existsByRuleIdAndStatus(targetRuleId, "OPEN")).thenReturn(true);
        when(eventRepo.findByRuleIdAndStatusIn(eq(targetRuleId), any())).thenAnswer(inv -> {
            Collection<String> statuses = inv.getArgument(1);
            return allEvents
                .stream()
                .filter(e -> targetRuleId.equals(e.getRuleId()) && statuses.contains(e.getStatus()))
                .toList();
        });
        when(eventRepo.save(any(OpsAlertEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        when(monitorService.getWindowAverageMetric("CPU_USAGE_PCT", 10)).thenReturn(Optional.of(25.0));

        OpsAlertRuleService service = new OpsAlertRuleService(ruleRepo, eventRepo, jdbcTemplate, monitorService, null);
        Map<String, Object> result = service.evaluateAllRules();

        assertThat(result.get("resolved")).isEqualTo(1);
        assertThat(oldOpen.getStatus()).isEqualTo("RESOLVED");
        assertThat(oldOpen.getResolvedBy()).isEqualTo("system:auto-recovery");
        verify(eventRepo, never()).findAllByOrderByOccurredAtDesc(any(Pageable.class));
        verify(eventRepo).findByRuleIdAndStatusIn(targetRuleId, List.of("OPEN", "ACKED"));
    }

    @Test
    @DisplayName("GAP-22: targetFilter 在 QUALITY_FAILURES / FAILURE_RATE / DURATION_MS / BACKUP_FAILURE(JDBC与JPA) 均生效")
    void targetFilterAppliesAcrossAllFourMetricTypes() {
        OpsAlertRuleRepository ruleRepo = mock(OpsAlertRuleRepository.class);
        OpsAlertEventRepository eventRepo = mock(OpsAlertEventRepository.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        OpsSystemMonitorService monitorService = mock(OpsSystemMonitorService.class);

        OpsAlertRule qualityRule = rule("质量失败过滤", "QUALITY_FAILURES", "orders_tbl", "GTE", 2.0, 30);
        OpsAlertRule rateRule = rule("任务失败率过滤", "FAILURE_RATE", "etl_sales", "GT", 40.0, 30);
        OpsAlertRule durationRule = rule("耗时过滤", "DURATION_MS", "sync_crm", "GT", 5000.0, 30);
        OpsAlertRule backupJdbcRule = rule("备份失败JDBC过滤", "BACKUP_FAILURE", "dts-pg", "GTE", 1.0, 60);

        when(ruleRepo.findByEnabledTrueOrderByUpdatedAtDesc()).thenReturn(
            List.of(qualityRule, rateRule, durationRule, backupJdbcRule)
        );
        when(eventRepo.existsByRuleIdAndStatus(any(UUID.class), anyString())).thenReturn(false);
        when(eventRepo.save(any(OpsAlertEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        // QUALITY_FAILURES with filter (8 args: since + 7 like patterns)
        when(
            jdbcTemplate.queryForObject(
                org.mockito.ArgumentMatchers.contains("gov_quality_run"),
                eq(Long.class),
                any(Timestamp.class),
                eq("%orders!_tbl%"),
                eq("%orders!_tbl%"),
                eq("%orders!_tbl%"),
                eq("%orders!_tbl%"),
                eq("%orders!_tbl%"),
                eq("%orders!_tbl%"),
                eq("%orders!_tbl%")
            )
        ).thenReturn(3L);

        // FAILURE_RATE total & failed with filter (5 args: since + 4 like patterns)
        when(
            jdbcTemplate.queryForObject(
                org.mockito.ArgumentMatchers.argThat(sql -> sql != null && sql.contains("infra_external_run_log") && !sql.contains("status")),
                eq(Long.class),
                any(Timestamp.class),
                eq("%etl!_sales%"),
                eq("%etl!_sales%"),
                eq("%etl!_sales%"),
                eq("%etl!_sales%")
            )
        ).thenReturn(4L);
        when(
            jdbcTemplate.queryForObject(
                org.mockito.ArgumentMatchers.argThat(sql -> sql != null && sql.contains("infra_external_run_log") && sql.contains("status")),
                eq(Long.class),
                any(Timestamp.class),
                eq("%etl!_sales%"),
                eq("%etl!_sales%"),
                eq("%etl!_sales%"),
                eq("%etl!_sales%")
            )
        ).thenReturn(2L);

        // DURATION_MS with filter (5 args: since + 4 like patterns)
        when(
            jdbcTemplate.queryForObject(
                org.mockito.ArgumentMatchers.contains("max(duration_ms)"),
                eq(Double.class),
                any(Timestamp.class),
                eq("%sync!_crm%"),
                eq("%sync!_crm%"),
                eq("%sync!_crm%"),
                eq("%sync!_crm%")
            )
        ).thenReturn(9500.0);

        // BACKUP_FAILURE JDBC fallback with filter (4 args: since + 3 like patterns)
        when(
            jdbcTemplate.queryForObject(
                org.mockito.ArgumentMatchers.argThat(sql ->
                    sql != null && sql.contains("security_backup_run") && sql.contains("security_backup_plan")
                ),
                eq(Long.class),
                any(Timestamp.class),
                eq("%dts-pg%"),
                eq("%dts-pg%"),
                eq("%dts-pg%")
            )
        ).thenReturn(2L);

        // backupRunRepo = null forces JDBC fallback for BACKUP_FAILURE
        OpsAlertRuleService service = new OpsAlertRuleService(ruleRepo, eventRepo, jdbcTemplate, monitorService, null);
        Map<String, Object> result = service.evaluateAllRules();

        assertThat(result.get("evaluated")).isEqualTo(4);
        assertThat(result.get("triggered")).isEqualTo(4);

        ArgumentCaptor<OpsAlertEvent> saved = ArgumentCaptor.forClass(OpsAlertEvent.class);
        verify(eventRepo, org.mockito.Mockito.times(4)).save(saved.capture());
        Map<String, Double> observedByMetric = new java.util.LinkedHashMap<>();
        for (OpsAlertEvent ev : saved.getAllValues()) {
            observedByMetric.put(ev.getMetricType(), ev.getObservedValue());
        }
        assertThat(observedByMetric)
            .containsEntry("QUALITY_FAILURES", 3.0)
            .containsEntry("FAILURE_RATE", 50.0)
            .containsEntry("DURATION_MS", 9500.0)
            .containsEntry("BACKUP_FAILURE", 2.0);

        // Also verify JPA path substring case-insensitive matching for BACKUP_FAILURE
        SecurityBackupRunRepository backupRepo = mock(SecurityBackupRunRepository.class);
        SecurityBackupPlan pgPlan = new SecurityBackupPlan();
        pgPlan.setId(UUID.randomUUID());
        pgPlan.setTargetKey("prod-dts-pg-primary");
        pgPlan.setTitle("PG 生产全量备份");
        SecurityBackupPlan minioPlan = new SecurityBackupPlan();
        minioPlan.setId(UUID.randomUUID());
        minioPlan.setTargetKey("prod-minio");
        minioPlan.setTitle("MinIO 备份");

        SecurityBackupRun pgFail = new SecurityBackupRun();
        pgFail.setPlan(pgPlan);
        pgFail.setResult("FAILED");
        pgFail.setFinishedAt(Instant.now().minus(5, ChronoUnit.MINUTES));
        SecurityBackupRun minioFail = new SecurityBackupRun();
        minioFail.setPlan(minioPlan);
        minioFail.setResult("FAILED");
        minioFail.setFinishedAt(Instant.now().minus(5, ChronoUnit.MINUTES));

        when(backupRepo.findAll()).thenReturn(List.of(pgFail, minioFail));
        when(ruleRepo.findByEnabledTrueOrderByUpdatedAtDesc()).thenReturn(List.of(backupJdbcRule));
        OpsAlertRuleService jpaService = new OpsAlertRuleService(ruleRepo, eventRepo, jdbcTemplate, monitorService, backupRepo);
        jpaService.evaluateAllRules();

        ArgumentCaptor<OpsAlertEvent> jpaCaptor = ArgumentCaptor.forClass(OpsAlertEvent.class);
        verify(eventRepo, org.mockito.Mockito.times(5)).save(jpaCaptor.capture());
        assertThat(jpaCaptor.getValue().getObservedValue()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("GAP-22: 系统资源与接口耗时规则尊重 windowMinutes，缓冲不足时回退到当前快照")
    void systemRulesUseWindowAverageMetricAndFallbackWhenBufferInsufficient() {
        OpsAlertRuleRepository ruleRepo = mock(OpsAlertRuleRepository.class);
        OpsAlertEventRepository eventRepo = mock(OpsAlertEventRepository.class);
        OpsSystemMonitorService monitorService = mock(OpsSystemMonitorService.class);

        OpsAlertRule heapRule = rule("JVM 堆内存", "JVM_MEMORY_PCT", null, "GT", 80.0, 15);
        OpsAlertRule cpuRule = rule("CPU 占用", "CPU_USAGE_PCT", null, "GT", 75.0, 5);
        OpsAlertRule diskRule = rule("磁盘占比", "DISK_USAGE_PCT", null, "GT", 85.0, 30);
        OpsAlertRule latencyRule = rule("接口平均延迟", "API_LATENCY_MS", null, "GT", 300.0, 10);

        when(ruleRepo.findByEnabledTrueOrderByUpdatedAtDesc()).thenReturn(List.of(heapRule, cpuRule, diskRule, latencyRule));
        when(eventRepo.existsByRuleIdAndStatus(any(UUID.class), anyString())).thenReturn(false);
        when(eventRepo.save(any(OpsAlertEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        // Windowed values present for heap (breaching 88 > 80) and latency (breaching 450 > 300)
        // Current snapshots would NOT breach (50 / 100), proving windowed values are used!
        when(monitorService.getWindowAverageMetric("JVM_MEMORY_PCT", 15)).thenReturn(Optional.of(88.0));
        when(monitorService.currentHeapUsagePct()).thenReturn(50.0);
        when(monitorService.getWindowAverageMetric("API_LATENCY_MS", 10)).thenReturn(Optional.of(450.0));
        when(monitorService.currentApiAvgLatencyMs()).thenReturn(100.0);

        // Buffer insufficient (<2 samples -> empty) for cpu & disk -> falls back to current snapshot
        when(monitorService.getWindowAverageMetric("CPU_USAGE_PCT", 5)).thenReturn(Optional.empty());
        when(monitorService.currentCpuLoadPct()).thenReturn(82.0);
        when(monitorService.getWindowAverageMetric("DISK_USAGE_PCT", 30)).thenReturn(Optional.empty());
        when(monitorService.currentDiskUsagePct()).thenReturn(40.0);

        OpsAlertRuleService service = new OpsAlertRuleService(ruleRepo, eventRepo, mock(JdbcTemplate.class), monitorService, null);
        Map<String, Object> result = service.evaluateAllRules();

        assertThat(result.get("evaluated")).isEqualTo(4);
        assertThat(result.get("triggered")).isEqualTo(3);

        verify(monitorService).getWindowAverageMetric("JVM_MEMORY_PCT", 15);
        verify(monitorService).getWindowAverageMetric("CPU_USAGE_PCT", 5);
        verify(monitorService).getWindowAverageMetric("DISK_USAGE_PCT", 30);
        verify(monitorService).getWindowAverageMetric("API_LATENCY_MS", 10);
        verify(monitorService, never()).currentHeapUsagePct();
        verify(monitorService, never()).currentApiAvgLatencyMs();
        verify(monitorService).currentCpuLoadPct();
        verify(monitorService).currentDiskUsagePct();
    }

    @Test
    @DisplayName("GAP-22: listEvents 将 status/severity/metricType 下推至仓储分页查询，避免 OPEN 告警被 >100 条 RESOLVED 事件遮蔽")
    void listEventsPushesFiltersBeforePageLimitSoOpenAlertsAreNotHiddenBehindResolvedEvents() {
        OpsAlertRuleRepository ruleRepo = mock(OpsAlertRuleRepository.class);
        OpsAlertEventRepository eventRepo = mock(OpsAlertEventRepository.class);
        OpsSystemMonitorService monitorService = mock(OpsSystemMonitorService.class);

        OpsAlertEvent olderOpen = new OpsAlertEvent();
        olderOpen.setId(UUID.randomUUID());
        olderOpen.setMetricType("CPU_USAGE_PCT");
        olderOpen.setSeverity("CRITICAL");
        olderOpen.setStatus("OPEN");
        olderOpen.setOccurredAt(Instant.now().minus(2, ChronoUnit.HOURS));

        List<OpsAlertEvent> dbStore = new ArrayList<>();
        dbStore.add(olderOpen);
        for (int i = 0; i < 150; i++) {
            OpsAlertEvent resolved = new OpsAlertEvent();
            resolved.setId(UUID.randomUUID());
            resolved.setMetricType("CPU_USAGE_PCT");
            resolved.setSeverity("WARNING");
            resolved.setStatus("RESOLVED");
            resolved.setOccurredAt(Instant.now().minus(150 - i, ChronoUnit.SECONDS));
            dbStore.add(resolved);
        }

        when(eventRepo.findByFiltersOrderByOccurredAtDesc(any(), any(), any(), any(Pageable.class))).thenAnswer(inv -> {
            String status = inv.getArgument(0);
            String severity = inv.getArgument(1);
            String metricType = inv.getArgument(2);
            Pageable pageable = inv.getArgument(3);
            return dbStore
                .stream()
                .filter(e -> status == null || status.equalsIgnoreCase(e.getStatus()))
                .filter(e -> severity == null || severity.equalsIgnoreCase(e.getSeverity()))
                .filter(e -> metricType == null || metricType.equalsIgnoreCase(e.getMetricType()))
                .sorted(java.util.Comparator.comparing(OpsAlertEvent::getOccurredAt).reversed())
                .limit(pageable.getPageSize())
                .toList();
        });

        OpsAlertRuleService service = new OpsAlertRuleService(ruleRepo, eventRepo, mock(JdbcTemplate.class), monitorService, null);

        List<OpsAlertEvent> openEvents = service.listEvents("open", " critical ", "cpu_usage_pct", 100);

        assertThat(openEvents).containsExactly(olderOpen);
        verify(eventRepo).findByFiltersOrderByOccurredAtDesc(
            eq("OPEN"),
            eq("CRITICAL"),
            eq("CPU_USAGE_PCT"),
            eq(org.springframework.data.domain.PageRequest.of(0, 100))
        );
        verify(eventRepo, never()).findAllByOrderByOccurredAtDesc(any(Pageable.class));
    }

    private static OpsAlertRule rule(String name, String metricType, String targetFilter, String op, double threshold, int windowMinutes) {
        OpsAlertRule r = new OpsAlertRule();
        r.setId(UUID.randomUUID());
        r.setName(name);
        r.setMetricType(metricType);
        r.setTargetFilter(targetFilter);
        r.setOperator(op);
        r.setThresholdValue(threshold);
        r.setWindowMinutes(windowMinutes);
        r.setSeverity("WARNING");
        r.setEnabled(Boolean.TRUE);
        return r;
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void set(Instant next) {
            current.set(next);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
