package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageGroupKeys;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanAuthorizationGuard;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Remembers which target object the operator chose for each package-local grouping key (S106 F2-T01, Q2 = A).
 *
 * <p>Nothing here infers a mapping: entries are recorded only from explicit selections submitted with a
 * preview, and only for keys that actually occur in the previewed package. A re-import of the same dbt
 * project into the same plan reads them back so the operator confirms only new keys.
 */
@Service
public class ModelSpecImportKeyMappingService {

    public static final String DOMAIN = "DOMAIN";
    public static final String BUSINESS_PROCESS = "BUSINESS_PROCESS";
    public static final String DATA_MART = "DATA_MART";
    public static final String SUBJECT_DOMAIN = "SUBJECT_DOMAIN";
    public static final String DIMENSION_DEFINITION = "DIMENSION_DEFINITION";
    public static final Set<String> KEY_TYPES = Set.of(DOMAIN, BUSINESS_PROCESS, DATA_MART, SUBJECT_DOMAIN, DIMENSION_DEFINITION);
    private static final int MAX_KEY_LENGTH = 128;

    private final ModelSpecImportKeyMappingRepository repository;
    private final ModelSpecImportPreviewRepository previewRepository;
    private final WarehousePlanAuthorizationGuard authorizationGuard;
    private final WarehousePlanActorProvider actorProvider;
    private final String tenantId;
    private final Clock clock;

    @Autowired
    public ModelSpecImportKeyMappingService(
        ModelSpecImportKeyMappingRepository repository,
        ModelSpecImportPreviewRepository previewRepository,
        WarehousePlanAuthorizationGuard authorizationGuard,
        WarehousePlanActorProvider actorProvider,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenantId
    ) {
        this(repository, previewRepository, authorizationGuard, actorProvider, tenantId, Clock.systemUTC());
    }

    ModelSpecImportKeyMappingService(
        ModelSpecImportKeyMappingRepository repository,
        ModelSpecImportPreviewRepository previewRepository,
        WarehousePlanAuthorizationGuard authorizationGuard,
        WarehousePlanActorProvider actorProvider,
        String tenantId,
        Clock clock
    ) {
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.previewRepository = Objects.requireNonNull(previewRepository, "previewRepository is required");
        this.authorizationGuard = Objects.requireNonNull(authorizationGuard, "authorizationGuard is required");
        this.actorProvider = Objects.requireNonNull(actorProvider, "actorProvider is required");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId is required").trim();
        this.clock = Objects.requireNonNull(clock, "clock is required");
    }

    @Transactional(readOnly = true)
    public Map<String, Map<String, String>> find(UUID planId, String projectKey) {
        if (planId == null || projectKey == null || projectKey.isBlank()) {
            throw new ModelSpecImportPreviewException(
                "MODEL_IMPORT_REQUEST_INVALID",
                "planId and projectKey are required",
                Kind.BAD_REQUEST,
                Map.of()
            );
        }
        var plan = previewRepository
            .findPlan(tenantId, planId)
            .orElseThrow(() ->
                new ModelSpecImportPreviewException("MODEL_IMPORT_PREVIEW_NOT_FOUND", "Model import plan was not found", Kind.NOT_FOUND, null)
            );
        authorizationGuard.requirePlanRead(plan.header(), actorProvider.currentActor());
        return repository.find(tenantId, planId, projectKey.trim());
    }

    /**
     * Records the explicit selections of a successful preview. The caller has already authorised plan
     * maintenance; selections for keys absent from the package or with non-UUID targets are ignored.
     */
    @Transactional
    public void remember(
        UUID planId,
        ModelPackage modelPackage,
        Map<String, String> domainMappings,
        Map<String, Map<String, String>> keyMappings,
        String actorId
    ) {
        String projectKey = modelPackage == null || modelPackage.dbt() == null ? null : modelPackage.dbt().projectName();
        if (planId == null || projectKey == null || projectKey.isBlank() || actorId == null || actorId.isBlank()) {
            return;
        }
        Map<String, Set<String>> packageKeys = packageKeys(modelPackage);
        Instant now = clock.instant();
        Map<String, Map<String, String>> selections = new HashMap<>();
        selections.put(DOMAIN, domainMappings == null ? Map.of() : domainMappings);
        if (keyMappings != null) {
            keyMappings.forEach((type, values) -> {
                if (!DOMAIN.equals(type) && KEY_TYPES.contains(type) && values != null) {
                    selections.put(type, values);
                }
            });
        }
        selections.forEach((type, values) ->
            values.forEach((key, target) -> {
                UUID targetId = uuid(target);
                if (targetId != null && key != null && key.length() <= MAX_KEY_LENGTH && packageKeys.getOrDefault(type, Set.of()).contains(key)) {
                    repository.upsert(tenantId, planId, projectKey.trim(), type, key, targetId, actorId.trim(), now);
                }
            })
        );
    }

    /** Key type → package-local keys that occur on the package's models. */
    public static Map<String, Set<String>> packageKeys(ModelPackage modelPackage) {
        Map<String, Set<String>> result = new HashMap<>();
        List<PackageModel> models = modelPackage == null || modelPackage.models() == null ? List.of() : modelPackage.models();
        for (PackageModel model : models) {
            if (model == null || model.semantics() == null) {
                continue;
            }
            add(result, DOMAIN, model.semantics().domainCode());
            if ("DIMENSION".equals(model.semantics().modelType())) add(result, DIMENSION_DEFINITION, model.semantics().dimensionDefinitionCode());
            PackageGroupKeys keys = model.semantics().groupKeys();
            if (keys != null) {
                add(result, BUSINESS_PROCESS, keys.businessProcessKey());
                add(result, DATA_MART, keys.dataMartKey());
                add(result, SUBJECT_DOMAIN, keys.subjectDomainKey());
            }
        }
        return result;
    }

    private static void add(Map<String, Set<String>> result, String type, String key) {
        if (key != null && !key.isBlank()) {
            result.computeIfAbsent(type, ignored -> new HashSet<>()).add(key.trim());
        }
    }

    private static UUID uuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }
}
