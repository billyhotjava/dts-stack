package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationEvidenceRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves credential-free, immutable model targets; never creates or changes a physical table. */
@Service
public class ModelIngestionTargetService {
    private final ModelSpecApplicationService models;
    private final ModelLifecycleRepository implementations;
    private final ModelReleaseCandidateRepository candidates;
    private final CandidatePublicationEvidenceRepository evidence;
    private final ModelExecutionTargetCatalogResolver targets;
    private final ModelSpecPlanWriteAccessPort access;

    public ModelIngestionTargetService(ModelSpecApplicationService models, ModelLifecycleRepository implementations,
        ModelReleaseCandidateRepository candidates, CandidatePublicationEvidenceRepository evidence,
        ModelExecutionTargetCatalogResolver targets, ModelSpecPlanWriteAccessPort access) {
        this.models = models; this.implementations = implementations; this.candidates = candidates;
        this.evidence = evidence; this.targets = targets; this.access = access;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ModelSpecReader snapshots;

    /**
     * Binding a model table to an ingestion task (S10DC-237): only the dedicated ingestion rule decides, not model
     * editing rights, so a frozen plan or an edit lock never blocks writing data into a built table.
     */
    @Transactional(readOnly = true)
    public Target resolveForUser(String tenant, String actor, UUID id, String environment) {
        if (!access.ingestionBindable(tenant, List.of(id), actor).contains(id)) throw failure("MODEL_INGESTION_TARGET_FORBIDDEN", Kind.FORBIDDEN);
        var model = snapshots.get(tenant, id);
        return current(tenant, id, environment, model, null);
    }

    /**
     * The current source models this actor may bind, under the same rule as {@link #resolveForUser}.
     */
    @Transactional(readOnly = true)
    public List<ModelSpecContract.ModelSpecView> candidatesForUser(String tenant, String actor) {
        var sources = snapshots.listCanonical(tenant, ModelSpecContract.ModelType.SOURCE, ModelSpecContract.Layer.ODS);
        var allowed = access.ingestionBindable(tenant, sources.stream().map(ModelSpecContract.ModelSpecView::id).toList(), actor);
        return sources.stream().filter(model -> allowed.contains(model.id())).toList();
    }

    @Transactional(readOnly = true)
    public Target resolveCurrentForExecution(String tenant, Target currentBinding) {
        if (currentBinding == null || currentBinding.schemaVersion() != 1
            || currentBinding.modelSpecId() == null
            || currentBinding.environment() == null || currentBinding.environment().isBlank()) {
            throw failure("MODEL_INGESTION_TARGET_INVALID", Kind.BAD_REQUEST);
        }
        // Unpinned historical bindings require explicit verification/rebinding and never silently auto-follow.
        if (currentBinding.objectId() == null || currentBinding.physicalVersion() == null) {
            return currentBinding;
        }
        var model = snapshots.get(tenant, currentBinding.modelSpecId());
        Target latest = current(tenant, currentBinding.modelSpecId(), currentBinding.environment(), model, null);
        if (!Objects.equals(latest.dataSourceId(), currentBinding.dataSourceId())
            || !Objects.equals(latest.databaseName(), currentBinding.databaseName())
            || !Objects.equals(latest.schemaName(), currentBinding.schemaName())
            || !Objects.equals(latest.tableName(), currentBinding.tableName())) {
            throw failure("MODEL_INGESTION_TARGET_STALE", Kind.CONFLICT);
        }
        if (latest.objectId() == null || latest.physicalVersion() == null) {
            return currentBinding;
        }
        return latest;
    }

    @Transactional(readOnly = true)
    public Target validateForExecution(String tenant, Target expected) {
        if (expected == null || expected.schemaVersion() != 1 || expected.modelSpecId() == null || expected.candidateId() == null || expected.environment() == null || expected.environment().isBlank()) {
            throw failure("MODEL_INGESTION_TARGET_INVALID", Kind.BAD_REQUEST);
        }
        // Service-authenticated endpoint validates an existing exact physical target; it never creates a model or borrows an owner.
        Target actual = current(tenant, expected.modelSpecId(), expected.environment(), snapshots.get(tenant, expected.modelSpecId()), expected.candidateId());
        // Old bindings keep their original validation contract, but cannot emit automatic readiness evidence until rebound with physical pins.
        if(expected.objectId()==null && expected.physicalVersion()==null)actual=actual.withoutPhysicalPin();
        if (!actual.equals(expected)) {
            if (odsTargets != null && schemas != null && expected.objectId()!=null && expected.physicalVersion()!=null
                    && actual.withoutPhysicalPin().equals(expected.withoutPhysicalPin())
                    && odsTargets.transferredBinding(tenant,expected.modelSpecId(),expected.physicalVersion(),expected.objectId(),
                        expected.dataSourceId(),expected.databaseName(),expected.schemaName(),expected.tableName())) {
                var observed=schemas.inspect(List.of(expected.tableName())).get(expected.tableName());
                if (observed!=null && expected.objectId().equals(observed.structure().objectId())
                        && expected.dataSourceId().equals(observed.dataSourceId()) && expected.databaseName().equals(observed.database())
                        && expected.schemaName().equals(observed.schema())) return expected;
            }
            throw failure("MODEL_INGESTION_TARGET_STALE", Kind.CONFLICT);
        }
        return actual;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.repository.modeling.OdsRebuildRepository rebuilds;

    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.repository.modeling.OdsPreparationRepository odsTargets;
    @org.springframework.beans.factory.annotation.Autowired
    private OdsTargetSchemaInspector schemas;

    private Target current(String tenant, UUID id, String environment, ModelSpecContract.ModelSpecView model, UUID boundCandidateId) {
        if (rebuilds!=null && rebuilds.active(tenant,id)) throw failure("ODS_TARGET_REBUILDING",Kind.CONFLICT);
        if (environment == null || environment.isBlank()) throw failure("MODEL_INGESTION_TARGET_INVALID", Kind.BAD_REQUEST);
        if (model.modelType() != ModelSpecContract.ModelType.SOURCE || model.layer() != ModelSpecContract.Layer.ODS) {
            throw failure("MODEL_INGESTION_TARGET_REQUIRES_ODS", Kind.UNPROCESSABLE);
        }
        // The deployed candidate owns the write contract; design and implementation heads may advance independently.
        var selected = boundCandidateId == null
            ? candidates.findLatestForIngestionTarget(tenant, model.planId(), id, environment)
            : candidates.find(tenant, boundCandidateId);
        var candidate = selected
            .filter(item -> model.planId().equals(item.planId()) && environment.equals(item.environment()))
            .filter(item -> item.entries().stream().anyMatch(entry -> id.equals(entry.modelSpecId())))
            .orElseThrow(() -> failure(boundCandidateId == null ? "MODEL_INGESTION_TARGET_NOT_MATERIALIZED" : "MODEL_INGESTION_TARGET_STALE", Kind.CONFLICT));
        var entry = candidate.entries().stream().filter(item -> id.equals(item.modelSpecId())).findFirst().orElseThrow();
        var deployed = model.revision() == entry.revision() && Objects.equals(model.checksum(), entry.checksum())
            ? model : snapshots.revision(tenant, new ModelSpecContract.ModelRevisionRef(id, entry.revision()));
        if (!Objects.equals(deployed.id(), id) || !Objects.equals(deployed.planId(), candidate.planId()) ||
            deployed.revision() != entry.revision() || !Objects.equals(deployed.checksum(), entry.checksum()) ||
            deployed.modelType() != ModelSpecContract.ModelType.SOURCE || deployed.layer() != ModelSpecContract.Layer.ODS) {
            throw failure("MODEL_INGESTION_TARGET_STALE", Kind.CONFLICT);
        }
        var physical = evidence.requireCurrentForModel(candidate, id, false);
        if (physical.modelRevision() != entry.revision() || !Objects.equals(physical.modelChecksum(), entry.checksum()) ||
            physical.relationType() != PhysicalRelationInspector.ExpectedRelationType.TABLE) {
            throw failure("MODEL_INGESTION_TARGET_STALE", Kind.CONFLICT);
        }
        var target = targets.resolve(candidate);
        Long objectId=null;UUID physicalVersion=null;
        if(odsTargets!=null && schemas!=null) {
            var registered=odsTargets.targets(target.sourceId(),physical.databaseName(),physical.schemaName(),List.of(physical.identifier()))
                .stream().filter(t->tenant.equals(t.tenantId())&&id.equals(t.modelId())&&candidate.executionTargetKey().equals(t.executionTargetKey())).findFirst();
            if(registered.isPresent()) {
                var current=schemas.inspect(List.of(physical.identifier())).get(physical.identifier());
                var owned=registered.orElseThrow();
                // Older registrations stored the full DDL fingerprint, including downstream views.
                if (current == null || !Objects.equals(owned.objectId(), current.structure().objectId())
                        || !(owned.fingerprint().equals(current.ingestionFingerprint())
                                || owned.fingerprint().equals(current.fingerprint())))
                    throw failure("MODEL_INGESTION_TARGET_STALE",Kind.CONFLICT);
                objectId=owned.objectId();physicalVersion=owned.physicalVersion();
            }
        }
        var observedColumns = physical.actualColumns().stream().collect(
            java.util.stream.Collectors.toMap(PhysicalRelationInspector.PhysicalColumn::name, column -> column));
        var columns = deployed.fields().stream().map(field -> {
            var observed = observedColumns.get(field.name());
            if (observed == null) throw failure("MODEL_INGESTION_TARGET_STALE", Kind.CONFLICT);
            return new Column(field.name(), OdsSchemaDiff.physicalType(observed.dataType()), observed.nullable(),
                field.role() == ModelSpecContract.FieldRole.KEY);
        }).toList();
        return new Target(1, id, deployed.revision(), deployed.checksum(), physical.implementationRevision(), physical.implementationChecksum(),
            environment, candidate.id(), physical.pipelineRunGroupId(), target.sourceId(), physical.databaseName(), physical.schemaName(), physical.identifier(),
            columns,objectId,physicalVersion);
    }

    /** Shown as is on the binding page and in failed ingestion runs, so each reason names what to do next. */
    private static ModelReleaseCandidateException failure(String code, Kind kind) {
        String message = switch (code) {
            case "MODEL_INGESTION_TARGET_FORBIDDEN" -> "只能关联本部门的模型表；院级数据角色可以关联全部模型表";
            case "MODEL_INGESTION_TARGET_NOT_MATERIALIZED" -> "该模型还没有可用的贴源表，请先在数据建模中构建贴源表，并确认执行环境";
            case "MODEL_INGESTION_TARGET_STALE" -> "模型表的部署记录或实际结构已变化，请重新选择已部署的模型表";
            case "MODEL_INGESTION_TARGET_REQUIRES_ODS" -> "只能关联贴源层（ODS）的模型表";
            case "ODS_TARGET_REBUILDING" -> "贴源表正在重建，请完成后再试";
            default -> "模型目标不存在、版本已变化或不满足接入条件，请重新选择已物化贴源表";
        };
        return new ModelReleaseCandidateException(code, message, kind);
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record Target(int schemaVersion, UUID modelSpecId, int modelRevision, String modelChecksum, int implementationRevision,
        String implementationChecksum, String environment, UUID candidateId, UUID runGroupId, UUID dataSourceId,
        String databaseName, String schemaName, String tableName, List<Column> columns, Long objectId,UUID physicalVersion) {
        public Target(int schemaVersion,UUID modelSpecId,int modelRevision,String modelChecksum,int implementationRevision,
            String implementationChecksum,String environment,UUID candidateId,UUID runGroupId,UUID dataSourceId,
            String databaseName,String schemaName,String tableName,List<Column> columns) {
            this(schemaVersion,modelSpecId,modelRevision,modelChecksum,implementationRevision,implementationChecksum,
                environment,candidateId,runGroupId,dataSourceId,databaseName,schemaName,tableName,columns,null,null);
        }
        public Target withoutPhysicalPin(){
            return new Target(schemaVersion,modelSpecId,modelRevision,modelChecksum,implementationRevision,implementationChecksum,
                environment,candidateId,runGroupId,dataSourceId,databaseName,schemaName,tableName,columns);
        }
        public Target { columns = List.copyOf(columns == null ? List.of() : columns); }
    }
    public record Column(String name, String dataType, boolean nullable, boolean primaryKey) {}
}
