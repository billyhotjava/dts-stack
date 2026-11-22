package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * After an upgrade delivers new platform dbt macros, deployed tasks still hold bundles frozen with the old ones.
 * On startup each such bundle is regenerated with the current macros so scheduled runs keep working without a
 * manual redeploy. Bundles that already match are left alone, so an ordinary restart changes nothing.
 */
@Component
public class DeploymentPlatformMacroRefresher {

    private static final Logger LOG = LoggerFactory.getLogger(DeploymentPlatformMacroRefresher.class);
    static final String ACTOR = "system:platform-upgrade";

    private final DbtScopedProjectService scopedProjects;
    private final ModelScheduleAutoFollowService bindings;

    public DeploymentPlatformMacroRefresher(DbtScopedProjectService scopedProjects, ModelScheduleAutoFollowService bindings) {
        this.scopedProjects = scopedProjects;
        this.bindings = bindings;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void refreshAfterStartup() {
        if (!scopedProjects.hasWorkspace()) return;
        List<String> problems = scopedProjects.workspacePlatformMacroProblems();
        if (!problems.isEmpty()) {
            LOG.warn("event=deployment_platform_macros_refresh_skipped reason=\"workspace platform macros not ready: {}\"",
                String.join("; ", problems));
            return;
        }
        int refreshed = 0;
        int failed = 0;
        for (UUID binding : bindings.bindingsWithDeploymentBundles()) {
            // One task's unreadable bundle must not keep the others on stale macros; its runs report the cause.
            try {
                if (bindings.refreshPlatformMacros(binding, ACTOR, Instant.now())) refreshed++;
            } catch (RuntimeException failure) {
                failed++;
                LOG.error("event=deployment_platform_macros_refresh_failed binding={}", binding, failure);
            }
        }
        if (refreshed > 0 || failed > 0) {
            LOG.info("event=deployment_platform_macros_refresh_done refreshed={} failed={}", refreshed, failed);
        }
    }
}
