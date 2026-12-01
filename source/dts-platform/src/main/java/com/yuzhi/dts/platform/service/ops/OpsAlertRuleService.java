package com.yuzhi.dts.platform.service.ops;

import com.yuzhi.dts.platform.domain.ops.OpsAlertEvent;
import com.yuzhi.dts.platform.domain.ops.OpsAlertRule;
import com.yuzhi.dts.platform.repository.ops.OpsAlertEventRepository;
import com.yuzhi.dts.platform.repository.ops.OpsAlertRuleRepository;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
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
        "CPU_USAGE_PCT"
    );
    private static final Set<String> VALID_OPERATORS = Set.of("GT", "GTE", "LT", "LTE");

    private final OpsAlertRuleRepository ruleRepo;
    private final OpsAlertEventRepository eventRepo;
    private final JdbcTemplate jdbcTemplate;
    private final OpsSystemMonitorService systemMonitorService;

    public OpsAlertRuleService(
        OpsAlertRuleRepository ruleRepo,
        OpsAlertEventRepository eventRepo,
        JdbcTemplate jdbcTemplate,
        OpsSystemMonitorService systemMonitorService
    ) {
        this.ruleRepo = ruleRepo;
        this.eventRepo = eventRepo;
        this.jdbcTemplate = jdbcTemplate;
        this.systemMonitorService = systemMonitorService;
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
        List<Map<String, Object>> details = new ArrayList<>();

        for (OpsAlertRule rule : rules) {
            evaluated++;
            try {
                double observed = observeMetric(rule);
                if (matchesThreshold(observed, rule.getOperator(), rule.getThresholdValue())) {
                    if (!eventRepo.existsByRuleIdAndStatus(rule.getId(), "OPEN")) {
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
                        details.add(Map.of("ruleId", rule.getId().toString(), "ruleName", rule.getName(), "observed", observed));
                    }
                }
            } catch (Exception ex) {
                log.debug("Ops alert rule {} evaluation skipped: {}", rule.getId(), ex.getMessage());
            }
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("evaluated", evaluated);
        resp.put("triggered", triggered);
        resp.put("details", details);
        return resp;
    }

    private double observeMetric(OpsAlertRule rule) {
        int minutes = rule.getWindowMinutes() != null && rule.getWindowMinutes() > 0 ? rule.getWindowMinutes() : 60;
        Timestamp since = Timestamp.from(Instant.now().minus(minutes, ChronoUnit.MINUTES));
        String filter = StringUtils.hasText(rule.getTargetFilter()) ? rule.getTargetFilter().trim() : null;

        return switch (rule.getMetricType()) {
            case "JVM_MEMORY_PCT" -> systemMonitorService.currentHeapUsagePct();
            case "CPU_USAGE_PCT" -> systemMonitorService.currentCpuLoadPct();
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
