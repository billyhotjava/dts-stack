package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationAvailabilityPinRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationAvailabilityPinRepository.AvailabilityPin;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationAvailabilityPinRepository.PinnedSnapshot;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.InputSnapshot;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.SourceBindingDescriptor;
import com.yuzhi.dts.platform.service.catalog.CatalogMaterializationSourceAvailabilityPort;
import com.yuzhi.dts.platform.service.catalog.CatalogMaterializationSourceAvailabilityPort.CurrentSource;
import com.yuzhi.dts.platform.service.catalog.CatalogMaterializationSourceAvailabilityPort.ExpectedSource;
import com.yuzhi.dts.platform.service.catalog.CatalogMaterializationSourceAvailabilityPort.SourceDescriptor;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.SourceKind;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.SourceRef;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Fail-closed execution-time check for physical sources pinned by a materialization candidate. */
@Service
public class ModelMaterializationSourceAvailabilityGuard {

    public static final String SOURCE_UNAVAILABLE = "MODEL_SOURCE_AVAILABILITY_FENCE_ACTIVE";
    public static final String SOURCE_GENERATION_STALE = "MODEL_MATERIALIZATION_SOURCE_GENERATION_STALE";
    public static final String SOURCE_PIN_MISSING = "MODEL_MATERIALIZATION_SOURCE_PIN_MISSING";
    private static final Pattern DBT_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    private final ModelMaterializationSourceSnapshotRepository snapshots;
    private final ModelSpecSourceValidationPort sourceValidation;
    private final CatalogMaterializationSourceAvailabilityPort catalogAvailability;
    private final ModelMaterializationAvailabilityPinRepository pins;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired
    private OperationalModelDependencies operationalDependencies;

