package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.ResolvedModel;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.GeneratedInput;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CreateCandidateCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.ScopeEntryCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Deploy the selected model structures without scheduling a subsequent data run.
 *
 * <p>ODS preparation and derived-table review precede candidate creation. The worker verifies pinned existing
 * tables in place or recreates explicitly reviewed derived tables in one transaction with their approved views.
 */
@Service
public class ModelStructureBuildService {

    private static final Logger LOG = LoggerFactory.getLogger(ModelStructureBuildService.class);
    private static final String DEFAULT_REASON = "结构部署：不安排数据运行";
    private static final int MAX_MODELS = 100;

    public enum TargetAction {
        /** ODS: created or migrated by the platform, then reused by dbt. */
        PREPARE_ODS,
        /** The table does not exist yet. */
        CREATE,
        /** The table exists but its structure or build record needs review; ordinary structure builds preserve it. */
        REBUILD,
        /** The table exists with the model's columns and keeps its data. */
        KEEP,
        VERIFY_EXISTING,
        /** The existing derived table is explicitly confirmed for drop-and-recreate as an empty structure. */
        RECREATE,
        SKIPPED,
    }

    /** Strategy selects the structure dependency scope. Legacy waitFor requests require a separate data action. */
    public record ExpectedVersion(UUID modelSpecId, int revision, int implementationRevision) {}

