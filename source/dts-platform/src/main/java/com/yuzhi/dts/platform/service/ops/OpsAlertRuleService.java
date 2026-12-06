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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.DoubleSupplier;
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
    private static final String API_ERROR_RATE = "API_ERROR_RATE";
    private static final String LOCAL_SERVICE_NAME = "dts-platform";
    private static final Set<String> PEER_SERVICE_NAMES = Set.of(
        "dts-ingestion",
        "dts-dataservice",
        "dts-analytics",
        "dts-admin",
        "dts-mdm"
    );
    private static final Set<String> ALL_SERVICE_NAMES = Set.of(
        LOCAL_SERVICE_NAME,
        "dts-ingestion",
        "dts-dataservice",
        "dts-analytics",
        "dts-admin",
        "dts-mdm"
    );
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
        "API_LATENCY_MS",
        API_ERROR_RATE
    );
    private static final Set<String> VALID_OPERATORS = Set.of("GT", "GTE", "LT", "LTE");
    private static final Set<String> BACKUP_FAILURE_RESULTS = Set.of("FAIL", "FAILED", "ERROR", "TIMEOUT");
    private static final List<String> ACTIVE_EVENT_STATUSES = List.of("OPEN", "ACKED");
    private static final String EXTERNAL_RUN_TARGET_FILTER_CLAUSE =
        " and (lower(coalesce(entry_key,'')) like ? escape '!'"
        + " or lower(coalesce(artifact_name,'')) like ? escape '!'"
        + " or lower(coalesce(cast(artifact_id as varchar),'')) like ? escape '!'"
        + " or lower(coalesce(external_run_id,'')) like ? escape '!')";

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
        int windowMinutes = req.getWindowMinutes() != null && req.getWindowMinutes() > 0 ? req.getWindowMinutes() : 60;
        validateMetricScope(metric, req.getTargetFilter(), windowMinutes);
        req.setId(UUID.randomUUID());
        req.setName(req.getName().trim());
        req.setMetricType(metric);
        req.setOperator(op);
        req.setWindowMinutes(windowMinutes);
        req.setSeverity(normalizeSeverity(req.getSeverity()));
        req.setEnabled(req.getEnabled() == null || Boolean.TRUE.equals(req.getEnabled()));
        req.setCreatedBy(actor);
        return ruleRepo.save(req);
    }

    public OpsAlertRule updateRule(UUID id, RuleUpdate patch) {
        OpsAlertRule existing = ruleRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "告警规则不存在"));
        if (patch == null) return existing;
        if (StringUtils.hasText(patch.name())) existing.setName(patch.name().trim());
        if (StringUtils.hasText(patch.metricType())) existing.setMetricType(normalizeMetric(patch.metricType()));
        if (patch.targetFilter() != null) existing.setTargetFilter(StringUtils.hasText(patch.targetFilter()) ? patch.targetFilter().trim() : null);
        if (StringUtils.hasText(patch.operator())) existing.setOperator(normalizeOperator(patch.operator()));
        if (patch.thresholdValue() != null) existing.setThresholdValue(patch.thresholdValue());
        if (patch.windowMinutes() != null && patch.windowMinutes() > 0) existing.setWindowMinutes(patch.windowMinutes());
        validateMetricScope(existing.getMetricType(), existing.getTargetFilter(), existing.getWindowMinutes());
        if (StringUtils.hasText(patch.severity())) existing.setSeverity(normalizeSeverity(patch.severity()));
        if (patch.enabled() != null) existing.setEnabled(patch.enabled());
        if (patch.ownerLogin() != null) existing.setOwnerLogin(StringUtils.hasText(patch.ownerLogin()) ? patch.ownerLogin().trim() : null);
        existing.setUpdatedAt(Instant.now());
        return ruleRepo.save(existing);
    }

    private void validateMetricScope(String metric, String targetFilter, int windowMinutes) {
        String normalizedFilter = StringUtils.hasText(targetFilter) ? targetFilter.trim().toLowerCase(Locale.ROOT) : null;
        if (API_ERROR_RATE.equals(metric)) {
            if (normalizedFilter != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "平台 API 错误率按全局统计，请清空对象过滤");
            }
            long maxWindow = systemMonitorService.maximumApiErrorWindowMinutes();
            if (windowMinutes > maxWindow) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "平台 API 错误率统计窗口至多 " + maxWindow + " 分钟");
            }
            return;
        }
        if ("JVM_MEMORY_PCT".equals(metric) || "CPU_USAGE_PCT".equals(metric)) {
            if (normalizedFilter != null && !ALL_SERVICE_NAMES.contains(normalizedFilter)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "系统资源指标的对象过滤仅支持平台或已知微服务名（dts-platform/dts-ingestion/dts-dataservice/dts-analytics/dts-admin/dts-mdm）"
                );
            }
            return;
        }
        if ("DISK_USAGE".equals(metric) || "DISK_USAGE_PCT".equals(metric) || "API_LATENCY_MS".equals(metric)) {
            if (normalizedFilter != null && !LOCAL_SERVICE_NAME.equals(normalizedFilter)) {
                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "磁盘与接口延迟指标仅支持本机平台服务（留空或填写 dts-platform）"
                );
            }
        }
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
        return eventRepo.findByFiltersOrderByOccurredAtDesc(
            normStatus,
            normSeverity,
            normMetric,
            PageRequest.of(0, safeLimit)
        );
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
        int insufficientData = 0;
        List<Map<String, Object>> details = new ArrayList<>();

        for (OpsAlertRule rule : rules) {
            evaluated++;
            try {
                Optional<Double> observation = observeMetric(rule);
                if (observation.isEmpty()) {
                    insufficientData++;
                    continue;
                }
                double observed = observation.orElseThrow();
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
        resp.put("insufficientData", insufficientData);
        resp.put("details", details);
        return resp;
    }

    private int autoResolveActiveEvents(OpsAlertRule rule, double observed) {
        List<OpsAlertEvent> activeEvents = eventRepo.findByRuleIdAndStatusIn(rule.getId(), ACTIVE_EVENT_STATUSES);
        if (activeEvents == null || activeEvents.isEmpty()) {
            return 0;
        }
        int count = 0;
        Instant now = Instant.now();
        String note = String.format("指标 %s 已恢复正常（当前观测值 %.2f）", rule.getMetricType(), observed);
        for (OpsAlertEvent ev : activeEvents) {
            if (ev == null) {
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

    private Optional<Double> observeMetric(OpsAlertRule rule) {
        int minutes = rule.getWindowMinutes() != null && rule.getWindowMinutes() > 0 ? rule.getWindowMinutes() : 60;
        if (API_ERROR_RATE.equals(rule.getMetricType())) {
            return systemMonitorService.getWindowApiServerErrorRate(minutes);
        }
        Instant sinceInstant = Instant.now().minus(minutes, ChronoUnit.MINUTES);
        Timestamp since = Timestamp.from(sinceInstant);
        String filter = StringUtils.hasText(rule.getTargetFilter()) ? rule.getTargetFilter().trim() : null;
        String normalizedServiceFilter = filter != null ? filter.toLowerCase(Locale.ROOT) : null;
        String like = filter != null ? toContainsLikePattern(filter) : null;

        return switch (rule.getMetricType()) {
            case "JVM_MEMORY_PCT" -> observeScopedJvmOrCpuMetric(
                "JVM_MEMORY_PCT",
                normalizedServiceFilter,
                minutes,
                systemMonitorService::currentHeapUsagePct
            );
            case "CPU_USAGE_PCT" -> observeScopedJvmOrCpuMetric(
                "CPU_USAGE_PCT",
                normalizedServiceFilter,
                minutes,
                systemMonitorService::currentCpuLoadPct
            );
            case "DISK_USAGE", "DISK_USAGE_PCT" -> observeLocalOnlySystemMetric(
                rule.getMetricType(),
                normalizedServiceFilter,
                minutes,
                systemMonitorService::currentDiskUsagePct
            );
            case "API_LATENCY_MS" -> observeLocalOnlySystemMetric(
                "API_LATENCY_MS",
                normalizedServiceFilter,
                minutes,
                systemMonitorService::currentApiAvgLatencyMs
            );
            case "BACKUP_FAILURE" -> Optional.of(countRecentBackupFailures(sinceInstant, since, filter));
            case "QUALITY_FAILURES" -> Optional.of(queryQualityFailures(since, like));
            case "FAILURE_COUNT" -> Optional.of(queryFailureCount(since, like));
            case "FAILURE_RATE" -> Optional.of(queryFailureRate(since, like));
            case "DURATION_MS" -> Optional.of(queryMaxDurationMs(since, like));
            default -> Optional.of(0.0);
        };
    }

    private Optional<Double> observeScopedJvmOrCpuMetric(
        String metricType,
        String normalizedServiceFilter,
        int windowMinutes,
        DoubleSupplier localFallback
    ) {
        if (normalizedServiceFilter == null || LOCAL_SERVICE_NAME.equals(normalizedServiceFilter)) {
            return Optional.of(observeSystemMetric(metricType, windowMinutes, localFallback));
        }
        if (PEER_SERVICE_NAMES.contains(normalizedServiceFilter)) {
            return systemMonitorService != null
                ? systemMonitorService.observePeerMetric(normalizedServiceFilter, metricType)
                : Optional.empty();
        }
        return Optional.empty();
    }

    private Optional<Double> observeLocalOnlySystemMetric(
        String metricType,
        String normalizedServiceFilter,
        int windowMinutes,
        DoubleSupplier localFallback
    ) {
        if (normalizedServiceFilter == null || LOCAL_SERVICE_NAME.equals(normalizedServiceFilter)) {
            return Optional.of(observeSystemMetric(metricType, windowMinutes, localFallback));
        }
        return Optional.empty();
    }

    private double queryQualityFailures(Timestamp since, String like) {
        Long c = like == null
            ? jdbcTemplate.queryForObject(
                "select count(*) from gov_quality_run where upper(coalesce(status,'')) in ('FAILED','WARNING') and created_date >= ?",
                Long.class,
                since
            )
            : jdbcTemplate.queryForObject(
                "select count(*) from gov_quality_run r"
                    + " left join gov_rule gr on gr.id = r.rule_id"
                    + " left join catalog_dataset cd on cd.id = r.dataset_id"
                    + " where upper(coalesce(r.status,'')) in ('FAILED','WARNING') and r.created_date >= ?"
                    + " and (lower(coalesce(cast(r.rule_id as varchar),'')) like ? escape '!'"
                    + " or lower(coalesce(cast(r.dataset_id as varchar),'')) like ? escape '!'"
                    + " or lower(coalesce(r.trigger_ref,'')) like ? escape '!'"
                    + " or lower(coalesce(gr.code,'')) like ? escape '!'"
                    + " or lower(coalesce(gr.name,'')) like ? escape '!'"
                    + " or lower(coalesce(cd.name,'')) like ? escape '!'"
                    + " or lower(coalesce(cd.hive_table,'')) like ? escape '!')",
                Long.class,
                since,
                like,
                like,
                like,
                like,
                like,
                like,
                like
            );
        return c != null ? c.doubleValue() : 0.0;
    }

    private double queryFailureCount(Timestamp since, String like) {
        Long c = like == null
            ? jdbcTemplate.queryForObject(
                "select count(*) from infra_external_run_log where upper(coalesce(status,'')) in ('FAILED','FAIL','ERROR','TIMEOUT') and coalesce(finished_at, started_at, created_date) >= ?",
                Long.class,
                since
            )
            : jdbcTemplate.queryForObject(
                "select count(*) from infra_external_run_log where upper(coalesce(status,'')) in ('FAILED','FAIL','ERROR','TIMEOUT') and coalesce(finished_at, started_at, created_date) >= ?"
                    + EXTERNAL_RUN_TARGET_FILTER_CLAUSE,
                Long.class,
                since,
                like,
                like,
                like,
                like
            );
        return c != null ? c.doubleValue() : 0.0;
    }

    private double queryFailureRate(Timestamp since, String like) {
        Long total = like == null
            ? jdbcTemplate.queryForObject(
                "select count(*) from infra_external_run_log where coalesce(finished_at, started_at, created_date) >= ?",
                Long.class,
                since
            )
            : jdbcTemplate.queryForObject(
                "select count(*) from infra_external_run_log where coalesce(finished_at, started_at, created_date) >= ?"
                    + EXTERNAL_RUN_TARGET_FILTER_CLAUSE,
                Long.class,
                since,
                like,
                like,
                like,
                like
            );
        if (total == null || total == 0L) return 0.0;
        Long failed = like == null
            ? jdbcTemplate.queryForObject(
                "select count(*) from infra_external_run_log where upper(coalesce(status,'')) in ('FAILED','FAIL','ERROR','TIMEOUT') and coalesce(finished_at, started_at, created_date) >= ?",
                Long.class,
                since
            )
            : jdbcTemplate.queryForObject(
                "select count(*) from infra_external_run_log where upper(coalesce(status,'')) in ('FAILED','FAIL','ERROR','TIMEOUT') and coalesce(finished_at, started_at, created_date) >= ?"
                    + EXTERNAL_RUN_TARGET_FILTER_CLAUSE,
                Long.class,
                since,
                like,
                like,
                like,
                like
            );
        return failed != null ? (failed * 100.0 / total) : 0.0;
    }

    private double queryMaxDurationMs(Timestamp since, String like) {
        Double maxDur = like == null
            ? jdbcTemplate.queryForObject(
                "select coalesce(max(duration_ms), 0) from infra_external_run_log where coalesce(finished_at, started_at, created_date) >= ?",
                Double.class,
                since
            )
            : jdbcTemplate.queryForObject(
                "select coalesce(max(duration_ms), 0) from infra_external_run_log where coalesce(finished_at, started_at, created_date) >= ?"
                    + EXTERNAL_RUN_TARGET_FILTER_CLAUSE,
                Double.class,
                since,
                like,
                like,
                like,
                like
            );
        return maxDur != null ? maxDur : 0.0;
    }

    private double observeSystemMetric(String metricType, int windowMinutes, DoubleSupplier fallback) {
        if (systemMonitorService == null) {
            return 0.0;
        }
        Optional<Double> windowed = systemMonitorService.getWindowAverageMetric(metricType, windowMinutes);
        if (windowed != null && windowed.isPresent()) {
            return windowed.orElseThrow();
        }
        return fallback.getAsDouble();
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
            Long c;
            if (filter == null) {
                c = jdbcTemplate.queryForObject(
                    "select count(*) from security_backup_run where upper(coalesce(result,'')) in ('FAIL','FAILED','ERROR','TIMEOUT') and coalesce(finished_at, started_at, created_date) >= ?",
                    Long.class,
                    sinceTs
                );
            } else {
                String like = toContainsLikePattern(filter);
                c = jdbcTemplate.queryForObject(
                    "select count(*) from security_backup_run r"
                        + " left join security_backup_plan p on p.id = r.plan_id"
                        + " where upper(coalesce(r.result,'')) in ('FAIL','FAILED','ERROR','TIMEOUT')"
                        + " and coalesce(r.finished_at, r.started_at, r.created_date) >= ?"
                        + " and (lower(coalesce(cast(r.plan_id as varchar),'')) like ? escape '!'"
                        + " or lower(coalesce(p.target_key,'')) like ? escape '!'"
                        + " or lower(coalesce(p.title,'')) like ? escape '!')",
                    Long.class,
                    sinceTs,
                    like,
                    like,
                    like
                );
            }
            return c != null ? c.doubleValue() : 0.0;
        }
        return 0.0;
    }

    private static String toContainsLikePattern(String filter) {
        String lower = filter.trim().toLowerCase(Locale.ROOT);
        String escaped = lower.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return "%" + escaped + "%";
    }

    private static boolean isBackupFailureResult(String result) {
        if (!StringUtils.hasText(result)) {
            return false;
        }
        return BACKUP_FAILURE_RESULTS.contains(result.trim().toUpperCase(Locale.ROOT));
    }

    private static boolean matchesBackupFilter(SecurityBackupPlan plan, String filter) {
        if (plan == null || !StringUtils.hasText(filter)) {
            return false;
        }
        String needle = filter.trim().toLowerCase(Locale.ROOT);
        if (plan.getId() != null && plan.getId().toString().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        if (StringUtils.hasText(plan.getTargetKey()) && plan.getTargetKey().trim().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        return StringUtils.hasText(plan.getTitle()) && plan.getTitle().trim().toLowerCase(Locale.ROOT).contains(needle);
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

    public record RuleUpdate(
        String name,
        String metricType,
        String targetFilter,
        String operator,
        Double thresholdValue,
        Integer windowMinutes,
        String severity,
        Boolean enabled,
        String ownerLogin
    ) {}
}
