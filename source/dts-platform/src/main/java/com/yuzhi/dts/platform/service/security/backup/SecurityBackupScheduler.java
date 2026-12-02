package com.yuzhi.dts.platform.service.security.backup;

import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import com.yuzhi.dts.platform.repository.security.SecurityBackupPlanRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Lightweight scheduled backup plan dispatcher (v2.2.5 S6/T03).
 */
@Component
public class SecurityBackupScheduler {

    private static final Logger log = LoggerFactory.getLogger(SecurityBackupScheduler.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final SecurityBackupPlanRepository planRepo;
    private final SecurityBackupService backupService;

    public SecurityBackupScheduler(SecurityBackupPlanRepository planRepo, SecurityBackupService backupService) {
        this.planRepo = planRepo;
        this.backupService = backupService;
    }

    @Scheduled(fixedDelayString = "${dts.security.backup.poll-ms:60000}")
    public void pollDuePlans() {
        List<SecurityBackupPlan> plans;
        try {
            plans = planRepo.findAll();
        } catch (Exception ex) {
            log.debug("Backup scheduler skipped: {}", ex.getMessage());
            return;
        }
        ZonedDateTime now = ZonedDateTime.now(ZONE);
        for (SecurityBackupPlan plan : plans) {
            if (plan == null || !Boolean.TRUE.equals(plan.getEnabled())) continue;
            String cronStr = StringUtils.hasText(plan.getCronExpression()) ? plan.getCronExpression().trim() : null;
            if (cronStr == null) continue;
            try {
                CronExpression expr = parseCron(cronStr);
                Instant baseline = plan.getLastTriggeredAt() != null
                    ? plan.getLastTriggeredAt()
                    : (plan.getLastRunAt() != null ? plan.getLastRunAt() : plan.getCreatedDate());
                if (baseline == null) {
                    baseline = Instant.now().minusSeconds(120);
                }
                ZonedDateTime next = expr.next(baseline.atZone(ZONE));
                if (next != null && !next.isAfter(now)) {
                    var run = backupService.triggerPlan(plan.getId(), "scheduler");
                    if (run != null && !"SUCCESS".equalsIgnoreCase(run.getResult())) {
                        log.warn("Scheduled backup plan {} ({}) failed: {}", plan.getId(), plan.getTargetKey(), run.getSummary());
                    }
                }
            } catch (Exception ex) {
                log.warn("Backup plan {} scheduled trigger error: {}", plan.getId(), ex.getMessage());
            }
        }
    }

    private CronExpression parseCron(String raw) {
        String[] parts = raw.trim().split("\\s+");
        if (parts.length == 5) {
            return CronExpression.parse("0 " + raw.trim());
        }
        return CronExpression.parse(raw.trim());
    }
}
