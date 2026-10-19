package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationChecksumCodec;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.CreateModelSpecCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import com.yuzhi.dts.platform.service.modeling.ModelingSourceScopeGuard;
import com.yuzhi.dts.platform.service.modeling.imports.ModelPackageFixtures;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPayloadCodec;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.dimension.DimensionDefinitionImportResolver;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Action;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.FieldResolution;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewContext;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewRequest;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.SemanticOverride;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.DomainBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.ModelOwnershipSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PersistedItem;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PlanSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.SourceBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.MergeCheckpoint;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportThreeWayReconciler;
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
import org.mockito.ArgumentCaptor;

class ModelImportFloorPreviewTest {
    private static final String TENANT = "tenant-floor";
    private static final UUID PLAN = UUID.randomUUID();
    private static final UUID DOMAIN = UUID.randomUUID();
    private static final UUID MODEL = UUID.randomUUID();
    private static final UUID IMPLEMENTATION = UUID.randomUUID();
    private static final UUID PROCESS = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-10-19T00:00:00Z");
    private final ObjectMapper mapper = new ObjectMapper();
    private final ModelSpecImportPreviewRepository repository = mock(ModelSpecImportPreviewRepository.class);
    private ModelSpecImportPreviewService service;

    @BeforeEach void setUp() {
        var domainResolver = mock(CatalogDomainResolutionPort.class);
        var sourceResolver = mock(SourceReferenceResolver.class);
        var actor = mock(WarehousePlanActorProvider.class);
        service = new ModelSpecImportPreviewService(repository, domainResolver, sourceResolver, actor,
            mock(WarehousePlanAuthorizationGuard.class), mapper,
            new ModelPackageCanonicalProjector(mapper, new ModelSpecSnapshotCodec(mapper), new ModelImplementationChecksumCodec(mapper)),
            mock(DimensionDefinitionImportResolver.class), new ModelSpecImportApplyPayloadCodec(mapper),
            TENANT, Clock.fixed(NOW, ZoneOffset.UTC));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sourceScope", mock(ModelingSourceScopeGuard.class));
        when(actor.currentActor()).thenReturn(new WarehousePlanActor("actor", "dept"));
        when(repository.findPlan(TENANT, PLAN)).thenReturn(Optional.of(new PlanSnapshot(
            PLAN, TENANT, "floor_preview", "Floor preview", "Floor checks", "PJM", "actor", "dept",
            OnboardingMode.BUSINESS_FIRST, LifecycleStatus.DESIGNING, 1, 1, 1)));
        when(repository.findPlatformDomainBindings()).thenReturn(List.of(new DomainBindingSnapshot(DOMAIN, "CONFIRMED", NOW)));
        when(domainResolver.resolve(DOMAIN)).thenReturn(new CatalogDomainResolutionPort.DomainResolution(DOMAIN,
            CatalogDomainResolutionPort.ResolutionStatus.AVAILABLE, "项目管理", "PROJECT_MANAGEMENT", "owner", "项目管理域"));
        when(repository.findSourceBindings(TENANT, PLAN)).thenReturn(List.of(new SourceBindingSnapshot(
            UUID.randomUUID(), SourceType.CATALOG_TABLE.name(), "source.pjm.budget", "source-v1", "{}",
            "CONFIRMED", "AVAILABLE", NOW)));
        when(sourceResolver.resolve(eq(SourceType.CATALOG_TABLE), any(), any()))
            .thenReturn(SourceReferenceResolver.ResolvedSource.available("budget", "source-v1"));
    }

