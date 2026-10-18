package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportStagedPackageRepository.StagedPackage;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ModelSpecImportPackageStagingTest {

    private static final Instant NOW = Instant.parse("2026-10-18T08:00:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ModelSpecImportStagedPackageRepository repository = mock(ModelSpecImportStagedPackageRepository.class);
    private final WarehousePlanActorProvider actorProvider = mock(WarehousePlanActorProvider.class);
    private final ModelSpecImportPackageStaging staging = new ModelSpecImportPackageStaging(
        repository,
        objectMapper,
        actorProvider,
        "tenant-a",
        ModelImportLimits.fromConfigured(Map.of("staged-packages-per-actor", 3L)),
        Clock.fixed(NOW, ZoneOffset.UTC)
    );

    @Test
    void stagesTheCanonicalPackageForTheActorAndTrimsOlderInspections() throws Exception {
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor("alice", "dept"));
        var modelPackage = ModelPackageFixtures.validPackage();
        Instant expiresAt = NOW.plusSeconds(1800);

        UUID id = staging.stage(modelPackage, expiresAt);

        ArgumentCaptor<StagedPackage> saved = ArgumentCaptor.forClass(StagedPackage.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().id()).isEqualTo(id);
        assertThat(saved.getValue().tenantId()).isEqualTo("tenant-a");
        assertThat(saved.getValue().actorId()).isEqualTo("alice");
        assertThat(saved.getValue().packageChecksum()).isEqualTo(ModelPackageChecksum.compute(modelPackage));
        assertThat(saved.getValue().expiresAt()).isEqualTo(expiresAt);
        assertThat(ModelPackageChecksum.compute(objectMapper.readTree(saved.getValue().packageJson())))
            .isEqualTo(ModelPackageChecksum.compute(modelPackage));
        verify(repository).trimActorPackages("tenant-a", "alice", 3);
    }

    @Test
    void loadIsScopedToTheCurrentActorAndReportsMissingPackagesAsGone() {
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor("bob", "dept"));
        UUID id = UUID.randomUUID();
        when(repository.findActive(eq(id), eq("tenant-a"), eq("bob"), any())).thenReturn(Optional.empty());

        Throwable failure = catchThrowable(() -> staging.load(id));

        assertThat(failure).isInstanceOfSatisfying(ModelSpecImportPreviewException.class, error -> {
            assertThat(error.code()).isEqualTo("MODEL_IMPORT_STAGED_PACKAGE_NOT_FOUND");
            assertThat(error.kind()).isEqualTo(Kind.GONE);
        });
        verify(repository).findActive(id, "tenant-a", "bob", NOW);
    }
}
