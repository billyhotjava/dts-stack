package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportStagedPackageRepository.StagedPackage;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps an inspected package on the server so preview requests reference it by id (S106 F4-T01).
 *
 * <p>The staged package is bound to the inspecting tenant and actor and expires with the inspection
 * proof. Preview still verifies that proof against the loaded package, so staging adds no new trust path.
 */
@Service
public class ModelSpecImportPackageStaging {

    private final ModelSpecImportStagedPackageRepository repository;
    private final ObjectMapper objectMapper;
    private final WarehousePlanActorProvider actorProvider;
    private final String tenantId;
    private final ModelImportLimits limits;
    private final Clock clock;

    @Autowired
    public ModelSpecImportPackageStaging(
        ModelSpecImportStagedPackageRepository repository,
        ObjectMapper objectMapper,
        WarehousePlanActorProvider actorProvider,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenantId,
        ModelImportLimits limits
    ) {
        this(repository, objectMapper, actorProvider, tenantId, limits, Clock.systemUTC());
    }

    ModelSpecImportPackageStaging(
        ModelSpecImportStagedPackageRepository repository,
        ObjectMapper objectMapper,
        WarehousePlanActorProvider actorProvider,
        String tenantId,
        ModelImportLimits limits,
        Clock clock
    ) {
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper is required");
        this.actorProvider = Objects.requireNonNull(actorProvider, "actorProvider is required");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId is required").trim();
        this.limits = Objects.requireNonNull(limits, "limits is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
    }

    @Transactional
    public UUID stage(ModelPackage modelPackage, Instant expiresAt) {
        Objects.requireNonNull(modelPackage, "modelPackage is required");
        String actorId = currentActorId();
        String json;
        try {
            json = objectMapper.writeValueAsString(modelPackage);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Inspected model package cannot be staged", exception);
        }
        UUID id = UUID.randomUUID();
        repository.save(
            new StagedPackage(
                id,
                tenantId,
                actorId,
                ModelPackageChecksum.compute(modelPackage),
                json,
                json.getBytes(StandardCharsets.UTF_8).length,
                clock.instant(),
                expiresAt
            )
        );
        repository.trimActorPackages(tenantId, actorId, limits.count(Limit.STAGED_PACKAGES_PER_ACTOR));
        return id;
    }

    @Transactional(readOnly = true)
    public JsonNode load(UUID stagedPackageId) {
        if (stagedPackageId == null) {
            throw notFound();
        }
        StagedPackage staged = repository
            .findActive(stagedPackageId, tenantId, currentActorId(), clock.instant())
            .orElseThrow(ModelSpecImportPackageStaging::notFound);
        try {
            return objectMapper.readTree(staged.packageJson());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Staged model package cannot be read", exception);
        }
    }

    public int deleteExpired() {
        return repository.deleteExpired(clock.instant());
    }

    private String currentActorId() {
        WarehousePlanActorProvider.WarehousePlanActor actor = actorProvider.currentActor();
        if (actor == null || actor.ownerId() == null || actor.ownerId().isBlank()) {
            throw new ModelSpecImportPreviewException(
                "MODEL_IMPORT_ACTOR_REQUIRED",
                "Model import requires an authenticated actor",
                Kind.FORBIDDEN,
                Map.of()
            );
        }
        return actor.ownerId().trim();
    }

    /** Missing, expired, foreign-tenant and foreign-actor packages are indistinguishable to the caller. */
    private static ModelSpecImportPreviewException notFound() {
        return new ModelSpecImportPreviewException(
            "MODEL_IMPORT_STAGED_PACKAGE_NOT_FOUND",
            "暂存的导入包不存在或已过期，请重新上传 ZIP 检查",
            Kind.GONE,
            Map.of()
        );
    }
}
