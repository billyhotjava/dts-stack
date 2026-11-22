package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository.ObservationWrite;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.EvidenceEntry;
import com.yuzhi.dts.platform.repository.modeling.PlanOperationalRunRepository.EvidenceScope;
import com.yuzhi.dts.platform.service.etl.DbtRuntimeProfileLeaseService;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationRunArtifactService.FinalizeCommand;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationRunArtifactService.RunArtifactView;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationRunArtifactService.SyncProbeCommand;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.ExpectedRelationType;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.PhysicalColumn;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.PhysicalRelationObservation;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.RelationLocator;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.TargetContext;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionException.Kind;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Validates dbt artifacts and appends fresh relation evidence for OPERATIONAL_RUN. */
@Service
public class PlanOperationalRunArtifactService {

    private static final Logger LOG = LoggerFactory.getLogger(PlanOperationalRunArtifactService.class);

    private static final long MAX_ARTIFACT_BYTES =
        25L * 1024L * 1024L;

    private final PlanOperationalRunRepository runs;
    private final DbtScopedProjectService scopedProjects;
    private final PhysicalRelationInspectorRegistry inspectors;
    private final PhysicalRelationObservationRepository observations;
    private final DbtRuntimeProfileLeaseService leases;
    private final ModelMaterializationProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    @Autowired
    private PlanOperationalRunEvidenceService evidenceCommit;
    @Autowired
    private ModelCommittedOutputRecovery committedOutputs;
    @Autowired
    private ModelRunInputReceiptService inputReceipts;
    @Autowired
    private ModelRunDatabaseStopService databaseStop;

    @Autowired
    public PlanOperationalRunArtifactService(
        PlanOperationalRunRepository runs,
        DbtScopedProjectService scopedProjects,
        PhysicalRelationInspectorRegistry inspectors,
        PhysicalRelationObservationRepository observations,
        DbtRuntimeProfileLeaseService leases,
        ModelMaterializationProperties properties,
        ObjectMapper objectMapper
    ) {
        this(
            runs,
            scopedProjects,
            inspectors,
            observations,
            leases,
            properties,
            objectMapper,
            Clock.systemUTC()
        );
    }

    PlanOperationalRunArtifactService(
        PlanOperationalRunRepository runs,
        DbtScopedProjectService scopedProjects,
        PhysicalRelationInspectorRegistry inspectors,
        PhysicalRelationObservationRepository observations,
        DbtRuntimeProfileLeaseService leases,
        ModelMaterializationProperties properties,
        ObjectMapper objectMapper,
        Clock clock
    ) {
        this.runs = Objects.requireNonNull(runs, "runs is required");
        this.scopedProjects = Objects.requireNonNull(
            scopedProjects,
            "scopedProjects is required"
        );
        this.inspectors = Objects.requireNonNull(
            inspectors,
            "inspectors is required"
        );
        this.observations = Objects.requireNonNull(
            observations,
            "observations is required"
        );
        this.leases = Objects.requireNonNull(leases, "leases is required");
        this.properties = Objects.requireNonNull(
            properties,
            "properties is required"
        );
        this.objectMapper = Objects.requireNonNull(
            objectMapper,
            "objectMapper is required"
        );
        this.clock = Objects.requireNonNull(clock, "clock is required");
    }

