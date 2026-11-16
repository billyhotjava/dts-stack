package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.catalog.CatalogAssetKey;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Read-only model-owned facts. Consumers own their decisions; this contract has no aggregate readiness state. */
public final class ModelModuleFactsContract {
    private ModelModuleFactsContract() {}

    public enum ReferenceStatus { KNOWN, UNKNOWN, UNAVAILABLE }
    public enum Coverage { EXACT, OVERLAP, DISJOINT, UNKNOWN }
    public record ModelRef(UUID modelSpecId, int revision, String checksum) {}
    public record ImplementationRef(UUID id, int revision, String checksum, String ownership) {}
    public record Scope(ModelRef model, String environment, String executionTargetKey,
                        ModelRunPlanContract.DateRange requestedRange) {}
    public record ScopeOption(String environment, String executionTargetKey) {}
    public record Fact<T>(ReferenceStatus referenceStatus, T value, String reasonCode, Instant observedAt) {}
    public record Definition(UUID publicationId, boolean withdrawn, Instant publishedAt, Instant withdrawnAt) {}
    public record Implementation(ImplementationRef reference, String materialization, Instant savedAt) {}

    /** Source id and database are required together: a table name alone never identifies a physical target. */
    public record PhysicalTarget(String physicalTargetKey, CatalogAssetType assetType, String assetKey,
        UUID dataSourceId, String databaseName, String schemaName, String identifier, Long objectId) {
        public static PhysicalTarget observed(String tenant, String environment, String adapter, UUID source,
            String database, String schema, String identifier, Long objectId) {
            if (source == null || database == null || schema == null || identifier == null) return null;
            return new PhysicalTarget(CatalogAssetKey.scopedDataset(tenant, environment, adapter,
                source + ":" + database, schema, identifier), CatalogAssetType.DATASET,
                CatalogAssetKey.dataset(source, database, schema, identifier, null), source, database, schema,
                identifier, objectId);
        }
    }

    public record Structure(UUID observationId, UUID deploymentId, UUID pipelineRunGroupId,
        ModelRef model, ImplementationRef implementation, PhysicalTarget physicalTarget,
        String relationType, boolean relationExists, boolean verified, boolean matchesRequestedDefinition,
        String columnsChecksum, String errorCode, Instant observedAt, UUID ownershipConfirmationId) {}
    public record Job(UUID bindingId, int bindingVersion, int jobRevision, ModelRef model,
        ImplementationRef implementation, String deploymentStatus, String desiredChecksum,
        String deployedChecksum, Boolean paused, ReferenceStatus referenceStatus, String reasonCode, Instant observedAt) {}
    public record JobPage(List<Job> content, UUID nextBeforeBindingId) {
        public JobPage { content = List.copyOf(content); }
    }
    public record Run(UUID pipelineRunId, UUID pipelineRunGroupId, UUID bindingId, int bindingVersion,
        ModelRef model, ImplementationRef implementation, UUID invocationId, UUID runPlanId, String runPlanChecksum,
        String status, String mode, ModelRunPlanContract.DateRange outputRange, Coverage requestedRangeRelation,
        String coverageCompleteness,
        boolean completeRangeReplacementConfirmed,
        String errorCode, Instant createdAt, Instant observedAt) {}
    public record RunPage(List<Run> content, UUID nextBeforeRunId) {
        public RunPage { content = List.copyOf(content); }
    }
    public record View(int schemaVersion, String owner, Scope scope, Fact<Definition> definition,
        Fact<Implementation> implementation, Fact<Structure> structure, Fact<JobPage> jobs,
        Fact<Run> lastCommittedRun, Fact<RunPage> runs, Instant observedAt) {}

    public static Coverage coverage(String mode, ModelRunPlanContract.DateRange written,
        ModelRunPlanContract.DateRange requested) {
        if ("TRIAL".equals(mode) || mode == null) return Coverage.UNKNOWN;
        if (written == null) return Coverage.UNKNOWN;
        if (requested == null || !written.field().equals(requested.field())) return Coverage.UNKNOWN;
        if (written.fromInclusive().equals(requested.fromInclusive()) && written.toExclusive().equals(requested.toExclusive())) {
            return Coverage.EXACT;
        }
        return written.fromInclusive().isBefore(requested.toExclusive())
            && requested.fromInclusive().isBefore(written.toExclusive()) ? Coverage.OVERLAP : Coverage.DISJOINT;
    }
}
