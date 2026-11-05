package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Wait;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository.StructureBuild;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.BlockerView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkbenchView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkspaceAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildCommand;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Where the selected models are between check and publish, and the one thing to do next.
 *
 * <p>The candidate keeps its internal states; this view maps them to what a user needs per model: is the table
 * there, and has the model been calculated with real data. It also chooses the single primary action, so the page no
 * longer infers it from candidate actions. Models of one selection can sit in several candidates (trial builds
 * start as their ODS data arrives), so everything is read per model.
 */
@Service
public class ModelReleaseProgressService {

    private static final Logger LOG = LoggerFactory.getLogger(ModelReleaseProgressService.class);
    private static final int MAX_MODELS = 100;
    static final String REASON = "从发布弹窗构建";

    public enum StructureState { NONE, BUILDING, READY, FAILED }

    public enum DataState {
        /** Never built, or the last release was closed. */
        NONE,
        /** The trial build is queued; the wait job has not looked at the ODS data yet. */
        QUEUED,
        WAITING_DATA,
        TRIAL_RUNNING,
        /** Calculated; the quality check has not run yet. */
        TRIAL_BUILT,
        TRIAL_FAILED,
        TRIAL_PASSED,
        REVIEWING,
        PUBLISHING,
        PUBLISHED,
        /** The model changed after its last build. */
        OUTDATED,
    }

    public enum PrimaryAction { NONE, BUILD, RETRY_BUILD, RUN_QUALITY, SUBMIT_REVIEW, APPROVE, PUBLISH, RETRY_PUBLICATION }

    public record ModelProgress(
        UUID modelSpecId,
        String modelName,
        int revision,
        StructureState structure,
        DataState data,
        List<String> waitingFor,
        UUID candidateId,
        String note
    ) {}

    /** {@code origin} tells the page which endpoint starts the quality check of a single-model release. */
    public record CandidateProgress(
        UUID id,
        int version,
        CandidateOrigin origin,
        DeliveryStatus status,
        List<UUID> modelSpecIds,
        List<WorkspaceAction> allowedActions,
        BlockerView primaryBlocker,
        boolean reviewRequired
    ) {
        public CandidateProgress(UUID id, int version, CandidateOrigin origin, DeliveryStatus status,
            List<UUID> modelSpecIds, List<WorkspaceAction> allowedActions, BlockerView primaryBlocker) {
            this(id, version, origin, status, modelSpecIds, allowedActions, primaryBlocker, false);
        }
    }

    /** {@code candidateId}/{@code candidateVersion} name the release the action applies to; null for BUILD. */
    public record Primary(PrimaryAction action, String label, String hint, UUID candidateId, Integer candidateVersion) {}

    public record ProgressView(
        String environment,
        String summary,
        Primary primary,
        List<ModelProgress> models,
        List<CandidateProgress> candidates
    ) {}

    public record BuildCommand(String environment, List<UUID> modelSpecIds, Strategy strategy) {}

    /** {@code structureBuild} is null when nothing had to be built or every table already matched. */
    public record BuildResult(boolean started, StructureBuildResult structureBuild, ProgressView progress) {}

    private final ModelReleaseCandidateApplicationService candidates;
    private final ModelSpecApplicationService models;
    private final ModelReleaseProgressRepository lookups;
    private final ModelBuildWaitRepository waits;
    private final ModelStructureBuildService structures;
    @org.springframework.beans.factory.annotation.Autowired
    private ReleaseActionPolicy actionPolicy = new ReleaseActionPolicy("NONE");
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchPublicationScope publicationScope;

    public ModelReleaseProgressService(
        ModelReleaseCandidateApplicationService candidates,
        ModelSpecApplicationService models,
        ModelReleaseProgressRepository lookups,
        ModelBuildWaitRepository waits,
        ModelStructureBuildService structures
    ) {
        this.candidates = candidates;
        this.models = models;
        this.lookups = lookups;
        this.waits = waits;
        this.structures = structures;
    }