    public RunArtifactView syncAndProbe(
        UUID groupId,
        SyncProbeCommand command
    ) {
        if (
            groupId == null ||
            command == null ||
            !"OPERATIONAL_RUN".equals(command.runPurpose())
        ) {
            throw failure(
                "MODEL_DBT_RUN_REQUEST_INVALID",
                "Operational sync identity is invalid",
                Kind.INVALID
            );
        }
        EvidenceScope scope = runs.loadEvidenceScope(groupId);
        if (
            !Objects.equals(
                scope.projectBundleChecksum(),
                command.projectBundleChecksum()
            )
        ) {
            throw failure(
                "MODEL_DBT_RUN_IDENTITY_MISMATCH",
                "Runtime artifacts do not match the durable plan run",
                Kind.CONFLICT
            );
        }
        var completed=runs.completion(groupId);
        if (completed.isPresent()) {
            var result=completed.orElseThrow();
            return new RunArtifactView(groupId,result.status(),null,result.modelCount());
        }
        try {
            scopedProjects.verifyCandidateProject(scope.projectBundleChecksum());
            inputReceipts.verify(groupId);
            Path project = scopedProjects.resolveRunArtifactDirectory(groupId);
            JsonNode manifest = readArtifact(project, "manifest.json");
            JsonNode results = readArtifact(project, "run_results.json");
            UUID invocationId = invocation(manifest, results);
            ManifestValidation manifestValidation =
                validateManifest(scope, manifest);
            List<EvidenceEntry> succeeded = validateResults(
                scope,
                results,
                manifestValidation.runtimeUniqueIds()
            );
            Instant now = clock.instant();
            EvidenceScope successfulScope = new EvidenceScope(scope.pipelineRunGroupId(),scope.tenantId(),scope.bindingId(),
                scope.bindingVersion(),scope.executionTargetKey(),scope.projectBundleChecksum(),scope.profileLeaseId(),
                scope.credentialVersionRef(),succeeded);
            List<ObservationWrite> evidence = observe(
                successfulScope,
                invocationId,
                manifestValidation.locators(),
                now
            );
            if (!evidence.isEmpty() && !evidenceCommit.save(groupId,invocationId,evidence,now)) {
                var durable=runs.completion(groupId).orElseThrow(() -> failure(
                    "MODEL_DBT_RUN_IDENTITY_MISMATCH","运行状态已变化",Kind.CONFLICT));
                return new RunArtifactView(groupId,durable.status(),null,durable.modelCount());
            }
            ObservationWrite failed = evidence
                .stream()
                .filter(item -> !item.verified())
                .findFirst()
                .orElse(null);
            if (failed != null) {
                throw failure(
                    failed.errorCode(),
                    "Physical relation verification failed",
                    Kind.CONFLICT
                );
            }
            if (succeeded.size() != scope.entries().size()) {
                throw failure(
                    "MODEL_DBT_RUN_RESULT_FAILED",
                    "部分模型运行失败，已提交并核验的模型结果保留",
                    Kind.CONFLICT
                );
            }
            return new RunArtifactView(
                groupId,
                "BUILT",
                invocationId,
                scope.entries().size()
            );
        } catch (RuntimeException failed) {
            runs.markUnknown(
                groupId,
                stableCode(failed),
                clock.instant()
            );
            throw failed;
        }
    }

