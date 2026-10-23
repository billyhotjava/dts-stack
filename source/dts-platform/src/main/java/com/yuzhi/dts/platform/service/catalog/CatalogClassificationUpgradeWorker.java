package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.service.catalog.CatalogClassificationMigrationService.DryRunCommand;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the audited legacy classification migration once after the upgrade, so 06patch levels kept in the
 * legacy columns become classification snapshots without an operator calling the migration API.
 * It applies only what the migration policy allows (create or raise, never lower); BLOCKED items are
 * left for an operator, and a run that ends in reconciliation differences is not retried.
 */
@Component
@ConditionalOnProperty(prefix = "dts.catalog.classification-upgrade", name = "enabled", havingValue = "true", matchIfMissing = true)
public class CatalogClassificationUpgradeWorker {

    private static final Logger LOG = LoggerFactory.getLogger(CatalogClassificationUpgradeWorker.class);
    static final String KEY = "upgrade-v2.2.3-legacy-catalog";
    static final String ACTOR = "upgrade:v2.2.3";
    static final int BATCH_SIZE = 500;
    private static final List<String> APPLICABLE = List.of("DRY_RUN_COMPLETE", "APPLY_RUNNING");
    private static final List<String> FINAL = List.of("APPLY_COMPLETE", "RECONCILIATION_FAILED");

    private final CatalogClassificationMigrationService migrationService;
    private boolean finished;

    public CatalogClassificationUpgradeWorker(CatalogClassificationMigrationService migrationService) {
        this.migrationService = migrationService;
    }

    @Scheduled(
        initialDelayString = "${dts.catalog.classification-upgrade.initial-delay-ms:60000}",
        fixedDelayString = "${dts.catalog.classification-upgrade.delay-ms:60000}"
    )
    public synchronized void runBatch() {
        if (finished) {
            return;
        }
        try {
            var run = migrationService.dryRun(new DryRunCommand(KEY, BATCH_SIZE), ACTOR);
            if (!FINAL.contains(run.status()) && APPLICABLE.contains(run.status())) {
                run = migrationService.applyBatch(run.id(), BATCH_SIZE, ACTOR);
            }
            // PAUSED (by an operator) and DRY_RUN_RUNNING are left alone and looked at again next tick.
            finished = FINAL.contains(run.status());
            LOG.info(
                "event=legacy_catalog_classification_upgrade run={} status={} total={} eligible={} blocked={} applied={} mismatches={}",
                run.id(),
                run.status(),
                run.totalItems(),
                run.eligibleItems(),
                run.blockedItems(),
                run.appliedItems(),
                run.mismatchItems()
            );
        } catch (RuntimeException failure) {
            LOG.warn("event=legacy_catalog_classification_upgrade_retry failureType={}", failure.getClass().getSimpleName());
        }
    }
}