    @Transactional(readOnly = true)
    public ProgressView progress(String tenantId, String actorId, UUID planId, String environment, List<UUID> modelSpecIds) {
        String env = requiredEnvironment(environment);
        List<UUID> ids = ids(modelSpecIds);
        // Reviewers read the progress too: their next action is the approval.
        candidates.canMaintainForRead(tenantId, actorId, planId);

        Map<UUID, UUID> dataCandidates = lookups.latestDataCandidates(tenantId, planId, env, ids);
        Map<UUID, StructureBuild> structureBuilds = lookups.latestStructureBuilds(tenantId, planId, env, ids);
        Map<UUID, Wait> latestWaits = new LinkedHashMap<>();
        for (Wait wait : waits.latest(tenantId, planId, env)) latestWaits.put(wait.modelSpecId(), wait);
        Map<UUID, WorkbenchView> workspaces = new LinkedHashMap<>();
        for (UUID candidateId : new LinkedHashSet<>(dataCandidates.values())) {
            workspaces.put(candidateId, candidates.workspaceForCandidate(tenantId, actorId, planId, candidateId));
        }

        List<ModelProgress> rows = new ArrayList<>();
        for (UUID id : ids) {
            ModelSpecView model = models.get(tenantId, id);
            WorkbenchView workspace = workspaces.get(dataCandidates.get(id));
            CandidateView candidate = workspace == null ? null : workspace.candidate();
            EntryView entry = candidate == null ? null
                : candidate.entries().stream().filter(item -> item.modelSpecId().equals(id)).findFirst().orElse(null);
            rows.add(row(model, candidate, entry, workspace, structureBuilds.get(id), latestWaits.get(id)));
        }

        List<CandidateProgress> involved = workspaces.values().stream().map(view -> new CandidateProgress(
            view.candidate().id(), view.candidate().version(), view.candidate().origin(), view.candidate().status(),
            (publicationScope == null ? view.candidate() : publicationScope.selected(view.candidate()))
                .entries().stream().map(EntryView::modelSpecId).toList(),
            List.copyOf(view.allowedActions()), view.primaryBlocker(), actionPolicy.reviewRequired())).toList();
        Primary primary = primary(rows, involved);
        return new ProgressView(env, summary(rows, primary), primary, List.copyOf(rows), involved);
    }

