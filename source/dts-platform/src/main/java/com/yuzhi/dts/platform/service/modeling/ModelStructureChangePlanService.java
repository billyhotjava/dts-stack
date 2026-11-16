package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionExecutionInputRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelDefinitionExecutionInputRepository.Selection;
import com.yuzhi.dts.platform.repository.modeling.PhysicalRelationObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.RetainedJob;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.ModelRef;
import com.yuzhi.dts.platform.service.modeling.ModelModuleFactsContract.PhysicalTarget;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Metadata-only deployment planning for published model outputs. Existing targets are never altered by this service. */
@Service
public class ModelStructureChangePlanService {
    public enum Action { CREATE, ALIGNED, REVIEW_OWNERSHIP, SHADOW_MIGRATION_REQUIRED }
    public record Request(String environment, String executionTargetKey, List<Selection> selections) {}
    public record Change(String kind, String field, String beforeType, String afterType) {}
    public record Migration(PhysicalTarget originalTarget, String proposedShadowIdentifier, List<String> phases,
        List<String> requiredInputs, String rollbackBoundary, List<RetainedJob> retainedJobs) {}
    public record Entry(UUID publicationId, ModelRef definition, int implementationRevision, String implementationChecksum,
        String ddlOwner, PhysicalTarget target, String expectedFingerprint, Action action, List<Change> changes,
        List<String> reasons, Migration migration, Instant observedAt, UUID sourceObservationId,
        UUID ownershipConfirmationId, boolean canConfirmOwnership, List<RetainedJob> retainedJobs) {}
    public record Plan(int schemaVersion, UUID planId, String environment, String executionTargetKey,
        String checksum, Instant observedAt, Instant expiresAt, boolean metadataOnly, List<Entry> entries) {}

    private final ModelDefinitionExecutionInputRepository inputs;
    private final ModelSpecApplicationService models;
    private final PlanExecutionHealthService access;
    private final DbtTargetConnectionFactory targets;
    private final OdsTargetSchemaInspector schemas;
    private final PhysicalRelationObservationRepository observations;
    private final ModelMaterializationProperties properties;
    private final ObjectMapper json;
    private final ModelModuleFactsRepository facts;
    private final ModelSpecPlanWriteAccessPort writeAccess;
    private final ReleaseDutyResolver duties;

    public ModelStructureChangePlanService(ModelDefinitionExecutionInputRepository inputs, ModelSpecApplicationService models,
        PlanExecutionHealthService access, DbtTargetConnectionFactory targets, OdsTargetSchemaInspector schemas,
        PhysicalRelationObservationRepository observations, ModelMaterializationProperties properties, ObjectMapper json,
        ModelModuleFactsRepository facts,ModelSpecPlanWriteAccessPort writeAccess,ReleaseDutyResolver duties) {
        this.inputs=inputs; this.models=models; this.access=access; this.targets=targets; this.schemas=schemas;
        this.observations=observations; this.properties=properties; this.json=json;
        this.facts=facts; this.writeAccess=writeAccess; this.duties=duties;
    }

