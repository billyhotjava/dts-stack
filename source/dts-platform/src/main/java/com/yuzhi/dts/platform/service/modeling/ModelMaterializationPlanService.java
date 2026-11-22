package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.PlanResolution;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.ResolvedModel;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.DependencyRole;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.ModelInput;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencySnapshotResolver.Snapshot;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Action;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Blocker;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.OrderedEntry;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Preview;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.PreviewCommand;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanRelationPort.RelationObservation;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.ScopeEntryCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Server-owned BUILD/REUSE planner layered on the canonical F6 dependency snapshot. */
@Service
public class ModelMaterializationPlanService {

    public static final String STALE_ERROR_CODE = "MODEL_MATERIALIZATION_PLAN_STALE";
    public static final String BLOCKED_ERROR_CODE = "MODEL_MATERIALIZATION_PLAN_BLOCKED";

    @org.springframework.beans.factory.annotation.Autowired
    private ModelSpecPlanWriteAccessPort access;
    @org.springframework.beans.factory.annotation.Autowired
    private OdsPreparationService odsPreparation;
    @org.springframework.beans.factory.annotation.Autowired
    private OdsPhysicalTablePrecheckService odsPhysicalPrecheck;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository builds;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.repository.modeling.OdsTemplateRepository odsTemplates;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ModelMaterializationPlanService.class);
    /** Parsing large imported SQL takes up to a second; previews repeat for the same compiled artifacts. */
    private final Map<String, List<ModelingSqlReadSetGuard.SyntaxProblem>> syntaxChecks = java.util.Collections.synchronizedMap(
        new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, List<ModelingSqlReadSetGuard.SyntaxProblem>> eldest) {
                return size() > 64;
            }
        }
    );
    private final ModelImplementationDependencyService dependencies;
    private final ModelMaterializationPlanRelationPort relations;
    private final ModelMaterializationProperties properties;

    public ModelMaterializationPlanService(
        ModelImplementationDependencyService dependencies,
        ModelMaterializationPlanRelationPort relations,
        ModelMaterializationProperties properties
    ) {
        this.dependencies = Objects.requireNonNull(dependencies, "dependencies is required");
        this.relations = Objects.requireNonNull(relations, "relations is required");
        this.properties = Objects.requireNonNull(properties, "properties is required");
    }

    @Transactional(readOnly = true)
    public Preview preview(String tenantId, PreviewCommand command) {
        Objects.requireNonNull(command, "command is required");
        if (!properties.isEnabled()) {
            return blocked(
                command,
                new Blocker(
                    "MODEL_MATERIALIZATION_DISABLED",
                    null,
                    "Materialization is disabled on this server",
                    Map.of()
                )
            );
        }
        String executionTargetKey = requiredTarget(properties.getExecutionTargetKey(), "executionTargetKey");
        String adapter = requiredTarget(properties.getAdapter(), "adapter").toLowerCase(Locale.ROOT);
        if (!access.canReadPlan(tenantId, command.planId())) throw new ModelSpecException("MODEL_SPEC_NOT_FOUND", "模型不存在或不可见", ModelSpecException.Kind.NOT_FOUND);
        PlanResolution resolution;
        try {
            resolution = dependencies.resolvePlan(tenantId, command.planId(), command.requestedModelSpecIds());
        } catch (ModelSpecException failure) {
            return blocked(
                command,
                new Blocker(failure.code(), modelId(failure.details()), failure.getMessage(), details(failure.details()))
            );
        }

        List<Snapshot> snapshots = resolution
            .models()
            .values()
            .stream()
            .map(ResolvedModel::dependencySnapshot)
            .sorted(java.util.Comparator.comparing(Snapshot::modelSpecId))
            .toList();
        Map<UUID, RelationObservation> observations = relations.findLatest(tenantId, command.planId(),
            command.environment(), executionTargetKey, adapter, snapshots, command.includeStructureReady());
        Set<UUID> requested = Set.copyOf(command.requestedModelSpecIds());
        Map<UUID, String> retiredOdsTables = findRetiredTemplateOdsModels(tenantId, resolution);
        Set<UUID> retiredOdsModels = retiredOdsTables.keySet();
        Set<UUID> included = requiredNodes(resolution, requested, retiredOdsModels, observations, executionTargetKey, adapter);
        Map<UUID, Set<DependencyRole>> roles = dependencyRoles(resolution, requested, included);
        Map<UUID, Integer> levels = topologyLevels(resolution, included);
        List<Blocker> blockers = new ArrayList<>();
        List<OrderedEntry> entries = resolution
            .models()
            .values()
            .stream()
            .filter(node -> included.contains(node.model().id()))
            .map(node -> {
                Snapshot snapshot = node.dependencySnapshot();
                RelationObservation observation = observations.get(node.model().id());
                boolean root = requested.contains(node.model().id());
                boolean exact = reusable(snapshot, observation, executionTargetKey, adapter);
                boolean reusable = !root && exact;
                boolean reportEvidence = reusable || command.includeStructureReady() && exact;
                Action action = reusable ? Action.REUSE : Action.BUILD;
                boolean crossPlan = !Objects.equals(command.planId(), node.model().planId());
                if (root && crossPlan) {
                    blockers.add(
                        new Blocker(
                            "MODEL_MATERIALIZATION_ROOT_PLAN_MISMATCH",
                            node.model().id(),
                            "A requested root model must belong to the materialization plan",
                            Map.of(
                                "ownerPlanId",
                                Objects.toString(node.model().planId(), ""),
                                "requestedPlanId",
                                command.planId().toString()
                            )
                        )
                    );
                } else if (!root && crossPlan && action == Action.BUILD) {
                    blockers.add(
                        new Blocker(
                            "MODEL_MATERIALIZATION_CROSS_PLAN_UPSTREAM_NOT_CURRENT",
                            node.model().id(),
                            "An upstream owned by another plan must already have an exact published relation",
                            Map.of(
                                "ownerPlanId",
                                Objects.toString(node.model().planId(), ""),
                                "requestedPlanId",
                                command.planId().toString(),
                                "revision",
                                node.model().revision()
                            )
                        )
                    );
                } else if (!root && action == Action.BUILD && command.strategy() == Strategy.CURRENT_ONLY) {
                    blockers.add(upstreamNotCurrent(snapshot, observation));
                }
                return new OrderedEntry(
                    node.model().id(),
                    node.model().name(),
                    snapshot.modelRevision(),
                    snapshot.modelChecksum(),
                    snapshot.implementationRevision(),
                    snapshot.implementationChecksum(),
                    snapshot.dependencyChecksum(),
                    node.model().layer(),
                    role(node.model().id(), requested, roles),
                    levels.getOrDefault(node.model().id(), 0),
                    action,
                    root
                        ? "REQUESTED_MODEL"
                        : reusable ? "EXACT_VERIFIED_RELATION" : "UPSTREAM_MATERIALIZATION_REQUIRED",
                    reportEvidence ? observation.relationEvidenceId() : null,
                    reportEvidence ? observation.targetRelation() : null
                );
            })
            .sorted(OrderedEntry.STABLE_ORDER)
            .toList();
        blockers.addAll(sqlTextBlockers(tenantId, resolution, entries));
        blockers.addAll(physicalOdsBlockers(tenantId, resolution, entries, retiredOdsTables));
        List<OdsPreparationService.Preparation> ods = List.of();
        if (odsPreparation != null) {
            try {
                ods = odsPreparation.preview(tenantId, command.environment(), resolution.models().values().stream()
                    .filter(node -> !retiredOdsModels.contains(node.model().id()))
                    .sorted(java.util.Comparator.comparing(node -> node.model().id())).toList());
                for (var item : ods) {
                    if (!included.contains(item.modelSpecId())) continue;
                    ResolvedModel odsNode = resolution.models().get(item.modelSpecId());
                    boolean verifiedUpstreamOds = command.includeStructureReady()
                        && !requested.contains(item.modelSpecId())
                        && odsNode != null
                        && reusable(odsNode.dependencySnapshot(), observations.get(item.modelSpecId()), executionTargetKey, adapter);
                    for (String code : item.blockers()) {
                        if (verifiedUpstreamOds && ModelStructureBuildService.reviewedBlocker(code)) continue;
                        blockers.add(new Blocker(code, item.modelSpecId(), "ODS 目标表 " + item.targetRelation() + " 需要处理：" + OdsBlockerText.text(code) + "（" + code + "）", Map.of("target",item.targetRelation())));
                    }
                }
                Map<UUID, OdsPreparationService.Preparation> odsById = ods.stream().collect(
                    java.util.stream.Collectors.toMap(OdsPreparationService.Preparation::modelSpecId, item -> item));
                for (var node : resolution.models().values()) {
                    if (included.contains(node.model().id()) && !odsById.containsKey(node.model().id()) &&
                        OdsDataReadiness.pending(node.model().id(), resolution, odsById, new java.util.HashSet<>())) {
                        List<String> waiting = List.copyOf(OdsDataReadiness.waitingFor(node.model().id(), resolution, odsById));
                        blockers.add(new Blocker("ODS_UPSTREAM_DATA_NOT_READY",node.model().id(),
                            waiting.isEmpty() ? "上游 ODS 尚待接入或核对数据"
                                : "等待 ODS 表接入数据：" + String.join("、", waiting),
                            Map.of("waitingFor", waiting)));
                    }
                }
            } catch (RuntimeException unavailable) {
                String reason = inspectionFailure(unavailable);
                LOG.warn("event=ods_schema_inspection_unavailable plan={} reason={}", command.planId(), reason, unavailable);
                for (var node : resolution.models().values()) {
                    if (!retiredOdsModels.contains(node.model().id()) && OdsPreparationService.structure(node.model(),node.implementation())) {
                        blockers.add(new Blocker("ODS_SCHEMA_INSPECTION_UNAVAILABLE",node.model().id(),
                            "无法检查 ODS 实际结构（" + reason + "），请核对数仓配置及读取权限后重新检查",Map.of()));
                    }
                }
            }
        }
        List<Blocker> stableBlockers = blockers
            .stream()
            .sorted(java.util.Comparator.comparing(Blocker::code).thenComparing(blocker -> Objects.toString(blocker.modelSpecId(), "")))
            .toList();
        String checksum = checksum(command, entries, stableBlockers, observations);
        if (!ods.isEmpty()) checksum = sha256(checksum + "\n" + ods.stream().map(OdsPreparationService.Preparation::fence)
            .collect(java.util.stream.Collectors.joining("\n")));
        return new Preview(
            command.planId(),
            command.environment(),
            command.strategy(),
            checksum,
            stableBlockers.isEmpty(),
            command.requestedModelSpecIds(),
            entries,
            stableBlockers,
            ods
        );
    }

    @Transactional
    public ValidatedPlan requireCurrent(String tenantId, PreviewCommand command, String expectedChecksum) {
        if (expectedChecksum == null || !expectedChecksum.matches("^[0-9a-f]{64}$")) {
            throw new ModelReleaseCandidateException(
                STALE_ERROR_CODE,
                "A valid materialization plan checksum is required",
                Kind.PRECONDITION_REQUIRED,
                Map.of("planId", command.planId())
            );
        }
        Preview current = preview(tenantId, command);
        if (!Objects.equals(expectedChecksum, current.planChecksum())) {
            throw new ModelReleaseCandidateException(
                STALE_ERROR_CODE,
                "Materialization dependencies or relation evidence changed after preview",
                Kind.CONFLICT,
                Map.of("expectedChecksum", expectedChecksum, "currentChecksum", current.planChecksum())
            );
        }
        if (!current.canStart()) {
            throw new ModelReleaseCandidateException(
                BLOCKED_ERROR_CODE,
                "Materialization plan contains one or more blockers",
                Kind.UNPROCESSABLE,
                current.blockers()
            );
        }
        List<ScopeEntryCommand> buildEntries = current
            .orderedEntries()
            .stream()
            .filter(entry -> entry.action() == Action.BUILD)
            .map(entry ->
                new ScopeEntryCommand(
                    entry.modelSpecId(),
                    0,
                    entry.dependencyRole() == ModelMaterializationPlanContract.DependencyRole.ROOT
                        ? "MATERIALIZATION_ROOT"
                        : "AUTO_DEPENDENCY"
                )
            )
            .toList();
        List<ScopeEntryCommand> ordered = new ArrayList<>(buildEntries.size());
        for (int index = 0; index < buildEntries.size(); index++) {
            ScopeEntryCommand entry = buildEntries.get(index);
            ordered.add(new ScopeEntryCommand(entry.modelSpecId(), index, entry.selectedReason()));
        }
        access.requireOperation(tenantId, ordered.stream().map(ScopeEntryCommand::modelSpecId).toList(), com.yuzhi.dts.platform.security.modeling.ModelingIdentity.current().id());
        return new ValidatedPlan(current, ordered);
    }

    /**
     * Runs the text part of the dispatch SQL check on the compiled SQL of every model this plan would build, so
     * a disallowed function or syntax shows up in the build check instead of failing the release candidate later.
     * Models that are not compiled yet are skipped; dispatch still runs the full check.
     */
    private List<Blocker> sqlTextBlockers(String tenantId, PlanResolution resolution, List<OrderedEntry> entries) {
        if (builds == null) return List.of();
        List<com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry> compiled = new ArrayList<>();
        StringBuilder key = new StringBuilder(tenantId);
        for (OrderedEntry entry : entries) {
            if (entry.action() != Action.BUILD) continue;
            ResolvedModel node = resolution.models().get(entry.modelSpecId());
            if (node == null || node.implementation() == null || node.implementation().ownership() == null) continue;
            Snapshot snapshot = node.dependencySnapshot();
            List<com.yuzhi.dts.platform.repository.modeling.ModelMaterializationBuildRepository.BuildArtifact> artifacts;
            try {
                artifacts = builds.currentArtifacts(
                    tenantId,
                    node.model().id(),
                    snapshot.modelRevision(),
                    snapshot.modelChecksum(),
                    snapshot.implementationRevision(),
                    node.implementation().ownership().name()
                );
            } catch (RuntimeException unavailable) {
                LOG.warn("event=plan_sql_text_check_skipped model={} reason={}", node.model().id(), unavailable.toString());
                continue;
            }
            if (artifacts.isEmpty()) continue;
            artifacts.forEach(artifact -> key.append('|').append(node.model().id()).append(':').append(artifact.contentChecksum()));
            compiled.add(
                new com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifactEntry(
                    node.model().id(),
                    snapshot.modelRevision(),
                    snapshot.modelChecksum(),
                    snapshot.implementationRevision(),
                    snapshot.implementationChecksum(),
                    Objects.toString(node.implementation().dbtUniqueId(), node.model().id().toString()),
                    artifacts.stream()
                        .map(artifact -> new com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact(
                            artifact.path(),
                            artifact.contentChecksum(),
                            artifact.content()
                        ))
                        .toList()
                )
            );
        }
        if (compiled.isEmpty()) return List.of();
        List<ModelingSqlReadSetGuard.SyntaxProblem> problems = syntaxChecks.get(key.toString());
        if (problems == null) {
            problems = ModelingSqlReadSetGuard.syntaxProblems(compiled);
            syntaxChecks.put(key.toString(), problems);
        }
        return problems
            .stream()
            .map(problem -> new Blocker(ModelingSqlReadSetGuard.CODE, problem.modelSpecId(), problem.message(), Map.of()))
            .toList();
    }

    private static String inspectionFailure(RuntimeException failure) {
        String message = failure.getMessage();
        String text = message == null || message.isBlank()
            ? failure.getClass().getSimpleName()
            : message.strip().lines().findFirst().orElse("");
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }

    private Map<UUID, String> findRetiredTemplateOdsModels(String tenantId, PlanResolution resolution) {
        if (odsTemplates == null) return Map.of();

        List<ModelRevisionRef> odsRefs = resolution.models().values().stream()
            .filter(node -> node.model().modelType() == ModelSpecContract.ModelType.SOURCE
                && node.model().layer() == ModelSpecContract.Layer.ODS)
            .map(node -> new ModelRevisionRef(node.model().id(), node.model().revision()))
            .toList();
        Map<ModelRevisionRef, String> knownTables = odsTemplates.findRetiredModelTables(
            tenantId, odsRefs.stream().map(ModelRevisionRef::modelSpecId).toList()
        );
        Map<UUID, String> retired = new HashMap<>();
        for (ModelRevisionRef ref : odsRefs) {
            String table = knownTables.get(ref);
            if (table != null) retired.put(ref.modelSpecId(), table);
        }
        return retired;
    }

    private List<Blocker> physicalOdsBlockers(
        String tenantId, PlanResolution resolution, List<OrderedEntry> entries, Map<UUID, String> retiredOdsTables
    ) {
        if (retiredOdsTables.isEmpty()) return List.of();
        Map<String, Set<UUID>> ownersByTable = new TreeMap<>();
        for (OrderedEntry entry : entries) {
            UUID ownerId = entry.modelSpecId();
            for (ModelInput input : resolution.models().get(ownerId).dependencySnapshot().modelInputs()) {
                String table = retiredOdsTables.get(input.modelSpecId());
                if (table != null) {
                    ownersByTable.computeIfAbsent(table, ignored -> new LinkedHashSet<>()).add(ownerId);
                }
            }
        }
        if (ownersByTable.isEmpty()) return List.of();

        var report = odsPhysicalPrecheck.checkDownstreamReferences(tenantId, List.of(), ownersByTable.keySet());
        if (report.queryFailed()) {
            return List.of(new Blocker(report.errorCode(), null, report.message(), Map.of()));
        }
        List<Blocker> blockers = new ArrayList<>();
        for (var table : report.tables()) {
            if (table.passed()) continue;
            String message = table.message();
            if (!table.columnIssues().isEmpty()) {
                message += "。"
                    + table.columnIssues().stream().map(OdsPhysicalTablePrecheckService.ColumnIssue::message)
                        .collect(java.util.stream.Collectors.joining("；"));
            }
            for (UUID ownerId : ownersByTable.get(table.tableName())) {
                blockers.add(new Blocker(
                    table.statusCode(), ownerId, message, Map.of("target", table.tableName(), "columnIssues", table.columnIssues())
                ));
            }
        }
        return blockers;
    }

    private static Set<UUID> requiredNodes(
        PlanResolution resolution,
        Set<UUID> requested,
        Set<UUID> retiredOdsModels,
        Map<UUID, RelationObservation> observations,
        String executionTargetKey,
        String adapter
    ) {
        LinkedHashSet<UUID> included = new LinkedHashSet<>();
        requested.stream().sorted().forEach(root -> includeRequired(
                root,
                true,
                retiredOdsModels,
                resolution,
                observations,
                executionTargetKey,
                adapter,
                included
            ));
        return Set.copyOf(included);
    }

    private static void includeRequired(
        UUID modelSpecId,
        boolean root,
        Set<UUID> retiredOdsModels,
        PlanResolution resolution,
        Map<UUID, RelationObservation> observations,
        String executionTargetKey,
        String adapter,
        Set<UUID> included
    ) {
        if (!root && retiredOdsModels.contains(modelSpecId)) return;
        if (!included.add(modelSpecId)) return;
        ResolvedModel node = resolution.models().get(modelSpecId);
        if (node == null) return;
        if (!root && reusable(node.dependencySnapshot(), observations.get(modelSpecId), executionTargetKey, adapter)) {
            return;
        }
        node
            .dependencySnapshot()
            .modelInputs()
            .stream()
            .map(ModelInput::modelSpecId)
            .distinct()
            .sorted()
            .forEach(upstream -> includeRequired(
                    upstream,
                    false,
                    retiredOdsModels,
                    resolution,
                    observations,
                    executionTargetKey,
                    adapter,
                    included
                ));
    }

    private static Map<UUID, Set<DependencyRole>> dependencyRoles(
        PlanResolution resolution,
        Set<UUID> requested,
        Set<UUID> included
    ) {
        Map<UUID, Set<DependencyRole>> roles = new LinkedHashMap<>();
        requested.forEach(id -> roles.put(id, new LinkedHashSet<>()));
        resolution
            .models()
            .values()
            .stream()
            .filter(owner -> included.contains(owner.model().id()))
            .forEach(owner -> owner
                .dependencySnapshot()
                .modelInputs()
                .stream()
                .filter(input -> included.contains(input.modelSpecId()))
                .forEach(input -> roles.computeIfAbsent(input.modelSpecId(), ignored -> new LinkedHashSet<>()).add(input.role())));
        return roles;
    }

    private static ModelMaterializationPlanContract.DependencyRole role(
        UUID modelSpecId,
        Set<UUID> requested,
        Map<UUID, Set<DependencyRole>> roles
    ) {
        if (requested.contains(modelSpecId)) return ModelMaterializationPlanContract.DependencyRole.ROOT;
        Set<DependencyRole> usages = roles.getOrDefault(modelSpecId, Set.of());
        if (usages.size() > 1) return ModelMaterializationPlanContract.DependencyRole.MIXED;
        return usages.contains(DependencyRole.DIMENSION)
            ? ModelMaterializationPlanContract.DependencyRole.DIMENSION
            : ModelMaterializationPlanContract.DependencyRole.UPSTREAM;
    }

    private static Map<UUID, Integer> topologyLevels(PlanResolution resolution, Set<UUID> included) {
        Map<UUID, List<UUID>> upstreams = new LinkedHashMap<>();
        resolution
            .models()
            .values()
            .stream()
            .filter(owner -> included.contains(owner.model().id()))
            .forEach(owner -> upstreams.put(
                    owner.model().id(),
                    owner
                        .dependencySnapshot()
                        .modelInputs()
                        .stream()
                        .map(ModelInput::modelSpecId)
                        .filter(included::contains)
                        .distinct()
                        .sorted()
                        .toList()
                ));
        Map<UUID, Integer> result = new HashMap<>();
        included.forEach(id -> topologyLevel(id, upstreams, new HashSet<>(), result));
        return result;
    }

    private static int topologyLevel(
        UUID modelSpecId,
        Map<UUID, List<UUID>> upstreams,
        Set<UUID> path,
        Map<UUID, Integer> memo
    ) {
        Integer cached = memo.get(modelSpecId);
        if (cached != null) return cached;
        if (!path.add(modelSpecId)) return 0;
        int level = 0;
        for (UUID upstream : upstreams.getOrDefault(modelSpecId, List.of())) {
            level = Math.max(level, topologyLevel(upstream, upstreams, path, memo) + 1);
        }
        path.remove(modelSpecId);
        memo.put(modelSpecId, level);
        return level;
    }

    private static Blocker upstreamNotCurrent(Snapshot snapshot, RelationObservation observation) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("revision", snapshot.modelRevision());
        details.put("implementationRevision", snapshot.implementationRevision());
        String observed = "目标环境尚无可用的构建记录";
        if (observation != null) {
            details.put("observedRevision", observation.modelRevision());
            details.put("observedImplementationRevision", observation.implementationRevision());
            observed = "最近记录为设计 r" + observation.modelRevision() + "、加工 r" + observation.implementationRevision()
                + "，未通过当前版本核验";
        }
        return new Blocker("MODEL_MATERIALIZATION_UPSTREAM_NOT_CURRENT", snapshot.modelSpecId(),
            "需要设计 r" + snapshot.modelRevision() + "、加工 r" + snapshot.implementationRevision() + "。"
                + observed + "，请勾选“一并构建未就绪的上游模型”后重新检查", details);
    }

    private static boolean reusable(
        Snapshot snapshot,
        RelationObservation observation,
        String executionTargetKey,
        String adapter
    ) {
        return observation != null && observation.matchesPins(snapshot.modelRevision(), snapshot.modelChecksum(),
            snapshot.implementationRevision(), snapshot.implementationChecksum())
            && Objects.equals(executionTargetKey, observation.executionTargetKey())
            && adapter.equalsIgnoreCase(Objects.toString(observation.adapter(), ""));
    }

    private static String checksum(
        PreviewCommand command,
        List<OrderedEntry> entries,
        List<Blocker> blockers,
        Map<UUID, RelationObservation> observations
    ) {
        StringBuilder canonical = new StringBuilder("materialization-plan-v1\n")
            .append(command.planId()).append('\n')
            .append(command.environment()).append('\n')
            .append(command.strategy()).append('\n');
        command.requestedModelSpecIds().forEach(id -> canonical.append("root\t").append(id).append('\n'));
        entries.forEach(entry -> {
            RelationObservation observation = observations.get(entry.modelSpecId());
            canonical
                .append("entry\t")
                .append(entry.modelSpecId()).append('\t')
                .append(entry.modelRevision()).append('\t')
                .append(entry.modelChecksum()).append('\t')
                .append(entry.implementationRevision()).append('\t')
                .append(entry.implementationChecksum()).append('\t')
                .append(entry.dependencyChecksum()).append('\t')
                .append(entry.dependencyRole()).append('\t')
                .append(entry.topologyLevel()).append('\t')
                .append(entry.action()).append('\t')
                .append(observation == null ? "-" : Objects.toString(observation.relationEvidenceId(), "-"))
                .append('\t')
                .append(observation == null ? "-" : Objects.toString(observation.evidenceChecksum(), "-"))
                .append('\n');
        });
        blockers.forEach(blocker -> canonical
            .append("blocker\t")
            .append(blocker.code()).append('\t')
            .append(Objects.toString(blocker.modelSpecId(), "-")).append('\n'));
        return sha256(canonical.toString());
    }

    private static Preview blocked(PreviewCommand command, Blocker blocker) {
        String checksum = sha256(
            "materialization-plan-v1\n" +
            command.planId() + "\n" +
            command.environment() + "\n" +
            command.strategy() + "\n" +
            blocker.code() + "\n" +
            Objects.toString(blocker.modelSpecId(), "-")
        );
        return new Preview(
            command.planId(),
            command.environment(),
            command.strategy(),
            checksum,
            false,
            command.requestedModelSpecIds(),
            List.of(),
            List.of(blocker)
        );
    }

    private static String sha256(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String requiredTarget(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ModelReleaseCandidateException(
                "MODEL_MATERIALIZATION_TARGET_UNAVAILABLE",
                "The server-owned materialization target is unavailable",
                Kind.UNPROCESSABLE,
                Map.of("field", field)
            );
        }
        return value.trim();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> details(Object details) {
        return details instanceof Map<?, ?> map
            ? (Map<String, Object>) map
            : details == null ? Map.of() : Map.of("evidence", details.toString());
    }

    private static UUID modelId(Object details) {
        if (!(details instanceof Map<?, ?> map)) return null;
        Object value = map.get("modelSpecId");
        if (value instanceof UUID id) return id;
        try {
            return value == null ? null : UUID.fromString(value.toString());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public record ValidatedPlan(Preview preview, List<ScopeEntryCommand> buildEntries) {
        public ValidatedPlan {
            buildEntries = List.copyOf(buildEntries == null ? List.of() : buildEntries);
        }
    }
}