    /**
     * The build button. Releases that hold the models and can no longer move forward (changed models, failed builds)
     * are closed first; then the missing tables are built and every model waits for its trial build, which starts as
     * soon as its ODS data is there. One transaction: a failure leaves nothing half done.
     */
    @Transactional
    public BuildResult build(String tenantId, String actorId, UUID planId, String intentKey, BuildCommand command) {
        if (command == null) throw invalid("build request is required");
        String env = requiredEnvironment(command.environment());
        List<UUID> ids = ids(command.modelSpecIds());
        String intent = intentKey == null ? "" : intentKey.trim();
        if (intent.isEmpty() || intent.length() > 128) throw invalid("Idempotency-Key is required and must not exceed 128 characters");
        Strategy strategy = command.strategy() == null ? Strategy.WITH_MISSING_UPSTREAMS : command.strategy();

        ProgressView current = progress(tenantId, actorId, planId, env, ids);
        if (current.primary().action() != PrimaryAction.BUILD) {
            // Nothing to build any more (already started, or a retry of a request that went through).
            return new BuildResult(false, null, current);
        }
        Map<UUID, CandidateProgress> byId = byId(current.candidates());
        List<UUID> changed = current.models().stream().filter(row -> needsBuild(row, byId))
            .map(ModelProgress::modelSpecId).toList();
        // Closing a release drops the trial of every model in it, so they are all built again.
        Set<UUID> rebuild = new LinkedHashSet<>(changed);

        Set<UUID> selected = Set.copyOf(ids);
        for (CandidateProgress release : current.candidates()) {
            // A failed release still reserves its models, and the structure build needs them: the new build replaces it.
            boolean failed = release.status() == DeliveryStatus.BUILD_FAILED &&
                release.modelSpecIds().stream().anyMatch(selected::contains);
            if (!isOpen(release.status()) || !failed && release.modelSpecIds().stream().noneMatch(changed::contains)) continue;
            List<String> outside = release.modelSpecIds().stream().filter(id -> !selected.contains(id))
                .map(id -> models.get(tenantId, id).name()).sorted().toList();
            if (!outside.isEmpty()) {
                throw new ModelReleaseCandidateException("MODEL_RELEASE_SCOPE_OUTSIDE_SELECTION",
                    "发布单还包含未选中的模型：" + String.join("、", outside) + "。请一起选中，或在“更多”中关闭这个发布单",
                    Kind.CONFLICT, Map.of("candidateId", release.id()));
            }
            if (release.allowedActions().contains(WorkspaceAction.REFRESH_CANDIDATE)) {
                candidates.refreshDrift(tenantId, actorId, planId, release.id(), release.version(),
                    key(intent, "refresh:" + release.id()), REASON);
            } else if (release.allowedActions().contains(WorkspaceAction.CANCEL_CANDIDATE)) {
                candidates.cancel(tenantId, actorId, planId, release.id(), release.version(),
                    key(intent, "cancel:" + release.id()), REASON);
            } else {
                throw new ModelReleaseCandidateException("MODEL_RELEASE_IN_PROGRESS",
                    "模型所在的发布单正在处理，结束后再构建", Kind.CONFLICT, Map.of("candidateId", release.id()));
            }
            rebuild.addAll(release.modelSpecIds());
        }
        List<UUID> toBuild = ids.stream().filter(rebuild::contains).toList();

        // The structure build adds the tables of missing upstreams itself; only the selected models wait for a trial.
        StructureBuildResult structure;
        try {
            structure = structures.start(tenantId, actorId, planId, key(intent, "structure"),
                new StructureBuildCommand(env, toBuild, REASON, strategy, toBuild));
        } catch (ModelReleaseCandidateException failure) {
            if (!ACTIVE_EXISTS.equals(failure.code())) throw failure;
            throw new ModelReleaseCandidateException(ACTIVE_EXISTS,
                "所选模型的上游模型还有未结束的发布单，建表会用到它们。请把上游模型一起选中后再构建，或先在其发布记录中关闭该发布单",
                Kind.CONFLICT, failure.details());
        }
        LOG.info("event=model_release_progress_build plan={} models={} tables={} structureBuild={}", planId, toBuild.size(),
            structure.targets().size(), structure.build() == null ? null : structure.build().id());
        return new BuildResult(true, structure, null);
    }

    private ModelProgress row(ModelSpecView model, CandidateView candidate, EntryView entry, WorkbenchView workspace,
        StructureBuild structureBuild, Wait wait) {
        DataState data = DataState.NONE;
        String note = null;
        if (candidate != null && entry != null) {
            // Processing can change without changing the definition revision. Respect the canonical drift check.
            boolean current = entry.revision() == model.revision() && !(workspace.primaryBlocker() != null &&
                ModelReleaseCandidateContract.STALE_ERROR_CODE.equals(workspace.primaryBlocker().code()));
            data = current ? data(candidate.status()) : DataState.OUTDATED;
            if (data == DataState.REVIEWING && !actionPolicy.reviewRequired()) data = DataState.TRIAL_PASSED;
            if (data == DataState.TRIAL_FAILED && workspace.primaryBlocker() != null) note = workspace.primaryBlocker().message();
        }
        List<String> waitingFor = List.of();
        if (wait != null && wait.status() == ModelBuildWaitRepository.Status.WAITING && wait.modelRevision() == model.revision() &&
            Set.of(DataState.NONE, DataState.OUTDATED, DataState.TRIAL_FAILED).contains(data)) {
            note = null;
            waitingFor = wait.waitingFor() == null || wait.waitingFor().isBlank() ? List.of()
                : Arrays.stream(wait.waitingFor().split(",")).map(String::trim).filter(value -> !value.isEmpty()).toList();
            data = waitingFor.isEmpty() ? DataState.QUEUED : DataState.WAITING_DATA;
        } else if (wait != null && wait.status() == ModelBuildWaitRepository.Status.DROPPED && data == DataState.NONE) {
            note = wait.outcomeMessage();
        }
        StructureState structure = StructureState.NONE;
        if (structureBuild != null) {
            structure = switch (structureBuild.status()) {
                case "DRAFT", "BUILDING" -> StructureState.BUILDING;
                case "STRUCTURE_READY" -> StructureState.READY;
                case "STRUCTURE_FAILED" -> StructureState.FAILED;
                default -> StructureState.NONE;
            };
            if ("SKIPPED_DEPENDENCY_FAILED".equals(structureBuild.status())) {
                note = "上游失败，本模型未执行";
            } else if (structureBuild.message() != null) {
                note = structureBuild.message();
            }
        }
        return new ModelProgress(model.id(), model.name(), model.revision(), structure, data, waitingFor,
            candidate == null ? null : candidate.id(), note);
    }

