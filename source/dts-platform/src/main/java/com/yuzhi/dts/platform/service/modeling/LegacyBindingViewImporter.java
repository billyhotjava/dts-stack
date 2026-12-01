package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.LiquibaseConfiguration;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Imports the explicit members of pre-migration tasks before startup follow/refresh events can replace their bundle. */
@Component
public class LegacyBindingViewImporter implements ApplicationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(LegacyBindingViewImporter.class);
    private final PlanExecutionDeploymentRepository deployments;
    private final DbtScopedProjectService projects;
    private final LiquibaseConfiguration migrations;

    public LegacyBindingViewImporter(PlanExecutionDeploymentRepository deployments, DbtScopedProjectService projects,
        LiquibaseConfiguration migrations) {
        this.deployments = deployments;
        this.projects = projects;
        this.migrations = migrations;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!projects.hasWorkspace()) return;
        migrations.awaitMigration();
        for (var task : deployments.pendingViewImports()) {
            List<PlanningViewMember> views;
            try {
                views = PlanningViewMember.read(projects.verifyCandidateProject(task.bundleChecksum()));
            } catch (DbtScopedProjectService.ScopedProjectException | IllegalStateException failure) {
                // Keep this task pending. Explicit resync can replace its damaged bundle while other imports continue.
                LOG.warn("event=binding_view_import_pending binding={} bundle={}", task.bindingId(), task.bundleChecksum(), failure);
                continue;
            }
            deployments.importBindingViews(task, views);
        }
    }
}
