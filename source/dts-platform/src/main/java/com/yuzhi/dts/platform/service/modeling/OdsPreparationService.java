package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.ModelMaterializationProperties;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.modeling.OdsPreparationRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.etl.DbtConfigService;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.ResolvedModel;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Shared SOURCE/ODS preparation used by manual and imported materialization. Preview does not
 * change tables; its only write re-registers ownership of a table the platform itself created
 * for the same model when that registration was lost (see {@link #recoverOwnCreation}).
 */
@Service
public class OdsPreparationService {
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(OdsPreparationService.class);
    private static final String CREATION_MARKER = "dts:ods:";
    private final OdsTargetSchemaInspector schemas;
    private final OdsPreparationRepository registry;
    private final DbtConfigService config;
    private final ModelMaterializationProperties properties;
    private final ModelSpecReader models;
    private final ModelLifecycleRepository implementations;
    private final ModelSpecPlanWriteAccessPort access;
    private final AuditService audit;
    private final ObjectMapper json;

    public OdsPreparationService(
            OdsTargetSchemaInspector schemas,
            OdsPreparationRepository registry,
            DbtConfigService config,
            ModelMaterializationProperties properties,
            ModelSpecReader models,
            ModelLifecycleRepository implementations,
            ModelSpecPlanWriteAccessPort access,
            AuditService audit,
            ObjectMapper json) {
        this.schemas = schemas;
        this.registry = registry;
        this.config = config;
        this.properties = properties;
        this.models = models;
        this.implementations = implementations;
        this.access = access;
        this.audit = audit;
        this.json = json;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.repository.modeling.OdsRebuildRepository rebuilds;

    private OdsNativeStructureCreator creator;
    private org.springframework.transaction.support.TransactionTemplate recoveryTransactions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void useCreationRecovery(
            OdsNativeStructureCreator creator,
            org.springframework.transaction.PlatformTransactionManager transactions) {
        this.creator = creator;
        var template = new org.springframework.transaction.support.TransactionTemplate(transactions);
        // Preview runs inside read-only plan transactions; the recovery commits on its own.
        template.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.recoveryTransactions = template;
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(value = "reasons", allowGetters = true)
    public record Preparation(
            UUID modelSpecId,
            String modelName,
            UUID dataSourceId,
            String executionTargetKey,
            String databaseName,
            String schemaName,
            String tableName,
            Long objectId,
            String fingerprint,
            @com.fasterxml.jackson.annotation.JsonIgnore String ingestionFingerprint,
            String definitionChecksum,
            boolean managed,
            UUID physicalVersion,
            String dataState,
            OdsSchemaDiff.Action action,
            List<OdsSchemaDiff.Column> declaredColumns,
            List<OdsSchemaDiff.Column> actualColumns,
            List<OdsSchemaDiff.Change> changes,
            List<String> blockers,
            Instant inspectedAt) {
        /** Plain text for each blocker, in the same order; the single source the UI shows. */
        @com.fasterxml.jackson.annotation.JsonProperty("reasons")
        public List<String> reasons() {
            return OdsBlockerText.texts(blockers);
        }

        public Preparation {
            declaredColumns = List.copyOf(declaredColumns);
            actualColumns = List.copyOf(actualColumns);
            changes = List.copyOf(changes);
            blockers = List.copyOf(blockers);
        }

        public String targetRelation() {
            return databaseName + "." + schemaName + "." + tableName;
        }

        public String fence() {
            return modelSpecId
                    + "|"
                    + fingerprint
                    + "|"
                    + definitionChecksum
                    + "|"
                    + managed
                    + "|"
                    + physicalVersion
                    + "|"
                    + dataState
                    + "|"
                    + action
                    + "|"
                    + blockers;
        }
    }

    public List<Preparation> preview(String tenant, List<ResolvedModel> resolved) {
        List<ResolvedModel> ods =
                resolved.stream()
                        .filter(node -> structure(node.model(), node.implementation()))
                        .toList();
        if (ods.isEmpty()) return List.of();
        if (ods.size() > 500)
            throw failure(
                    "ODS_PREVIEW_LIMIT",
                    "单次最多检查500张贴源表",
                    ModelReleaseCandidateException.Kind.BAD_REQUEST);
        var target = config.loadRuntimeConfig();
        var names =
                ods.stream()
                        .map(node -> tableName(node.implementation()))
                        .distinct()
                        .sorted()
                        .toList();
        var observations = new LinkedHashMap<String, OdsTargetSchemaInspector.Observation>();
        for (int offset = 0; offset < names.size(); offset += 100)
            observations.putAll(
                    schemas.inspect(names.subList(offset, Math.min(names.size(), offset + 100))));
        var registered =
                registry.targets(
                        target.targetDataSourceId(), target.database(), target.schema(), names);
        var unconfirmed = registry.unconfirmedIngestion(tenant, properties.getExecutionTargetKey(),
                ods.stream().map(node -> node.model().id()).distinct().toList());
        var duplicates =
                ods.stream()
                        .collect(
                                java.util.stream.Collectors.groupingBy(
                                        n -> tableName(n.implementation()),
                                        java.util.stream.Collectors.counting()));
        List<Preparation> result = new ArrayList<>();
        for (var node : ods) {
            String name = tableName(node.implementation());
            var observed =
                    Objects.requireNonNull(observations.get(name), "Missing ODS observation");
            if (!Objects.equals(target.database(), observed.database())
                    || !Objects.equals(target.schema(), observed.schema())) {
                throw failure(
                        "ODS_EXECUTION_TARGET_CHANGED",
                        "数仓目标已变化，请重新检查",
                        ModelReleaseCandidateException.Kind.CONFLICT);
            }
            var ownership =
                    registered.stream()
                            .filter(t -> t.table().equals(name))
                            .findFirst()
                            .orElse(null);
            var holding =
                    ownership == null
                            ? OdsPreparationRepository.Holding.FREE
                            : ownership.holding(
                                    tenant,
                                    node.model().id(),
                                    properties.getExecutionTargetKey(),
                                    observed.structure().objectId());
            if (holding == OdsPreparationRepository.Holding.FREE) ownership = null;
            List<OdsSchemaDiff.Column> expected = columns(node.model(), node.implementation(), implementations);
            if ((ownership == null || ownership.objectId() == null) && duplicates.get(name) == 1) {
                var recovered = recoverOwnCreation(tenant, node, target, name, observed, expected);
                if (recovered != null) {
                    ownership = recovered;
                    holding = OdsPreparationRepository.Holding.OWN;
                }
            }
            boolean ownerMatches = holding == OdsPreparationRepository.Holding.OWN;
            // A pre-CREATE reservation is not proof that a table appearing later belongs to this model.
            boolean managed = ownerMatches
                    && (!observed.structure().exists() || ownership.objectId() != null);
            var plan = OdsSchemaDiff.plan(expected, observed.structure(), managed);
            List<String> blockers = new ArrayList<>(plan.blockers());
            if (holding == OdsPreparationRepository.Holding.OTHER) blockers.add("ODS_TARGET_ALREADY_OWNED");
            if (rebuilds != null && rebuilds.active(tenant, node.model().id()))
                blockers.add("ODS_TARGET_REBUILDING");
            if (duplicates.get(name) > 1) blockers.add("ODS_TARGET_DUPLICATE");
            if (managed
                    && ownership.objectId() != null
                    && !Objects.equals(ownership.objectId(), observed.structure().objectId())) {
                blockers.add("ODS_PHYSICAL_OBJECT_CHANGED");
            }
            boolean revealActual =
                    managed
                            || ModelingIdentity.optional()
                                    .map(ModelingIdentity::institute)
                                    .orElse(false);
            if (!revealActual && observed.structure().exists())
                blockers = new ArrayList<>(List.of("ODS_TARGET_OWNERSHIP_REQUIRED"));
            String definition = definitionChecksum(node, expected);
            result.add(
                    new Preparation(
                            node.model().id(),
                            node.model().name(),
                            target.targetDataSourceId(),
                            properties.getExecutionTargetKey(),
                            target.database(),
                            target.schema(),
                            name,
                            revealActual ? observed.structure().objectId() : null,
                            observed.fingerprint(),
                            observed.ingestionFingerprint(),
                            definition,
                            managed,
                            managed ? ownership.physicalVersion() : null,
                            managed ? (unconfirmed.contains(node.model().id()) ? "WAITING_INGESTION" : ownership.dataState()) : plan.dataState(),
                            blockers.isEmpty() ? plan.action() : OdsSchemaDiff.Action.BLOCKED,
                            expected,
                            revealActual ? observed.structure().columns() : List.of(),
                            blockers.isEmpty() ? plan.changes() : List.of(),
                            blockers,
                            observed.inspectedAt()));
        }
        return List.copyOf(result);
    }

    /**
     * Restores the ownership record of a table this platform created for the same model when the
     * record was lost (2026-11-02: DDL committed on its own connection while the metadata write
     * rolled back). Only an exact match is recovered: the table comment carries a CREATE approval
     * of this tenant and model, and the table already matches the current definition without any
     * change. Anything else keeps the explicit adoption path. Failures leave preview unchanged.
     */
    private OdsPreparationRepository.Target recoverOwnCreation(
            String tenant,
            ResolvedModel node,
            DbtConfigService.DbtWorkspaceConfig target,
            String name,
            OdsTargetSchemaInspector.Observation observed,
            List<OdsSchemaDiff.Column> expected) {
        var structure = observed.structure();
        if (creator == null
                || recoveryTransactions == null
                || !structure.exists()
                || !"TABLE".equals(structure.kind())
                || structure.objectId() == null) return null;
        var reuse = OdsSchemaDiff.plan(expected, structure, true);
        if (reuse.action() != OdsSchemaDiff.Action.REUSE || !reuse.blockers().isEmpty()) return null;
        UUID modelId = node.model().id();
        try {
            String marker =
                    creator.creationMarker(
                            target.targetDataSourceId(), target.database(), target.schema(), name);
            if (marker == null || !marker.startsWith(CREATION_MARKER)) return null;
            UUID approval;
            try {
                approval = UUID.fromString(marker.substring(CREATION_MARKER.length()));
            } catch (IllegalArgumentException malformed) {
                return null;
            }
            if (!registry.createdFor(tenant, modelId, approval)) return null;
            String dataState = schemas.hasRows(name) ? "EXISTING_UNVERIFIED" : "WAITING_INGESTION";
            Boolean claimed =
                    recoveryTransactions.execute(
                            status ->
                                    registry.claim(
                                            tenant,
                                            modelId,
                                            target.targetDataSourceId(),
                                            properties.getExecutionTargetKey(),
                                            target.database(),
                                            target.schema(),
                                            name,
                                            structure.objectId(),
                                            observed.ingestionFingerprint(),
                                            "ODS_CREATION_RECOVERY",
                                            dataState));
            if (!Boolean.TRUE.equals(claimed)) return null;
            String relation = target.database() + "." + target.schema() + "." + name;
            LOG.info(
                    "event=ods_creation_ownership_recovered model={} target={} approval={} dataState={}",
                    modelId,
                    relation,
                    approval,
                    dataState);
            audit.recordAs(
                    ModelingIdentity.optional().map(user -> user.id()).orElse("system"),
                    "ODS_TARGET_RECOVER",
                    "modeling",
                    "MODEL",
                    modelId.toString(),
                    "SUCCESS",
                    Map.of(
                            "target", relation,
                            "approvalId", approval.toString(),
                            "dataState", dataState),
                    Map.of());
            return registry
                    .targets(
                            target.targetDataSourceId(),
                            target.database(),
                            target.schema(),
                            List.of(name))
                    .stream()
                    .filter(t -> t.table().equals(name))
                    .findFirst()
                    .orElse(null);
        } catch (RuntimeException failure) {
            LOG.warn(
                    "event=ods_creation_ownership_recovery_failed model={} table={} reason={}",
                    modelId,
                    name,
                    failure.toString());
            return null;
        }
    }

    public Preparation inspectForUser(String tenant, UUID modelId) {
        return preview(tenant, List.of(editable(tenant, modelId))).getFirst();
    }

    /**
     * Explicitly records ownership of an existing table. Does not ALTER it or claim its data is
     * ready.
     */
    @org.springframework.transaction.annotation.Transactional
    public Preparation adopt(
            String tenant, UUID modelId, String fingerprint, String confirmedTarget) {
        var node = editable(tenant, modelId);
        var before = preview(tenant, List.of(node)).getFirst();
        if (!ModelingIdentity.institute(ModelingIdentity.current()))
            throw failure(
                    "ODS_ADOPTION_FORBIDDEN",
                    "需数仓管理范围授权才能确认旧表归属",
                    ModelReleaseCandidateException.Kind.FORBIDDEN);
        if (!Objects.equals(fingerprint, before.fingerprint())
                || !Objects.equals(confirmedTarget, before.targetRelation())
                || before.objectId() == null) {
            throw failure(
                    "ODS_ADOPTION_STALE",
                    "请重新检查并完整确认目标表名",
                    ModelReleaseCandidateException.Kind.CONFLICT);
        }
        if (!registry.claim(
                tenant,
                modelId,
                before.dataSourceId(),
                before.executionTargetKey(),
                before.databaseName(),
                before.schemaName(),
                before.tableName(),
                before.objectId(),
                before.ingestionFingerprint(),
                ModelingIdentity.current().id(),
                "EXISTING_UNVERIFIED")) {
            throw failure(
                    "ODS_TARGET_ALREADY_OWNED",
                    "该物理表已有管理归属，不能直接接管",
                    ModelReleaseCandidateException.Kind.CONFLICT);
        }
        audit.recordAs(
                ModelingIdentity.current().id(),
                "ODS_TARGET_ADOPT",
                "modeling",
                "MODEL",
                modelId.toString(),
                "SUCCESS",
                Map.of("target", before.targetRelation(), "fingerprint", before.fingerprint()),
                Map.of());
        return preview(tenant, List.of(node)).getFirst();
    }

    @org.springframework.transaction.annotation.Transactional
    public Preparation confirmData(String tenant, UUID modelId, String fingerprint) {
        var node = editable(tenant, modelId);
        var before = preview(tenant, List.of(node)).getFirst();
        if (!"EXISTING_UNVERIFIED".equals(before.dataState())
                || !before.managed()
                || before.action() != OdsSchemaDiff.Action.REUSE
                || !before.blockers().isEmpty()
                || before.objectId() == null
                || !Objects.equals(fingerprint, before.fingerprint())) {
            throw failure(
                    "ODS_DATA_CONFIRMATION_STALE",
                    "结构或归属尚未就绪，请重新检查",
                    ModelReleaseCandidateException.Kind.CONFLICT);
        }
        if (!schemas.hasRows(before.tableName()))
            throw failure(
                    "ODS_EMPTY_DATA_EVIDENCE_REQUIRED",
                    "空表需由已完成接入提供有效零行证据，不能直接人工确认",
                    ModelReleaseCandidateException.Kind.CONFLICT);
        if (!registry.claim(
                tenant,
                modelId,
                before.dataSourceId(),
                before.executionTargetKey(),
                before.databaseName(),
                before.schemaName(),
                before.tableName(),
                before.objectId(),
                before.ingestionFingerprint(),
                ModelingIdentity.current().id(),
                before.dataState())) {
            throw failure(
                    "ODS_TARGET_ALREADY_OWNED",
                    "目标表管理归属已变化",
                    ModelReleaseCandidateException.Kind.CONFLICT);
        }
        var target =
                registry.targets(
                                before.dataSourceId(),
                                before.databaseName(),
                                before.schemaName(),
                                List.of(before.tableName()))
                        .getFirst();
        registry.confirmData(target.id(), before.ingestionFingerprint(), ModelingIdentity.current().id());
        audit.recordAs(
                ModelingIdentity.current().id(),
                "ODS_DATA_CONFIRM",
                "modeling",
                "MODEL",
                modelId.toString(),
                "SUCCESS",
                Map.of("fingerprint", fingerprint, "confirmation", "USER_CONFIRMED_EXISTING_DATA"),
                Map.of());
        return preview(tenant, List.of(node)).getFirst();
    }

    public void approve(
            String tenant, UUID candidateId, List<Preparation> preparations, String actor) {
        for (var p : preparations) {
            if (!p.blockers().isEmpty())
                throw failure(
                        "ODS_PREPARATION_BLOCKED",
                        "ODS检查含阻断项",
                        ModelReleaseCandidateException.Kind.UNPROCESSABLE);
            try {
                registry.approve(
                        tenant,
                        candidateId,
                        p.modelSpecId(),
                        p.fingerprint(),
                        p.definitionChecksum(),
                        p.action().name(),
                        p.objectId(),
                        json.writeValueAsString(p),
                        actor);
            } catch (JsonProcessingException failure) {
                throw new IllegalStateException("ODS_PREPARATION_ENCODING_FAILED", failure);
            }
        }
    }

    private ResolvedModel editable(String tenant, UUID id) {
        String actor = ModelingIdentity.current().id();
        access.requireOperation(tenant, List.of(id), actor);
        var model = models.get(tenant, id);
        if (!access.canEdit(tenant, id, actor)
                || !access.canMaintain(tenant, model.planId(), actor)) {
            throw failure(
                    "ODS_TARGET_FORBIDDEN",
                    "无权维护该模型的目标表",
                    ModelReleaseCandidateException.Kind.FORBIDDEN);
        }
        var implementation =
                implementations
                        .findImplementation(tenant, id)
                        .orElseThrow(
                                () ->
                                        failure(
                                                "ODS_IMPLEMENTATION_REQUIRED",
                                                "请先提交加工配置",
                                                ModelReleaseCandidateException.Kind.UNPROCESSABLE));
        if (!structure(model, implementation))
            throw failure(
                    "ODS_STRUCTURE_REQUIRED",
                    "该操作仅适用于结构型贴源表",
                    ModelReleaseCandidateException.Kind.UNPROCESSABLE);
        return new ResolvedModel(model, implementation, null);
    }

    public static boolean structure(
            ModelSpecContract.ModelSpecView model,
            ModelLifecycleContract.ImplementationView implementation) {
        return model.modelType() == ModelSpecContract.ModelType.SOURCE
                && model.layer() == ModelSpecContract.Layer.ODS
                && ModelSchemaOnlySupport.isSchemaOnly(implementation);
    }

    private static String tableName(ModelLifecycleContract.ImplementationView implementation) {
        Object name = implementation.settings().get("targetPhysicalName");
        if (!(name instanceof String value) || !value.matches("[a-z_][a-z0-9_]{0,62}"))
            throw new IllegalArgumentException("ODS_TARGET_IDENTIFIER_INVALID");
        return value;
    }

    /**
     * The structure dbt will build or verify. An imported (DBT) structure declares it in its model
     * SQL; packages imported before 2026-11-02 lack the {@code odsColumns} copy, so it is read from
     * that SQL rather than guessed from the logical field types (which lost identity, defaults and
     * lengths and made dbt reject the table it then found).
     */
    static List<OdsSchemaDiff.Column> columns(
            ModelSpecContract.ModelSpecView model,
            ModelLifecycleContract.ImplementationView implementation,
            ModelLifecycleRepository artifacts) {
        var generated = (ModelLifecycleContract.GeneratedInput) implementation.inputs().getFirst();
        Object declared = generated.config().get("odsColumns");
        if (declared == null && "DBT".equals(generated.generatorType())) {
            declared =
                    OdsDeclaredColumns.fromModelSql(
                            artifacts == null
                                    ? null
                                    : artifacts.compiledModelSql(implementation).orElse(null));
        }
        Map<String, Map<?, ?>> byName = new LinkedHashMap<>();
        if (declared instanceof List<?> values)
            for (Object item : values) {
                if (!(item instanceof Map<?, ?> value)
                        || !(value.get("name") instanceof String name)
                        || byName.put(name, value) != null) {
                    throw new IllegalArgumentException("ODS_DECLARED_COLUMNS_INVALID");
                }
            }
        return model.fields().stream()
                .map(
                        field -> {
                            var column = byName.get(field.name());
                            String type =
                                    column == null
                                            ? OdsSchemaDiff.physicalType(field.dataType())
                                            : String.valueOf(column.get("data_type"));
                            boolean generatedKey =
                                    column != null && Boolean.TRUE.equals(column.get("identity"));
                            String defaultValue =
                                    column == null || column.get("default") == null
                                            ? null
                                            : String.valueOf(column.get("default"));
                            return new OdsSchemaDiff.Column(
                                    field.name(),
                                    type,
                                    Boolean.TRUE.equals(field.nullable()),
                                    field.role() == ModelSpecContract.FieldRole.KEY,
                                    generatedKey ? "GENERATED" : "NONE",
                                    defaultValue);
                        })
                .toList();
    }

    private static ModelReleaseCandidateException failure(
            String code, String message, ModelReleaseCandidateException.Kind kind) {
        return new ModelReleaseCandidateException(code, message, kind);
    }

    private String definitionChecksum(ResolvedModel node, List<OdsSchemaDiff.Column> expected) {
        var value = json.createObjectNode();
        value.put("version", 1);
        value.put("modelRevision", node.model().revision());
        value.put("modelChecksum", node.model().checksum());
        value.put("implementationRevision", node.implementation().implementationRevision());
        value.put("implementationChecksum", node.implementation().implementationChecksum());
        var fields = value.putArray("columns");
        for (var field : expected) {
            var column = fields.addObject();
            column.put("name", field.name());
            column.put("type", field.dataType());
            column.put("nullable", field.nullable());
            column.put("primaryKey", field.primaryKey());
            column.put("generation", field.generation());
            if (field.defaultValue() == null) column.putNull("default");
            else column.put("default", field.defaultValue());
        }
        return hash(value.toString());
    }

    private static String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
