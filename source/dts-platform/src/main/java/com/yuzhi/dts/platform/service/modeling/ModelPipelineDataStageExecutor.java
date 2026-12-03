package com.yuzhi.dts.platform.service.modeling;

import static com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator.boundIdentifier;

import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogRowFilterRuleRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.security.DepartmentUtils;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetKey;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetRegistrationService;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetSemanticsContract.DiscoveryState;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetSemanticsContract.LifecycleState;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetSemanticsContract.ProducerKind;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetSemanticsContract.RelationType;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationService;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory.RuntimeTarget;
import com.yuzhi.dts.platform.service.governance.QualitySqlScopeValidator;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.EventType;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.SourceKind;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.OrchestrationStage;
import com.yuzhi.dts.platform.service.modeling.ModelTransformPipeline.TargetSqlArtifact;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.CatalogBoundReadService;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.Select;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class ModelPipelineDataStageExecutor {

    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]{0,62}");
    private static final Pattern SAFE_GROUP = Pattern.compile("[A-Za-z0-9_-]{1,80}");
    private static final Pattern SAFE_BATCH = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final String STAGE_PREFIX = "dts_stage_";
    private static final String INPUT_PREFIX = "dts_input_";

    private final ModelSpecApplicationService models;
    private final ModelSpecWriteAccessPort modelAccess;
    private final ModelLifecycleRepository lifecycle;
    private final CatalogDatasetRepository datasets;
    private final CatalogAssetRegistrationService assets;
    private final CatalogClassificationService classifications;
    private final CatalogRowFilterRuleRepository rowRules;
    private final CatalogMaskingRuleRepository maskRules;
    private final DatasetRowColumnPolicyEvaluator policies;
    private final AccessChecker access;
    private final CurrentUserDeptResolver departments;
    private final DatasetDataAccessApprovalService approvals;
    private final CatalogBoundReadService reads;
    private final ModelMaterializationProperties properties;
    private final DbtTargetConnectionFactory connections;
    private final InfraDataSourceRepository sources;
    private final ModelPipelineWarehouseWriter writer;

    public ModelPipelineDataStageExecutor(
        ModelSpecApplicationService models, ModelSpecWriteAccessPort modelAccess, ModelLifecycleRepository lifecycle,
        CatalogDatasetRepository datasets, CatalogAssetRegistrationService assets, CatalogClassificationService classifications,
        CatalogRowFilterRuleRepository rowRules, CatalogMaskingRuleRepository maskRules, DatasetRowColumnPolicyEvaluator policies,
        AccessChecker access, CurrentUserDeptResolver departments, DatasetDataAccessApprovalService approvals, CatalogBoundReadService reads,
        ModelMaterializationProperties properties, DbtTargetConnectionFactory connections, InfraDataSourceRepository sources,
        ModelPipelineWarehouseWriter writer
    ) {
        this.models = models;
        this.modelAccess = modelAccess;
        this.lifecycle = lifecycle;
        this.datasets = datasets;
        this.assets = assets;
        this.classifications = classifications;
        this.rowRules = rowRules;
        this.maskRules = maskRules;
        this.policies = policies;
        this.access = access;
        this.departments = departments;
        this.approvals = approvals;
        this.reads = reads;
        this.properties = properties;
        this.connections = connections;
        this.sources = sources;
        this.writer = writer;
    }

    /** Run state stores this credential-free pin before the first data-changing stage. */
    public record TargetIdentity(UUID sourceId, String database, String credentialVersionRef, String executionTargetKey) {}
    public record WriteResult(String stageId, UUID datasetId, long rowsWritten) {}
    public record UpstreamDataset(UUID datasetId, String batchId, Long taskId, Long rowsWritten) {
        public UpstreamDataset(UUID datasetId, String batchId) {
            this(datasetId, batchId, null, null);
        }
    }

    public TargetIdentity pinTarget() {
        return identity(runtimeTarget());
    }

    public CatalogBoundReadService.ReadResult preview(
        String tenant, UUID modelSpecId, OrchestrationStage stage, Map<String, UpstreamDataset> upstreamDatasets, String activeDept, int limit
    ) {
        ModelSpecView model = models.get(tenant, modelSpecId);
        BoundGraph compiled = bindGraphReferences(stage.sql(), model, upstreamDatasets, null);
        return reads.execute(compiled.sql(), compiled.anchorDatasetId(), activeDept, limit);
    }

    /** Call after re-authorizing the execution's exact approved ingestion revision. */
    Optional<UpstreamDataset> resolveCommittedIngestionOutput(
        long taskId, long executionId, long approvedRevisionId, Map<String, Object> execution, String schema, String table
    ) {
        if (execution == null || !Long.toString(taskId).equals(String.valueOf(execution.get("taskId")))
            || !Long.toString(executionId).equals(String.valueOf(execution.get("id")))
            || !Long.toString(approvedRevisionId).equals(String.valueOf(execution.get("taskRevisionId")))
            || !"success".equalsIgnoreCase(String.valueOf(execution.get("status")))) {
            throw invalid("接入任务未提供该次执行的成功回执");
        }
        Object assetId = execution.get("targetDatasetId");
        if (assetId == null || !(execution.get("batchId") instanceof String batchId) || !SAFE_BATCH.matcher(batchId).matches()
            || !(execution.get("rowsWritten") instanceof Number rowsWritten) || rowsWritten.longValue() < 0) {
            return Optional.empty();
        }
        UUID id = UUID.fromString(assetId.toString());
        return datasets.findById(id)
            .filter(ds -> Boolean.TRUE.equals(ds.getEnabled()) && ds.getSourceId() != null
                && schema.equals(ds.getHiveDatabase()) && table.equals(ds.getHiveTable()))
            .map(ds -> new UpstreamDataset(ds.getId(), batchId, taskId, rowsWritten.longValue()));
    }

    public List<WriteResult> materialize(
        UUID pipelineRunId, String groupKey, String tenant, UUID modelSpecId, TargetIdentity pinnedTarget,
        List<TargetSqlArtifact> targets, Map<String, UpstreamDataset> upstreamDatasets, String activeDept
    ) {
        if (pipelineRunId == null || groupKey == null || !SAFE_GROUP.matcher(groupKey).matches()
            || pinnedTarget == null || targets == null || targets.isEmpty() || targets.size() > 20) {
            throw invalid("编排写入缺少有效的运行编号、目标或执行库版本");
        }
        String actor = SecurityUtils.getCurrentUserLogin().orElseThrow(() -> new AccessDeniedException("编排写入需要实际执行用户"));
        String effectiveDept = departments.resolveEffectiveActiveDept(activeDept);
        ModelSpecView owner = models.get(tenant, modelSpecId);
        modelAccess.requireOperation(tenant, List.of(modelSpecId), actor);
        RuntimeTarget runtime = runtimeTarget();
        if (!pinnedTarget.equals(identity(runtime))) {
            throw invalid("数仓连接或执行目标已变化，请重新发起编排");
        }
        List<ModelPipelineWarehouseWriter.Output> outputs = new ArrayList<>();
        Set<UUID> outputIds = new HashSet<>();
        Set<UUID> sourceIds = new HashSet<>();
        for (TargetSqlArtifact artifact : targets) {
            CatalogDataset target = requirePublishedTarget(tenant, owner, artifact, pinnedTarget, effectiveDept, actor);
            if (!outputIds.add(target.getId())) {
                throw invalid("多个输出阶段不能写入同一个目录资产");
            }
            BoundGraph bound = bindGraphReferences(artifact.sql(), owner, upstreamDatasets, pinnedTarget.sourceId());
            DataSecurityLevel targetLevel = effectiveLevel(target);
            String targetDept = DepartmentUtils.normalize(target.getOwnerDept());
            if (targetDept.isBlank() || !policies.evaluate(target, effectiveDept).rowPredicates().isEmpty()) {
                throw new AccessDeniedException("目标模型需具备明确的部门，目标表行级策略需专门的加工发布审批");
            }
            requireNoCustomPolicies(target);
            var input = reads.bindMaterialization(bound.sql(), pinnedTarget.sourceId(), effectiveDept, targetLevel.code(), targetDept);
            for (CatalogDataset source : input.datasets()) {
                requireNoCustomPolicies(source);
                DataSecurityLevel sourceLevel = effectiveLevel(source);
                if (sourceLevel.number() > targetLevel.number()
                    || (sourceLevel != DataSecurityLevel.PUBLIC && !sameDepartment(source, target))) {
                    throw new AccessDeniedException("加工输出不能降低密级或扩大部门可见范围");
                }
                sourceIds.add(source.getId());
            }
            outputs.add(new ModelPipelineWarehouseWriter.Output(
                artifact.targetNodeId(), target, artifact.fields(), input.sql(), input.datasets(), bound.batches()
            ));
        }
        if (outputIds.stream().anyMatch(sourceIds::contains)) {
            throw invalid("同批加工写入的目标表不能作为本批来源");
        }
        return writer.write(runtime, pinnedTarget, tenant, pipelineRunId, groupKey, outputs);
    }

    private RuntimeTarget runtimeTarget() {
        RuntimeTarget target = connections.resolveRuntimeTarget();
        if (target.database() == null || target.database().isBlank() || !properties.isEnabled()
            || !"postgres".equals(target.type()) || !target.jdbcUrl().startsWith("jdbc:postgresql:")
            || sources.findById(target.dataSourceId()).filter(source -> "ACTIVE".equalsIgnoreCase(source.getStatus())
                && "POSTGRESQL".equalsIgnoreCase(source.getType())).isEmpty()) {
            throw invalid("编排写入需要已启用的 PostgreSQL 模型执行库");
        }
        return target;
    }

    private TargetIdentity identity(RuntimeTarget runtime) {
        return new TargetIdentity(runtime.dataSourceId(), runtime.database(), runtime.credentialVersionRef(), properties.getExecutionTargetKey());
    }

    private CatalogDataset requirePublishedTarget(
        String tenant, ModelSpecView owner, TargetSqlArtifact artifact, TargetIdentity pin, String activeDept, String actor
    ) {
        String[] names = parseQualified(artifact.targetName());
        CatalogDataset target = exactDataset(names[0], names[1], pin.sourceId());
        var asset = assets.find(CatalogAssetType.DATASET, CatalogAssetKey.dataset(target))
            .filter(item -> target.getId().equals(item.resourceId()) && item.relationType() == RelationType.TABLE
                && item.statusAxes().discovery() == DiscoveryState.VERIFIED && item.statusAxes().lifecycle() == LifecycleState.ACTIVE
                && item.currentProducer() != null && item.currentProducer().producerKind() == ProducerKind.MODELING)
            .orElseThrow(() -> invalid("输出表须为已验证的模型目录资产"));
        UUID targetModelId = UUID.fromString(asset.currentProducer().producerId());
        ModelSpecView targetModel = models.get(tenant, targetModelId);
        if (!owner.planId().equals(targetModel.planId())) {
            throw new AccessDeniedException("编排仅可写入同一计划中已发布的模型目标");
        }
        modelAccess.requireOperation(tenant, List.of(targetModelId), actor);
        var release = lifecycle.findLatestEvent(tenant, targetModelId, targetModel.revision(), EventType.RELEASE, "PUBLISHED")
            .filter(event -> targetModel.checksum().equals(event.modelChecksum())
                && pin.executionTargetKey().equals(event.details().get("executionTargetKey"))
                && target.getId().toString().equals(String.valueOf(event.details().get("physicalAssetId"))))
            .orElseThrow(() -> invalid("输出表必须对应目标模型当前版本的正式发布记录"));
        if (!target.getHiveTable().equals(release.details().get("targetIdentifier"))) {
            throw invalid("目录中的物理表与模型发布记录不一致");
        }
        if (!access.canPerform(target, AssetAction.UPDATE) || !access.departmentAllowedExact(target, activeDept)
            || !approvals.checkDataAccess(target, DatasetDataAccessApprovalService.DataAction.QUERY, activeDept).allowed()) {
            throw new AccessDeniedException("当前用户无权写入已发布模型目标");
        }
        List<String> contract = targetModel.fields().stream().map(ModelField::name).toList();
        if (contract.isEmpty() || artifact.fields().size() != contract.size()
            || !Set.copyOf(contract).equals(Set.copyOf(artifact.fields()))) {
            throw invalid("输出字段须与目标模型的正式发布字段完全一致");
        }
        return target;
    }

    private BoundGraph bindGraphReferences(String sql, ModelSpecView model, Map<String, UpstreamDataset> stages, UUID sourceId) {
        var parsed = QualitySqlScopeValidator.parseBoundRead(sql);
        Set<BatchInput> batches = new LinkedHashSet<>();
        UUID anchorDatasetId = null;
        UUID requiredSourceId = sourceId;
        for (var scan : parsed.relations()) {
            var table = scan.table();
            if (table.getSchemaName() != null) {
                continue;
            }
            String name = boundIdentifier(table.getName());
            CatalogDataset bound;
            UpstreamDataset completed = null;
            if (name.startsWith(STAGE_PREFIX)) {
                completed = stages.get(name.substring(STAGE_PREFIX.length()));
                if (completed == null) {
                    throw invalid("缺少已提交上游阶段的目录资产");
                }
                UUID selectedSourceId = requiredSourceId;
                bound = datasets.findById(completed.datasetId())
                    .filter(ds -> Boolean.TRUE.equals(ds.getEnabled()) && ds.getSourceId() != null
                        && (selectedSourceId == null || selectedSourceId.equals(ds.getSourceId())))
                    .orElseThrow(() -> invalid("已提交的上游资产无效或不属于当前模型执行库"));
            } else if (name.startsWith(INPUT_PREFIX)) {
                String ordinal = name.substring(INPUT_PREFIX.length());
                if (!ordinal.matches("[0-9]{1,3}") || Integer.parseInt(ordinal) >= model.sourceRefs().size()) {
                    throw invalid("加工来源编号没有对应的模型输入");
                }
                var ref = model.sourceRefs().get(Integer.parseInt(ordinal));
                if (ref.kind() != SourceKind.TABLE) {
                    throw invalid("加工来源必须绑定模型中已登记的物理表");
                }
                String[] names = parseQualified(ref.ref());
                bound = exactDataset(names[0], names[1], requiredSourceId);
            } else {
                throw invalid("加工查询引用的物理表须使用明确的模式与表名");
            }
            if (table.getAlias() == null) {
                table.setAlias(new Alias(table.getName()));
            }
            table.setSchemaName(quoted(bound.getHiveDatabase()));
            table.setName(quoted(bound.getHiveTable()));
            if (completed != null && completed.batchId() != null) {
                var batch = new BatchInput(bound, completed.taskId(), completed.batchId(), completed.rowsWritten());
                ParenthesedSelect input = new ParenthesedSelect();
                try {
                    input.setSelect((Select) CCJSqlParserUtil.parse("SELECT * FROM " + table.getFullyQualifiedName()
                        + " WHERE CAST(\"_dts_task_id\" AS text) = '" + batch.taskId()
                        + "' AND CAST(\"_dts_batch_id\" AS text) = '" + batch.batchId() + "'"));
                } catch (JSQLParserException failure) {
                    throw new IllegalStateException("无法绑定已提交的接入批次", failure);
                }
                input.setAlias(table.getAlias());
                scan.replace().accept(input);
                batches.add(batch);
            }
            if (anchorDatasetId == null) {
                anchorDatasetId = bound.getId();
                requiredSourceId = bound.getSourceId();
            }
        }
        return new BoundGraph(parsed.select().toString(), anchorDatasetId, List.copyOf(batches));
    }

    private record BoundGraph(String sql, UUID anchorDatasetId, List<BatchInput> batches) {}

    record BatchInput(CatalogDataset dataset, Long taskId, String batchId, Long rowsWritten) {
        BatchInput {
            if (taskId == null || taskId <= 0 || rowsWritten == null || rowsWritten < 0 || !SAFE_BATCH.matcher(batchId).matches()) {
                throw invalid("上游接入任务缺少可信的批次及行数回执");
            }
        }
    }

    private CatalogDataset exactDataset(String schema, String table, UUID sourceId) {
        List<CatalogDataset> candidates = datasets.findByHiveDatabaseIgnoreCaseAndHiveTableIgnoreCase(schema, table).stream()
            .filter(ds -> schema.equals(ds.getHiveDatabase()) && table.equals(ds.getHiveTable()) && ds.getSourceId() != null
                && Boolean.TRUE.equals(ds.getEnabled()) && (sourceId == null || sourceId.equals(ds.getSourceId())))
            .toList();
        if (candidates.size() != 1) {
            throw invalid("物理表没有唯一且启用的目录资产");
        }
        return candidates.getFirst();
    }

    private void requireNoCustomPolicies(CatalogDataset dataset) {
        if (!rowRules.findByDataset(dataset).isEmpty() || !maskRules.findByDataset(dataset).isEmpty()) {
            throw new AccessDeniedException("设有行列访问规则的目录资产需要专门的加工发布审批");
        }
    }

    private DataSecurityLevel effectiveLevel(CatalogDataset dataset) {
        DataSecurityLevel catalog = DataSecurityLevel.parse(dataset.getClassification());
        DataSecurityLevel level = classifications.resolve("ASSET", CatalogAssetKey.dataset(dataset))
            .map(seal -> DataSecurityLevel.parse(seal.getEffectiveLevel()))
            .map(sealed -> catalog != null && catalog.number() > sealed.number() ? catalog : sealed)
            .orElse(catalog);
        if (level == null || level.number() > DataSecurityLevel.INTERNAL.number()) {
            throw new AccessDeniedException("未知或涉密级别的资产需要专门的加工发布审批");
        }
        return level;
    }

    private static boolean sameDepartment(CatalogDataset source, CatalogDataset target) {
        String sourceDept = DepartmentUtils.normalize(source.getOwnerDept());
        return !sourceDept.isBlank() && sourceDept.equals(DepartmentUtils.normalize(target.getOwnerDept()));
    }

    private static String[] parseQualified(String candidate) {
        String[] names = candidate == null ? new String[0] : candidate.split("\\.", -1);
        if (names.length != 2 || !SAFE_ID.matcher(names[0]).matches() || !SAFE_ID.matcher(names[1]).matches()) {
            throw invalid("模型物理表须使用模式名.表名");
        }
        return names;
    }

    static String quoted(String value) {
        if (value == null || !SAFE_ID.matcher(value).matches()) {
            throw invalid("物理表或字段标识符不合法");
        }
        return "\"" + value + "\"";
    }

    static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}
