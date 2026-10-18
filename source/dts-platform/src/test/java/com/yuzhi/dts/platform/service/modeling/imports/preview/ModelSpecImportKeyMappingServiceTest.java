package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageGroupKeys;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SemanticMetadata;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanAuthorizationGuard;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelSpecImportKeyMappingServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-18T08:00:00Z");
    private static final UUID PLAN_ID = UUID.randomUUID();

    private final ModelSpecImportKeyMappingRepository repository = mock(ModelSpecImportKeyMappingRepository.class);
    private final ModelSpecImportKeyMappingService service = new ModelSpecImportKeyMappingService(
        repository,
        mock(ModelSpecImportPreviewRepository.class),
        mock(WarehousePlanAuthorizationGuard.class),
        mock(WarehousePlanActorProvider.class),
        "tenant-a",
        Clock.fixed(NOW, ZoneOffset.UTC)
    );

    @Test
    void remembersOnlyExplicitSelectionsForKeysPresentInThePackage() {
        ModelPackage modelPackage = packageWithKeys("FINANCE", new PackageGroupKeys("BUDGET", null, null));
        String projectKey = modelPackage.dbt().projectName();
        UUID domainId = UUID.randomUUID();
        UUID processId = UUID.randomUUID();

        service.remember(
            PLAN_ID,
            modelPackage,
            Map.of("FINANCE", domainId.toString(), "NOT_IN_PACKAGE", UUID.randomUUID().toString(), "model.x.y", UUID.randomUUID().toString()),
            Map.of(
                "BUSINESS_PROCESS", Map.of("BUDGET", processId.toString(), "OTHER", UUID.randomUUID().toString()),
                "DATA_MART", Map.of("BUDGET", "not-a-uuid"),
                "UNKNOWN_TYPE", Map.of("BUDGET", UUID.randomUUID().toString())
            ),
            "alice"
        );

        verify(repository).upsert("tenant-a", PLAN_ID, projectKey, "DOMAIN", "FINANCE", domainId, "alice", NOW);
        verify(repository).upsert("tenant-a", PLAN_ID, projectKey, "BUSINESS_PROCESS", "BUDGET", processId, "alice", NOW);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void recordsNothingWithoutAnActorOrProject() {
        ModelPackage modelPackage = packageWithKeys("FINANCE", null);

        service.remember(PLAN_ID, modelPackage, Map.of("FINANCE", UUID.randomUUID().toString()), Map.of(), " ");
        service.remember(null, modelPackage, Map.of("FINANCE", UUID.randomUUID().toString()), Map.of(), "alice");

        verify(repository, never()).upsert(anyString(), any(), anyString(), anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void packageKeysCollectEveryKeyTypeOnce() {
        var keys = ModelSpecImportKeyMappingService.packageKeys(packageWithKeys("FINANCE", new PackageGroupKeys("BUDGET", "PM_MART", "COST")));

        assertThat(keys.get("DOMAIN")).containsExactly("FINANCE");
        assertThat(keys.get("BUSINESS_PROCESS")).containsExactly("BUDGET");
        assertThat(keys.get("DATA_MART")).containsExactly("PM_MART");
        assertThat(keys.get("SUBJECT_DOMAIN")).containsExactly("COST");
    }

    private static ModelPackage packageWithKeys(String domainCode, PackageGroupKeys groupKeys) {
        ModelPackage base = ModelPackageFixtures.validPackage();
        List<PackageModel> models = base.models().stream().map(model -> withKeys(model, domainCode, groupKeys)).toList();
        return new ModelPackage(
            base.schemaVersion(),
            base.packageId(),
            base.packageChecksum(),
            base.dbt(),
            base.defaults(),
            base.sources(),
            base.technicalNodes(),
            models,
            base.issues()
        );
    }

    private static PackageModel withKeys(PackageModel model, String domainCode, PackageGroupKeys groupKeys) {
        SemanticMetadata current = model.semantics();
        SemanticMetadata semantics = new SemanticMetadata(
            current.modelType(),
            current.layer(),
            current.grain(),
            current.factShape(),
            current.timeSemantics(),
            domainCode,
            current.sourceRefs(),
            current.consumptionScenarios(),
            current.fieldRoles(),
            current.dimensionStrategy(),
            current.dimensionDefinitionCode(),
            current.dimensionDefinition(),
            current.overrideSource(),
            current.technicalOnly(),
            groupKeys
        );
        return new PackageModel(
            model.dbtUniqueId(),
            model.name(),
            model.description(),
            model.resourcePath(),
            model.sql(),
            model.materialization(),
            model.config(),
            model.tags(),
            model.columns(),
            model.tests(),
            model.dependencies(),
            semantics,
            model.conversion()
        );
    }
}
