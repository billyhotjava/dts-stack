package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.Semaphore;

/** Metadata-only transfers; all model writes still use canonical draft operations. */
@Service
public class ModelMetadataTransferService {
    private final ModelSpecApplicationService models;
    private final ModelSpecPlanWriteAccessPort access;
    private final AuditService audit;
    private final ObjectMapper json;
    private final ModelingDepartmentScope departments;
    private final Semaphore readers = new Semaphore(2);

    public ModelMetadataTransferService(
            ModelSpecApplicationService models,
            ModelSpecPlanWriteAccessPort access,
            AuditService audit,
            ObjectMapper json,
            ModelingDepartmentScope departments) {
        this.models = models;
        this.access = access;
        this.audit = audit;
        this.json = json;
        this.departments = departments;
    }

    public record Selection(
            @NotNull UUID modelSpecId,
            @Min(1) int revision,
            @NotBlank @Pattern(regexp = "[a-f0-9]{64}") String checksum) {}

    public record ExportCommand(@NotEmpty @Size(max = 50) List<@NotNull @Valid Selection> models) {}

    public record Bundle(byte[] bytes, String checksum) {}

    public record Inspection(ModelMetadataWorkbook.Preview preview, Map<String, UUID> operations) {}

    public Inspection inspect(
            byte[] file,
            String mode,
            int sheet,
            int header,
            String classification,
            String requestedDepartment) {
        author();
        level(classification);
        String department = departments.resolve(requestedDepartment);
        if (!readers.tryAcquire())
            throw new ModelSpecException(
                    "MODEL_METADATA_BUSY", "已有文件正在检查，请稍后重试", ModelSpecException.Kind.CONFLICT);
        try {
            var preview = ModelMetadataWorkbook.preview(file, mode, sheet, header, classification);
            for (var model : preview.models())
                for (var field : model.fields()) level(field.securityLevel());
            audit.recordAs(
                    ModelingIdentity.current().id(),
                    "MODEL_METADATA_INSPECT",
                    "modeling",
                    "MODEL_METADATA",
                    preview.sourceChecksum(),
                    "SUCCESS",
                    Map.of(
                            "checksum",
                            preview.sourceChecksum(),
                            "mode",
                            mode,
                            "models",
                            preview.models().size(),
                            "recognizedFields",
                            preview.recognizedFields().size(),
                            "classification",
                            classification),
                    Map.of());
            Map<String, UUID> operations = new LinkedHashMap<>();
            for (var model : preview.models())
                operations.put(
                        model.modelKey(),
                        UUID.nameUUIDFromBytes(
                                ("model-metadata-v1|"
                                                + ModelingIdentity.current().id()
                                                + "|"
                                                + department
                                                + "|"
                                                + preview.sourceChecksum()
                                                + "|"
                                                + model.modelKey())
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return new Inspection(preview, Map.copyOf(operations));
        } finally {
            readers.release();
        }
    }

    public byte[] template() {
        author();
        byte[] bytes = ModelMetadataWorkbook.template();
        audit.recordAs(
                ModelingIdentity.current().id(),
                "MODEL_METADATA_TEMPLATE",
                "modeling",
                "MODEL_METADATA",
                "v1",
                "SUCCESS",
                Map.of("checksum", ModelWorkbookIO.sha256(bytes)),
                Map.of());
        return bytes;
    }

    public Bundle export(String tenant, ExportCommand command) {
        author();
        if (command == null
                || command.models() == null
                || command.models().isEmpty()
                || command.models().size() > 50) throw ModelWorkbookIO.invalid("一次导出1至50个固定修订");
        var selections = command.models();
        if (selections.stream().map(s -> s.modelSpecId() + ":" + s.revision()).distinct().count()
                != selections.size()) throw ModelWorkbookIO.invalid("导出选择重复");
        access.requireOperation(
                tenant,
                selections.stream().map(Selection::modelSpecId).distinct().toList(),
                ModelingIdentity.current().id());
        List<ModelSpecView> selected = new ArrayList<>();
        int totalFields = 0;
        for (var selection : selections) {
            if (selection.revision() < 1 || selection.checksum() == null)
                throw ModelWorkbookIO.invalid("必须明确模型修订和校验和");
            var model =
                    models.revision(
                            tenant,
                            new ModelRevisionRef(selection.modelSpecId(), selection.revision()));
            if (model.compatibilityMode() != CompatibilityMode.CANONICAL
                    || !Objects.equals(selection.checksum(), model.checksum()))
                throw new ModelSpecException(
                        "MODEL_METADATA_REVISION_CHANGED",
                        "所选修订不可读取或校验和不一致，请重新选择",
                        ModelSpecException.Kind.CONFLICT);
            if ((totalFields += model.fields().size()) > 10_000)
                throw ModelWorkbookIO.invalid("一次最多导出10000个字段");
            for (var field : model.fields()) {
                var binding =
                        model.standardBindings().stream()
                                .filter(b -> b.fieldName().equals(field.name()))
                                .findFirst()
                                .orElse(null);
                level(
                        field.securityLevel() != null
                                ? field.securityLevel()
                                : binding == null ? null : binding.securityLevel());
                if (binding != null && binding.securityLevel() != null)
                    level(binding.securityLevel());
            }
            selected.add(model);
        }
        byte[] bytes = ModelMetadataExportEncoder.encode(selected, json);
        if (bytes.length > 32 * 1024 * 1024) throw ModelWorkbookIO.invalid("导出超出32MB，请缩小范围");
        String checksum = ModelWorkbookIO.sha256(bytes);
        audit.recordAs(
                ModelingIdentity.current().id(),
                "MODEL_METADATA_EXPORT",
                "modeling",
                "MODEL_METADATA",
                checksum,
                "SUCCESS",
                Map.of(
                        "models",
                        selections,
                        "checksum",
                        checksum,
                        "bytes",
                        bytes.length,
                        "fields",
                        totalFields),
                Map.of());
        return new Bundle(bytes, checksum);
    }

    private static void author() {
        if (!ModelingIdentity.isAuthor(ModelingIdentity.current()))
            throw new ModelSpecException(
                    "MODEL_METADATA_FORBIDDEN", "无模型元数据维护权限", ModelSpecException.Kind.FORBIDDEN);
    }

    private static void level(String code) {
        SecurityLevelCatalog.DataSecurityLevel level;
        try {
            level = SecurityLevelCatalog.requireDataLevel(code);
        } catch (IllegalArgumentException failure) {
            throw ModelWorkbookIO.invalid("请明确文件及字段密级后重试");
        }
        var maximum =
                SecurityLevelCatalog.maxDataLevelForPersonnel(
                        SecurityLevelCatalog.PersonnelSecurityLevel.parse(
                                ModelingIdentity.current().personnelLevel()));
        if (maximum == null || level.number() > maximum.number())
            throw new ModelSpecException(
                    "MODEL_METADATA_CLASSIFICATION_FORBIDDEN",
                    "文件或字段密级超出当前人员授权",
                    ModelSpecException.Kind.FORBIDDEN);
    }
}
