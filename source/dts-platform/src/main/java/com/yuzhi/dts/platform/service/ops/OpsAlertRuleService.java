package com.yuzhi.dts.platform.service.ops;

import com.yuzhi.dts.platform.domain.ops.OpsAlertEvent;
import com.yuzhi.dts.platform.domain.ops.OpsAlertRule;
import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import com.yuzhi.dts.platform.repository.ops.OpsAlertEventRepository;
import com.yuzhi.dts.platform.repository.ops.OpsAlertRuleRepository;
import com.yuzhi.dts.platform.repository.security.SecurityBackupRunRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Pure State-Pull custom alert rule evaluation & alert event lifecycle service (v2.2.5 S10/T01).
 */
@Service
@Transactional
public class OpsAlertRuleService {

    private static final Logger log = LoggerFactory.getLogger(OpsAlertRuleService.class);
    private static final Set<String> VALID_METRICS = Set.of(
        "FAILURE_COUNT",
        "FAILURE_RATE",
        "DURATION_MS",
        "QUALITY_FAILURES",
        "JVM_MEMORY_PCT",
        "CPU_USAGE_PCT",
        "DISK_USAGE",
        "DISK_USAGE_PCT",
        "BACKUP_FAILURE",
        "API_LATENCY_MS"
    );
    private static final Set<String> VALID_OPERATORS = Set.of("GT", "GTE", "LT", "LTE");
    private static final Set<String> BACKUP_FAILURE_RESULTS = Set.of("FAIL", "FAILED", "ERROR", "TIMEOUT");

    private final OpsAlertRuleRepository ruleRepo;
    private final OpsAlertEventRepository eventRepo;
    private final JdbcTemplate jdbcTemplate;
    private final OpsSystemMonitorService systemMonitorService;
    private final SecurityBackupRunRepository backupRunRepo;

    public OpsAlertRuleService(
        OpsAlertRuleRepository ruleRepo,
        OpsAlertEventRepository eventRepo,
        JdbcTemplate jdbcTemplate,
        OpsSystemMonitorService systemMonitorService
    ) {
        this(ruleRepo, eventRepo, jdbcTemplate, systemMonitorService, null);
    }

    @Autowired
    public OpsAlertRuleService(
        OpsAlertRuleRepository ruleRepo,
        OpsAlertEventRepository eventRepo,
        JdbcTemplate jdbcTemplate,
        OpsSystemMonitorService systemMonitorService,
        @Nullable SecurityBackupRunRepository backupRunRepo
    ) {
        this.ruleRepo = ruleRepo;
        this.eventRepo = eventRepo;
        this.jdbcTemplate = jdbcTemplate;
        this.systemMonitorService = systemMonitorService;
        this.backupRunRepo = backupRunRepo;
    }

    @Transactional(readOnly = true)
    public List<OpsAlertRule> listRules() {
        return ruleRepo.findAllByOrderByUpdatedAtDesc();
    }