    public Plan preview(String tenant, String actor, UUID planId, Request request) {
        if (request == null || request.environment() == null || !request.environment().matches("[A-Za-z0-9_-]{1,64}")
            || request.executionTargetKey() == null || !request.executionTargetKey().equals(properties.getExecutionTargetKey())
            || request.selections() == null || request.selections().isEmpty() || request.selections().size() > 100
            || request.selections().stream().anyMatch(selection -> selection == null || selection.publicationId() == null
                || selection.implementationRevision() == null || selection.implementationRevision() < 1
                || selection.implementationChecksum() == null || !selection.implementationChecksum().matches("[a-f0-9]{64}"))
            || request.selections().stream().map(Selection::publicationId).distinct().count() != request.selections().size()) {
            throw invalid("请选择已发布定义、已编译实现及当前执行目标，单次最多100个模型");
        }
        access.requireReadAccess(tenant, actor, planId);
        var selected = inputs.selected(tenant, planId, request.selections());
        if (selected.size() != request.selections().size()
            || selected.stream().map(ModelDefinitionExecutionInputRepository.Input::modelSpecId).distinct().count() != selected.size()) {
            throw invalid("定义已撤回、实现尚未编译或版本不匹配；ODS目标请从现有贴源表结构入口办理");
        }
        var definitions = new java.util.LinkedHashMap<UUID, ModelSpecContract.ModelSpecView>();
        for (var item : selected) {
            var definition = models.revision(tenant, new ModelRevisionRef(item.modelSpecId(), item.modelRevision()));
            if (!planId.equals(definition.planId()) || !item.modelChecksum().equals(definition.checksum())) throw invalid("定义快照与所选规划不匹配");
            if (item.targetIdentifier() == null || !item.targetIdentifier().matches("[a-z_][a-z0-9_]{0,62}")
                || !Set.of("table", "incremental", "view", "dts_schema_only").contains(item.materialization())) {
                throw invalid("所选实现没有受支持的实体目标，请核对物化方式及目标名称");
            }
            definitions.put(item.modelSpecId(), definition);
        }
        var runtime = targets.resolveRuntimeTarget();
        if (!Set.of("postgres", "postgresql").contains(runtime.type().toLowerCase(java.util.Locale.ROOT))) throw invalid("当前结构差异计划只支持PostgreSQL目标");
        var actual = schemas.inspect(selected.stream().map(ModelDefinitionExecutionInputRepository.Input::targetIdentifier).distinct().toList());
        var ownership = observations.latestIdentities(tenant, request.environment(), request.executionTargetKey(), definitions.keySet());
        var retainedJobs = facts.retainedJobs(tenant,planId,request.environment(),request.executionTargetKey(),definitions.keySet());
        boolean operator = duties.currentDuties().contains(ModelLifecycleContract.DeliveryActorRole.RELEASE_OPERATOR)
            && writeAccess.canMaintain(tenant,planId,actor);
        List<Entry> entries = new ArrayList<>();
        List<Object> checksumParts = new ArrayList<>(List.of("model-structure-change-v1", tenant, planId, request.environment(),
            request.executionTargetKey(), runtime.dataSourceId(), runtime.database(), runtime.schema()));
        for (var item : selected) {
            var observed = actual.get(item.targetIdentifier());
            if (observed == null || !runtime.dataSourceId().equals(observed.dataSourceId())
                || !runtime.database().equals(observed.database()) || !runtime.schema().equals(observed.schema())) {
                throw invalid("目标配置或结构观测已变化，请重新生成计划");
            }
            var definition = definitions.get(item.modelSpecId());
            List<Change> changes = differences(definition, observed.structure(), item.materialization());
            var identity = ownership.get(item.modelSpecId());
            Action action = !observed.structure().exists() ? Action.CREATE
                : identity == null || !identity.matches(observed) ? Action.REVIEW_OWNERSHIP
                : changes.isEmpty() ? Action.ALIGNED : Action.SHADOW_MIGRATION_REQUIRED;
            var physical = PhysicalTarget.observed(tenant, request.environment(), properties.getAdapter(), runtime.dataSourceId(),
                observed.database(), observed.schema(), observed.table(), observed.structure().objectId());
            List<String> reasons = action == Action.REVIEW_OWNERSHIP ? List.of("MODEL_PHYSICAL_OWNERSHIP_REVIEW_REQUIRED")
                : action == Action.SHADOW_MIGRATION_REQUIRED ? List.of("MODEL_EXISTING_DATA_PRESERVED", "MODEL_MIGRATION_REQUIRES_EXPLICIT_SCOPE") : List.of();
            var previousJobs=retainedJobs.getOrDefault(item.modelSpecId(),List.of());
            Migration migration = action == Action.SHADOW_MIGRATION_REQUIRED ? migration(physical, item.modelRevision(), item.implementationChecksum(),previousJobs) : null;
            boolean canConfirm = operator && action==Action.REVIEW_OWNERSHIP && changes.isEmpty() && identity!=null
                && identity.verified() && identity.exists() && observed.structure().objectId()!=null
                && identity.database().equals(observed.database()) && identity.schema().equals(observed.schema())
                && identity.identifier().equals(observed.table())
                && (identity.dataSourceId()==null || identity.dataSourceId().equals(runtime.dataSourceId()))
                && (identity.objectId()==null || identity.objectId().equals(observed.structure().objectId()));
            entries.add(new Entry(item.publicationId(), new ModelRef(item.modelSpecId(), item.modelRevision(), item.modelChecksum()),
                item.implementationRevision(), item.implementationChecksum(), "MODEL_DEPLOYED", physical, observed.fingerprint(),
                action, List.copyOf(changes), reasons, migration, observed.inspectedAt(), identity==null ? null : identity.observationId(),
                identity==null ? null : identity.confirmationId(),canConfirm,List.copyOf(previousJobs)));
            checksumParts.add(java.util.Arrays.asList(item.publicationId(), item.modelSpecId(), item.modelRevision(), item.modelChecksum(),
                item.implementationRevision(), item.implementationChecksum(), observed.fingerprint(), action, changes,
                identity==null ? null : identity.observationId(),previousJobs));
        }
        Instant now = Instant.now();
        return new Plan(1, planId, request.environment(), request.executionTargetKey(),
            ModelPackageChecksum.compute(json.valueToTree(checksumParts)), now, now.plusSeconds(300), true, List.copyOf(entries));
    }

