package com.yuzhi.dts.analytics.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Resume the existing audited migration for pre-snapshot screens after both services are ready.
 * This never grants roles, changes screen content, or invents a classification/source.
 */
@Component
@ConditionalOnProperty(prefix = "dts.analytics.classification-upgrade", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AnalyticsClassificationUpgradeWorker {

    private static final Logger LOG = LoggerFactory.getLogger(AnalyticsClassificationUpgradeWorker.class);
    private static final String KEY = "upgrade-v2.2.3-legacy-consumers";
    private static final String ACTOR = "upgrade:v2.2.3";
    private static final int BATCH_SIZE = 25;

    private final JdbcTemplate jdbcTemplate;
    private final AnalyticsClassificationMigrationService migrationService;
    private boolean finished;

    public AnalyticsClassificationUpgradeWorker(
        JdbcTemplate jdbcTemplate,
        AnalyticsClassificationMigrationService migrationService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.migrationService = migrationService;
    }

    @Scheduled(initialDelayString = "${dts.analytics.classification-upgrade.initial-delay-ms:60000}", fixedDelayString = "${dts.analytics.classification-upgrade.delay-ms:60000}")
    public synchronized void runBatch() {
        if (finished) return;
        try {
            Boolean legacyScreens = jdbcTemplate.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1 FROM analytics_screen
                     WHERE NOT archived
                       AND classification_snapshot_id IS NULL
                       AND classification_derived_at IS NULL
                       AND classification_evidence_json IS NULL
                       AND COALESCE(NULLIF(TRIM(manual_classification_floor), ''),
                                    NULLIF(TRIM(classification), '')) IS NOT NULL
                ) OR EXISTS (
                    SELECT 1 FROM analytics_classification_migration_run WHERE idempotency_key = ?
                )
                """,
                Boolean.class, KEY
            );
            if (!Boolean.TRUE.equals(legacyScreens)) {
                finished = true;
                return;
            }
            var run = migrationService.dryRun(KEY, BATCH_SIZE, ACTOR);
            if ("APPLY_COMPLETE".equals(run.status())) {
                finished = true;
                return;
            }
            if (!java.util.List.of("DRY_RUN_COMPLETE", "APPLY_RUNNING", "FAILED").contains(run.status())) {
                return; // Operator PAUSED and in-progress planning are respected.
            }
            var result = migrationService.applyBatch(run.id(), BATCH_SIZE, ACTOR);
            finished = "APPLY_COMPLETE".equals(result.status());
            LOG.info("event=legacy_consumer_upgrade run={} status={} applied={} failed={} lastError={}",
                result.id(), result.status(), result.appliedItems(), result.failedItems(), result.lastError());
        } catch (RuntimeException failure) {
            // A platform that starts later must not prevent analytics startup or other scheduled work.
            LOG.warn("event=legacy_consumer_upgrade_retry failureType={}", failure.getClass().getSimpleName());
        }
    }

    /** Screens kept at their 06patch level are raised once the tables they read are classified. */
    @Scheduled(initialDelayString = "${dts.analytics.classification-upgrade.recompute-initial-delay-ms:600000}", fixedDelayString = "${dts.analytics.classification-upgrade.recompute-delay-ms:1800000}")
    public synchronized void recomputeLegacyFloorScreens() {
        try {
            int raised = migrationService.recomputeLegacyFloorScreens(BATCH_SIZE);
            if (raised > 0) {
                LOG.info("event=legacy_floor_screen_recomputed screens={}", raised);
            }
        } catch (RuntimeException failure) {
            LOG.warn("event=legacy_floor_screen_recompute_retry failureType={}", failure.getClass().getSimpleName());
        }
    }
}
