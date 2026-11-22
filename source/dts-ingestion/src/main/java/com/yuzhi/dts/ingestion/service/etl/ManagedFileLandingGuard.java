package com.yuzhi.dts.ingestion.service.etl;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Save-time checks for a managed file landing plan: target field names are plain identifiers,
 * batch scope and loadMode/landingMode are self-consistent, and system/internal tables are forbidden.
 * Multiple tasks may share the same source-managed landing table; pre-save advisory inspection is
 * provided separately by {@link IngestionTargetInspectService}.
 */
@Component
public class ManagedFileLandingGuard {

    @SuppressWarnings("unused")
    private final IngestionTaskRepository taskRepository;
    @SuppressWarnings("unused")
    private final TargetTableProvisioner provisioner;

    public ManagedFileLandingGuard(IngestionTaskRepository taskRepository, TargetTableProvisioner provisioner) {
        this.taskRepository = taskRepository;
        this.provisioner = provisioner;
    }

    /**
     * @param candidate the plan about to be saved
     * @param selfId    the task being updated, or null when the plan creates a task
     */
    public void validate(IngestionTask candidate, Long selfId) {
        JsonNode sourceConfig = candidate == null ? null : candidate.getSourceConfig();
        if (sourceConfig == null || !sourceConfig.path("_fileLanding").isObject()) {
            return;
        }
        String nameProblem = FileSourceColumnNames.describeInvalidTargetNames(
            FileSourceColumnNames.targetNames(sourceConfig.get("_fileColumns"))
        );
        if (nameProblem != null) {
            throw new IllegalStateException(nameProblem);
        }
        FileBatchScope.of(candidate); // Validate explicit coverage before accepting a saved plan.
        JsonNode landing = sourceConfig.path("_fileLanding");
        if (FileLoadMode.from(landing.path("loadMode").isValueNode() ? landing.path("loadMode").asText() : null) == FileLoadMode.APPEND
            && "recreate_existing".equals(landing.path("landingMode").asText())) {
            throw new IllegalStateException(TargetTableProvisioner.APPEND_RECREATE_CONFLICT);
        }
        String rawTarget = landing.path("targetTable").asText(null);
        if (StringUtils.hasText(rawTarget) && !rawTarget.contains("${")) {
            String defaultSchema = IngestionTargetResolver.resolveEffectiveSchema(candidate.getDestinationConfig());
            IngestionTargetResolver.ResolvedTarget resolved = new IngestionTargetResolver()
                .parseQualifiedTarget(rawTarget, IngestionTargetResolver.DEFAULT_DATASOURCE, null, defaultSchema);
            if (resolved != null) {
                IngestionTargetResolver.requireNotSystemOrInternal(resolved.effectiveSchema(), resolved.tableName());
            }
        }
    }
}