    private static List<Change> differences(ModelSpecContract.ModelSpecView expected, OdsSchemaDiff.Table actual, String materialization) {
        if (!actual.exists()) return expected.fields().stream().map(field -> new Change("ADD_COLUMN", field.name(), null,
            ModelFieldPhysicalTypeContract.requireSupported(field.dataType()).postgresType())).toList();
        List<Change> changes = new ArrayList<>();
        String kind = "view".equals(materialization) ? "v" : "TABLE";
        if (!kind.equals(actual.kind())) changes.add(new Change("RELATION_KIND", "", actual.kind(), kind));
        var columns = actual.columns().stream().collect(java.util.stream.Collectors.toMap(OdsSchemaDiff.Column::name, column -> column));
        for (var field : expected.fields()) {
            var before = columns.remove(field.name());
            String type = ModelFieldPhysicalTypeContract.requireSupported(field.dataType()).postgresType();
            if (before == null) changes.add(new Change("ADD_COLUMN", field.name(), null, type));
            else {
                if (before.observedUnsupported() || !ModelFieldPhysicalTypeContract.postgresTypesMatch(field.dataType(), before.dataType())) {
                    changes.add(new Change("CHANGE_TYPE", field.name(), before.dataType(), type));
                }
                if (before.nullable() != field.nullable()) changes.add(new Change("REVIEW_NULLABILITY", field.name(),
                    Boolean.toString(before.nullable()), Boolean.toString(field.nullable())));
            }
        }
        columns.values().stream().sorted(java.util.Comparator.comparing(OdsSchemaDiff.Column::name))
            .forEach(column -> changes.add(new Change("REMOVE_COLUMN", column.name(), column.dataType(), null)));
        return changes;
    }

    private static Migration migration(PhysicalTarget target, int revision, String implementationChecksum,List<RetainedJob> jobs) {
        String suffix = "_r" + revision + "_" + implementationChecksum.substring(0, 8);
        String proposed = target.identifier().substring(0, Math.min(target.identifier().length(), 63 - suffix.length())) + suffix;
        return new Migration(target, proposed, List.of("CREATE_SHADOW_STRUCTURE", "PLAN_BOUNDED_BACKFILL", "VERIFY_DATA_AND_KEYS",
            "QUIESCE_WRITERS", "SWITCH_BOUND_REFERENCES", "KEEP_ORIGINAL_TARGET"),
            List.of("DATA_RANGE", "INPUT_BATCHES", "RESOURCE_BUDGET", "VALIDATION_RULES", "WRITER_COORDINATION", "SWITCH_APPROVAL"),
            "DEPLOYMENT_ROLLBACK_IS_SEPARATE_FROM_DATA_RESTORE",List.copyOf(jobs));
    }
    private static ModelSpecException invalid(String message) {
        return new ModelSpecException("MODEL_STRUCTURE_PLAN_INVALID", message, ModelSpecException.Kind.UNPROCESSABLE);
    }
}
