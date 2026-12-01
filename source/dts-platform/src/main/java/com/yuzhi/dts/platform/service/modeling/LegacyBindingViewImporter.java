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
                LOG.warn("event=binding_view_manifest_unavailable binding={} bundle={}", task.bindingId(), task.bundleChecksum(), failure);
                continue;
            }
            // Persist the exact deletion/authorization scope even if importing the members subsequently fails.
            deployments.recordPendingViewModels(task, views);
            try {
                deployments.importBindingViews(task, views);
            } catch (PlanExecutionException failure) {
                if (!"MODEL_PLAN_DEPLOY_CONFLICT".equals(failure.code())) throw failure;
                LOG.warn("event=binding_view_members_conflict binding={} bundle={}", task.bindingId(), task.bundleChecksum(), failure);
            }
        }
    }
}