    static DataState data(DeliveryStatus status) {
        return switch (status) {
            case DRAFT -> DataState.NONE;
            case BUILDING, QUALITY_RUNNING -> DataState.TRIAL_RUNNING;
            case BUILT -> DataState.TRIAL_BUILT;
            case BUILD_FAILED, QUALITY_FAILED -> DataState.TRIAL_FAILED;
            case QUALITY_PASSED, APPROVED -> DataState.TRIAL_PASSED;
            case REVIEW_PENDING -> DataState.REVIEWING;
            case PUBLISHING, PARTIAL -> DataState.PUBLISHING;
            case PUBLISHED -> DataState.PUBLISHED;
            case STALE -> DataState.OUTDATED;
            case CANCELLED, REJECTED, ROLLED_BACK, STRUCTURE_READY, STRUCTURE_FAILED -> DataState.NONE;
        };
    }

    /**
     * A model is built again when it has no usable build: never built, changed, its table failed, or its trial failed
     * for a reason a new build can fix. Failures the release can retry itself, and failures of the model content, are not.
     */
    static boolean needsBuild(ModelProgress row, Map<UUID, CandidateProgress> releases) {
        if (row.data() == DataState.NONE || row.data() == DataState.OUTDATED) return true;
        if (row.structure() == StructureState.FAILED && row.data() != DataState.WAITING_DATA && row.data() != DataState.QUEUED) return true;
        if (row.data() != DataState.TRIAL_FAILED) return false;
        CandidateProgress release = releases.get(row.candidateId());
        if (release == null) return true;
        if (release.status() == DeliveryStatus.QUALITY_FAILED) return false;
        ModelBuildFailureKind kind = ModelBuildFailureKind.of(blockerCode(release));
        if (kind == ModelBuildFailureKind.MODEL_CHANGE_REQUIRED) return false;
        return !(kind == ModelBuildFailureKind.RETRYABLE && release.allowedActions().contains(WorkspaceAction.RETRY_BUILD));
    }

    private static String blockerCode(CandidateProgress release) {
        return release.primaryBlocker() == null ? null : release.primaryBlocker().code();
    }

    private static Map<UUID, CandidateProgress> byId(List<CandidateProgress> releases) {
        Map<UUID, CandidateProgress> byId = new LinkedHashMap<>();
        releases.forEach(release -> byId.put(release.id(), release));
        return byId;
    }

