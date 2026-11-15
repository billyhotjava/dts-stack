package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Durable design-phase inputs in the existing authoring draft store, with independent optimistic locking. */
@Service
public class ModelDefinitionInputsService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ModelSourceFieldsService sourceFields;
    private final ModelFieldSourcePreviewService previews;
    private final com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftAuditRecorder audit;

    public ModelDefinitionInputsService(JdbcTemplate jdbc, ObjectMapper mapper, ModelSourceFieldsService sourceFields,
        com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftAuditRecorder audit, ModelFieldSourcePreviewService previews) {
        this.jdbc = jdbc; this.mapper = mapper; this.sourceFields = sourceFields; this.audit = audit; this.previews = previews;
    }
    public record Saved(JsonNode value, String etag) {}
    private record Row(String snapshot, String etag, String hash, int revision, String checksum, UUID id) {}
    private List<Row> rows(String tenant, UUID modelId, String actor, boolean lock) {
        return jdbc.query("""
            select model_spec_snapshot::text, etag, request_hash, base_model_revision, base_model_checksum, id
            from modeling_dbt_implementation_draft where tenant_id=? and model_spec_id=? and actor_id=? and draft_phase='DEFINITION'
            """ + (lock ? " for update" : ""), (rs, index) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5), rs.getObject(6, UUID.class)), tenant, modelId, actor);
    }
    @Transactional(readOnly = true)
    public Saved load(String tenant, String actor, ModelSpecView owner) {
        var rows = rows(tenant, owner.id(), actor, false);
        if (rows.isEmpty()) return null;
        if (rows.getFirst().revision() != owner.revision() || !Objects.equals(rows.getFirst().checksum(), owner.checksum())) return new Saved(null, rows.getFirst().etag());
        var row = rows.getFirst();
        try { return new Saved(mapper.readTree(row.snapshot()).get("definitionInputs"), row.etag()); }
        catch (java.io.IOException invalid) { throw new IllegalStateException("Invalid stored definition draft", invalid); }
    }
    public void requireModernClient(String tenant, UUID modelId) {
        Integer count = jdbc.queryForObject("select count(*) from modeling_dbt_implementation_draft where tenant_id=? and model_spec_id=? and draft_phase='DEFINITION'", Integer.class, tenant, modelId);
        if (count != null && count > 0) throw conflict("当前模型含已保存的来源对应关系，请刷新客户端后重试");
    }
    @Transactional
    public Saved save(String tenant, String actor, ModelSpecView owner, JsonNode value, String expectedEtag, boolean replayed) {
        if (actor == null || actor.isBlank()) throw new ModelSpecException("MODEL_DEFINITION_INPUTS_FORBIDDEN", "请登录后保存", ModelSpecException.Kind.FORBIDDEN);
        if (value == null || value.isNull()) {
            var existing = rows(tenant, owner.id(), actor, true);
            if (!existing.isEmpty()) {
                if (!Objects.equals(expectedEtag, existing.getFirst().etag())) throw conflict("来源对应关系已被更新，请重新打开模型");
                jdbc.update("delete from modeling_dbt_implementation_draft where tenant_id=? and model_spec_id=? and actor_id=? and draft_phase='DEFINITION' and etag=?", tenant, owner.id(), actor, expectedEtag);
                audit("MODELING_DBT_DRAFT_SAVE", existing.getFirst().id(), tenant, actor, owner, null);
            } else if (expectedEtag != null) throw conflict("来源对应关系版本不存在，请重新打开模型");
            return null;
        }
        validate(tenant, owner, value);
        String hash = hash(value.toString());
        var existing = rows(tenant, owner.id(), actor, true);
        if (!existing.isEmpty()) {
            var row = existing.getFirst();
            if (replayed) {
                if (!row.hash().equals(hash) || row.revision() != owner.revision() || !row.checksum().equals(owner.checksum())) throw conflict("该保存操作已用于另一份来源配置，请重新打开模型");
                return new Saved(value, row.etag());
            }
            if (!Objects.equals(expectedEtag, row.etag())) throw conflict("来源对应关系已被更新，请保留当前编辑并重新打开模型");
        } else if (expectedEtag != null) throw conflict("来源对应关系版本不存在，请重新打开模型");
        String etag = UUID.randomUUID().toString();
        ObjectNode snapshot = mapper.createObjectNode().put("schemaVersion", 2);
        snapshot.set("definitionInputs", value);
        UUID id = existing.isEmpty() ? UUID.randomUUID() : existing.getFirst().id();
        if (existing.isEmpty()) {
            jdbc.update("""
                insert into modeling_dbt_implementation_draft
                (id,tenant_id,plan_id,model_spec_id,actor_id,base_model_revision,base_model_checksum,idempotency_key,request_hash,
                 source_bundle_snapshot,model_spec_snapshot,projection_summary,authoring_origin,status,etag,expires_at,artifact_count,created_date,last_modified_date,draft_phase)
                values (?,?,?,?,?,?,?,?,?,null,?::jsonb,'{}'::jsonb,'SYSTEM_GENERATED','DRAFT',?,null,0,current_timestamp,current_timestamp,'DEFINITION')
                """, id, tenant, owner.planId(), owner.id(), actor, owner.revision(), owner.checksum(), "definition:" + id, hash, snapshot.toString(), etag);
        } else {
            int updated = jdbc.update("""
                update modeling_dbt_implementation_draft set base_model_revision=?,base_model_checksum=?,request_hash=?,model_spec_snapshot=?::jsonb,
                etag=?,last_modified_date=current_timestamp where tenant_id=? and model_spec_id=? and actor_id=? and draft_phase='DEFINITION' and etag=?
                """, owner.revision(), owner.checksum(), hash, snapshot.toString(), etag, tenant, owner.id(), actor, expectedEtag);
            if (updated != 1) throw conflict("来源对应关系保存冲突，请重新打开模型");
        }
        audit(existing.isEmpty() ? "MODELING_DBT_DRAFT_CREATE" : "MODELING_DBT_DRAFT_SAVE", id, tenant, actor, owner, value);
        return new Saved(value, etag);
    }
    private void audit(String action, UUID draftId, String tenant, String actor, ModelSpecView owner, JsonNode value) {
        var payload = new java.util.LinkedHashMap<String,Object>();
        payload.put("correlationId", com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftCorrelation.currentOrCreate());
        payload.put("tenantId", tenant); payload.put("actorId", actor); payload.put("modelSpecId", owner.id());
        payload.put("planId", owner.planId()); payload.put("draftId", draftId); payload.put("draftPhase", "DEFINITION");
        payload.put("baseModelRevision", owner.revision()); payload.put("baseModelChecksum", owner.checksum());
        payload.put("fileCount", 0); payload.put("mappingCount", value == null ? 0 : value.path("fieldMappings").size());
        payload.put("inputs", value == null ? List.of() : mapper.convertValue(value.path("inputs"), List.class));
        audit.recordSuccess(action, draftId.toString(), java.util.Map.copyOf(payload));
    }
    /** Once a complete authoring snapshot is saved, it is the single editable source of mappings. */
    @Transactional
    public void promoteToImplementation(String tenant, String actor, UUID modelId, JsonNode snapshot) {
        JsonNode visual = snapshot == null ? null : snapshot.get("visualImplementation");
        if (visual == null || !visual.path("inputs").isArray() || !visual.path("fieldMappings").isArray()) return;
        jdbc.update("delete from modeling_dbt_implementation_draft where tenant_id=? and model_spec_id=? and actor_id=? and draft_phase='DEFINITION'", tenant, modelId, actor);
    }

    private void validate(String tenant, ModelSpecView owner, JsonNode value) {
        if (value.toString().length() > 262144 || !value.isObject() || value.path("schemaVersion").asInt() != 1 || !value.path("inputs").isArray()
            || value.path("inputs").size() > 200 || !value.path("fieldMappings").isArray() || value.path("fieldMappings").size() > 500) throw invalid();
        InputMode mode;
        List<ModelFieldSourcePreviewService.SourceInput> inputs;
        try {
            mode = InputMode.valueOf(value.path("inputMode").asText());
            if (mode == InputMode.GENERATED) throw invalid();
            Class<? extends ModelFieldSourcePreviewService.SourceInput> type = mode == InputMode.PHYSICAL_ASSET
                ? ModelFieldSourcePreviewService.PhysicalReference.class : ModelFieldSourcePreviewService.UpstreamReference.class;
            inputs = java.util.stream.StreamSupport.stream(value.path("inputs").spliterator(), false)
                .map(node -> (ModelFieldSourcePreviewService.SourceInput) mapper.convertValue(node, type)).toList();
        } catch (IllegalArgumentException malformed) {
            var failure = invalid();
            failure.initCause(malformed);
            throw failure;
        }
        if (owner.modelType() == null || !ModelImplementationInputPolicy.supportedInputModesByModelType().get(owner.modelType()).contains(mode)
            || new java.util.HashSet<>(inputs).size() != inputs.size()) throw invalid();
        if (mode == InputMode.PHYSICAL_ASSET) {
            var declared = owner.sourceRefs().stream().map(ref -> new ModelFieldSourcePreviewService.PhysicalReference(ref.sourceBindingId(), ref.resolvedVersion())).collect(java.util.stream.Collectors.toSet());
            if (!declared.equals(new java.util.HashSet<>(inputs))) throw invalid();
            List<ImplementationInput> physicalInputs = inputs.stream().map(ModelFieldSourcePreviewService.PhysicalReference.class::cast)
                .map(pin -> (ImplementationInput) new PhysicalAssetInput(pin.sourceBindingId(), pin.resolvedVersion())).toList();
            var directory = sourceFields.directory(tenant, owner, mode, physicalInputs);
            if (!directory.issues().isEmpty()) throw new ModelSpecException("MODEL_DEFINITION_SOURCE_CHANGED", "来源已变化或无权访问，请重新读取", ModelSpecException.Kind.CONFLICT, directory.issues());
        } else {
            var declared = owner.dependsOn().stream().collect(java.util.stream.Collectors.toMap(ModelSpecContract.ModelRevisionRef::modelSpecId, ModelSpecContract.ModelRevisionRef::revision));
            if (declared.size() != inputs.size() || inputs.stream().map(ModelFieldSourcePreviewService.UpstreamReference.class::cast).anyMatch(pin ->
                Objects.equals(pin.modelSpecId(), owner.id()) || !Objects.equals(declared.get(pin.modelSpecId()), pin.revision()))) throw invalid();
        }
        java.util.Map<String,String> sourceLevels = new java.util.HashMap<>();
        for (int index = 0; index < inputs.size(); index++) {
            if (mode == InputMode.PHYSICAL_ASSET && value.path("fieldMappings").isEmpty()) break;
            var physical = inputs.get(index) instanceof ModelFieldSourcePreviewService.PhysicalReference pin ? pin : null;
            var upstream = inputs.get(index) instanceof ModelFieldSourcePreviewService.UpstreamReference pin ? pin : null;
            var preview = previews.preview(tenant, new ModelFieldSourcePreviewService.Request(
                physical == null ? "UPSTREAM_MODEL" : "PHYSICAL_ASSET", null, owner.planId(),
                physical == null ? null : physical.sourceBindingId(), physical == null ? null : physical.resolvedVersion(),
                upstream == null ? null : upstream.modelSpecId(), upstream == null ? null : upstream.revision(), upstream == null ? null : upstream.checksum(),
                owner.id(), owner.revision(), owner.checksum(), null, owner.modelType()));
            if (!preview.canAssociate()) throw invalid();
            for (var field : preview.fields()) sourceLevels.put("src_" + index + "." + field.name(), field.securityLevel());
        }
        java.util.Set<String> targets = new java.util.HashSet<>();
        for (JsonNode mapping : value.path("fieldMappings")) {
            String target = mapping.path("targetField").asText();
            String source = mapping.path("sourceField").asText();
            if (!targets.add(target) || owner.fields().stream().noneMatch(field -> field.name().equals(target))) throw invalid();
            try { new FieldMapping(source, target); } catch (IllegalArgumentException invalidMapping) { throw invalid(); }
            boolean exists = sourceLevels.containsKey(source);
            if (!exists) throw invalid();
            var targetField = owner.fields().stream().filter(field -> field.name().equals(target)).findFirst().orElseThrow();
            int targetLevel = com.yuzhi.dts.common.security.SecurityLevelCatalog.dataRank(targetField.securityLevel());
            int sourceLevel = com.yuzhi.dts.common.security.SecurityLevelCatalog.dataRank(sourceLevels.get(source));
            if (targetLevel < 0 || targetLevel < sourceLevel) throw new ModelSpecException("MODEL_DEFINITION_CLASSIFICATION_CONFLICT",
                "字段 " + target + " 的密级未确认或低于来源，请在字段显示设置中检查", ModelSpecException.Kind.UNPROCESSABLE);
        }
    }
    private static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }
    private static ModelSpecException invalid() { return new ModelSpecException("MODEL_DEFINITION_INPUTS_INVALID", "来源或字段对应关系不合法，请重新检查", ModelSpecException.Kind.UNPROCESSABLE); }
    private static ModelSpecException conflict(String message) { return new ModelSpecException("MODEL_DEFINITION_INPUTS_CONFLICT", message, ModelSpecException.Kind.CONFLICT); }
}