    public RunArtifactView finalizeRun(
        UUID groupId,
        FinalizeCommand command
    ) {
        if (groupId == null || command == null) {
            throw failure(
                "MODEL_DBT_RUN_REQUEST_INVALID",
                "Operational finalize identity is invalid",
                Kind.INVALID
            );
        }
        if (!"SUCCEEDED".equals(command.outcome()) && !"FAILED".equals(command.outcome())) {
            throw failure("MODEL_DBT_RUN_REQUEST_INVALID","Finalize outcome is invalid",Kind.INVALID);
        }
        EvidenceScope scope = runs.loadEvidenceScope(groupId);
        var processFailure = command.dbtFailure();
        if (processFailure != null && !processFailure.matches(groupId, scope.projectBundleChecksum())) {
            LOG.warn("event=dbt_failure_receipt_ignored run_group={} reason=IDENTITY_MISMATCH", groupId);
            processFailure = null;
        }
        Instant now = clock.instant();
        if (runs.completion(groupId).isEmpty() && processFailure != null
            && "DBT_MANAGED_STOP_UNCONFIRMED".equals(processFailure.errorCode())) {
            runs.markUnknown(groupId, processFailure.errorCode(), now);
            if (runs.completion(groupId).isEmpty()) return new RunArtifactView(groupId, "UNKNOWN", null, 0);
        }
        if (runs.completion(groupId).isEmpty()) {
            try {
                databaseStop.confirm(scope,command.stoppedLeaseId());
            } catch (PlanExecutionException unconfirmed) {
                runs.markUnknown(groupId,unconfirmed.code(),now);
                if (runs.completion(groupId).isEmpty()) return new RunArtifactView(groupId,"UNKNOWN",null,0);
            }
        }
        if ("FAILED".equals(command.outcome()) && runs.completion(groupId).isEmpty()) {
            try {
                for (var committed:committedOutputs.find(scope)) {
                    var partial=new EvidenceScope(scope.pipelineRunGroupId(),scope.tenantId(),scope.bindingId(),scope.bindingVersion(),
                        scope.executionTargetKey(),scope.projectBundleChecksum(),scope.profileLeaseId(),scope.credentialVersionRef(),List.of(committed.entry()));
                    var verified=observe(partial,committed.invocationId(),Map.of(committed.entry().modelSpecId(),committed.locator()),now);
                    if (verified.stream().anyMatch(item -> !item.verified())) {
                        throw failure("MODEL_RUN_COMMIT_STATE_UNKNOWN","已提交数据的物理结果暂时无法核验",Kind.CONFLICT);
                    }
                    evidenceCommit.save(groupId,committed.invocationId(),verified,now);
                }
            } catch (PlanExecutionException unknown) {
                // Confirmed process termination does not prove whether each model committed.
                runs.markUnknown(groupId,"MODEL_RUN_COMMIT_STATE_UNKNOWN",now);
                if (runs.completion(groupId).isEmpty()) return new RunArtifactView(groupId,"UNKNOWN",null,0);
            }
        }
        if ("SUCCEEDED".equals(command.outcome())) {
            runs.finalizeSucceeded(groupId, now);
        } else if ("FAILED".equals(command.outcome())) {
            if (processFailure != null && "MODEL_RUN_CANCELLED".equals(processFailure.errorCode())
                && runs.control(groupId).cancelRequested()) runs.finalizeCancelled(groupId,now);
            else runs.finalizeFailed(groupId,processFailure != null && processFailure.errorCode() != null
                ? processFailure.errorCode() : "MODEL_DBT_AIRFLOW_UPSTREAM_FAILED",now);
        }
        var completion=runs.completion(groupId).orElseThrow(() -> failure(
            "MODEL_DBT_FINALIZE_PRECONDITION_FAILED","运行结束状态尚未保存",Kind.CONFLICT));
        scopedProjects.releaseCandidateProject(
            scope.projectBundleChecksum()
        );
        leases.release(scope.profileLeaseId());
        return new RunArtifactView(
            groupId,
            completion.status(),
            null,
            completion.modelCount()
        );
    }

    private JsonNode readArtifact(Path project, String fileName) {
        Path root = project.normalize();
        Path target = root.resolve("target").normalize();
        Path artifact = target.resolve(fileName).normalize();
        if (
            !target.startsWith(root) ||
            !artifact.startsWith(target) ||
            Files.isSymbolicLink(target) ||
            Files.isSymbolicLink(artifact) ||
            !Files.isRegularFile(
                artifact,
                LinkOption.NOFOLLOW_LINKS
            )
        ) {
            throw failure(
                "MODEL_DBT_ARTIFACT_INVALID",
                "dbt runtime artifact is unavailable",
                Kind.CONFLICT
            );
        }
        try {
            long size = Files.size(artifact);
            if (size < 2 || size > MAX_ARTIFACT_BYTES) {
                throw new IOException("artifact size is invalid");
            }
            JsonNode parsed = objectMapper.readTree(
                Files.readAllBytes(artifact)
            );
            if (parsed == null || !parsed.isObject()) {
                throw new IOException("artifact is not an object");
            }
            return parsed;
        } catch (IOException invalid) {
            throw failure(
                "MODEL_DBT_ARTIFACT_INVALID",
                "dbt runtime artifact cannot be read",
                Kind.CONFLICT
            );
        }
    }

