package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationChecksumCodec;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector;
import com.yuzhi.dts.platform.service.modeling.ModelingSourceScopeGuard;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.CreateModelSpecCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyCommandCodec;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPayloadCodec;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.ApplyPlan;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ConversionMode;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ConversionResult;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SemanticMetadata;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceRef;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.TechnicalNode;
import com.yuzhi.dts.platform.service.modeling.imports.dimension.DimensionDefinitionImportResolver;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Action;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewContext;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewRequest;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewSummary;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Severity;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.RunStatus;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.SemanticOverride;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.DomainBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.ModelOwnershipSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PersistedItem;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PersistedRun;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PlanSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.SourceBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.StoredRun;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.MergeCheckpoint;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.RenameMapping;
import com.yuzhi.dts.platform.service.modeling.warehouse.CatalogDomainResolutionPort;
import com.yuzhi.dts.platform.service.modeling.warehouse.SourceReferenceResolver;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanAuthorizationGuard;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.LifecycleStatus;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.OnboardingMode;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceType;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ModelSpecImportPreviewServiceTest {

    private static final String TENANT = "tenant-1";
    private static final UUID PLAN_ID = UUID.fromString("10000000-0000-0000-0000-000000000070");
    private static final UUID DOMAIN_ID = UUID.fromString("20000000-0000-0000-0000-000000000070");
    private static final UUID BINDING_ID = UUID.fromString("30000000-0000-0000-0000-000000000070");
    private static final UUID BUSINESS_PROCESS_ID = UUID.fromString("31000000-0000-0000-0000-000000000070");
    private static final UUID DATA_MART_ID = UUID.fromString("32000000-0000-0000-0000-000000000070");
    private static final UUID SUBJECT_DOMAIN_ID = UUID.fromString("33000000-0000-0000-0000-000000000070");
    private static final String DIMENSION_CODE = "dim_70000000000000000000000000000070";
    private static final Instant NOW = Instant.parse("2026-07-25T08:00:00Z");

    @Mock
    private ModelSpecImportPreviewRepository repository;

    @Mock
    private CatalogDomainResolutionPort domainResolver;

    @Mock
    private SourceReferenceResolver sourceResolver;

    @Mock
    private WarehousePlanActorProvider actorProvider;

    @Mock
    private WarehousePlanAuthorizationGuard authorizationGuard;

    @Mock
    private DimensionDefinitionImportResolver dimensionDefinitionResolver;

    @Mock
    private ModelingSourceScopeGuard sourceScope;

    private ObjectMapper objectMapper;
    private ModelSpecImportPreviewService service;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        ModelPackageCanonicalProjector canonicalProjector = new ModelPackageCanonicalProjector(
            objectMapper,
            new ModelSpecSnapshotCodec(objectMapper),
            new ModelImplementationChecksumCodec(objectMapper)
        );
        service = new ModelSpecImportPreviewService(
            repository,
            domainResolver,
            sourceResolver,
            actorProvider,
            authorizationGuard,
            objectMapper,
            canonicalProjector,
            new ModelSpecImportApplyPayloadCodec(objectMapper),
            TENANT,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sourceScope", sourceScope);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"MISSING,true", "UNCONFIRMED,true", "UNCONFIRMED,false", "AMBIGUOUS,true", "AMBIGUOUS,false"})
    void optionalLegacyDomainHintsNeverWeakenExplicitDomainValidation(String scenario, boolean explicit) {
        stubCurrentContext("source-v1");
        if (scenario.equals("UNCONFIRMED")) {
            when(repository.findPlatformDomainBindings()).thenReturn(List.of(new DomainBindingSnapshot(DOMAIN_ID, "DRAFT", NOW)));
        } else if (scenario.equals("AMBIGUOUS")) {
            UUID second = UUID.randomUUID();
            when(repository.findPlatformDomainBindings()).thenReturn(List.of(
                new DomainBindingSnapshot(DOMAIN_ID, "CONFIRMED", NOW), new DomainBindingSnapshot(second, "CONFIRMED", NOW)));
            when(domainResolver.resolve(second)).thenReturn(new CatalogDomainResolutionPort.DomainResolution(second,
                CatalogDomainResolutionPort.ResolutionStatus.AVAILABLE, "项目管理", "PROJECT_MANAGEMENT", "owner", "项目管理域"));
        }
        var modelPackage = packageForPreview();
        var original = request(modelPackage);
        String code = modelPackage.models().getFirst().semantics().domainCode();
        String selection = scenario.equals("MISSING") ? UUID.randomUUID().toString() : "PROJECT_MANAGEMENT";
        var response = service.preview(new PreviewRequest(original.modelPackage(), original.inspectionProof(),
            new PreviewContext(PLAN_ID, explicit ? Map.of(code, selection) : Map.of(), Map.of()),
            original.selectedUniqueIds(), original.semanticOverrides(), original.renameMappings()));
        if (explicit) {
            assertThat(response.summary().blocked()).isGreaterThan(0);
            assertThat(response.items().getFirst().issues()).extracting("code").contains("MODEL_IMPORT_CONVERSION_BLOCKED");
        } else {
            assertThat(response.summary().blocked()).isZero();
            assertThat(response.items().getFirst().proposedModelSpec().path("domainId").isNull()).isTrue();
        }
    }

    @Test
    void reportsPreviouslyImportedModelsThePackageNoLongerContainsWithoutTouchingThem() {
        stubCurrentContext("source-v1");
        var modelPackage = packageForPreview();
        String projectKey = modelPackage.dbt().projectName();
        String kept = modelPackage.models().getFirst().dbtUniqueId();
        when(repository.findActiveImportedModelIds(TENANT, PLAN_ID, projectKey)).thenReturn(List.of("model.pjm.zz_retired", kept, "model.pjm.aa_old"));

        var response = service.preview(request(modelPackage));

        assertThat(response.summary().notIncluded()).containsExactly("model.pjm.aa_old", "model.pjm.zz_retired");
        assertThat(response.summary().retireDeclared()).isEmpty();

        var declared = modelPackage.withRetirements(
            List.of(new com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageRetirement("model.pjm.zz_retired", "合并"))
        );
        var withDeclaration = service.preview(request(com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum.withChecksum(declared)));

        assertThat(withDeclaration.summary().notIncluded()).containsExactly("model.pjm.aa_old");
        assertThat(withDeclaration.summary().retireDeclared()).containsExactly("model.pjm.zz_retired");
        assertThat(response.items()).extracting(item -> item.dbtUniqueId()).doesNotContain("model.pjm.aa_old", "model.pjm.zz_retired");
    }

    @Test
    void neverMapsAPackageDomainKeyByMatchingCodeOrNameWithoutExplicitConfirmation() {
        stubCurrentContext("source-v1");
        var modelPackage = packageForPreview();
        var original = request(modelPackage);
        String code = modelPackage.models().getFirst().semantics().domainCode();

        var response = service.preview(new PreviewRequest(original.modelPackage(), original.inspectionProof(),
            new PreviewContext(PLAN_ID, Map.of(), Map.of()),
            original.selectedUniqueIds(), original.semanticOverrides(), original.renameMappings()));

        assertThat(code).isEqualTo("PROJECT_MANAGEMENT");
        assertThat(response.summary().blocked()).isZero();
        assertThat(response.items().getFirst().proposedModelSpec().path("domainId").isNull()).isTrue();
        assertThat(response.items().getFirst().issues()).allSatisfy(issue -> assertThat(issue.severity()).isEqualTo(Severity.WARNING));
        assertThat(response.items().getFirst().issues())
            .filteredOn(issue -> "MODEL_IMPORT_DOMAIN_KEY_UNMAPPED".equals(issue.code()))
            .singleElement()
            .satisfies(issue -> assertThat(issue.message()).contains(code));
    }

    @ParameterizedTest
    @ValueSource(strings = { "READY", "BLOCKED", "MIXED" })
    void returnsInitialPreviewLifecycleConsistentWithRecovery(String scenario) {
        stubCurrentContext("BLOCKED".equals(scenario) ? "source-v2" : "source-v1");
        ModelPackage modelPackage = "MIXED".equals(scenario)
            ? packageWithReadyFactAndBlockedDimension()
            : packageForPreview();

        var response = service.preview(request(modelPackage));

        ArgumentCaptor<PersistedRun> runCaptor = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository).save(runCaptor.capture(), any());
        PersistedRun persisted = runCaptor.getValue();
        RunStatus expectedStatus = "BLOCKED".equals(scenario) ? RunStatus.BLOCKED : RunStatus.PREVIEWED;
        ObjectMapper responseMapper = objectMapper.copy().findAndRegisterModules()
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        com.fasterxml.jackson.databind.JsonNode initial = responseMapper.valueToTree(response);
        assertThat(initial.path("status").asText()).isEqualTo(expectedStatus.name());
        assertThat(initial.path("expiresAt").asText()).isEqualTo(NOW.plus(java.time.Duration.ofDays(7)).toString());
        assertThat(persisted.status()).isEqualTo(expectedStatus);
        assertThat(persisted.expiresAt()).isEqualTo(NOW.plus(java.time.Duration.ofDays(7)));

        when(repository.findRun(TENANT, response.runId())).thenReturn(
            Optional.of(
                new StoredRun(
                    response.runId(),
                    persisted.planId(),
                    response.previewHash(),
                    response.applyPayloadChecksum(),
                    persisted.status(),
                    persisted.expiresAt(),
                    response.summary(),
                    response.items()
                )
            )
        );
        com.fasterxml.jackson.databind.JsonNode recovered = responseMapper.valueToTree(service.get(response.runId()));
        assertThat(recovered.path("status")).isEqualTo(initial.path("status"));
        assertThat(recovered.path("expiresAt")).isEqualTo(initial.path("expiresAt"));
        assertThat(recovered.path("summary")).isEqualTo(initial.path("summary"));
    }

    @Test
    void missingDraftOwnershipIsAWarningWhileTheActualPreviewActionRemainsCreate() {
        stubCurrentContext("source-v1");
        var request = new PreviewRequest(objectMapper.valueToTree(packageForPreview()), null,
            new PreviewContext(PLAN_ID, Map.of(), Map.of()), List.of(), List.of(), List.of());
        var response = service.preview(request);
        assertThat(response.summary().blocked()).isZero();
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CREATE);
            assertThat(item.issues()).anySatisfy(issue -> {
                assertThat(issue.code()).isEqualTo("MODEL_SPEC_BUSINESS_PROCESS_REQUIRED");
                assertThat(issue.severity().name()).isEqualTo("WARNING");
            });
        });
    }

    @Test
    void draftOwnershipWarningsNeverHideAnInvalidOrStaleSourceBinding() {
        stubCurrentContext("source-v2");
        var request = new PreviewRequest(objectMapper.valueToTree(packageForPreview()), null,
            new PreviewContext(PLAN_ID, Map.of(), Map.of()), List.of(), List.of(), List.of());
        var response = service.preview(request);
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.BLOCKED);
            assertThat(item.issues()).anySatisfy(issue -> {
                assertThat(issue.code()).isEqualTo("MODEL_IMPORT_SOURCE_VERSION_STALE");
                assertThat(issue.severity().name()).isEqualTo("ERROR");
            });
        });
    }

    @Test
    void aSelectedThemeWithoutAMartBlocksPreviewAsAStructuralError() {
        stubCurrentContext("source-v1");
        com.fasterxml.jackson.databind.node.ObjectNode payload = objectMapper.valueToTree(packageWithTechnicalBridge());
        var model = (com.fasterxml.jackson.databind.node.ObjectNode) payload.path("models").get(1);
        ((com.fasterxml.jackson.databind.node.ObjectNode) model.path("semantics")).put("modelType", "APPLICATION").put("layer", "ADS");
        var modelPackage = ModelPackageChecksum.withChecksum(objectMapper.convertValue(payload, ModelPackage.class));
        var overrides = List.of(new SemanticOverride("model.pjm.budget_summary", null, null, null, null, null, null, null,
            null, null, null, null, SUBJECT_DOMAIN_ID));
        var response = service.preview(new PreviewRequest(objectMapper.valueToTree(modelPackage), null,
            new PreviewContext(PLAN_ID, Map.of(), Map.of()), List.of(), overrides, List.of()));
        assertThat(response.items()).filteredOn(item -> "model.pjm.budget_summary".equals(item.dbtUniqueId()))
            .singleElement().satisfies(item -> {
                assertThat(item.action()).isEqualTo(Action.BLOCKED);
                assertThat(item.issues()).anySatisfy(issue -> {
                    assertThat(issue.code()).isEqualTo("MODEL_SPEC_SUBJECT_DOMAIN_REQUIRES_MART");
                    assertThat(issue.severity().name()).isEqualTo("ERROR");
                });
            });
    }

    @Test
    void persistsRecoverableControlPlanePreviewWithoutSqlInDisplayProjection() {
        stubCurrentContext("source-v1");

        var response = service.preview(request(packageForPreview()));

        assertThat(response.previewHash()).hasSize(64);
        assertThat(response.applyPayloadChecksum()).hasSize(64);
        assertThat(response.summary()).isEqualTo(new PreviewSummary(1, 1, 0, 1, 0, 0, 0));
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CREATE);
            assertThat(item.issues()).isEmpty();
            assertThat(item.proposedImplementation().has("effectiveSqlChecksum")).isTrue();
            assertThat(item.proposedImplementation().has("effectiveSql")).isFalse();
            assertThat(item.proposedImplementation().toString()).doesNotContain("select budget_id");
        });

        ArgumentCaptor<PersistedRun> runCaptor = ArgumentCaptor.forClass(PersistedRun.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(runCaptor.capture(), itemsCaptor.capture());
        assertThat(runCaptor.getValue().tenantId()).isEqualTo(TENANT);
        assertThat(runCaptor.getValue().planId()).isEqualTo(PLAN_ID);
        assertThat(runCaptor.getValue().status()).isEqualTo(RunStatus.PREVIEWED);
        assertThat(runCaptor.getValue().expiresAt()).isEqualTo(NOW.plus(java.time.Duration.ofDays(7)));
        assertThat(runCaptor.getValue().requestJson()).contains("\"selectedUniqueIds\"");
        assertThat(runCaptor.getValue().contextSnapshotJson()).contains("\"confirmedVersion\":\"source-v1\"");
        assertThat(runCaptor.getValue().contextSnapshotJson()).contains("\"lastValidatedAt\":\"" + NOW + "\"");
        assertThat(runCaptor.getValue().applyPayloadJson()).doesNotContain("rawSql", "compiledSql", "\"config\"");
        assertThat(runCaptor.getValue().applyPayloadChecksum()).isEqualTo(response.applyPayloadChecksum());
        assertThat(runCaptor.getValue().applyPlanJson()).contains(
            "targetModelSpecId",
            "targetImplementationRevision",
            "expectedModelRevision",
            "expectedImplementationChecksum",
            "proposedModelSpecChecksum",
            "artifactJson",
            "dependencyPinsJson"
        );
        assertThat(runCaptor.getValue().applyPlanJson()).contains(
            "\"expectedModelRevision\":0",
            "\"expectedImplementationRevision\":0",
            "\"planId\":\"" + PLAN_ID + "\"",
            "\"previewHash\":\"" + response.previewHash() + "\""
        );
        // Apply derives binding-pinned dbt source definitions from the resolved logical source bindings.
        assertThat(runCaptor.getValue().applyPlanJson()).contains("sourceNodeBindings", "source.pjm.budget", BINDING_ID.toString());
        assertThat(itemsCaptor.getValue()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CREATE);
            assertThat(item.sourceSnapshotJson()).contains("\"freshness\":\"CURRENT\"");
            assertThat(item.proposedImplementationJson()).doesNotContain("select budget_id");
        });
    }

    @Test
    void reimportAfterResetPlansANewModelIdAndCreateIdempotencyKey() {
        // S10DC-158: the retired model keeps its create idempotency key, so the re-import must not reuse it.
        stubCurrentContext("source-v1");
        service.preview(request(packageForPreview()));
        when(repository.retiredGenerations(TENANT, "pjm", "model.pjm.budget")).thenReturn(1);
        service.preview(request(packageForPreview()));

        ArgumentCaptor<PersistedRun> runCaptor = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository, times(2)).save(runCaptor.capture(), any());
        String original = runCaptor.getAllValues().get(0).applyPlanJson();
        String reimport = runCaptor.getAllValues().get(1).applyPlanJson();
        String originalKey = "model-import:" + UUID.nameUUIDFromBytes(
            (PLAN_ID + ":pjm:model.pjm.budget").getBytes(java.nio.charset.StandardCharsets.UTF_8)
        );
        String reimportKey = "model-import:" + UUID.nameUUIDFromBytes(
            (PLAN_ID + ":pjm:model.pjm.budget:generation:1").getBytes(java.nio.charset.StandardCharsets.UTF_8)
        );
        assertThat(original).contains(originalKey).doesNotContain(reimportKey);
        assertThat(reimport).contains(reimportKey).doesNotContain(originalKey);
    }

    @Test
    void blocksSourcesOutsideTheExecutionTargetDataSource() {
        stubCurrentContext("source-v1");
        UUID otherDataSource = UUID.fromString("a0000000-0000-0000-0000-000000000002");
        var fence = org.mockito.Mockito.mock(com.yuzhi.dts.platform.service.modeling.ModelExecutionTargetSourceFence.class);
        when(fence.isOutsideTarget(otherDataSource)).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "executionTargetFence", fence);
        when(repository.findSourceBindingDataSources(TENANT, PLAN_ID)).thenReturn(Map.of(BINDING_ID, otherDataSource));

        var response = service.preview(request(packageForPreview()));

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.BLOCKED);
            assertThat(item.issues()).extracting("code").contains("MODEL_IMPORT_SOURCE_OUTSIDE_EXECUTION_TARGET");
        });
    }

    @Test
    void preservesSourceLayerFromExplicitPackageRelationMapping() {
        stubCurrentContext("source-v1");
        String packageSourceId = "source.pm_analytics_v3.pm_ods_v2.budget_v2";
        ModelPackage modelPackage = packageWithSourceRef(packageForPreview(), packageSourceId, "ODS");

        var response = service.preview(
            request(modelPackage, Map.of(packageSourceId, BINDING_ID.toString()))
        );

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CREATE);
            assertThat(item.issues()).extracting("code").doesNotContain("MODEL_SPEC_SOURCE_INVALID");
            assertThat(item.proposedModelSpec().path("sourceRefs")).singleElement().satisfies(source ->
                assertThat(source.path("layer").asText()).isEqualTo("ODS")
            );
        });
    }

    @Test
    void anExplicitBijectiveRenameMapsOntoTheFormerModelAndRecordsTheIdentityMove() {
        stubCurrentContext("source-v1");
        String oldUniqueId = "model.pjm.budget_legacy";
        UUID formerModel = UUID.randomUUID();
        when(repository.findOwnership(TENANT, "pjm", oldUniqueId)).thenReturn(
            Optional.of(
                new ModelOwnershipSnapshot(
                    UUID.randomUUID(),
                    formerModel,
                    PLAN_ID,
                    3,
                    "a".repeat(64),
                    4,
                    "b".repeat(64),
                    "DBT_MANAGED",
                    "pjm",
                    oldUniqueId,
                    3,
                    "a".repeat(64),
                    "FACT",
                    "DRAFT",
                    null,
                    null,
                    "c".repeat(64)
                )
            )
        );
        PreviewRequest request = new PreviewRequest(
            objectMapper.valueToTree(packageForPreview()),
            null,
            new PreviewContext(PLAN_ID, Map.of(), Map.of()),
            List.of("model.pjm.budget"),
            List.of(),
            List.of(new RenameMapping(oldUniqueId, "model.pjm.budget"))
        );

        var response = service.preview(request);

        // S106 F5-T03: the rename is no longer blocked; the item maps onto the model the former id owns.
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.issues()).extracting("code").contains("MODEL_IMPORT_RENAMED")
                .doesNotContain("MODEL_IMPORT_RENAME_REQUIRES_CANONICAL_REASSOCIATION");
        });
        ArgumentCaptor<PersistedRun> runCaptor = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository).save(runCaptor.capture(), any());
        assertThat(runCaptor.getValue().requestJson()).contains("renameMappings", oldUniqueId);
        ApplyPlan applyPlan = readValue(runCaptor.getValue().applyPlanJson(), ApplyPlan.class);
        assertThat(applyPlan.candidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.targetModelSpecId()).isEqualTo(formerModel);
            assertThat(candidate.evidenceJson()).contains("\"renameSourceUniqueId\":\"" + oldUniqueId + "\"").doesNotContain("BLOCKED_REMAP");
        });
    }

    @Test
    void renamesDeclaredInThePackageApplyOnlyWhenTheFormerIdIsOwnedInThePlan() {
        stubCurrentContext("source-v1");
        String formerId = "model.pjm.budget_legacy";
        com.fasterxml.jackson.databind.node.ObjectNode declared = objectMapper.valueToTree(packageForPreview());
        ((com.fasterxml.jackson.databind.node.ObjectNode) declared.path("models").get(0).path("semantics"))
            .putArray("previousKeys").add(formerId).add("model.pjm.never_imported");
        org.mockito.Mockito.lenient().when(repository.findOwnership(TENANT, "pjm", formerId)).thenReturn(Optional.empty());
        org.mockito.Mockito.lenient().when(repository.findOwnership(TENANT, "pjm", "model.pjm.never_imported")).thenReturn(Optional.empty());
        PreviewRequest request = new PreviewRequest(
            objectMapper.valueToTree(ModelPackageChecksum.withChecksum(objectMapper.convertValue(declared, ModelPackage.class))),
            null,
            new PreviewContext(PLAN_ID, Map.of(), Map.of()),
            List.of("model.pjm.budget"),
            List.of(),
            List.of()
        );

        assertThat(service.preview(request).items()).singleElement().satisfies(item ->
            assertThat(item.issues()).extracting("code").doesNotContain("MODEL_IMPORT_RENAMED")
        );

        UUID formerModel = UUID.randomUUID();
        when(repository.findOwnership(TENANT, "pjm", formerId)).thenReturn(Optional.of(
            new ModelOwnershipSnapshot(UUID.randomUUID(), formerModel, PLAN_ID, 3, "a".repeat(64), 4, "b".repeat(64), "DBT_MANAGED", "pjm",
                formerId, 3, "a".repeat(64), "FACT", "DRAFT", null, null, "c".repeat(64))
        ));

        assertThat(service.preview(request).items()).singleElement().satisfies(item ->
            assertThat(item.issues()).extracting("code").contains("MODEL_IMPORT_RENAMED")
        );
    }

    @Test
    void rejectsARenameThatCrossesDbtPackageIdentity() {
        PreviewRequest request = new PreviewRequest(
            objectMapper.valueToTree(packageForPreview()),
            null,
            new PreviewContext(PLAN_ID, Map.of(), Map.of()),
            List.of("model.pjm.budget"),
            List.of(),
            List.of(new RenameMapping("model.other.budget", "model.pjm.budget"))
        );

        assertThatThrownBy(() -> service.preview(request))
            .isInstanceOfSatisfying(ModelSpecImportPreviewException.class, exception ->
                assertThat(exception.code()).isEqualTo("MODEL_IMPORT_RENAME_IDENTITY_INVALID")
            );
        verify(repository, never()).save(any(), any());
    }

    @Test
    void keepsExternalDbtOwnershipWhenSafeSqlCanBeProjectedToBusinessVisuals() {
        stubCurrentContext("source-v1");

        var response = service.preview(request(packageForPreview()));

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.proposedModelSpec().path("implementationMode").asText()).isEqualTo("DBT_MANAGED");
            assertThat(item.proposedImplementation().path("command").path("ownership").asText()).isEqualTo("DBT_MANAGED");
        });

        ArgumentCaptor<PersistedRun> runCaptor = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository).save(runCaptor.capture(), any());
        PersistedRun persisted = runCaptor.getValue();
        ApplyPlan applyPlan = readValue(persisted.applyPlanJson(), ApplyPlan.class);
        var candidate = applyPlan.candidates().getFirst();
        assertThat(candidate.conversionMode()).isEqualTo("DESIGNER_GENERATED");

        var decoded = new ModelSpecImportApplyCommandCodec(objectMapper).decode(
            candidate,
            persisted.applyPayloadJson()
        );
        assertThat(decoded.implementationCommand().ownership()).isEqualTo(ImplementationMode.DBT_MANAGED);
        assertThat(decoded.artifacts()).isNotEmpty();
    }

    @ParameterizedTest
    @EnumSource(
        value = LifecycleStatus.class,
        names = { "DRAFT", "BASELINE_READY", "DESIGNING", "VALIDATING", "READY_TO_PUBLISH" }
    )
    void allowsModelPackageImportForEveryMutablePlanLifecycle(LifecycleStatus lifecycleStatus) {
        stubCurrentContext("source-v1", lifecycleStatus);

        var response = service.preview(request(packageForPreview()));

        assertThat(response.summary().ready()).isEqualTo(1);
        verify(repository).save(any(PersistedRun.class), any());
    }

    @Test
    void acceptsUiMappingsByConfirmedDomainAndSourceBindingIds() {
        stubCurrentContext("source-v1");
        var request = new PreviewRequest(
            objectMapper.valueToTree(packageForPreview()),
            null,
            new PreviewContext(
                PLAN_ID,
                Map.of("PROJECT_MANAGEMENT", DOMAIN_ID.toString()),
                Map.of("source.pjm.budget", BINDING_ID.toString())
            ),
            List.of(),
            stableBusinessContexts(packageForPreview()),
            List.of()
        );

        var response = service.preview(request);

        assertThat(response.summary()).isEqualTo(new PreviewSummary(1, 1, 0, 1, 0, 0, 0));
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CREATE);
            assertThat(item.issues()).isEmpty();
        });
    }

    @Test
    void failsClosedWhenConfirmedSourceVersionHasDrifted() {
        stubCurrentContext("source-v2");

        var response = service.preview(request(packageForPreview()));

        assertThat(response.summary().blocked()).isEqualTo(1);
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.BLOCKED);
            assertThat(item.issues()).extracting("code").contains("MODEL_IMPORT_SOURCE_VERSION_STALE");
        });
        ArgumentCaptor<PersistedRun> runCaptor = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository).save(runCaptor.capture(), any());
        assertThat(runCaptor.getValue().status()).isEqualTo(RunStatus.BLOCKED);
    }

    @Test
    void skipsOnlyWhenCanonicalImplementationAndEffectiveSqlChecksumsAllMatch() {
        stubCurrentContext("source-v1");
        ModelPackage modelPackage = dbtBackedPackage("select budget_id from source_budget");

        service.preview(request(modelPackage));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem created = itemsCaptor.getValue().getFirst();
        var implementation = readTree(created.proposedImplementationJson());
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(
            Optional.of(existingOwnership(created, implementation))
        );
        stubReconciliationBase(created, implementation);

        var response = service.preview(request(modelPackage));

        assertThat(response.items()).singleElement().extracting("action").isEqualTo(Action.SKIP);
    }

    @Test
    void reportsAPlatformMaintainedModelAsConflictEvenWhenThePackageIsUnchanged() {
        stubCurrentContext("source-v1");
        ModelPackage modelPackage = dbtBackedPackage("select budget_id from source_budget");

        service.preview(request(modelPackage));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem created = itemsCaptor.getValue().getFirst();
        var implementation = readTree(created.proposedImplementationJson());
        ModelOwnershipSnapshot offline = existingOwnership(created, implementation);
        ModelOwnershipSnapshot platform = new ModelOwnershipSnapshot(
            offline.implementationId(), offline.modelSpecId(), offline.planId(), offline.implementationModelRevision(),
            offline.implementationModelChecksum(), offline.implementationRevision(), offline.currentImplementationChecksum(),
            offline.ownership(), offline.projectKey(), offline.dbtUniqueId(), offline.currentRevision(), offline.currentChecksum(),
            offline.currentModelType(), offline.currentModelStatus(), offline.currentDimensionDefinitionId(),
            offline.currentDimensionDefinitionRevision(), offline.effectiveSqlChecksum(), "PLATFORM"
        );
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(Optional.of(platform));
        stubReconciliationBase(created, implementation);

        var response = service.preview(request(modelPackage));

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CONFLICT);
            assertThat(item.issues()).extracting("code").contains("MODEL_IMPORT_PLATFORM_MAINTAINED");
        });
    }

    @Test
    void updatesWhenCanonicalProjectionChangesEvenIfTechnicalReconciliationSkips() throws Exception {
        stubCurrentContext("source-v1");
        ModelPackage modelPackage = dbtBackedPackage("select budget_id from source_budget");

        service.preview(request(modelPackage));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem created = itemsCaptor.getValue().getFirst();
        var implementation = readTree(created.proposedImplementationJson());
        var staleSnapshot = (com.fasterxml.jackson.databind.node.ObjectNode) readTree(created.proposedModelSpecJson());
        ((com.fasterxml.jackson.databind.node.ObjectNode) staleSnapshot.withArray("fields").get(0)).put(
                "dataType",
                "text"
            );
        String staleChecksum = new ModelSpecSnapshotCodec(objectMapper).contentChecksum(
            objectMapper.treeToValue(staleSnapshot, CreateModelSpecCommand.class)
        );
        assertThat(staleChecksum).isNotEqualTo(created.modelSpecChecksum());

        UUID implementationId = UUID.fromString("50000000-0000-0000-0000-000000000070");
        UUID modelSpecId = UUID.fromString("60000000-0000-0000-0000-000000000070");
        String implementationChecksum = implementation.path("implementationChecksum").asText();
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(
            Optional.of(
                new ModelOwnershipSnapshot(
                    implementationId,
                    modelSpecId,
                    PLAN_ID,
                    1,
                    staleChecksum,
                    1,
                    implementationChecksum,
                    "DBT_MANAGED",
                    "pjm",
                    "model.pjm.budget",
                    1,
                    staleChecksum,
                    "FACT",
                    "DRAFT",
                    null,
                    null,
                    implementation.path("effectiveSqlChecksum").asText()
                )
            )
        );
        when(repository.findCurrentModelSpecSnapshot(TENANT, modelSpecId, 1)).thenReturn(Optional.of(staleSnapshot));
        when(repository.findLatestMergeCheckpoint(TENANT, PLAN_ID, modelSpecId, implementationId, "pjm", "model.pjm.budget"))
            .thenReturn(
                Optional.of(
                    new MergeCheckpoint(
                        TENANT,
                        "pjm",
                        "model.pjm.budget",
                        implementationChecksum,
                        1,
                        implementationChecksum,
                        1,
                        staleChecksum
                    )
                )
            );

        UUID otherPlan = UUID.randomUUID();
        when(repository.findDownstreamModels(TENANT, modelSpecId)).thenReturn(List.of(
            new ModelSpecImportPreviewRepository.DownstreamModel(UUID.randomUUID(), PLAN_ID, "dws_budget_summary", "PUBLISHED"),
            new ModelSpecImportPreviewRepository.DownstreamModel(UUID.randomUUID(), otherPlan, "secret_elsewhere", "DRAFT")
        ));
        var response = service.preview(request(modelPackage));

        assertThat(response.items()).singleElement().extracting("action").isEqualTo(Action.UPDATE);
        // S106 F5-T01: a field type change lists dependants by name in this plan, and only counts the others.
        var downstream = response.items().getFirst().changeSummary().path("downstream");
        assertThat(downstream.path("total").asInt()).isEqualTo(2);
        assertThat(downstream.path("otherPlans").asInt()).isEqualTo(1);
        assertThat(downstream.path("models")).singleElement().satisfies(model -> {
            assertThat(model.path("name").asText()).isEqualTo("dws_budget_summary");
            assertThat(model.path("status").asText()).isEqualTo("PUBLISHED");
        });
        assertThat(downstream.toString()).doesNotContain("secret_elsewhere");
        ArgumentCaptor<PersistedRun> runs = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository, times(2)).save(runs.capture(), any());
        ApplyPlan applyPlan = readValue(runs.getAllValues().getLast().applyPlanJson(), ApplyPlan.class);
        assertThat(applyPlan.candidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.targetRevision()).isEqualTo(2);
            assertThat(candidate.targetImplementationRevision()).isEqualTo(1);
        });

        PersistedRun persisted = runs.getAllValues().getLast();
        when(repository.findRun(TENANT, response.runId())).thenReturn(Optional.of(new StoredRun(
            response.runId(), PLAN_ID, response.previewHash(), response.applyPayloadChecksum(), persisted.status(), persisted.expiresAt(),
            response.summary(), response.items()
        )));
        when(repository.findApplyPlan(TENANT, response.runId())).thenReturn(Optional.of(new ModelSpecImportPreviewRepository.StoredApplyPlan(
            response.runId(), PLAN_ID, response.previewHash(), persisted.status(), persisted.expiresAt(), null, persisted.applyPayloadChecksum(),
            persisted.applyPlanChecksum(), persisted.requestJson(), persisted.contextSnapshotJson(), persisted.applyPayloadJson(), applyPlan
        )));
        when(repository.findCurrentModelSql(TENANT, modelSpecId)).thenReturn(Optional.of("select budget_id from old_source"));

        var comparison = service.sqlComparison(response.runId(), "model.pjm.budget");

        assertThat(comparison.currentSql()).isEqualTo("select budget_id from old_source");
        assertThat(comparison.incomingSql()).contains("select budget_id from source_budget");
        assertThat(comparison.incomingAvailable()).isTrue();
    }

    @Test
    void updatesWhenOnlyEffectiveSqlChecksumChanges() {
        stubCurrentContext("source-v1");

        service.preview(request(dbtBackedPackage("select budget_id from source_budget")));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem created = itemsCaptor.getValue().getFirst();
        var implementation = readTree(created.proposedImplementationJson());
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(
            Optional.of(existingOwnership(created, implementation))
        );
        stubReconciliationBase(created, implementation);

        var response = service.preview(request(dbtBackedPackage("select budget_id, amount from source_budget")));

        assertThat(response.items()).singleElement().extracting("action").isEqualTo(Action.UPDATE);
        ArgumentCaptor<PersistedRun> runs = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository, times(2)).save(runs.capture(), any());
        ApplyPlan applyPlan = readValue(runs.getAllValues().getLast().applyPlanJson(), ApplyPlan.class);
        assertThat(applyPlan.candidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.targetRevision()).isEqualTo(1);
            assertThat(candidate.targetImplementationRevision()).isEqualTo(2);
            assertThat(candidate.expectedModelStatus()).isEqualTo("DRAFT");
        });
    }

    @Test
    void conflictsWhenChangedExistingModelIsNeitherDraftNorPublished() {
        stubCurrentContext("source-v1");
        ModelPackage original = dbtBackedPackage("select budget_id from source_budget");
        service.preview(request(original));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem created = itemsCaptor.getValue().getFirst();
        var implementation = readTree(created.proposedImplementationJson());
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(
            Optional.of(existingOwnership(created, implementation, "ARCHIVED"))
        );

        var response = service.preview(request(dbtBackedPackage("select budget_id, amount from source_budget")));

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.BLOCKED);
            assertThat(item.issues()).extracting("code").contains("MODEL_IMPORT_MODEL_ARCHIVED");
        });
    }

    @Test
    void updatesChangedPublishedDbtModelAsItsNextDraftRevision() {
        stubCurrentContext("source-v1");
        ModelPackage original = dbtBackedPackage("select budget_id from source_budget");
        service.preview(request(original));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem created = itemsCaptor.getValue().getFirst();
        var implementation = readTree(created.proposedImplementationJson());
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(
            Optional.of(existingOwnership(created, implementation, "PUBLISHED"))
        );
        stubReconciliationBase(created, implementation);

        var response = service.preview(request(dbtBackedPackage("select budget_id, amount from source_budget")));

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.UPDATE);
            assertThat(item.issues()).extracting("code").doesNotContain("MODEL_IMPORT_MODEL_STATUS_READONLY");
        });
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,true", "true,true", "true,false"})
    void publishedSqlOnlyUpdateNeedsDescriptionAndBusinessBaseFor1107RevisionPins(
        boolean updateDescription, boolean hasBusinessBase
    ) throws Exception {
        stubCurrentContext("source-v1");
        service.preview(request(dbtBackedPackage("select budget_id from source_budget")));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> initialItems = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), initialItems.capture());
        PersistedItem initial = initialItems.getValue().getFirst();
        var implementation = readTree(initial.proposedImplementationJson());
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(
            Optional.of(existingOwnership(initial, implementation, "PUBLISHED"))
        );
        stubReconciliationBase(initial, implementation);
        var base = repository.findLatestMergeCheckpoint(TENANT, PLAN_ID,
            UUID.fromString("60000000-0000-0000-0000-000000000070"),
            UUID.fromString("50000000-0000-0000-0000-000000000070"), "pjm", "model.pjm.budget").orElseThrow();
        if (hasBusinessBase) {
            when(repository.findLatestMergeCheckpoint(TENANT, PLAN_ID,
                UUID.fromString("60000000-0000-0000-0000-000000000070"),
                UUID.fromString("50000000-0000-0000-0000-000000000070"), "pjm", "model.pjm.budget"))
                .thenReturn(Optional.of(new MergeCheckpoint(base.tenantId(), base.projectKey(), base.dbtUniqueId(),
                    base.acceptedExternalChecksum(), base.acceptedImplementationRevision(), base.acceptedImplementationChecksum(),
                    base.mappedModelSpecRevision(), base.mappedModelSpecEtag(),
                    com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportThreeWayReconciler
                        .businessSnapshot(objectMapper, readTree(initial.proposedModelSpecJson())))));
        }
        boolean compatible = updateDescription && hasBusinessBase;

        var incoming = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.valueToTree(
            dbtBackedPackage("select budget_id, amount from source_budget")
        );
        if (updateDescription) {
            ((com.fasterxml.jackson.databind.node.ObjectNode) incoming.withArray("models").get(0))
                .put("description", "预算事实表（本次加工 SQL 已更新）");
        }
        service.preview(request(ModelPackageChecksum.withChecksum(objectMapper.treeToValue(incoming, ModelPackage.class))));

        ArgumentCaptor<PersistedRun> runs = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository, times(2)).save(runs.capture(), any());
        PersistedRun persisted = runs.getAllValues().getLast();
        ApplyPlan plan = readValue(persisted.applyPlanJson(), ApplyPlan.class);
        var candidate = plan.candidates().getFirst();
        assertThat(candidate.action()).isEqualTo("UPDATE");
        assertThat(candidate.expectedModelStatus()).isEqualTo("PUBLISHED");
        assertThat(candidate.targetRevision()).isEqualTo(compatible ? 2 : 1);

        // Use the real codec and apply-pin guard, rather than mocking a successful revision.
        var codec = new ModelSpecSnapshotCodec(objectMapper);
        var originalCommand = objectMapper.readValue(initial.proposedModelSpecJson(), CreateModelSpecCommand.class);
        var published = codec.toLifecycleView(
            codec.toCreatedView(candidate.targetModelSpecId(), originalCommand, NOW),
            com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus.PUBLISHED, 1, NOW
        );
        var decoded = new ModelSpecImportApplyCommandCodec(objectMapper).decode(candidate, persisted.applyPayloadJson());
        var draft = codec.toUpdatedView(published, decoded.updateCommand(), 2, NOW);
        draft = codec.toLifecycleView(draft,
            com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus.DRAFT, 2, NOW);
        var appliedDraft = draft;
        if (compatible) {
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportCandidateTransactionWorker.class,
                "requireExpectedModel", candidate, appliedDraft
            );
        } else {
            assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportCandidateTransactionWorker.class,
                "requireExpectedModel", candidate, appliedDraft
            )).isInstanceOf(IllegalStateException.class)
                .hasMessage("Applied ModelSpec does not match the frozen preview pins");
        }
    }

    @Test
    void skipsPublishedModelWhenOnlyFieldOrderDiffers() throws Exception {
        stubCurrentContext("source-v1");
        ModelPackage modelPackage = packageWithAdditionalColumn(
            dbtBackedPackage("select budget_id, budget_name from source_budget")
        );
        service.preview(request(modelPackage));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem created = itemsCaptor.getValue().getFirst();
        var implementation = readTree(created.proposedImplementationJson());
        var reorderedSnapshot = (com.fasterxml.jackson.databind.node.ObjectNode) readTree(created.proposedModelSpecJson());
        var fields = reorderedSnapshot.withArray("fields");
        List<com.fasterxml.jackson.databind.JsonNode> reversed = new java.util.ArrayList<>();
        fields.forEach(field -> reversed.add(0, field.deepCopy()));
        fields.removeAll();
        reversed.forEach(fields::add);
        String reorderedChecksum = new ModelSpecSnapshotCodec(objectMapper).contentChecksum(
            objectMapper.treeToValue(reorderedSnapshot, CreateModelSpecCommand.class)
        );
        assertThat(reorderedChecksum).isNotEqualTo(created.modelSpecChecksum());

        UUID implementationId = UUID.fromString("50000000-0000-0000-0000-000000000070");
        UUID modelSpecId = UUID.fromString("60000000-0000-0000-0000-000000000070");
        String implementationChecksum = implementation.path("implementationChecksum").asText();
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(
            Optional.of(
                new ModelOwnershipSnapshot(
                    implementationId,
                    modelSpecId,
                    PLAN_ID,
                    1,
                    reorderedChecksum,
                    1,
                    implementationChecksum,
                    "DBT_MANAGED",
                    "pjm",
                    "model.pjm.budget",
                    1,
                    reorderedChecksum,
                    "FACT",
                    "PUBLISHED",
                    null,
                    null,
                    implementation.path("effectiveSqlChecksum").asText()
                )
            )
        );
        when(repository.findCurrentModelSpecSnapshot(TENANT, modelSpecId, 1)).thenReturn(Optional.of(reorderedSnapshot));
        when(repository.findLatestMergeCheckpoint(TENANT, PLAN_ID, modelSpecId, implementationId, "pjm", "model.pjm.budget"))
            .thenReturn(
                Optional.of(
                    new MergeCheckpoint(
                        TENANT,
                        "pjm",
                        "model.pjm.budget",
                        implementationChecksum,
                        1,
                        implementationChecksum,
                        1,
                        reorderedChecksum
                    )
                )
            );

        var response = service.preview(request(modelPackage));

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.SKIP);
            assertThat(item.issues()).extracting("code").doesNotContain("MODEL_IMPORT_MODEL_STATUS_READONLY");
        });
    }

    @Test
    void rebindsDraftFactToCurrentSelectedDimensionRevision() {
        stubCurrentContext("source-v1");
        UUID dimensionDefinitionId = UUID.fromString("70000000-0000-0000-0000-000000000070");

        ModelPackage modelPackage = packageWithDimensionDependency();
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget_dimension")).thenReturn(Optional.empty());
        service.preview(request(modelPackage));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem dimension = itemsCaptor
            .getValue()
            .stream()
            .filter(item -> "model.pjm.budget_dimension".equals(item.dbtUniqueId()))
            .findFirst()
            .orElseThrow();
        PersistedItem fact = itemsCaptor
            .getValue()
            .stream()
            .filter(item -> "model.pjm.budget".equals(item.dbtUniqueId()))
            .findFirst()
            .orElseThrow();
        var dimensionImplementation = readTree(dimension.proposedImplementationJson());
        var factImplementation = readTree(fact.proposedImplementationJson());
        UUID dimensionImplementationId = UUID.fromString("51000000-0000-0000-0000-000000000070");
        UUID factImplementationId = UUID.fromString("52000000-0000-0000-0000-000000000070");
        UUID dimensionModelSpecId = UUID.fromString("61000000-0000-0000-0000-000000000070");
        UUID factModelSpecId = UUID.fromString("62000000-0000-0000-0000-000000000070");
        String dimensionImplementationChecksum = dimensionImplementation.path("implementationChecksum").asText();
        String factImplementationChecksum = factImplementation.path("implementationChecksum").asText();
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget_dimension")).thenReturn(
            Optional.of(
                new ModelOwnershipSnapshot(
                    dimensionImplementationId,
                    dimensionModelSpecId,
                    PLAN_ID,
                    2,
                    dimension.modelSpecChecksum(),
                    1,
                    dimensionImplementationChecksum,
                    "DBT_MANAGED",
                    "pjm",
                    "model.pjm.budget_dimension",
                    2,
                    dimension.modelSpecChecksum(),
                    "DIMENSION",
                    "PUBLISHED",
                    null,
                    null,
                    dimensionImplementation.path("effectiveSqlChecksum").asText()
                )
            )
        );
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(
            Optional.of(
                new ModelOwnershipSnapshot(
                    factImplementationId,
                    factModelSpecId,
                    PLAN_ID,
                    1,
                    fact.modelSpecChecksum(),
                    1,
                    factImplementationChecksum,
                    "DBT_MANAGED",
                    "pjm",
                    "model.pjm.budget",
                    1,
                    fact.modelSpecChecksum(),
                    "FACT",
                    "DRAFT",
                    null,
                    null,
                    factImplementation.path("effectiveSqlChecksum").asText()
                )
            )
        );
        when(repository.findCurrentModelSpecSnapshot(TENANT, dimensionModelSpecId, 2)).thenReturn(
            Optional.of(readTree(dimension.proposedModelSpecJson()))
        );
        when(repository.findCurrentModelSpecSnapshot(TENANT, factModelSpecId, 1)).thenReturn(
            Optional.of(readTree(fact.proposedModelSpecJson()))
        );
        when(
            repository.findLatestMergeCheckpoint(
                TENANT,
                PLAN_ID,
                dimensionModelSpecId,
                dimensionImplementationId,
                "pjm",
                "model.pjm.budget_dimension"
            )
        ).thenReturn(
            Optional.of(
                new MergeCheckpoint(
                    TENANT,
                    "pjm",
                    "model.pjm.budget_dimension",
                    dimensionImplementationChecksum,
                    2,
                    dimensionImplementationChecksum,
                    2,
                    dimension.modelSpecChecksum()
                )
            )
        );
        when(
            repository.findLatestMergeCheckpoint(
                TENANT,
                PLAN_ID,
                factModelSpecId,
                factImplementationId,
                "pjm",
                "model.pjm.budget"
            )
        ).thenReturn(
            Optional.of(
                new MergeCheckpoint(
                    TENANT,
                    "pjm",
                    "model.pjm.budget",
                    factImplementationChecksum,
                    1,
                    factImplementationChecksum,
                    1,
                    fact.modelSpecChecksum()
                )
            )
        );

        var response = service.preview(request(modelPackage));

        assertThat(response.items())
            .filteredOn(item -> "model.pjm.budget_dimension".equals(item.dbtUniqueId()))
            .singleElement()
            .extracting("action")
            .isEqualTo(Action.SKIP);
        assertThat(response.items())
            .filteredOn(item -> "model.pjm.budget".equals(item.dbtUniqueId()))
            .singleElement()
            .satisfies(item -> {
                assertThat(item.action()).isEqualTo(Action.UPDATE);
                var dimensionRefs = item.proposedModelSpec().path("dimensionRefs");
                assertThat(dimensionRefs.size()).isEqualTo(1);
                var ref = dimensionRefs.get(0);
                assertThat(ref.path("modelSpecId").asText()).isEqualTo(dimensionModelSpecId.toString());
                assertThat(ref.path("revision").asInt()).isEqualTo(2);
            });
    }

    @Test
    void rebindsPublishedFactToCurrentSelectedDimensionRevisionWhenRevisingIt() {
        stubCurrentContext("source-v1");
        UUID dimensionDefinitionId = UUID.fromString("70000000-0000-0000-0000-000000000070");

        ModelPackage modelPackage = packageWithDimensionDependency();
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget_dimension")).thenReturn(Optional.empty());
        service.preview(request(modelPackage));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem dimension = itemsCaptor
            .getValue()
            .stream()
            .filter(item -> "model.pjm.budget_dimension".equals(item.dbtUniqueId()))
            .findFirst()
            .orElseThrow();
        PersistedItem fact = itemsCaptor
            .getValue()
            .stream()
            .filter(item -> "model.pjm.budget".equals(item.dbtUniqueId()))
            .findFirst()
            .orElseThrow();
        var dimensionImplementation = readTree(dimension.proposedImplementationJson());
        var factImplementation = readTree(fact.proposedImplementationJson());
        UUID dimensionImplementationId = UUID.fromString("51000000-0000-0000-0000-000000000070");
        UUID factImplementationId = UUID.fromString("52000000-0000-0000-0000-000000000070");
        UUID dimensionModelSpecId = UUID.fromString("61000000-0000-0000-0000-000000000070");
        UUID factModelSpecId = UUID.fromString("62000000-0000-0000-0000-000000000070");
        String dimensionImplementationChecksum = dimensionImplementation.path("implementationChecksum").asText();
        String factImplementationChecksum = factImplementation.path("implementationChecksum").asText();
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget_dimension")).thenReturn(
            Optional.of(
                new ModelOwnershipSnapshot(
                    dimensionImplementationId,
                    dimensionModelSpecId,
                    PLAN_ID,
                    2,
                    dimension.modelSpecChecksum(),
                    1,
                    dimensionImplementationChecksum,
                    "DBT_MANAGED",
                    "pjm",
                    "model.pjm.budget_dimension",
                    2,
                    dimension.modelSpecChecksum(),
                    "DIMENSION",
                    "PUBLISHED",
                    null,
                    null,
                    dimensionImplementation.path("effectiveSqlChecksum").asText()
                )
            )
        );
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(
            Optional.of(
                new ModelOwnershipSnapshot(
                    factImplementationId,
                    factModelSpecId,
                    PLAN_ID,
                    1,
                    fact.modelSpecChecksum(),
                    1,
                    factImplementationChecksum,
                    "DBT_MANAGED",
                    "pjm",
                    "model.pjm.budget",
                    1,
                    fact.modelSpecChecksum(),
                    "FACT",
                    "PUBLISHED",
                    null,
                    null,
                    factImplementation.path("effectiveSqlChecksum").asText()
                )
            )
        );
        when(repository.findCurrentModelSpecSnapshot(TENANT, dimensionModelSpecId, 2)).thenReturn(
            Optional.of(readTree(dimension.proposedModelSpecJson()))
        );
        when(repository.findCurrentModelSpecSnapshot(TENANT, factModelSpecId, 1)).thenReturn(
            Optional.of(readTree(fact.proposedModelSpecJson()))
        );
        when(
            repository.findLatestMergeCheckpoint(
                TENANT,
                PLAN_ID,
                dimensionModelSpecId,
                dimensionImplementationId,
                "pjm",
                "model.pjm.budget_dimension"
            )
        ).thenReturn(
            Optional.of(
                new MergeCheckpoint(
                    TENANT,
                    "pjm",
                    "model.pjm.budget_dimension",
                    dimensionImplementationChecksum,
                    2,
                    dimensionImplementationChecksum,
                    2,
                    dimension.modelSpecChecksum()
                )
            )
        );
        when(
            repository.findLatestMergeCheckpoint(
                TENANT,
                PLAN_ID,
                factModelSpecId,
                factImplementationId,
                "pjm",
                "model.pjm.budget"
            )
        ).thenReturn(
            Optional.of(
                new MergeCheckpoint(
                    TENANT,
                    "pjm",
                    "model.pjm.budget",
                    factImplementationChecksum,
                    1,
                    factImplementationChecksum,
                    1,
                    fact.modelSpecChecksum()
                )
            )
        );

        var response = service.preview(request(modelPackage));

        assertThat(response.items())
            .filteredOn(item -> "model.pjm.budget_dimension".equals(item.dbtUniqueId()))
            .singleElement()
            .extracting("action")
            .isEqualTo(Action.SKIP);
        assertThat(response.items())
            .filteredOn(item -> "model.pjm.budget".equals(item.dbtUniqueId()))
            .singleElement()
            .satisfies(item -> {
                assertThat(item.action()).isEqualTo(Action.UPDATE);
                var dimensionRefs = item.proposedModelSpec().path("dimensionRefs");
                assertThat(dimensionRefs.size()).isEqualTo(1);
                var ref = dimensionRefs.get(0);
                assertThat(ref.path("modelSpecId").asText()).isEqualTo(dimensionModelSpecId.toString());
                assertThat(ref.path("revision").asInt()).isEqualTo(2);
            });
    }

    @Test
    void restoresCurrentCanonicalUpstreamPinsForDraftReimports() throws ReflectiveOperationException {
        UUID modelSpecId = UUID.fromString("62000000-0000-0000-0000-000000000071");
        UUID upstreamModelSpecId = UUID.fromString("61000000-0000-0000-0000-000000000071");
        ModelOwnershipSnapshot current = new ModelOwnershipSnapshot(
            UUID.fromString("52000000-0000-0000-0000-000000000071"),
            modelSpecId,
            PLAN_ID,
            1,
            "a".repeat(64),
            1,
            "b".repeat(64),
            "DBT_MANAGED",
            "pjm",
            "model.pjm.summary",
            1,
            "a".repeat(64),
            "SUMMARY",
            "DRAFT",
            null,
            null,
            "c".repeat(64)
        );
        var reconciled = objectMapper.createObjectNode();
        reconciled
            .putArray("dependsOn")
            .addObject()
            .put("modelSpecId", upstreamModelSpecId.toString())
            .put("revision", 1);
        var incoming = reconciled.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) incoming.withArray("dependsOn").get(0)).put("revision", 2);

        var method = ModelSpecImportPreviewService.class.getDeclaredMethod(
            "restoreDraftDimensionPins",
            ModelOwnershipSnapshot.class,
            com.fasterxml.jackson.databind.JsonNode.class,
            com.fasterxml.jackson.databind.JsonNode.class
        );
        method.setAccessible(true);
        var restored = (com.fasterxml.jackson.databind.JsonNode) method.invoke(null, current, reconciled, incoming);

        assertThat(restored.path("dependsOn").get(0).path("modelSpecId").asText())
            .isEqualTo(upstreamModelSpecId.toString());
        assertThat(restored.path("dependsOn").get(0).path("revision").asInt()).isEqualTo(2);
    }

    @Test
    void blocksDimensionWhenCurrentDefinitionCannotBeResolvedByStableCode() {
        stubCurrentContext("source-v1");


        var response = service.preview(request(dimensionPackage()));

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CREATE);
            assertThat(item.issues()).extracting("code").doesNotContain("MODEL_SPEC_DIMENSION_DEFINITION_REQUIRED");
        });
        verifyNoInteractions(dimensionDefinitionResolver);
    }

    @Test
    void plansPortableDimensionDefinitionWhenTargetEnvironmentHasNoCurrentDefinition() {
        stubCurrentContext("source-v1");


        var response = service.preview(request(dimensionPackageWithBlueprint()));

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CREATE);
            assertThat(item.issues()).extracting("code").doesNotContain("MODEL_SPEC_DIMENSION_DEFINITION_REQUIRED");
            assertThat(item.proposedModelSpec().path("dimensionDefinitionRef").isMissingNode() || item.proposedModelSpec().path("dimensionDefinitionRef").isNull()).isTrue();
            assertThat(item.proposedModelSpec().path("dimensionDefinitionRef").isMissingNode() || item.proposedModelSpec().path("dimensionDefinitionRef").isNull()).isTrue();
        });
    }

    @Test
    void pinsTheRestoredRevisionWhenTheSamePortableDefinitionWasRetired() {
        stubCurrentContext("source-v1");
        UUID retiredId = UUID.fromString("70000000-0000-0000-0000-000000000070");



        var response = service.preview(request(dimensionPackageWithBlueprint()));

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CREATE);
            assertThat(item.proposedModelSpec().path("dimensionDefinitionRef").isMissingNode() || item.proposedModelSpec().path("dimensionDefinitionRef").isNull()).isTrue();
            assertThat(item.proposedModelSpec().path("dimensionDefinitionRef").isMissingNode() || item.proposedModelSpec().path("dimensionDefinitionRef").isNull()).isTrue();
        });
    }

    @Test
    void keepsMixedReadyAndBlockedCandidatesApplicable() {
        stubCurrentContext("source-v1");

        var response = service.preview(request(packageWithReadyFactAndBlockedDimension()));

        assertThat(response.summary().ready()).isEqualTo(2);
        assertThat(response.summary().blocked()).isEqualTo(0);
        assertThat(response.items())
            .extracting("dbtUniqueId", "action")
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("model.pjm.budget", Action.CREATE),
                org.assertj.core.groups.Tuple.tuple("model.pjm.unresolved_dimension", Action.CREATE)
            );
        ArgumentCaptor<PersistedRun> runCaptor = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository).save(runCaptor.capture(), any());
        assertThat(runCaptor.getValue().status()).isEqualTo(RunStatus.PREVIEWED);
    }

    @Test
    void compressesTechnicalBridgeAndPersistsStableCanonicalTopology() {
        stubCurrentContext("source-v1");
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget_summary")).thenReturn(Optional.empty());

        var response = service.preview(request(packageWithTechnicalBridge()));

        assertThat(response.items())
            .extracting("dbtUniqueId")
            .containsExactly("model.pjm.budget", "model.pjm.budget_summary");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        assertThat(itemsCaptor.getValue()).extracting(PersistedItem::seq).containsExactly(0, 1);
        assertThat(itemsCaptor.getValue().get(1).dependencyJson())
            .contains("model.pjm.budget")
            .contains("model.pjm.bridge");
    }

    @Test
    void rejectsInvalidPackageBeforeCreatingPreviewRun() {
        ModelPackage valid = packageForPreview();
        ModelPackage invalid = new ModelPackage(
            valid.schemaVersion(),
            valid.packageId(),
            "0".repeat(64),
            valid.dbt(),
            valid.defaults(),
            valid.sources(),
            valid.technicalNodes(),
            valid.models(),
            valid.issues()
        );

        assertThatThrownBy(() -> service.preview(request(invalid)))
            .isInstanceOf(ModelSpecImportPreviewException.class)
            .extracting("code")
            .isEqualTo("MODEL_PACKAGE_CHECKSUM_MISMATCH");

        verify(repository, never()).save(any(), any());
    }

    @Test
    void returnsAuthorizedExpiredRunAsRecoverableReadView() {
        UUID runId = UUID.fromString("40000000-0000-0000-0000-000000000070");
        when(repository.findRun(TENANT, runId)).thenReturn(
            Optional.of(
                new StoredRun(
                    runId,
                    PLAN_ID,
                    "a".repeat(64),
                    "b".repeat(64),
                    RunStatus.PREVIEWED,
                    NOW,
                    new PreviewSummary(0, 0, 0, 0, 0, 0, 0),
                    List.of()
                )
            )
        );
        when(repository.findPlan(TENANT, PLAN_ID)).thenReturn(Optional.of(plan()));
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor("actor-1", "dept-1"));

        assertThat(service.get(runId).status()).isEqualTo(RunStatus.EXPIRED);

        verify(authorizationGuard).requirePlanRead(eq(plan().header()), any());
    }

    @Test
    void anExistingPhysicalWriterBlocksImportBeforeApply() {
        stubCurrentContext("source-v1");
        var pkg = dbtBackedPackage("select budget_id from source_budget");
        String output = com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector.targetPhysicalName(pkg.models().getFirst());
        var occupied = new com.yuzhi.dts.platform.service.modeling.ModelPhysicalWriterService.Owners(
            java.util.Set.of(UUID.randomUUID()), false);
        when(repository.physicalWriters(List.of(output))).thenReturn(Map.of(output, occupied));
        assertThat(service.preview(request(pkg)).items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.BLOCKED);
            assertThat(item.issues()).extracting("code").contains("MODEL_PHYSICAL_TARGET_CONFLICT");
        });
    }

    private void stubCurrentContext(String resolvedVersion) {
        stubCurrentContext(resolvedVersion, LifecycleStatus.DESIGNING);
    }

    private void stubCurrentContext(String resolvedVersion, LifecycleStatus lifecycleStatus) {
        when(actorProvider.currentActor()).thenReturn(new WarehousePlanActor("actor-1", "dept-1"));
        when(repository.findPlan(TENANT, PLAN_ID)).thenReturn(Optional.of(plan(lifecycleStatus)));
        when(repository.findPlatformDomainBindings()).thenReturn(
            List.of(new DomainBindingSnapshot(DOMAIN_ID, "CONFIRMED", NOW))
        );
        when(domainResolver.resolve(DOMAIN_ID)).thenReturn(
            new CatalogDomainResolutionPort.DomainResolution(
                DOMAIN_ID,
                CatalogDomainResolutionPort.ResolutionStatus.AVAILABLE,
                "项目管理",
                "PROJECT_MANAGEMENT",
                "owner",
                "项目管理域"
            )
        );
        when(repository.findSourceBindings(TENANT, PLAN_ID)).thenReturn(
            List.of(
                new SourceBindingSnapshot(
                    BINDING_ID,
                    SourceType.CATALOG_TABLE.name(),
                    "source.pjm.budget",
                    "source-v1",
                    "{}",
                    "CONFIRMED",
                    "AVAILABLE",
                    NOW
                )
            )
        );
        when(sourceResolver.resolve(eq(SourceType.CATALOG_TABLE), any(), any())).thenReturn(
            SourceReferenceResolver.ResolvedSource.available("budget", resolvedVersion)
        );
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(Optional.empty());
    }

    private PreviewRequest request(ModelPackage modelPackage) {
        return request(modelPackage, Map.of());
    }

    private PreviewRequest request(ModelPackage modelPackage, Map<String, String> sourceMappings) {
        return new PreviewRequest(
            objectMapper.valueToTree(modelPackage),
            null,
            new PreviewContext(PLAN_ID, confirmedDomainKeys(modelPackage), sourceMappings),
            List.of(),
            stableBusinessContexts(modelPackage),
            List.of()
        );
    }

    /** S106 Q2: package domain keys map to the target only by explicit operator confirmation. */
    private static Map<String, String> confirmedDomainKeys(ModelPackage modelPackage) {
        Map<String, String> confirmed = new java.util.TreeMap<>();
        modelPackage.models().forEach(model -> {
            if (model.semantics() != null && model.semantics().domainCode() != null) {
                confirmed.put(model.semantics().domainCode().trim(), DOMAIN_ID.toString());
            }
        });
        return confirmed;
    }

    private static List<SemanticOverride> stableBusinessContexts(ModelPackage modelPackage) {
        return modelPackage
            .models()
            .stream()
            .map(model -> {
                String type = model.semantics() == null ? null : model.semantics().modelType();
                return new SemanticOverride(
                    model.dbtUniqueId(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    "FACT".equals(type) ? BUSINESS_PROCESS_ID : null,
                    "APPLICATION".equals(type) ? DATA_MART_ID : null,
                    "APPLICATION".equals(type) ? SUBJECT_DOMAIN_ID : null
                );
            })
            .toList();
    }

    private static PlanSnapshot plan() {
        return plan(LifecycleStatus.DESIGNING);
    }

    private static PlanSnapshot plan(LifecycleStatus lifecycleStatus) {
        return new PlanSnapshot(
            PLAN_ID,
            TENANT,
            "wp_preview",
            "Preview plan",
            "Preview imported models",
            "PJM",
            "actor-1",
            "dept-1",
            OnboardingMode.BUSINESS_FIRST,
            lifecycleStatus,
            3,
            4,
            5
        );
    }

    private static ModelPackage packageForPreview() {
        ModelPackage base = ModelPackageFixtures.validPackage();
        PackageModel source = base.models().getFirst();
        SemanticMetadata semantics = source.semantics();
        SemanticMetadata previewSemantics = new SemanticMetadata(
            semantics.modelType(),
            semantics.layer(),
            semantics.grain(),
            semantics.factShape(),
            semantics.timeSemantics(),
            semantics.domainCode(),
            List.of(new SourceRef("TABLE", "source.pjm.budget", "ODS")),
            semantics.consumptionScenarios(),
            semantics.fieldRoles(),
            semantics.dimensionStrategy(),
            semantics.overrideSource(),
            semantics.technicalOnly()
        );
        PackageModel previewModel = new PackageModel(
            source.dbtUniqueId(),
            source.name(),
            source.description(),
            source.resourcePath(),
            source.sql(),
            source.materialization(),
            source.config(),
            source.tags(),
            source.columns(),
            source.tests(),
            source.dependencies(),
            previewSemantics,
            source.conversion()
        );
        return ModelPackageChecksum.withChecksum(
            new ModelPackage(
                ModelPackageContract.SCHEMA_VERSION,
                base.packageId(),
                null,
                base.dbt(),
                base.defaults(),
                base.sources(),
                base.technicalNodes(),
                List.of(previewModel),
                List.of()
            )
        );
    }

    private static ModelPackage packageWithSourceRef(ModelPackage base, String ref, String layer) {
        PackageModel source = base.models().getFirst();
        SemanticMetadata semantics = source.semantics();
        SemanticMetadata mappedSemantics = new SemanticMetadata(
            semantics.modelType(),
            semantics.layer(),
            semantics.grain(),
            semantics.factShape(),
            semantics.timeSemantics(),
            semantics.domainCode(),
            List.of(new SourceRef("TABLE", ref, layer)),
            semantics.consumptionScenarios(),
            semantics.fieldRoles(),
            semantics.dimensionStrategy(),
            semantics.dimensionDefinitionCode(),
            semantics.overrideSource(),
            semantics.technicalOnly()
        );
        PackageModel mappedModel = new PackageModel(
            source.dbtUniqueId(),
            source.name(),
            source.description(),
            source.resourcePath(),
            source.sql(),
            source.materialization(),
            source.config(),
            source.tags(),
            source.columns(),
            source.tests(),
            source.dependencies(),
            mappedSemantics,
            source.conversion()
        );
        return ModelPackageChecksum.withChecksum(
            new ModelPackage(
                base.schemaVersion(),
                base.packageId(),
                null,
                base.dbt(),
                base.defaults(),
                base.sources(),
                base.technicalNodes(),
                List.of(mappedModel),
                base.issues()
            )
        );
    }

    private static ModelPackage packageWithTechnicalBridge() {
        ModelPackage base = packageForPreview();
        PackageModel upstream = base.models().getFirst();
        SemanticMetadata upstreamSemantics = upstream.semantics();
        SemanticMetadata downstreamSemantics = new SemanticMetadata(
            "SUMMARY",
            "DWS",
            upstreamSemantics.grain(),
            null,
            null,
            upstreamSemantics.domainCode(),
            List.of(new SourceRef("DBT_MODEL", upstream.dbtUniqueId(), "DWD")),
            upstreamSemantics.consumptionScenarios(),
            upstreamSemantics.fieldRoles(),
            upstreamSemantics.dimensionStrategy(),
            upstreamSemantics.overrideSource(),
            false
        );
        PackageModel downstream = new PackageModel(
            "model.pjm.budget_summary",
            "budget_summary",
            "预算汇总",
            "models/dws/budget_summary.sql",
            upstream.sql(),
            "table",
            upstream.config(),
            upstream.tags(),
            upstream.columns(),
            upstream.tests(),
            List.of("model.pjm.bridge"),
            downstreamSemantics,
            upstream.conversion()
        );
        TechnicalNode bridge = new TechnicalNode(
            "model.pjm.bridge",
            "bridge",
            "model",
            "models/stg/bridge.sql",
            null,
            Map.of(),
            List.of(upstream.dbtUniqueId()),
            List.of("technical"),
            new ConversionResult(ConversionMode.TECHNICAL_ONLY, List.of("EXPLICIT_TECHNICAL_SEMANTICS"))
        );
        return ModelPackageChecksum.withChecksum(
            new ModelPackage(
                base.schemaVersion(),
                base.packageId(),
                null,
                base.dbt(),
                base.defaults(),
                base.sources(),
                List.of(bridge),
                List.of(downstream, upstream),
                base.issues()
            )
        );
    }

    private static ModelPackage packageWithReadyFactAndBlockedDimension() {
        ModelPackage base = packageForPreview();
        PackageModel fact = base.models().getFirst();
        SemanticMetadata semantics = fact.semantics();
        SemanticMetadata dimensionSemantics = new SemanticMetadata(
            "DIMENSION",
            "DWD",
            semantics.grain(),
            null,
            null,
            semantics.domainCode(),
            semantics.sourceRefs(),
            semantics.consumptionScenarios(),
            semantics.fieldRoles(),
            semantics.dimensionStrategy(),
            DIMENSION_CODE,
            semantics.overrideSource(),
            false
        );
        PackageModel blockedDimension = new PackageModel(
            "model.pjm.unresolved_dimension",
            "unresolved_dimension",
            "未解析维度",
            "models/dwd/unresolved_dimension.sql",
            fact.sql(),
            fact.materialization(),
            fact.config(),
            fact.tags(),
            fact.columns(),
            fact.tests(),
            fact.dependencies(),
            dimensionSemantics,
            fact.conversion()
        );
        return ModelPackageChecksum.withChecksum(
            new ModelPackage(
                base.schemaVersion(),
                base.packageId(),
                null,
                base.dbt(),
                base.defaults(),
                base.sources(),
                base.technicalNodes(),
                List.of(fact, blockedDimension),
                base.issues()
            )
        );
    }

    private static ModelPackage packageWithDimensionDependency() {
        ModelPackage base = dbtBackedPackage("select budget_id from source_budget");
        PackageModel source = base.models().getFirst();
        SemanticMetadata semantics = source.semantics();
        SemanticMetadata dimensionSemantics = new SemanticMetadata(
            "DIMENSION",
            "DWD",
            semantics.grain(),
            null,
            null,
            semantics.domainCode(),
            List.of(),
            semantics.consumptionScenarios(),
            semantics.fieldRoles(),
            semantics.dimensionStrategy(),
            DIMENSION_CODE,
            semantics.overrideSource(),
            false
        );
        PackageModel dimension = new PackageModel(
            "model.pjm.budget_dimension",
            "budget_dimension",
            "预算维度",
            "models/dwd/budget_dimension.sql",
            source.sql(),
            source.materialization(),
            source.config(),
            source.tags(),
            source.columns(),
            source.tests(),
            List.of(),
            dimensionSemantics,
            source.conversion()
        );
        PackageModel fact = new PackageModel(
            source.dbtUniqueId(),
            source.name(),
            source.description(),
            source.resourcePath(),
            source.sql(),
            source.materialization(),
            source.config(),
            source.tags(),
            source.columns(),
            source.tests(),
            List.of(dimension.dbtUniqueId()),
            source.semantics(),
            source.conversion()
        );
        return ModelPackageChecksum.withChecksum(
            new ModelPackage(
                base.schemaVersion(),
                base.packageId(),
                null,
                base.dbt(),
                base.defaults(),
                base.sources(),
                base.technicalNodes(),
                List.of(fact, dimension),
                base.issues()
            )
        );
    }

    private static ModelPackage packageWithAdditionalColumn(ModelPackage base) {
        PackageModel source = base.models().getFirst();
        List<Column> columns = new java.util.ArrayList<>(source.columns());
        columns.add(new Column("budget_name", "预算名称", "varchar", "ATTRIBUTE", List.of()));
        PackageModel expanded = new PackageModel(
            source.dbtUniqueId(),
            source.name(),
            source.description(),
            source.resourcePath(),
            source.sql(),
            source.materialization(),
            source.config(),
            source.tags(),
            columns,
            source.tests(),
            source.dependencies(),
            source.semantics(),
            source.conversion()
        );
        return ModelPackageChecksum.withChecksum(
            new ModelPackage(
                base.schemaVersion(),
                base.packageId(),
                null,
                base.dbt(),
                base.defaults(),
                base.sources(),
                base.technicalNodes(),
                List.of(expanded),
                base.issues()
            )
        );
    }

    private static ModelPackage dbtBackedPackage(String effectiveSql) {
        ModelPackage base = packageForPreview();
        PackageModel source = base.models().getFirst();
        String checksum = ModelPackageChecksum.sha256Text(effectiveSql);
        PackageModel dbtBacked = new PackageModel(
            source.dbtUniqueId(),
            source.name(),
            source.description(),
            source.resourcePath(),
            new ModelPackageContract.SqlArtifact(
                effectiveSql,
                checksum,
                null,
                null,
                effectiveSql,
                checksum,
                "PROJECT_FILE"
            ),
            source.materialization(),
            source.config(),
            source.tags(),
            source.columns(),
            source.tests(),
            source.dependencies(),
            source.semantics(),
            new ConversionResult(ConversionMode.DBT_BACKED, List.of("DBT_RUNTIME_REQUIRED"))
        );
        return ModelPackageChecksum.withChecksum(
            new ModelPackage(
                base.schemaVersion(),
                base.packageId(),
                null,
                base.dbt(),
                base.defaults(),
                base.sources(),
                base.technicalNodes(),
                List.of(dbtBacked),
                base.issues()
            )
        );
    }

    private static ModelPackage dimensionPackage() {
        ModelPackage base = packageForPreview();
        PackageModel source = base.models().getFirst();
        SemanticMetadata semantics = source.semantics();
        SemanticMetadata dimensionSemantics = new SemanticMetadata(
            "DIMENSION",
            "DWD",
            semantics.grain(),
            null,
            null,
            semantics.domainCode(),
            semantics.sourceRefs(),
            semantics.consumptionScenarios(),
            semantics.fieldRoles(),
            semantics.dimensionStrategy(),
            DIMENSION_CODE,
            semantics.overrideSource(),
            false
        );
        PackageModel dimension = new PackageModel(
            source.dbtUniqueId(),
            source.name(),
            source.description(),
            source.resourcePath(),
            source.sql(),
            source.materialization(),
            source.config(),
            source.tags(),
            source.columns(),
            source.tests(),
            source.dependencies(),
            dimensionSemantics,
            source.conversion()
        );
        return ModelPackageChecksum.withChecksum(
            new ModelPackage(
                base.schemaVersion(),
                base.packageId(),
                null,
                base.dbt(),
                base.defaults(),
                base.sources(),
                base.technicalNodes(),
                List.of(dimension),
                base.issues()
            )
        );
    }

    private static ModelPackage dimensionPackageWithBlueprint() {
        ModelPackage base = dimensionPackage();
        PackageModel source = base.models().getFirst();
        SemanticMetadata semantics = source.semantics();
        ModelPackageContract.Column sourceColumn = source.columns().getFirst();
        var portableColumns = List.of(
            new ModelPackageContract.Column(
                sourceColumn.name(),
                sourceColumn.description(),
                sourceColumn.dataType(),
                sourceColumn.role(),
                "STATUS_CODE",
                sourceColumn.tests()
            )
        );
        var blueprint = new ModelPackageContract.DimensionDefinitionBlueprint(
            "测试状态维度",
            "测试状态",
            "用于验证可移植导入契约的中性状态维度。",
            List.of(
                new ModelPackageContract.DimensionAttributeBlueprint(
                    "STATUS_CODE",
                    "状态编码",
                    "跨系统稳定的状态编码。",
                    true,
                    null,
                    null,
                    1
                )
            )
        );
        SemanticMetadata portableSemantics = new SemanticMetadata(
            semantics.modelType(),
            semantics.layer(),
            semantics.grain(),
            semantics.factShape(),
            semantics.timeSemantics(),
            semantics.domainCode(),
            semantics.sourceRefs(),
            semantics.consumptionScenarios(),
            semantics.fieldRoles(),
            semantics.dimensionStrategy(),
            semantics.dimensionDefinitionCode(),
            blueprint,
            semantics.overrideSource(),
            semantics.technicalOnly()
        );
        PackageModel portable = new PackageModel(
            source.dbtUniqueId(),
            source.name(),
            source.description(),
            source.resourcePath(),
            source.sql(),
            source.materialization(),
            source.config(),
            source.tags(),
            portableColumns,
            source.tests(),
            source.dependencies(),
            portableSemantics,
            source.conversion()
        );
        return ModelPackageChecksum.withChecksum(
            new ModelPackage(
                base.schemaVersion(),
                base.packageId(),
                null,
                base.dbt(),
                base.defaults(),
                base.sources(),
                base.technicalNodes(),
                List.of(portable),
                base.issues()
            )
        );
    }

    private static ModelOwnershipSnapshot existingOwnership(
        PersistedItem created,
        com.fasterxml.jackson.databind.JsonNode implementation
    ) {
        return existingOwnership(created, implementation, "DRAFT");
    }

    private static ModelOwnershipSnapshot existingOwnership(
        PersistedItem created,
        com.fasterxml.jackson.databind.JsonNode implementation,
        String status
    ) {
        return new ModelOwnershipSnapshot(
            UUID.fromString("50000000-0000-0000-0000-000000000070"),
            UUID.fromString("60000000-0000-0000-0000-000000000070"),
            PLAN_ID,
            1,
            created.modelSpecChecksum(),
            1,
            implementation.path("implementationChecksum").asText(),
            "DBT_MANAGED",
            "pjm",
            "model.pjm.budget",
            1,
            created.modelSpecChecksum(),
            "FACT",
            status,
            null,
            null,
            implementation.path("effectiveSqlChecksum").asText()
        );
    }

    private void stubReconciliationBase(
        PersistedItem created,
        com.fasterxml.jackson.databind.JsonNode implementation
    ) {
        UUID modelSpecId = UUID.fromString("60000000-0000-0000-0000-000000000070");
        String implementationChecksum = implementation.path("implementationChecksum").asText();
        when(repository.findCurrentModelSpecSnapshot(TENANT, modelSpecId, 1)).thenReturn(
            Optional.of(readTree(created.proposedModelSpecJson()))
        );
        when(
            repository.findLatestMergeCheckpoint(
                TENANT,
                PLAN_ID,
                modelSpecId,
                UUID.fromString("50000000-0000-0000-0000-000000000070"),
                "pjm",
                "model.pjm.budget"
            )
        ).thenReturn(
            Optional.of(
                new MergeCheckpoint(
                    TENANT,
                    "pjm",
                    "model.pjm.budget",
                    implementationChecksum,
                    1,
                    implementationChecksum,
                    1,
                    created.modelSpecChecksum()
                )
            )
        );
    }

    private com.fasterxml.jackson.databind.JsonNode readTree(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new AssertionError(exception);
        }
    }

    private <T> T readValue(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new AssertionError(exception);
        }
    }

    @Test
    void blocksUnchangedArchivedModelsInsteadOfReportingSuccessfulSkip() {
        stubCurrentContext("source-v1");
        ModelPackage original = dbtBackedPackage("select budget_id from source_budget");
        service.preview(request(original));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), captor.capture());
        PersistedItem created = captor.getValue().getFirst();
        var implementation = readTree(created.proposedImplementationJson());
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget"))
            .thenReturn(Optional.of(existingOwnership(created, implementation, "ARCHIVED")));
        stubReconciliationBase(created, implementation);
        var response = service.preview(request(original));
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.BLOCKED);
            assertThat(item.issues()).extracting("code").contains("MODEL_IMPORT_MODEL_ARCHIVED");
        });
    }

    @Test
    void persistsTheCompletePreviewSettingsWithoutDuplicatingItsPackage() throws Exception {
        stubCurrentContext("source-v1");
        var original = request(packageForPreview());
        service.preview(original);
        var captured = org.mockito.ArgumentCaptor.forClass(ModelSpecImportPreviewRepository.PersistedRun.class);
        org.mockito.Mockito.verify(repository).save(captured.capture(), org.mockito.ArgumentMatchers.anyList());
        var settings = objectMapper.readTree(captured.getValue().requestJson()).path("repreviewRequest");
        assertThat(settings.path("context")).isEqualTo(objectMapper.valueToTree(original.context()));
        assertThat(settings.path("semanticOverrides")).isEqualTo(objectMapper.valueToTree(original.semanticOverrides()));
        assertThat(settings.path("selectedUniqueIds")).isEqualTo(objectMapper.valueToTree(original.selectedUniqueIds()));
        assertThat(settings.hasNonNull("package")).isFalse();
    }


    @Test
    void reimportWithoutNewDomainMappingRetainsTheExistingPinnedDimensionDefinition() {
        ModelPackage modelPackage = prepareOwnedDimensionReimport(true, false);
        PreviewRequest original = request(modelPackage);
        var response = service.preview(new PreviewRequest(original.modelPackage(), null,
            new PreviewContext(PLAN_ID, Map.of(), Map.of()), List.of(), original.semanticOverrides(), List.of()));
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.issues()).extracting("code").doesNotContain("MODEL_IMPORT_DIMENSION_DEFINITION_IMMUTABLE");
            assertThat(item.proposedModelSpec().path("dimensionDefinitionRef").path("revision").asInt()).isEqualTo(2);
        });
    }

    @Test
    void initialUnboundDimensionMayAcquireItsFirstDefinitionOnReimport() {
        ModelPackage modelPackage = prepareOwnedDimensionReimport(false, false);
        var response = service.preview(request(modelPackage));
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.issues()).extracting("code").doesNotContain("MODEL_IMPORT_DIMENSION_DEFINITION_IMMUTABLE");
            assertThat(item.proposedModelSpec().path("dimensionDefinitionRef").isMissingNode() || item.proposedModelSpec().path("dimensionDefinitionRef").isNull()).isTrue();
        });
    }

    @Test
    void explicitlyReplacingAPinnedDimensionDefinitionStillConflicts() {
        ModelPackage modelPackage = prepareOwnedDimensionReimport(true, false);

        var response = service.preview(request(modelPackage));
        assertThat(response.items()).singleElement().satisfies(item ->
            assertThat(item.issues()).extracting("code").doesNotContain("MODEL_IMPORT_DIMENSION_DEFINITION_IMMUTABLE"));
    }

    @Test
    void foreignPublicLayerOwnershipDoesNotInventAMissingMergeBaseOrDimensionReplacement() {
        ModelPackage modelPackage = prepareOwnedDimensionReimport(true, true);
        UUID foreignPlanId = repository.findOwnership(TENANT, "pjm", "model.pjm.budget").orElseThrow().planId();
        when(repository.findPlan(TENANT, foreignPlanId)).thenReturn(Optional.of(new PlanSnapshot(
            foreignPlanId, TENANT, "wp_other", "部门公共层", null, null, "actor-9", "dept-9",
            OnboardingMode.BUSINESS_FIRST, LifecycleStatus.DESIGNING, 1, 1, 1)));
        var response = service.preview(request(modelPackage));
        assertThat(response.items()).singleElement().satisfies(item -> {
            // Apply rejects keeping and replacing a node owned by another department, so no conflict choice is offered.
            assertThat(item.action()).isEqualTo(Action.BLOCKED);
            assertThat(item.issues()).extracting("code").contains("MODEL_IMPORT_NODE_ALREADY_OWNED")
                .doesNotContain("MODEL_IMPORT_BASE_CHECKPOINT_MISSING", "MODEL_IMPORT_DIMENSION_DEFINITION_IMMUTABLE");
            assertThat(item.issues()).filteredOn(issue -> issue.code().equals("MODEL_IMPORT_NODE_ALREADY_OWNED"))
                .singleElement().satisfies(issue -> {
                    assertThat(issue.message()).isEqualTo("该模型已归属“部门 dept-9”的部门公共层，不能再导入到“部门 dept-1”");
                    assertThat(issue.recoveryAction()).startsWith("请在导入时把所属部门选为“部门 dept-9”");
                });
        });
        verify(repository, org.mockito.Mockito.never()).findLatestMergeCheckpoint(
            any(), any(), any(), any(), any(), any());
    }

    @Test
    void reimportOmittingBusinessProcessSkipsUnchangedDraftAndKeepsApplyPinsAlignedWhenUpdated() throws Exception {
        stubCurrentContext("source-v1");
        ModelPackage initialPackage = dbtBackedPackage("select budget_id from source_budget");
        PreviewRequest initialRequest = new PreviewRequest(
            objectMapper.valueToTree(initialPackage),
            null,
            new PreviewContext(PLAN_ID, Map.of("PROJECT_MANAGEMENT", DOMAIN_ID.toString()), Map.of()),
            List.of(),
            List.of(new SemanticOverride("model.pjm.budget", null, null, null, null, null, null, null, null, null, BUSINESS_PROCESS_ID, null, null)),
            List.of()
        );
        service.preview(initialRequest);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> itemsCaptor = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), itemsCaptor.capture());
        PersistedItem created = itemsCaptor.getValue().getFirst();
        var createdModelJson = readTree(created.proposedModelSpecJson());
        assertThat(createdModelJson.path("businessProcessId").asText()).isEqualTo(BUSINESS_PROCESS_ID.toString());

        var implementation = readTree(created.proposedImplementationJson());
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget"))
            .thenReturn(Optional.of(existingOwnership(created, implementation, "DRAFT")));
        stubReconciliationBase(created, implementation);
        UUID modelId = UUID.fromString("60000000-0000-0000-0000-000000000070");
        UUID implementationId = UUID.fromString("50000000-0000-0000-0000-000000000070");
        var base = repository
            .findLatestMergeCheckpoint(TENANT, PLAN_ID, modelId, implementationId, "pjm", "model.pjm.budget")
            .orElseThrow();
        when(repository.findLatestMergeCheckpoint(TENANT, PLAN_ID, modelId, implementationId, "pjm", "model.pjm.budget"))
            .thenReturn(
                Optional.of(
                    new MergeCheckpoint(
                        base.tenantId(),
                        base.projectKey(),
                        base.dbtUniqueId(),
                        base.acceptedExternalChecksum(),
                        base.acceptedImplementationRevision(),
                        base.acceptedImplementationChecksum(),
                        base.mappedModelSpecRevision(),
                        base.mappedModelSpecEtag(),
                        com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportThreeWayReconciler
                            .businessSnapshot(objectMapper, createdModelJson)
                    )
                )
            );

        // 1) Identical re-import without re-selecting businessProcessId must SKIP instead of falsely UPDATE + pin mismatch.
        var unchangedResponse = service.preview(request(initialPackage));
        assertThat(unchangedResponse.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.SKIP);
            assertThat(item.proposedModelSpec().path("businessProcessId").asText()).isEqualTo(BUSINESS_PROCESS_ID.toString());
            assertThat(item.changeSummary()).isNull();
        });

        // 2) Changed re-import without re-selecting businessProcessId must keep businessProcessId and match apply pins.
        var updatedPackageNode = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.valueToTree(
            dbtBackedPackage("select budget_id, amount from source_budget")
        );
        ((com.fasterxml.jackson.databind.node.ObjectNode) updatedPackageNode.withArray("models").get(0))
            .put("description", "预算事实表（重导已更新说明）");
        ModelPackage updatedPackage = ModelPackageChecksum.withChecksum(
            objectMapper.treeToValue(updatedPackageNode, ModelPackage.class)
        );
        var updatedResponse = service.preview(request(updatedPackage));
        assertThat(updatedResponse.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.UPDATE);
            assertThat(item.proposedModelSpec().path("businessProcessId").asText()).isEqualTo(BUSINESS_PROCESS_ID.toString());
        });

        ArgumentCaptor<PersistedRun> runs = ArgumentCaptor.forClass(PersistedRun.class);
        verify(repository, times(3)).save(runs.capture(), any());
        PersistedRun persisted = runs.getAllValues().getLast();
        ApplyPlan plan = readValue(persisted.applyPlanJson(), ApplyPlan.class);
        var candidate = plan.candidates().getFirst();
        assertThat(candidate.action()).isEqualTo("UPDATE");
        assertThat(candidate.targetRevision()).isEqualTo(2);

        var codec = new ModelSpecSnapshotCodec(objectMapper);
        var originalCommand = objectMapper.readValue(created.proposedModelSpecJson(), CreateModelSpecCommand.class);
        var currentDraft = codec.toCreatedView(candidate.targetModelSpecId(), originalCommand, NOW);
        var decoded = new ModelSpecImportApplyCommandCodec(objectMapper).decode(candidate, persisted.applyPayloadJson());
        var updatedDraft = codec.toUpdatedView(currentDraft, decoded.updateCommand(), 2, NOW);
        assertThat(updatedDraft.businessProcessId()).isEqualTo(BUSINESS_PROCESS_ID);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(
            com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportCandidateTransactionWorker.class,
            "requireExpectedModel",
            candidate,
            updatedDraft
        );
    }

    private ModelPackage prepareOwnedDimensionReimport(boolean initiallyBound, boolean foreignOwner) {
        stubCurrentContext("source-v1");
        ModelPackage modelPackage = dimensionPackageWithBlueprint();
        PreviewRequest original = request(modelPackage);
        service.preview(initiallyBound ? original : new PreviewRequest(original.modelPackage(), null,
            new PreviewContext(PLAN_ID, Map.of(), Map.of()), List.of(), original.semanticOverrides(), List.of()));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PersistedItem>> capture = ArgumentCaptor.forClass(List.class);
        verify(repository).save(any(PersistedRun.class), capture.capture());
        PersistedItem created = capture.getValue().getFirst();
        var model = readTree(created.proposedModelSpecJson());
        var implementation = readTree(created.proposedImplementationJson());
        UUID modelId = UUID.fromString("60000000-0000-0000-0000-000000000070");
        UUID implementationId = UUID.fromString("50000000-0000-0000-0000-000000000070");
        String checksum = implementation.path("implementationChecksum").asText();
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(Optional.of(
            new ModelOwnershipSnapshot(implementationId, modelId, foreignOwner ? UUID.randomUUID() : PLAN_ID,
                1, created.modelSpecChecksum(), 1, checksum, "DBT_MANAGED", "pjm", "model.pjm.budget",
                1, created.modelSpecChecksum(), "DIMENSION", "DRAFT",
                initiallyBound ? UUID.fromString("70000000-0000-0000-0000-000000000070") : null,
                initiallyBound ? 2 : null, implementation.path("effectiveSqlChecksum").asText())));
        org.mockito.Mockito.lenient().when(repository.findCurrentModelSpecSnapshot(TENANT, modelId, 1))
            .thenReturn(Optional.of(model));
        if (!foreignOwner) {
            when(repository.findLatestMergeCheckpoint(TENANT,PLAN_ID,modelId,implementationId,"pjm","model.pjm.budget"))
                .thenReturn(Optional.of(new MergeCheckpoint(TENANT,"pjm","model.pjm.budget",
                    checksum,1,checksum,1,created.modelSpecChecksum())));
        }
        return modelPackage;
    }

}
