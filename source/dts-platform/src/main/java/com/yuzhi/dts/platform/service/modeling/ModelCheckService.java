package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.etl.PlatformDbtMacros;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.PlanResolution;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.ResolvedModel;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Blocker;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Preview;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.PreviewCommand;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.ExpectedVersion;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.TargetAction;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.TargetView;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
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

/**
 * Stage 3 of the modeling flow: one request that checks everything the platform can check without reading business
 * data, and lists the problems per model.
 *
 * <p>It compiles the selected models, computes the dependency plan (which also checks the SQL text and the ODS table
 * structure) and compares the other target tables with the warehouse. Every problem says what has to happen next:
 * change the model, deal with the target table, wait for ODS data, or complete it before publishing. Only the first
 * two stop a build. Classification is optional and never listed: a missing level falls back to the platform default.
 */
@Service
public class ModelCheckService {

    private static final Logger LOG = LoggerFactory.getLogger(ModelCheckService.class);
    private static final int MAX_MODELS = 100;

    public enum IssueCategory {
        /** The model's definition or processing must change. Stops the build. */
        MODEL_CHANGE,
        /** The target table must be dealt with first. Stops the build. */
        TARGET,
        /** ODS has no data yet; the tables can still be built and the trial follows automatically. */
        WAIT_DATA,
        /** Needed for publishing only; the build can go ahead. */
        BEFORE_PUBLISH,
    }

    public record Issue(IssueCategory category, String code, String message, boolean blocking) {}

    public record ModelCheck(
        UUID modelSpecId,
        String modelName,
        int revision,
        int implementationRevision,
        String targetTable,
        TargetAction targetAction,
        List<Issue> issues,
        ReviewedDownstreamTable reuseTarget,
        List<UUID> upstreamModelIds,
        ReviewedDownstreamTable recreateTarget
    ) {
        public ModelCheck(
            UUID modelSpecId,
            String modelName,
            int revision,
            int implementationRevision,
            String targetTable,
            TargetAction targetAction,
            List<Issue> issues,
            ReviewedDownstreamTable reuseTarget,
            List<UUID> upstreamModelIds
        ) {
            this(modelSpecId, modelName, revision, implementationRevision, targetTable, targetAction, issues, reuseTarget, upstreamModelIds, null);
        }
    }

    /**
     * {@code canBuild}: no problem stops a build (waiting for data does not). {@code checksum} changes whenever the
     * models, the plan, the target tables or the problems change.
     */
    public record CheckResult(
        String checksum,
        Instant checkedAt,
        boolean canBuild,
        boolean waitingForData,
        Map<IssueCategory, Long> counts,
        List<ModelCheck> models,
        List<Issue> general,
        Preview plan
    ) {}

    public record CheckCommand(String environment, List<UUID> modelSpecIds, Strategy strategy) {}

