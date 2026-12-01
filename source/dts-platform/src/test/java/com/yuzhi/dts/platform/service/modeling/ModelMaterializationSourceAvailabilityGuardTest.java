package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationAvailabilityPinRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationAvailabilityPinRepository.AvailabilityPin;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationAvailabilityPinRepository.PinnedSnapshot;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.InputSnapshot;
import com.yuzhi.dts.platform.repository.modeling.ModelMaterializationSourceSnapshotRepository.SourceBindingDescriptor;
import com.yuzhi.dts.platform.service.catalog.CatalogMaterializationSourceAvailabilityPort;
import com.yuzhi.dts.platform.service.catalog.CatalogMaterializationSourceAvailabilityPort.CurrentSource;
import com.yuzhi.dts.platform.service.catalog.CatalogMaterializationSourceAvailabilityPort.ExpectedSource;
import com.yuzhi.dts.platform.service.catalog.CatalogMaterializationSourceAvailabilityPort.SourceDescriptor;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetType;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.SourceKind;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.SourceRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.SourceRole;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ModelMaterializationSourceAvailabilityGuardTest {

    private static final UUID CANDIDATE = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID PLAN = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final UUID MODEL = UUID.fromString("30000000-0000-0000-0000-000000000003");
    private static final UUID SOURCE = UUID.fromString("40000000-0000-0000-0000-000000000004");
    private static final UUID DISPATCH = UUID.fromString("50000000-0000-0000-0000-000000000005");
    private static final Instant NOW = Instant.parse("2026-08-01T10:00:00Z");

    private final ModelMaterializationSourceSnapshotRepository snapshots = mock(
        ModelMaterializationSourceSnapshotRepository.class
    );
    private final ModelSpecSourceValidationPort sourceValidation = mock(ModelSpecSourceValidationPort.class);
    private final CatalogMaterializationSourceAvailabilityPort catalogAvailability = mock(
        CatalogMaterializationSourceAvailabilityPort.class
    );
    private final ModelMaterializationAvailabilityPinRepository pins = mock(
        ModelMaterializationAvailabilityPinRepository.class
    );
    private final OperationalModelDependencies dependencies = mock(OperationalModelDependencies.class);
    private ModelMaterializationSourceAvailabilityGuard guard;

    @BeforeEach
    void setUp() {
        guard = new ModelMaterializationSourceAvailabilityGuard(
            snapshots,
            sourceValidation,
            catalogAvailability,
            pins,
            new ObjectMapper()
        );
        org.springframework.test.util.ReflectionTestUtils.setField(guard, "operationalDependencies", dependencies);
    }

    @Test
    void currentPhysicalSourcePassesAtTheExecutionBoundary() {
        InputSnapshot physical = physical(MODEL);
        when(snapshots.findCandidateInputs("tenant-a", CANDIDATE, 4)).thenReturn(List.of(physical));
        when(sourceValidation.isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1"))
            .thenReturn(true);

        assertThatCode(() -> guard.requireCandidateCurrent("tenant-a", CANDIDATE, 4)).doesNotThrowAnyException();

        verify(sourceValidation).isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1");
    }

    @Test
    void resolvesExactSourceAndTableFromTheVersionBoundDispatchInput() {
        when(snapshots.findDispatchInputs(DISPATCH)).thenReturn(List.of(physical(MODEL)));
        when(sourceValidation.isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1"))
            .thenReturn(true);
        when(sourceValidation.resolveCurrentBindingForExecutionCompiler("tenant-a", PLAN, SOURCE, "source-version-1"))
            .thenReturn(Optional.of(new SourceRef(
                SourceKind.TABLE,
                "public.prjdemo_ods_project_task_clean",
                Layer.ODS,
                SourceRole.PRIMARY,
                null,
                null,
                null,
                0,
                SOURCE,
                "source-version-1"
            )));

        assertThat(guard.pinnedDispatchSources(DISPATCH)).containsExactly(
            new ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition(
                SOURCE,
                "source-version-1",
                "public",
                "public",
                "prjdemo_ods_project_task_clean"
            )
        );
        verify(sourceValidation).resolveCurrentBindingForExecutionCompiler(
            "tenant-a",
            PLAN,
            SOURCE,
            "source-version-1"
        );
    }

    @Test
    void operationalSourcesUseFixedRunSnapshots() {
        when(snapshots.findOperationalInputs(DISPATCH)).thenReturn(List.of(physical(MODEL)));
        when(sourceValidation.isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1")).thenReturn(true);
        when(sourceValidation.resolveCurrentBindingForExecutionCompiler("tenant-a", PLAN, SOURCE, "source-version-1"))
            .thenReturn(Optional.of(new SourceRef(SourceKind.TABLE, "public.sales", Layer.ODS, SourceRole.PRIMARY,
                null, null, null, 0, SOURCE, "source-version-1")));

        assertThat(guard.pinnedOperationalSources(DISPATCH)).containsExactly(
            new ModelMaterializationSourceAvailabilityGuard.PinnedSourceDefinition(SOURCE, "source-version-1", "public", "public", "sales")
        );
        verify(snapshots).findOperationalInputs(DISPATCH);
        org.mockito.Mockito.verifyNoMoreInteractions(snapshots);
    }

    @Test
    void operationalUpstreamCannotFallBackToTheCurrentPublishedHead() {
        UUID upstream = UUID.randomUUID();
        InputSnapshot root = new InputSnapshot("tenant-a", PLAN, MODEL, 2, "a".repeat(64), "UPSTREAM_MODEL",
            "[{\"modelSpecId\":\"" + upstream + "\",\"revision\":3,\"checksum\":\"" + "b".repeat(64) + "\",\"implementationRevision\":4,\"implementationChecksum\":\"" + "c".repeat(64) + "\",\"dbtUniqueId\":\"model.dts.upstream\"}]", "[]", 4, "c".repeat(64), "model.dts.upstream");
        when(snapshots.findOperationalInputs(DISPATCH)).thenReturn(List.of(root));
        var pin = new OperationalModelDependencies.Pin(upstream, 3, "b".repeat(64), 4, "c".repeat(64), "model.dts.upstream");
        when(dependencies.resolve(DISPATCH, "tenant-a", PLAN, List.of(pin))).thenThrow(
            new PlanExecutionException("MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE", "上游缺少物理计算结果", PlanExecutionException.Kind.CONFLICT));

        assertThatThrownBy(() -> guard.pinnedOperationalSources(DISPATCH))
            .isInstanceOf(PlanExecutionException.class)
            .hasMessageContaining("物理计算结果");
        verify(dependencies).resolve(DISPATCH, "tenant-a", PLAN, List.of(pin));
        verify(snapshots).findOperationalInputs(DISPATCH);
        org.mockito.Mockito.verifyNoMoreInteractions(snapshots);
    }

    @Test
    void externalModelIsVerifiedAsAPhysicalDependencyWithoutTraversingItsOriginalSources() {
        UUID upstream = UUID.randomUUID();
        var pin = new OperationalModelDependencies.Pin(upstream, 3, "b".repeat(64), 4, "c".repeat(64), "model.dts.upstream");
        InputSnapshot root = new InputSnapshot("tenant-a", PLAN, MODEL, 2, "a".repeat(64), "UPSTREAM_MODEL",
            "[{\"modelSpecId\":\"" + upstream + "\",\"revision\":3,\"checksum\":\"" + "b".repeat(64)
            + "\",\"implementationRevision\":4,\"implementationChecksum\":\"" + "c".repeat(64)
            + "\",\"dbtUniqueId\":\"model.dts.upstream\"}]", "[]", 1, "d".repeat(64), "model.dts.child");
        when(snapshots.findOperationalInputs(DISPATCH)).thenReturn(List.of(root));
        var artifact = new com.yuzhi.dts.platform.service.etl.DbtScopedProjectService.CandidateArtifact(
            "models/.dts-pinned-dependencies/upstream.sql", "e".repeat(64), "select * from \"warehouse\".\"dwd\".\"upstream\"");
        when(dependencies.resolve(DISPATCH, "tenant-a", PLAN, List.of(pin))).thenReturn(List.of(artifact));

        var inputs = guard.pinnedOperationalInputs(DISPATCH);
        assertThat(inputs.sources()).isEmpty();
        assertThat(inputs.dependencies()).containsExactly(artifact);
        verify(snapshots).findOperationalInputs(DISPATCH);
        org.mockito.Mockito.verifyNoMoreInteractions(snapshots);
        org.mockito.Mockito.verifyNoInteractions(sourceValidation, catalogAvailability);
    }

    @Test
    void partialGeneratedRunUsesApprovedPhysicalUpstreamWithoutTraversingItsSources() {
        UUID omitted = UUID.randomUUID();
        var approved = new OperationalModelDependencies.Pin(omitted, 3, "b".repeat(64), 4, "c".repeat(64), "model.dts.upstream");
        var root = new InputSnapshot("tenant-a", PLAN, MODEL, 2, "a".repeat(64), "GENERATED",
            "[{\"generatorType\":\"SQL\"}]", "[]", 1, "d".repeat(64), "model.dts.child");
        when(snapshots.findOperationalInputs(DISPATCH)).thenReturn(List.of(root));
        var artifact = OdsPhysicalReferenceBridge.renderArtifact("dwd", "upstream");
        when(dependencies.resolve(DISPATCH, "tenant-a", PLAN, List.of(approved))).thenReturn(List.of(artifact));

        var inputs = guard.pinnedOperationalInputs(DISPATCH, List.of(approved));
        assertThat(inputs.sources()).isEmpty();
        assertThat(inputs.dependencies()).containsExactly(artifact);
        verify(dependencies).resolve(DISPATCH, "tenant-a", PLAN, List.of(approved));
        org.mockito.Mockito.verifyNoInteractions(sourceValidation, catalogAvailability);
    }

    @Test
    void partialRunFailsIfItsApprovalOmitsAnExternalPinFromTheFixedInputSnapshot() {
        var root = operationalChild(UUID.randomUUID(), "c".repeat(64));
        when(snapshots.findOperationalInputs(DISPATCH)).thenReturn(List.of(root));

        assertThatThrownBy(() -> guard.pinnedOperationalInputs(DISPATCH, List.of()))
            .isInstanceOf(ModelReleaseCandidateException.class).hasMessageContaining("缺少任务固定的上游版本");
        org.mockito.Mockito.verifyNoInteractions(dependencies);
    }

    @Test
    void aFrozenUpstreamViewCarriesItsSourceThroughDispatchWithoutADataReceipt() {
        var view = physical(MODEL);
        var root = operationalChild(MODEL, view.implementationChecksum());
        when(snapshots.findOperationalInputs(DISPATCH)).thenReturn(List.of(root));
        when(sourceValidation.isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1")).thenReturn(true);
        when(sourceValidation.resolveCurrentBindingForExecutionCompiler("tenant-a", PLAN, SOURCE, "source-version-1"))
            .thenReturn(Optional.of(new SourceRef(SourceKind.TABLE, "public.sales", Layer.ODS, SourceRole.PRIMARY,
                null, null, null, 0, SOURCE, "source-version-1")));
        var result = guard.pinnedOperationalInputs(DISPATCH, List.of(), List.of(view), List.of(), Map.of(SOURCE, "source-version-1"));
        assertThat(result.sources()).singleElement().satisfies(source -> assertThat(source.sourceBindingId()).isEqualTo(SOURCE));
        assertThat(result.dependencies()).isEmpty();
        when(sourceValidation.isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1")).thenReturn(false);
        assertThatThrownBy(() -> guard.pinnedOperationalInputs(DISPATCH, List.of(), List.of(view), List.of(), Map.of(SOURCE, "source-version-1")))
            .isInstanceOf(ModelReleaseCandidateException.class).hasMessageContaining("fenced or stale");
        org.mockito.Mockito.verifyNoInteractions(dependencies);
    }

    @Test
    void fencedPhysicalSourceFailsClosed() {
        when(snapshots.findCandidateInputs("tenant-a", CANDIDATE, 4)).thenReturn(List.of(physical(MODEL)));

        assertThatThrownBy(() -> guard.requireCandidateCurrent("tenant-a", CANDIDATE, 4))
            .isInstanceOf(ModelReleaseCandidateException.class)
            .extracting(error -> ((ModelReleaseCandidateException) error).code())
            .isEqualTo(ModelMaterializationSourceAvailabilityGuard.SOURCE_UNAVAILABLE);
    }

    @Test
    void aSelectedUpstreamUsesItsFixedInputsWithoutASeparatePhysicalReuseLookup() {
        InputSnapshot upstream = physical(MODEL);
        InputSnapshot root = operationalChild(upstream.modelSpecId(), upstream.implementationChecksum());
        when(snapshots.findOperationalInputs(DISPATCH)).thenReturn(List.of(root, upstream));
        when(sourceValidation.isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1")).thenReturn(true);
        when(sourceValidation.resolveCurrentBindingForExecutionCompiler("tenant-a", PLAN, SOURCE, "source-version-1"))
            .thenReturn(Optional.of(new SourceRef(SourceKind.TABLE, "public.sales", Layer.ODS, SourceRole.PRIMARY,
                null, null, null, 0, SOURCE, "source-version-1")));

        var result = guard.pinnedOperationalInputs(DISPATCH);
        assertThat(result.sources()).hasSize(1);
        assertThat(result.dependencies()).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(dependencies);
    }

    @Test
    void aMismatchedSelectedImplementationCannotBeReplacedByAnExternalLookup() {
        InputSnapshot root = operationalChild(MODEL, "d".repeat(64));
        when(snapshots.findOperationalInputs(DISPATCH)).thenReturn(List.of(root, physical(MODEL)));
        assertThatThrownBy(() -> guard.pinnedOperationalInputs(DISPATCH))
            .isInstanceOf(ModelReleaseCandidateException.class).hasMessageContaining("differs from the fixed run scope");
        org.mockito.Mockito.verifyNoInteractions(dependencies);
    }

    private InputSnapshot operationalChild(UUID upstream, String implementationChecksum) {
        return new InputSnapshot("tenant-a", PLAN, UUID.fromString("60000000-0000-0000-0000-000000000006"),
            1, "f".repeat(64), "UPSTREAM_MODEL",
            "[{\"modelSpecId\":\"" + upstream + "\",\"revision\":3,\"checksum\":\"" + "b".repeat(64)
                + "\",\"implementationRevision\":4,\"implementationChecksum\":\"" + implementationChecksum
                + "\",\"dbtUniqueId\":\"model.dts.upstream\"}]", "[]", 1, "e".repeat(64), "model.dts.child");
    }

    @Test
    void publishedUpstreamIsTraversedUntilItsPhysicalSource() {
        UUID upstream = UUID.fromString("50000000-0000-0000-0000-000000000005");
        InputSnapshot root = new InputSnapshot(
            "tenant-a",
            PLAN,
            MODEL,
            2,
            "a".repeat(64),
            "UPSTREAM_MODEL",
            "[{\"modelSpecId\":\"" + upstream + "\",\"revision\":3,\"checksum\":\"" + "b".repeat(64) + "\",\"implementationRevision\":4,\"implementationChecksum\":\"" + "c".repeat(64) + "\",\"dbtUniqueId\":\"model.dts.upstream\"}]",
            "[]"
        , 4, "c".repeat(64), "model.dts.upstream");
        when(snapshots.findDispatchInputs(CANDIDATE)).thenReturn(List.of(root));
        when(snapshots.findPublishedInput("tenant-a", upstream, 3, "b".repeat(64), 4, "c".repeat(64), "model.dts.upstream"))
            .thenReturn(List.of(physical(upstream)));
        when(sourceValidation.isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1"))
            .thenReturn(true);

        assertThatCode(() -> guard.requireDispatchCurrent(CANDIDATE)).doesNotThrowAnyException();

        verify(snapshots).findPublishedInput("tenant-a", upstream, 3, "b".repeat(64), 4, "c".repeat(64), "model.dts.upstream");
        verify(sourceValidation).isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1");
    }

    @Test
    void generatedImplementationUsesTheSameVersionBoundSourceFence() {
        InputSnapshot generated = new InputSnapshot(
            "tenant-a",
            PLAN,
            MODEL,
            3,
            "b".repeat(64),
            "GENERATED",
            "[{\"generator\":\"designer\"}]",
            "[{\"sourceBindingId\":\"" + SOURCE + "\",\"resolvedVersion\":\"source-version-1\"}]"
        , 4, "c".repeat(64), "model.dts.upstream");
        when(snapshots.findCandidateInputs("tenant-a", CANDIDATE, 4)).thenReturn(List.of(generated));
        when(sourceValidation.isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1"))
            .thenReturn(true);

        assertThatCode(() -> guard.requireCandidateCurrent("tenant-a", CANDIDATE, 4)).doesNotThrowAnyException();

        verify(sourceValidation).isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1");
    }

    @Test
    void multipleBuildModelsMayShareOneExactSourceGeneration() {
        UUID secondModel = UUID.fromString("30000000-0000-0000-0000-000000000004");
        when(snapshots.findCandidateInputs("tenant-a", CANDIDATE, 4))
            .thenReturn(List.of(physical(MODEL), physical(secondModel)));
        when(sourceValidation.isCurrentBindingForExecution("tenant-a", PLAN, SOURCE, "source-version-1"))
            .thenReturn(true);

        assertThatCode(() -> guard.requireCandidateCurrent("tenant-a", CANDIDATE, 4)).doesNotThrowAnyException();
    }

    @Test
    void runtimeLeasePinsExactCatalogGeneration() {
        InputSnapshot physical = physical(MODEL);
        SourceDescriptor descriptor = new SourceDescriptor(
            SOURCE,
            "CATALOG_TABLE",
            SOURCE.toString(),
            "{\"assetId\":\"" + SOURCE + "\"}"
        );
        when(pins.findSnapshot(DISPATCH)).thenReturn(
            new PinnedSnapshot(DISPATCH, false, null, 0, List.of())
        );
        when(snapshots.findDispatchInputs(DISPATCH)).thenReturn(
            List.of(physical)
        );
        when(
            sourceValidation.isCurrentBindingForExecution(
                "tenant-a",
                PLAN,
                SOURCE,
                "source-version-1"
            )
        ).thenReturn(true);
        when(
            snapshots.findSourceBindingDescriptor(
                "tenant-a",
                PLAN,
                SOURCE,
                "source-version-1"
            )
        ).thenReturn(
            java.util.Optional.of(
                new SourceBindingDescriptor(
                    SOURCE,
                    descriptor.sourceType(),
                    descriptor.sourceId(),
                    descriptor.locatorJson(),
                    "source-version-1"
                )
            )
        );
        when(catalogAvailability.lockAndRead(List.of(descriptor)))
            .thenReturn(
                List.of(
                    new CurrentSource(
                        SOURCE,
                        CatalogAssetType.DATASET,
                        "catalog://dataset/finance",
                        "AVAILABLE",
                        7L,
                        100L,
                        "available-100"
                    )
                )
            );

        guard.pinDispatchCurrent(DISPATCH, NOW);

        verify(pins).persistSnapshot(
            DISPATCH,
            List.of(
                new AvailabilityPin(
                    SOURCE,
                    CatalogAssetType.DATASET,
                    "catalog://dataset/finance",
                    "AVAILABLE",
                    7L,
                    100L,
                    "available-100",
                    "source-version-1"
                )
            ),
            NOW
        );
    }

    @Test
    void exactEpochSequenceOrEventDriftIsRejected() {
        AvailabilityPin pin = new AvailabilityPin(
            SOURCE,
            CatalogAssetType.DATASET,
            "catalog://dataset/finance",
            "AVAILABLE",
            7L,
            100L,
            "available-100",
            "source-version-1"
        );
        when(pins.lockSnapshot(DISPATCH)).thenReturn(
            new PinnedSnapshot(DISPATCH, true, NOW, 1, List.of(pin))
        );
        when(
            catalogAvailability.lockAndCompare(
                List.of(
                    new ExpectedSource(
                        SOURCE,
                        CatalogAssetType.DATASET,
                        "catalog://dataset/finance",
                        "AVAILABLE",
                        7L,
                        100L,
                        "available-100"
                    )
                )
            )
        ).thenReturn(
            List.of(
                new CatalogMaterializationSourceAvailabilityPort.GenerationDrift(
                    SOURCE,
                    CatalogAssetType.DATASET,
                    "catalog://dataset/finance",
                    "AVAILABLE",
                    7L,
                    100L,
                    "available-100",
                    "FENCED",
                    7L,
                    101L,
                    "fence-101"
                )
            )
        );

        var result = guard.checkPinnedCurrentForUpdate(DISPATCH);

        assertThat(result.current()).isFalse();
        assertThat(result.reasonCode()).isEqualTo(
            ModelMaterializationSourceAvailabilityGuard.SOURCE_GENERATION_STALE
        );
        assertThat(result.drift()).singleElement().satisfies(drift -> {
            assertThat(drift.pinnedEpoch()).isEqualTo(7L);
            assertThat(drift.pinnedSourceSequence()).isEqualTo(100L);
            assertThat(drift.currentStatus()).isEqualTo("FENCED");
            assertThat(drift.currentSourceSequence()).isEqualTo(101L);
        });
    }

    private InputSnapshot physical(UUID modelSpecId) {
        return new InputSnapshot(
            "tenant-a",
            PLAN,
            modelSpecId,
            3,
            "b".repeat(64),
            "PHYSICAL_ASSET",
            "[{\"sourceBindingId\":\"" + SOURCE + "\",\"resolvedVersion\":\"source-version-1\"}]",
            "[]"
        , 4, "c".repeat(64), "model.dts.upstream");
    }
}