    static Primary primary(List<ModelProgress> rows, List<CandidateProgress> releases) {
        if (rows.stream().anyMatch(row -> row.structure() == StructureState.BUILDING || row.data() == DataState.TRIAL_RUNNING ||
            row.data() == DataState.QUEUED)) {
            return new Primary(PrimaryAction.NONE, "构建中…", "建表和试算完成后自动刷新", null, null);
        }
        Map<UUID, CandidateProgress> byId = byId(releases);
        // Models without a usable build come first: the build also closes failed releases of the selection
        // (see build), so a retry of one of them never holds back the others.
        if (rows.stream().anyMatch(row -> needsBuild(row, byId))) {
            boolean again = rows.stream().anyMatch(row -> needsBuild(row, byId) && row.data() != DataState.NONE ||
                row.structure() == StructureState.FAILED);
            return new Primary(PrimaryAction.BUILD, again ? "重新构建" : "开始构建",
                "先建表，ODS 有数据的模型接着试算，其余等数据到了自动试算", null, null);
        }
        // A failed trial the release can repeat by itself.
        for (ModelProgress row : rows) {
            if (row.data() != DataState.TRIAL_FAILED) continue;
            CandidateProgress release = byId.get(row.candidateId());
            if (release == null) continue;
            if (release.status() == DeliveryStatus.QUALITY_FAILED && release.allowedActions().contains(WorkspaceAction.RUN_QUALITY)) {
                return candidatePrimary(PrimaryAction.RUN_QUALITY, "重新质量检查", "质量检查未通过", release, rows);
            }
            String code = blockerCode(release);
            ModelBuildFailureKind kind = ModelBuildFailureKind.of(code);
            if (kind == ModelBuildFailureKind.RETRYABLE && release.allowedActions().contains(WorkspaceAction.RETRY_BUILD)) {
                return candidatePrimary(PrimaryAction.RETRY_BUILD, "重试", "构建因环境问题失败，可以直接重试", release, rows);
            }
        }
        // Publishing moves one release at a time, in the order the models are listed.
        for (ModelProgress row : rows) {
            CandidateProgress release = byId.get(row.candidateId());
            if (release == null) continue;
            List<WorkspaceAction> actions = release.allowedActions();
            if (actions.contains(WorkspaceAction.RETRY_PUBLICATION)) {
                return candidatePrimary(PrimaryAction.RETRY_PUBLICATION, "重试发布", "上次发布没有全部完成", release, rows);
            }
            if (row.data() == DataState.TRIAL_BUILT && actions.contains(WorkspaceAction.RUN_QUALITY)) {
                return candidatePrimary(PrimaryAction.RUN_QUALITY, "质量检查", "试算已完成，检查质量后可以发布", release, rows);
            }
            if ((row.data() == DataState.TRIAL_PASSED || row.data() == DataState.REVIEWING) && actions.contains(WorkspaceAction.PUBLISH)) {
                return candidatePrimary(PrimaryAction.PUBLISH, "发布" + count(release, rows), "试算和质量检查已通过", release, rows);
            }
            if (row.data() == DataState.TRIAL_PASSED && actions.contains(WorkspaceAction.SUBMIT_REVIEW)) {
                return candidatePrimary(PrimaryAction.SUBMIT_REVIEW, "提交审核", "发布前需要另一位有审核职责的人员审核", release, rows);
            }
            if (row.data() == DataState.REVIEWING && actions.contains(WorkspaceAction.APPROVE)) {
                return candidatePrimary(PrimaryAction.APPROVE, "通过并发布", "审核通过后立即发布", release, rows);
            }
        }
        // The model content was rejected: only a change to the model helps.
        for (ModelProgress row : rows) {
            if (row.data() != DataState.TRIAL_FAILED) continue;
            CandidateProgress release = byId.get(row.candidateId());
            if (release != null && ModelBuildFailureKind.of(blockerCode(release)) == ModelBuildFailureKind.MODEL_CHANGE_REQUIRED) {
                return new Primary(PrimaryAction.NONE, "构建", row.modelName() + " 需要修改后重新构建：" +
                    Objects.toString(row.note(), blockerCode(release)), release.id(), release.version());
            }
        }
        if (rows.stream().anyMatch(row -> row.data() == DataState.WAITING_DATA)) {
            Set<String> tables = new TreeSet<>();
            rows.forEach(row -> tables.addAll(row.waitingFor()));
            return new Primary(PrimaryAction.NONE, "开始构建", tables.isEmpty() ? "等待 ODS 接入数据，接入后自动试算"
                : "等待 " + String.join("、", tables) + " 接入数据，接入后自动试算", null, null);
        }
        if (rows.stream().allMatch(row -> row.data() == DataState.PUBLISHED)) {
            return new Primary(PrimaryAction.NONE, "已发布", "按调度运行，修改模型后可以重新构建", null, null);
        }
        if (rows.stream().anyMatch(row -> row.data() == DataState.REVIEWING)) {
            return new Primary(PrimaryAction.NONE, "审核中", "需要另一位有审核职责的人员审核，提交人不能审核自己提交的发布单", null, null);
        }
        return new Primary(PrimaryAction.NONE, "发布", "当前没有可执行的操作", null, null);
    }