    public ModelMaterializationSourceAvailabilityGuard(
        ModelMaterializationSourceSnapshotRepository snapshots,
        ModelSpecSourceValidationPort sourceValidation,
        CatalogMaterializationSourceAvailabilityPort catalogAvailability,
        ModelMaterializationAvailabilityPinRepository pins,
        ObjectMapper objectMapper
    ) {
        this.snapshots = snapshots;
        this.sourceValidation = sourceValidation;
        this.catalogAvailability = catalogAvailability;
        this.pins = pins;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public void requireCandidateCurrent(String tenantId, UUID candidateId, int candidateVersion) {
        requireCurrent(snapshots.findCandidateInputs(tenantId, candidateId, candidateVersion), candidateId);
    }

    @Transactional(readOnly = true)
    public void requireDispatchCurrent(UUID dispatchId) {
        requireCurrent(snapshots.findDispatchInputs(dispatchId), dispatchId);
    }

    /** Resolves the exact dbt source tuples from the same version-bound inputs used by the fence. */
    @Transactional(readOnly = true)
    public List<PinnedSourceDefinition> pinnedDispatchSources(UUID dispatchId) {
        List<PhysicalSourceRequest> requests = requireCurrent(
            snapshots.findDispatchInputs(dispatchId),
            dispatchId
        );
        return requests
            .stream()
            .map(request -> pinnedSource(request, dispatchId))
            .filter(java.util.Objects::nonNull)
            .sorted(
                Comparator.comparing(PinnedSourceDefinition::sourceName)
                    .thenComparing(PinnedSourceDefinition::tableName)
                    .thenComparing(definition -> definition.sourceBindingId().toString())
            )
            .toList();
    }

    /** Operational runs use only the published identities captured by their fixed run scope. */
    @Transactional(readOnly = true)
    public List<PinnedSourceDefinition> pinnedOperationalSources(UUID groupId) {
        return pinnedOperationalInputs(groupId).sources();
    }

    @Transactional(readOnly = true)
    public OperationalInputs pinnedOperationalInputs(UUID groupId) {
        return readOperationalInputs(groupId, null, List.of(), null);
    }

    /** Omitted managed models in a partial run are read through the approved data receipts. */
    @Transactional(readOnly = true)
    public OperationalInputs pinnedOperationalInputs(UUID groupId, List<OperationalModelDependencies.Pin> approvedUpstreams) {
        return readOperationalInputs(groupId, List.copyOf(approvedUpstreams), List.of(), null);
    }

    @Transactional(readOnly = true)
    public OperationalInputs pinnedOperationalInputs(UUID groupId, List<OperationalModelDependencies.Pin> approvedUpstreams,
        List<InputSnapshot> viewInputs, List<CandidateArtifactEntry> entries, Map<UUID, String> approvedSources) {
        var fixed = readOperationalInputs(groupId, List.copyOf(approvedUpstreams), viewInputs, new ModelRunSelection.GeneratedSources(entries));
        for (var source : fixed.sources()) {
            if (!source.resolvedVersion().equals(approvedSources.get(source.sourceBindingId()))) {
                throw unavailable(groupId, null, "实例来源与已确认计划的固定版本不一致");
            }
        }
        return fixed;
    }

    private OperationalInputs readOperationalInputs(UUID groupId, List<OperationalModelDependencies.Pin> approvedUpstreams,
        List<InputSnapshot> viewInputs, ModelRunSelection.GeneratedSources generated) {
        var roots = new java.util.ArrayList<>(snapshots.findOperationalInputs(groupId));
        if (roots.isEmpty()) throw unavailable(groupId, null, "Materialization input snapshot is missing");
        roots.addAll(viewInputs);
        Map<ModelPin, InputSnapshot> external = new java.util.LinkedHashMap<>();
        List<PinnedSourceDefinition> sources = requireCurrent(roots, groupId, false, external, generated)
            .stream()
            .map(request -> pinnedSource(request, groupId))
            .filter(java.util.Objects::nonNull)
            .sorted(Comparator.comparing(PinnedSourceDefinition::sourceName)
                .thenComparing(PinnedSourceDefinition::tableName)
                .thenComparing(definition -> definition.sourceBindingId().toString()))
            .toList();
        if (generated != null) {
            var missingImports = new HashSet<>(generated.importedIds());
            var direct = generated.requiredDirectNames(roots);
            for (var source : sources) {
                missingImports.remove(source.sourceBindingId());
                direct.remove(ModelRunSelection.GeneratedSources.sourceName(source.sourceName() + "." + source.tableName()));
            }
            if (!missingImports.isEmpty()) throw unavailable(groupId, null, "导入来源缺少固定版本");
            if (!direct.isEmpty()) throw unavailable(groupId, null, "加工 SQL 的来源缺少可验证的固定版本");
        }
        var required = external.keySet().stream().map(pin -> new OperationalModelDependencies.Pin(pin.modelSpecId(), pin.revision(),
            pin.checksum(), pin.implementationRevision(), pin.implementationChecksum(), pin.dbtUniqueId())).toList();
        if (approvedUpstreams != null && !approvedUpstreams.containsAll(required)) {
            throw unavailable(groupId, null, "已确认的运行计划缺少任务固定的上游版本");
        }
        var selected = approvedUpstreams == null ? required : approvedUpstreams;
        List<CandidateArtifact> dependencies = selected.isEmpty() ? List.of()
            : operationalDependencies.resolve(groupId, roots.getFirst().tenantId(), roots.getFirst().planId(), selected);
        return new OperationalInputs(sources, dependencies);
    }

    public record OperationalInputs(List<PinnedSourceDefinition> sources,
        List<com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact> dependencies) {}

    private PinnedSourceDefinition pinnedSource(PhysicalSourceRequest request, UUID dispatchId) {
        SourceRef source = sourceValidation
            .resolveCurrentBindingForExecutionCompiler(
                request.tenantId(),
                request.planId(),
                request.sourceBindingId(),
                request.resolvedVersion()
            )
            .orElseThrow(() -> unavailable(
                dispatchId,
                request.modelSpecId(),
                "The pinned source relation is unavailable"
            ));
        if (source.kind() == SourceKind.DBT_MODEL) return null;
        if (source.kind() != SourceKind.TABLE || source.ref() == null) {
            throw unavailable(dispatchId, request.modelSpecId(), "The pinned source relation is invalid");
        }
        String ref = source.ref().trim();
        int separator = ref.indexOf('.');
        String sourceName = separator > 0 ? ref.substring(0, separator) : "ods";
        String tableName = separator > 0 ? ref.substring(separator + 1) : ref;
        if (!DBT_IDENTIFIER.matcher(sourceName).matches() || !DBT_IDENTIFIER.matcher(tableName).matches()) {
            throw unavailable(dispatchId, request.modelSpecId(), "The pinned dbt source identity is invalid");
        }
        return new PinnedSourceDefinition(
            request.sourceBindingId(),
            request.resolvedVersion(),
            sourceName,
            sourceName,
            tableName
        );
    }

    /**
     * Captures the complete physical-source generation after the runtime lease has been attached.
     * The catalog adapter holds a SHARE table lock until this transaction commits, so a rollback
     * cannot cross the pin linearization point.
     */
    public void pinDispatchCurrent(UUID dispatchId, Instant pinnedAt) {
        PinnedSnapshot existing = pins.findSnapshot(dispatchId);
        if (existing.complete()) {
            GenerationCheck replay = checkPinnedCurrentForUpdate(dispatchId);
            if (!replay.current()) {
                throw unavailable(dispatchId, null, "The runtime source generation is stale");
            }
            return;
        }
        List<InputSnapshot> roots = snapshots.findDispatchInputs(dispatchId);
        List<PhysicalSourceRequest> requested = requireCurrent(roots, dispatchId);
        List<SourceDescriptor> descriptors = requested
            .stream()
            .map(request -> descriptor(request, dispatchId))
            .toList();
        List<SourceDescriptor> availabilityManaged = descriptors
            .stream()
            .filter(descriptor -> availabilityManaged(descriptor, dispatchId))
            .toList();
        List<CurrentSource> current;
        try {
            current = catalogAvailability.lockAndRead(availabilityManaged);
        } catch (RuntimeException failure) {
            throw unavailable(dispatchId, null, "The catalog source generation cannot be pinned");
        }
        if (
            current.size() != availabilityManaged.size() ||
            current.stream().anyMatch(source -> !source.isAvailable())
        ) {
            throw unavailable(dispatchId, null, "A physical source is fenced or unavailable");
        }
        // Revalidate the version-bound source while the catalog generation lock is still held.
        requireCurrent(snapshots.findDispatchInputs(dispatchId), dispatchId);
        Map<UUID, PhysicalSourceRequest> requestsByBinding = new HashMap<>();
        requested.forEach(request -> requestsByBinding.put(request.sourceBindingId(), request));
        List<AvailabilityPin> captured = current
            .stream()
            .map(source -> {
                PhysicalSourceRequest request = requestsByBinding.get(source.sourceBindingId());
                if (request == null) {
                    throw unavailable(dispatchId, null, "The catalog source identity changed while pinning");
                }
                return new AvailabilityPin(
                    source.sourceBindingId(),
                    source.assetType(),
                    source.assetKey(),
                    source.status(),
                    source.epoch(),
                    source.sourceSequence(),
                    source.eventId(),
                    request.resolvedVersion()
                );
            })
            .toList();
        pins.persistSnapshot(dispatchId, captured, pinnedAt);
    }

    /** Locks the dispatch and catalog generation, then compares it with the runtime lease pin. */
    public GenerationCheck checkPinnedCurrentForUpdate(UUID dispatchId) {
        PinnedSnapshot snapshot;
        try {
            snapshot = pins.lockSnapshot(dispatchId);
        } catch (RuntimeException failure) {
            return GenerationCheck.stale(SOURCE_PIN_MISSING, List.of());
        }
        if (!snapshot.complete()) {
            return GenerationCheck.stale(SOURCE_PIN_MISSING, List.of());
        }
        List<ExpectedSource> expected = snapshot
            .pins()
            .stream()
            .map(pin ->
                new ExpectedSource(
                    pin.sourceBindingId(),
                    pin.assetType(),
                    pin.assetKey(),
                    pin.status(),
                    pin.epoch(),
                    pin.sourceSequence(),
                    pin.eventId()
                )
            )
            .toList();
        List<CatalogMaterializationSourceAvailabilityPort.GenerationDrift> catalogDrift;
        try {
            catalogDrift = catalogAvailability.lockAndCompare(expected);
        } catch (RuntimeException failure) {
            return GenerationCheck.stale(SOURCE_GENERATION_STALE, fromPins(snapshot.pins(), SOURCE_GENERATION_STALE));
        }
        if (!catalogDrift.isEmpty()) {
            return GenerationCheck.stale(
                SOURCE_GENERATION_STALE,
                catalogDrift.stream().map(GenerationDrift::fromCatalog).toList()
            );
        }
        try {
            requireCurrent(snapshots.findDispatchInputs(dispatchId), dispatchId);
        } catch (ModelReleaseCandidateException unavailable) {
            return GenerationCheck.stale(unavailable.code(), fromPins(snapshot.pins(), unavailable.code()));
        }
        return GenerationCheck.currentCheck();
    }

    private List<PhysicalSourceRequest> requireCurrent(List<InputSnapshot> roots, UUID boundaryId) {
        return requireCurrent(roots, boundaryId, true);
    }

    private List<PhysicalSourceRequest> requireCurrent(
        List<InputSnapshot> roots, UUID boundaryId, boolean allowPublishedHead
    ) {
        return requireCurrent(roots, boundaryId, allowPublishedHead, null, null);
    }

    private List<PhysicalSourceRequest> requireCurrent(List<InputSnapshot> roots, UUID boundaryId,
        boolean allowPublishedHead, Map<ModelPin, InputSnapshot> external, ModelRunSelection.GeneratedSources generated) {
        if (roots == null || roots.isEmpty()) {
            throw unavailable(boundaryId, null, "Materialization input snapshot is missing");
        }
        Map<ModelPin, InputSnapshot> candidateInputs = new HashMap<>();
        roots.forEach(snapshot -> candidateInputs.put(ModelPin.of(snapshot), snapshot));
        ArrayDeque<InputSnapshot> pending = new ArrayDeque<>(roots);
        Set<ModelPin> visited = new HashSet<>();
        Map<UUID, PhysicalSourceRequest> physicalSources = new java.util.LinkedHashMap<>();
        while (!pending.isEmpty()) {
            InputSnapshot snapshot = pending.removeFirst();
            ModelPin pin = ModelPin.of(snapshot);
            if (!visited.add(pin)) {
                continue;
            }
            JsonNode inputs = parseInputs(snapshot, boundaryId);
            switch (snapshot.inputMode()) {
                case "PHYSICAL_ASSET" -> validatePhysicalInputs(
                    snapshot,
                    inputs,
                    boundaryId,
                    physicalSources,
                    null
                );
                case "UPSTREAM_MODEL" -> enqueueUpstreamInputs(
                    snapshot,
                    inputs,
                    boundaryId,
                    candidateInputs,
                    pending,
                    allowPublishedHead,
                    external
                );
                case "GENERATED" -> {
                    if (inputs.size() != 1 || !ModelSchemaOnlySupport.GENERATOR.equals(inputs.get(0).path("generatorType").asText())) {
                        validatePhysicalInputs(snapshot, parseSourceRefs(snapshot, boundaryId), boundaryId, physicalSources, generated);
                    }
                }
                default -> throw unavailable(boundaryId, snapshot.modelSpecId(), "Implementation input mode is invalid");
            }
        }
        return List.copyOf(physicalSources.values());
    }

    private void validatePhysicalInputs(
        InputSnapshot snapshot,
        JsonNode inputs,
        UUID boundaryId,
        Map<UUID, PhysicalSourceRequest> physicalSources,
        ModelRunSelection.GeneratedSources generated
    ) {
        for (JsonNode input : inputs) {
            UUID sourceBindingId = uuid(input.path("sourceBindingId").asText(null));
            String resolvedVersion = input.path("resolvedVersion").textValue();
            if (generated != null && !generated.includes(snapshot.dbtUniqueId(), input, sourceBindingId,
                () -> sourceValidation.resolveCurrentBindingForExecutionCompiler(snapshot.tenantId(), snapshot.planId(), sourceBindingId, resolvedVersion)
                    .map(SourceRef::ref).orElse(null))) continue;
            if (
                sourceBindingId == null ||
                resolvedVersion == null ||
                resolvedVersion.isBlank() ||
                !sourceValidation.isCurrentBindingForExecution(
                    snapshot.tenantId(),
                    snapshot.planId(),
                    sourceBindingId,
                    resolvedVersion
                )
            ) {
                throw unavailable(boundaryId, snapshot.modelSpecId(), "A physical source is fenced or stale");
            }
            PhysicalSourceRequest request = new PhysicalSourceRequest(
                snapshot.tenantId(),
                snapshot.planId(),
                snapshot.modelSpecId(),
                sourceBindingId,
                resolvedVersion.trim()
            );
            PhysicalSourceRequest previous = physicalSources.putIfAbsent(sourceBindingId, request);
            if (previous != null && !sameSourceGeneration(previous, request)) {
                throw unavailable(boundaryId, snapshot.modelSpecId(), "A source binding has conflicting generation pins");
            }
        }
    }

    private JsonNode parseSourceRefs(InputSnapshot snapshot, UUID boundaryId) {
        if (snapshot.sourceRefsJson() == null || snapshot.sourceRefsJson().isBlank()) {
            return objectMapper.createArrayNode();
        }
        try {
            JsonNode sources = objectMapper.readTree(snapshot.sourceRefsJson());
            if (!sources.isArray()) {
                throw unavailable(boundaryId, snapshot.modelSpecId(), "Model source references are unreadable");
            }
            return sources;
        } catch (ModelReleaseCandidateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw unavailable(boundaryId, snapshot.modelSpecId(), "Model source references are unreadable");
        }
    }

    private static boolean sameSourceGeneration(
        PhysicalSourceRequest previous,
        PhysicalSourceRequest current
    ) {
        return previous.tenantId().equals(current.tenantId()) &&
            previous.planId().equals(current.planId()) &&
            previous.sourceBindingId().equals(current.sourceBindingId()) &&
            previous.resolvedVersion().equals(current.resolvedVersion());
    }

    private SourceDescriptor descriptor(PhysicalSourceRequest request, UUID boundaryId) {
        SourceBindingDescriptor binding = snapshots
            .findSourceBindingDescriptor(
                request.tenantId(),
                request.planId(),
                request.sourceBindingId(),
                request.resolvedVersion()
            )
            .orElseThrow(() ->
                unavailable(boundaryId, request.modelSpecId(), "The source binding identity is unavailable")
            );
        return new SourceDescriptor(
            binding.sourceBindingId(),
            binding.sourceType(),
            binding.sourceId(),
            binding.locatorJson()
        );
    }

    private boolean availabilityManaged(SourceDescriptor descriptor, UUID boundaryId) {
        return switch (descriptor.sourceType()) {
            case "CATALOG_TABLE", "CONNECTION_TABLE", "DBT_NODE" -> true;
            case "EXCEL_FILE" -> false;
            default -> throw unavailable(
                boundaryId,
                null,
                "The source binding type is unsupported"
            );
        };
    }

    private static List<GenerationDrift> fromPins(List<AvailabilityPin> pins, String reasonCode) {
        return pins
            .stream()
            .map(pin ->
                new GenerationDrift(
                    pin.sourceBindingId(),
                    pin.assetType() == null ? null : pin.assetType().name(),
                    pin.epoch(),
                    pin.sourceSequence(),
                    pin.eventId(),
                    null,
                    -1L,
                    -1L,
                    null,
                    reasonCode
                )
            )
            .toList();
    }

    private void enqueueUpstreamInputs(
        InputSnapshot owner,
        JsonNode inputs,
        UUID boundaryId,
        Map<ModelPin, InputSnapshot> candidateInputs,
        ArrayDeque<InputSnapshot> pending,
        boolean allowPublishedHead,
        Map<ModelPin, InputSnapshot> external
    ) {
        for (JsonNode input : inputs) {
            UUID modelSpecId = uuid(input.path("modelSpecId").asText(null));
            int revision = input.path("revision").asInt(0);
            String checksum = input.path("checksum").asText(null);
            int implementationRevision = input.path("implementationRevision").asInt(0);
            String implementationChecksum = input.path("implementationChecksum").asText(null);
            String dbtUniqueId = input.path("dbtUniqueId").asText(null);
            if (modelSpecId == null || revision <= 0 || checksum == null || !checksum.matches("[a-f0-9]{64}") ||
                implementationRevision < 1 || implementationChecksum == null ||
                !implementationChecksum.matches("[a-f0-9]{64}") || dbtUniqueId == null || dbtUniqueId.isBlank()) {
                throw unavailable(boundaryId, owner.modelSpecId(), "An upstream model pin is invalid");
            }
            ModelPin pin = new ModelPin(modelSpecId, revision, checksum,
                implementationRevision, implementationChecksum, dbtUniqueId);
            InputSnapshot snapshot = candidateInputs.get(pin);
            if (snapshot == null) {
                if (candidateInputs.keySet().stream().anyMatch(selected -> selected.modelSpecId().equals(modelSpecId))) {
                    throw unavailable(boundaryId, owner.modelSpecId(), "An upstream implementation differs from the fixed run scope");
                }
                if (!allowPublishedHead) {
                    if (external == null) throw unavailable(boundaryId, owner.modelSpecId(), "An upstream model is outside the fixed operational scope");
                    external.putIfAbsent(pin, owner);
                    continue;
                }
                List<InputSnapshot> published = snapshots.findPublishedInput(
                    owner.tenantId(),
                    modelSpecId,
                    revision,
                    checksum,
                    implementationRevision,
                    implementationChecksum,
                    dbtUniqueId
                );
                if (published.size() != 1) {
                    throw unavailable(boundaryId, owner.modelSpecId(), "An upstream implementation snapshot is stale");
                }
                snapshot = published.getFirst();
            }
            pending.addLast(snapshot);
        }
    }

    private JsonNode parseInputs(InputSnapshot snapshot, UUID boundaryId) {
        if (snapshot.inputMode() == null || snapshot.inputsJson() == null) {
            throw unavailable(boundaryId, snapshot.modelSpecId(), "Implementation input snapshot is incomplete");
        }
        try {
            JsonNode inputs = objectMapper.readTree(snapshot.inputsJson());
            if (!inputs.isArray() || inputs.isEmpty()) {
                throw unavailable(boundaryId, snapshot.modelSpecId(), "Implementation inputs are empty");
            }
            return inputs;
        } catch (ModelReleaseCandidateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw unavailable(boundaryId, snapshot.modelSpecId(), "Implementation inputs are unreadable");
        }
    }

    private ModelReleaseCandidateException unavailable(UUID boundaryId, UUID modelSpecId, String message) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("boundaryId", boundaryId);
        if (modelSpecId != null) {
            details.put("modelSpecId", modelSpecId);
        }
        return new ModelReleaseCandidateException(SOURCE_UNAVAILABLE, message, Kind.UNPROCESSABLE, Map.copyOf(details));
    }

