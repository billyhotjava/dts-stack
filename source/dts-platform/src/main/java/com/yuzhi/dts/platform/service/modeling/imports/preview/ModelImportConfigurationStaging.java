package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecPlanWriteAccessPort;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ConfigurationReference;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewRequest;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Freezes the operator's configuration on the existing actor-bound package; preview jobs carry only its hash. */
@Service
public class ModelImportConfigurationStaging {
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private final ModelSpecImportStagedPackageRepository repository;
    private final ModelSpecPlanWriteAccessPort plans;
    private final WarehousePlanActorProvider actors;
    private final ObjectMapper mapper;
    private final String tenant;
    private final Clock clock = Clock.systemUTC();

    public ModelImportConfigurationStaging(ModelSpecImportStagedPackageRepository repository, ModelSpecPlanWriteAccessPort plans,
        WarehousePlanActorProvider actors, ObjectMapper mapper,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.repository = repository;
        this.plans = plans;
        this.actors = actors;
        this.mapper = mapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).enable(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        this.tenant = tenant;
    }

    /** The HTTP facade verifies the inspection proof before storing this unexpanded configuration. */
    @Transactional
    public ConfigurationReference freeze(PreviewRequest request) {
        if (request == null || request.stagedPackageId() == null || request.context() == null
            || request.context().planId() == null || request.configuration() != null || request.repreviewRunId() != null
            || request.modelPackage() != null && !request.modelPackage().isNull()) {
            throw invalid("配置快照必须引用当前检查后的暂存包");
        }
        String actor = actor();
        if (!plans.canMaintain(tenant, request.context().planId(), actor)) throw unavailable();
        try {
            String json = mapper.writeValueAsString(request);
            int bytes = json.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_BYTES) throw invalid("配置超过 16 MiB，请缩小单次导入范围");
            String hash = ModelPackageChecksum.sha256Text(json);
            if (!repository.saveConfiguration(request.stagedPackageId(), tenant, actor, hash, json, bytes, clock.instant())) throw unavailable();
            return new ConfigurationReference(request.stagedPackageId(), hash);
        } catch (JsonProcessingException failure) {
            throw invalid("无法保存导入确认配置");
        }
    }

    @Transactional(readOnly = true)
    public PreviewRequest load(ConfigurationReference reference) {
        if (reference == null || reference.stagedPackageId() == null || reference.hash() == null
            || !reference.hash().matches("[0-9a-f]{64}")) throw unavailable();
        String json = repository.findConfiguration(reference.stagedPackageId(), tenant, actor(), reference.hash(), clock.instant())
            .orElseThrow(ModelImportConfigurationStaging::unavailable);
        try {
            PreviewRequest request = mapper.readValue(json, PreviewRequest.class);
            if (!reference.stagedPackageId().equals(request.stagedPackageId()) || request.configuration() != null) throw unavailable();
            if (!reference.hash().equals(ModelPackageChecksum.sha256Text(mapper.writeValueAsString(request)))) throw unavailable();
            if (request.context() == null || !plans.canMaintain(tenant, request.context().planId(), actor())) throw unavailable();
            return request;
        } catch (JsonProcessingException failure) {
            throw invalid("导入配置无法读取，请重新确认配置");
        }
    }

    private String actor() {
        var actor = actors.currentActor();
        if (actor == null || actor.ownerId() == null || actor.ownerId().isBlank()) throw unavailable();
        return actor.ownerId().trim();
    }

    private static ModelSpecImportPreviewException invalid(String message) {
        return new ModelSpecImportPreviewException("MODEL_IMPORT_REQUEST_INVALID", message, Kind.BAD_REQUEST, Map.of());
    }

    private static ModelSpecImportPreviewException unavailable() {
        return new ModelSpecImportPreviewException("MODEL_IMPORT_CONFIGURATION_STALE",
            "导入配置已变化、过期或不可访问，请重新确认配置后生成预览", Kind.GONE, Map.of());
    }
}
