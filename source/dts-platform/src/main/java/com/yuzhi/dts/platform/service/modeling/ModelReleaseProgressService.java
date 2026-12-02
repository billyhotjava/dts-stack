package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository.StructureBuild;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.RecreateSelection;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildCommand;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Shared structure-build entry. Definition publication and data runs have independent commands and ledgers. */
@Service
public class ModelReleaseProgressService {
    private static final int MAX_MODELS = 100;
    static final String REASON = "从模型工作台创建表结构";
    public enum StructureState {
        NONE(null), BUILDING("RUNNING"), READY("STRUCTURE_READY"), FAILED("FAILED");

        final String workbenchState;

        StructureState(String workbenchState) {
            this.workbenchState = workbenchState;
        }

        static StructureState from(StructureBuild build) {
            if (build == null) return NONE;
            return switch (build.status()) {
                case "DRAFT", "BUILDING" -> BUILDING;
                case "STRUCTURE_READY" -> READY;
                case "STRUCTURE_FAILED", "SKIPPED_DEPENDENCY_FAILED" -> FAILED;
                default -> throw new IllegalStateException("Unsupported structure observation " + build.status());
            };
        }
    }
    public enum DataState { NONE, QUEUED, RUNNING, SUCCEEDED, TRIAL_SUCCEEDED, FAILED, UNKNOWN }
    public enum PrimaryAction { NONE, BUILD }
    public record ModelProgress(UUID modelSpecId, String modelName, int revision, StructureState structure,
        DataState data, List<String> waitingFor, UUID candidateId, String note, ModelCurrentProgress progress,
        boolean historyConfirmationRequired, boolean implementationSchemaOnly, String structureReasonCode) {
        public ModelProgress(UUID modelSpecId, String modelName, int revision, StructureState structure,
            DataState data, List<String> waitingFor, UUID candidateId, String note, ModelCurrentProgress progress) {
            this(modelSpecId, modelName, revision, structure, data, waitingFor, candidateId, note, progress, false, false, null);
        }
    }
    public record Primary(PrimaryAction action, String label, String hint, UUID candidateId, Integer candidateVersion) {}
    public record ProgressView(String environment, String summary, Primary primary, List<ModelProgress> models) {}
    public record BuildCommand(String environment, List<UUID> modelSpecIds, Strategy strategy, List<OdsPreparationService.Selection> odsSelections, List<ModelStructureBuildService.ReuseSelection> reuseTargets,
        List<ModelStructureBuildService.ExpectedVersion> expectedVersions, List<UUID> skippedModelIds,
        List<RecreateSelection> recreateTargets) {
        public BuildCommand(String environment, List<UUID> modelSpecIds, Strategy strategy, List<OdsPreparationService.Selection> odsSelections, List<ModelStructureBuildService.ReuseSelection> reuseTargets,
            List<ModelStructureBuildService.ExpectedVersion> expectedVersions, List<UUID> skippedModelIds) {
            this(environment, modelSpecIds, strategy, odsSelections, reuseTargets, expectedVersions, skippedModelIds, List.of());
        }
        public BuildCommand(String environment,List<UUID> modelSpecIds,Strategy strategy,List<OdsPreparationService.Selection> odsSelections) {
            this(environment,modelSpecIds,strategy,odsSelections,List.of(),List.of(),List.of(),List.of());
        }
        public BuildCommand(String environment, List<UUID> modelSpecIds, Strategy strategy) {
            this(environment, modelSpecIds, strategy, List.of());
        }
    }
    public record BuildResult(boolean started, StructureBuildResult structureBuild, ProgressView progress) {}

    private final ModelReleaseCandidateApplicationService candidates;
    private final ModelSpecApplicationService models;
    private final ModelReleaseProgressRepository lookups;
    private final ModelStructureBuildService structures;
    private final ModelCurrentProgressQueryService currentProgress;

    public ModelReleaseProgressService(ModelReleaseCandidateApplicationService candidates, ModelSpecApplicationService models,
        ModelReleaseProgressRepository lookups, ModelStructureBuildService structures, ModelCurrentProgressQueryService currentProgress) {
        this.candidates = candidates;
        this.models = models;
        this.lookups = lookups;
        this.structures = structures;
        this.currentProgress = currentProgress;
    }