    private static UUID invocation(
        JsonNode manifest,
        JsonNode results
    ) {
        String manifestId = manifest
            .path("metadata")
            .path("invocation_id")
            .asText("");
        String resultsId = results
            .path("metadata")
            .path("invocation_id")
            .asText("");
        try {
            if (!manifestId.equals(resultsId)) {
                throw new IllegalArgumentException();
            }
            return UUID.fromString(manifestId);
        } catch (IllegalArgumentException invalid) {
            throw failure(
                "MODEL_DBT_INVOCATION_MISMATCH",
                "dbt runtime artifacts disagree on invocation identity",
                Kind.CONFLICT
            );
        }
    }

    private static ManifestValidation validateManifest(
        EvidenceScope scope,
        JsonNode manifest
    ) {
        JsonNode nodes = manifest.path("nodes");
        if (!nodes.isObject()) {
            throw failure(
                "MODEL_DBT_ARTIFACT_INVALID",
                "dbt manifest nodes are unavailable",
                Kind.CONFLICT
            );
        }
        Map<UUID, RelationLocator> locators =
            new LinkedHashMap<>();
        Map<UUID, String> runtimeUniqueIds =
            new LinkedHashMap<>();
        for (EvidenceEntry entry : scope.entries()) {
            RuntimeManifestNode runtimeNode = requireRuntimeManifestNode(
                nodes,
                entry
            );
            JsonNode node = runtimeNode.node();
            JsonNode meta = node.path("config").path("meta");
            if (
                node.isMissingNode() ||
                !entry
                    .modelSpecId()
                    .toString()
                    .equals(meta.path("modelSpecId").asText()) ||
                entry.modelRevision() !=
                meta.path("modelRevision").asInt(-1) ||
                !entry
                    .modelChecksum()
                    .equals(meta.path("modelChecksum").asText()) ||
                entry.implementationRevision() !=
                meta
                    .path("implementationRevision")
                    .asInt(-1) ||
                !entry
                    .implementationChecksum()
                    .equals(
                        meta
                            .path("implementationChecksum")
                            .asText()
                    )
            ) {
                throw failure(
                    "MODEL_DBT_MANIFEST_IDENTITY_MISMATCH",
                    "dbt manifest does not match the published implementation",
                    Kind.CONFLICT
                );
            }
            String alias = node.path("alias").asText("");
            JsonNode columns = node.path("columns");
            List<String> manifestColumns = expectedColumns(columns);
            List<String> pinnedColumns = entry.expectedColumns().isEmpty()
                ? manifestColumns
                : entry.expectedColumns();
            if (
                pinnedColumns.isEmpty() ||
                (
                    !manifestColumns.isEmpty() &&
                    !Set.copyOf(manifestColumns).equals(
                        Set.copyOf(pinnedColumns)
                    )
                )
            ) {
                throw failure(
                    "MODEL_DBT_MANIFEST_COLUMNS_MISMATCH",
                    "dbt manifest columns do not match the pinned model revision",
                    Kind.CONFLICT
                );
            }
            if (
                !entry.targetIdentifier().equals(alias) ||
                !"model".equals(
                    node.path("resource_type").asText()
                )
            ) {
                throw failure(
                    "MODEL_DBT_MANIFEST_LOCATOR_MISMATCH",
                    "dbt manifest relation locator does not match the published model",
                    Kind.CONFLICT
                );
            }
            try {
                locators.put(
                    entry.modelSpecId(),
                    new RelationLocator(
                        node.path("database").asText(""),
                        node.path("schema").asText(""),
                        alias,
                        expectedType(
                            node
                                .path("config")
                                .path("materialized")
                                .asText("")
                        ),
                        pinnedColumns,
                        expectedColumnTypes(
                            columns,
                            entry.implementationMode()
                        )
                    )
                );
            } catch (IllegalArgumentException invalid) {
                throw failure(
                    "MODEL_DBT_MANIFEST_LOCATOR_INVALID",
                    "dbt manifest relation locator is invalid",
                    Kind.CONFLICT
                );
            }
            runtimeUniqueIds.put(
                entry.pipelineRunId(),
                runtimeNode.uniqueId()
            );
        }
        return new ManifestValidation(
            Map.copyOf(locators),
            Map.copyOf(runtimeUniqueIds)
        );
    }