    private UUID uuid(String value) {
        try {
            return value == null ? null : UUID.fromString(value.trim());
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private record ModelPin(UUID modelSpecId, int revision, String checksum,
        int implementationRevision, String implementationChecksum, String dbtUniqueId) {
        private static ModelPin of(InputSnapshot snapshot) {
            return new ModelPin(snapshot.modelSpecId(), snapshot.modelRevision(), snapshot.modelChecksum(),
                snapshot.implementationRevision(), snapshot.implementationChecksum(), snapshot.dbtUniqueId());
        }
    }

    private record PhysicalSourceRequest(
        String tenantId,
        UUID planId,
        UUID modelSpecId,
        UUID sourceBindingId,
        String resolvedVersion
    ) {}

    public record PinnedSourceDefinition(
        UUID sourceBindingId,
        String resolvedVersion,
        String sourceName,
        String schemaName,
        String tableName
    ) {
        public PinnedSourceDefinition {
            if (
                sourceBindingId == null ||
                resolvedVersion == null ||
                resolvedVersion.isBlank() ||
                !DBT_IDENTIFIER.matcher(sourceName == null ? "" : sourceName).matches() ||
                !DBT_IDENTIFIER.matcher(schemaName == null ? "" : schemaName).matches() ||
                !DBT_IDENTIFIER.matcher(tableName == null ? "" : tableName).matches()
            ) {
                throw new IllegalArgumentException("Pinned dbt source definition is invalid");
            }
            resolvedVersion = resolvedVersion.trim();
        }
    }

    public record GenerationCheck(boolean current, String reasonCode, List<GenerationDrift> drift) {
        public GenerationCheck {
            drift = drift == null ? List.of() : List.copyOf(drift);
            if (current && (reasonCode != null || !drift.isEmpty())) {
                throw new IllegalArgumentException("current generation cannot contain drift");
            }
            if (!current && (reasonCode == null || reasonCode.isBlank())) {
                throw new IllegalArgumentException("stale generation requires a reason code");
            }
        }

        public static GenerationCheck currentCheck() {
            return new GenerationCheck(true, null, List.of());
        }

        public static GenerationCheck stale(String reasonCode, List<GenerationDrift> drift) {
            return new GenerationCheck(false, reasonCode, drift);
        }
    }

    public record GenerationDrift(
        UUID sourceBindingId,
        String assetType,
        long pinnedEpoch,
        long pinnedSourceSequence,
        String pinnedEventId,
        String currentStatus,
        long currentEpoch,
        long currentSourceSequence,
        String currentEventId,
        String reasonCode
    ) {
        private static GenerationDrift fromCatalog(
            CatalogMaterializationSourceAvailabilityPort.GenerationDrift drift
        ) {
            return new GenerationDrift(
                drift.sourceBindingId(),
                drift.assetType().name(),
                drift.expectedEpoch(),
                drift.expectedSourceSequence(),
                drift.expectedEventId(),
                drift.currentStatus(),
                drift.currentEpoch(),
                drift.currentSourceSequence(),
                drift.currentEventId(),
                SOURCE_GENERATION_STALE
            );
        }
    }
}