    public record StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason, Strategy strategy,
        List<UUID> waitFor, List<OdsPreparationService.Selection> odsSelections, List<ReuseSelection> reuseTargets,
        List<ExpectedVersion> expectedVersions, List<UUID> skippedModelIds, List<RecreateSelection> recreateTargets) {
        public StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason, Strategy strategy,
                List<UUID> waitFor, List<OdsPreparationService.Selection> odsSelections, List<ReuseSelection> reuseTargets,
                List<ExpectedVersion> expectedVersions, List<UUID> skippedModelIds) {
            this(environment, modelSpecIds, reason, strategy, waitFor, odsSelections, reuseTargets, expectedVersions, skippedModelIds, List.of());
        }
        public StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason, Strategy strategy,
                List<UUID> waitFor, List<OdsPreparationService.Selection> odsSelections, List<ReuseSelection> reuseTargets) {
            this(environment, modelSpecIds, reason, strategy, waitFor, odsSelections, reuseTargets, List.of(), List.of(), List.of());
        }
        public StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason, Strategy strategy,
                List<UUID> waitFor, List<OdsPreparationService.Selection> odsSelections) {
            this(environment,modelSpecIds,reason,strategy,waitFor,odsSelections,List.of());
        }
        public StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason, Strategy strategy, List<UUID> waitFor) {
            this(environment,modelSpecIds,reason,strategy,waitFor,List.of());
        }
        public StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason, Strategy strategy) {
            this(environment, modelSpecIds, reason, strategy, null);
        }

        public StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason) {
            this(environment, modelSpecIds, reason, null, null);
        }
    }

    private static TargetView skippedTarget(UUID id, ResolvedModel node, String reason) {
        return new TargetView(id, node == null ? id.toString() : node.model().name(),
            node == null || node.implementation() == null ? null : targetTable(node.implementation()), TargetAction.SKIPPED, reason);
    }

    private static void skipDependents(Map<UUID,String> skipped, Map<UUID,ResolvedModel> graph) {
        int priorSize;
        do {
            priorSize = skipped.size();
            for (var node : graph.values()) {
                if (skipped.containsKey(node.model().id()) || node.dependencySnapshot() == null) continue;
                for (var input : node.dependencySnapshot().modelInputs()) {
                    if (!skipped.containsKey(input.modelSpecId())) continue;
                    var upstream = graph.get(input.modelSpecId());
                    skipped.put(node.model().id(), "等待上游模型：" + (upstream == null ? input.modelSpecId() : upstream.model().name()));
                    break;
                }
            }
        } while (skipped.size() > priorSize);
    }

    private static boolean matches(ExpectedVersion expected, ResolvedModel node) {
        return expected != null && node != null && node.implementation() != null
            && expected.revision() == node.model().revision()
            && expected.implementationRevision() == node.implementation().implementationRevision();
    }

    private static ModelReleaseCandidateException previewChanged(List<UUID> ids) {
        return new ModelReleaseCandidateException("MODEL_BUILD_PREVIEW_VERSION_CHANGED", "设计或加工版本已变化，请核对后再构建",
            Kind.CONFLICT, Map.of("changedModelSpecIds", ids));
    }

    public record ReuseSelection(UUID modelSpecId, String baseline) {}
    public record RecreateSelection(UUID modelSpecId, String baseline, boolean confirmEmptyRebuild, boolean confirmArchiveForView) {
        public RecreateSelection(UUID modelSpecId, String baseline, boolean confirmEmptyRebuild) {
            this(modelSpecId, baseline, confirmEmptyRebuild, false);
        }
    }
    public record TargetView(UUID modelSpecId, String modelName, String targetTable, TargetAction action, String reason,
        ReviewedDownstreamTable reuseTarget, ReviewedDownstreamTable recreateTarget) {
        public TargetView(UUID modelSpecId, String modelName, String targetTable, TargetAction action, String reason,
                ReviewedDownstreamTable reuseTarget) {
            this(modelSpecId, modelName, targetTable, action, reason, reuseTarget, null);
        }
        public TargetView(UUID modelSpecId,String modelName,String targetTable,TargetAction action,String reason) {
            this(modelSpecId,modelName,targetTable,action,reason,null,null);
        }
        public static final String COLUMNS_CHANGED = "COLUMNS_CHANGED";
        public static final String NOT_RECORDED = "NOT_RECORDED";

        public TargetView(UUID modelSpecId, String modelName, String targetTable, TargetAction action) {
            this(modelSpecId, modelName, targetTable, action, action == TargetAction.REBUILD ? COLUMNS_CHANGED : null);
        }
    }

    /** build is null when all targets are kept. waiting remains zero: structure actions never schedule trials. */
    public record StructureBuildResult(CandidateView build, List<TargetView> targets, boolean replayed, int waiting) {
        public StructureBuildResult(CandidateView build, List<TargetView> targets, boolean replayed) {
            this(build, targets, replayed, 0);
        }
    }

    private final ModelReleaseCandidateApplicationService access;
    private final ModelReleaseCandidateRepository repository;
    private final ModelReleaseCandidateService commands;
    private final ModelMaterializationStartService starts;
    private final ModelImplementationDependencyService dependencies;
    private final OdsPreparationService odsPreparation;
    private final OdsTargetSchemaInspector schemas;
    @org.springframework.beans.factory.annotation.Autowired
    private ReviewedDownstreamTableRepository downstreamTables;
    private final ModelPhysicalWriterService writers;
    private com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository observations;
    private com.yuzhi.dts.platform.config.ModelMaterializationProperties materialization;

    /** Lets a table be kept only when a build of this platform recorded it, as the build of its downstreams requires. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void useBuildRecords(
        com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository observations,
        com.yuzhi.dts.platform.config.ModelMaterializationProperties materialization
    ) {
        this.observations = observations;
        this.materialization = materialization;
    }

    public ModelStructureBuildService(
        ModelReleaseCandidateApplicationService access,
        ModelReleaseCandidateRepository repository,
        ModelReleaseCandidateService commands,
        ModelMaterializationStartService starts,
        ModelImplementationDependencyService dependencies,
        OdsPreparationService odsPreparation,
        OdsTargetSchemaInspector schemas, ModelPhysicalWriterService writers
    ) {
        this.access = access;
        this.repository = repository;
        this.commands = commands;
        this.starts = starts;
        this.dependencies = dependencies;
        this.odsPreparation = odsPreparation;
        this.schemas = schemas;
        this.writers = writers;
    }

    @Transactional
    public StructureBuildResult start(
        String tenantId,
        String actorId,
        UUID planId,
        String intentKey,
        StructureBuildCommand command
    ) {
        if (planId == null) throw invalid("planId is required");
        if (command == null || command.environment() == null || command.environment().isBlank()) {
            throw invalid("environment is required");
        }
        if (command.waitFor() != null && !command.waitFor().isEmpty()) {
            throw new ModelReleaseCandidateException("MODEL_STRUCTURE_TRIAL_REQUIRES_EXPLICIT_ACTION",
                "结构部署不安排自动试算；请单独规划并发起数据运行", Kind.BAD_REQUEST);
        }
        List<UUID> requested = command.modelSpecIds() == null ? List.of()
            : command.modelSpecIds().stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (requested.isEmpty()) throw invalid("modelSpecIds are required");
        if (requested.size() > MAX_MODELS) throw invalid("At most " + MAX_MODELS + " models can be built at once");
        String intent = intentKey == null ? "" : intentKey.trim();
        if (intent.isEmpty() || intent.length() > 128) {
            throw invalid("Idempotency-Key is required and must not exceed 128 characters");
        }
        String reason = command.reason() == null || command.reason().isBlank() ? DEFAULT_REASON : command.reason().trim();
        access.requireMaintainer(tenantId, actorId, planId);

        String createKey = key(intent, "create");
        CandidateView replay = repository.findByIdempotencyKey(tenantId, createKey).orElse(null);
        if (replay != null) {
            if (!replay.planId().equals(planId) || !replay.origin().structureBuild()) {
                throw new ModelReleaseCandidateException("MODEL_IDEMPOTENCY_KEY_REUSED",
                    "The idempotency key was used for another request", Kind.CONFLICT);
            }
            return new StructureBuildResult(replay, List.of(), true);
        }

        Map<UUID, ExpectedVersion> expected = new LinkedHashMap<>();
        if (command.expectedVersions() == null) throw invalid("请先检查模型版本");
        for (var version : command.expectedVersions()) {
            if (version == null || version.modelSpecId() == null || expected.putIfAbsent(version.modelSpecId(), version) != null)
                throw invalid("预检模型版本无效或重复");
        }
        var explicitSkips = command.skippedModelIds() == null ? List.<UUID>of() : command.skippedModelIds();
        List<UUID> selectedIds = requested.stream().filter(id -> !explicitSkips.contains(id)).toList();
        var selectedVersions = repository.structureVersions(tenantId, planId, selectedIds, false);
        var changedSelections = selectedIds.stream()
            .filter(id -> !expected.containsKey(id) || !expected.get(id).equals(selectedVersions.get(id))).toList();
        if (explicitSkips.isEmpty() && !changedSelections.isEmpty()) throw previewChanged(changedSelections);

        if (selectedIds.isEmpty()) {
            if (!requested.containsAll(explicitSkips)) throw invalid("跳过的模型不在本次构建范围内");
            return new StructureBuildResult(null, requested.stream().map(id -> skippedTarget(id, null, "用户选择本次跳过")).toList(), false);
        }
        var resolution = dependencies.resolvePlan(tenantId, planId, selectedIds);
        List<ResolvedModel> models = new ArrayList<>();
        var plan = access.previewMaterializationPlan(tenantId, actorId, planId,
            new ModelMaterializationPlanContract.PreviewCommand(planId, command.environment(), selectedIds, command.strategy(), true));
        Set<UUID> structureIds = new java.util.TreeSet<>(requested);
        if (command.strategy() == Strategy.WITH_MISSING_UPSTREAMS) {
            plan.orderedEntries().stream().filter(entry -> entry.action() == ModelMaterializationPlanContract.Action.BUILD)
                .map(ModelMaterializationPlanContract.OrderedEntry::modelSpecId).forEach(structureIds::add);
        }
        if (structureIds.size() > MAX_MODELS) throw invalid("At most " + MAX_MODELS + " models, including upstreams, can be built at once");
        Map<UUID,String> skipped = new LinkedHashMap<>();
        for (UUID id : explicitSkips) {
            if (!structureIds.contains(id)) throw invalid("跳过的模型不在本次构建范围内");
            skipped.put(id, "用户选择本次跳过");
        }
        skipDependents(skipped, resolution.models());
        var changedActive = changedSelections.stream().filter(id -> !skipped.containsKey(id)).toList();
        if (!changedActive.isEmpty()) throw previewChanged(changedActive);
        for (UUID id : structureIds) {
            if (skipped.containsKey(id)) continue;
            ResolvedModel model = resolution.models().get(id);
            if (model == null || model.implementation() == null) {
                throw new ModelReleaseCandidateException("MODEL_IMPLEMENTATION_CURRENT_REQUIRED",
                    "A selected model has no current implementation", Kind.UNPROCESSABLE, Map.of("modelSpecId", id));
            }
            models.add(model);
        }

        Map<UUID, OdsPreparationService.Preparation> ods = odsPreparation.preview(tenantId, command.environment().trim(), models).stream()
            .filter(item -> structureIds.contains(item.modelSpecId()))
            .collect(Collectors.toMap(OdsPreparationService.Preparation::modelSpecId, item -> item, (a, b) -> a, LinkedHashMap::new));
        var decisions = command.odsSelections() == null ? List.<OdsPreparationService.Selection>of() : command.odsSelections();
        var selected = new java.util.HashSet<UUID>();
        var reviewed = new java.util.HashSet<UUID>();
        for (var decision : decisions) {
            if (decision != null && skipped.containsKey(decision.modelSpecId())) continue;
            if (decision == null || !reviewed.add(decision.modelSpecId()) || !ods.containsKey(decision.modelSpecId()))
                throw invalid("目标表选择无效或重复");
            var item=ods.get(decision.modelSpecId());
            if (item.review()==null || !item.review().baseline().equals(decision.baseline()))
                throw new ModelReleaseCandidateException("ODS_SCHEMA_PREVIEW_STALE",item.tableName()+" 的预检已过期",
                    Kind.CONFLICT,Map.of("modelSpecId",item.modelSpecId(),"tableName",item.tableName()));
            if (decision.decision()!=null) {
                ods.put(item.modelSpecId(),item.select(decision));
                selected.add(item.modelSpecId());
            }
        }
        Map<String,OdsPreparationService.Preparation> maintainers = new LinkedHashMap<>();
        for (var item : ods.values()) {
            if (item.review() == null || item.review().decision() == null
                    || item.review().decision() == OdsPreparationService.TableDecision.OBSERVE) continue;
            if (maintainers.putIfAbsent(item.targetRelation(),item) != null) throw invalid("每张表只能选择一个结构维护方");
        }
        for (var entry : ods.entrySet()) {
            var item = entry.getValue();
            var owner = maintainers.get(item.targetRelation());
            if (item.review() != null && !reviewed.contains(entry.getKey()))
                throw new ModelReleaseCandidateException("ODS_SCHEMA_PREVIEW_STALE", item.tableName() + " 需要重新核对", Kind.CONFLICT);
            if (owner == null && item.review() != null && item.review().explicitChoiceRequired()
                    && item.review().decision() == null) {
                throw new ModelReleaseCandidateException("ODS_TABLE_SELECTION_REQUIRED",
                        "请为 " + item.tableName() + " 选择处理方式", Kind.CONFLICT);
            }
            if (owner == null || item.modelSpecId().equals(owner.modelSpecId())) continue;
            var columns = Set.of(OdsPreparationService.TableDecision.REPLACE,OdsPreparationService.TableDecision.CREATE).contains(owner.review().decision())
                    ? owner.declaredColumns() : owner.actualColumns();
            if (owner.review().decision() == OdsPreparationService.TableDecision.MIGRATE) {
                var projected = new LinkedHashMap<String,OdsSchemaDiff.Column>();
                owner.actualColumns().forEach(column -> projected.put(column.name(), column));
                owner.declaredColumns().forEach(column -> projected.put(column.name(), column));
                columns = List.copyOf(projected.values());
            }
            var compatible = OdsSchemaDiff.plan(item.declaredColumns(),
                    new OdsSchemaDiff.Table(true,"TABLE",owner.objectId(),columns,List.of()),true);
            if (compatible.action() != OdsSchemaDiff.Action.REUSE) {
                skipped.put(entry.getKey(),"与所选结构不兼容：" + (compatible.blockers().isEmpty()
                        ? compatible.changes().stream().map(OdsSchemaDiff.Change::field).collect(Collectors.joining("、"))
                        : String.join("、",compatible.blockers())));
            } else {
                entry.setValue(item.observeAfter(owner));
                selected.add(entry.getKey());
            }
        }
        skipDependents(skipped, resolution.models());
        List<ModelMaterializationPlanContract.Blocker> problems = plan.blockers().stream()
                .filter(blocker -> !skipped.containsKey(blocker.modelSpecId()))
                .filter(blocker -> !"ODS_UPSTREAM_DATA_NOT_READY".equals(blocker.code()))
                .filter(blocker -> !selected.contains(blocker.modelSpecId()) || !reviewedBlocker(blocker.code()))
                .toList();
        if (!problems.isEmpty()) {
            var first = problems.getFirst();
            var node = first.modelSpecId() == null ? null : resolution.models().get(first.modelSpecId());
            String message = (node == null ? "" : node.model().name() + "：") + ModelCheckService.message(first);
            // The workbench displays server messages up to 500 characters. Keep every blocker in the response data.
            message = message.replaceAll("\\p{Cntrl}+", " ");
            if (message.length() > 420) message = message.substring(0, 420) + "…";
            if (problems.size() > 1) message += "。另有 " + (problems.size() - 1) + " 项，请查看模型检查结果";
            throw new ModelReleaseCandidateException(ModelMaterializationPlanService.BLOCKED_ERROR_CODE, message,
                Kind.UNPROCESSABLE, Map.of("blockers", problems, "blockerCodes", problems.stream()
                    .map(ModelMaterializationPlanContract.Blocker::code).toList()));
        }
        for (var item : ods.values()) {
            if (!skipped.containsKey(item.modelSpecId()) && !item.blockers().isEmpty()) {
                throw new ModelReleaseCandidateException("ODS_PREPARATION_BLOCKED",
                    "ODS 目标表需要先处理：" + String.join("、", item.blockers()), Kind.UNPROCESSABLE,
                    Map.of("modelSpecId", item.modelSpecId(), "target", item.tableName()));
            }
        }

        List<TargetView> targets = new ArrayList<>(inspectTargets(tenantId, command.environment().trim(),
                models.stream().filter(node -> !skipped.containsKey(node.model().id())).toList(), ods, plan.orderedEntries()));
        for (UUID id : structureIds) {
            if (skipped.containsKey(id)) targets.add(skippedTarget(id, resolution.models().get(id), skipped.get(id)));
        }
        var confirmed = new LinkedHashMap<UUID,String>();
        for (var choice : command.reuseTargets() == null ? List.<ReuseSelection>of() : command.reuseTargets()) {
            if (choice != null && skipped.containsKey(choice.modelSpecId())) continue;
            if (choice == null || choice.baseline() == null || confirmed.putIfAbsent(choice.modelSpecId(),choice.baseline()) != null)
                throw invalid("旧表复用选择无效或重复");
        }
        var confirmedRecreate = new LinkedHashMap<UUID, RecreateSelection>();
        for (var choice : command.recreateTargets() == null ? List.<RecreateSelection>of() : command.recreateTargets()) {
            if (choice != null && skipped.containsKey(choice.modelSpecId())) continue;
            if (choice == null || choice.modelSpecId() == null || choice.baseline() == null
                || confirmedRecreate.putIfAbsent(choice.modelSpecId(), choice) != null)
                throw invalid("旧表重建选择无效或重复");
            if (confirmed.containsKey(choice.modelSpecId()))
                throw invalid("同一目标表不能同时选择复用和重建");
            if (choice.confirmEmptyRebuild() == choice.confirmArchiveForView()) {
                throw new ModelReleaseCandidateException("MODEL_TABLE_RECREATE_CONFIRMATION_REQUIRED",
                    "请刷新构建页面并逐表确认对应的处理方式", Kind.CONFLICT,
                    Map.of("modelSpecId", choice.modelSpecId()));
            }
        }
        targets.replaceAll(target -> {
            String baseline = confirmed.remove(target.modelSpecId());
            if (baseline != null) {
                if (target.reuseTarget() == null || !baseline.equals(target.reuseTarget().baseline()))
                    throw new ModelReleaseCandidateException("MODEL_TABLE_REUSE_STALE",target.targetTable() + " 已变化，请重新核对旧表",Kind.CONFLICT);
                return new TargetView(target.modelSpecId(),target.modelName(),target.targetTable(),TargetAction.VERIFY_EXISTING,null,target.reuseTarget());
            }
            var choice = confirmedRecreate.remove(target.modelSpecId());
            if (choice != null) {
                if (target.recreateTarget() == null || !choice.baseline().equals(target.recreateTarget().baseline())
                        || choice.confirmArchiveForView() != target.recreateTarget().archiveForView())
                    throw new ModelReleaseCandidateException("MODEL_TABLE_REUSE_STALE", target.targetTable() + " 已变化，请重新核对旧表", Kind.CONFLICT);
                return new TargetView(target.modelSpecId(), target.modelName(), target.targetTable(), TargetAction.RECREATE, null, null,
                    target.recreateTarget());
            }
            return target;
        });
        if (!confirmed.isEmpty() || !confirmedRecreate.isEmpty()) throw invalid("已确认的旧表不在本次可构建范围内");
        List<TargetView> unsafe = targets.stream().filter(target -> target.action() == TargetAction.REBUILD).toList();
        if (!unsafe.isEmpty()) {
            throw new ModelReleaseCandidateException("MODEL_STRUCTURE_REBUILD_REQUIRES_REVIEW",
                "已保留现有表及数据，请先核对以下目标表的结构与归属后再构建：" +
                    unsafe.stream().map(TargetView::targetTable).collect(Collectors.joining("、")),
                Kind.CONFLICT, Map.of("targets", unsafe));
        }

        // ODS tables are always included: dbt only reuses them, which records the verified relation that downstream
        // structure builds reference. KEEP tables are left alone and referenced as they are.
        // Inspect warehouse tables before taking the plan row lock shared with design saves.
        repository.lockPlanForCandidate(tenantId, planId);
        CandidateView concurrent = repository.findByIdempotencyKey(tenantId, createKey).orElse(null);
        if (concurrent != null) {
            if (!concurrent.planId().equals(planId) || !concurrent.origin().structureBuild())
                throw new ModelReleaseCandidateException("MODEL_IDEMPOTENCY_KEY_REUSED", "构建请求标识已被使用", Kind.CONFLICT);
            return new StructureBuildResult(concurrent, List.of(), true);
        }
        List<UUID> active = structureIds.stream().filter(id -> !skipped.containsKey(id)).toList();
        var latest = repository.structureVersions(tenantId, planId, active, true);
        Set<UUID> changed = new LinkedHashSet<>();
        for (UUID id : structureIds) {
            if (skipped.containsKey(id)) continue;
            var current = latest.get(id);
            var inspected = resolution.models().get(id);
            var pin = expected.get(id);
            if (pin == null || !pin.equals(current) || !matches(pin, inspected)) changed.add(id);
        }
        if (!changed.isEmpty()) throw previewChanged(List.copyOf(changed));
        List<UUID> build = targets.stream().filter(target -> target.action() != TargetAction.KEEP && target.action() != TargetAction.SKIPPED)
            .map(TargetView::modelSpecId).sorted().toList();
        if (build.isEmpty()) {
            LOG.info("event=model_structure_build_skipped plan={} models={}", planId, requested.size());
            return new StructureBuildResult(null, List.copyOf(targets), false);
        }
        List<ScopeEntryCommand> entries = new ArrayList<>();
        for (int index = 0; index < build.size(); index++) {
            entries.add(new ScopeEntryCommand(build.get(index), index, "structure build"));
        }
        CommandResult draft = commands.createStructureBuild(
            tenantId, actorId, new CreateCandidateCommand(planId, command.environment(), entries, createKey, reason)
        );
        for (var target : targets) {
            if (target.action() == TargetAction.VERIFY_EXISTING)
                downstreamTables.confirm(tenantId,draft.candidate().id(),target.modelSpecId(),target.reuseTarget());
            else if (target.action() == TargetAction.RECREATE)
                downstreamTables.confirm(tenantId, draft.candidate().id(), target.modelSpecId(), target.recreateTarget());
        }
        List<OdsPreparationService.Preparation> approvals = ods.values().stream()
            .filter(item -> build.contains(item.modelSpecId())).toList();
        if (!approvals.isEmpty()) odsPreparation.approve(tenantId, draft.candidate().id(), approvals, actorId);
        var started = starts.startWithBuild(
            tenantId, actorId, draft.candidate().id(), draft.candidate().version(), key(intent, "start"), reason
        );
        LOG.info("event=model_structure_build_started plan={} candidate={} models={} kept={}", planId,
            draft.candidate().id(), build.size(), requested.size() - build.size());
        return new StructureBuildResult(started.command().candidate(), List.copyOf(targets), false);
    }

    static boolean reviewedBlocker(String code) {
        return Set.of("ODS_TARGET_OWNERSHIP_REQUIRED","ODS_TARGET_ALREADY_OWNED","ODS_TARGET_DUPLICATE","ODS_TABLE_SELECTION_REQUIRED").contains(code)
                || code.startsWith("ODS_COLUMN_TYPE_DIFFERENCE:") || code.startsWith("ODS_EXTRA_COLUMN:");
    }

    public List<TargetView> inspectTargets(String tenantId, String environment, List<ResolvedModel> models,
        Map<UUID, OdsPreparationService.Preparation> ods, List<ModelMaterializationPlanContract.OrderedEntry> entries) {
        var currentEvidence = entries.stream().filter(entry -> entry.relationEvidenceId() != null)
            .collect(Collectors.toMap(ModelMaterializationPlanContract.OrderedEntry::modelSpecId,
                ModelMaterializationPlanContract.OrderedEntry::relationEvidenceId));
        Set<String> selectedViews = models.stream().filter(node -> "view".equalsIgnoreCase(node.implementation().materialization()))
            .map(node -> targetTable(node.implementation())).collect(Collectors.toSet());
        Map<UUID, String> targetTables = new LinkedHashMap<>();
        for (ResolvedModel model : models) {
            if (!ods.containsKey(model.model().id())) targetTables.put(model.model().id(), targetTable(model.implementation()));
        }
        Map<String, OdsTargetSchemaInspector.Observation> observed = schemas.inspect(List.copyOf(new LinkedHashSet<>(targetTables.values())));
        Map<UUID, PhysicalRelationObservationRepository.PhysicalIdentity> recorded = tenantId == null || environment == null || observations == null || materialization == null
            ? Map.of()
            : observations.latestIdentities(tenantId, environment, materialization.getExecutionTargetKey(), targetTables.keySet());

        var conversions = selectedViews.stream().filter(name -> observed.containsKey(name)
            && "TABLE".equals(observed.get(name).structure().kind())).toList();
        var owners = conversions.isEmpty() ? Map.<String, ModelPhysicalWriterService.Owners>of() : writers.preview(conversions);
        List<TargetView> targets = new ArrayList<>();
        for (ResolvedModel model : models) {
            UUID id = model.model().id();
            OdsPreparationService.Preparation odsItem = ods.get(id);
            if (odsItem != null) {
                targets.add(new TargetView(id, model.model().name(), odsItem.tableName(), TargetAction.PREPARE_ODS));
                continue;
            }
            String table = targetTables.get(id);
            OdsTargetSchemaInspector.Observation observation = observed.get(table);
            TargetAction action;
            if (observation == null) throw new ModelReleaseCandidateException("MODEL_STRUCTURE_OBSERVATION_UNAVAILABLE",
                "未取得目标表的结构观测，请重新检查目标，不能按表不存在继续构建", Kind.UNPROCESSABLE);
            if (!observation.structure().exists()) {
                action = TargetAction.CREATE;
            } else {
                Map<String, OdsSchemaDiff.Column> existing = observation.structure().columns().stream().collect(
                    Collectors.toMap(column -> column.name().toLowerCase(java.util.Locale.ROOT), column -> column));
                Set<String> declared = model.model().fields().stream()
                    .map(field -> field.name().toLowerCase(java.util.Locale.ROOT)).collect(Collectors.toSet());
                String kind = "view".equalsIgnoreCase(model.implementation().materialization()) ? "v" : "TABLE";
                // dts_structure_table/view create SQL-built relations with CREATE ... AS, so their types follow the SQL.
                boolean sqlBuilt = !ModelSchemaOnlySupport.isSchemaOnly(model.implementation());
                boolean matches = kind.equals(observation.structure().kind()) && existing.keySet().equals(declared) &&
                    model.model().fields().stream().allMatch(field -> {
                        String actualType = existing.get(field.name().toLowerCase(java.util.Locale.ROOT)).dataType();
                        return sqlBuilt ? ModelFieldPhysicalTypeContract.sqlDefinedTypeMatches(field.dataType(), actualType)
                            : ModelFieldPhysicalTypeContract.postgresTypesMatch(field.dataType(), actualType);
                    });
                var identity = recorded.get(id);
                boolean derivedLayer = model.model().layer() != null
                        && Set.of(ModelSpecContract.Layer.DWD,ModelSpecContract.Layer.DWS,ModelSpecContract.Layer.ADS).contains(model.model().layer());
                if ("v".equals(kind) && "TABLE".equals(observation.structure().kind())) {
                    var physical = observation.structure();
                    String reason = "目标是视图，数仓中已有同名普通表";
                    ReviewedDownstreamTable archive = null;
                    var owner = owners.get(table);
                    if (!derivedLayer || (owner != null && owner.occupiedByOther(id))) {
                        reason += "，当前模型不能接管该表";
                    } else if (!physical.dependencies().isEmpty()) {
                        reason += "，已有依赖：" + String.join("、", physical.dependencies());
                    } else if (physical.objectId() != null && observation.dataSourceId() != null && observation.columnSignature() != null) {
                        archive = new ReviewedDownstreamTable(observation.dataSourceId(), observation.database(), observation.schema(), table,
                            physical.objectId(), observation.columnSignature(), observation.fingerprint() + "." + model.model().checksum() + "."
                                + model.implementation().implementationChecksum() + ".archive-view", ReviewedDownstreamTable.MODE_ARCHIVE_FOR_VIEW, List.of());
                    }
                    targets.add(new TargetView(id, model.model().name(), table, TargetAction.REBUILD, reason, null, archive));
                    continue;
                }
                // Older receipts identify the relation by name but still require explicit confirmation of its current object.
                boolean legacyIdentityAtObservedTarget = identity != null && identity.verified() && identity.exists()
                        && identity.dataSourceId() == null && identity.objectId() == null
                        && StringUtils.hasText(identity.database()) && identity.database().equals(observation.database())
                        && StringUtils.hasText(identity.schema()) && identity.schema().equals(observation.schema())
                        && StringUtils.hasText(identity.identifier()) && identity.identifier().equals(observation.table());
                boolean canConfirmExisting = "TABLE".equals(kind) && derivedLayer
                        && (identity == null || legacyIdentityAtObservedTarget);
                boolean canRecreateExisting = "TABLE".equals(kind) && "TABLE".equals(observation.structure().kind()) && derivedLayer
                        && observation.dataSourceId() != null && observation.columnSignature() != null;
                if (matches && canConfirmExisting) {
                    var physicalNames = observation.structure().columns().stream().map(OdsSchemaDiff.Column::name).collect(Collectors.toSet());
                    matches = physicalNames.equals(declared);
                }
                if (matches && canConfirmExisting && ModelSchemaOnlySupport.isSchemaOnly(model.implementation())) {
                    matches = model.model().fields().stream().allMatch(field -> {
                        var actual = existing.get(field.name().toLowerCase(java.util.Locale.ROOT));
                        return (field.nullable() == null || actual.nullable() == field.nullable())
                                && actual.primaryKey() == (field.role() == ModelSpecContract.FieldRole.KEY);
                    });
                }
                List<String> views = new ArrayList<>();
                Set<String> blockingObjects = new LinkedHashSet<>();
                if (canRecreateExisting) {
                    inspectViewDependencies(observation, observed, selectedViews, new java.util.HashSet<>(), views, blockingObjects);
                }
                String blockedReason = blockingObjects.isEmpty() ? null
                    : "重建受依赖对象阻挡（" + blockingObjects.stream().map(ModelStructureBuildService::displayDependency)
                        .collect(Collectors.joining("、")) + "），请将依赖视图一并勾选后重建";
                var recreate = canRecreateExisting && blockedReason == null
                        ? new ReviewedDownstreamTable(observation.dataSourceId(), observation.database(), observation.schema(), table,
                                observation.structure().objectId(), observation.columnSignature(), observation.fingerprint() + "."
                                + model.model().checksum() + "." + model.implementation().implementationChecksum() + ".recreate",
                                ReviewedDownstreamTable.MODE_RECREATE, views)
                        : null;
                if (!matches) {
                    if ("v".equals(kind) && "v".equals(observation.structure().kind())) {
                        // A view holds no data: replacing a view whose columns changed keeps everything safe.
                        targets.add(new TargetView(id, model.model().name(), table, TargetAction.CREATE));
                        continue;
                    }
                    targets.add(new TargetView(id, model.model().name(), table, TargetAction.REBUILD, Objects.requireNonNullElse(blockedReason, TargetView.COLUMNS_CHANGED), null, recreate));
                    continue;
                }
                if ("v".equals(kind) && observation.legacyEmptyView()) {
                    targets.add(new TargetView(id, model.model().name(), table, TargetAction.CREATE, "更新旧视图定义"));
                    continue;
                }
                if (identity == null || !identity.matches(observation)) {
                    if ("v".equals(kind)) {
                        // A view holds no data: replacing an unrecorded view with the same columns keeps everything.
                        targets.add(new TargetView(id, model.model().name(), table, TargetAction.CREATE));
                        continue;
                    }
                    var reuse = canConfirmExisting && observation.dataSourceId() != null && observation.structure().objectId() != null
                            && observation.columnSignature() != null
                            ? new ReviewedDownstreamTable(observation.dataSourceId(),observation.database(),observation.schema(),table,
                                    observation.structure().objectId(),observation.columnSignature(),observation.fingerprint() + "." +
                                    model.model().checksum() + "." + model.implementation().implementationChecksum()) : null;
                    targets.add(new TargetView(id, model.model().name(), table, TargetAction.REBUILD, Objects.requireNonNullElse(blockedReason, TargetView.NOT_RECORDED), reuse, recreate));
                    continue;
                }
                if (!identity.observationId().equals(currentEvidence.get(id))) {
                    if ("TABLE".equals(kind) && observation.dataSourceId() != null && observation.columnSignature() != null) {
                        var verified = new ReviewedDownstreamTable(observation.dataSourceId(), observation.database(),
                            observation.schema(), table, observation.structure().objectId(), observation.columnSignature(),
                            observation.fingerprint() + "." + model.model().checksum() + "." + model.implementation().implementationChecksum());
                        targets.add(new TargetView(id, model.model().name(), table, TargetAction.VERIFY_EXISTING, null, verified));
                        continue;
                    }
                    if ("v".equals(kind)) {
                        targets.add(new TargetView(id, model.model().name(), table, TargetAction.CREATE));
                        continue;
                    }
                    // An owned table without a verifiable signature cannot supply new revision evidence.
                    targets.add(new TargetView(id, model.model().name(), table, TargetAction.REBUILD, TargetView.NOT_RECORDED));
                    continue;
                }
                action = TargetAction.KEEP;
            }
            targets.add(new TargetView(id, model.model().name(), table, action));
        }
        targets.sort(Comparator.comparing(TargetView::modelName, Comparator.nullsLast(String::compareTo)));
        return targets;
    }

    /** Only direct readers need rebinding. Their readers keep the same view OID and must also be in scope. */
    private static void inspectViewDependencies(OdsTargetSchemaInspector.Observation target,
        Map<String, OdsTargetSchemaInspector.Observation> observed, Set<String> selectedViews, Set<String> visited,
        List<String> directViews, Set<String> blockers) {
        if (!visited.add(target.table())) return;
        for (String dependency : target.structure().dependencies()) {
            int separator = dependency.indexOf(':');
            String relation = dependency.substring(separator + 1);
            String prefix = target.schema() + ".";
            if (!(dependency.startsWith(OdsSchemaDiff.REBUILDABLE_VIEW) || dependency.startsWith("VIEW_IN_USE:"))
                    || !relation.startsWith(prefix) || !selectedViews.contains(relation.substring(prefix.length()))) {
                blockers.add(dependency);
                continue;
            }
            var view = observed.get(relation.substring(prefix.length()));
            if (view == null || !"v".equals(view.structure().kind())) {
                blockers.add(dependency);
                continue;
            }
            if (directViews != null) directViews.add(relation);
            inspectViewDependencies(view, observed, selectedViews, visited, null, blockers);
        }
    }

    private static String displayDependency(String dependency) {
        if (dependency == null) return "";
        int separator = dependency.indexOf(':');
        return separator >= 0 && separator + 1 < dependency.length()
            ? dependency.substring(separator + 1)
            : dependency;
    }

    /** Same rule as the build snapshot: the visual target name wins when present, then settings, then the dbt name. */
    static String targetTable(ImplementationView implementation) {
        return targetTable(implementation.modelSpecId(), implementation.inputs(), implementation.settings(), implementation.dbtUniqueId());
    }

    static String targetTable(UUID model, List<ModelLifecycleContract.ImplementationInput> inputs, Map<String,Object> settingsMap, String dbtUniqueId) {
        String configured = text(settingsMap == null ? null : settingsMap.get("targetPhysicalName"));
        String visual = "";
        if (inputs != null) {
            for (var input : inputs) {
                if (input instanceof GeneratedInput generated && generated.config() != null &&
                    generated.config().get("visualImplementation") instanceof Map<?, ?> visualImplementation &&
                    visualImplementation.get("settings") instanceof Map<?, ?> settings) {
                    String name = text(settings.get("targetPhysicalName"));
                    if (!name.isEmpty()) visual = name;
                }
            }
        }
        if (!visual.isEmpty()) return visual;
        if (!configured.isEmpty()) return configured;
        String uniqueId = dbtUniqueId == null ? "" : dbtUniqueId;
        int dot = uniqueId.lastIndexOf('.');
        String name = dot < 0 ? uniqueId : uniqueId.substring(dot + 1);
        if (name.isEmpty()) {
            throw new ModelReleaseCandidateException("MODEL_IMPLEMENTATION_SNAPSHOT_INVALID",
                "The model has no target table name", Kind.UNPROCESSABLE, Map.of("modelSpecId", model));
        }
        return name;
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    static String key(String intent, String step) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(intent.getBytes(StandardCharsets.UTF_8));
            return "structure-build:" + step + ":" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static ModelReleaseCandidateException invalid(String message) {
        return new ModelReleaseCandidateException("MODEL_STRUCTURE_BUILD_REQUEST_INVALID", message, Kind.BAD_REQUEST);
    }
}
