package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort.SourceFieldDetails;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort.SourceStatus;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Stateless metadata preview. It never initializes a plan, writes a model or queries source data. */
@Service
public class ModelFieldSourcePreviewService {
    private final CatalogSourceReferenceReadPort catalog;
    private final ModelSpecSourceValidationPort physical;
    private final ModelSpecApplicationService models;
    private final WarehousePlanActorProvider actors;
    private final com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository repository;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;
    public ModelFieldSourcePreviewService(CatalogSourceReferenceReadPort catalog, ModelSpecSourceValidationPort physical,
        ModelSpecApplicationService models, WarehousePlanActorProvider actors,
        com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository repository, com.fasterxml.jackson.databind.ObjectMapper mapper) {
        this.catalog = catalog; this.physical = physical; this.models = models; this.actors = actors; this.repository = repository; this.mapper = mapper;
    }
    public record Request(String kind, UUID tableId, UUID planId, UUID sourceBindingId, String resolvedVersion,
        UUID modelSpecId, Integer revision, String checksum, UUID ownerModelSpecId, Integer ownerRevision, String ownerChecksum,
        String expectedVersion, ModelType targetModelType) {}
    public record Field(String name, String rawType, String modelType, Boolean nullable, String comment,
        String securityLevel, List<String> warnings) {}
    /** Design references carry logical identity, never executable implementation evidence. */
    public sealed interface SourceInput permits PhysicalReference, UpstreamReference {}
    public record PhysicalReference(UUID sourceBindingId, String resolvedVersion) implements SourceInput {
        public PhysicalReference { new PhysicalAssetInput(sourceBindingId, resolvedVersion); }
    }
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties({"implementationRevision", "implementationChecksum", "dbtUniqueId"})
    public record UpstreamReference(UUID modelSpecId, int revision, String checksum) implements SourceInput {
        public UpstreamReference {
            if (modelSpecId == null || revision < 1 || checksum == null || !checksum.matches("[a-fA-F0-9]{64}")) {
                throw new IllegalArgumentException("A fixed model revision and checksum are required");
            }
        }
    }
    public record Preview(String version, InputMode inputMode, SourceInput input, boolean canAssociate,
        String reason, List<Field> fields) {}
    public Preview preview(String tenant, Request request) {
        var actor = actors.currentActor();
        if (actor == null || actor.ownerId() == null) throw error("MODEL_FIELD_SOURCE_FORBIDDEN", "请登录后读取来源", ModelSpecException.Kind.FORBIDDEN);
        if (request == null || request.kind() == null) throw error("MODEL_FIELD_SOURCE_REQUEST_INVALID", "请选择来源", ModelSpecException.Kind.BAD_REQUEST);
        ModelType targetType = request.targetModelType();
        if (request.ownerModelSpecId() != null) {
            var owner = models.get(tenant, request.ownerModelSpecId());
            targetType = owner.modelType();
            if (request.planId() != null && !request.planId().equals(owner.planId())) throw invalid();
            if (!Objects.equals(request.ownerRevision(), owner.revision()) || !Objects.equals(request.ownerChecksum(), owner.checksum()))
                throw changed();
        }
        List<SourceFieldDetails> details;
        String version;
        InputMode mode = null;
        SourceInput input = null;
        String reason = null;
        switch (request.kind()) {
            case "CATALOG_TABLE" -> {
                if (request.tableId() == null) throw invalid();
                var before = catalog.resolveTable(request.tableId(), actor.ownerDepartmentId());
                if (before.status() != SourceStatus.AVAILABLE) throw unavailable();
                details = catalog.readFieldDetails(request.tableId(), actor.ownerDepartmentId());
                var after = catalog.resolveTable(request.tableId(), actor.ownerDepartmentId());
                if (!before.equals(after)) throw changed();
                version = before.schemaFingerprint();
                reason = "目录表或视图可复制结构；建立对应关系请先在维护来源中登记";
            }
            case "PHYSICAL_ASSET" -> {
                if (request.planId() == null || request.sourceBindingId() == null || request.resolvedVersion() == null) throw invalid();
                details = physical.readFields(tenant, request.planId(), request.sourceBindingId(), request.resolvedVersion()).stream()
                    .map(field -> new SourceFieldDetails(field.name(), field.dataType(), field.nullable(), null, null)).toList();
                version = request.resolvedVersion(); mode = InputMode.PHYSICAL_ASSET;
                input = new PhysicalReference(request.sourceBindingId(), version);
                if (details.isEmpty()) throw unavailable();
                var binding = repository.findSourceBinding(tenant, request.planId(), request.sourceBindingId()).orElse(null);
                if (binding != null && "CATALOG_TABLE".equals(binding.sourceType()) && binding.locatorJson() != null) {
                    try {
                        var locator = mapper.readTree(binding.locatorJson());
                        UUID table = UUID.fromString(locator.path("assetId").asText());
                        var rich = catalog.readFieldDetails(table, actor.ownerDepartmentId());
                        var physicalFields = physical.readFields(tenant, request.planId(), request.sourceBindingId(), request.resolvedVersion());
                        if (rich.size() != physicalFields.size() || rich.stream().anyMatch(field -> physicalFields.stream().noneMatch(simple ->
                            Objects.equals(field.name(), simple.name()) && Objects.equals(field.dataType(), simple.dataType()) && Objects.equals(field.nullable(), simple.nullable())))) throw changed();
                        details = rich;
                    } catch (java.io.IOException | IllegalArgumentException malformed) { throw unavailable(); }
                }
            }
            case "UPSTREAM_MODEL" -> {
                if (request.modelSpecId() == null || request.revision() == null) throw invalid();
                var model = models.revision(tenant, new ModelRevisionRef(request.modelSpecId(), request.revision()));
                if (!Objects.equals(model.checksum(), request.checksum())) throw changed();
                details = model.fields().stream().map(field -> new SourceFieldDetails(field.name(), field.dataType(), field.nullable(),
                    field.displayName(), field.securityLevel())).toList();
                version = model.checksum(); mode = InputMode.UPSTREAM_MODEL;
                input = new UpstreamReference(model.id(), model.revision(), model.checksum());
                if (!ModelImplementationInputPolicy.allowsImplementationUpstream(targetType, model)) {
                    input = null; reason = "当前模型类型不支持使用该上游模型作为加工来源";
                }
            }
            default -> throw invalid();
        }
        if (input != null && (targetType == null || !ModelImplementationInputPolicy.supportedInputModesByModelType().get(targetType).contains(mode))) {
            input = null; reason = "当前模型类型不支持此来源方式，可复制结构作为参考";
        }
        if (details.isEmpty()) throw unavailable();
        if (details.size() > 500) throw error("MODEL_FIELD_SOURCE_TOO_LARGE", "该来源超过 500 个字段，请先缩小来源结构", ModelSpecException.Kind.UNPROCESSABLE);
        var evidence = mapper.createObjectNode().put("sourceVersion", version);
        evidence.set("fields", mapper.valueToTree(details));
        version = com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum.compute(evidence);
        if (request.expectedVersion() != null && !Objects.equals(request.expectedVersion(), version)) throw changed();
        return new Preview(version, mode, input, input != null, reason, details.stream().map(field -> {
            var conversion = ModelFieldImportTypes.inspect(field.dataType(), field.nullable());
            var level = com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel.parse(field.securityLevel());
            return new Field(field.name(), field.dataType(), conversion.modelType(), field.nullable(), field.comment(),
                level == null ? null : level.code(), conversion.warnings());
        }).toList());
    }
    private static ModelSpecException invalid() { return error("MODEL_FIELD_SOURCE_REQUEST_INVALID", "来源请求不完整", ModelSpecException.Kind.BAD_REQUEST); }
    private static ModelSpecException unavailable() { return error("MODEL_FIELD_SOURCE_UNAVAILABLE", "来源不可见、已变化或缺少字段元数据，请重新读取", ModelSpecException.Kind.UNPROCESSABLE); }
    private static ModelSpecException changed() { return error("MODEL_FIELD_SOURCE_CHANGED", "模型或来源版本已变化，请保留草稿并重新读取", ModelSpecException.Kind.CONFLICT); }
    private static ModelSpecException error(String code, String message, ModelSpecException.Kind kind) { return new ModelSpecException(code, message, kind); }
}