    private static RuntimeManifestNode requireRuntimeManifestNode(
        JsonNode nodes,
        EvidenceEntry entry
    ) {
        List<RuntimeManifestNode> matches = new ArrayList<>();
        nodes.fields().forEachRemaining(candidate -> {
            JsonNode node = candidate.getValue();
            if (
                "model".equals(node.path("resource_type").asText()) &&
                !isOdsBridgeManifestNode(node) &&
                entry
                    .modelSpecId()
                    .toString()
                    .equals(
                        node
                            .path("config")
                            .path("meta")
                            .path("modelSpecId")
                            .asText()
                    ) &&
                candidate
                    .getKey()
                    .equals(node.path("unique_id").asText())
            ) {
                matches.add(
                    new RuntimeManifestNode(
                        candidate.getKey(),
                        node
                    )
                );
            }
        });
        if (matches.size() != 1) {
            throw failure(
                "MODEL_DBT_MANIFEST_IDENTITY_MISMATCH",
                "dbt manifest does not contain exactly one immutable model identity",
                Kind.CONFLICT
            );
        }
        return matches.getFirst();
    }

    private static boolean isOdsBridgeManifestNode(JsonNode node) {
        if (node == null || !"ephemeral".equalsIgnoreCase(node.path("config").path("materialized").asText())) {
            return false;
        }
        JsonNode tags = node.path("config").path("tags");
        if (tags.isArray()) {
            for (JsonNode tag : tags) {
                if ("dts-ods-bridge".equals(tag.asText())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<EvidenceEntry> validateResults(
        EvidenceScope scope,
        JsonNode results,
        Map<UUID, String> runtimeUniqueIds
    ) {
        Map<String, String> statuses = new LinkedHashMap<>();
        for (JsonNode result : results.path("results")) {
            if (statuses.put(
                result.path("unique_id").asText(""),
                result.path("status").asText("").toLowerCase()
            ) != null) throw failure("MODEL_DBT_RUN_IDENTITY_MISMATCH","运行结果包含重复模型",Kind.CONFLICT);
        }
        List<EvidenceEntry> succeeded = new ArrayList<>();
        for (EvidenceEntry entry : scope.entries()) {
            String state=statuses.get(runtimeUniqueIds.get(entry.pipelineRunId()));
            if (!Set.of("success","error","fail","skipped").contains(state == null ? "" : state)) {
                throw failure(
                    "MODEL_DBT_RUN_IDENTITY_MISMATCH",
                    "运行结果缺少固定模型或包含无法识别的状态",
                    Kind.CONFLICT
                );
            }
            if ("success".equals(state)) succeeded.add(entry);
        }
        return List.copyOf(succeeded);
    }

    private List<ObservationWrite> observe(
        EvidenceScope scope,
        UUID invocationId,
        Map<UUID, RelationLocator> locators,
        Instant createdAt
    ) {
        PhysicalRelationInspector inspector = inspectors.require(
            properties.getAdapter()
        );
        List<ObservationWrite> result =
            new ArrayList<>(scope.entries().size());
        for (EvidenceEntry entry : scope.entries()) {
            RelationLocator locator = locators.get(entry.modelSpecId());
            PhysicalRelationObservation observed;
            try {
                observed = inspector.observe(
                    new TargetContext(
                        scope.executionTargetKey(),
                        inspector.adapter(),
                        locator.databaseName(),
                        locator.schemaName(),
                        scope.credentialVersionRef()
                    ),
                    locator
                );
            } catch (
                PhysicalRelationInspectionException inspectionFailure
            ) {
                observed = new PhysicalRelationObservation(
                    false,
                    null,
                    List.of(),
                    null,
                    clock.instant(),
                    inspectionFailure.code()
                );
            }
            String error = verificationError(
                inspector,
                locator,
                observed
            );
            boolean verified = error == null;
            String expectedColumnsChecksum = digest(
                expectedColumnContract(locator)
            );
            String metadataChecksum = observed.exists()
                ? digest(
                    List.of(
                        scope.tenantId(),
                        scope.bindingId().toString(),
                        Integer.toString(scope.bindingVersion()),
                        entry.modelSpecId().toString(),
                        entry.modelChecksum(),
                        entry.implementationChecksum(),
                        invocationId.toString(),
                        scope.projectBundleChecksum(),
                        locator.databaseName(),
                        locator.schemaName(),
                        locator.identifier(),
                        observed.columnsChecksum()
                    )
                )
                : null;
            result.add(
                new ObservationWrite(
                    scope.tenantId(),
                    null,
                    0,
                    scope.pipelineRunGroupId(),
                    entry.pipelineRunId(),
                    entry.modelSpecId(),
                    entry.modelRevision(),
                    entry.modelChecksum(),
                    entry.implementationRevision(),
                    entry.implementationChecksum(),
                    invocationId,
                    scope.projectBundleChecksum(),
                    inspector.adapter(),
                    scope.credentialVersionRef(),
                    locator.databaseName(),
                    locator.schemaName(),
                    locator.identifier(),
                    locator.expectedType(),
                    observed.actualType(),
                    observed.exists(),
                    verified,
                    observed.columns(),
                    expectedColumnsChecksum,
                    observed.columnsChecksum(),
                    metadataChecksum,
                    error,
                    observed.observedAt(),
                    createdAt,
                    "OPERATIONAL_RUN",
                    scope.bindingId(),
                    scope.bindingVersion()
                ).withPhysicalIdentity(observed.dataSourceId(), observed.objectId())
            );
        }
        return List.copyOf(result);
    }

    private static String verificationError(
        PhysicalRelationInspector inspector,
        RelationLocator locator,
        PhysicalRelationObservation observed
    ) {
        if (!observed.exists()) {
            return observed.errorCode() == null
                ? "MODEL_PHYSICAL_RELATION_MISSING"
                : observed.errorCode();
        }
        if (locator.expectedType() != observed.actualType()) {
            return "MODEL_PHYSICAL_RELATION_TYPE_MISMATCH";
        }
        List<PhysicalColumn> actual = observed
            .columns()
            .stream()
            .sorted(
                Comparator.comparingInt(
                    PhysicalColumn::ordinalPosition
                )
            )
            .toList();
        List<String> actualColumnNames = actual
            .stream()
            .map(PhysicalColumn::name)
            .toList();
        if (
            locator.expectedColumns().size() != actualColumnNames.size() ||
            !Set.copyOf(locator.expectedColumns()).equals(Set.copyOf(actualColumnNames))
        ) {
            return "MODEL_PHYSICAL_RELATION_COLUMNS_MISMATCH";
        }
        for (PhysicalColumn column : actual) {
            String expected = locator
                .expectedColumnTypes()
                .get(column.name());
            if (
                expected != null &&
                !inspector.dataTypeMatches(
                    expected,
                    column.dataType()
                ) &&
                !ModelFieldPhysicalTypeContract.sqlDefinedTypeMatches(
                    expected,
                    column.dataType()
                )
            ) {
                return "MODEL_PHYSICAL_RELATION_COLUMN_TYPE_MISMATCH";
            }
        }
        return null;
    }

    // Same relation types as the release build (ModelMaterializationRunArtifactService): a published
    // ODS model runs as dts_schema_only and a structure build leaves dts_structure_* relations.
    private static ExpectedRelationType expectedType(
        String materialized
    ) {
        return switch (
            materialized == null
                ? ""
                : materialized.trim().toLowerCase(Locale.ROOT)
        ) {
            case "view", "dts_structure_view" -> ExpectedRelationType.VIEW;
            case "materialized_view" ->
                ExpectedRelationType.MATERIALIZED_VIEW;
            case "table", "incremental", "dts_schema_only", "dts_structure_table", "dts_structure_reuse", "dts_structure_recreate", "dts_data_run" ->
                ExpectedRelationType.TABLE;
            default -> throw failure(
                "MODEL_DBT_MANIFEST_LOCATOR_INVALID",
                "dbt materialization is unsupported",
                Kind.CONFLICT
            );
        };
    }

    private static List<String> expectedColumns(JsonNode columns) {
        if (!columns.isObject()) return List.of();
        List<String> names = new ArrayList<>();
        columns
            .fields()
            .forEachRemaining(entry ->
                names.add(
                    entry
                        .getValue()
                        .path("name")
                        .asText(entry.getKey())
                )
            );
        return List.copyOf(names);
    }

    private static Map<String, String> expectedColumnTypes(
        JsonNode columns,
        String implementationMode
    ) {
        if (!columns.isObject()) return Map.of();
        boolean generated = "DESIGNER_GENERATED".equals(
            implementationMode
        );
        boolean managed = "DBT_MANAGED".equals(implementationMode);
        if (!generated && !managed) {
            throw failure(
                "MODEL_DBT_MANIFEST_IMPLEMENTATION_MODE_INVALID",
                "Operational implementation mode is invalid",
                Kind.CONFLICT
            );
        }
        Map<String, String> types = new LinkedHashMap<>();
        int columnCount = 0;
        var fields = columns.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            columnCount++;
            String name = entry
                .getValue()
                .path("name")
                .asText(entry.getKey());
            String declared = entry
                .getValue()
                .path("data_type")
                .asText("");
            if (declared.isBlank()) {
                if (generated) {
                    throw failure(
                        "MODEL_DBT_MANIFEST_COLUMN_TYPE_REQUIRED",
                        "Generated model manifest must declare every column type",
                        Kind.CONFLICT
                    );
                }
                continue;
            }
            try {
                types.put(
                    name,
                    ModelFieldPhysicalTypeContract.canonicalPostgresType(
                        declared
                    )
                );
            } catch (IllegalArgumentException unsupported) {
                throw failure(
                    "MODEL_DBT_MANIFEST_COLUMN_TYPE_UNSUPPORTED",
                    "dbt manifest declares an unsupported column type",
                    Kind.CONFLICT
                );
            }
        }
        if (
            managed &&
            !types.isEmpty() &&
            types.size() != columnCount
        ) {
            throw failure(
                "MODEL_DBT_MANIFEST_COLUMN_TYPE_PARTIAL",
                "dbt-managed manifest column types must be complete or omitted",
                Kind.CONFLICT
            );
        }
        return Map.copyOf(types);
    }

    private static List<String> expectedColumnContract(
        RelationLocator locator
    ) {
        return locator
            .expectedColumns()
            .stream()
            .map(column ->
                column +
                "\u0000" +
                locator
                    .expectedColumnTypes()
                    .getOrDefault(column, "")
            )
            .toList();
    }

    private static String digest(List<String> values) {
        try {
            MessageDigest digest = MessageDigest.getInstance(
                "SHA-256"
            );
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(
                    java.nio.ByteBuffer
                        .allocate(Integer.BYTES)
                        .putInt(bytes.length)
                        .array()
                );
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception impossible) {
            throw new IllegalStateException(
                "SHA-256 is unavailable",
                impossible
            );
        }
    }

    private static String stableCode(RuntimeException failure) {
        if (failure instanceof PlanExecutionException stable) {
            return stable.code();
        }
        if (
            failure instanceof ModelMaterializationRuntimeException stable
        ) {
            return stable.code();
        }
        return "MODEL_OPERATIONAL_RUN_ARTIFACT_FAILED";
    }

    private static PlanExecutionException failure(
        String code,
        String message,
        Kind kind
    ) {
        return new PlanExecutionException(code, message, kind);
    }

    private record ManifestValidation(
        Map<UUID, RelationLocator> locators,
        Map<UUID, String> runtimeUniqueIds
    ) {}

    private record RuntimeManifestNode(
        String uniqueId,
        JsonNode node
    ) {}
}