    private final ModelReleaseCandidateApplicationService candidates;
    private final ModelImplementationDependencyService dependencies;
    private final ModelLifecycleService lifecycle;
    private final ModelStructureBuildService structures;
    private final Clock clock;
    private ModelDownstreamImpactInspector downstreamImpacts;
    private DbtScopedProjectService scopedProjects;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void useDownstreamImpacts(ModelDownstreamImpactInspector downstreamImpacts) {
        this.downstreamImpacts = downstreamImpacts;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void useScopedProjects(DbtScopedProjectService scopedProjects) {
        this.scopedProjects = scopedProjects;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ModelCheckService(
        ModelReleaseCandidateApplicationService candidates,
        ModelImplementationDependencyService dependencies,
        ModelLifecycleService lifecycle,
        ModelStructureBuildService structures
    ) {
        this(candidates, dependencies, lifecycle, structures, Clock.systemUTC());
    }

    ModelCheckService(
        ModelReleaseCandidateApplicationService candidates,
        ModelImplementationDependencyService dependencies,
        ModelLifecycleService lifecycle,
        ModelStructureBuildService structures,
        Clock clock
    ) {
        this.candidates = candidates;
        this.dependencies = dependencies;
        this.lifecycle = lifecycle;
        this.structures = structures;
        this.clock = clock;
    }

    /** Not one transaction: each compile commits on its own, so one model that fails to compile never undoes another. */
    public CheckResult check(String tenantId, String actorId, UUID planId, CheckCommand command) {
        if (planId == null) throw invalid("planId is required");
        if (command == null || command.environment() == null || command.environment().isBlank()) {
            throw invalid("environment is required");
        }
        List<UUID> requested = command.modelSpecIds() == null ? List.of()
            : command.modelSpecIds().stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (requested.isEmpty()) throw invalid("modelSpecIds are required");
        if (requested.size() > MAX_MODELS) throw invalid("At most " + MAX_MODELS + " models can be checked at once");
        String environment = command.environment().trim();
        Strategy strategy = command.strategy() == null ? Strategy.CURRENT_ONLY : command.strategy();
        candidates.requireMaintainer(tenantId, actorId, planId);

        PlanResolution resolution = dependencies.resolvePlan(tenantId, planId, requested);
        Map<UUID, List<Issue>> issues = new LinkedHashMap<>();
        List<Issue> general = new ArrayList<>();
        List<ResolvedModel> models = new ArrayList<>();
        for (UUID id : requested) {
            issues.put(id, new ArrayList<>());
            ResolvedModel node = resolution.models().get(id);
            if (node == null) {
                issues.get(id).add(issue(IssueCategory.MODEL_CHANGE, "MODEL_NOT_IN_PLAN", "模型不在当前方案中，请刷新后重新选择"));
                continue;
            }
            if (node.implementation() == null) {
                issues.get(id).add(issue(IssueCategory.MODEL_CHANGE, "MODEL_IMPLEMENTATION_REQUIRED", "还没有保存加工配置"));
                continue;
            }
            models.add(node);
            compile(tenantId, actorId, node, issues.get(id));
        }

        Preview plan = candidates.previewMaterializationPlan(tenantId, actorId, planId,
            new PreviewCommand(planId, environment, requested, strategy, true));
        List<ResolvedModel> targetModels = new ArrayList<>(models);
        if (strategy == Strategy.WITH_MISSING_UPSTREAMS) {
            Set<UUID> inspected = new LinkedHashSet<>(requested);
            for (var entry : plan.orderedEntries()) {
                if (entry.action() == ModelMaterializationPlanContract.Action.BUILD && inspected.add(entry.modelSpecId())) {
                    issues.put(entry.modelSpecId(), new ArrayList<>());
                    targetModels.add(resolution.models().get(entry.modelSpecId()));
                }
            }
        }
        List<Blocker> upstreamBlockers = new ArrayList<>();
        for (Blocker blocker : plan.blockers() == null ? List.<Blocker>of() : plan.blockers()) {
            var review = plan.odsPreparation().stream().filter(p -> p.modelSpecId().equals(blocker.modelSpecId()))
                    .map(OdsPreparationService.Preparation::review).filter(Objects::nonNull).findFirst();
            if (ModelStructureBuildService.reviewedBlocker(blocker.code()) && review.isPresent()
                    && review.orElseThrow().defaultDecision()!=null) continue;
            Issue issue = new Issue(category(blocker.code()), blocker.code(), message(blocker), !waits(blocker.code()));
            List<Issue> target = blocker.modelSpecId() == null ? null : issues.get(blocker.modelSpecId());
            if (target != null) addOnce(target, issue);
            else if (blocker.modelSpecId() == null) addOnce(general, issue);
            else upstreamBlockers.add(blocker);
        }
        for (Blocker blocker : upstreamBlockers) {
            Issue issue = new Issue(category(blocker.code()), blocker.code(), message(blocker), !waits(blocker.code()));
            if (waits(blocker.code()) && anyModelHasIssue(issues, issue)) continue;
            String name = waits(blocker.code()) ? null : upstreamName(blocker.modelSpecId(), resolution, plan);
            String prefix = name == null ? "上游模型：" : "上游模型 " + name + "：";
            addOnce(general, new Issue(issue.category(), issue.code(), prefix + issue.message(), issue.blocking()));
        }

        Map<UUID, TargetView> targets = new LinkedHashMap<>();
        Map<UUID, OdsPreparationService.Preparation> ods = (plan.odsPreparation() == null ? List.<OdsPreparationService.Preparation>of()
            : plan.odsPreparation()).stream().collect(Collectors.toMap(OdsPreparationService.Preparation::modelSpecId, item -> item, (a, b) -> a));
        try {
            for (TargetView target : structures.inspectTargets(tenantId, environment, targetModels, ods, plan.orderedEntries())) targets.put(target.modelSpecId(), target);
        } catch (RuntimeException unavailable) {
            LOG.warn("event=model_check_target_inspection_unavailable plan={} reason={}", planId, unavailable.getClass().getSimpleName());
            general.add(new Issue(IssueCategory.TARGET, "TARGET_INSPECTION_UNAVAILABLE",
                "无法读取目标表结构，请核对数仓连接后重新检查", true));
        }
        for (TargetView target : targets.values()) {
            if (target.action() != TargetAction.REBUILD) continue;
            Issue issue = target.reuseTarget() != null
                ? new Issue(IssueCategory.TARGET, "TARGET_REUSE_CONFIRMATION_REQUIRED",
                        "表 " + target.targetTable() + " 与模型字段匹配，确认后可复用现有表并保留数据", true)
                : target.recreateTarget() != null && target.recreateTarget().archiveForView()
                ? new Issue(IssueCategory.TARGET, "TARGET_ARCHIVE_FOR_VIEW_CONFIRMATION_REQUIRED",
                        target.targetTable() + " 已有同名普通表，确认后将保留旧表及数据并创建视图", true)
                : target.recreateTarget() != null
                ? new Issue(IssueCategory.TARGET, "TARGET_RECREATE_CONFIRMATION_REQUIRED",
                        "表 " + target.targetTable() + " 的结构与模型不一致或未记录构建，确认后将按新模型重建为空表", true)
                : TargetView.NOT_RECORDED.equals(target.reason())
                ? new Issue(IssueCategory.TARGET, "TARGET_NOT_RECORDED",
                    "表 " + target.targetTable() + " 已存在，但未找到对应构建记录。已保留现有表及数据，请先核对目标表归属后再构建", true)
                : new Issue(IssueCategory.TARGET, "TARGET_COLUMNS_CHANGED",
                    "表 " + target.targetTable() + "：" + (TargetView.COLUMNS_CHANGED.equals(target.reason()) ? "结构与模型不一致，已保留现有表及数据，请先处理差异" : target.reason()), true);
            List<Issue> modelIssues = issues.get(target.modelSpecId());
            if (modelIssues != null) addOnce(modelIssues, issue);
            else addOnce(general, new Issue(issue.category(), issue.code(),
                "上游模型 " + target.modelName() + "：" + issue.message(), true));
        }

        if (downstreamImpacts != null) {
            try {
                var extra = downstreamImpacts.inspect(tenantId, planId, environment, targetModels, ods);
                extra.forEach((modelId, list) -> {
                    List<Issue> bucket = issues.get(modelId);
                    if (bucket != null) list.forEach(item -> addOnce(bucket, item));
                });
            } catch (RuntimeException unavailable) {
                LOG.warn("event=model_check_downstream_impact_unavailable plan={} reason={}",
                    planId, unavailable.getClass().getSimpleName());
            }
        }
        checkPlatformMacros(planId, general);

        List<ModelCheck> checks = new ArrayList<>();
        for (UUID id : issues.keySet()) {
            ResolvedModel node = resolution.models().get(id);
            TargetView target = targets.get(id);
            List<Issue> list = issues.get(id);
            list.sort(Comparator.comparing(Issue::category).thenComparing(Issue::code));
            checks.add(new ModelCheck(
                id,
                node == null ? (target == null ? id.toString() : target.modelName()) : node.model().name(),
                node == null ? 0 : node.model().revision(),
                node == null || node.implementation() == null ? 0 : node.implementation().implementationRevision(),
                target == null ? null : target.targetTable(),
                target == null ? null : target.action(),
                List.copyOf(list), target != null && target.action() == TargetAction.REBUILD ? target.reuseTarget() : null,
                node == null || node.dependencySnapshot() == null ? List.of() : node.dependencySnapshot().modelInputs()
                    .stream().map(ModelImplementationDependencySnapshotResolver.ModelInput::modelSpecId)
                    .filter(issues::containsKey).distinct().toList(),
                target != null && target.action() == TargetAction.REBUILD ? target.recreateTarget() : null
            ));
        }
        checks.sort(Comparator.comparing(ModelCheck::modelName, Comparator.nullsLast(String::compareTo)));
        List<Issue> all = new ArrayList<>(general);
        checks.forEach(check -> all.addAll(check.issues()));
        Map<IssueCategory, Long> counts = new LinkedHashMap<>();
        for (IssueCategory category : IssueCategory.values()) {
            counts.put(category, all.stream().filter(issue -> issue.category() == category).count());
        }
        boolean canBuild = all.stream().noneMatch(Issue::blocking);
        boolean waiting = counts.get(IssueCategory.WAIT_DATA) > 0;
        String checksum = checksum(plan, checks, general);
        LOG.info("event=model_check plan={} models={} canBuild={} waiting={} issues={}", planId, requested.size(), canBuild, waiting, all.size());
        return new CheckResult(checksum, clock.instant(), canBuild, waiting, counts, List.copyOf(checks), List.copyOf(general), plan);
    }

    private void checkPlatformMacros(UUID planId, List<Issue> general) {
        if (scopedProjects == null) return;
        try {
            List<String> problems = scopedProjects.workspacePlatformMacroProblems();
            if (problems != null && !problems.isEmpty()) {
                addOnce(general, new Issue(IssueCategory.TARGET, PlatformDbtMacros.STALE_WORKSPACE_CODE,
                    PlatformDbtMacros.staleWorkspaceMessage(problems), true));
            }
        } catch (DbtScopedProjectService.ScopedProjectException failure) {
            addOnce(general, new Issue(IssueCategory.TARGET, failure.code(), failure.getMessage(), true));
        } catch (RuntimeException unavailable) {
            LOG.warn("event=model_check_platform_macros_unavailable plan={} reason={}",
                planId, unavailable.getClass().getSimpleName());
            addOnce(general, new Issue(IssueCategory.TARGET, "MATERIALIZATION_WORKSPACE_READ_FAILED",
                "无法核对 dbt 运行目录的平台宏，请检查运行目录配置后重试", true));
        }
    }

    /** One compile per implementation revision: the key repeats, so checking again replays the earlier compile. */
    private void compile(String tenantId, String actorId, ResolvedModel node, List<Issue> issues) {
        var model = node.model();
        var implementation = node.implementation();
        if (model.status() == ModelStatus.PUBLISHED) return;
        try {
            lifecycle.compile(
                tenantId,
                actorId,
                model.id(),
                new ExpectedVersion(model.id(), model.revision(), model.checksum()),
                new ModelLifecycleService.ExpectedImplementationVersion(model.id(), implementation.implementationRevision(),
                    implementation.implementationChecksum()),
                compileKey(model.id(), model.revision(), implementation.implementationRevision(), implementation.implementationChecksum())
            );
        } catch (ModelSpecException failure) {
            issues.add(issue(IssueCategory.MODEL_CHANGE, failure.code(), "编译未通过：" + failure.getMessage()));
        } catch (ModelReleaseCandidateException failure) {
            issues.add(issue(IssueCategory.MODEL_CHANGE, failure.code(), "编译未通过：" + failure.getMessage()));
        } catch (RuntimeException failure) {
            LOG.warn("event=model_check_compile_failed model={} reason={}", model.id(), failure.getClass().getSimpleName(), failure);
            issues.add(issue(IssueCategory.MODEL_CHANGE, "MODEL_COMPILE_FAILED", "编译未通过，请稍后重新检查"));
        }
    }

    static String compileKey(UUID modelSpecId, int revision, int implementationRevision, String implementationChecksum) {
        return "check-compile:" + sha256(modelSpecId + ":" + revision + ":" + implementationRevision + ":" + implementationChecksum);
    }

    private static final Set<String> TARGET_CODES = Set.of("ODS_SCHEMA_INSPECTION_UNAVAILABLE", "ODS_PREPARATION_BLOCKED");
    private static final Map<String, String> MESSAGES = Map.of(
        "MODEL_MATERIALIZATION_CROSS_PLAN_UPSTREAM_NOT_CURRENT", "上游模型属于其他方案，需要先在那个方案中发布当前版本",
        "MODEL_MATERIALIZATION_ROOT_PLAN_MISMATCH", "所选模型不属于当前方案",
        "MODEL_MATERIALIZATION_DISABLED", "该模型没有开启物化，不能构建"
    );

    static IssueCategory category(String code) {
        if (waits(code)) return IssueCategory.WAIT_DATA;
        if (code != null && (code.startsWith("ODS_") || TARGET_CODES.contains(code))) return IssueCategory.TARGET;
        return IssueCategory.MODEL_CHANGE;
    }

    private static boolean waits(String code) {
        return "ODS_UPSTREAM_DATA_NOT_READY".equals(code);
    }

    static String message(Blocker blocker) {
        return MESSAGES.getOrDefault(blocker.code(), blocker.message());
    }

    private static Issue issue(IssueCategory category, String code, String message) {
        return new Issue(category, code, message, category == IssueCategory.MODEL_CHANGE || category == IssueCategory.TARGET);
    }

    private static void addOnce(List<Issue> issues, Issue issue) {
        if (issues.stream().noneMatch(existing -> existing.code().equals(issue.code()) && existing.message().equals(issue.message()))) {
            issues.add(issue);
        }
    }

    private static boolean anyModelHasIssue(Map<UUID, List<Issue>> issues, Issue candidate) {
        return issues.values().stream()
            .flatMap(List::stream)
            .anyMatch(existing -> existing.code().equals(candidate.code()) && existing.message().equals(candidate.message()));
    }

    private static String upstreamName(UUID modelSpecId, PlanResolution resolution, Preview plan) {
        if (modelSpecId == null) return null;
        if (resolution != null && resolution.models() != null) {
            ResolvedModel node = resolution.models().get(modelSpecId);
            if (node != null && node.model() != null && node.model().name() != null && !node.model().name().isBlank()) {
                return node.model().name();
            }
        }
        if (plan != null && plan.orderedEntries() != null) {
            return plan.orderedEntries().stream()
                .filter(entry -> modelSpecId.equals(entry.modelSpecId()))
                .map(ModelMaterializationPlanContract.OrderedEntry::modelName)
                .filter(name -> name != null && !name.isBlank())
                .findFirst()
                .orElse(null);
        }
        return null;
    }

    private static String checksum(Preview plan, List<ModelCheck> checks, List<Issue> general) {
        StringBuilder text = new StringBuilder(Objects.toString(plan.planChecksum(), ""));
        for (ModelCheck check : checks) {
            text.append('\n').append(check.modelSpecId()).append(':').append(check.revision()).append(':')
                .append(check.implementationRevision()).append(':').append(check.targetAction());
            check.issues().forEach(issue -> text.append(':').append(issue.code()));
        }
        general.forEach(issue -> text.append("\n*:").append(issue.code()));
        return sha256(text.toString());
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static ModelReleaseCandidateException invalid(String message) {
        return new ModelReleaseCandidateException("MODEL_CHECK_REQUEST_INVALID", message, ModelReleaseCandidateException.Kind.BAD_REQUEST);
    }
}
