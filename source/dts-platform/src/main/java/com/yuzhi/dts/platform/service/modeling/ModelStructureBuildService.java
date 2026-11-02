package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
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

/**
 * Stage 4 of the modeling flow: create the tables of the selected models without reading upstream data.
 *
 * <p>ODS tables are created or migrated by the platform and reused by dbt, so their data is never touched. For the
 * other layers only missing tables are created (dbt run --empty --full-refresh); existing tables with matching
 * columns and a verified build record keep their data and are skipped. Other existing targets require attention
 * before a structure build can start. The work runs as a
 * STRUCTURE_BUILD candidate, which never occupies the plan and is not shown as a release.
 */
@Service
public class ModelStructureBuildService {

    private static final Logger LOG = LoggerFactory.getLogger(ModelStructureBuildService.class);
    private static final String DEFAULT_REASON = "建表：只建结构，不读取上游数据";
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
    }

    /** {@code strategy} is used for the trial builds that follow once ODS has data; null means with missing upstreams. */
    /**
     * {@code waitFor} names the models whose trial build should follow; null means every requested model. Upstream
     * tables built along with a selection are listed in {@code modelSpecIds} only: their data comes with the trial.
     */
    public record StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason, Strategy strategy,
        List<UUID> waitFor) {
        public StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason, Strategy strategy) {
            this(environment, modelSpecIds, reason, strategy, null);
        }

        public StructureBuildCommand(String environment, List<UUID> modelSpecIds, String reason) {
            this(environment, modelSpecIds, reason, null, null);
        }
    }

    /** {@code reason} says why a table is rebuilt: {@link #COLUMNS_CHANGED} or {@link #NOT_RECORDED}; null otherwise. */
    public record TargetView(UUID modelSpecId, String modelName, String targetTable, TargetAction action, String reason) {
        public static final String COLUMNS_CHANGED = "COLUMNS_CHANGED";
        public static final String NOT_RECORDED = "NOT_RECORDED";

        public TargetView(UUID modelSpecId, String modelName, String targetTable, TargetAction action) {
            this(modelSpecId, modelName, targetTable, action, action == TargetAction.REBUILD ? COLUMNS_CHANGED : null);
        }
    }

    /**
     * {@code build} is null when every selected table already exists with the model's columns. {@code waiting} models
     * get a trial build as soon as their ODS tables have data (see {@link ModelBuildWaitService}).
     */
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
    private final ModelBuildWaitRepository waits;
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
        OdsTargetSchemaInspector schemas,
        ModelBuildWaitRepository waits
    ) {
        this.access = access;
        this.repository = repository;
        this.commands = commands;
        this.starts = starts;
        this.dependencies = dependencies;
        this.odsPreparation = odsPreparation;
        this.schemas = schemas;
        this.waits = waits;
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

        repository.lockPlanForCandidate(tenantId, planId);
        var resolution = dependencies.resolvePlan(tenantId, planId, requested);
        List<ResolvedModel> models = new ArrayList<>();
        var plan = access.previewMaterializationPlan(tenantId, actorId, planId,
            new ModelMaterializationPlanContract.PreviewCommand(planId, command.environment(), requested, command.strategy()));
        List<ModelMaterializationPlanContract.Blocker> problems = plan.blockers().stream()
            .filter(blocker -> !"ODS_UPSTREAM_DATA_NOT_READY".equals(blocker.code())).toList();
        if (!problems.isEmpty()) throw new ModelReleaseCandidateException("MODEL_MATERIALIZATION_PLAN_BLOCKED",
            problems.stream().map(ModelMaterializationPlanContract.Blocker::message).collect(Collectors.joining("；")),
            Kind.UNPROCESSABLE, Map.of("blockerCodes", problems.stream().map(ModelMaterializationPlanContract.Blocker::code).toList()));
        Set<UUID> structureIds = new java.util.TreeSet<>(requested);
        if (command.strategy() == null || command.strategy() == Strategy.WITH_MISSING_UPSTREAMS) {
            plan.orderedEntries().stream().filter(entry -> entry.action() == ModelMaterializationPlanContract.Action.BUILD)
                .map(ModelMaterializationPlanContract.OrderedEntry::modelSpecId).forEach(structureIds::add);
        }
        if (structureIds.size() > MAX_MODELS) throw invalid("At most " + MAX_MODELS + " models, including upstreams, can be built at once");
        for (UUID id : structureIds) {
            ResolvedModel model = resolution.models().get(id);
            if (model == null || model.implementation() == null) {
                throw new ModelReleaseCandidateException("MODEL_IMPLEMENTATION_CURRENT_REQUIRED",
                    "A selected model has no current implementation", Kind.UNPROCESSABLE, Map.of("modelSpecId", id));
            }
            models.add(model);
        }

        Map<UUID, OdsPreparationService.Preparation> ods = odsPreparation.preview(tenantId, models).stream()
            .filter(item -> structureIds.contains(item.modelSpecId()))
            .collect(Collectors.toMap(OdsPreparationService.Preparation::modelSpecId, item -> item, (a, b) -> a, LinkedHashMap::new));
        for (var item : ods.values()) {
            if (!item.blockers().isEmpty()) {
                throw new ModelReleaseCandidateException("ODS_PREPARATION_BLOCKED",
                    "ODS 目标表需要先处理：" + String.join("、", item.blockers()), Kind.UNPROCESSABLE,
                    Map.of("modelSpecId", item.modelSpecId(), "target", item.tableName()));
            }
        }

        List<TargetView> targets = inspectTargets(tenantId, command.environment().trim(), models, ods);
        List<TargetView> unsafe = targets.stream().filter(target -> target.action() == TargetAction.REBUILD).toList();
        if (!unsafe.isEmpty()) {
            throw new ModelReleaseCandidateException("MODEL_STRUCTURE_REBUILD_REQUIRES_REVIEW",
                "已保留现有表及数据，请先核对以下目标表的结构与归属后再构建：" +
                    unsafe.stream().map(TargetView::targetTable).collect(Collectors.joining("、")),
                Kind.CONFLICT, Map.of("targets", unsafe));
        }

        // ODS tables are always included: dbt only reuses them, which records the verified relation that downstream
        // structure builds reference. KEEP tables are left alone and referenced as they are.
        List<UUID> build = targets.stream().filter(target -> target.action() != TargetAction.KEEP)
            .map(TargetView::modelSpecId).sorted().toList();
        if (build.isEmpty()) {
            LOG.info("event=model_structure_build_skipped plan={} models={}", planId, requested.size());
            int waiting = registerWaits(tenantId, actorId, planId, command, models, null);
            return new StructureBuildResult(null, List.copyOf(targets), false, waiting);
        }
        List<ScopeEntryCommand> entries = new ArrayList<>();
        for (int index = 0; index < build.size(); index++) {
            entries.add(new ScopeEntryCommand(build.get(index), index, "structure build"));
        }
        CommandResult draft = commands.createStructureBuild(
            tenantId, actorId, new CreateCandidateCommand(planId, command.environment(), entries, createKey, reason)
        );
        List<OdsPreparationService.Preparation> approvals = ods.values().stream()
            .filter(item -> build.contains(item.modelSpecId())).toList();
        if (!approvals.isEmpty()) odsPreparation.approve(tenantId, draft.candidate().id(), approvals, actorId);
        var started = starts.startWithBuild(
            tenantId, actorId, draft.candidate().id(), draft.candidate().version(), key(intent, "start"), reason
        );
        int waiting = registerWaits(tenantId, actorId, planId, command, models, draft.candidate().id());
        LOG.info("event=model_structure_build_started plan={} candidate={} models={} kept={}", planId,
            draft.candidate().id(), build.size(), requested.size() - build.size());
        return new StructureBuildResult(started.command().candidate(), List.copyOf(targets), false, waiting);
    }

    /** Every selected model waits for its trial build; the wait job starts it once the tables and ODS data are there. */
    private int registerWaits(String tenantId, String actorId, UUID planId, StructureBuildCommand command,
        List<ResolvedModel> models, UUID structureCandidateId) {
        if (waits == null) return 0;
        Strategy strategy = command.strategy() == null ? Strategy.WITH_MISSING_UPSTREAMS : command.strategy();
        Set<UUID> waitFor = Set.copyOf(command.waitFor() == null ? command.modelSpecIds() : command.waitFor());
        List<ModelBuildWaitRepository.NewWait> rows = models.stream()
            .filter(model -> waitFor.contains(model.model().id()))
            .map(model -> new ModelBuildWaitRepository.NewWait(model.model().id(), model.model().revision(),
                model.implementation().implementationRevision())).toList();
        if (rows.isEmpty()) return 0;
        waits.register(tenantId, planId, command.environment().trim(), strategy.name(), actorId, structureCandidateId, rows);
        return rows.size();
    }

    /**
     * Compares each model's target table with the warehouse: ODS tables are prepared by the platform; other tables are
     * created when missing and kept when both their columns and build record match. Other existing targets are
     * reported for review without changing their data. Read-only.
     */
    public List<TargetView> inspectTargets(List<ResolvedModel> models, Map<UUID, OdsPreparationService.Preparation> ods) {
        return inspectTargets(null, null, models, ods);
    }

    /**
     * As above; with a tenant and environment, a matching table is kept only when a release build of this environment
     * recorded it as built. A missing record requires review of the existing target instead of an automatic rebuild.
     */
    public List<TargetView> inspectTargets(String tenantId, String environment, List<ResolvedModel> models,
        Map<UUID, OdsPreparationService.Preparation> ods) {
        Map<UUID, String> targetTables = new LinkedHashMap<>();
        for (ResolvedModel model : models) {
            if (!ods.containsKey(model.model().id())) targetTables.put(model.model().id(), targetTable(model.implementation()));
        }
        Map<String, OdsTargetSchemaInspector.Observation> observed = schemas.inspect(List.copyOf(new LinkedHashSet<>(targetTables.values())));
        Map<UUID, String> recorded = tenantId == null || environment == null || observations == null || materialization == null
            ? Map.of()
            : observations.builtRelations(tenantId, environment, materialization.getExecutionTargetKey(), targetTables.keySet());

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
            if (observation == null || !observation.structure().exists()) {
                action = TargetAction.CREATE;
            } else {
                Map<String, OdsSchemaDiff.Column> existing = observation.structure().columns().stream().collect(
                    Collectors.toMap(column -> column.name().toLowerCase(java.util.Locale.ROOT), column -> column));
                Set<String> declared = model.model().fields().stream()
                    .map(field -> field.name().toLowerCase(java.util.Locale.ROOT)).collect(Collectors.toSet());
                String kind = "view".equalsIgnoreCase(model.implementation().materialization()) ? "v" : "TABLE";
                boolean matches = kind.equals(observation.structure().kind()) && existing.keySet().equals(declared) &&
                    model.model().fields().stream().allMatch(field -> ModelFieldPhysicalTypeContract.postgresTypesMatch(
                        field.dataType(), existing.get(field.name().toLowerCase(java.util.Locale.ROOT)).dataType()));
                if (!matches) {
                    targets.add(new TargetView(id, model.model().name(), table, TargetAction.REBUILD, TargetView.COLUMNS_CHANGED));
                    continue;
                }
                if (!table.equals(recorded.get(id))) {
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

    /** Same rule as the build snapshot: the visual target name wins when present, then settings, then the dbt name. */
    static String targetTable(ImplementationView implementation) {
        String configured = text(implementation.settings() == null ? null : implementation.settings().get("targetPhysicalName"));
        String visual = "";
        if (implementation.inputs() != null) {
            for (var input : implementation.inputs()) {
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
        String uniqueId = implementation.dbtUniqueId() == null ? "" : implementation.dbtUniqueId();
        int dot = uniqueId.lastIndexOf('.');
        String name = dot < 0 ? uniqueId : uniqueId.substring(dot + 1);
        if (name.isEmpty()) {
            throw new ModelReleaseCandidateException("MODEL_IMPLEMENTATION_SNAPSHOT_INVALID",
                "The model has no target table name", Kind.UNPROCESSABLE, Map.of("modelSpecId", implementation.modelSpecId()));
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