    private static Primary candidatePrimary(
        PrimaryAction action, String label, String hint, CandidateProgress release, List<ModelProgress> rows
    ) {
        Set<UUID> selected = rows.stream().map(ModelProgress::modelSpecId).collect(Collectors.toSet());
        long outside = release.modelSpecIds().stream().filter(id -> !selected.contains(id)).count();
        if (outside > 0) {
            return new Primary(PrimaryAction.NONE, "请选全发布范围",
                "发布单还包含未选中的 " + outside + " 个模型，请一起选中后再操作", release.id(), release.version());
        }
        return new Primary(action, label, hint, release.id(), release.version());
    }

    private static String count(CandidateProgress release, List<ModelProgress> rows) {
        long ready = rows.stream().filter(row -> release.id().equals(row.candidateId()) && row.data() == DataState.TRIAL_PASSED).count();
        return ready == rows.size() ? "" : "已通过的 " + ready + " 个";
    }

    private static String summary(List<ModelProgress> rows, Primary primary) {
        Map<DataState, Long> counts = rows.stream().collect(Collectors.groupingBy(ModelProgress::data, LinkedHashMap::new, Collectors.counting()));
        List<String> parts = new ArrayList<>();
        add(parts, counts, DataState.PUBLISHED, "已发布");
        add(parts, counts, DataState.PUBLISHING, "发布中");
        add(parts, counts, DataState.REVIEWING, "审核中");
        add(parts, counts, DataState.TRIAL_PASSED, "试算通过");
        add(parts, counts, DataState.TRIAL_BUILT, "已试算待质量检查");
        add(parts, counts, DataState.TRIAL_RUNNING, "试算中");
        add(parts, counts, DataState.QUEUED, "排队试算");
        add(parts, counts, DataState.TRIAL_FAILED, "试算未通过");
        add(parts, counts, DataState.WAITING_DATA, "等数据");
        add(parts, counts, DataState.OUTDATED, "已修改待重新构建");
        add(parts, counts, DataState.NONE, "未构建");
        return String.join("，", parts) + "。" + Objects.toString(primary.hint(), "");
    }

    private static void add(List<String> parts, Map<DataState, Long> counts, DataState state, String label) {
        Long count = counts.get(state);
        if (count != null && count > 0) parts.add(label + " " + count + " 个");
    }

    private static final String ACTIVE_EXISTS = "MODEL_RELEASE_CANDIDATE_ACTIVE_EXISTS";

    private static boolean isOpen(DeliveryStatus status) {
        return !Set.of(DeliveryStatus.REJECTED, DeliveryStatus.ROLLED_BACK, DeliveryStatus.CANCELLED, DeliveryStatus.STALE,
            DeliveryStatus.PUBLISHED, DeliveryStatus.STRUCTURE_READY, DeliveryStatus.STRUCTURE_FAILED).contains(status);
    }

    private static List<UUID> ids(List<UUID> modelSpecIds) {
        List<UUID> ids = modelSpecIds == null ? List.of() : modelSpecIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) throw invalid("modelSpecIds are required");
        if (ids.size() > MAX_MODELS) throw invalid("At most " + MAX_MODELS + " models at once");
        return ids;
    }

    private static String requiredEnvironment(String environment) {
        if (environment == null || environment.isBlank()) throw invalid("environment is required");
        return environment.trim();
    }

    static String key(String intent, String step) {
        try {
            return "release-progress:" + step + ":" + HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(intent.getBytes(StandardCharsets.UTF_8))).substring(0, 64);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static ModelReleaseCandidateException invalid(String message) {
        return new ModelReleaseCandidateException("MODEL_RELEASE_PROGRESS_REQUEST_INVALID", message, Kind.BAD_REQUEST);
    }
}