    @Test void freezesTheDeclaredFloorInThePreviewAndPersistedApplySnapshot() throws Exception {
        var response = service.preview(request(declaredPackage("SECRET"), List.of()));
        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.action()).isEqualTo(Action.CREATE);
            assertThat(item.proposedModelSpec().path("fields").get(0).path("securityLevel").asText()).isEqualTo("SECRET");
        });
        var saved = savedItem();
        var frozen = mapper.readTree(saved.proposedModelSpecJson());
        assertThat(frozen.path("fields").get(0).path("securityLevel").asText()).isEqualTo("SECRET");
        assertThat(frozen.path("standardBindings").get(0).path("securityLevel").asText()).isEqualTo("SECRET");
    }

    @Test void aReimportCannotKeepALowerPlatformLevelAndCanAcceptTheIncomingFieldValue() throws Exception {
        service.preview(request(declaredPackage("INTERNAL"), List.of()));
        var saved = savedItem();
        var baseline = mapper.readTree(saved.proposedModelSpecJson());
        var current = (ObjectNode)baseline.deepCopy();
        ((ObjectNode)current.path("fields").get(0)).put("securityLevel", "PUBLIC");
        ((ObjectNode)current.path("standardBindings").get(0)).put("securityLevel", "PUBLIC");
        var implementation = mapper.readTree(saved.proposedImplementationJson());
        String technicalChecksum = implementation.path("implementationChecksum").asText();
        String currentChecksum = new ModelSpecSnapshotCodec(mapper).contentChecksum(mapper.treeToValue(current, CreateModelSpecCommand.class));
        when(repository.findOwnership(TENANT, "pjm", "model.pjm.budget")).thenReturn(Optional.of(new ModelOwnershipSnapshot(
            IMPLEMENTATION, MODEL, PLAN, 1, currentChecksum, 1, technicalChecksum, "DBT_MANAGED", "pjm", "model.pjm.budget",
            1, currentChecksum, "FACT", "DRAFT", null, null, implementation.path("effectiveSqlChecksum").asText())));
        when(repository.findCurrentModelSpecSnapshot(TENANT, MODEL, 1)).thenReturn(Optional.of(current));
        when(repository.findLatestMergeCheckpoint(TENANT, PLAN, MODEL, IMPLEMENTATION, "pjm", "model.pjm.budget"))
            .thenReturn(Optional.of(new MergeCheckpoint(TENANT, "pjm", "model.pjm.budget", technicalChecksum, 1,
                technicalChecksum, 1, saved.modelSpecChecksum(), ModelSpecImportThreeWayReconciler.businessSnapshot(mapper, baseline))));

        var blocked = service.preview(request(declaredPackage("SECRET"), List.of())).items().getFirst();
        assertThat(blocked.action()).isEqualTo(Action.BLOCKED);
        assertThat(blocked.issues()).extracting("code").contains("MODEL_IMPORT_CLASSIFICATION_FLOOR_REQUIRED");

        var accepted = service.preview(request(declaredPackage("SECRET"),
            List.of(new FieldResolution("model.pjm.budget", "fields.budget_id.securityLevel", "ACCEPT_INCOMING"))))
            .items().getFirst();
        assertThat(accepted.issues()).extracting("code").doesNotContain("MODEL_IMPORT_CLASSIFICATION_FLOOR_REQUIRED");
        assertThat(accepted.action()).isEqualTo(Action.UPDATE);
        assertThat(accepted.proposedModelSpec().path("fields").get(0).path("securityLevel").asText()).isEqualTo("SECRET");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private PersistedItem savedItem() {
        ArgumentCaptor<List<PersistedItem>> items = ArgumentCaptor.forClass((Class)List.class);
        verify(repository).save(any(), items.capture());
        return items.getValue().getFirst();
    }

    private ModelPackage declaredPackage(String floor) throws Exception {
        ObjectNode json = mapper.valueToTree(ModelPackageFixtures.validPackage());
        ObjectNode semantics = (ObjectNode)json.path("models").get(0).path("semantics");
        semantics.put("classificationFloor", floor);
        semantics.putArray("sourceRefs").addObject().put("kind", "TABLE").put("ref", "source.pjm.budget").put("layer", "ODS");
        return ModelPackageChecksum.withChecksum(mapper.treeToValue(json, ModelPackage.class));
    }

    private PreviewRequest request(ModelPackage modelPackage, List<FieldResolution> choices) {
        return new PreviewRequest(mapper.valueToTree(modelPackage), null,
            new PreviewContext(PLAN, Map.of("PROJECT_MANAGEMENT", DOMAIN.toString()), Map.of()), List.of(),
            List.of(new SemanticOverride("model.pjm.budget", null, null, null, null, null, null, null, null, null, PROCESS, null, null)),
            List.of(), null, choices);
    }
}
