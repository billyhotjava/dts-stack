package com.yuzhi.dts.platform.service.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.ops.OpsAlertEvent;
import com.yuzhi.dts.platform.domain.ops.OpsAlertRule;
import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import com.yuzhi.dts.platform.repository.ops.OpsAlertEventRepository;
import com.yuzhi.dts.platform.repository.ops.OpsAlertRuleRepository;
import com.yuzhi.dts.platform.repository.security.SecurityBackupRunRepository;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;

class OpsMonitorAndAlertLifecycleTest {

    @Test
    @DisplayName("S10/T02: OpsSystemMonitorService 输出真实磁盘使用率与 Micrometer 接口耗时指标，无 MeterRegistry 时优雅降级")
    @SuppressWarnings("unchecked")
    void systemMonitorReportsDiskCapacityAndMicrometerApiLatency() {
        DataSource ds = mock(DataSource.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), any(Class.class))).thenReturn(null);

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Timer t1 = Timer.builder("http.server.requests").tag("uri", "/api/catalog").register(registry);
        Timer t2 = Timer.builder("http.server.requests").tag("uri", "/api/ops").register(registry);
        t1.record(100, TimeUnit.MILLISECONDS);
        t2.record(300, TimeUnit.MILLISECONDS);

        OpsSystemMonitorService monitor = new OpsSystemMonitorService(ds, jdbc, registry);
        monitor.setDiskMonitorPath("/");

        Map<String, Object> summary = monitor.getResourceSummary();
        assertThat(summary).containsKeys("jvm", "disk", "apiLatency", "connectionPool", "database", "services");

        Map<String, Object> disk = (Map<String, Object>) summary.get("disk");
        assertThat(((Number) disk.get("totalGb")).doubleValue()).isGreaterThan(0.0);
        assertThat(((Number) disk.get("usableGb")).doubleValue()).isGreaterThanOrEqualTo(0.0);
        assertThat(((Number) disk.get("usedGb")).doubleValue()).isGreaterThanOrEqualTo(0.0);
        double pct = ((Number) disk.get("diskUsagePct")).doubleValue();
        assertThat(pct).isBetween(0.0, 100.0);

        Map<String, Object> latency = (Map<String, Object>) summary.get("apiLatency");
        assertThat(latency.get("requestCount")).isEqualTo(2L);
        assertThat(((Number) latency.get("avgLatencyMs")).doubleValue()).isEqualTo(200.0);
        assertThat(((Number) latency.get("maxLatencyMs")).doubleValue()).isEqualTo(300.0);

        Map<String, Object> trends = monitor.getPerformanceTrends();
        Map<String, Object> latest = (Map<String, Object>) trends.get("latest");
        assertThat(latest).containsKeys("diskUsagePct", "avgLatencyMs", "maxLatencyMs", "requestCount");
        assertThat(latest.get("requestCount")).isEqualTo(2L);

        // Graceful degradation without MeterRegistry
        OpsSystemMonitorService noMeterMonitor = new OpsSystemMonitorService(ds, jdbc);
        Map<String, Object> fallbackLatency = noMeterMonitor.currentApiLatencyStats();
        assertThat(fallbackLatency.get("requestCount")).isEqualTo(0L);
        assertThat(((Number) fallbackLatency.get("avgLatencyMs")).doubleValue()).isEqualTo(0.0);
        assertThat(((Number) fallbackLatency.get("maxLatencyMs")).doubleValue()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("S10/T02: 磁盘告警完整状态机：超阈值触发 -> ACK未恢复不刷屏 -> 指标恢复自动RESOLVED -> 再超阈值触发新告警")
    void diskAlertLifecycleTriggerAckNoSpamAutoResolveAndReTrigger() {
        OpsAlertRuleRepository ruleRepo = mock(OpsAlertRuleRepository.class);
        OpsAlertEventRepository eventRepo = mock(OpsAlertEventRepository.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        OpsSystemMonitorService monitorService = mock(OpsSystemMonitorService.class);
        SecurityBackupRunRepository backupRunRepo = mock(SecurityBackupRunRepository.class);

        List<OpsAlertEvent> store = wireInMemoryEventStore(eventRepo);

        OpsAlertRule diskRule = new OpsAlertRule();
        diskRule.setId(UUID.randomUUID());
        diskRule.setName("根分区磁盘告警");
        diskRule.setMetricType("DISK_USAGE");
        diskRule.setOperator("GT");
        diskRule.setThresholdValue(85.0);
        diskRule.setWindowMinutes(15);
        diskRule.setSeverity("CRITICAL");
        diskRule.setEnabled(Boolean.TRUE);
        when(ruleRepo.findByEnabledTrueOrderByUpdatedAtDesc()).thenReturn(List.of(diskRule));

        OpsAlertRuleService service = new OpsAlertRuleService(ruleRepo, eventRepo, jdbcTemplate, monitorService, backupRunRepo);

        // Phase 1: Breach (92% > 85%) -> triggers OPEN event #1
        AtomicReference<Double> diskPct = new AtomicReference<>(92.0);
        when(monitorService.currentDiskUsagePct()).thenAnswer(inv -> diskPct.get());

        Map<String, Object> eval1 = service.evaluateAllRules();
        assertThat(eval1.get("triggered")).isEqualTo(1);
        assertThat(eval1.get("resolved")).isEqualTo(0);
        assertThat(store).hasSize(1);
        OpsAlertEvent firstEvent = store.get(0);
        assertThat(firstEvent.getStatus()).isEqualTo("OPEN");
        assertThat(firstEvent.getMetricType()).isEqualTo("DISK_USAGE");

        // Phase 2: Operator ACKs event #1 while disk is still at 93% -> must NOT create duplicate event
        service.acknowledgeEvent(firstEvent.getId(), "opadmin");
        assertThat(firstEvent.getStatus()).isEqualTo("ACKED");

        diskPct.set(93.5);
        Map<String, Object> eval2 = service.evaluateAllRules();
        assertThat(eval2.get("triggered")).isEqualTo(0);
        assertThat(eval2.get("resolved")).isEqualTo(0);
        assertThat(store).hasSize(1);
        assertThat(firstEvent.getStatus()).isEqualTo("ACKED");

        // Phase 3: Disk usage recovers to 60% -> auto-resolves ACKED event #1 to RESOLVED
        diskPct.set(60.0);
        Map<String, Object> eval3 = service.evaluateAllRules();
        assertThat(eval3.get("triggered")).isEqualTo(0);
        assertThat(eval3.get("resolved")).isEqualTo(1);
        assertThat(firstEvent.getStatus()).isEqualTo("RESOLVED");
        assertThat(firstEvent.getResolvedBy()).isEqualTo("system:auto-recovery");
        assertThat(firstEvent.getResolvedAt()).isNotNull();

        // Phase 4: Disk usage breaches again (91%) -> creates NEW event #2 (OPEN), leaving #1 RESOLVED
        diskPct.set(91.0);
        Map<String, Object> eval4 = service.evaluateAllRules();
        assertThat(eval4.get("triggered")).isEqualTo(1);
        assertThat(store).hasSize(2);
        assertThat(store.get(0).getStatus()).isEqualTo("RESOLVED");
        assertThat(store.get(1).getStatus()).isEqualTo("OPEN");
        assertThat(store.get(1).getId()).isNotEqualTo(firstEvent.getId());
    }

    @Test
    @DisplayName("S10/T02: BACKUP_FAILURE 通过 SecurityBackupRunRepository 只读 State-Pull 评估真实备份失败并支持恢复")
    void backupFailureRulePullsReadOnlyBackupRunStateAndAutoResolves() {
        OpsAlertRuleRepository ruleRepo = mock(OpsAlertRuleRepository.class);
        OpsAlertEventRepository eventRepo = mock(OpsAlertEventRepository.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        OpsSystemMonitorService monitorService = mock(OpsSystemMonitorService.class);
        SecurityBackupRunRepository backupRunRepo = mock(SecurityBackupRunRepository.class);

        List<OpsAlertEvent> store = wireInMemoryEventStore(eventRepo);

        OpsAlertRule backupRule = new OpsAlertRule();
        backupRule.setId(UUID.randomUUID());
        backupRule.setName("平台库备份失败告警");
        backupRule.setMetricType("BACKUP_FAILURE");
        backupRule.setOperator("GTE");
        backupRule.setThresholdValue(1.0);
        backupRule.setWindowMinutes(60);
        backupRule.setSeverity("CRITICAL");
        backupRule.setEnabled(Boolean.TRUE);
        when(ruleRepo.findByEnabledTrueOrderByUpdatedAtDesc()).thenReturn(List.of(backupRule));

        SecurityBackupPlan plan = new SecurityBackupPlan();
        plan.setId(UUID.randomUUID());
        plan.setTargetKey("dts-pg");
        plan.setTitle("PG 全量备份");

        SecurityBackupRun recentFail = new SecurityBackupRun();
        recentFail.setId(UUID.randomUUID());
        recentFail.setPlan(plan);
        recentFail.setResult("FAIL");
        recentFail.setFinishedAt(Instant.now().minus(5, ChronoUnit.MINUTES));

        SecurityBackupRun oldFail = new SecurityBackupRun();
        oldFail.setId(UUID.randomUUID());
        oldFail.setPlan(plan);
        oldFail.setResult("FAIL");
        oldFail.setFinishedAt(Instant.now().minus(3, ChronoUnit.HOURS));

        SecurityBackupRun recentSuccess = new SecurityBackupRun();
        recentSuccess.setId(UUID.randomUUID());
        recentSuccess.setPlan(plan);
        recentSuccess.setResult("SUCCESS");
        recentSuccess.setFinishedAt(Instant.now().minus(2, ChronoUnit.MINUTES));

        when(backupRunRepo.findAll()).thenReturn(List.of(recentFail, oldFail, recentSuccess));

        OpsAlertRuleService service = new OpsAlertRuleService(ruleRepo, eventRepo, jdbcTemplate, monitorService, backupRunRepo);

        // Triggers because 1 failure exists within 60-minute window
        Map<String, Object> evalFail = service.evaluateAllRules();
        assertThat(evalFail.get("triggered")).isEqualTo(1);
        assertThat(store).singleElement().satisfies(ev -> {
            assertThat(ev.getStatus()).isEqualTo("OPEN");
            assertThat(ev.getObservedValue()).isEqualTo(1.0);
        });
        verify(backupRunRepo, never()).save(any());

        // When no failures exist in window -> auto-resolves
        when(backupRunRepo.findAll()).thenReturn(List.of(oldFail, recentSuccess));
        Map<String, Object> evalRecovered = service.evaluateAllRules();
        assertThat(evalRecovered.get("resolved")).isEqualTo(1);
        assertThat(store.get(0).getStatus()).isEqualTo("RESOLVED");
    }

    private static List<OpsAlertEvent> wireInMemoryEventStore(OpsAlertEventRepository eventRepo) {
        List<OpsAlertEvent> store = new ArrayList<>();
        when(eventRepo.save(any(OpsAlertEvent.class))).thenAnswer(inv -> {
            OpsAlertEvent ev = inv.getArgument(0);
            if (ev.getId() == null) ev.setId(UUID.randomUUID());
            store.removeIf(existing -> ev.getId().equals(existing.getId()));
            store.add(ev);
            return ev;
        });
        when(eventRepo.findById(any(UUID.class))).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            return store.stream().filter(e -> id.equals(e.getId())).findFirst();
        });
        when(eventRepo.existsByRuleIdAndStatus(any(UUID.class), anyString())).thenAnswer(inv -> {
            UUID ruleId = inv.getArgument(0);
            String status = inv.getArgument(1);
            return store.stream().anyMatch(e -> ruleId.equals(e.getRuleId()) && status.equalsIgnoreCase(e.getStatus()));
        });
        when(eventRepo.findByRuleIdAndStatusIn(any(UUID.class), any())).thenAnswer(inv -> {
            UUID ruleId = inv.getArgument(0);
            Collection<String> statuses = inv.getArgument(1);
            return store
                .stream()
                .filter(e ->
                    ruleId.equals(e.getRuleId()) &&
                    statuses != null &&
                    statuses.stream().anyMatch(s -> s.equalsIgnoreCase(e.getStatus()))
                )
                .toList();
        });
        when(eventRepo.findAllByOrderByOccurredAtDesc(any(Pageable.class))).thenAnswer(inv -> {
            Pageable pageable = inv.getArgument(0);
            int limit = pageable != null && pageable.isPaged() ? pageable.getPageSize() : Integer.MAX_VALUE;
            return store
                .stream()
                .sorted(Comparator.comparing(OpsAlertEvent::getOccurredAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(limit)
                .toList();
        });
        return store;
    }
}