    public OpsAlertRule createRule(OpsAlertRule req, String actor) {
        if (req == null || !StringUtils.hasText(req.getName()) || req.getThresholdValue() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "规则名称与阈值不能为空");
        }
        String metric = normalizeMetric(req.getMetricType());
        String op = normalizeOperator(req.getOperator());
        req.setId(UUID.randomUUID());
        req.setName(req.getName().trim());
        req.setMetricType(metric);
        req.setOperator(op);
        req.setWindowMinutes(req.getWindowMinutes() != null && req.getWindowMinutes() > 0 ? req.getWindowMinutes() : 60);
        req.setSeverity(normalizeSeverity(req.getSeverity()));
        req.setEnabled(req.getEnabled() == null || Boolean.TRUE.equals(req.getEnabled()));
        req.setCreatedBy(actor);
        return ruleRepo.save(req);
    }

    public OpsAlertRule updateRule(UUID id, OpsAlertRule patch) {
        OpsAlertRule existing = ruleRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "告警规则不存在"));
        if (patch == null) return existing;
        if (StringUtils.hasText(patch.getName())) existing.setName(patch.getName().trim());
        if (StringUtils.hasText(patch.getMetricType())) existing.setMetricType(normalizeMetric(patch.getMetricType()));
        if (patch.getTargetFilter() != null) existing.setTargetFilter(StringUtils.hasText(patch.getTargetFilter()) ? patch.getTargetFilter().trim() : null);
        if (StringUtils.hasText(patch.getOperator())) existing.setOperator(normalizeOperator(patch.getOperator()));
        if (patch.getThresholdValue() != null) existing.setThresholdValue(patch.getThresholdValue());
        if (patch.getWindowMinutes() != null && patch.getWindowMinutes() > 0) existing.setWindowMinutes(patch.getWindowMinutes());
        if (StringUtils.hasText(patch.getSeverity())) existing.setSeverity(normalizeSeverity(patch.getSeverity()));
        if (patch.getEnabled() != null) existing.setEnabled(patch.getEnabled());
        if (patch.getOwnerLogin() != null) existing.setOwnerLogin(StringUtils.hasText(patch.getOwnerLogin()) ? patch.getOwnerLogin().trim() : null);
        existing.setUpdatedAt(Instant.now());
        return ruleRepo.save(existing);
    }

    public void deleteRule(UUID id) {
        ruleRepo.deleteById(id);
    }

    @Transactional(readOnly = true)
    public List<OpsAlertEvent> listEvents(String status, String severity, String metricType, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        String normStatus = StringUtils.hasText(status) ? status.trim().toUpperCase(Locale.ROOT) : null;
        String normSeverity = StringUtils.hasText(severity) ? severity.trim().toUpperCase(Locale.ROOT) : null;
        String normMetric = StringUtils.hasText(metricType) ? metricType.trim().toUpperCase(Locale.ROOT) : null;
        return eventRepo
            .findAllByOrderByOccurredAtDesc(PageRequest.of(0, safeLimit))
            .stream()
            .filter(e -> normStatus == null || normStatus.equalsIgnoreCase(e.getStatus()))
            .filter(e -> normSeverity == null || normSeverity.equalsIgnoreCase(e.getSeverity()))
            .filter(e -> normMetric == null || normMetric.equalsIgnoreCase(e.getMetricType()))
            .toList();
    }

    public OpsAlertEvent acknowledgeEvent(UUID id, String actor) {
        OpsAlertEvent ev = eventRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "告警事件不存在"));
        if (!"RESOLVED".equalsIgnoreCase(ev.getStatus())) {
            ev.setStatus("ACKED");
            ev.setAckedBy(actor);
            ev.setAckedAt(Instant.now());
        }
        return eventRepo.save(ev);
    }

    public OpsAlertEvent resolveEvent(UUID id, String note, String actor) {
        OpsAlertEvent ev = eventRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "告警事件不存在"));
        ev.setStatus("RESOLVED");
        ev.setResolvedBy(actor);
        ev.setResolvedAt(Instant.now());
        ev.setResolveNote(StringUtils.hasText(note) ? note.trim() : null);
        return eventRepo.save(ev);
    }

    public Map<String, Object> evaluateAllRules() {
        List<OpsAlertRule> rules = ruleRepo.findByEnabledTrueOrderByUpdatedAtDesc();
        int evaluated = 0;
        int triggered = 0;
        int resolved = 0;
        List<Map<String, Object>> details = new ArrayList<>();

        for (OpsAlertRule rule : rules) {
            evaluated++;
            try {
                double observed = observeMetric(rule);
                boolean breaching = matchesThreshold(observed, rule.getOperator(), rule.getThresholdValue());
                boolean hasActiveEvent =
                    eventRepo.existsByRuleIdAndStatus(rule.getId(), "OPEN") ||
                    eventRepo.existsByRuleIdAndStatus(rule.getId(), "ACKED");
                if (breaching) {
                    if (!hasActiveEvent) {
                        OpsAlertEvent ev = new OpsAlertEvent();
                        ev.setId(UUID.randomUUID());
                        ev.setRuleId(rule.getId());
                        ev.setRuleName(rule.getName());
                        ev.setMetricType(rule.getMetricType());
                        ev.setSeverity(rule.getSeverity());
                        ev.setStatus("OPEN");
                        ev.setTitle("告警触发：" + rule.getName());
                        ev.setMessage(
                            String.format(
                                "指标 %s 观测值 %.2f 触发阈值 %s %.2f（窗口 %d 分钟）",
                                rule.getMetricType(),
                                observed,
                                rule.getOperator(),
                                rule.getThresholdValue(),
                                rule.getWindowMinutes()
                            )
                        );
                        ev.setObservedValue(observed);
                        ev.setThresholdValue(rule.getThresholdValue());
                        ev.setOccurredAt(Instant.now());
                        eventRepo.save(ev);
                        triggered++;
                        details.add(
                            Map.of(
                                "ruleId", rule.getId().toString(),
                                "ruleName", rule.getName(),
                                "action", "TRIGGERED",
                                "observed", observed
                            )
                        );
                    }
                } else if (hasActiveEvent) {
                    int recoveredCount = autoResolveActiveEvents(rule, observed);
                    if (recoveredCount > 0) {
                        resolved += recoveredCount;
                        details.add(
                            Map.of(
                                "ruleId", rule.getId().toString(),
                                "ruleName", rule.getName(),
                                "action", "RESOLVED",
                                "observed", observed,
                                "resolvedEvents", recoveredCount
                            )
                        );
                    }
                }
            } catch (Exception ex) {
                log.debug("Ops alert rule {} evaluation skipped: {}", rule.getId(), ex.getMessage());
            }
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("evaluated", evaluated);
        resp.put("triggered", triggered);
        resp.put("resolved", resolved);
        resp.put("details", details);
        return resp;
    }

    private int autoResolveActiveEvents(OpsAlertRule rule, double observed) {
        List<OpsAlertEvent> recent = eventRepo.findAllByOrderByOccurredAtDesc(PageRequest.of(0, 200));
        if (recent == null || recent.isEmpty()) {
            return 0;
        }
        int count = 0;
        Instant now = Instant.now();
        String note = String.format("指标 %s 已恢复正常（当前观测值 %.2f）", rule.getMetricType(), observed);
        for (OpsAlertEvent ev : recent) {
            if (ev == null || !rule.getId().equals(ev.getRuleId())) {
                continue;
            }
            if ("OPEN".equalsIgnoreCase(ev.getStatus()) || "ACKED".equalsIgnoreCase(ev.getStatus())) {
                ev.setStatus("RESOLVED");
                ev.setResolvedBy("system:auto-recovery");
                ev.setResolvedAt(now);
                ev.setResolveNote(note);
                eventRepo.save(ev);
                count++;
            }
        }
        return count;
    }

    private double observeMetric(OpsAlertRule rule) {
        int minutes = rule.getWindowMinutes() != null && rule.getWindowMinutes() > 0 ? rule.getWindowMinutes() : 60;
        Instant sinceInstant = Instant.now().minus(minutes, ChronoUnit.MINUTES);
        Timestamp since = Timestamp.from(sinceInstant);
        String filter = StringUtils.hasText(rule.getTargetFilter()) ? rule.getTargetFilter().trim() : null;

        return switch (rule.getMetricType()) {
            case "JVM_MEMORY_PCT" -> systemMonitorService.currentHeapUsagePct();
            case "CPU_USAGE_PCT" -> systemMonitorService.currentCpuLoadPct();
            case "DISK_USAGE", "DISK_USAGE_PCT" -> systemMonitorService.currentDiskUsagePct();
            case "API_LATENCY_MS" -> systemMonitorService.currentApiAvgLatencyMs();
            case "BACKUP_FAILURE" -> countRecentBackupFailures(sinceInstant, since, filter);
            case "QUALITY_FAILURES" -> {
                Long c = jdbcTemplate.queryForObject(
                    "select count(*) from gov_quality_run where upper(coalesce(status,'')) in ('FAILED','WARNING') and created_date >= ?",
                    Long.class,
                    since
                );
                yield c != null ? c.doubleValue() : 0.0;
            }
            case "FAILURE_COUNT" -> {
                Long c = filter == null
                    ? jdbcTemplate.queryForObject(
                        "select count(*) from infra_external_run_log where upper(coalesce(status,'')) in ('FAILED','FAIL','ERROR','TIMEOUT') and coalesce(finished_at, started_at, created_date) >= ?",
                        Long.class,
                        since
                    )
                    : jdbcTemplate.queryForObject(
                        "select count(*) from infra_external_run_log where upper(coalesce(status,'')) in ('FAILED','FAIL','ERROR','TIMEOUT') and lower(coalesce(entry_key,'')) = lower(?) and coalesce(finished_at, started_at, created_date) >= ?",
                        Long.class,
                        filter,
                        since
                    );
                yield c != null ? c.doubleValue() : 0.0;
            }
            case "FAILURE_RATE" -> {
                Long total = jdbcTemplate.queryForObject(
                    "select count(*) from infra_external_run_log where coalesce(finished_at, started_at, created_date) >= ?",
                    Long.class,
                    since
                );
                if (total == null || total == 0L) yield 0.0;
                Long failed = jdbcTemplate.queryForObject(
                    "select count(*) from infra_external_run_log where upper(coalesce(status,'')) in ('FAILED','FAIL','ERROR','TIMEOUT') and coalesce(finished_at, started_at, created_date) >= ?",
                    Long.class,
                    since
                );
                yield failed != null ? (failed * 100.0 / total) : 0.0;
            }
            case "DURATION_MS" -> {
                Double maxDur = jdbcTemplate.queryForObject(
                    "select coalesce(max(duration_ms), 0) from infra_external_run_log where coalesce(finished_at, started_at, created_date) >= ?",
                    Double.class,
                    since
                );
                yield maxDur != null ? maxDur : 0.0;
            }
            default -> 0.0;
        };
    }

    private double countRecentBackupFailures(Instant sinceInstant, Timestamp sinceTs, String filter) {
        if (backupRunRepo != null) {
            List<SecurityBackupRun> runs = backupRunRepo.findAll();
            if (runs == null || runs.isEmpty()) {
                return 0.0;
            }
            long failedCount = 0L;
            for (SecurityBackupRun run : runs) {
                if (run == null || !isBackupFailureResult(run.getResult())) {
                    continue;
                }
                Instant ts = run.getFinishedAt() != null
                    ? run.getFinishedAt()
                    : (run.getStartedAt() != null ? run.getStartedAt() : run.getCreatedDate());
                if (ts == null || ts.isBefore(sinceInstant)) {
                    continue;
                }
                if (filter != null && !matchesBackupFilter(run.getPlan(), filter)) {
                    continue;
                }
                failedCount++;
            }
            return (double) failedCount;
        }
        if (jdbcTemplate != null) {
            Long c = jdbcTemplate.queryForObject(
                "select count(*) from security_backup_run where upper(coalesce(result,'')) in ('FAIL','FAILED','ERROR','TIMEOUT') and coalesce(finished_at, started_at, created_date) >= ?",
                Long.class,
                sinceTs
            );
            return c != null ? c.doubleValue() : 0.0;
        }
        return 0.0;
    }

    private static boolean isBackupFailureResult(String result) {
        if (!StringUtils.hasText(result)) {
            return false;
        }
        return BACKUP_FAILURE_RESULTS.contains(result.trim().toUpperCase(Locale.ROOT));
    }

    private static boolean matchesBackupFilter(SecurityBackupPlan plan, String filter) {
        if (plan == null) {
            return false;
        }
        if (plan.getId() != null && filter.equalsIgnoreCase(plan.getId().toString())) {
            return true;
        }
        if (StringUtils.hasText(plan.getTargetKey()) && filter.equalsIgnoreCase(plan.getTargetKey().trim())) {
            return true;
        }
        return StringUtils.hasText(plan.getTitle()) && filter.equalsIgnoreCase(plan.getTitle().trim());
    }

    public static boolean matchesThreshold(double observed, String operator, double threshold) {
        return switch (operator == null ? "GT" : operator.trim().toUpperCase(Locale.ROOT)) {
            case "GTE" -> observed >= threshold;
            case "LT" -> observed < threshold;
            case "LTE" -> observed <= threshold;
            default -> observed > threshold;
        };
    }

    private String normalizeMetric(String raw) {
        String u = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_METRICS.contains(u)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的监控指标：" + raw);
        }
        return u;
    }

    private String normalizeOperator(String raw) {
        String u = StringUtils.hasText(raw) ? raw.trim().toUpperCase(Locale.ROOT) : "GT";
        return VALID_OPERATORS.contains(u) ? u : "GT";
    }

    private String normalizeSeverity(String raw) {
        String u = StringUtils.hasText(raw) ? raw.trim().toUpperCase(Locale.ROOT) : "WARNING";
        return List.of("INFO", "WARNING", "CRITICAL").contains(u) ? u : "WARNING";
    }
}