    @Transactional(readOnly = true)
    public ProgressView progress(String tenantId, String actorId, UUID planId, String environment, List<UUID> modelSpecIds) {
        String env = requiredEnvironment(environment);
        List<UUID> ids = ids(modelSpecIds);
        candidates.canMaintainForRead(tenantId, actorId, planId);
        Map<UUID, StructureBuild> builds = lookups.latestStructureBuilds(tenantId, planId, env, ids);
        List<ModelProgress> rows = new ArrayList<>();
        for (UUID id : ids) {
            var model = models.get(tenantId, id);
            if (!planId.equals(model.planId())) throw invalid("所选模型不属于当前规划");
            var build = builds.get(id);
            StructureState structure = StructureState.from(build);
            rows.add(new ModelProgress(id, model.name(), model.revision(), structure, DataState.NONE, List.of(), null,
                build == null ? null : build.message(), null, false, false, build == null ? null : build.reasonCode()));
        }
        var schemaOnly = models.schemaOnlyModelIds(tenantId, ids);
        var states = currentProgress.current(tenantId, env,
            rows.stream().map(row -> ModelCurrentProgressQueryService.releaseRequest(row, env)).toList());
        var odsStatuses = currentProgress.odsTargetStatuses(tenantId, ids);
        var currentRows = rows.stream().map(row -> {
            ModelCurrentProgress state = states.get(row.modelSpecId());
            StructureState effectiveStructure = row.structure() == StructureState.NONE
                && state != null && state.state() == ModelCurrentProgress.State.READY
                ? StructureState.READY
                : row.structure();
            var odsStatus = odsStatuses == null ? null : odsStatuses.get(row.modelSpecId());
            boolean historyConfirmationRequired = effectiveStructure == StructureState.READY
                && odsStatus != null
                && "EXISTING_UNVERIFIED".equals(odsStatus.dataState());
            return new ModelProgress(row.modelSpecId(), row.modelName(), row.revision(),
                effectiveStructure, data(state), List.of(), null, row.note(), state, historyConfirmationRequired, schemaOnly.contains(row.modelSpecId()), row.structureReasonCode());
        }).toList();
        boolean building = currentRows.stream().anyMatch(row -> row.structure() == StructureState.BUILDING);
        boolean required = currentRows.stream().anyMatch(row -> row.structure() != StructureState.READY);
        Primary primary = new Primary(!building && required ? PrimaryAction.BUILD : PrimaryAction.NONE,
            building ? "正在创建表结构" : required ? "创建表结构" : "表结构已就绪",
            "数据计算请在任务运行中确认运行计划后执行", null, null);
        return new ProgressView(env, "表结构、数据运行和定义发布分别记录", primary, currentRows);
    }

    private static DataState data(ModelCurrentProgress progress) {
        if (progress == null) return DataState.NONE;
        return switch (progress.reasonCode()) {
            case "MODEL_RUN_COMMITTED" -> DataState.SUCCEEDED;
            case "MODEL_TRIAL_SUCCEEDED" -> DataState.TRIAL_SUCCEEDED;
            case "MODEL_BUILD_RUNNING" -> DataState.RUNNING;
            case "MODEL_BUILD_FAILED" -> DataState.FAILED;
            case "MODEL_PROGRESS_READ_FAILED", "MODEL_ODS_SOURCE_UNAVAILABLE", "MODEL_ODS_QUERY_LIMIT" -> DataState.UNKNOWN;
            default -> DataState.NONE;
        };
    }

    public BuildResult build(String tenantId, String actorId, UUID planId, String intentKey, BuildCommand command) {
        if (command == null) throw invalid("build request is required");
        String env = requiredEnvironment(command.environment());
        List<UUID> ids = ids(command.modelSpecIds());
        String intent = intentKey == null ? "" : intentKey.trim();
        if (intent.isEmpty() || intent.length() > 128) throw invalid("Idempotency-Key is required and must not exceed 128 characters");
        StructureBuildResult structure = structures.start(tenantId, actorId, planId, key(intent, "structure"),
            new StructureBuildCommand(env, ids, REASON, command.strategy() == null ? Strategy.CURRENT_ONLY : command.strategy(), null, command.odsSelections(), command.reuseTargets(), command.expectedVersions(), command.skippedModelIds(), command.recreateTargets()));
        return new BuildResult(structure.build() != null, structure, null);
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
